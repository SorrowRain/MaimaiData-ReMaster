package dev.sorrowrain.starfold.services

import android.content.SharedPreferences
import android.os.Build
import android.util.AtomicFile
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.models.AppReleaseInfo
import dev.sorrowrain.starfold.models.VersionString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.source
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.IsoFields
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The first resume belongs to the cold launch. Only later resumes use the two-hour interval. */
internal enum class AppBootstrapPhase {
    IDLE, STARTING, READY;

    fun foregroundUpdateDue(lastCheckMs: Long, nowMs: Long): Boolean =
        this == READY && (lastCheckMs <= 0L || nowMs - lastCheckMs !in 0L until TimeUnit.HOURS.toMillis(2))
}

/** Announcements and the update check share one result, including its online provenance. */
internal class BootstrapRequest<T : Any>(private val fetch: suspend () -> T) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Deferred<T>? = null

    suspend fun refresh(cached: () -> T?): T {
        val task = synchronized(this) {
            pending?.takeUnless { it.isCompleted } ?: run {
                cached()?.let { return it }
                scope.async { fetch() }.also { next ->
                    pending = next
                    next.invokeOnCompletion {
                        synchronized(this) { if (pending === next) pending = null }
                    }
                }
            }
        }
        return task.await()
    }
}

@Serializable
data class BootstrapPayload(
    val minSupportedVersion: String? = null,
    val disabledFeatures: List<String> = emptyList(),
    val latestRelease: EdgeReleaseInfo? = null,
    val announcements: List<AppAnnouncement> = emptyList()
)

@Serializable
data class EdgeReleaseInfo(
    val version: String,
    val notes: String,
    val androidDownloadUrl: String? = null,
    val androidSha256: String? = null,
    val iosTestFlightUrl: String? = null,
    val githubReleaseUrl: String? = null,
    val build: Int? = null
)

@Serializable
data class AppAnnouncement(
    val id: String,
    val revision: Int,
    val priority: Int,
    val level: String,
    val placement: String,
    val channel: String,
    val platform: String,
    val minAppVersion: String? = null,
    val maxAppVersion: String? = null,
    val startsAt: String? = null,
    val expiresAt: String,
    val dismissible: Boolean,
    val title: String,
    val body: String,
    val actionUrl: String? = null
) {
    val dismissalKey: String get() = "$id:$revision"
}

class BootstrapService(
    directory: File,
    private val prefs: SharedPreferences,
    private val config: EdgeServiceConfig = EdgeServiceConfig.builtIn()
) {
    private data class Cached(val envelope: VerifiedEnvelope, val payload: BootstrapPayload)
    // Provenance is specific to this request. Disk fallback never proves currency.
    private data class Refresh(val payload: BootstrapPayload?, val confirmedOnline: Boolean)
    enum class ReleaseSource { EDGE, GITHUB, CACHE }
    data class ReleaseCheck(val release: AppReleaseInfo, val source: ReleaseSource)

    private val cacheFile = AtomicFile(File(directory, "bootstrap_envelope_v1.json"))
    private val request = BootstrapRequest { fetch() }
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()
    @Volatile private var cached: Cached? = loadVerifiedDisk()

    val disabledFeatures: Set<String> get() = cached?.payload?.disabledFeatures.orEmpty().toSet()

    fun announcement(placement: String, now: Long = System.currentTimeMillis()): AppAnnouncement? {
        val current = cached ?: return null
        return selectActiveAnnouncement(current.payload.announcements, placement, "android", "sideload",
            BuildConfig.VERSION_NAME, prefs.getStringSet(PreferenceKeys.bootstrapDismissedKeys, emptySet()).orEmpty(),
            current.envelope.header.issuedAt, now)
    }

    fun dismiss(announcement: AppAnnouncement) {
        if (!config.isConfigured || !announcement.dismissible) return
        val keys = prefs.getStringSet(PreferenceKeys.bootstrapDismissedKeys, emptySet()).orEmpty() + announcement.dismissalKey
        prefs.edit().putStringSet(PreferenceKeys.bootstrapDismissedKeys,
            pruneDismissedKeys(keys, cached?.payload?.announcements.orEmpty())).apply()
    }

    suspend fun refreshIfNeeded(force: Boolean = false, maxCacheAgeSec: Long = 21_600): BootstrapPayload? {
        return refresh(force, maxCacheAgeSec).payload
    }

    private suspend fun refresh(force: Boolean, maxCacheAgeSec: Long = 21_600): Refresh {
        if (!config.isConfigured) return Refresh(null, confirmedOnline = false)
        return request.refresh {
            val elapsed = System.currentTimeMillis() - prefs.getLong(PreferenceKeys.bootstrapLastCheck, 0L)
            val current = cached
            if (!force && current != null && elapsed >= 0 && elapsed / 1000 < maxCacheAgeSec) {
                Refresh(current.payload, confirmedOnline = false)
            } else null
        }
    }

    suspend fun latestRelease(
        manual: Boolean, currentVersion: String, currentBuild: Int?, knownUpdate: AppReleaseInfo?
    ): ReleaseCheck = coroutineScope {
        val bootstrap = async { refresh(force = manual) }
        val github = async {
            try { MaimaiAPI.fetchLatestGitHubRelease(manual) }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        val result = bootstrap.await()
        resolveReleaseCheck(result.payload?.latestRelease, result.confirmedOnline, github.await(),
            "android", "sideload", currentVersion, currentBuild, knownUpdate)
            ?: throw java.io.IOException("No release available")
    }

    private fun verified(data: ByteArray): Cached? {
        val envelope = SignedEnvelopeVerifier.verify(data, config.publicKeysById, "bootstrap") ?: return null
        if (envelope.header.configVersion < prefs.getLong(PreferenceKeys.bootstrapHighestConfigVersion, 0L)) return null
        val payload = runCatching { decodePayload(envelope.rawSignedData.decodeToString()) }.getOrNull() ?: return null
        return Cached(envelope, payload)
    }

    private fun loadVerifiedDisk(): Cached? {
        val disk = runCatching {
            cacheFile.openRead().source().buffer().use { verified(SignedEnvelopeVerifier.readBounded(it)) }
        }.getOrNull()
        if (disk != null) prefs.edit().putLong(PreferenceKeys.bootstrapHighestConfigVersion,
            disk.envelope.header.configVersion).apply()
        return disk
    }

    private fun fetch(): Refresh {
        val start = System.nanoTime()
        var status: Int? = null
        fun log(message: String, code: String? = null) {
            SyncDiagnostics.record(operation = "bootstrap", statusCode = status, errorCode = code,
                message = message, durationMs = SyncDiagnostics.elapsedMs(start))
        }
        // ETags are usable only alongside a reverified envelope on disk.
        val disk = loadVerifiedDisk()
        val fallback = disk ?: cached
        cached = fallback
        fun failure(reason: String): Refresh {
            val detail = fallback?.let { "$reason，沿用版本 ${it.envelope.header.configVersion}" } ?: reason
            log("边缘引导配置拉取失败（$detail）", code = reason)
            return Refresh(fallback?.payload, confirmedOnline = false)
        }
        try {
            val request = try { Request.Builder().url(config.baseURL.trimEnd('/') + "/v1/bootstrap") }
                catch (_: IllegalArgumentException) { return failure("invalid_url") }
            if (disk != null) prefs.getString(PreferenceKeys.bootstrapEtag, null)?.let { request.header("If-None-Match", it) }
            val flags = addAnonymousTelemetry(request, prefs, System.currentTimeMillis()) {
                Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()?.toString() ?: "0"
            }
            client.newCall(request.build()).execute().use { response ->
                status = response.code
                val editor = prefs.edit()
                if (response.code == 200) {
                    val data = response.body?.let(SignedEnvelopeVerifier::readResponseBody) ?: return failure("verification_failed")
                    val next = verified(data) ?: return failure("verification_failed")
                    val output = try { cacheFile.startWrite() } catch (_: Exception) { return failure("cache_write_failed") }
                    try {
                        output.write(data)
                        cacheFile.finishWrite(output)
                    } catch (_: Exception) {
                        cacheFile.failWrite(output)
                        return failure("cache_write_failed")
                    }
                    cached = next
                    editor.putLong(PreferenceKeys.bootstrapHighestConfigVersion, next.envelope.header.configVersion)
                        .putString(PreferenceKeys.bootstrapEtag, response.header("ETag"))
                    log("边缘引导配置已更新（版本 ${next.envelope.header.configVersion}，公告 ${next.payload.announcements.size} 条，禁用特性 ${next.payload.disabledFeatures.size} 项）")
                } else if (response.code == 304 && disk != null) {
                    log("边缘引导配置无变更（沿用版本 ${disk.envelope.header.configVersion}）")
                } else {
                    return failure(if (response.code == 304) "cache_missing" else "http")
                }
                editor.putLong(PreferenceKeys.bootstrapLastCheck, System.currentTimeMillis())
                if (flags != null) {
                    editor.putString(PreferenceKeys.activeMetricUtcDay, flags.day)
                        .putString(PreferenceKeys.activeMetricUtcWeek, flags.week)
                        .putString(PreferenceKeys.activeMetricUtcMonth, flags.month)
                }
                editor.putStringSet(PreferenceKeys.bootstrapDismissedKeys, pruneDismissedKeys(
                    prefs.getStringSet(PreferenceKeys.bootstrapDismissedKeys, emptySet()).orEmpty(),
                    cached?.payload?.announcements.orEmpty())).apply()
            }
        } catch (error: Exception) { return failure(SyncDiagnostics.failureFields(error).second) }
        return Refresh(cached?.payload, confirmedOnline = true)
    }

    data class ActiveFlags(val headerValue: String, val day: String, val week: String, val month: String)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        internal fun decodePayload(signedJson: String): BootstrapPayload {
            val payload = json.parseToJsonElement(signedJson).jsonObject.getValue("payload").jsonObject
            // A malformed announcement must not suppress the rest of the signed payload.
            val announcements = (payload["announcements"] as? JsonArray).orEmpty().mapNotNull {
                runCatching { json.decodeFromJsonElement<AppAnnouncement>(it) }.getOrNull()
            }
            return json.decodeFromJsonElement<BootstrapPayload>(JsonObject(payload - "announcements"))
                .copy(announcements = announcements)
        }

        private fun date(value: String?): Instant? = value?.let {
            runCatching { Instant.parse(it) }.recoverCatching { _ -> OffsetDateTime.parse(it).toInstant() }.getOrNull()
        }
        private fun httpsURL(value: String?): String? = value?.takeIf {
            runCatching { val url = URI(it)
                url.scheme == "https" && !url.host.isNullOrEmpty() && url.userInfo == null
            }.getOrDefault(false)
        }

        fun selectActiveAnnouncement(announcements: List<AppAnnouncement>, placement: String,
            platform: String, channel: String, appVersion: String, dismissed: Set<String>,
            issuedAt: String? = null, now: Long): AppAnnouncement? {
            val instant = Instant.ofEpochMilli(now)
            val selected = announcements.filter { a ->
                val expires = date(a.expiresAt)
                val starts = date(a.startsAt)
                val anchor = starts ?: date(issuedAt)
                val effectiveExpiry = if (expires != null && anchor != null) minOf(expires, anchor.plusSeconds(30 * 24 * 3600L)) else null
                a.placement == placement && a.platform in setOf("all", platform) && a.channel in setOf("all", channel) &&
                    a.level in setOf("info", "warning", "critical") && a.dismissalKey !in dismissed &&
                    (a.minAppVersion == null || VersionString.compare(appVersion, a.minAppVersion) >= 0) &&
                    (a.maxAppVersion == null || VersionString.compare(appVersion, a.maxAppVersion) <= 0) &&
                    (a.startsAt == null || starts != null) && (starts == null || starts <= instant) &&
                    effectiveExpiry != null && instant < effectiveExpiry
            }.sortedWith(compareByDescending<AppAnnouncement> { it.priority }.thenBy { it.id }).firstOrNull() ?: return null
            val action = httpsURL(selected.actionUrl)?.takeUnless {
                val url = URI(it)
                platform == "ios" && channel == "appStore" && (url.path.orEmpty().lowercase(Locale.ROOT).endsWith(".apk") ||
                    (url.host.equals("github.com", true) && url.path.orEmpty().lowercase(Locale.ROOT).contains("/releases")))
            }
            // Count Unicode code points so an astral character is never split in half.
            val body = selected.body.substring(0, selected.body.offsetByCodePoints(0,
                minOf(500, selected.body.codePointCount(0, selected.body.length))))
            return selected.copy(body = body, actionUrl = action)
        }

        fun pruneDismissedKeys(dismissed: Set<String>, against: List<AppAnnouncement>): Set<String> =
            dismissed.intersect(against.map { it.dismissalKey }.toSet())

        internal fun resolveReleaseCheck(
            edge: EdgeReleaseInfo?, edgeConfirmed: Boolean, github: AppReleaseInfo?, platform: String, iosChannel: String,
            currentVersion: String, currentBuild: Int?, knownUpdate: AppReleaseInfo?
        ): ReleaseCheck? {
            if (platform == "ios" && iosChannel == "appStore") return null
            val selected = mergeLatestRelease(edge, github, platform, iosChannel)
            if (edgeConfirmed || github != null) {
                if (selected == null) return null
                val signed = mergeLatestRelease(edge, null, platform, iosChannel)
                return ReleaseCheck(selected, if (selected == signed) ReleaseSource.EDGE else ReleaseSource.GITHUB)
            }
            // Offline, an applicable signed release still takes precedence on Android.
            val candidates = if (platform == "android") listOfNotNull(selected, knownUpdate)
                else listOfNotNull(knownUpdate, selected)
            val update = candidates.firstOrNull {
                it.isNewerThan(currentVersion, currentBuild)
            } ?: return null
            return ReleaseCheck(update, ReleaseSource.CACHE)
        }

        fun mergeLatestRelease(edge: EdgeReleaseInfo?, github: AppReleaseInfo?, platform: String,
            iosChannel: String): AppReleaseInfo? {
            if (platform == "ios" && iosChannel == "appStore") return null
            if (edge == null) return github
            if (platform == "android") {
                // Only the signed release can supply the APK and its optional digest.
                // An invalid advertised digest disables that link, even if Atom is newer.
                val hash = edge.androidSha256
                val valid = hash == null || Regex("[0-9a-fA-F]{64}").matches(hash)
                val apk = httpsURL(edge.androidDownloadUrl)
                if (valid && apk != null) {
                    return AppReleaseInfo(edge.version, edge.notes, apk, edge.build, hash?.lowercase(Locale.ROOT))
                }
                httpsURL(edge.githubReleaseUrl)?.let { return AppReleaseInfo(edge.version, edge.notes, it, edge.build) }
                return github.takeIf { valid }
            }
            val preferred = if (iosChannel == "testFlight") edge.iosTestFlightUrl else edge.githubReleaseUrl
            val url = httpsURL(preferred) ?: httpsURL(edge.githubReleaseUrl) ?: return github
            val edgeRelease = AppReleaseInfo(edge.version, edge.notes, url, edge.build)
            if (github == null) return edgeRelease
            return if (github.isNewerThan(edgeRelease.version, edgeRelease.build)) github else edgeRelease
        }

        internal fun addAnonymousTelemetry(request: Request.Builder, prefs: SharedPreferences,
            now: Long, osMajor: () -> String): ActiveFlags? {
            if (!PreferenceKeys.isAnonymousTelemetryEnabled(prefs)) return null
            val flags = computeActiveFlags(prefs.getString(PreferenceKeys.activeMetricUtcDay, null),
                prefs.getString(PreferenceKeys.activeMetricUtcWeek, null),
                prefs.getString(PreferenceKeys.activeMetricUtcMonth, null), now)
            request.header("X-App-Platform", "android").header("X-App-Version", BuildConfig.VERSION_NAME)
                .header("X-OS-Major", osMajor())
            if (flags.headerValue.isNotEmpty()) request.header("X-Active", flags.headerValue)
            return flags
        }

        fun computeActiveFlags(lastUtcDay: String?, lastUtcWeek: String?, lastUtcMonth: String?, now: Long): ActiveFlags {
            val utc = Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC)
            val day = utc.toLocalDate().toString()
            val week = String.format(Locale.ROOT, "%04d-W%02d", utc.get(IsoFields.WEEK_BASED_YEAR), utc.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
            val month = day.take(7)
            val flags = listOf((lastUtcDay != day) to "d", (lastUtcWeek != week) to "w", (lastUtcMonth != month) to "m")
            return ActiveFlags(flags.filter { it.first }.joinToString(",") { it.second }, day, week, month)
        }
    }
}
