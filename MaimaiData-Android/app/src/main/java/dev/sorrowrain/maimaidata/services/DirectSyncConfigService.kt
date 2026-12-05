package dev.sorrowrain.maimaidata.services

import android.content.SharedPreferences
import android.util.AtomicFile
import dev.sorrowrain.maimaidata.BuildConfig
import dev.sorrowrain.maimaidata.models.VersionString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

@Serializable
internal data class DirectKeychipConfig(val clientId: String, val regionId: Int, val placeId: Int)

@Serializable
internal data class DirectSyncRemoteConfig(
    val aimeDBUrl: String,
    val aimeDBCommonKey: String,
    val titleApiEndpoint: String,
    val titleAesKey: String,
    val titleAesIv: String,
    val titleObfuscateParam: String,
    val titleMaiEncoding: String,
    val titleInsecureSkipVerify: Boolean? = null, // Legacy envelope field; never used for TLS.
    val titleCaCertPem: String? = null,
    val aimeCaCertPem: String? = null,
    val titleApiHashSalt: String? = null,
    val titleApiNames: Map<String, String>? = null,
    val requestTimeoutSec: Int = 25,
    val qrClockSkewSec: Int = 60,
    val keychips: List<DirectKeychipConfig>
) {
    val resolvedTitleApiHashSalt: String get() = titleApiHashSalt?.trim()?.takeIf(String::isNotEmpty) ?: "MaimaiChn"
    val resolvedTitleApiNames: Map<String, String> get() = titleApiNames.orEmpty().mapNotNull { (key, value) ->
        key.trim().takeIf(String::isNotEmpty)?.let { it to value.trim() }
    }.filter { it.second.isNotEmpty() }.toMap()
    fun resolvedTitleApiName(api: String): String = resolvedTitleApiNames[api] ?: api

    fun validated(): DirectSyncRemoteConfig {
        fun isHttps(value: String, allowQuery: Boolean = false): Boolean = runCatching {
            val url = URI(value)
            url.scheme == "https" && !url.host.isNullOrEmpty() && url.userInfo == null &&
                url.rawFragment == null && (allowQuery || url.rawQuery == null)
        }.getOrDefault(false)
        if (!isHttps(aimeDBUrl, allowQuery = true) || !isHttps(titleApiEndpoint) || aimeDBCommonKey.isEmpty() ||
            titleAesKey.encodeToByteArray().size != 32 || titleAesIv.encodeToByteArray().size != 16 ||
            requestTimeoutSec <= 0 || qrClockSkewSec < 0 || keychips.isEmpty() || keychips.any { it.clientId.trim().length < 8 }) {
            throw MaimaiAPIException.Unauthorized("国服直连配置无效，请稍后再试")
        }
        return if (titleApiEndpoint.endsWith('/')) this else copy(titleApiEndpoint = "$titleApiEndpoint/")
    }
}

internal data class LoadedDirectSyncConfig(val version: Long, val config: DirectSyncRemoteConfig)

internal class DirectSyncConfigService(
    directory: File,
    private val prefs: SharedPreferences,
    private val edge: EdgeServiceConfig = EdgeServiceConfig.builtIn()
) {
    @Serializable
    private data class Document(val payload: DirectSyncRemoteConfig)
    private val json = Json { ignoreUnknownKeys = true }
    private val diskFile = AtomicFile(File(directory, "direct_sync_config_envelope_v1.json"))
    private val mutex = Mutex()
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private class Flight(val forced: Boolean, val result: CompletableDeferred<LoadedDirectSyncConfig> = CompletableDeferred())
    private var inFlight: Flight? = null

    suspend fun loadConfig(): LoadedDirectSyncConfig = checkNotNull(refresh(force = false))

    suspend fun forceRefreshIfAllowed(): LoadedDirectSyncConfig? = refresh(force = true)

    private suspend fun refresh(force: Boolean): LoadedDirectSyncConfig? {
        while (true) {
            val (flight, leader) = mutex.withLock {
                inFlight?.let { return@withLock it to false }
                if (force) {
                    val now = System.currentTimeMillis()
                    val elapsed = now - prefs.getLong(PreferenceKeys.directConfigLastForcedRefresh, 0)
                    if (elapsed in 0L until 600_000L) return null
                    prefs.edit().putLong(PreferenceKeys.directConfigLastForcedRefresh, now).apply()
                }
                Flight(force).also { inFlight = it } to true
            }
            if (!leader) {
                val result = flight.result.await()
                if (!force || flight.forced) return result
                continue
            }
            try {
                val result = withContext(Dispatchers.IO) { fetch(force) }
                finish(flight, Result.success(result))
                return result
            } catch (error: Exception) {
                if (error !is CancellationException) record("直连配置获取或验签失败")
                finish(flight, Result.failure(error))
                throw error
            }
        }
    }

    private suspend fun finish(flight: Flight, result: Result<LoadedDirectSyncConfig>) = withContext(NonCancellable) {
        mutex.withLock {
            inFlight = null
            result.fold(flight.result::complete, flight.result::completeExceptionally)
        }
    }

    private fun verified(data: ByteArray): VerifiedEnvelope? =
        SignedEnvelopeVerifier.verify(data, edge.publicKeysById, "config")?.takeIf {
            it.header.configVersion >= prefs.getLong(PreferenceKeys.directConfigHighestVersion, 0)
        }

    private fun requiresUpdate(cache: VerifiedEnvelope): Boolean = cache.header.minAppVersion?.let {
        VersionString.compare(BuildConfig.VERSION_NAME, it) < 0
    } ?: false

    private fun record(message: String) {
        SyncDiagnostics.record(operation = "direct_config", message = message)
    }

    private fun validate(cache: VerifiedEnvelope): LoadedDirectSyncConfig {
        if (requiresUpdate(cache)) {
            val displayVersion = cache.header.minAppVersion?.takeIf {
                it.matches(Regex("[0-9]{1,6}(?:\\.[0-9]{1,6}){1,3}"))
            } ?: "（未记录）"
            record("直连配置要求最低版本 $displayVersion，当前版本已过期")
            throw MaimaiAPIException.Unauthorized("当前版本直连协议已过期，请更新应用后重试")
        }
        val config = try { json.decodeFromString<Document>(cache.rawSignedData.decodeToString()).payload.validated() }
        catch (_: SerializationException) { throw MaimaiAPIException.Unauthorized("国服直连配置无效，请稍后再试") }
        return LoadedDirectSyncConfig(cache.header.configVersion, config)
    }

    private fun unavailable() = MaimaiAPIException.Unauthorized("无法获取国服直连配置，请稍后再试")

    private fun fetch(force: Boolean): LoadedDirectSyncConfig {
        if (!edge.isConfigured) throw unavailable()
        val disk = try {
            diskFile.openRead().source().buffer().use { verified(SignedEnvelopeVerifier.readBounded(it)) }
        } catch (_: IOException) { null }
        val now = System.currentTimeMillis()
        val elapsed = now - prefs.getLong(PreferenceKeys.directConfigLastCheck, 0)
        if (disk != null) {
            prefs.edit().putLong(PreferenceKeys.directConfigHighestVersion, disk.header.configVersion).apply()
            if (!force && requiresUpdate(disk)) {
                val cooldown = now - prefs.getLong(PreferenceKeys.directConfigLastForcedRefresh, 0)
                if (cooldown in 0L until 600_000L) return validate(disk)
                prefs.edit().putLong(PreferenceKeys.directConfigLastForcedRefresh, now).apply()
            } else if (!force && elapsed in 0L until 86_400_000L) {
                return validate(disk).also { record("命中本地已验签直连配置缓存（版本 ${it.version}）") }
            }
        }
        val request = Request.Builder().url(edge.baseURL.trimEnd('/') + "/v1/config/s1.json")
        if (disk != null) prefs.getString(PreferenceKeys.directConfigEtag, null)?.let { request.header("If-None-Match", it) }
        try {
            client.newCall(request.build()).execute().use { response ->
                if (response.code == 200) {
                    val data = response.body?.let(SignedEnvelopeVerifier::readResponseBody)
                        ?: return disk?.let(::fallback) ?: throw unavailable()
                    val next = verified(data) ?: return disk?.let(::fallback) ?: throw unavailable()
                    val result = runCatching { validate(next) }
                    if (result.isFailure && !requiresUpdate(next)) return disk?.let(::fallback) ?: result.getOrThrow()
                    val editor = prefs.edit().putLong(PreferenceKeys.directConfigHighestVersion, next.header.configVersion)
                    try {
                        val output = diskFile.startWrite()
                        try {
                            output.write(data)
                            diskFile.finishWrite(output)
                        } catch (error: IOException) {
                            diskFile.failWrite(output)
                            throw error
                        }
                        editor.putString(PreferenceKeys.directConfigEtag, response.header("ETag"))
                            .putLong(PreferenceKeys.directConfigLastCheck, System.currentTimeMillis())
                    } catch (_: IOException) { /* Do not associate new metadata with the older envelope. */ }
                    editor.apply()
                    return result.getOrThrow().also {
                        val prefix = if (force) "强制刷新：" else ""
                        record("${prefix}已从边缘服务拉取直连配置（版本 ${it.version}，HTTP 200，验签通过）")
                    }
                }
                if (response.code == 304 && disk != null) {
                    prefs.edit().putLong(PreferenceKeys.directConfigLastCheck, System.currentTimeMillis()).apply()
                    return validate(disk).also {
                        record("边缘服务校验无变更（版本 ${it.version}，HTTP 304，沿用本地缓存）")
                    }
                }
            }
        } catch (_: IOException) { /* Only a verified disk envelope can be reused. */ }
        return disk?.let(::fallback) ?: throw unavailable()
    }

    private fun fallback(disk: VerifiedEnvelope): LoadedDirectSyncConfig =
        validate(disk).also { record("边缘服务拉取失败，回退本地已验签缓存（版本 ${it.version}）") }
}
