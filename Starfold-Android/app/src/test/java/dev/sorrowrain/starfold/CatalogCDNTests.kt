package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.CatalogCDNClient
import dev.sorrowrain.starfold.services.CatalogObject
import dev.sorrowrain.starfold.services.CatalogResponse
import dev.sorrowrain.starfold.services.readCatalogBytes
import dev.sorrowrain.starfold.services.readCatalogResponse
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketException
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogCDNTests {
    @get:Rule val folder = TemporaryFolder()
    private val bytes = "[1]".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val standard = "https://edge.0xsr.dev/v1/catalog/objects/"
    private val assets = "https://assets.0xsr.dev/v1/catalog/objects/"
    private val signer = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()
    private val requests = mutableListOf<Triple<String, String?, Int>>()
    private val responses = ArrayDeque<CatalogResponse>()
    private val failures = ArrayDeque<Exception>()
    private val startupDelays = mutableListOf<Long>()
    private var time = 1_893_456_000_000L
    private var elapsed = 0L

    private fun newClient(
        offlineFor: Long = 0, onWait: suspend (Long) -> Unit = {}, beforeResponse: () -> Unit = {}
    ): CatalogCDNClient {
        val onlineAt = time + offlineFor
        return CatalogCDNClient(
            File(folder.root, "state"), File(folder.root, "objects"),
            key = Base64.getEncoder().encodeToString(signer.public.encoded), now = { time },
            startupWait = {
                startupDelays.add(it)
                time += it
                onWait(it)
            }
        ) { url, tag, limit ->
            beforeResponse()
            synchronized(requests) {
                requests.add(Triple(url, tag, limit))
                if (time < onlineAt) throw UnknownHostException()
                if (failures.isNotEmpty()) throw failures.removeFirst()
                time += elapsed
                responses.removeFirst()
            }
        }
    }

    private fun signed(
        version: Int = 10, base: String? = null, audience: String = "catalog", schema: Int = 1,
        issued: String = "2030-01-01T00:00:00Z", expires: String = "2030-01-15T00:00:00Z",
        length: JsonPrimitive = JsonPrimitive(3), keyId: String = "c1", verifiedAt: JsonElement? = null
    ): ByteArray {
        val ref = buildJsonObject {
            put("sha256", digest)
            put("bytes", length)
            put("ext", "json")
            put("count", 1)
            put("extra", true)
        }
        val body = buildJsonObject {
            put("audience", audience)
            put("schemaVersion", schema)
            put("configVersion", version)
            put("issuedAt", issued)
            putJsonObject("payload") {
                put("expiresAt", expires)
                if (base != null) put("objectBase", base)
                if (verifiedAt != null) put("verifiedAt", verifiedAt)
                putJsonObject("datasets") {
                    put("songs", ref)
                    put("future", ref)
                }
                putJsonObject("resources") { put("jacket", ref) }
            }
        }.toString().encodeToByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(signer.private)
            update("remaidata-v1\n".encodeToByteArray())
            update(body)
            sign()
        }
        return buildJsonObject {
            put("keyId", keyId)
            put("signed", Base64.getEncoder().encodeToString(body))
            put("signature", Base64.getEncoder().encodeToString(signature))
        }.toString().encodeToByteArray()
    }

    private suspend fun rejects(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected rejection")
        } catch (_: Exception) {}
    }

    @Test fun cancellationLeavesSharedManifestAndObjectAlive() = runBlocking {
        for (manifest in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val gate = CountDownLatch(1)
            val client = newClient {
                started.complete(Unit)
                assertTrue(gate.await(10, TimeUnit.SECONDS))
            }
            responses.add(CatalogResponse(200, if (manifest) signed() else bytes))
            val ref = CatalogObject(digest, bytes.size, "json")
            suspend fun read() {
                if (manifest) assertEquals(10L, client.release().configVersion)
                else assertArrayEquals(bytes, client.data(ref))
            }
            val first = async(Dispatchers.Default) { read() }
            val other = try {
                withTimeout(3_000) { started.await() }
                withTimeout(2_000) { first.cancelAndJoin() }
                assertTrue(first.isCancelled)
                async(Dispatchers.Default) { read() }
            } finally {
                gate.countDown()
            }
            other.await()
            assertEquals(if (manifest) 1 else 2, requests.size)
        }
    }

    @Test fun firstManifestStopsWaitingAsSoonAsOnline() = runBlocking {
        failures.add(UnknownHostException())
        responses.add(CatalogResponse(200, signed()))
        newClient().release()
        assertEquals(2, requests.size)
        assertEquals(listOf(2_000L), startupDelays)
    }

    @Test fun firstManifestSharesRecoveryUntilNetworkPermissionArrives() = runBlocking {
        responses.add(CatalogResponse(200, signed()))
        val client = newClient(offlineFor = 25_000)
        val releases = listOf(async { client.release() }, async { client.release() },
            async { client.release(force = true) }).awaitAll()
        assertEquals(listOf(10L, 10L, 10L), releases.map { it.configVersion })
        assertEquals(5, requests.size)
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L), startupDelays)
    }

    @Test fun lateWakeStillRunsPendingManifestRequest() = runBlocking {
        responses.add(CatalogResponse(200, signed()))
        val client = newClient(offlineFor = 25_000, onWait = {
            if (it == 8_000L) time += 21_000 // Wake at 35s instead of 14s.
        })
        client.release()
        assertEquals(4, requests.size)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), startupDelays)
    }

    @Test fun cancelledStartupWaitStopsBeforeAnotherRequest() = runBlocking {
        failures.add(NoRouteToHostException())
        val client = newClient(onWait = { currentCoroutineContext().cancel() })
        val failure = runCatching { client.release() }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertEquals(1, requests.size)
        assertEquals(listOf(2_000L), startupDelays)
    }

    @Test fun offlineStartupBudgetIsNotRenewedAfterFailureCooldown() = runBlocking {
        val client = newClient(offlineFor = 60_000)
        rejects { client.release() }
        rejects { client.release(force = true) }
        assertEquals(5, requests.size)
        time += 15_000
        rejects { client.release() }
        assertEquals(6, requests.size)
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L), startupDelays)
    }

    @Test fun eitherDiskBaselineSkipsStartupWait() = runBlocking {
        for (removed in listOf("manifest.json", "checkpoint.json")) {
            val before = requests.size
            responses.add(CatalogResponse(200, signed()))
            newClient().release()
            assertTrue(File(folder.root, "state/$removed").delete())
            failures.add(UnknownHostException())
            rejects { newClient().release() }
            assertEquals(before + 2, requests.size)
            assertTrue(startupDelays.isEmpty())
        }
    }

    @Test fun firstManifestDoesNotRetryOtherFailuresOrStackRetries() = runBlocking {
        for (error in listOf(java.util.concurrent.CancellationException(), IOException("Canceled"),
            SecurityException(), SocketException("Permission denied"), SocketException("socket failed: EPERM"),
            UnknownHostException("EACCES (Permission denied)"),
            javax.net.ssl.SSLException("untrusted"), ProtocolException("invalid length"), IOException("offline"))) {
            val before = requests.size
            failures.add(error)
            rejects { newClient().release() }
            assertEquals(before + 1, requests.size)
            assertTrue(startupDelays.isEmpty())
        }
        val before = requests.size
        failures.addAll(listOf(UnknownHostException(), EOFException()))
        rejects { newClient().release() }
        assertEquals(before + 2, requests.size)
        assertEquals(listOf(2_000L), startupDelays)
    }

    @Test fun interruptedMetadataAndPacksRetryOnceInsideTransfer() = runBlocking {
        val attempts = AtomicInteger()
        val client = newClient { if (attempts.incrementAndGet() == 1) throw java.net.SocketTimeoutException() }
        responses.add(CatalogResponse(200, bytes))
        val pack = CatalogObject(digest, bytes.size, "zip")
        val results = listOf(async { client.data(pack) }, async { client.data(pack) }).awaitAll()
        results.forEach { assertArrayEquals(bytes, it) }
        assertEquals(2, attempts.get())
        for ((ext, error, limit) in listOf(
            Triple("json", SocketException(), 2),
            Triple("zip", EOFException(), 2),
            Triple("json", IOException("stream was reset: REFUSED_STREAM"), 2),
            Triple("json", IOException("stream was reset: INTERNAL_ERROR"), 2),
            Triple("json", IOException("stream was reset: CANCEL"), 1),
            Triple("json", IOException("Canceled"), 1),
            Triple("json", IOException("Invalid catalog response length"), 1),
            Triple("zip", ProtocolException("expected 3 bytes but received 4"), 1),
            Triple("zip", javax.net.ssl.SSLException("unexpected end of stream"), 1),
            Triple("zip", java.util.concurrent.CancellationException(), 1),
            Triple("webp", java.net.SocketTimeoutException(), 1),
            Triple("json", UnknownHostException(), 1),
            Triple("json", javax.net.ssl.SSLHandshakeException("untrusted"), 1)
        )) {
            val calls = AtomicInteger()
            val unavailable = newClient { calls.incrementAndGet(); throw error }
            rejects { unavailable.data(CatalogObject(digest, bytes.size, ext)) }
            assertEquals(limit, calls.get())
        }
    }

    @Test fun truncatedHttpBodyRetriesOnceWithFreshBytes() = runBlocking {
        // Only the injected test transport uses cleartext, bound to IPv4 loopback.
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val responder = async(Dispatchers.IO) {
                repeat(2) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (!reader.readLine().isNullOrEmpty()) { /* drain request headers */ }
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\n".encodeToByteArray())
                        out.write(if (index == 0) "[9".encodeToByteArray() else bytes)
                        out.flush()
                    }
                }
            }
            val transport = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()
            val request = Request.Builder().url("http://127.0.0.1:" + server.localPort + "/pack.zip").build()
            val calls = AtomicInteger()
            val client = CatalogCDNClient(File(folder.root, "state"), File(folder.root, "objects")) { _, _, limit ->
                calls.incrementAndGet()
                transport.newCall(request).execute().use { response ->
                    response.readCatalogResponse(limit, exact = true)
                }
            }
            assertArrayEquals(bytes, client.data(CatalogObject(digest, bytes.size, "zip")))
            responder.await()
            assertEquals(2, calls.get())
        }
    }

    @Test fun completeShortObjectAndHttpErrorsDoNotRetry() = runBlocking {
        val attempts = AtomicInteger()
        val short = newClient {
            attempts.incrementAndGet()
            Buffer().writeUtf8("[1").readCatalogBytes(3, exact = true)
        }
        val ref = CatalogObject(digest, bytes.size, "zip")
        rejects { short.data(ref) }
        assertEquals(1, attempts.get())

        val client = newClient()
        for (response in listOf(CatalogResponse(503), CatalogResponse(200, "[2]".encodeToByteArray()))) {
            responses.add(response)
            val before = requests.size
            rejects { client.data(ref) }
            assertEquals(before + 1, requests.size)
        }
    }

    @Test fun rejectedHeadersAreNotUserCancellation() {
        val request = Request.Builder().url("https://example.invalid/cover.zip").build()
        for (status in listOf(302, 404, 503, 200, 304)) {
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
                .code(status).body(ByteArray(400).toResponseBody()).build().use { response ->
                    if (status == 200) {
                        val failure = runCatching { response.readCatalogResponse(3, exact = true) }.exceptionOrNull()
                        assertEquals(IOException::class.java, failure?.javaClass)
                    } else {
                        val result = response.readCatalogResponse(3, exact = true)
                        assertEquals(status, result.status)
                        assertEquals(0, result.data.size)
                    }
                }
        }
    }

    @Test fun concurrentRefreshFailureHasOneRetryWindow() = runBlocking {
        val client = newClient()
        responses.add(CatalogResponse(503))
        List(24) { n ->
            async { rejects { client.release(force = n % 2 == 0) } }
        }.awaitAll()
        time += 14_000
        rejects { client.release(force = true) }
        assertEquals(1, requests.size)
        time += 1_000
        responses.add(CatalogResponse(200, signed()))
        assertEquals(10L, client.release().configVersion)
        assertEquals(2, requests.size)
    }

    @Test fun concurrentReleaseRevalidationAndPinnedDataset() = runBlocking {
        val client = newClient()
        responses.add(CatalogResponse(200, signed(base = assets), "\"v1\""))
        val release = coroutineScope {
            val first = async { client.release() }
            val second = async { client.release(force = true) }
            assertEquals(first.await(), second.await())
            first.await()
        }
        assertEquals(1, release.datasets["future"]?.count)
        assertEquals(1, requests.size)
        assertEquals("https://edge.0xsr.dev/v1/catalog/manifest.json", requests.first().first)
        time += 16_000
        val restarted = newClient()
        restarted.release()
        assertEquals(1, requests.size)
        responses.add(CatalogResponse(304))
        restarted.release(force = true)
        assertEquals("\"v1\"", requests.last().second)
        responses.add(CatalogResponse(200, bytes))
        coroutineScope {
            val a = async { restarted.dataset("songs", release) }
            val b = async { restarted.data(release.resources.getValue("jacket")) }
            assertArrayEquals(bytes, a.await())
            assertArrayEquals(bytes, b.await())
        }
        assertEquals(Triple(assets + digest + ".json", null, 3), requests.last())
        rejects { restarted.dataset("missing", release) }
        assertEquals(3, requests.size)
        time += 7_200_000
        responses.add(CatalogResponse(200, signed(version = 11, length = JsonPrimitive(4))))
        val newer = restarted.release()
        assertEquals(11L, newer.configVersion)
        assertEquals(4, newer.datasets.getValue("songs").bytes)
        assertArrayEquals(bytes, restarted.dataset("songs", release))
        assertEquals(4, requests.size)
    }

    @Test fun verifiedAtPreservesUnixSecondsAcrossCacheAndRevalidation() = runBlocking {
        val client = newClient()
        responses.add(CatalogResponse(200, signed()))
        assertTrue(client.release().verifiedAt.isEmpty())

        val cases = listOf(emptyMap(), mapOf("songs" to 1L), mapOf("songs" to 1_893_456_000L, "future" to 1_893_455_970L))
        for ((index, times) in cases.withIndex()) {
            time += 16_000
            val values = JsonObject(times.mapValues { JsonPrimitive(it.value) })
            responses.add(CatalogResponse(200, signed(version = 11 + index, verifiedAt = values), "\"ok\""))
            assertEquals(times, client.release(force = true).verifiedAt)
        }
        time += 16_000
        val restarted = newClient()
        val cached = restarted.release()
        assertEquals(cases.last(), cached.verifiedAt)
        responses.add(CatalogResponse(304))
        assertEquals(cached.verifiedAt, restarted.release(force = true).verifiedAt)
        assertEquals("\"ok\"", requests.last().second)
        assertEquals(5, requests.size)
    }

    @Test fun rejectsInvalidVerifiedAtWithoutReplacingManifest() = runBlocking {
        val client = newClient()
        val good = signed(verifiedAt = buildJsonObject { put("songs", 1_893_456_000L) })
        responses.add(CatalogResponse(200, good))
        client.release()
        val disk = File(folder.root, "state/manifest.json")
        fun songs(value: JsonElement) = buildJsonObject { put("songs", value) }
        val invalid = listOf(
            JsonNull, JsonArray(listOf(JsonPrimitive(1))), songs(JsonNull), songs(JsonPrimitive(true)),
            songs(JsonPrimitive("1")), songs(JsonPrimitive(1.5)), songs(JsonPrimitive(0)), songs(JsonPrimitive(-1)),
            songs(JsonPrimitive(1_893_456_001L)), songs(JsonPrimitive(1_893_456_000_000L)),
            buildJsonObject { put("jacket", 1) }, buildJsonObject {
                put("songs", 1)
                put("unknown", 2)
            }
        )
        for (value in invalid) {
            time += 16_000
            responses.add(CatalogResponse(200, signed(version = 11, verifiedAt = value)))
            rejects { client.release(force = true) }
            assertArrayEquals(good, disk.readBytes())
        }
        assertEquals(invalid.size + 1, requests.size)
    }

    @Test fun rejectsRollbackConflictsAndCorrupt304AcrossRestarts() = runBlocking {
        val good = signed()
        responses.add(CatalogResponse(200, good, "\"ok\""))
        newClient().release()
        val disk = File(folder.root, "state/manifest.json")
        for (invalid in listOf(signed(version = 9), signed(base = assets),
            signed(version = 11, issued = "2029-01-01T00:00:00Z", expires = "2030-01-01T00:00:00Z"))) {
            time += 16_000
            responses.add(CatalogResponse(200, invalid))
            rejects { newClient().release(force = true) }
            assertArrayEquals(good, disk.readBytes())
        }
        disk.writeText("corrupt")
        responses.add(CatalogResponse(304))
        rejects { newClient().release(force = true) }
        assertNull(requests.last().second)
        responses.add(CatalogResponse(200, signed(version = 9)))
        rejects { newClient().release(force = true) }
        responses.add(CatalogResponse(200, signed(), "\"ok\""))
        val repaired = newClient().release()
        time += 14L * 86_400_000
        responses.add(CatalogResponse(304))
        rejects { newClient().release() }
        assertNull(requests.last().second)
        rejects { newClient().dataset("songs", repaired) }
    }

    @Test fun expiryWhileRevalidating() = runBlocking {
        val client = newClient()
        responses.add(CatalogResponse(200, signed(expires = "2030-01-01T00:00:20Z"), "\"short\""))
        client.release()
        time += 16_000
        responses.add(CatalogResponse(304))
        elapsed = 4_000
        rejects { client.release(force = true) }
        assertEquals("\"short\"", requests.last().second)
        assertEquals(2, requests.size)
    }

    @Test fun expiryWhileReadingPinnedDataset() = runBlocking {
        val client = newClient()
        responses.add(CatalogResponse(200, signed(expires = "2030-01-01T00:00:20Z")))
        val release = client.release()
        time += 16_000
        responses.add(CatalogResponse(200, bytes))
        elapsed = 4_000
        rejects { client.dataset("songs", release) }
        assertEquals(2, requests.size)
    }

    @Test fun onlyCatalogV1AndAllowedObjectOrigins() = runBlocking {
        val client = newClient()
        val invalid = listOf(
            // Check the one-second clock boundary before advancing the fixture.
            signed(issued = "2030-01-01T00:00:01Z"), signed(audience = "config"), signed(schema = 2), signed(keyId = "k1"),
            signed(issued = "2030-01-01T00:00:00+00:00"),
            signed(expires = "invalid"), signed(length = JsonPrimitive("3")), signed(length = JsonPrimitive(33 * 1_048_576)),
            signed(base = "http://edge.0xsr.dev/v1/catalog/objects/"),
            signed(base = "https://assets.0xsr.dev@other.invalid/v1/catalog/objects/"),
            signed(base = standard + "../"), CatalogCDNTests().signed(), ByteArray(256 * 1024 + 1)
        )
        for (body in invalid) {
            responses.add(CatalogResponse(200, body))
            rejects { client.release() }
            rejects { client.release(force = true) }
            time += 16_000
        }
        assertEquals(invalid.size, requests.size)
        responses.add(CatalogResponse(200, signed(base = standard)))
        assertEquals(10L, client.release().configVersion)
    }

    @Test fun diskHashRepairBypassAndObjectBounds() = runBlocking {
        val client = newClient()
        val ref = CatalogObject(digest, 3, "json")
        for ((ext, mib) in mapOf("json" to 32, "zip" to 64, "png" to 12, "jpg" to 12, "webp" to 12)) {
            val limit = mib * 1_048_576
            assertTrue(CatalogObject(digest, limit, ext).isValid)
            rejects { client.data(CatalogObject(digest, limit + 1, ext)) }
        }
        for (bad in listOf(ref.copy(sha256 = digest.uppercase()), ref.copy(sha256 = "../"),
            ref.copy(bytes = 0), ref.copy(count = -1), ref.copy(ext = "json?x"))) {
            rejects { client.data(bad) }
        }
        assertTrue(requests.isEmpty())
        assertArrayEquals(bytes, Buffer().write(bytes).readCatalogBytes(3))
        rejects { Buffer().write(bytes).readCatalogBytes(2) }
        assertArrayEquals(bytes, Buffer().write(bytes).readCatalogBytes(3, exact = true))
        rejects { Buffer().write(bytes).readCatalogBytes(2, exact = true) }
        rejects { Buffer().write(bytes).readCatalogBytes(4, exact = true) }
        for (bad in listOf(CatalogResponse(302, bytes), CatalogResponse(200, "[2]".encodeToByteArray()),
            CatalogResponse(200, ByteArray(2)), CatalogResponse(200, ByteArray(4)))) {
            responses.add(bad)
            rejects { client.data(ref) }
        }
        responses.add(CatalogResponse(200, bytes))
        client.data(ref)
        assertEquals(standard + digest + ".json", requests.last().first)
        val disk = File(folder.root, "objects/" + digest + ".json")
        disk.writeText("[2]")
        responses.add(CatalogResponse(200, bytes))
        client.data(ref)
        assertArrayEquals(bytes, disk.readBytes())
        responses.add(CatalogResponse(404))
        rejects { client.data(ref, cache = false) }
        val image = ref.copy(ext = "webp")
        responses.add(CatalogResponse(200, bytes))
        client.data(image)
        responses.add(CatalogResponse(404))
        rejects { client.data(image) }
    }
}
