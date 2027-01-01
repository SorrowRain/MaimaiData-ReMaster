package dev.sorrowrain.starfold.services

import android.content.Context
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.source

private const val MIB = 1_048_576
private const val MANIFEST = "https://edge.0xsr.dev/v1/catalog/manifest.json"
private const val STANDARD_BASE = "https://edge.0xsr.dev/v1/catalog/objects/"
private const val ASSETS_BASE = "https://assets.0xsr.dev/v1/catalog/objects/"
private const val CATALOG_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE10FjUIwt8SIyUKMbsG73NHux1deHAtXURV3HJEhSaTDx8xH/TOBj2GCxDyMK0uaGe1kICJLaKh74WoqGr66EaQ=="
private const val ENVELOPE_LIMIT = 256 * 1024
private const val COALESCE_MS = 15_000L
private const val FRESH_MS = 7_200_000L
private val STARTUP_DELAYS_MS = longArrayOf(2_000, 4_000, 8_000, 16_000)

@Serializable
data class CatalogObject(val sha256: String, val bytes: Int, val ext: String, val count: Int? = null) {
    val isValid: Boolean
        get() {
            val limit = when (ext) {
                "json" -> 32
                "zip" -> 64
                "png", "jpg", "webp" -> 12
                else -> return false
            }
            return bytes in 1..limit * MIB && (count ?: 0) >= 0 && sha256.length == 64 &&
                sha256.all { it in '0'..'9' || it in 'a'..'f' }
        }

    fun matches(data: ByteArray): Boolean = data.size == bytes && catalogDigest(data) == sha256
}

@Serializable
data class CatalogRelease(
    val configVersion: Long,
    val datasets: Map<String, CatalogObject>,
    val resources: Map<String, CatalogObject>,
    val expiresAt: Long? = null,
    /** Last successful source checks in Unix seconds. No entry means unknown. */
    val verifiedAt: Map<String, Long> = emptyMap()
)

private fun catalogDigest(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).toByteString().hex()

object CatalogCDN {
    @Volatile private var application: Context? = null

    @Synchronized
    fun initialize(context: Context) {
        if (application == null) application = context.applicationContext
    }

    // Even resolving the app directories can touch disk. Only access client on Dispatchers.IO.
    private val client by lazy {
        val app = checkNotNull(application) { "CatalogCDN is not initialized" }
        CatalogCDNClient(File(app.noBackupFilesDir, "CatalogCDN"), File(app.cacheDir, "CatalogCDNObjects"))
    }

    suspend fun release(force: Boolean = false): CatalogRelease = withContext(Dispatchers.IO) {
        client.release(force)
    }

    suspend fun data(ref: CatalogObject, cache: Boolean = true): ByteArray = withContext(Dispatchers.IO) {
        client.data(ref, cache)
    }

    suspend fun dataset(key: String, release: CatalogRelease): ByteArray = withContext(Dispatchers.IO) {
        client.dataset(key, release)
    }
}

internal data class CatalogResponse(val status: Int, val data: ByteArray = byteArrayOf(), val etag: String? = null)

internal class CatalogCDNClient(
    state: File,
    private val objects: File,
    private val key: String = CATALOG_KEY,
    private val now: () -> Long = System::currentTimeMillis,
    private val startupWait: suspend (Long) -> Unit = { delay(it) },
    private val fetch: (String, String?, Int) -> CatalogResponse = CatalogHTTP::get
) {
    private val envelopeFile = File(state, "manifest.json")
    private val checkpointFile = File(state, "checkpoint.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshLock = Mutex()
    private class Refresh(val force: Boolean, val task: Deferred<CatalogRelease>)
    private var refresh: Refresh? = null
    @Volatile private var current: Verified? = null
    private var lastCheck: Long? = null
    private var lastFailure: Long? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transfers = mutableMapOf<Transfer, Flight>()
    private val writeLock = Mutex()

    @Serializable
    private data class Document(val payload: Payload)

    @Serializable
    private data class Payload(
        val expiresAt: String,
        val datasets: JsonObject,
        val resources: JsonObject,
        val objectBase: String = STANDARD_BASE,
        val verifiedAt: JsonObject = JsonObject(emptyMap())
    )

    private data class Verified(
        val release: CatalogRelease,
        val issued: Long,
        val expires: Long,
        val digest: String,
        val base: String
    ) {
        fun valid(date: Long) = date in issued until expires

        fun permits(candidate: Verified) = candidate.release.configVersion > release.configVersion ||
            (candidate.release.configVersion == release.configVersion && candidate.digest == digest)
    }

    // An expired envelope still pins its body. The floor lives outside purgeable object storage.
    @Serializable
    private data class Checkpoint(val version: Long, val digest: String, val checked: Long, val etag: String?) {
        fun matches(value: Verified) = version == value.release.configVersion && digest == value.digest
        fun permits(value: Verified) = value.release.configVersion > version || matches(value)
    }

    private fun timestamp(value: String): Long {
        val instant = Instant.parse(value)
        require(value.length == 20 && instant.toString() == value)
        return instant.toEpochMilli()
    }

    private fun references(values: JsonObject): Map<String, CatalogObject> = values.mapValues { (_, item) ->
        // kotlinx.serialization otherwise also accepts quoted integer strings.
        val fields = item.jsonObject
        require((fields["bytes"] as? JsonPrimitive)?.isString == false)
        require((fields["count"] as? JsonPrimitive)?.isString != true)
        json.decodeFromJsonElement<CatalogObject>(item).also { require(it.isValid && it.ext == "json") }
    }

    private fun verify(data: ByteArray): Verified {
        val envelope = SignedEnvelopeVerifier.verify(data, mapOf("c1" to key), "catalog")
            ?: throw IOException("Invalid catalog signature")
        require(envelope.header.schemaVersion == 1)
        val payload = json.decodeFromString<Document>(envelope.rawSignedData.decodeToString()).payload
        val issued = timestamp(requireNotNull(envelope.header.issuedAt))
        val expires = timestamp(payload.expiresAt)
        require(issued < expires && (payload.objectBase == STANDARD_BASE || payload.objectBase == ASSETS_BASE))
        val times = payload.verifiedAt.mapValues { (name, value) ->
            require(name in payload.datasets && value is JsonPrimitive && !value.isString)
            value.content.toLong().also { require(it in 1L..(issued / 1000L)) }
        }
        val release = CatalogRelease(envelope.header.configVersion, references(payload.datasets),
            references(payload.resources), expires, times)
        return Verified(release, issued, expires, catalogDigest(envelope.rawSignedData), payload.objectBase)
    }

    // Never hold the admission lock during disk, signature or network work.
    // The supervisor owns the job, so cancelling a waiter cannot cancel shared I/O.
    suspend fun release(force: Boolean = false): CatalogRelease {
        while (true) {
            currentCoroutineContext().ensureActive()
            val flight = refreshLock.withLock {
                refresh?.let { return@withLock it }
                val date = now()
                val freshness = if (force) COALESCE_MS else FRESH_MS
                val value = current
                if (value != null && value.valid(date) && lastCheck?.let { date - it in 0 until freshness } == true) {
                    return value.release
                }
                if (lastFailure?.let { date - it in 0 until COALESCE_MS } == true) {
                    throw IOException("Catalog temporarily unavailable")
                }
                val task = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        loadRelease(force)
                    } finally {
                        refreshLock.withLock { refresh = null }
                    }
                }
                Refresh(force, task).also {
                    refresh = it
                    task.start()
                }
            }
            val result = flight.task.await()
            // A forced caller may have joined a disk-only lookup. Apply its own
            // freshness rule once that lookup publishes its last successful check.
            if (!force || flight.force) return result
        }
    }

    // OkHttp 4 reports truncated HTTP/1 bodies as ProtocolException and HTTP/2
    // resets as a private IOException subtype. Match only known transport errors.
    private fun IOException.interruptedTransfer(): Boolean = when (this) {
        is SocketTimeoutException, is EOFException -> true
        is SocketException -> message != "Socket closed" && message != "Canceled"
        is SSLException, is InterruptedIOException -> false
        is ProtocolException -> message == "unexpected end of stream"
        else -> when (message) {
            "stream was reset: REFUSED_STREAM", "stream was reset: INTERNAL_ERROR",
            "Connection reset", "Connection reset by peer", "unexpected end of stream" -> true
            else -> cause is EOFException && message?.startsWith("unexpected end of stream on ") == true
        }
    }

    // Only the first manifest can wait for network access. Keep that recovery
    // and the ordinary interrupted-transfer retry mutually exclusive.
    private suspend fun readRemote(url: String, tag: String?, limit: Int, firstLoad: Boolean = false): CatalogResponse {
        var retries = 0
        while (true) {
            val attempt = System.nanoTime()
            try {
                return fetch(url, tag, limit)
            } catch (e: IOException) {
                val elapsed = System.nanoTime() - attempt
                // Socket permission failures can surface as an IOException wrapping a platform denial.
                val reason = e.message.orEmpty()
                if (e.cause is SecurityException || "EACCES" in reason || "EPERM" in reason ||
                    "Permission denied" in reason || "Operation not permitted" in reason) throw e
                if (firstLoad && elapsed < TimeUnit.SECONDS.toNanos(1) &&
                    (e is UnknownHostException || e is NoRouteToHostException)) {
                    if (retries >= STARTUP_DELAYS_MS.size) throw e
                    // A late wake still gets one attempt. Never catch up missed deadlines in a burst.
                    startupWait(STARTUP_DELAYS_MS[retries++])
                    currentCoroutineContext().ensureActive()
                    continue
                }
                if (retries != 0 || (!url.endsWith(".json") && !url.endsWith(".zip")) ||
                    !e.interruptedTransfer() || elapsed >= TimeUnit.SECONDS.toNanos(60)) throw e
                delay(600)
                return fetch(url, tag, limit)
            }
        }
    }

    private suspend fun loadRelease(force: Boolean): CatalogRelease {
        val date = now()
        val freshness = if (force) COALESCE_MS else FRESH_MS
        val value = current
        val checkpoint = runCatching {
            json.decodeFromString<Checkpoint>(checkpointFile.readBounded(4096).decodeToString())
        }.getOrNull()
        val disk = runCatching { verify(envelopeFile.readBounded(ENVELOPE_LIMIT)) }.getOrNull()
        var tag: String? = null
        if (disk != null && checkpoint != null && checkpoint.matches(disk) && value?.permits(disk) != false &&
            disk.valid(date)) {
            if (date - checkpoint.checked in 0 until freshness) {
                current = disk
                lastCheck = checkpoint.checked
                return disk.release
            }
            tag = safeETag(checkpoint.etag)
        }

        try {
            val firstLoad = value == null && lastFailure == null && disk == null && checkpoint == null
            val response = readRemote(MANIFEST, tag, ENVELOPE_LIMIT, firstLoad)
            val next = when {
                response.status == 200 -> verify(response.data)
                // The cached envelope was reverified immediately before sending its bound validator.
                response.status == 304 && tag != null && disk != null -> disk
                else -> throw IOException("Invalid catalog response")
            }
            val checked = now()
            if (!next.valid(checked) || checkpoint?.permits(next) == false ||
                disk?.permits(next) == false || value?.permits(next) == false) {
                throw IOException("Expired or conflicting catalog")
            }
            val etag = safeETag(response.etag) ?: tag.takeIf { response.status == 304 }
            val record = Checkpoint(next.release.configVersion, next.digest, checked, etag)
            if (response.status == 200) envelopeFile.writeAtomic(response.data)
            checkpointFile.writeAtomic(json.encodeToString(record).encodeToByteArray())
            current = next
            lastCheck = checked
            lastFailure = null
            return next.release
        } catch (error: Exception) {
            lastFailure = now()
            throw error
        }
    }

    private fun safeETag(value: String?) = value?.takeIf { it.length in 1..512 && it.all { c -> c.code in 33..126 } }

    suspend fun dataset(key: String, release: CatalogRelease): ByteArray {
        val ref = release.datasets[key]
        val expires = release.expiresAt
        if (ref == null || ref.ext != "json" || expires == null || expires <= now()) {
            throw IOException("Dataset unavailable")
        }
        val bytes = data(ref)
        if (expires <= now()) throw IOException("Catalog expired during transfer")
        return bytes
    }

    private data class Transfer(val url: String, val bytes: Int, val cache: Boolean)

    private class Flight(val task: Deferred<ByteArray>) {
        @Volatile var shared = false
    }

    suspend fun data(ref: CatalogObject, cache: Boolean = true): ByteArray = withContext(Dispatchers.IO) {
        require(ref.isValid)
        val name = ref.sha256 + "." + ref.ext
        val transfer = Transfer((current?.base ?: STANDARD_BASE) + name, ref.bytes, cache && ref.ext == "json")
        val flight = synchronized(transfers) {
            transfers[transfer]?.let {
                it.shared = true
                return@synchronized it
            }
            val task = scope.async(start = CoroutineStart.LAZY) {
                try {
                    load(transfer, ref, File(objects, name))
                } finally {
                    // Close admission before publishing the mutable buffer to any caller.
                    synchronized(transfers) { transfers.remove(transfer) }
                }
            }
            Flight(task).also {
                transfers[transfer] = it
                task.start()
            }
        }
        val bytes = flight.task.await()
        return@withContext if (flight.shared) bytes.copyOf() else bytes
    }

    private suspend fun load(transfer: Transfer, ref: CatalogObject, file: File): ByteArray {
        if (transfer.cache) {
            val local = runCatching { file.readBounded(ref.bytes, exact = true) }.getOrNull()
            if (local != null && ref.matches(local)) return local
        }
        val response = readRemote(transfer.url, null, ref.bytes)
        if (response.status != 200 || !ref.matches(response.data)) throw IOException("Invalid catalog object")
        if (transfer.cache) {
            try {
                writeLock.withLock {
                    file.writeAtomic(response.data)
                    var total = 0L
                    objects.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }
                        ?.forEach {
                            total += it.length()
                            if (total > 128L * MIB) it.delete()
                        }
                }
            } catch (_: IOException) { /* Object caching is optional. */ }
        }
        return response.data
    }

    private fun File.readBounded(limit: Int, exact: Boolean = false): ByteArray {
        if (length() > limit || (exact && length() != limit.toLong())) throw IOException("Invalid catalog file size")
        return source().buffer().use { it.readCatalogBytes(limit, exact) }
    }

    private fun File.writeAtomic(data: ByteArray) {
        val dir = requireNotNull(parentFile)
        dir.mkdirs()
        val temporary = File.createTempFile("catalog-", ".tmp", dir)
        try {
            temporary.writeBytes(data)
            Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}

internal fun BufferedSource.readCatalogBytes(limit: Int, exact: Boolean = false, declared: Long = -1L): ByteArray {
    // Do not retain both a full Okio buffer and a second 64 MiB pack.
    if (exact) {
        val bytes = ByteArray(limit)
        var offset = 0
        while (offset < limit) {
            val read = read(bytes, offset, limit - offset)
            if (read == -1) {
                // Clean EOF without a promised wire length is a complete but
                // wrong-sized object, not evidence of a broken connection.
                if (declared == limit.toLong()) throw EOFException()
                throw IOException("Invalid catalog object length")
            }
            offset += read
        }
        if (!exhausted()) throw IOException("Oversized catalog object")
        return bytes
    }
    if (request(limit + 1L)) throw IOException("Oversized catalog response")
    val bytes = readByteArray()
    if (declared > bytes.size) throw EOFException()
    return bytes
}

internal fun Response.readCatalogResponse(limit: Int, exact: Boolean): CatalogResponse {
    val tag = header("ETag")
    if (code != 200) return CatalogResponse(code, etag = tag)
    // OkHttp transparently decodes gzip and removes the encoded length in that case.
    val content = body ?: throw IOException("Missing catalog response")
    val length = content.contentLength()
    if (length > limit || (exact && length >= 0 && length != limit.toLong())) {
        throw IOException("Invalid catalog response length")
    }
    return CatalogResponse(200, content.source().readCatalogBytes(limit, exact, length), tag)
}

private object CatalogHTTP {
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    // A slow ZIP on a multiplexed connection stalled unrelated metadata reads
    // on-device. Packs are serial and can reuse one dedicated HTTPS connection.
    private val packClient by lazy {
        client.newBuilder()
            .connectionPool(ConnectionPool(1, 2, TimeUnit.MINUTES))
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    fun get(url: String, etag: String?, limit: Int): CatalogResponse {
        val request = Request.Builder().url(url)
        if (etag != null) request.header("If-None-Match", etag)
        val transport = if (url.endsWith(".zip")) packClient else client
        transport.newCall(request.build()).execute().use { response ->
            return response.readCatalogResponse(limit, exact = url != MANIFEST)
        }
    }
}
