package dev.sorrowrain.starfold

import android.content.SharedPreferences
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.sorrowrain.starfold.bridges.AlbumQRReader
import dev.sorrowrain.starfold.views.PlayerQRInput
import dev.sorrowrain.starfold.models.ChannelBindingStatus
import dev.sorrowrain.starfold.models.DivingFishBinding
import dev.sorrowrain.starfold.models.DivingFishUploadRecordDTO
import dev.sorrowrain.starfold.models.LXNSBinding
import dev.sorrowrain.starfold.models.LXNSPlayer
import dev.sorrowrain.starfold.models.LXNSConfiguration
import dev.sorrowrain.starfold.models.LXNSScore
import dev.sorrowrain.starfold.models.LXNSUploadScoreDTO
import dev.sorrowrain.starfold.models.LXNSUploadScoresRequest
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.archiveLink
import dev.sorrowrain.starfold.models.earlierBatches
import dev.sorrowrain.starfold.models.confirmingLXNSPlayer
import dev.sorrowrain.starfold.models.recordBindingChange
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.ScoreAuthMethod
import dev.sorrowrain.starfold.models.ScoreProfile
import dev.sorrowrain.starfold.models.ScoreProfileSecret
import dev.sorrowrain.starfold.models.ScoreProvider
import dev.sorrowrain.starfold.models.SelfHostedBinding
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.models.SyncBackendRecordDTO
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.models.SyncPlan
import dev.sorrowrain.starfold.models.WritebackChannelStatus
import dev.sorrowrain.starfold.models.WritebackSummary
import dev.sorrowrain.starfold.services.AppAnnouncement
import dev.sorrowrain.starfold.services.AppBootstrapPhase
import dev.sorrowrain.starfold.services.BootstrapRequest
import dev.sorrowrain.starfold.services.BootstrapService
import dev.sorrowrain.starfold.services.CNDirectSyncEngine
import dev.sorrowrain.starfold.services.CNDirectSyncError
import dev.sorrowrain.starfold.services.DirectSyncRemoteConfig
import dev.sorrowrain.starfold.services.EdgeServiceConfig
import dev.sorrowrain.starfold.services.EdgeReleaseInfo
import dev.sorrowrain.starfold.services.FeedbackService
import dev.sorrowrain.starfold.services.FeedbackCategory
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.CrashReportStore
import dev.sorrowrain.starfold.models.AppReleaseInfo
import dev.sorrowrain.starfold.services.AccountCredentialStore
import dev.sorrowrain.starfold.services.LXNSCatalogConverter
import dev.sorrowrain.starfold.services.MaimaiAPI
import dev.sorrowrain.starfold.services.MaimaiAPIException
import dev.sorrowrain.starfold.services.PreferenceKeys
import dev.sorrowrain.starfold.services.ScoreSyncEngine
import dev.sorrowrain.starfold.services.SignedEnvelopeVerifier
import dev.sorrowrain.starfold.services.SongFilter
import dev.sorrowrain.starfold.services.SyncDiagnostics
import dev.sorrowrain.starfold.services.ArchiveObservation
import dev.sorrowrain.starfold.services.RecordRepository
import dev.sorrowrain.starfold.services.SourceSample
import dev.sorrowrain.starfold.services.SyncGenerations
import dev.sorrowrain.starfold.services.SyncServiceConfig
import dev.sorrowrain.starfold.services.recordSyncFailureMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Proxy
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class SyncEngineAndIdentityTests {
    @Test
    fun testRecordSyncFailureMessageIgnoresCancellationAndBusyResponses() {
        assertNull(recordSyncFailureMessage(CancellationException()))
        assertNull(recordSyncFailureMessage(MaimaiAPIException.SyncInProgress()))
        assertNull(recordSyncFailureMessage(MaimaiAPIException.BackendError(409, "SYNC_IN_PROGRESS", "busy")))
        assertEquals("请重新登录", recordSyncFailureMessage(MaimaiAPIException.Unauthorized("请重新登录")))
    }

    @Test
    fun testFirstForegroundDoesNotDuplicateColdLaunchUpdate() {
        assertFalse(AppBootstrapPhase.IDLE.foregroundUpdateDue(0, 10_000_000))
        assertFalse(AppBootstrapPhase.STARTING.foregroundUpdateDue(1, 10_000_000))
        val ready = AppBootstrapPhase.READY
        assertTrue(ready.foregroundUpdateDue(0, 10_000_000))
        assertFalse(ready.foregroundUpdateDue(2_801_000, 10_000_000))
        assertTrue(ready.foregroundUpdateDue(2_800_000, 10_000_000))
        assertTrue(ready.foregroundUpdateDue(10_001_000, 10_000_000))
    }

    @Test
    fun testConcurrentBootstrapSharesLiveAndOfflineResultEvenWhenOneCallerLeaves() = runBlocking {
        for (online in listOf(true, false)) {
            val response = CompletableDeferred<Boolean>()
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val request = BootstrapRequest {
                calls.incrementAndGet()
                response.await()
            }
            val announcements = async(start = CoroutineStart.UNDISPATCHED) { request.refresh { null } }
            val update = async(start = CoroutineStart.UNDISPATCHED) { request.refresh { !online } }
            val other = async(start = CoroutineStart.UNDISPATCHED) { request.refresh { null } }
            announcements.cancel()
            response.complete(online)
            assertEquals(online, update.await())
            assertEquals(online, other.await())
            assertEquals(1, calls.get())
            assertEquals(!online, request.refresh { !online })
            assertEquals(online, request.refresh { null })
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun testBootstrapReleaseBuildCompatibilityAndMerge() {
        val oldPayload = """{"payload":{"latestRelease":{"version":"1.2.4","notes":"old"}}}"""
        val newPayload = """{"payload":{"latestRelease":{"version":"1.2.4","notes":"new","build":11}}}"""
        assertNull(BootstrapService.decodePayload(oldPayload).latestRelease?.build)
        assertEquals(11, BootstrapService.decodePayload(newPayload).latestRelease?.build)
        val edge = EdgeReleaseInfo("1.2.4", "edge", androidDownloadUrl = "https://example.com/app.apk", build = 11)
        val github = AppReleaseInfo("1.2.4", "github", "https://example.com/release", build = 12)
        assertEquals("edge", BootstrapService.mergeLatestRelease(edge, github, "android", "sideload")?.notes)
        assertEquals("edge", BootstrapService.mergeLatestRelease(edge, github.copy(build = 11), "android", "sideload")?.notes)
        assertEquals(11, BootstrapService.mergeLatestRelease(edge, github.copy(build = null), "android", "sideload")?.build)
        val higherVersion = github.copy(version = "1.2.5", build = null)
        assertEquals("edge", BootstrapService.mergeLatestRelease(edge, higherVersion, "android", "sideload")?.notes)
    }

    @Test
    fun testBootstrapAnonymousTelemetryRequiresConsent() {
        val values = mutableMapOf<String, Any>()
        val prefs = java.lang.reflect.Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean", "getString" -> values[args[0]] ?: args[1]
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
        val url = "https://example.com/v1/bootstrap"
        val now = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()

        fun makeRequest(): Pair<Request, BootstrapService.ActiveFlags?> {
            val builder = Request.Builder().url(url).header("If-None-Match", "cached")
            val flags = BootstrapService.addAnonymousTelemetry(builder, prefs, now) { "15" }
            return builder.build() to flags
        }

        fun assertDisabled() {
            assertFalse(PreferenceKeys.isAnonymousTelemetryEnabled(prefs))
            val (request, flags) = makeRequest()
            assertEquals(url, request.url.toString())
            assertEquals("cached", request.header("If-None-Match"))
            listOf("X-App-Platform", "X-App-Version", "X-OS-Major", "X-Active").forEach { header ->
                assertNull(header, request.header(header))
            }
            assertNull(flags)
        }

        assertDisabled()
        // Upgrades may contain either old value. The old true was also stored by default.
        values["enableAnonymousTelemetry"] = false
        assertDisabled()
        values["enableAnonymousTelemetry"] = true
        assertDisabled()

        values[PreferenceKeys.anonymousTelemetryOptIn] = true
        assertTrue(PreferenceKeys.isAnonymousTelemetryEnabled(prefs))
        val (request, flags) = makeRequest()
        assertEquals("android", request.header("X-App-Platform"))
        assertEquals(BuildConfig.VERSION_NAME, request.header("X-App-Version"))
        assertEquals("15", request.header("X-OS-Major"))
        assertEquals("d,w,m", request.header("X-Active"))
        assertEquals("d,w,m", flags?.headerValue)

        values[PreferenceKeys.anonymousTelemetryOptIn] = false
        assertDisabled()
    }

    @Test
    fun testBootstrapFilteringReleaseMergeAndActiveFlags() {
        assertFalse(EdgeServiceConfig.resolve("http://example.com", "key", "").isConfigured)
        assertFalse(EdgeServiceConfig.resolve("https://example.com", "", "").isConfigured)
        assertTrue(EdgeServiceConfig.resolve("http://localhost:8787", "key", "").isConfigured)
        val now = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
        val notice = AppAnnouncement("a", 2, 10, "info", "global", "all", "all",
            minAppVersion = "1.0.0", maxAppVersion = "2.0.0", startsAt = "2026-12-20T00:00:00Z",
            expiresAt = "2027-02-20T00:00:00Z", dismissible = true, title = "公告", body = "文".repeat(600),
            actionUrl = "https://github.com/example/app/releases/tag/v2.0.0")
        fun select(notices: List<AppAnnouncement>, dismissed: Set<String> = emptySet(),
            channel: String = "sideload", at: Long = now) = BootstrapService.selectActiveAnnouncement(
                notices, "global", "ios", channel, "1.2.0", dismissed, now = at)
        assertEquals("a", select(listOf(notice.copy(id = "b"), notice))?.id)
        assertEquals("b", select(listOf(notice, notice.copy(id = "b", priority = 11)))?.id)
        assertEquals(500, select(listOf(notice))?.body?.length)
        assertNull(select(listOf(notice), channel = "appStore")?.actionUrl)
        assertTrue(select(listOf(notice), dismissed = setOf("a:1")) != null)
        assertNull(select(listOf(notice), dismissed = setOf("a:2")))
        assertEquals(setOf("a:2"), BootstrapService.pruneDismissedKeys(setOf("a:1", "a:2", "old:1"), listOf(notice)))
        listOf(notice.copy(platform = "android"), notice.copy(channel = "testFlight"), notice.copy(placement = "sync"),
            notice.copy(minAppVersion = "1.3.0"), notice.copy(maxAppVersion = "1.1.0"),
            notice.copy(startsAt = "2027-01-02T00:00:00Z"), notice.copy(expiresAt = "invalid"),
            notice.copy(expiresAt = "2027-01-01T00:00:00Z")).forEach { assertNull(select(listOf(it))) }
        assertNull(select(listOf(notice), at = now + 18 * 86400_000L))
        assertNull(BootstrapService.selectActiveAnnouncement(listOf(notice.copy(startsAt = null)), "global", "ios",
            "sideload", "1.2.0", emptySet(), "2026-12-01T00:00:00Z", now))
        assertNull(select(listOf(notice.copy(actionUrl = "http://example.com")))?.actionUrl)
        val edge = EdgeReleaseInfo("2.0.0", "edge", androidDownloadUrl = "https://edge.example/app.apk",
            iosTestFlightUrl = "https://testflight.apple.com/join/test", githubReleaseUrl = "https://github.com/example/app/releases")
        val github = AppReleaseInfo("2.0.0", "github", "https://github.com/example/app/releases")
        assertEquals(edge.androidDownloadUrl, BootstrapService.mergeLatestRelease(edge, github, "android", "sideload")?.htmlUrl)
        assertEquals(edge.iosTestFlightUrl, BootstrapService.mergeLatestRelease(edge, github, "ios", "testFlight")?.htmlUrl)
        assertEquals(edge.githubReleaseUrl, BootstrapService.mergeLatestRelease(
            edge.copy(androidDownloadUrl = "http://edge.example/app.apk"), null, "android", "sideload")?.htmlUrl)
        assertEquals("edge", BootstrapService.mergeLatestRelease(edge.copy(version = "1.0.0"), github, "android", "sideload")?.notes)
        assertEquals("edge", BootstrapService.mergeLatestRelease(edge.copy(version = "3.0.0"), github, "android", "sideload")?.notes)
        assertNull(BootstrapService.mergeLatestRelease(edge, github, "ios", "appStore"))
        val flags = BootstrapService.computeActiveFlags(null, null, null, now)
        assertEquals("d,w,m", flags.headerValue)
        assertEquals("2027-01-01", flags.day)
        assertEquals("2026-W53", flags.week)
        assertEquals("2027-01", flags.month)
        assertEquals("", BootstrapService.computeActiveFlags(flags.day, flags.week, flags.month, now).headerValue)
        assertEquals("d,m", BootstrapService.computeActiveFlags("2026-12-31", flags.week, "2026-12", now).headerValue)
    }


    @Serializable
    private data class ExpectedRecordSummary(
        val songId: Int,
        val levelIndex: Int,
        val type: String,
        val achievements: Double,
        val fc: String,
        val fs: String,
        val dxScore: Int,
        val ra: Int,
        val rate: String
    )

    @Serializable
    private data class QuickSyncCase(
        val existing: List<ProberRecord>,
        val incoming: List<SyncBackendRecordDTO>,
        val expected: List<ExpectedRecordSummary>
    )

    @Serializable
    private data class FullSyncCase(
        val incoming: List<SyncBackendRecordDTO>,
        val expected: List<ExpectedRecordSummary>
    )

    @Serializable
    private data class DivingFishWritebackCase(
        val musicTitles: Map<String, String>,
        val local: List<ProberRecord>,
        val cloud: List<ProberRecord>,
        val expected: List<DivingFishUploadRecordDTO>
    )

    @Serializable
    private data class LXNSWritebackCase(
        val local: List<ProberRecord>,
        val cloud: List<ProberRecord>,
        val expected: List<LXNSUploadScoreDTO>
    )

    @Serializable
    private data class ExpectedRatingSnapshot(
        val cnRating: Int,
        val b35Rating: Int,
        val b15Rating: Int
    )

    @Serializable
    private data class CNRatingSnapshotCase(
        val records: List<ProberRecord>,
        val expected: ExpectedRatingSnapshot
    )

    @Serializable
    private data class SyncVectorBundle(
        val songs: List<SongData>,
        val quickSync: QuickSyncCase,
        val fullSync: FullSyncCase,
        val divingFishWriteback: DivingFishWritebackCase,
        val lxnsWriteback: LXNSWritebackCase,
        val cnRatingSnapshot: CNRatingSnapshotCase
    )

    private fun resolveVectorFile(filename: String = "sync_engine_vectors.json"): File {
        val candidates = listOf(
            File("shared_test_vectors/$filename"),
            File("../shared_test_vectors/$filename"),
            File("../../shared_test_vectors/$filename"),
            File("../../../shared_test_vectors/$filename")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Unable to locate shared_test_vectors/$filename from ${File(".").absolutePath}")
    }

    private fun loadVectors(): SyncVectorBundle =
        MaimaiAPI.json.decodeFromString(resolveVectorFile().readText(Charsets.UTF_8))

    @Serializable
    private data class InfraSecurityVectors(
        val publicKeysById: Map<String, String>,
        val envelopeCases: List<EnvelopeCase>,
        val redactionCases: List<RedactionCase>
    ) {
        @Serializable
        data class EnvelopeCase(
            val name: String,
            val expectedAudience: String,
            val envelope: Map<String, String>,
            val expectedConfigVersion: Long?
        )

        @Serializable
        data class RedactionCase(val input: String, val expected: String)
    }

    private fun loadInfraSecurityVectors(): InfraSecurityVectors =
        MaimaiAPI.json.decodeFromString(resolveVectorFile("infra_security_vectors.json").readText(Charsets.UTF_8))

    @Serializable
    private data class DirectSyncVectors(
        val api: String, val apiHash: String, val aesKey: String, val aesIv: String, val obfuscateParam: String,
        val plaintext: String, val goCiphertext: String, val nativeCiphertext: String, val rawPlaintext: String, val rawCiphertext: String, val now: String,
        val qr: List<QR>, val levels: List<List<Int>>, val combo: List<String>, val sync: List<String>,
        val achievements: List<List<Double>>, val configPublicKey: String, val configEnvelope: Map<String, String>
    ) {
        @Serializable data class QR(val input: String, val normalized: String? = null, val hash: String? = null, val error: String? = null)
        @Serializable data class Document(val payload: DirectSyncRemoteConfig)
    }

    @Test
    fun testAlbumQRReaderHandlesTransparencyInversionAndLongScreenshots() = runBlocking {
        val payload = "0123456789abcdef".repeat(4)
        val code = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 280, 280)
        val width = 420
        val height = 1_760
        for ((ink, paper) in listOf(0xff000000.toInt() to 0, -1 to 0xff000000.toInt(), -1 to 0)) {
            val pixels = IntArray(width * height) { paper }
            for (y in 0 until code.height) {
                for (x in 0 until code.width) {
                    if (code[x, y]) pixels[(y + 1_340) * width + x + 70] = ink
                }
            }
            val values = AlbumQRReader.detect(pixels, width, height)
            assertEquals(payload.uppercase(), CNDirectSyncEngine.normalizedScannedQRCode(values))
        }
        assertTrue(AlbumQRReader.detect(IntArray(256 * 256) { -1 }, 256, 256).isEmpty())
        assertEquals(1, AlbumQRReader.sampleSize(1_024, 2_048))
        assertEquals(4, AlbumQRReader.sampleSize(8_192, 8_192))
        assertEquals(4, AlbumQRReader.sampleSize(1_080, 30_000))
    }

    @Test
    fun testAlbumReaderReturnsSyncCodeAlongsideUnrelatedCode() = runBlocking {
        val payload = "0123456789abcdef".repeat(4)
        val width = 720
        val pixels = IntArray(width * 360) { -1 }
        listOf("unrelated", payload).forEachIndexed { index, text ->
            val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320)
            for (y in 0 until code.height) {
                for (x in 0 until code.width) {
                    if (code[x, y]) pixels[(y + 20) * width + x + 20 + index * 360] = 0xff000000.toInt()
                }
            }
        }
        val values = AlbumQRReader.detect(pixels, width, 360)
        assertEquals(payload.uppercase(), CNDirectSyncEngine.normalizedScannedQRCode(values))
    }

    @Test
    fun testAlbumSearchContinuesAfterNormalCodeToInvertedPlayerOrExpiredCode() = runBlocking {
        val hash = "A".repeat(64)
        val expired = "MAID000101080000$hash"
        val width = 720
        val black = 0xff000000.toInt()
        for ((normal, payload) in listOf("unrelated" to hash, "unrelated" to expired, expired to hash)) {
            val pixels = IntArray(width * 360) { if (it % width < 360) -1 else black }
            listOf(normal, payload).forEachIndexed { index, text ->
                val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320)
                for (y in 0 until code.height) {
                    for (x in 0 until code.width) {
                        if (code[x, y]) pixels[(y + 20) * width + x + 20 + index * 360] = if (index == 0) black else -1
                    }
                }
            }
            val codes = AlbumQRReader.detect(pixels, width, 360)
            assertTrue(normal in codes)
            assertTrue(payload in codes)
            val input = PlayerQRInput.scanned(codes)
            if (payload == hash) {
                assertEquals(hash, input.submittableText)
            } else {
                assertNull(input.submittableText)
                assertTrue(input.errorMessage?.contains("过期") == true)
            }
        }
    }

    @Test
    fun testNewScanReplacesPreviousPlayerEvenOnFailure() {
        val player = "A".repeat(64)
        val expired = "MAID000101080000$player"
        for (codes in listOf(null, emptyList(), listOf("unrelated"), listOf(expired, "unrelated"))) {
            var input = PlayerQRInput.scanned(listOf(player))
            assertEquals(player, input.submittableText)
            input = PlayerQRInput.scanned(codes)
            assertEquals("", input.text)
            assertNull(input.submittableText)
            assertFalse(input.errorMessage.isNullOrBlank())
        }
        assertNull(PlayerQRInput(text = player, isReading = true).submittableText)
        assertTrue(PlayerQRInput.scanned(listOf(expired, "invalid")).errorMessage?.contains("过期") == true)
        assertEquals(player, PlayerQRInput(text = "  $player ").submittableText)
    }

    @Test
    fun testScanDefersOnlyFutureClockPolicyUntilSubmission() {
        val now = Instant.parse("2026-12-04T02:35:00Z")
        val hash = "A".repeat(64)
        val future = "SGWCMAID261204103630$hash"
        val engine = CNDirectSyncEngine
        val scanned = engine.normalizedScannedQRCode(listOf(future), now)
        assertEquals(future, scanned)
        assertEquals(future, engine.normalizedScannedQRCode(listOf("MAID261204112000$hash", future), now))
        assertEquals(hash, engine.normalizedScannedQRCode(listOf(future, hash), now))
        assertEquals(future, engine.parseQRCode(scanned, now, clockSkew = 90).normalizedSGWC)
        assertEquals(future, engine.normalizedScannedQRCode(listOf(future), now, clockSkew = 90))
        assertTrue(runCatching { engine.parseQRCode(scanned, now, clockSkew = 89) }.isFailure)
        assertTrue(runCatching { engine.normalizedScannedQRCode(listOf(future), now, clockSkew = 89) }.isFailure)
        assertTrue(runCatching { engine.normalizedScannedQRCode(listOf("MAID261204102459$hash"), now) }.isFailure)
    }

    @Test
    fun testScannedQRCodeDistinguishesEmptyAndInvalidContent() {
        for ((inputs, expected) in listOf(emptyList<String>() to "QR_NOT_FOUND", listOf("unrelated") to "INVALID_QR")) {
            val error = runCatching { CNDirectSyncEngine.normalizedScannedQRCode(inputs) }.exceptionOrNull()
            assertEquals(expected, (error as MaimaiAPIException.BackendError).errorCode)
        }
    }

    @Test
    fun testCNDirectCryptoQRAndConfigVectors() {
        val v = MaimaiAPI.json.decodeFromString<DirectSyncVectors>(resolveVectorFile("direct_sync_vectors.json").readText())
        val engine = CNDirectSyncEngine
        fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        fun decrypt(ciphertext: ByteArray) = engine.decrypt(ciphertext, v.aesKey, v.aesIv).decodeToString()
        assertEquals(v.apiHash, engine.apiHash(v.api, v.obfuscateParam))
        assertEquals(v.plaintext, decrypt(bytes(v.goCiphertext)))
        assertEquals(v.rawPlaintext, decrypt(bytes(v.rawCiphertext)))
        val native = engine.encrypt(v.plaintext.encodeToByteArray(), v.aesKey, v.aesIv)
        assertTrue(native.contentEquals(bytes(v.nativeCiphertext)))
        assertEquals(v.plaintext, decrypt(native))
        val now = Instant.parse(v.now)
        val envelope = checkNotNull(SignedEnvelopeVerifier.verify(MaimaiAPI.json.encodeToString(v.configEnvelope).encodeToByteArray(),
            mapOf("k1" to v.configPublicKey), "config"))
        val config = MaimaiAPI.json.decodeFromString<DirectSyncVectors.Document>(envelope.rawSignedData.decodeToString()).payload.validated()
        val skew = config.qrClockSkewSec
        for (qr in v.qr) {
            if (qr.error != null) {
                val scanError = runCatching {
                    engine.normalizedScannedQRCode(listOf(qr.input, "unrelated"), now, clockSkew = skew)
                }.exceptionOrNull() as MaimaiAPIException.BackendError
                assertEquals(qr.error, scanError.errorCode)
                val error = runCatching { engine.parseQRCode(qr.input, now, skew) }.exceptionOrNull() as MaimaiAPIException.BackendError
                assertEquals(400, error.statusCode)
                assertEquals(qr.error, error.errorCode)
            } else {
                assertEquals(qr.normalized, engine.normalizedScannedQRCode(listOf("unrelated", qr.input), now, clockSkew = skew))
                val parsed = engine.parseQRCode(qr.input, now, skew)
                assertEquals(qr.normalized, parsed.normalizedSGWC)
                assertEquals(qr.hash, parsed.qrHash)
            }
        }
        for ((id, level, expected) in v.levels) assertEquals(expected, engine.canonicalizeLevelIndex(id, level))
        assertEquals(v.combo, v.combo.indices.map(engine::mapComboStatus))
        assertEquals(v.sync, v.sync.indices.map(engine::mapSyncStatus))
        for ((raw, expected) in v.achievements) assertEquals(expected, engine.scaleAchievement(raw.toInt()), 0.0)
        assertEquals(7L, envelope.header.configVersion)
        assertEquals("https://example.invalid/title/", config.titleApiEndpoint)
        assertEquals(25, config.requestTimeoutSec)
        assertEquals(60, config.qrClockSkewSec)
        assertNull(config.titleInsecureSkipVerify)
    }

    @Test
    fun testDirectSyncConfigOverridesAndTitleHeaders() {
        val payload = """{"aimeDBUrl":"https://example.invalid/qr","aimeDBCommonKey":"key","titleApiEndpoint":"https://example.invalid/title","titleAesKey":"0123456789abcdef0123456789abcdef","titleAesIv":"0123456789abcdef","titleObfuscateParam":"param","titleMaiEncoding":"encoding","keychips":[{"clientId":"12345678","regionId":0,"placeId":0}]}"""
        val legacy = Json.decodeFromString<DirectSyncRemoteConfig>(payload)
        assertNull(legacy.aimeCaCertPem)
        assertEquals("MaimaiChn", legacy.resolvedTitleApiHashSalt)
        assertTrue(legacy.resolvedTitleApiNames.isEmpty())
        val custom = Json.decodeFromString<DirectSyncRemoteConfig>(payload.dropLast(1) + ",\"aimeCaCertPem\":\"custom-ca\",\"titleApiHashSalt\":\"  custom-salt  \",\"titleApiNames\":{\" UserLoginApi \":\" LoginV2 \",\" \":\"ignored\",\"empty\":\"  \"}}")
        assertEquals("custom-ca", custom.aimeCaCertPem)
        assertEquals("custom-salt", custom.resolvedTitleApiHashSalt)
        assertEquals("LoginV2", custom.resolvedTitleApiName("UserLoginApi"))
        assertEquals("UserLogoutApi", custom.resolvedTitleApiName("UserLogoutApi"))
        val blank = Json.decodeFromString<DirectSyncRemoteConfig>(payload.dropLast(1) + ",\"titleApiHashSalt\":\"  \"}")
        assertEquals("MaimaiChn", blank.resolvedTitleApiHashSalt)
        assertEquals(CNDirectSyncEngine.apiHash("LoginV2", "param", "custom-salt"),
            CNDirectSyncEngine.apiHash("LoginV2", "param", custom.resolvedTitleApiHashSalt))
        val headers = CNDirectSyncEngine.titleRequestHeaders("hash", "client", "enc", "sid=1")
        assertEquals("", headers["Accept-Encoding"])
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("hash#client", headers["User-Agent"])
        assertEquals("enc", headers["Mai-Encoding"])
        assertEquals("deflate", headers["Content-Encoding"])
        assertEquals("UTF-8", headers["charset"])
        assertEquals("sid=1", headers["Cookie"])
    }

    @Test
    fun testTitleAcceptEncodingRemainsEmptyOnWire() {
        ServerSocket(0).use { server ->
            val requestHeaders = CompletableFuture<String>()
            Thread {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                    val lines = mutableListOf<String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        lines += line
                    }
                    requestHeaders.complete(lines.joinToString("\n"))
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }.apply { isDaemon = true; start() }
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/title")
                .headers(CNDirectSyncEngine.titleRequestHeaders("hash", "client", "enc")).get().build()
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build().newCall(request).execute().close()
            val wire = requestHeaders.get(5, TimeUnit.SECONDS)
            assertTrue(wire.split("\n").any { it.equals("Accept-Encoding: ", ignoreCase = true) || it.equals("Accept-Encoding:", ignoreCase = true) })
            assertFalse(wire.lowercase(Locale.ROOT).contains("accept-encoding: gzip"))
            assertFalse(wire.lowercase(Locale.ROOT).contains("accept-encoding: identity"))
        }
    }

    @Test
    fun testInvalidAimeCertificateFailsEngineInitialization() {
        val payload = """{"aimeDBUrl":"https://example.invalid/qr","aimeDBCommonKey":"key","titleApiEndpoint":"https://example.invalid/title","titleAesKey":"0123456789abcdef0123456789abcdef","titleAesIv":"0123456789abcdef","titleObfuscateParam":"param","titleMaiEncoding":"encoding","aimeCaCertPem":"not a certificate","keychips":[{"clientId":"12345678","regionId":0,"placeId":0}]}"""
        val error = runCatching { CNDirectSyncEngine(Json.decodeFromString<DirectSyncRemoteConfig>(payload).validated()) }.exceptionOrNull()
        assertTrue(error is MaimaiAPIException.Unauthorized)
        assertEquals("国服直连证书配置无效", error?.message)
    }

    @Test
    fun testMusicPageDecodesFullSyncEntryWithoutOuterMusicId() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val fullPayload = """{"userId":12345,"length":1,"nextIndex":200,"userMusicList":[{"length":1,"userMusicDetailList":[{"musicId":834,"level":3,"playCount":2,"achievement":1005000,"comboStatus":3,"syncStatus":1,"deluxscoreMax":1234}]}]}"""
        val fullPage = json.decodeFromString<CNDirectSyncEngine.MusicPage>(fullPayload)
        assertEquals(200L, fullPage.nextIndex)
        assertEquals(0, fullPage.userMusicList?.first()?.musicId)
        assertEquals(834, fullPage.userMusicList?.first()?.userMusicDetailList?.first()?.musicId)

        val rivalPayload = """{"userId":12345,"nextIndex":0,"userRivalMusicList":[{"musicId":834,"userRivalMusicDetailList":[{"level":3,"achievement":1005000,"deluxscoreMax":1234}]}]}"""
        val rivalPage = json.decodeFromString<CNDirectSyncEngine.MusicPage>(rivalPayload)
        assertEquals(834, rivalPage.userRivalMusicList?.first()?.musicId)
        assertEquals(0, rivalPage.userRivalMusicList?.first()?.userRivalMusicDetailList?.first()?.musicId)

        val tlsError = CNDirectSyncError(CNDirectSyncError.Category.TLS)
        assertTrue(tlsError.isConfigRefreshable)
        assertTrue(tlsError.isAmbiguousLogin)
    }

    @Test
    fun testCN160LogoutPayloadAlwaysCarriesLoginTokenAndLoginLogoutDecoding() {
        // CN 1.60 (舞萌 DX 2027): UserLogoutApi fixed to carry this session's login token, type 4.
        val session = mapOf(
            "userId" to JsonPrimitive(12345L), "accessCode" to JsonPrimitive(""),
            "regionId" to JsonPrimitive(1), "placeId" to JsonPrimitive(2),
            "clientId" to JsonPrimitive("12345678ABCD"), "loginDateTime" to JsonPrimitive(1_700_000_000L),
            "token" to JsonPrimitive("stale-token")
        )
        val body = CNDirectSyncEngine.logoutRequestPayload(session, "login-token-xyz")
        assertEquals(JsonPrimitive("login-token-xyz"), body["token"])
        assertEquals(JsonPrimitive(4), body["type"])
        assertEquals(JsonPrimitive(12345L), body["userId"])
        assertEquals(JsonPrimitive(""), body["accessCode"])
        assertEquals(JsonPrimitive(1), body["regionId"])
        assertEquals(JsonPrimitive(2), body["placeId"])
        assertEquals(JsonPrimitive("12345678ABCD"), body["clientId"])
        assertEquals(JsonPrimitive(1_700_000_000L), body["loginDateTime"])
        // The token passed in is the one written (overwrites any stale session value).
        val refreshed = CNDirectSyncEngine.logoutRequestPayload(session, "fresh-token")
        assertEquals(JsonPrimitive("fresh-token"), refreshed["token"])
        assertEquals(JsonPrimitive(4), refreshed["type"])

        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        // CN 1.60 UserLoginApi response has no `token` field.
        val login = json.decodeFromString<CNDirectSyncEngine.LoginResponse>("""{"returnCode":1}""")
        assertEquals(1, login.returnCode)
        // CN 1.60 UserLogoutApi response adds `token` (ignored); returnCode may be omitted.
        val logout = json.decodeFromString<CNDirectSyncEngine.LogoutResponse>("""{"returnCode":1,"token":"logout-token"}""")
        assertEquals(1, logout.returnCode)
        val logoutWithoutCode = json.decodeFromString<CNDirectSyncEngine.LogoutResponse>("""{"token":"logout-token"}""")
        assertNull(logoutWithoutCode.returnCode)
        val emptyLogout = json.decodeFromString<CNDirectSyncEngine.LogoutResponse>("""{}""")
        assertNull(emptyLogout.returnCode)
    }

    @Test
    fun testSignedEnvelopeVerificationVectors() {
        val vectors = loadInfraSecurityVectors()
        for (vector in vectors.envelopeCases) {
            val verified = SignedEnvelopeVerifier.verify(
                MaimaiAPI.json.encodeToString(vector.envelope).encodeToByteArray(),
                vectors.publicKeysById,
                vector.expectedAudience
            )
            assertEquals(vector.name, vector.expectedConfigVersion, verified?.header?.configVersion)
            if (verified != null) {
                assertEquals(vector.name, vector.envelope["keyId"], verified.keyId)
                assertEquals(vector.name, vector.envelope["signed"], Base64.getEncoder().encodeToString(verified.rawSignedData))
            }
        }
    }

    @Test
    fun testSyncDiagnosticsRedactionVectors() {
        for (vector in loadInfraSecurityVectors().redactionCases) {
            assertEquals(vector.input, vector.expected, SyncDiagnostics.sanitize(vector.input))
        }
        SyncDiagnostics.record(operation = "pull_lxns", statusCode = 500, errorCode = "NETWORK_TIMEOUT", message = "err=abc123")
        assertTrue(SyncDiagnostics.exportText().contains("op=pull_lxns http=500 err=NETWORK_TIMEOUT msg=\"err=abc123\""))
        val exportedLine = SyncDiagnostics.exportText().lineSequence().last { it.contains("op=pull_lxns ") }
        val resanitizedLine = FeedbackService.sanitizeDiagnosticsForUpload(exportedLine)
        assertTrue(resanitizedLine.contains("err=NETWORK_TIMEOUT"))
        assertTrue(resanitizedLine.contains("err=abc123"))
    }

    @Test
    fun testSyncDiagnosticsTimedFailureUsesOnlyAllowlistedFields() {
        val (status, code) = SyncDiagnostics.failureFields(MaimaiAPIException.BackendError(
            503, "untrusted_upstream_code", "untrusted_upstream_message"))
        SyncDiagnostics.record(operation = "timed_test", statusCode = status, errorCode = code,
            message = "同步失败", durationMs = 37)
        val line = SyncDiagnostics.exportText().lineSequence().last { it.contains("op=timed_test ") }
        assertTrue(line.contains("http=503 err=backend ms=37 msg=\"同步失败\""))
        assertFalse(line.contains("untrusted_upstream"))
    }

    @Test
    fun testBindingPullMergesOnlyExplicitTargetOrMixedScores() {
        val mixed = PlayerIdentity(id = "mixed", hasMixedScoreSources = true)
        val single = PlayerIdentity(id = "single")

        assertTrue(ScoreSyncEngine.shouldMergeBindingRecords(null, mixed))
        assertTrue(ScoreSyncEngine.shouldMergeBindingRecords(single.id, single))
        assertFalse(ScoreSyncEngine.shouldMergeBindingRecords(null, single))
        assertFalse(ScoreSyncEngine.shouldMergeBindingRecords(null, null))
    }

    @Test
    fun testSharedVectorsQuickAndFullSync() {
        val bundle = loadVectors()
        val songsById = bundle.songs.associateBy { it.numericId }

        val quickIncoming = ScoreSyncEngine.normalizeBackendRecords(
            dtos = bundle.quickSync.incoming,
            songsById = songsById,
            region = MaimaiConstants.ServerRegion.CN
        )
        val quickMerged = ScoreSyncEngine.mergeQuickSync(
            existing = bundle.quickSync.existing,
            incoming = quickIncoming
        )
        assertEquals(bundle.quickSync.expected.size, quickMerged.size)
        for ((idx, exp) in bundle.quickSync.expected.withIndex()) {
            val actual = quickMerged[idx]
            assertEquals(exp.songId, actual.songId)
            assertEquals(exp.levelIndex, actual.levelIndex)
            assertEquals(exp.type, actual.type)
            assertEquals(exp.achievements, actual.achievements, 1e-6)
            assertEquals(exp.fc, actual.fc)
            assertEquals(exp.fs, actual.fs)
            assertEquals(exp.dxScore, actual.dxScore)
            // Shared vectors encode the pre-2027 CN rule (no AP bonus); CN grants
            // AP+1 from 2027, so each non-Utage AP/AP+ record is +1 over the vector.
            val expectedRa = exp.ra + if (exp.ra > 0 && (exp.fc == "ap" || exp.fc == "app")) 1 else 0
            assertEquals(expectedRa, actual.computedRating)
            assertEquals(exp.rate, actual.rate)
        }

        val fullIncoming = ScoreSyncEngine.normalizeBackendRecords(
            dtos = bundle.fullSync.incoming,
            songsById = songsById,
            region = MaimaiConstants.ServerRegion.CN
        )
        val fullApplied = ScoreSyncEngine.applyFullSync(fullIncoming)
        assertEquals(bundle.fullSync.expected.size, fullApplied.size)
        for ((idx, exp) in bundle.fullSync.expected.withIndex()) {
            val actual = fullApplied[idx]
            assertEquals(exp.songId, actual.songId)
            assertEquals(exp.levelIndex, actual.levelIndex)
            assertEquals(exp.type, actual.type)
            assertEquals(exp.achievements, actual.achievements, 1e-6)
            assertEquals(exp.fc, actual.fc)
            assertEquals(exp.fs, actual.fs)
            assertEquals(exp.dxScore, actual.dxScore)
            // Shared vectors encode the pre-2027 CN rule (no AP bonus); CN grants
            // AP+1 from 2027, so each non-Utage AP/AP+ record is +1 over the vector.
            val expectedRa = exp.ra + if (exp.ra > 0 && (exp.fc == "ap" || exp.fc == "app")) 1 else 0
            assertEquals(expectedRa, actual.computedRating)
            assertEquals(exp.rate, actual.rate)
        }
    }

    @Test
    fun testSharedVectorsWritebackAndCNRatingSnapshot() {
        val bundle = loadVectors()
        val songsById = bundle.songs.associateBy { it.numericId }
        val dfTitles = bundle.divingFishWriteback.musicTitles.mapKeys { it.key.toInt() }

        assertTrue(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords = bundle.divingFishWriteback.local,
                cloudRecords = bundle.divingFishWriteback.cloud,
                cnSongsById = songsById
            )
        )
        assertFalse(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords = bundle.divingFishWriteback.cloud,
                cloudRecords = bundle.divingFishWriteback.cloud,
                cnSongsById = songsById
            )
        )

        val dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords = bundle.divingFishWriteback.local,
            cloudRecords = bundle.divingFishWriteback.cloud,
            songsById = songsById,
            cnSongsById = songsById,
            musicTitlesById = dfTitles
        )
        assertEquals(bundle.divingFishWriteback.expected, dfResult.uploads)

        val lxResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords = bundle.lxnsWriteback.local,
            cloudRecords = bundle.lxnsWriteback.cloud,
            cnSongsById = songsById
        )
        assertEquals(bundle.lxnsWriteback.expected, lxResult.uploads)

        val snapshot = ScoreSyncEngine.computeCNRatingSnapshot(
            records = bundle.cnRatingSnapshot.records,
            songsById = songsById
        )
        // Vector totals predate CN AP+1: its three non-Utage AP records gain
        // +1 each (two in B35, one in B15) from CN 2027 onward.
        assertEquals(bundle.cnRatingSnapshot.expected.cnRating + 3, snapshot.cnRating)
        assertEquals(bundle.cnRatingSnapshot.expected.b35Rating + 2, snapshot.b35Rating)
        assertEquals(bundle.cnRatingSnapshot.expected.b15Rating + 1, snapshot.b15Rating)
    }

    @Test
    fun testDivingFishKeepsCatalogConfirmedIdeographicSpace() {
        val space = "\u3000"
        val normal = loadVectors().songs.first { it.numericId == 10008 }
        val songs = mapOf(11422 to normal.copy(id = "11422", title = space), 10008 to normal)
        fun score(id: Int, achievement: Double, title: String) =
            ProberRecord(achievements = achievement, ds = 13.0, levelIndex = 3, songId = id, title = title, type = "DX")
        val local = listOf(score(11422, 99.0, "Fallback"))
        val cloud = listOf(score(11422, 98.0, space))
        assertFalse(ScoreSyncEngine.needsDivingFishTitleMap(local, cloud, songs))
        for (remote in listOf(emptyList(), cloud)) {
            val uploads = ScoreSyncEngine.buildDivingFishWriteback(local, remote, emptyMap(), songs, mapOf(11422 to space)).uploads
            assertEquals(listOf(space), uploads.map { it.title })
        }
        val other = listOf(score(10008, 99.0, "Fallback"))
        val blank = listOf(score(10008, 98.0, space))
        assertTrue(ScoreSyncEngine.needsDivingFishTitleMap(other, blank, songs))
        val result = ScoreSyncEngine.buildDivingFishWriteback(other, blank, songs, songs, mapOf(10008 to "  \n"))
        assertEquals(listOf(normal.title), result.uploads.map { it.title })
    }

    @Test
    fun testMergedStandardAndDXWritebackAfterArchiveReopen() {
        val directory = Files.createTempDirectory("maimai_merged_writeback").toFile()
        try {
            val songs = loadVectors().songs.associateBy { it.numericId }
            val player = PlayerIdentity()
            val dfBody = """
            {"records":[
              {"song_id":8,"type":"SD","level_index":3,"title":"Track","achievements":99.4321,"dxScore":1250,"fc":"fcp","fs":"fsd"},
              {"song_id":10008,"type":"DX","level_index":3,"title":"Track","achievements":100.1234,"dx_score":2345,"fc":"fc","fs":"fsdp"}
            ]}
            """
            val lxBody = """
            {"success":true,"code":200,"data":[
              {"id":8,"type":"dx","level_index":3,"achievements":100.1234,"dx_score":0,"fc":"ap","fs":null},
              {"id":8,"type":"standard","level_index":3,"achievements":99.4322,"dx_score":1250,"fc":"fcp","fs":"fsd"}
            ]}
            """
            val df = MaimaiAPI.decodeDivingFishRecords(200, dfBody.encodeToByteArray())
            val lx = MaimaiAPI.decodeLXNSData<List<LXNSScore>>(200, lxBody.encodeToByteArray())
            val lxRecords = LXNSCatalogConverter.convertScores(lx, songs)
            val merged = ScoreSyncEngine.mergeQuickSync(ScoreSyncEngine.applyFullSync(df.records), lxRecords)
            RecordRepository(directory, ::TestArchiveDatabase).save(merged, player, SyncGenerations().capture(player.id),
                SyncMode.LXNS, 500, listOf(SourceSample.lxns(null, lx).observation(player),
                                         SourceSample.divingFish(df).observation(player)), songs)

            // Only the SD achievement improved by 0.0001. DX combines LXNS FC with Diving-Fish FS and DX score.
            val saved = RecordRepository(directory, ::TestArchiveDatabase).load(player)
            assertEquals(listOf(8, 10008), saved.map { it.songId })
            val dfUploads = ScoreSyncEngine.buildDivingFishWriteback(saved, df.records, songs, songs).uploads
            val lxUploads = ScoreSyncEngine.buildLXNSWriteback(saved, lxRecords, songs).uploads
            val expectedDF = """
            [{"title":"Track","type":"SD","level_index":3,"achievements":99.4322,"dxScore":1250,"fc":"fcp","fs":"fsd"},
             {"title":"Track","type":"DX","level_index":3,"achievements":100.1234,"dxScore":2345,"fc":"ap","fs":"fsdp"}]
            """
            val expectedLX = """
            {"scores":[{"id":8,"type":"dx","level_index":3,"achievements":100.1234,"dx_score":2345,"fc":"ap","fs":"fsdp"}]}
            """
            val json = MaimaiAPI.json
            val lxRequest = LXNSUploadScoresRequest(lxUploads)
            assertEquals(json.parseToJsonElement(expectedDF), json.parseToJsonElement(json.encodeToString(dfUploads)))
            assertEquals(json.parseToJsonElement(expectedLX), json.parseToJsonElement(json.encodeToString(lxRequest)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun testMechanicalLegacyProfileUpgradeAndHistoryStore() {
        val profiles = listOf(
            ScoreProfile(
                id = "11111111-1111-1111-1111-111111111111",
                provider = ScoreProvider.LXNS,
                authMethod = ScoreAuthMethod.LXNS_OAUTH,
                accountKey = "oidc_user_1",
                username = "oauthUser",
                nickname = "OAuthPlayer",
                lastSyncedAtEpochMs = 1_700_000_000_000L
            ),
            ScoreProfile(
                id = "22222222-2222-2222-2222-222222222222",
                provider = ScoreProvider.LXNS,
                authMethod = ScoreAuthMethod.LXNS_PERSONAL_TOKEN,
                accountKey = "fc_987654321",
                username = "pt",
                nickname = "PersonalPlayer",
                lastSyncedAtEpochMs = 1_700_000_100_000L
            ),
            ScoreProfile(
                id = "33333333-3333-3333-3333-333333333333",
                provider = ScoreProvider.DIVING_FISH,
                authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD,
                accountKey = "dfUser",
                username = "dfUser",
                nickname = "FishPlayer",
                lastSyncedAtEpochMs = 1_700_000_200_000L
            )
        )
        val secrets = mapOf(
            "11111111-1111-1111-1111-111111111111" to ScoreProfileSecret(
                accessToken = "acc_1",
                refreshToken = "ref_1",
                accessTokenExpiresAtEpochSec = 1_700_003_600L
            ),
            "22222222-2222-2222-2222-222222222222" to ScoreProfileSecret(
                personalToken = "pt_secret"
            ),
            "33333333-3333-3333-3333-333333333333" to ScoreProfileSecret(
                password = "pw",
                cookie = "jwt_token=abc"
            )
        )

        val upgraded = ScoreSyncEngine.upgradeLegacyProfiles(profiles, secrets, nowEpochMs = 1_700_000_999_000L)
        assertEquals(3, upgraded.size)
        assertFalse(upgraded[0].identity.lxns!!.hasWriteScope)
        assertTrue(upgraded[0].identity.needsLXNSReauthForWrite)
        assertEquals("ref_1", upgraded[0].lxns!!.refreshToken)

        assertTrue(upgraded[1].identity.lxns!!.hasWriteScope)
        assertEquals(987654321L, upgraded[1].identity.lxns!!.friendCode)
        assertEquals(LXNSConfiguration.SCOPES, upgraded[1].lxns!!.grantedScopes)

        assertEquals("dfUser", upgraded[2].identity.divingFish!!.username)
        assertEquals("jwt_token=abc", upgraded[2].divingFish!!.cookie)

        val tempDir = Files.createTempDirectory("maimai_hist_test").toFile()
        try {
            val bundle = loadVectors()
            val songsById = bundle.songs.associateBy { it.numericId }
            val store = RecordRepository(tempDir, ::TestArchiveDatabase)
            val id = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
            val observation = ArchiveObservation("cn.full", id, 0, "complete")
            for ((time, mode) in listOf(100L to SyncMode.QUICK, 200L to SyncMode.FULL, 300L to SyncMode.FULL)) {
                store.save(bundle.cnRatingSnapshot.records, PlayerIdentity(id = id), SyncGenerations().capture(id), mode,
                    time, listOf(observation), songsById)
            }
            val entries = store.loadHistory(PlayerIdentity(id = id))
            assertEquals(3, entries.size)
            assertFalse(entries[0].isBadgeBaseline)
            assertTrue(entries[1].isBadgeBaseline)
            assertFalse(entries[2].isBadgeBaseline)
            assertEquals(914, entries[1].cnRating) // 911 vector total + 3 CN AP+1 bonuses (2027)
            assertEquals(4, entries[1].playedSongsCount)

            store.delete(id)
            assertTrue(store.loadHistory(PlayerIdentity(id = id)).isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testUploadRetryPolicyAndBuddyProjection() {
        assertFalse(MaimaiAPI.shouldRetryUploadLogin(MaimaiAPIException.Unauthorized("expired")))
        assertTrue(MaimaiAPI.shouldRetryUploadLogin(MaimaiAPIException.HttpError(401, null)))
        assertTrue(MaimaiAPI.shouldRetryUploadLogin(MaimaiAPIException.HttpError(403, null)))
        assertFalse(MaimaiAPI.shouldRetryUploadLogin(MaimaiAPIException.HttpError(400, "invalid payload")))

        val bundle = loadVectors()
        val songsById = bundle.songs.associateBy { it.numericId }
        val stdSong = songsById[8]!!
        val apRec = ProberRecord(
            achievements = 100.5,
            ds = 12.4,
            fc = "ap",
            levelIndex = 3,
            songId = 8,
            title = "True Love Song",
            type = "SD"
        )
        // All regions grant AP+1 from CN 2027 / CiRCLE onward.
        assertEquals(280, apRec.projected(stdSong, MaimaiConstants.ServerRegion.CN).computedRating)
        assertEquals(280, apRec.projected(stdSong, MaimaiConstants.ServerRegion.JP).computedRating)

        val utageSong = songsById[110281]!!
        assertEquals(1, utageSong.chartArrayIndex(11))
        val buddy2P = ProberRecord(
            achievements = 101.0,
            ds = 13.0,
            fc = "app",
            levelIndex = 11,
            songId = 110281,
            title = "[協]ダブルラリアット",
            type = "utage"
        )
        assertEquals(0, buddy2P.projected(utageSong, MaimaiConstants.ServerRegion.JP).computedRating)
    }

    @Test
    fun testLenientBackendDTOsNormalizeCachedUtageAndINTLProjection() {
        // 1. Lenient decode with omitted optional fields
        val minimalRespJson = """
            {
              "mode": "quick",
              "profile": { "userId": 888999 },
              "records": [
                { "songId": 8, "levelIndex": 3, "achievements": 100.5 }
              ]
            }
        """.trimIndent()
        val decodedResp = MaimaiAPI.json.decodeFromString<dev.sorrowrain.starfold.models.SyncBackendResponse>(minimalRespJson)
        assertEquals(1, decodedResp.records.size)
        assertEquals(0, decodedResp.records[0].dxScore)
        assertEquals(0L, decodedResp.syncedAtUnixMs)

        val minimalErrJson = """{ "error": {} }"""
        val decodedErr = MaimaiAPI.json.decodeFromString<dev.sorrowrain.starfold.models.SyncBackendErrorEnvelope>(minimalErrJson)
        assertEquals("", decodedErr.error?.code)
        assertEquals("", decodedErr.error?.message)

        // 2. normalizeCachedRecords merges colliding legacy (_0) & canonical (_10) Utage records
        val legacyUtage = ProberRecord(
            achievements = 98.5,
            ds = 13.0,
            fc = "fc",
            fs = "",
            level = "13?",
            levelIndex = 0,
            ra = 250,
            rate = "SSS",
            songId = 110281,
            title = "[協]ダブルラリアット",
            type = "DX",
            dxScore = 1500
        )
        val canonicalUtage = ProberRecord(
            achievements = 100.2,
            ds = 0.0,
            fc = "",
            fs = "fsd",
            level = "13?",
            levelIndex = 10,
            ra = 0,
            rate = "SSS+",
            songId = 110281,
            title = "[協]ダブルラリアット",
            type = "utage",
            dxScore = 1800
        )
        val normalized = ScoreSyncEngine.normalizeCachedRecords(listOf(legacyUtage, canonicalUtage))
        assertEquals(1, normalized.size)
        assertEquals(10, normalized[0].levelIndex)
        assertEquals("utage", normalized[0].type)
        assertEquals(0, normalized[0].computedRating)
        assertEquals(100.2, normalized[0].achievements, 1e-6)
        assertEquals("fc", normalized[0].fc)
        assertEquals("fsd", normalized[0].fs)
        assertEquals(1800, normalized[0].dxScore)

        // 3. INTL projection preserves no-AP-bonus rule without mutating base record
        val bundle = loadVectors()
        val songsById = bundle.songs.associateBy { it.numericId }
        val stdSong = songsById[8]!!
        val baseAp = ProberRecord(
            achievements = 100.5,
            ds = 12.4,
            fc = "ap",
            levelIndex = 3,
            songId = 8,
            title = "True Love Song",
            type = "SD"
        )
        val intlProjected = baseAp.projected(stdSong, MaimaiConstants.ServerRegion.INTL)
        assertEquals(280, intlProjected.computedRating)
        assertEquals(12.4, intlProjected.ds, 1e-6)
        assertEquals(279, baseAp.computedRating)
        assertEquals(12.4, baseAp.ds, 1e-6)
    }

    @Test
    fun testSyncServiceConfigResolution() {
        assertFalse(SyncServiceConfig.resolve(hostOrUrl = "", accessKey = "key").isConfigured)
        assertFalse(SyncServiceConfig.resolve(hostOrUrl = "sync.example.com", accessKey = "  ").isConfigured)

        val prod = SyncServiceConfig.resolve(hostOrUrl = "sync.example.com", accessKey = "abc")
        assertTrue(prod.isConfigured)
        assertEquals("https://sync.example.com", prod.serverBaseURL)
        assertEquals("abc", prod.accessKey)

        val local = SyncServiceConfig.resolve(hostOrUrl = "localhost:8080", accessKey = "abc")
        assertEquals("http://localhost:8080", local.serverBaseURL)

        val loopback = SyncServiceConfig.resolve(hostOrUrl = "127.0.0.1:8080", accessKey = "abc")
        assertEquals("http://127.0.0.1:8080", loopback.serverBaseURL)

        val explicit = SyncServiceConfig.resolve(hostOrUrl = "https://alt.example.com:8443", accessKey = "abc")
        assertEquals("https://alt.example.com:8443", explicit.serverBaseURL)
    }

    @Test
    fun testPlayerIdentityBindingAndUploadTargets() {
        val empty = PlayerIdentity()
        assertEquals("未绑定", empty.boundChannelsSummary)
        assertEquals(ChannelBindingStatus.UNAVAILABLE, empty.bindingStatus(SyncChannelKind.SELF_HOSTED, cnDirectAvailable = false))
        assertEquals(ChannelBindingStatus.UNBOUND, empty.bindingStatus(SyncChannelKind.SELF_HOSTED, cnDirectAvailable = true))
        assertEquals(ChannelBindingStatus.UNBOUND, empty.bindingStatus(SyncChannelKind.LXNS, cnDirectAvailable = true))
        assertEquals(ChannelBindingStatus.UNBOUND, empty.bindingStatus(SyncChannelKind.DIVING_FISH, cnDirectAvailable = true))
        assertTrue(empty.uploadTargets.isEmpty())

        val readOnlyIdentity = PlayerIdentity(
            selfHosted = SelfHostedBinding(externalUserId = 1001L, displayName = "国服号", playerRating = 15000, boundAtEpochMs = 1000L),
            lxns = LXNSBinding(authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "oidc_1", displayName = "落雪号", friendCode = null, hasWriteScope = false, boundAtEpochMs = 1000L)
        )
        assertEquals(ChannelBindingStatus.BOUND, readOnlyIdentity.bindingStatus(SyncChannelKind.SELF_HOSTED, cnDirectAvailable = true))
        assertEquals(ChannelBindingStatus.NEEDS_REAUTH, readOnlyIdentity.bindingStatus(SyncChannelKind.LXNS, cnDirectAvailable = true))
        assertEquals("国服直连 · 落雪（需重新授权）", readOnlyIdentity.boundChannelsSummary)
        assertTrue(readOnlyIdentity.uploadTargets.isEmpty())

        val fullIdentity = PlayerIdentity(
            selfHosted = SelfHostedBinding(externalUserId = 1001L, displayName = "国服号", playerRating = 15000, boundAtEpochMs = 1000L),
            lxns = LXNSBinding(authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "oidc_1", displayName = "落雪号", friendCode = null, hasWriteScope = true, boundAtEpochMs = 1000L),
            divingFish = DivingFishBinding(authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD, accountKey = "df1", username = "df1", nickname = "水鱼号", boundAtEpochMs = 1000L)
        )
        assertEquals(ChannelBindingStatus.BOUND, fullIdentity.bindingStatus(SyncChannelKind.LXNS, cnDirectAvailable = true))
        assertEquals(ChannelBindingStatus.BOUND, fullIdentity.bindingStatus(SyncChannelKind.DIVING_FISH, cnDirectAvailable = true))
        assertEquals("国服直连 · 落雪 · 水鱼", fullIdentity.boundChannelsSummary)
        assertEquals(listOf(SyncChannelKind.LXNS, SyncChannelKind.DIVING_FISH), fullIdentity.uploadTargets)
    }

    @Test
    fun testPlayerIdentityLastSyncTextFormatting() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        fun epochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            Calendar.getInstance(tz, Locale.ROOT).apply {
                set(year, month - 1, day, hour, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

        val nowMs = epochMs(2026, 5, 20, 15, 0)
        assertNull(PlayerIdentity(lastSyncedAtEpochMs = null).lastSyncText(nowMs = nowMs, timeZone = tz))
        assertNull(PlayerIdentity(lastSyncedAtEpochMs = 0L).lastSyncText(nowMs = nowMs, timeZone = tz))

        val todayIdentity = PlayerIdentity(lastSyncedAtEpochMs = epochMs(2026, 5, 20, 9, 5))
        assertEquals("上次同步 今天 09:05", todayIdentity.lastSyncText(nowMs = nowMs, timeZone = tz))

        val yesterdayIdentity = PlayerIdentity(lastSyncedAtEpochMs = epochMs(2026, 5, 19, 23, 45))
        assertEquals("上次同步 昨天 23:45", yesterdayIdentity.lastSyncText(nowMs = nowMs, timeZone = tz))

        val olderIdentity = PlayerIdentity(lastSyncedAtEpochMs = epochMs(2026, 5, 2, 8, 30))
        assertEquals("上次同步 05-02 08:30", olderIdentity.lastSyncText(nowMs = nowMs, timeZone = tz))
    }

    @Test
    fun testWritebackSummaryText() {
        assertEquals("", WritebackSummary(results = emptyList()).summaryText)
        val mixed = WritebackSummary(
            results = listOf(
                WritebackChannelStatus(channel = SyncChannelKind.LXNS, uploadedCount = 12, skippedCount = 0, errorMessage = null),
                WritebackChannelStatus(channel = SyncChannelKind.DIVING_FISH, uploadedCount = 0, skippedCount = 0, errorMessage = null)
            )
        )
        assertTrue(mixed.isAllSucceeded)
        assertTrue(mixed.hasAnySucceeded)
        assertEquals("上传成功", mixed.summaryText)

        val failed = WritebackSummary(
            results = listOf(
                WritebackChannelStatus(channel = SyncChannelKind.DIVING_FISH, uploadedCount = 0, skippedCount = 0, errorMessage = "网络超时")
            )
        )
        assertFalse(failed.isAllSucceeded)
        assertFalse(failed.hasAnySucceeded)
        assertEquals("水鱼上传失败：网络超时", failed.summaryText)

        val withSkipped = WritebackSummary(
            results = listOf(
                WritebackChannelStatus(channel = SyncChannelKind.LXNS, uploadedCount = 5, skippedCount = 2, errorMessage = null),
                WritebackChannelStatus(channel = SyncChannelKind.DIVING_FISH, uploadedCount = 0, skippedCount = 1, errorMessage = null)
            )
        )
        assertTrue(withSkipped.isAllSucceeded)
        assertEquals("上传成功", withSkipped.summaryText)

        val partial = WritebackSummary(
            results = listOf(
                WritebackChannelStatus(channel = SyncChannelKind.LXNS, uploadedCount = 3, skippedCount = 0, errorMessage = null),
                WritebackChannelStatus(channel = SyncChannelKind.DIVING_FISH, uploadedCount = 0, skippedCount = 0, errorMessage = "网络超时")
            )
        )
        assertFalse(partial.isAllSucceeded)
        assertTrue(partial.hasAnySucceeded)
        assertEquals("落雪上传成功，水鱼上传失败：网络超时", partial.summaryText)
    }

    @Test
    fun testIdentityB50NameSyncPlanAndUploadEligibility() {
        val empty = PlayerIdentity(label = "备用档案")
        assertEquals("备用档案", empty.primaryDisplayName)
        assertEquals("备用档案", empty.b50PlayerName)
        assertEquals(SyncPlan.None, empty.syncPlan)
        assertFalse(empty.canUploadToProbers)

        val lxnsOnly = PlayerIdentity(
            label = "备用档案",
            customNickname = "  B50昵称  ",
            lxns = LXNSBinding(
                authMethod = ScoreAuthMethod.LXNS_OAUTH,
                accountKey = "o1",
                displayName = "落雪号",
                friendCode = null,
                hasWriteScope = true,
                boundAtEpochMs = 1000L
            )
        )
        assertEquals("落雪号", lxnsOnly.primaryDisplayName)
        assertEquals("B50昵称", lxnsOnly.b50PlayerName)
        assertEquals(SyncPlan.SingleProber(SyncChannelKind.LXNS), lxnsOnly.syncPlan)
        assertFalse(lxnsOnly.canUploadToProbers)

        val dfOnly = PlayerIdentity(
            divingFish = DivingFishBinding(
                authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD,
                accountKey = "d1",
                username = "d1",
                nickname = "水鱼号",
                boundAtEpochMs = 1000L
            )
        )
        assertEquals(SyncPlan.SingleProber(SyncChannelKind.DIVING_FISH), dfOnly.syncPlan)
        assertFalse(dfOnly.canUploadToProbers)

        val dualProber = PlayerIdentity(lxns = lxnsOnly.lxns, divingFish = dfOnly.divingFish)
        assertEquals(SyncPlan.MergedProbers, dualProber.syncPlan)
        assertTrue(dualProber.canUploadToProbers)

        val readOnlyDual = PlayerIdentity(
            lxns = LXNSBinding(
                authMethod = ScoreAuthMethod.LXNS_OAUTH,
                accountKey = "o1",
                displayName = "落雪号",
                friendCode = null,
                hasWriteScope = false,
                boundAtEpochMs = 1000L
            ),
            divingFish = dfOnly.divingFish
        )
        assertEquals(SyncPlan.MergedProbers, readOnlyDual.syncPlan)
        assertEquals(listOf(SyncChannelKind.DIVING_FISH), readOnlyDual.uploadTargets)
        assertTrue(readOnlyDual.canUploadToProbers)

        val cnReadOnlyLXNS = PlayerIdentity(
            selfHosted = SelfHostedBinding(externalUserId = 1001L, displayName = "国服号", playerRating = 15000, boundAtEpochMs = 1000L),
            lxns = readOnlyDual.lxns
        )
        assertEquals(SyncPlan.CNDirectQuick, cnReadOnlyLXNS.syncPlan)
        assertFalse(cnReadOnlyLXNS.canUploadToProbers)

        val cnWriteLXNS = PlayerIdentity(
            selfHosted = cnReadOnlyLXNS.selfHosted,
            lxns = lxnsOnly.lxns
        )
        assertEquals(SyncPlan.CNDirectQuick, cnWriteLXNS.syncPlan)
        assertTrue(cnWriteLXNS.canUploadToProbers)
    }

    @Test
    fun testPureCNWritebackAndSnapshotFiltering() {
        val bundle = loadVectors()
        val activeCandidates = bundle.songs.filter { !it.isUtage && it.ds.size >= 2 }
        assertTrue(activeCandidates.size >= 2)
        val activeSong = activeCandidates[0]
        val disabledSong = activeCandidates[1].copy(isDisabled = true)

        val cnSongsById: Map<Int, SongData> = mapOf(
            activeSong.numericId to activeSong,
            disabledSong.numericId to disabledSong
        )
        val activeIdx = activeSong.ds.size - 1
        val disabledIdx = disabledSong.ds.size - 1
        val unknownDeletedId = 181

        val zeroRecord = ProberRecord(
            achievements = 0.0,
            ds = activeSong.ds[0],
            level = activeSong.level[0],
            levelIndex = 0,
            rate = "d",
            songId = activeSong.numericId,
            title = activeSong.title,
            type = activeSong.type
        )
        val activeRecord = ProberRecord(
            achievements = 100.5,
            ds = activeSong.ds[activeIdx],
            fc = "fc",
            level = activeSong.level[activeIdx],
            levelIndex = activeIdx,
            rate = "sssp",
            songId = activeSong.numericId,
            title = activeSong.title,
            type = activeSong.type
        )
        val disabledRecord = ProberRecord(
            achievements = 100.2,
            ds = disabledSong.ds[disabledIdx],
            level = disabledSong.level[disabledIdx],
            levelIndex = disabledIdx,
            rate = "sss",
            songId = disabledSong.numericId,
            title = disabledSong.title,
            type = disabledSong.type
        )
        val deletedRecord = ProberRecord(
            achievements = 99.8,
            ds = 13.5,
            level = "13+",
            levelIndex = 3,
            rate = "sssp",
            songId = unknownDeletedId,
            title = "Deleted Song",
            type = MaimaiConstants.CHART_TYPE_SD
        )

        assertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(zeroRecord, cnSongsById))
        assertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(disabledRecord, cnSongsById))
        assertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(deletedRecord, cnSongsById))
        assertTrue(ScoreSyncEngine.isEligibleForCNProberUpload(activeRecord, cnSongsById))

        val records = listOf(zeroRecord, activeRecord, disabledRecord, deletedRecord)
        val lxnsResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords = records,
            cloudRecords = emptyList(),
            cnSongsById = cnSongsById
        )
        assertEquals(1, lxnsResult.uploads.size)
        assertEquals(2, lxnsResult.skippedDeletedCount)
        assertTrue(disabledSong.numericId in lxnsResult.sampleSkippedSongIds)
        assertTrue(unknownDeletedId in lxnsResult.sampleSkippedSongIds)

        val dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords = records,
            cloudRecords = emptyList(),
            songsById = cnSongsById,
            cnSongsById = cnSongsById,
            musicTitlesById = mapOf(activeSong.numericId to activeSong.title)
        )
        assertEquals(1, dfResult.uploads.size)
        assertEquals(activeSong.title, dfResult.uploads[0].title)
        assertEquals(2, dfResult.skippedDeletedCount)

        val snapAll = ScoreSyncEngine.computeCNRatingSnapshot(records, cnSongsById)
        val snapActive = ScoreSyncEngine.computeCNRatingSnapshot(listOf(activeRecord), cnSongsById)
        assertEquals(snapActive, snapAll)
        assertTrue(snapAll.cnRating > 0)
    }

    @Test
    fun testLegacyB50NicknameMigration() {
        val initial = listOf(
            PlayerIdentity(label = "档案1", customNickname = ""),
            PlayerIdentity(label = "档案2", customNickname = "已有名称")
        )

        val skipped = ScoreSyncEngine.migrateLegacyB50Nickname(
            identities = initial,
            legacyUseProberNickname = true,
            legacyCustomNickname = "旧昵称"
        )
        assertFalse(skipped.didChange)
        assertEquals("", skipped.identities[0].customNickname)

        val migrated = ScoreSyncEngine.migrateLegacyB50Nickname(
            identities = initial,
            legacyUseProberNickname = false,
            legacyCustomNickname = "  新B50名  "
        )
        assertTrue(migrated.didChange)
        assertEquals("新B50名", migrated.identities[0].customNickname)
        assertEquals("已有名称", migrated.identities[1].customNickname)
    }

    @Test
    fun testSongFilterAlwaysHidesDisabledSongs() {
        val activeSong = loadVectors().songs.first { !it.isUtage }
        val disabledSong = activeSong.copy(
            id = "181",
            title = "Deleted Track",
            isDisabled = true
        )

        val filtered = SongFilter.apply(
            songs = listOf(activeSong, disabledSong),
            criteria = SongFilterCriteria(),
            region = MaimaiConstants.ServerRegion.CN
        )
        assertEquals(listOf(activeSong.numericId), filtered.map { it.numericId })
    }

    @Test
    fun testFailClosedWritebackWhenCNCatalogEmpty() {
        val bundle = loadVectors()
        val songsById = bundle.songs.associateBy { it.numericId }
        val localRecord = ProberRecord(
            achievements = 100.5,
            ds = 12.4,
            fc = "ap",
            levelIndex = 3,
            songId = 8,
            title = "True Love Song",
            type = "SD"
        )
        val emptyCatalog = emptyMap<Int, SongData>()

        assertFalse(
            ScoreSyncEngine.isEligibleForCNProberUpload(record = localRecord, cnSongsById = emptyCatalog)
        )
        assertFalse(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords = listOf(localRecord),
                cloudRecords = emptyList(),
                cnSongsById = emptyCatalog
            )
        )

        val lxResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords = listOf(localRecord),
            cloudRecords = emptyList(),
            cnSongsById = emptyCatalog
        )
        assertTrue(lxResult.uploads.isEmpty())
        assertEquals(1, lxResult.skippedDeletedCount)

        val dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords = listOf(localRecord),
            cloudRecords = emptyList(),
            songsById = songsById,
            cnSongsById = emptyCatalog,
            musicTitlesById = mapOf(8 to "True Love Song")
        )
        assertTrue(dfResult.uploads.isEmpty())
        assertEquals(1, dfResult.skippedDeletedCount)
    }

    @Test
    fun testPlayerIdentityLossyDecodeAndLegacyFields() {
        val rawJson = """
            [
              {
                "id": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "label": "主号",
                "lastSyncMode": "future_mode"
              },
              {
                "bad": 1
              }
            ]
        """.trimIndent()
        val recovered = AccountCredentialStore.decodeIdentitiesLossy(rawJson)
        assertTrue(recovered != null && recovered.size == 1)
        val item = recovered!![0]
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", item.id)
        assertEquals("主号", item.label)
        assertEquals("", item.customNickname)
        assertFalse(item.hasMixedScoreSources)
        assertNull(item.lastSyncMode)
    }

    @Test
    fun testPendingHistoryUsesScoresFromItsOwnBatch() {
        val tempDir = Files.createTempDirectory("maimai_hist_torn").toFile()
        try {
            val bundle = loadVectors()
            val songsById = bundle.songs.associateBy { it.numericId }
            val store = RecordRepository(tempDir, ::TestArchiveDatabase)
            val id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val player = PlayerIdentity(id = id)
            val sample = ArchiveObservation("cn.full", id, 0, "complete")
            val records = bundle.cnRatingSnapshot.records
            val reduced = records.take(1)
            store.save(records, player, SyncGenerations().capture(id), SyncMode.FULL, 500, listOf(sample), emptyMap())
            store.save(reduced, player, SyncGenerations().capture(id), SyncMode.FULL, 600, listOf(sample), emptyMap())
            assertTrue(store.loadHistory(player).isEmpty())
            val pending = store.loadPlayerArchive(player)
            val selected = pending.batches.single()
            assertEquals(600L, selected.observedAtMs)
            assertNull(selected.rating)
            assertFalse(selected.isLegacy)
            val review = store.loadArchiveReview(player, selected.seq)
            val comparison = requireNotNull(review.comparison)
            assertEquals(500L, comparison.previousAtMs)
            assertTrue(comparison.changes.isEmpty())
            store.prepare(player, songsById)
            store.prepare(player, songsById)
            val entries = store.loadHistory(player)
            assertEquals(listOf(500L, 600L), entries.map { it.timestampEpochMs })
            assertEquals(listOf(true, false), entries.map { it.isBadgeBaseline })
            assertEquals(listOf(914, 280), entries.map { it.cnRating })
            val prepared = store.loadPlayerArchive(player)
            assertEquals(listOf(comparison.previousSeq, selected.seq), prepared.batches.map { it.seq })
            assertEquals(listOf(500L, 600L), prepared.batches.map { it.observedAtMs })
            assertEquals(entries, prepared.batches.mapNotNull { it.rating })
            assertEquals(listOf(comparison.previousSeq), prepared.earlierBatches(selected.seq))
            assertNull(store.loadArchiveReview(player, comparison.previousSeq).comparison)
            assertEquals(review, store.loadArchiveReview(player, selected.seq))
            assertEquals(reduced, store.load(player))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testSyncDiagnosticsRedactsSensitiveTokens() {
        val raw = "err\nSGWCMAIDabc123def Bearer tok_abc.def jwt_token=sec_val token=mysecret123 cookie:sid999 hash=0123456789abcdef0123456789abcdef"
        val sanitized = SyncDiagnostics.sanitize(raw, limit = 400)
        assertFalse(sanitized.contains("\n"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertFalse(sanitized.contains("SGWCMAIDabc123def"))
        assertFalse(sanitized.contains("tok_abc.def"))
        assertFalse(sanitized.contains("sec_val"))
        assertFalse(sanitized.contains("mysecret123"))
        assertFalse(sanitized.contains("sid999"))
        assertFalse(sanitized.contains("0123456789abcdef0123456789abcdef"))
    }
    @Test
    fun testFeedbackValidationCooldownAndCrashSummary() {
        val raw = "Bearer secret-token\npassword=super-secret https://example.com/path"
        val sanitized = FeedbackService.sanitizeDiagnosticsForUpload(raw)
        assertFalse(sanitized.contains("secret-token"))
        assertFalse(sanitized.contains("super-secret"))
        assertEquals(sanitized, FeedbackService.sanitizeDiagnosticsForUpload(sanitized))
        assertTrue(FeedbackService.sanitizeDiagnosticsForUpload("文".repeat(70000)).length <= 65536)
        val crash = "jwt_token=secret-token"
        val preview = FeedbackService.buildAttachmentPreview(raw, crash)
        assertFalse(preview.contains("secret-token"))
        assertTrue(preview.contains("崩溃摘要"))
        assertEquals("", FeedbackService.buildAttachmentPreview(null, ""))
        val body = FeedbackService.buildRequestBody(FeedbackCategory.SYNC, "  同步失败  ", "  ", "1.2.1", "17", raw, crash)
        val request = MaimaiAPI.json.parseToJsonElement(body.decodeToString()) as kotlinx.serialization.json.JsonObject
        assertEquals("同步失败", (request["message"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("sync", (request["category"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse(request.containsKey("contact"))
        assertEquals(sanitized, (request["diagnosticsText"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("【同步日志】\n$sanitized\n\n【崩溃摘要】\n${(request["crashSummary"] as kotlinx.serialization.json.JsonPrimitive).content}", preview)
        for (message in listOf(" ", "a".repeat(4001), "🎵".repeat(2001))) {
            assertTrue(runCatching { FeedbackService.buildRequestBody(FeedbackCategory.BUG, message, null, "1", "17", null, null) }.isFailure)
        }
        assertTrue(runCatching { FeedbackService.buildRequestBody(FeedbackCategory.BUG, "反馈", "a".repeat(201), "1", "17", null, null) }.isFailure)
        assertTrue(runCatching { FeedbackService.buildRequestBody(FeedbackCategory.BUG, "a".repeat(4000), "a".repeat(200), "1", "17", null, null) }.isSuccess)
        assertTrue(runCatching { FeedbackService.buildRequestBody(FeedbackCategory.BUG, "反馈", null, "1", "17", "文".repeat(65536), null) }.isFailure)
        assertTrue(FeedbackService.isCooldownActive(100_000L, 100_000L))
        assertTrue(FeedbackService.isCooldownActive(100_000L, 159_000L))
        assertFalse(FeedbackService.isCooldownActive(100_000L, 99_000L))
        assertFalse(FeedbackService.isCooldownActive(100_000L, 160_000L))
        assertFalse(FeedbackService.isCooldownActive(null, 100_000L))
        val summary = CrashReportStore.formatCrashSummary("java.lang.IllegalStateException", "password=secret",
            List(30) { "Bearer secret-token " + "文".repeat(500) }, "1.2.1", "2026-12-02T00:00:00Z")
        assertTrue(summary.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
        assertFalse(summary.contains("password=secret"))
        assertFalse(summary.contains("secret-token"))
        assertTrue(summary.contains("timestamp=2026-12-02T00:00:00Z"))
        assertFalse(summary.contains("stack[25]"))
    }

    @Test
    fun testPlayerAvatarIconIdDecodingResolutionAndInitial() {
        // LXNSPlayer icon decoding: extra fields ignored, icon itself optional.
        val withIcon = """{"name":"Tester","rating":15321,"friend_code":123456789,"icon":{"id":42,"name":"ignored","genre":"ignored","extra":1}}"""
        val playerWithIcon = MaimaiAPI.json.decodeFromString<LXNSPlayer>(withIcon)
        assertEquals(42, playerWithIcon.icon?.id)
        val withoutIcon = """{"name":"Tester","rating":15321}"""
        val playerWithoutIcon = MaimaiAPI.json.decodeFromString<LXNSPlayer>(withoutIcon)
        assertNull(playerWithoutIcon.icon)

        // Backwards-compatible binding decoding with and without iconId.
        val legacySelfHosted = """{"externalUserId":1001,"displayName":"国服号","playerRating":15000,"boundAtEpochMs":1000}"""
        assertNull(MaimaiAPI.json.decodeFromString<SelfHostedBinding>(legacySelfHosted).iconId)
        val iconSelfHosted = """{"externalUserId":1001,"displayName":"国服号","playerRating":15000,"boundAtEpochMs":1000,"iconId":7}"""
        assertEquals(7, MaimaiAPI.json.decodeFromString<SelfHostedBinding>(iconSelfHosted).iconId)

        val legacyLXNS = """{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000}"""
        assertNull(MaimaiAPI.json.decodeFromString<LXNSBinding>(legacyLXNS).iconId)
        val iconLXNS = """{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000,"iconId":9}"""
        assertEquals(9, MaimaiAPI.json.decodeFromString<LXNSBinding>(iconLXNS).iconId)

        // Stored identities JSON without iconId loads cleanly and resolves to null.
        val legacyIdentities = """[{"id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","selfHosted":{"externalUserId":1001,"displayName":"国服号","boundAtEpochMs":1000},"lxns":{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000}}]"""
        val decodedLegacy = MaimaiAPI.json.decodeFromString<List<PlayerIdentity>>(legacyIdentities)
        assertEquals(1, decodedLegacy.size)
        assertNull(decodedLegacy[0].resolvedIconId)

        // resolvedIconId precedence: CN Direct wins, non-positive ids are skipped.
        fun selfHosted(iconId: Int?) = SelfHostedBinding(externalUserId = 1001L, displayName = "国服号", boundAtEpochMs = 1000L, iconId = iconId)
        fun lxns(iconId: Int?) = LXNSBinding(authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "oidc_1", displayName = "落雪号", boundAtEpochMs = 1000L, iconId = iconId)
        assertEquals(7, PlayerIdentity(selfHosted = selfHosted(7), lxns = lxns(9)).resolvedIconId)
        assertEquals(9, PlayerIdentity(selfHosted = selfHosted(null), lxns = lxns(9)).resolvedIconId)
        assertEquals(9, PlayerIdentity(selfHosted = selfHosted(0), lxns = lxns(9)).resolvedIconId)
        assertEquals(9, PlayerIdentity(selfHosted = selfHosted(-1), lxns = lxns(9)).resolvedIconId)
        assertNull(PlayerIdentity(selfHosted = selfHosted(0), lxns = lxns(0)).resolvedIconId)
        assertNull(PlayerIdentity(lxns = lxns(null)).resolvedIconId)
        val dfOnly = PlayerIdentity(divingFish = DivingFishBinding(authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD, accountKey = "d1", username = "d1", nickname = "水鱼号", boundAtEpochMs = 1000L))
        assertNull(dfOnly.resolvedIconId)

        // Fallback initial extraction: trim, first grapheme, ASCII uppercased, blank -> null.
        assertEquals("A", PlayerIdentity(selfHosted = SelfHostedBinding(externalUserId = 1L, displayName = "  alice", boundAtEpochMs = 1L)).avatarInitial)
        assertEquals("落", PlayerIdentity(lxns = lxns(null)).avatarInitial)
        assertEquals("水", dfOnly.avatarInitial)
        assertEquals("备", PlayerIdentity(label = "备用档案").avatarInitial)
        assertEquals("玩", PlayerIdentity().avatarInitial)
        assertNull(PlayerIdentity.avatarInitialFor("  "))
        assertNull(PlayerIdentity.avatarInitialFor(""))
        assertEquals("B", PlayerIdentity.avatarInitialFor("bob"))
        assertEquals("🎵", PlayerIdentity.avatarInitialFor("🎵music"))
        assertEquals("1", PlayerIdentity.avatarInitialFor("123abc"))

        assertEquals("https://assets2.lxns.net/maimai/icon/42.png", CoverImageManager.playerIconUrl(42))
    }

    @Test
    fun testLXNSReauthorizationChecksPlayerEvenAfterUnbinding() {
        val channel = SyncChannelKind.LXNS
        val binding = LXNSBinding(ScoreAuthMethod.LXNS_OAUTH, "oidc_synthetic", "A", 101L, true, 1L)
        val first = PlayerIdentity(lxns = binding).recordBindingChange(channel, null)
        val removed = first.copy(lxns = null).recordBindingChange(channel, first)
        val restored = Json.decodeFromString<PlayerIdentity>(Json.encodeToString(removed))
        // Older OAuth reauthorization could clear the live code while retaining the proof.
        val cleared = first.copy(lxns = binding.copy(friendCode = null))
        for (code in listOf(null, 0L, -1L, 202L)) {
            for (old in listOf(first, restored, cleared)) {
                val candidate = old.copy(lxns = binding.copy(friendCode = code))
                assertThrows(MaimaiAPIException.InvalidPayload::class.java) { candidate.recordBindingChange(channel, old) }
            }
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) { cleared.confirmingLXNSPlayer(code) }
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) { cleared.confirmingLXNSPlayer(code, forUpload = true) }
        }
        val stale = first.copy(lxns = binding.copy(friendCode = 202L))
        assertThrows(MaimaiAPIException.InvalidPayload::class.java) { stale.confirmingLXNSPlayer(202L) }
        val matching = binding.copy(authMethod = ScoreAuthMethod.LXNS_PERSONAL_TOKEN, accountKey = "fc_101")
        val rebound = restored.copy(lxns = matching).recordBindingChange(channel, restored)
        assertEquals(first.archiveLink(channel).id, rebound.archiveLink(channel).id)
        assertEquals(3L, rebound.archiveLink(channel).version)
        assertEquals(rebound, rebound.confirmingLXNSPlayer(101L, forUpload = true))
    }

    @Test
    fun testLXNSFirstConfirmedPlayerPinsWithoutChangingScopeOrGeneration() {
        val channel = SyncChannelKind.LXNS
        val binding = LXNSBinding(ScoreAuthMethod.LXNS_OAUTH, "oidc_synthetic", "A", null, false, 1L)
        val legacy = PlayerIdentity(lxns = binding)
        for (original in listOf(legacy, legacy.recordBindingChange(channel, null))) {
            assertEquals(original, original.confirmingLXNSPlayer(null))
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) { original.confirmingLXNSPlayer(0L, forUpload = true) }
            val confirmed = original.confirmingLXNSPlayer(101L)
            assertEquals(binding.copy(friendCode = 101L), confirmed.lxns)
            assertEquals(original.archiveLink(channel).version, confirmed.archiveLink(channel).version)
            assertEquals(original.archiveLink(channel).id, confirmed.archiveLink(channel).id)
            assertTrue(confirmed.archiveLink(channel).friendProof != null)
            assertEquals(confirmed, confirmed.confirmingLXNSPlayer(101L))
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) { confirmed.confirmingLXNSPlayer(202L, forUpload = true) }
        }
        val keyOnly = legacy.copy(lxns = binding.copy(accountKey = "fc_101", authMethod = ScoreAuthMethod.LXNS_PERSONAL_TOKEN))
        assertThrows(MaimaiAPIException.InvalidPayload::class.java) { keyOnly.confirmingLXNSPlayer(null) }
        assertThrows(MaimaiAPIException.InvalidPayload::class.java) { keyOnly.confirmingLXNSPlayer(202L) }
        assertEquals(101L, keyOnly.confirmingLXNSPlayer(101L).lxns?.friendCode)
    }

    @Test
    fun testLXNSNonPositiveFriendCodesNeverMatchDifferentPersonalTokens() {
        val first = LXNSBinding.personalTokenAccountKey("synthetic-a", null)
        assertTrue(first.startsWith("lxns_pt_"))
        assertEquals(first, LXNSBinding.personalTokenAccountKey("synthetic-a", 0L))
        assertEquals(first, LXNSBinding.personalTokenAccountKey("synthetic-a", -1L))
        assertFalse(first == LXNSBinding.personalTokenAccountKey("synthetic-b", 0L))
        assertEquals("fc_101", LXNSBinding.personalTokenAccountKey("synthetic-b", 101L))
        val invalid = LXNSBinding(ScoreAuthMethod.LXNS_PERSONAL_TOKEN, "fc_0", "A", 0L, true, 1L)
        assertThrows(MaimaiAPIException.InvalidPayload::class.java) {
            PlayerIdentity(lxns = invalid).recordBindingChange(SyncChannelKind.LXNS, null)
        }
    }

}
