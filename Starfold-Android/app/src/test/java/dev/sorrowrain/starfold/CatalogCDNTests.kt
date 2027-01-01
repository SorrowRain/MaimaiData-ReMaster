package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.CatalogCDNClient
import dev.sorrowrain.starfold.services.CatalogObject
import dev.sorrowrain.starfold.services.CatalogRelease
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
import kotlinx.coroutines.CoroutineStart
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
        offlineFor: Long = 0, onWait: suspend (Long) -> Unit = {}, onClockRead: () -> Unit = {},
        beforeResponse: () -> Unit = {}
    ): CatalogCDNClient {
        val onlineAt = time + offlineFor
        return CatalogCDNClient(
            File(folder.root, "state"), File(folder.root, "objects"),
            key = Base64.getEncoder().encodeToString(signer.public.encoded), now = {
                onClockRead()
                time
            },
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
        length: JsonPrimitive = JsonPrimitive(3), keyId: String = "c1", verifiedAt: JsonElement? = null,
        datasets: JsonObject? = null, patches: JsonElement? = null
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
                if (patches != null) put("patches", patches)
                put("datasets", datasets ?: buildJsonObject {
                    put("songs", ref)
                    put("future", ref)
                })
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

    private inner class PatchSample(old: String = "", replacement: String = "新🌟") {
        val prefix = ("[\"" + "星".repeat(900)).encodeToByteArray()
        val suffix = "曲\"]".encodeToByteArray()
        val base = prefix + old.encodeToByteArray() + suffix
        val target = prefix + replacement.encodeToByteArray() + suffix
        val first = """{"start":0,"length":${prefix.size}}"""
        val last = """{"start":${base.size - suffix.size},"length":${suffix.size}}"""
        val literal = """{"data":"${Base64.getEncoder().encodeToString(replacement.encodeToByteArray())}"}"""
        val ops = if (replacement.isEmpty()) "$first,$last" else "$first,$literal,$last"
        fun document(operations: String) = """{"schemaVersion":1,"ops":[$operations]}""".encodeToByteArray()
        val patch = document(ops)
        fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        fun ref(data: ByteArray) = buildJsonObject {
            put("sha256", sha(data))
            put("bytes", data.size)
            put("ext", "json")
        }
        fun hint(raw: ByteArray) = buildJsonObject {
            put("schemaVersion", 1)
            put("base", ref(base))
            put("targetSha256", sha(target))
            put("patch", ref(raw))
        }
        fun file(data: ByteArray) = File(folder.root, "objects/" + sha(data) + ".json")
        fun seed(contents: ByteArray = base) {
            file(base).parentFile!!.mkdirs()
            file(base).writeBytes(contents)
        }
        fun manifest(raw: ByteArray = patch, hints: JsonElement? = null): ByteArray {
            val keys = listOf("songs", "aliases", "plate", "zetaraku", "dxrating", "stats", "music")
            val datasets = JsonObject(keys.associateWith { ref(target) })
            return signed(version = ++patchVersion, base = assets, datasets = datasets,
                patches = hints ?: buildJsonObject {
                    put("songs", hint(raw))
                    put("plate", false)
                })
        }

        suspend fun prepare(client: CatalogCDNClient, raw: ByteArray = patch, hints: JsonElement? = null): CatalogRelease {
            time += 16_000
            requests.clear()
            file(target).delete()
            responses.add(CatalogResponse(200, manifest(raw, hints)))
            return client.release(force = true)
        }
    }

    private var patchVersion = 10

    @Test fun patchInsertsReplacesDeletesAndCachesOnlyVerifiedTarget() = runBlocking {
        for (sample in listOf(PatchSample(), PatchSample("旧", "新"), PatchSample("旧", ""))) {
            sample.seed()
            sample.prepare(newClient())
            val client = newClient()
            val release = client.release()
            responses.add(CatalogResponse(200, sample.patch))
            assertArrayEquals(sample.target, client.dataset("songs", release))
            assertArrayEquals(sample.target, sample.file(sample.target).readBytes())
            assertTrue(!sample.file(sample.patch).exists())
            assertArrayEquals(sample.target, newClient().dataset("songs", release))
            assertEquals(2, requests.size)
            assertEquals(Triple(assets + sample.sha(sample.patch) + ".json", null, sample.patch.size), requests.last())
        }
    }

    @Test fun patchNeedsAnExactLocalBaseAndToleratesTargetWriteFailure() = runBlocking {
        val sample = PatchSample()
        for (scenario in listOf("missing", "corrupt", "unwritable")) {
            val client = newClient()
            val release = sample.prepare(client)
            val blocked = scenario == "unwritable"
            if (blocked) {
                sample.seed()
                val path = sample.file(sample.target)
                path.mkdirs()
                File(path, "marker").writeBytes(byteArrayOf(1))
            } else if (scenario == "corrupt") {
                sample.seed(ByteArray(sample.base.size))
            }
            val expected = if (blocked) sample.patch else sample.target
            responses.add(CatalogResponse(200, expected))
            assertArrayEquals(sample.target, client.dataset("songs", release))
            assertEquals(2, requests.size)
            assertEquals(assets + sample.sha(expected) + ".json", requests.last().first)
        }
    }

    @Test fun invalidPatchHintsLeaveFullDatasetUsable() = runBlocking {
        val sample = PatchSample()
        sample.seed()
        val good = sample.hint(sample.patch)
        val invalid = listOf(
            "schemaVersion" to JsonPrimitive(true), "targetSha256" to JsonPrimitive(sample.sha(sample.base)),
            "base" to sample.ref(sample.target), "base" to sample.ref(sample.patch),
            "patch" to sample.ref(sample.target),
            "patch" to JsonObject(sample.ref(sample.patch) + ("count" to JsonPrimitive(1))),
            "patch" to JsonObject(sample.ref(sample.patch) + ("bytes" to JsonPrimitive(sample.target.size))),
            "patch" to JsonObject(sample.ref(sample.patch) + ("sha256" to JsonPrimitive("../bad")))
        )
        val cases = listOf(
            "songs" to JsonPrimitive(false), "stats" to JsonObject(mapOf("stats" to good)),
            "music" to JsonObject(mapOf("music" to good))
        ) + invalid.map { "songs" to JsonObject(mapOf("songs" to JsonObject(good + it))) }
        for ((key, hints) in cases) {
            val client = newClient()
            val release = sample.prepare(client, hints = hints)
            responses.add(CatalogResponse(200, sample.target))
            assertArrayEquals(sample.target, client.dataset(key, release))
            assertEquals(2, requests.size)
            assertEquals(assets + sample.sha(sample.target) + ".json", requests.last().first)
        }
    }

    @Test fun badPatchBytesAndInstructionsFallBackToSignedTarget() = runBlocking {
        val sample = PatchSample()
        sample.seed()
        val split = (0 until 64).joinToString(",") { """{"start":$it,"length":1}""" }
        val bad = with(sample) {
            listOf(
                "", first, "$ops,$last",
                """{"start":0,"length":9223372036854775807}""",
                """{"start":9223372036854775807,"length":1}""",
                """{"start":-1,"length":1}""",
                """{"start":0.0,"length":${prefix.size}},$literal,$last""",
                """{"start":"0","length":${prefix.size}},$literal,$last""",
                """{"start":0,"length":0},$ops""",
                """{"start":0,"length":${prefix.size},"data":""},$literal,$last""",
                // Repeating a star and accepting noncanonical Base64 could still reproduce the exact target.
                """{"start":0,"length":5},{"start":2,"length":${prefix.size - 5}},$literal,$last""",
                """$first,{"data":"5paw8J+Mnw"},$last""",
                """$first,{"data":"5paw8J+Mnx=="},$last""",
                """$first,{"data":""},$literal,$last""",
                """$first,{"data":"MTIzNDU2Nw=="},$last""",
                """$split,{"start":64,"length":${prefix.size - 64}},$literal,$last"""
            )
        }
        for (raw in bad.map(sample::document) + listOf(byteArrayOf(-1), sample.patch)) {
            val client = newClient()
            val release = sample.prepare(client, raw)
            responses.add(CatalogResponse(200, if (raw.contentEquals(sample.patch)) ByteArray(raw.size) else raw))
            responses.add(CatalogResponse(200, sample.target))
            assertArrayEquals(sample.target, client.dataset("songs", release))
            assertEquals(listOf(raw, sample.target).map { assets + sample.sha(it) + ".json" },
                requests.drop(1).map { it.first })
            assertArrayEquals(sample.target, sample.file(sample.target).readBytes())
        }
    }

    @Test fun patchDoesNotRetryOrBypassCancellationExpiryOrFullHash() = runBlocking {
        val sample = PatchSample()
        sample.seed()
        for (scenario in listOf("timeout", "cancel", "badFull", "expired")) {
            val client = newClient()
            val release = sample.prepare(client)
            when (scenario) {
                "timeout" -> {
                    failures.add(java.net.SocketTimeoutException())
                    responses.add(CatalogResponse(200, sample.target))
                    assertArrayEquals(sample.target, client.dataset("songs", release))
                }
                "cancel" -> {
                    failures.add(java.util.concurrent.CancellationException())
                    val failure = runCatching { client.dataset("songs", release) }.exceptionOrNull()
                    assertTrue(failure is java.util.concurrent.CancellationException)
                }
                "expired" -> {
                    responses.add(CatalogResponse(200, sample.patch))
                    elapsed = 14L * 86_400_000
                    rejects { client.dataset("songs", release) }
                }
                else -> {
                    responses.add(CatalogResponse(404))
                    responses.add(CatalogResponse(200, ByteArray(sample.target.size)))
                    rejects { client.dataset("songs", release) }
                    assertTrue(!sample.file(sample.target).exists())
                }
            }
            val expected = if (scenario == "timeout" || scenario == "badFull") listOf(sample.patch, sample.target)
                else listOf(sample.patch)
            assertEquals(expected.map { assets + sample.sha(it) + ".json" }, requests.drop(1).map { it.first })
        }
    }

    @Test fun expiredPatchFailureSkipsFullRequest() = checkPatchExpiry(shared = false)

    @Test fun expiredPatchFailureStillServesValidSharedPin() = checkPatchExpiry(shared = true)

    @Test fun expiredFallbackSkipsRetry() = checkPatchExpiry(shared = false, interrupted = true)

    @Test fun expiredFallbackRetryCanServeFreshPin() = checkPatchExpiry(shared = true, interrupted = true)

    private fun checkPatchExpiry(shared: Boolean, interrupted: Boolean = false) = runBlocking(Dispatchers.IO) {
        val sample = PatchSample()
        sample.seed()
        val loader = newClient()
        val datasets = JsonObject(mapOf("songs" to sample.ref(sample.target)))
        val hints = JsonObject(mapOf("songs" to sample.hint(sample.patch)))
        responses.add(CatalogResponse(200, signed(base = assets, expires = "2030-01-01T00:00:20Z",
            datasets = datasets, patches = hints)))
        val old = loader.release()
        time += 16_000
        responses.add(CatalogResponse(200, signed(version = 11, base = assets, datasets = datasets, patches = hints)))
        val fresh = loader.release(force = true)

        // A newer manifest alone must not extend the old request. Only an actual join can.
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val client = newClient {
            if (started.complete(Unit)) assertTrue(gate.await(10, TimeUnit.SECONDS))
            if (interrupted && requests.size == 3) {
                time += 4_000
                failures.add(SocketException())
            }
        }
        client.release()
        responses.add(CatalogResponse(404))
        responses.add(CatalogResponse(200, sample.target))
        elapsed = if (interrupted) 0 else 4_000
        val first = async { rejects { client.dataset("songs", old) } }
        val second = try {
            withTimeout(3_000) { started.await() }
            // On the same IO dispatcher this enters the existing flight before releasing the patch.
            if (shared) async(start = CoroutineStart.UNDISPATCHED) { client.dataset("songs", fresh) } else null
        } finally {
            gate.countDown()
        }
        if (second != null) assertArrayEquals(sample.target, second.await())
        first.await()
        val expected = mutableListOf(sample.patch)
        if (interrupted) expected.add(sample.target)
        if (shared) expected.add(sample.target)
        assertEquals(expected.map { assets + sample.sha(it) + ".json" }, requests.drop(2).map { it.first })
        assertEquals(shared, sample.file(sample.target).exists())
    }

    @Test fun expiredPackNeverStartsOrRetriesAnObjectRequest() = runBlocking {
        val limit = time + 2_000
        val pack = CatalogObject(digest, bytes.size, "zip")
        val client = newClient { time += 2_000 }
        failures.add(SocketException())
        responses.add(CatalogResponse(200, bytes))
        repeat(2) { rejects { client.data(pack, cache = false, expires = limit) } }
        assertEquals(1, requests.size)
    }

    @Test fun cancelledPatchMissSkipsFullAndAllowsNewPatch() = checkCancelledPatchMiss(joined = false)

    @Test fun cancelledPatchMissStillServesReplacementSubscriber() = checkCancelledPatchMiss(joined = true)

    private fun checkCancelledPatchMiss(joined: Boolean) = runBlocking(Dispatchers.IO) {
        val sample = PatchSample()
        sample.seed()
        val release = sample.prepare(newClient())
        val started = CompletableDeferred<Unit>()
        val checked = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val client = newClient(onClockRead = {
            if (synchronized(requests) { requests.size == 2 }) checked.complete(Unit)
        }) {
            if (started.complete(Unit)) assertTrue(gate.await(10, TimeUnit.SECONDS))
        }
        client.release()
        responses.add(CatalogResponse(404))
        responses.add(CatalogResponse(200, if (joined) sample.target else sample.patch))
        val first = async { client.dataset("songs", release) }
        val second = try {
            withTimeout(3_000) { started.await() }
            first.cancel()
            // Enter the existing flight on the same IO dispatcher before releasing the 404.
            if (joined) async(start = CoroutineStart.UNDISPATCHED) { client.dataset("songs", release) } else null
        } finally {
            gate.countDown()
        }
        // The clock is read inside admission. A later caller must start a new patch.
        withTimeout(3_000) { checked.await() }
        val result = second?.await() ?: client.dataset("songs", release)
        withTimeout(2_000) { first.join() }
        assertTrue(first.isCancelled)
        assertArrayEquals(sample.target, result)
        val expected = listOf(sample.patch, if (joined) sample.target else sample.patch)
        assertEquals(expected.map { assets + sample.sha(it) + ".json" }, requests.drop(1).map { it.first })
    }

    @Test fun patchSharesTargetFlightAcrossCancelledWaiter() = runBlocking {
        val sample = PatchSample()
        sample.seed()
        val release = sample.prepare(newClient())
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val client = newClient {
            started.complete(Unit)
            assertTrue(gate.await(10, TimeUnit.SECONDS))
        }
        client.release()
        responses.add(CatalogResponse(200, sample.patch))
        val first = async(Dispatchers.Default) { client.dataset("songs", release) }
        val second = try {
            withTimeout(3_000) { started.await() }
            withTimeout(2_000) { first.cancelAndJoin() }
            assertTrue(first.isCancelled)
            async(Dispatchers.Default) { client.dataset("songs", release) }
        } finally {
            gate.countDown()
        }
        assertArrayEquals(sample.target, second.await())
        assertEquals(2, requests.size)
        assertEquals(assets + sample.sha(sample.patch) + ".json", requests.last().first)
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
