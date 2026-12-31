package dev.sorrowrain.maimaidata.services

import dev.sorrowrain.maimaidata.models.SyncBackendProfileDTO
import dev.sorrowrain.maimaidata.models.SyncBackendRecordDTO
import dev.sorrowrain.maimaidata.models.SyncBackendResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class CNDirectSyncError(val category: Category, val status: Int? = null) :
    Exception("国服直连服务器暂时不可用，请稍后再试") {
    enum class Category { TRANSPORT, TLS, TITLE_DECRYPT, TITLE_HTTP, AIME_HTTP, BAD_PAYLOAD }
    val isConfigRefreshable: Boolean get() = category == Category.TITLE_DECRYPT || category == Category.TLS ||
        (category == Category.TITLE_HTTP && status != null && status in 400..599)
    val isAmbiguousLogin: Boolean get() = category == Category.TRANSPORT || category == Category.TLS ||
        category == Category.TITLE_DECRYPT || category == Category.BAD_PAYLOAD ||
        (category == Category.TITLE_HTTP && status != null && status in 500..599)
}

internal class CNDirectSyncEngine(
    private val config: DirectSyncRemoteConfig,
    profileFields: Map<String, Map<String, String>> = emptyMap()
) {
    private val archive = DirectArchive(profileFields)
    private val aime = clientBuilder(config.requestTimeoutSec, config.aimeCaCertPem, "aime").build()
    private val title = clientBuilder(config.requestTimeoutSec, config.titleCaCertPem, "title").build()

    private fun clientBuilder(timeout: Int, pemValue: String?, aliasPrefix: String): OkHttpClient.Builder =
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(timeout.toLong(), TimeUnit.SECONDS)
            .connectTimeout(0, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).writeTimeout(0, TimeUnit.SECONDS)
            .apply { configureCaTrust(pemValue, aliasPrefix) }

    private fun OkHttpClient.Builder.configureCaTrust(pemValue: String?, aliasPrefix: String) {
        val pem = pemValue?.takeIf { it.isNotBlank() } ?: return
        val extra = try {
            val certificates = CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream())
            require(certificates.isNotEmpty())
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            certificates.forEachIndexed { index, certificate -> store.setCertificateEntry("$aliasPrefix-$index", certificate) }
            trustManager(store)
        } catch (_: Exception) { throw MaimaiAPIException.Unauthorized("国服直连证书配置无效") }
        val system = trustManager(null)
        val manager = object : X509TrustManager {
            override fun getAcceptedIssuers() = system.acceptedIssuers + extra.acceptedIssuers
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try { system.checkServerTrusted(chain, authType) }
                catch (_: CertificateException) { extra.checkServerTrusted(chain, authType) }
            }
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        sslSocketFactory(context.socketFactory, manager)
    }

    private fun trustManager(store: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()

    data class ParsedQR(val normalizedSGWC: String, val qrHash: String, val createdAt: Instant? = null)

    @Serializable private data class Lookup(val userID: Long = 0, val token: String = "", val errorID: Int = 0)
    @Serializable private data class Preview(
        val userName: String? = null, val playerRating: Int = 0, val iconId: Int? = null,
        val nameplateId: Int? = null, val trophyId: Int? = null, val lastDataVersion: String? = null,
        val lastPlayDate: String? = null, val isLogin: JsonElement? = null,
        val ban: JsonElement? = null, val isBan: JsonElement? = null
    )
    @Serializable private data class Rival(val userRivalData: Data? = null) {
        @Serializable data class Data(val rivalName: String? = null)
    }
    @Serializable internal data class LoginResponse(val returnCode: Int)

    /**
     * `GetUserDataApi` payload (`userData` object). Every field is optional:
     * the title server may omit fields, and a partial object must still
     * decode so the caller can fall back to `GetUserPreviewApi` values.
     * Internal (not private) so unit tests can exercise decoding/merging.
     */
    @Serializable
    data class UserData(
        val userName: String? = null,
        val iconId: Int? = null,
        val plateId: Int? = null,
        val titleId: Int? = null,
        val frameId: Int? = null,
        val partnerId: Int? = null,
        val courseRank: Int? = null,
        val classRank: Int? = null,
        val playerRating: Int? = null,
        val highestRating: Int? = null,
        val playCount: Int? = null,
        val totalAwake: Int? = null,
        val lastDataVersion: String? = null,
        val lastPlayDate: String? = null
    )

    @Serializable
    data class UserDataResponse(
        val userData: UserData? = null
    )
    @Serializable internal data class LogoutResponse(val returnCode: Int? = null)
    @Serializable internal data class MusicPage(
        val userId: Long? = null, val rivalId: Long? = null, val length: Int? = null,
        val nextIndex: Long = 0, val userMusicList: List<Song>? = null, val userRivalMusicList: List<Song>? = null
    ) {
        @Serializable internal data class Song(
            val length: Int? = null, val musicId: Int = 0, val userMusicDetailList: List<Detail>? = null, val userRivalMusicDetailList: List<Detail>? = null
        )
        @Serializable internal data class Detail(
            val musicId: Int = 0, val level: Int? = null, val playCount: Int? = null, val achievement: Int? = null,
            val comboStatus: Int? = null, val syncStatus: Int? = null, val deluxscoreMax: Int? = null,
            val scoreRank: Int? = null, val extNum1: Int? = null, val extNum2: Int? = null
        )
    }

    private fun breadcrumb(message: String, start: Long, status: Int? = null, code: String? = null) {
        SyncDiagnostics.record(operation = "cn_direct", channel = "selfHosted", statusCode = status,
            errorCode = code, message = message, durationMs = SyncDiagnostics.elapsedMs(start))
    }

    private suspend fun <T> trace(step: String, success: (T) -> String = { "" }, work: suspend () -> T): T {
        val start = System.nanoTime()
        try {
            val result = work()
            breadcrumb("$step 成功${success(result)}", start, status = 200)
            return result
        } catch (error: Exception) {
            val (status, code) = SyncDiagnostics.failureFields(error)
            breadcrumb("$step 失败（$code）", start, status, code)
            throw error
        }
    }

    private fun flag(value: JsonElement?): String? = (value as? JsonPrimitive)
        ?.takeUnless { it.isString }?.content?.takeIf { it in setOf("true", "false", "0", "1") }

    suspend fun bind(qrContent: String, fullSync: Boolean, expectedUserID: Long? = null): SyncBackendResponse =
        withContext(Dispatchers.IO) {
            val start = System.nanoTime()
            breadcrumb("开始二维码绑定（模式：${if (fullSync) "完整同步" else "快速同步"}）", start)
            val qr = try {
                parseQRCode(qrContent, clockSkew = config.qrClockSkewSec).also {
                    val format = if (it.normalizedSGWC.length == 64) "hash" else "maid"
                    breadcrumb("二维码格式校验通过（format=$format）", start)
                }
            } catch (error: Exception) {
                val expired = SyncDiagnostics.failureFields(error).second == "QR_EXPIRED"
                breadcrumb(if (expired) "二维码已过期" else "二维码格式无效", start, code = if (expired) "qr_expired" else "qr_invalid")
                throw error
            }
            val chip = config.keychips.random()
            val (uid, token) = lookupQR(qr.qrHash, chip.clientId)
            if (expectedUserID != null && expectedUserID != uid) {
                breadcrumb("扫码账号与当前档案绑定账号不一致", start, code = "user_mismatch")
                throw MaimaiAPIException.BackendError(403, "USER_ID_MISMATCH", "二维码对应的玩家与当前档案不一致，请确认微信账号")
            }
            val preview = trace<Preview>("UserPreview", success = {
                "（isLogin=${flag(it.isLogin) ?: "unknown"}, ban=${flag(it.ban) ?: flag(it.isBan) ?: "unknown"}）"
            }) {
                callTitle("GetUserPreviewApi", payload("userId" to uid, "segaIdAuthKey" to "",
                    "token" to token, "clientId" to chip.clientId), ua = chip.clientId)
            }
            val name = preview.userName?.takeIf { it.isNotEmpty() } ?: rivalName(uid)
            if (fullSync) {
                // Full sync also pulls the complete player profile
                // (`GetUserDataApi`) inside the logged-in session; on any
                // failure it degrades to the preview-only profile.
                val (records, userData) = loginAndFetchFullMusic(uid, token, chip)
                val merged = mergedFullProfile(
                    userId = uid,
                    userName = name,
                    previewPlayerRating = preview.playerRating,
                    previewIconId = preview.iconId,
                    previewNameplateId = preview.nameplateId,
                    previewTrophyId = preview.trophyId,
                    previewLastDataVersion = preview.lastDataVersion,
                    previewLastPlayDate = preview.lastPlayDate,
                    userData = userData
                )
                return@withContext response(merged, records, full = true)
            }
            val profile = SyncBackendProfileDTO(
                userId = uid, userName = name, playerRating = preview.playerRating,
                iconId = preview.iconId, nameplateId = preview.nameplateId,
                trophyId = preview.trophyId,
                lastDataVersion = preview.lastDataVersion, lastPlayDate = preview.lastPlayDate
            )
            val records = fetchMusic(uid)
            response(profile, records, full = false)
        }

    suspend fun fullSync(expectedUserID: Long, qrContent: String): SyncBackendResponse {
        breadcrumb("开始完整同步", System.nanoTime())
        return bind(qrContent, fullSync = true, expectedUserID = expectedUserID)
    }

    suspend fun quickSync(userID: Long): SyncBackendResponse = withContext(Dispatchers.IO) {
        breadcrumb("开始快速同步", System.nanoTime())
        response(SyncBackendProfileDTO(userID, rivalName(userID, failOnTransport = true)), fetchMusic(userID), full = false)
    }

    private fun response(profile: SyncBackendProfileDTO, records: List<SyncBackendRecordDTO>, full: Boolean) =
        SyncBackendResponse("direct:${profile.userId}", if (full) "full" else "quick", profile,
            records, records.size, System.currentTimeMillis()).also { it.sourceSamples = archive.finish(full) }

    private suspend fun rivalName(uid: Long, failOnTransport: Boolean = false): String = try {
        val rival = trace<Rival>("UserRivalData") {
            callTitle("GetUserRivalDataApi", payload("userId" to uid, "rivalId" to uid), ua = uid.toString(),
                retryable = !failOnTransport)
        }
        rival.userRivalData?.rivalName.orEmpty()
    } catch (error: CNDirectSyncError) {
        if (failOnTransport && (error.category == CNDirectSyncError.Category.TRANSPORT || error.category == CNDirectSyncError.Category.TLS)) throw error
        ""
    }

    private suspend fun lookupQR(hash: String, clientId: String): Pair<Long, String> {
        val start = System.nanoTime()
        var status: Int? = null
        var errorID = 0
        try {
            val result = performLookupQR(hash, clientId) { http, id -> status = http; errorID = id }
            breadcrumb("AimeDB 解析成功", start, status = 200)
            return result
        } catch (error: Exception) {
            val (http, code) = SyncDiagnostics.failureFields(error)
            val category = if (code == "AIMEDB_REJECTED") "rejected" else code
            val detail = if (errorID == 0) category else "$category，errorID=$errorID"
            breadcrumb("AimeDB 解析失败（$detail）", start, status ?: http, "AimeDB.$category")
            throw error
        }
    }

    private suspend fun performLookupQR(hash: String, clientId: String, onResponse: (Int, Int) -> Unit): Pair<Long, String> {
        val client = clientId.trim()
        val chipID = client.take(4) + "-" + client.drop(4) + String.format(Locale.ROOT, "%04d", random.nextInt(10000))
        val ts = timestamp.format(Instant.now().atZone(shanghai))
        val key = digest("SHA-256", chipID + ts + config.aimeDBCommonKey).uppercase(Locale.ROOT)
        val request = Request.Builder().url(config.aimeDBUrl).header("Connection", "Keep-Alive")
            .header("User-Agent", "WC_AIME_LIB").header("Content-Type", "application/json")
            .post(JsonObject(payload("chipID" to chipID, "openGameID" to "MAID", "key" to key, "qrCode" to hash,
                "timestamp" to ts, "titlekey" to "SDGB")).toString().encodeToByteArray().oneShotBody()).build()
        return retry(RequestKind.QR_LOOKUP) {
            val (body, code) = send(request, aime)
            onResponse(code, 0)
            if (code != 200) throw CNDirectSyncError(CNDirectSyncError.Category.AIME_HTTP, code)
            val result: Lookup = decode(body)
            onResponse(code, result.errorID)
            if (result.errorID != 0 || result.userID <= 0 || result.token.isBlank()) {
                throw MaimaiAPIException.BackendError(400, "AIMEDB_REJECTED", "二维码已过期或已被使用")
            }
            result.userID to result.token
        }
    }

    private suspend fun loginAndFetchFullMusic(uid: Long, token: String, chip: DirectKeychipConfig): Pair<List<SyncBackendRecordDTO>, UserData?> {
        val ts = Instant.now().epochSecond
        val session = payload("userId" to uid, "accessCode" to "", "regionId" to chip.regionId, "placeId" to chip.placeId,
            "clientId" to chip.clientId, "loginDateTime" to ts)
        val loginPayload = session + payload("dateTime" to ts, "isContinue" to false, "genericFlag" to 0, "token" to token)
        // Capture the cookie on the network callback, even when reading the body fails or is cancelled.
        val cookies = java.util.concurrent.atomic.AtomicReference("")
        val start = System.nanoTime()
        val login: LoginResponse = try {
            callTitle("UserLoginApi", loginPayload, ua = chip.clientId, retryable = false, onCookies = cookies::set)
        } catch (error: Exception) {
            val (status, code) = SyncDiagnostics.failureFields(error)
            breadcrumb("UserLogin 失败（$code）", start, status, code)
            if ((error as? CNDirectSyncError)?.isAmbiguousLogin == true || error is CancellationException) {
                logout(session, token, chip.clientId, cookies.get())
            }
            throw error
        }
        if (login.returnCode != 1) {
            val detail = if (login.returnCode == 0) "" else "（returnCode=${login.returnCode}）"
            breadcrumb("UserLogin 失败$detail", start, status = 200, code = "TITLE_LOGIN_REJECTED")
            val reason = when (login.returnCode) {
                100 -> "账号暂时被锁定或仍在游戏中"
                102 -> "二维码认证失败"
                103 -> "玩家 ID 无效"
                106 -> "客户端身份校验失败"
                else -> "登录被拒绝"
            }
            throw MaimaiAPIException.BackendError(409, "TITLE_LOGIN_REJECTED", "$reason（${login.returnCode}）")
        }
        breadcrumb("UserLogin 成功（returnCode=${login.returnCode}）", start, status = 200)
        // Complete player profile, fetched in the same logged-in session
        // (same cookies, ua = user id). Best-effort only: any failure is
        // logged and degrades to the preview profile — it must never block
        // or fail the music fetch below.
        var userData: UserData? = null
        val userDataStart = System.nanoTime()
        try {
            val userDataResponse: UserDataResponse = callTitle(
                "GetUserDataApi", payload("userId" to uid), ua = uid.toString(),
                cookies = cookies.get(), retryable = false)
            userData = userDataResponse.userData
            breadcrumb("GetUserData 成功", userDataStart, status = 200)
        } catch (error: Exception) {
            val (status, code) = SyncDiagnostics.failureFields(error)
            breadcrumb("GetUserData 失败，降级使用 Preview 数据（$code）", userDataStart, status, code)
            userData = null
        }
        try { return fetchMusic(uid, cookies.get()) to userData }
        finally { logout(session, token, chip.clientId, cookies.get()) }
    }

    private suspend fun logout(session: Map<String, JsonElement>, loginToken: String, clientId: String, cookies: String) {
        withContext(NonCancellable) {
            val cleanup = title.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
            val start = System.nanoTime()
            val logoutBody = logoutRequestPayload(session, loginToken)
            try {
                val result = callTitle<LogoutResponse>("UserLogoutApi", logoutBody, ua = clientId,
                    cookies = cookies, client = cleanup, retryable = false)
                if (result.returnCode != null && result.returnCode != 1) {
                    breadcrumb("UserLogout 失败（rejected，returnCode=${result.returnCode}）", start, status = 200, code = "rejected")
                } else {
                    breadcrumb("UserLogout 完成${result.returnCode?.let { "（returnCode=$it）" }.orEmpty()}", start, status = 200)
                }
            } catch (error: Exception) {
                val (status, code) = SyncDiagnostics.failureFields(error)
                breadcrumb("UserLogout 失败（$code）", start, status, code)
            }
        }
    }

    private suspend fun fetchMusic(uid: Long, cookies: String? = null): List<SyncBackendRecordDTO> {
        val full = cookies != null
        var next = 0L
        val seen = mutableSetOf(0L)
        val records = mutableListOf<SyncBackendRecordDTO>()
        val keys = mutableSetOf<String>()
        val start = System.nanoTime()
        val step = if (full) "UserMusic" else "UserRivalMusic"
        var pages = 0
        var songCount = 0
        var detailCount = 0
        fun completed(): List<SyncBackendRecordDTO> {
            breadcrumb("$step 完成（页数=$pages, 曲目=$songCount, 谱面=${records.size}）", start, status = 200)
            return records
        }
        try {
            repeat(MAX_PAGINATION_PAGES) {
                pages++
                val common = payload("userId" to uid, "nextIndex" to next)
                val body = if (full) common + payload("maxCount" to 50) else common + payload("rivalId" to uid) +
                    ("userRivalMusicLevelList" to JsonArray(listOf(0, 1, 2, 3, 4, 10).map { JsonObject(payload("level" to it)) }))
                val page: MusicPage = callTitle(if (full) "GetUserMusicApi" else "GetUserRivalMusicApi", body,
                    ua = uid.toString(), cookies = cookies.orEmpty())
                val songs = page.validatedSongs(full, uid)
                val samples = mutableListOf<ArchiveChart>()
                if (songs.isEmpty()) return completed()
                songCount = checkedTotal(songCount, songs.size)
                for (song in songs) {
                    val details = (if (full) song.userMusicDetailList else song.userRivalMusicDetailList).orEmpty()
                    detailCount = checkedTotal(detailCount, details.size)
                    for (detail in details) {
                        val id = if (full && detail.musicId > 0) detail.musicId else song.musicId
                        val sample = detail.archived(id, full)
                        if (!keys.add(sample.key)) throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD)
                        samples.add(sample)
                        if (full && detail.playCount == 0) continue
                        val achievement = detail.achievement ?: 0
                        records += SyncBackendRecordDTO(id, canonicalizeLevelIndex(id, sample.levelIndex),
                            scaleAchievement(achievement), detail.deluxscoreMax ?: 0,
                            if (full) sample.fc.orEmpty() else if (achievement >= 1_010_000) "app" else "",
                            if (full) sample.fs.orEmpty() else "")
                    }
                }
                archive.append(samples)
                val candidate = page.nextIndex
                if (candidate <= 0) return completed()
                if (!seen.add(candidate)) throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD, 200)
                next = candidate
            }
            throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD)
        } catch (error: Exception) {
            val (status, code) = SyncDiagnostics.failureFields(error)
            breadcrumb("$step 失败（页码=$pages）", start, status, code)
            throw error
        }
    }

    private suspend inline fun <reified T> callTitle(api: String, payload: Map<String, JsonElement>, ua: String,
        cookies: String = "", client: OkHttpClient = title, retryable: Boolean = true,
        noinline onCookies: ((String) -> Unit)? = null): T {
        val resolvedApi = config.resolvedTitleApiName(api)
        val hash = apiHash(resolvedApi, config.titleObfuscateParam, config.resolvedTitleApiHashSalt)
        val request = Request.Builder().url(config.titleApiEndpoint + hash)
            .headers(titleRequestHeaders(hash, ua, config.titleMaiEncoding, cookies))
            .post(encrypt(JsonObject(payload.toSortedMap()).toString().encodeToByteArray(), config.titleAesKey,
                config.titleAesIv).oneShotBody()).build()
        return retry(if (retryable) RequestKind.READ else RequestKind.SESSION) {
            val (body, status) = send(request, client, onCookies)
            if (status != 200) throw CNDirectSyncError(CNDirectSyncError.Category.TITLE_HTTP, status)
            try {
                val data = decrypt(body, config.titleAesKey, config.titleAesIv)
                val value = decode<T>(data)
                val source = when (api) {
                    "GetUserDataApi" -> "cn.profile"
                    "GetUserPreviewApi" -> "cn.preview"
                    "GetUserRivalDataApi" -> "cn.rival"
                    else -> null
                }
                if (source != null) {
                    val expected = (payload["userId"] as? JsonPrimitive)?.content?.toLongOrNull()
                        ?: throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD)
                    archive.profile(source, data, expected)
                }
                value
            }
            catch (error: CNDirectSyncError) { throw CNDirectSyncError(error.category, status) }
        }
    }

    private suspend fun send(request: Request, client: OkHttpClient, onCookies: ((String) -> Unit)? = null): Pair<ByteArray, Int> =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(transferFailure(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            onCookies?.invoke(Cookie.parseAll(request.url, response.headers)
                                .joinToString("; ") { "${it.name}=${it.value}" })
                            if (response.code != 200) return@use ByteArray(0) to response.code
                            val source = response.body?.source() ?: throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD)
                            readBoundedBody(source) to response.code
                        }
                    }
                    val error = result.exceptionOrNull()
                    if (error is IOException) continuation.resumeWithException(transferFailure(error))
                    else continuation.resumeWith(result)
                }
            })
        }

    enum class RequestKind { QR_LOOKUP, SESSION, READ }

    companion object {
        internal fun transferFailure(error: IOException): CNDirectSyncError =
            CNDirectSyncError(if (error is SSLException) CNDirectSyncError.Category.TLS else CNDirectSyncError.Category.TRANSPORT)

        internal suspend inline fun <T> retry(kind: RequestKind, operation: () -> T): T {
            try { return operation() }
            catch (error: CNDirectSyncError) {
                if (kind != RequestKind.READ || (error.category != CNDirectSyncError.Category.TRANSPORT &&
                        error.category != CNDirectSyncError.Category.TITLE_DECRYPT)) throw error
                delay(200)
                return operation()
            }
        }

        internal const val MAX_MUSIC_RECORDS = 50_000

        internal fun checkedTotal(count: Int, incoming: Int): Int {
            if (count !in 0..MAX_MUSIC_RECORDS || incoming !in 0..(MAX_MUSIC_RECORDS - count)) {
                throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD, 200)
            }
            return count + incoming
        }

        internal fun readBoundedBody(source: okio.BufferedSource, limit: Int = MAX_BODY): ByteArray {
            if (source.request(limit.toLong() + 1)) throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD)
            return source.readByteArray()
        }

        private const val MAX_BODY = 16 * 1024 * 1024
        private const val MAX_PAGINATION_PAGES = 200
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val jsonMediaType = "application/json".toMediaType()
        private val random = SecureRandom()
        private val shanghai = ZoneId.of("Asia/Shanghai")
        private val timestamp = DateTimeFormatterBuilder().appendValueReduced(ChronoField.YEAR, 2, 2, 1969)
            .appendPattern("MMddHHmmss").toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
        private val hex64 = Regex("[0-9A-F]{64}")
        private val maid = Regex("(?:SGWC)?(MAID[0-9]{12}[0-9A-F]{64})")

        // Only this engine decides when it is safe to repeat an upstream POST.
        private fun ByteArray.oneShotBody() = object : RequestBody() {
            override fun isOneShot() = true
            override fun contentType(): MediaType = jsonMediaType
            override fun contentLength() = size.toLong()
            override fun writeTo(sink: BufferedSink) { sink.write(this@oneShotBody) }
        }

        private fun payload(vararg fields: Pair<String, Any>): Map<String, JsonElement> = fields.associate { (key, value) ->
            key to when (value) {
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }
        }
        private inline fun <reified T> decode(data: ByteArray): T = try {
            json.decodeFromString(data.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Exception) { throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD) }

        private fun digest(kind: String, input: String): String = MessageDigest.getInstance(kind)
            .digest(input.encodeToByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) }

        fun apiHash(targetApi: String, obfuscateParam: String, salt: String = "MaimaiChn") = digest("MD5", targetApi + salt + obfuscateParam)

        fun titleRequestHeaders(hash: String, ua: String, maiEncoding: String, cookies: String = ""): okhttp3.Headers =
            // Session endpoints (UserLoginApi/UserLogoutApi) return HTTP 200 with an empty body for any
            // non-empty Accept-Encoding; an explicit empty value suppresses OkHttp's automatic gzip header.
            okhttp3.Headers.Builder()
                .add("User-Agent", "$hash#$ua")
                .add("Content-Type", "application/json")
                .add("Mai-Encoding", maiEncoding)
                .add("charset", "UTF-8")
                .add("Content-Encoding", "deflate")
                .add("Accept-Encoding", "")
                .apply { if (cookies.isNotEmpty()) add("Cookie", cookies) }
                .build()

        private fun crypt(input: ByteArray, aesKey: String, aesIv: String, operation: Int): ByteArray {
            val key = aesKey.encodeToByteArray()
            val iv = aesIv.encodeToByteArray()
            require(key.size == 32 && iv.size == 16)
            return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(operation, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            }.doFinal(input)
        }

        fun encrypt(plain: ByteArray, aesKey: String, aesIv: String): ByteArray {
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { it.write(plain) }
            return crypt(compressed.toByteArray(), aesKey, aesIv, Cipher.ENCRYPT_MODE)
        }

        fun decrypt(ciphertext: ByteArray, aesKey: String, aesIv: String): ByteArray = try {
            require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0)
            val plain = crypt(ciphertext, aesKey, aesIv, Cipher.DECRYPT_MODE)
            val cmf = plain.getOrNull(0)?.toInt()?.and(255) ?: 0
            val flg = plain.getOrNull(1)?.toInt()?.and(255) ?: 0
            if (plain.size < 2 || cmf and 15 != 8 || cmf shr 4 > 7 || ((cmf shl 8) or flg) % 31 != 0) plain
            else {
                val inflater = Inflater()
                try {
                    inflater.setInput(plain)
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (!inflater.finished()) {
                        val count = inflater.inflate(buffer)
                        check(count > 0 || inflater.finished())
                        check(output.size() + count <= MAX_BODY)
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } finally { inflater.end() }
            }
        } catch (_: Exception) { throw CNDirectSyncError(CNDirectSyncError.Category.TITLE_DECRYPT) }

        // Until submission loads the signed policy, prefer a definitely valid code to a future timestamp.
        fun normalizedScannedQRCode(candidates: List<String>, now: Instant = Instant.now(), clockSkew: Int? = null): String {
            var failure: MaimaiAPIException.BackendError? = null
            var pendingClockCheck: ParsedQR? = null
            for (candidate in candidates) {
                try {
                    val parsed = parseQRCode(candidate, now, clockSkew)
                    if (clockSkew == null && parsed.createdAt != null && parsed.createdAt > now) {
                        // The nearest future timestamp requires the smallest signed allowance.
                        if (parsed.createdAt < (pendingClockCheck?.createdAt ?: Instant.MAX)) pendingClockCheck = parsed
                        continue
                    }
                    return parsed.normalizedSGWC
                } catch (e: MaimaiAPIException.BackendError) {
                    if (failure == null || e.errorCode == "QR_EXPIRED") failure = e
                }
            }
            if (pendingClockCheck != null) return pendingClockCheck.normalizedSGWC
            throw failure ?: MaimaiAPIException.BackendError(
                400, "QR_NOT_FOUND", "图片中未识别到二维码，请选择清晰的玩家二维码图片"
            )
        }

        fun parseQRCode(raw: String, now: Instant = Instant.now(), clockSkew: Int?): ParsedQR {
            val invalid = MaimaiAPIException.BackendError(400, "INVALID_QR", "二维码格式无效")
            val text = raw.trim()
            if (text.isEmpty() || text.encodeToByteArray().size > 512) throw invalid
            val candidate = if (text.startsWith("http://") || text.startsWith("https://")) {
                val path = try { URI(text).path.orEmpty() } catch (_: Exception) { throw invalid }
                val base = path.trimEnd('/').substringAfterLast('/')
                when {
                    base.endsWith(".html") -> base.dropLast(5)
                    base.endsWith(".png") -> base.dropLast(4)
                    else -> throw invalid
                }
            } else text
            val upper = candidate.uppercase(Locale.ROOT)
            if (hex64.matches(upper)) return ParsedQR(upper, upper)
            val body = maid.matchEntire(upper)?.groupValues?.get(1) ?: throw invalid
            val created = try { LocalDateTime.parse(body.substring(4, 16), timestamp).atZone(shanghai).toInstant() }
                catch (_: Exception) { throw invalid }
            if (now > created.plusSeconds(600) || (clockSkew != null && now < created.minusSeconds(clockSkew.toLong()))) {
                throw MaimaiAPIException.BackendError(400, "QR_EXPIRED", "二维码已过期，请在微信公众号重新生成")
            }
            return ParsedQR("SGWC$body", body.takeLast(64), created)
        }

        /**
         * Merges a full-sync `GetUserDataApi` profile over the preview fallback:
         * `UserData` fields win when present, preview values fill the gaps
         * (`plateId` → nameplate, `titleId` → trophy). A `null` `userData`
         * (fetch failure) yields exactly the preview profile.
         */
        fun mergedFullProfile(
            userId: Long,
            userName: String,
            previewPlayerRating: Int?,
            previewIconId: Int?,
            previewNameplateId: Int?,
            previewTrophyId: Int?,
            previewLastDataVersion: String?,
            previewLastPlayDate: String?,
            userData: UserData?
        ): SyncBackendProfileDTO = SyncBackendProfileDTO(
            userId = userId,
            userName = userName,
            playerRating = userData?.playerRating ?: previewPlayerRating,
            iconId = userData?.iconId ?: previewIconId,
            nameplateId = userData?.plateId ?: previewNameplateId,
            trophyId = userData?.titleId ?: previewTrophyId,
            frameId = userData?.frameId,
            partnerId = userData?.partnerId,
            courseRank = userData?.courseRank,
            classRank = userData?.classRank,
            highestRating = userData?.highestRating,
            playCount = userData?.playCount,
            totalAwake = userData?.totalAwake,
            lastDataVersion = userData?.lastDataVersion ?: previewLastDataVersion,
            lastPlayDate = userData?.lastPlayDate ?: previewLastPlayDate
        )

        /** CN 1.60 `UserLogoutApi` always carries this session's login `token` (type 4). */
        fun logoutRequestPayload(
            session: Map<String, JsonElement>,
            loginToken: String,
            type: Int = 4
        ): Map<String, JsonElement> = buildMap {
            putAll(session)
            put("type", JsonPrimitive(type))
            put("token", JsonPrimitive(loginToken))
        }

        fun scaleAchievement(raw: Int) = raw / 10_000.0
        fun canonicalizeLevelIndex(id: Int, level: Int) = if (id < 100_000) level else if (level == 1 || level == 11) 11 else 10
        fun mapComboStatus(status: Int) = when (status) { 1 -> "fc"; 2 -> "fcp"; 3 -> "ap"; 4 -> "app"; else -> "" }
        fun mapSyncStatus(status: Int) = when (status) { 1 -> "fs"; 2 -> "fsp"; 3 -> "fsd"; 4 -> "fsdp"; 5 -> "sync"; else -> "" }
    }
}
