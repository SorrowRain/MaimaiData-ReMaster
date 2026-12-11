package dev.sorrowrain.maimaidata.services

import android.content.SharedPreferences
import android.os.Build
import android.util.AtomicFile
import dev.sorrowrain.maimaidata.BuildConfig
import dev.sorrowrain.maimaidata.models.AppReleaseInfo
import dev.sorrowrain.maimaidata.models.VersionString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    private val cacheFile = AtomicFile(File(directory, "bootstrap_envelope_v1.json"))
    private val mutex = Mutex()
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
        if (!config.isConfigured) return null
        return mutex.withLock {
            val elapsed = System.currentTimeMillis() - prefs.getLong(PreferenceKeys.bootstrapLastCheck, 0L)
            val current = cached
            if (!force && current != null && elapsed >= 0 && elapsed / 1000 < maxCacheAgeSec) current.payload
            else withContext(Dispatchers.IO) { fetch() }
        }
    }

    suspend fun latestRelease(manual: Boolean): Pair<AppReleaseInfo, String> = coroutineScope {
        val bootstrap = async { refreshIfNeeded(force = manual) }
        val github = async {
            try { MaimaiAPI.fetchLatestGitHubRelease(manual) }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        val edge = bootstrap.await()?.latestRelease
        val edgeRelease = mergeLatestRelease(edge, null, "android", "sideload")
        val release = mergeLatestRelease(edge, github.await(), "android", "sideload")
            ?: throw java.io.IOException("No release available")
        release to if (release == edgeRelease) "edge" else "github"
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

    private fun fetch(): BootstrapPayload? {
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
        fun failure(reason: String): BootstrapPayload? {
            val detail = fallback?.let { "$reason，沿用版本 ${it.envelope.header.configVersion}" } ?: reason
            log("边缘引导配置拉取失败（$detail）", code = reason)
            return fallback?.payload
        }
        val telemetry = prefs.getBoolean(PreferenceKeys.enableAnonymousTelemetry, true)
        val flags = computeActiveFlags(prefs.getString(PreferenceKeys.activeMetricUtcDay, null),
            prefs.getString(PreferenceKeys.activeMetricUtcWeek, null), prefs.getString(PreferenceKeys.activeMetricUtcMonth, null),
            System.currentTimeMillis())
        try {
            val request = try { Request.Builder().url(config.baseURL.trimEnd('/') + "/v1/bootstrap") }
                catch (_: IllegalArgumentException) { return failure("invalid_url") }
            if (disk != null) prefs.getString(PreferenceKeys.bootstrapEtag, null)?.let { request.header("If-None-Match", it) }
            if (telemetry) {
                request.header("X-App-Platform", "android").header("X-App-Version", BuildConfig.VERSION_NAME)
                    .header("X-OS-Major", Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()?.toString() ?: "0")
                if (flags.headerValue.isNotEmpty()) request.header("X-Active", flags.headerValue)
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
                if (telemetry) {
                    editor.putString(PreferenceKeys.activeMetricUtcDay, flags.day)
                        .putString(PreferenceKeys.activeMetricUtcWeek, flags.week)
                        .putString(PreferenceKeys.activeMetricUtcMonth, flags.month)
                }
                editor.putStringSet(PreferenceKeys.bootstrapDismissedKeys, pruneDismissedKeys(
                    prefs.getStringSet(PreferenceKeys.bootstrapDismissedKeys, emptySet()).orEmpty(),
                    cached?.payload?.announcements.orEmpty())).apply()
            }
        } catch (error: Exception) { return failure(SyncDiagnostics.failureFields(error).second) }
        return cached?.payload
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

        fun mergeLatestRelease(edge: EdgeReleaseInfo?, github: AppReleaseInfo?, platform: String,
            iosChannel: String): AppReleaseInfo? {
            if (platform == "ios" && iosChannel == "appStore") return null
            val preferred = if (platform == "android") edge?.androidDownloadUrl
                else if (iosChannel == "testFlight") edge?.iosTestFlightUrl else edge?.githubReleaseUrl
            val url = httpsURL(preferred) ?: httpsURL(edge?.githubReleaseUrl)
            val edgeRelease = if (edge != null && url != null) AppReleaseInfo(edge.version, edge.notes, url, edge.build) else null
            if (edgeRelease == null) return github
            if (github == null) return edgeRelease
            return if (github.isNewerThan(edgeRelease.version, edgeRelease.build)) github else edgeRelease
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
