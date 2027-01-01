package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartStatEntry
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerDecoration
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.services.CN2027DSFallback
import dev.sorrowrain.starfold.services.CN2027DSOverride
import dev.sorrowrain.starfold.services.CatalogDownloadException
import dev.sorrowrain.starfold.services.CatalogPolicy
import dev.sorrowrain.starfold.services.CatalogRelease
import dev.sorrowrain.starfold.services.CatalogRequest
import dev.sorrowrain.starfold.services.CatalogSetup
import dev.sorrowrain.starfold.services.CatalogSetupPhase
import dev.sorrowrain.starfold.services.CatalogSync
import dev.sorrowrain.starfold.services.CatalogSyncActivity
import dev.sorrowrain.starfold.services.CatalogSyncMode
import dev.sorrowrain.starfold.services.CatalogSyncSource
import dev.sorrowrain.starfold.services.CatalogSyncTarget
import dev.sorrowrain.starfold.services.DXDataIdMap
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.DataSyncNotice
import dev.sorrowrain.starfold.services.TrophyMetadata
import dev.sorrowrain.starfold.views.CatalogResourceActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class CatalogSyncTests {
    private val songs = """
        {"versions":[{"id":1,"title":"V","version":26000}],"songs":[
          {"id":8,"title":"Track","genre":"maimai","artist":"A","bpm":120,"version":26000,
           "release_date":"2027-01-01","difficulties":{"standard":[],"dx":[
            {"type":"dx","difficulty":0,"level":"5","level_value":5.2}]}}],"future":true}
    """
    private val addedSong = """
        {"id":9,"title":"New","genre":"maimai","artist":"A","bpm":120,"version":26000,
         "difficulties":{"standard":[],"dx":[{"type":"dx","difficulty":0,"level":"5","level_value":5.5}]}}
    """
    private val aliases = """{"aliases":[{"song_id":8,"aliases":["Name"]}]}"""
    private val plates = """
        {"plates":[{"id":1,"name":"彩極","genre":"実績","required":[{"difficulties":[0,1,2,3],
          "songs":[{"id":8,"type":"dx"},{"id":9,"type":"dx"}]}]}]}
    """
    private val stats = """{"charts":{"10008":[{"fit_diff":5.4}]},"diff_data":{"5":{"achievements":98.2}}}"""
    private val overseas = """
        {"songs":[{"songId":"track","category":"maimai","title":"Overseas","artist":"A","imageName":"a.png",
          "version":"V","sheets":[{"type":"dx","difficulty":"basic","level":"5","regions":{"jp":true,"intl":true}}]}]}
    """
    private val mapping = """
        {"versions":[{"version":"V"}],"songs":[{"category":"maimai","title":"Overseas","sheets":[
          {"type":"dx","difficulty":"basic","internalId":42,"internalLevelValue":5.2}]}]}
    """

    private fun stubRelease(version: Long, verifiedAt: Map<String, Long> = emptyMap()) =
        CatalogRelease(version, emptyMap(), emptyMap(), verifiedAt = verifiedAt)

    private class Fixture(
        private val signed: Map<String, String>,
        private val direct: Map<String, String> = emptyMap(),
        private val offline: Boolean = false,
        private val firstVersion: Long = 1L,
        private val verifiedAt: Map<String, Long> = emptyMap()
    ) {
        val requests = CopyOnWriteArrayList<CatalogRequest>()
        val reads = CopyOnWriteArrayList<String>()
        val origins = CopyOnWriteArrayList<String>()

        fun batch(request: CatalogRequest = CatalogRequest.AUTOMATIC) = CatalogSync(
            request,
            release = {
                requests.add(it)
                if (offline) throw IOException("offline")
                CatalogRelease(firstVersion + requests.size - 1L, emptyMap(), emptyMap(), verifiedAt = verifiedAt)
            },
            dataset = { key, snapshot ->
                reads.add(snapshot.configVersion.toString() + "/" + key)
                signed[key]?.encodeToByteArray() ?: throw IOException("missing data")
            },
            direct = {
                val key = it.name.lowercase()
                origins.add(key)
                direct[key]?.encodeToByteArray() ?: throw IOException("offline")
            }
        )
    }

    @Test
    fun testCatalogSetupDefersAllRequestsAndRemembersLaterUntilManualDownload() = runTest {
        var saved: Boolean? = null
        val setup = CatalogSetup(this) { saved = it }
        assertEquals(CatalogSetupPhase.PREPARING, setup.phase)
        assertFalse(setup.choose(true))
        setup.restore(saved, hasCoverPacks = false)
        setup.continueInBackground()
        assertEquals(CatalogSetupPhase.PROMPT, setup.phase)
        assertFalse(setup.hasDecision)
        assertNull(setup.download(manual = true, covers = { error("No decision yet") }, metadata = { error("No decision yet") }))
        assertNull(setup.download(manual = false, covers = { error("No decision yet") }, metadata = { error("No decision yet") }))
        assertTrue(setup.choose(false))
        assertFalse(setup.choose(true))
        assertEquals(CatalogSetupPhase.READY, setup.phase)
        assertEquals(false, saved)
        assertTrue(setup.allowsRefresh(manual = true))
        assertNull(setup.download(manual = false, covers = { error("Deferred") }, metadata = { error("Deferred") }))

        val reopened = CatalogSetup(this) { saved = it }
        reopened.restore(saved, hasCoverPacks = true)
        assertEquals(CatalogSetupPhase.READY, reopened.phase)
        assertFalse(reopened.enabled)
        assertNull(reopened.networkChanged(null, retryDate = { null }, start = { null }))
        assertNull(reopened.networkChanged(1L, retryDate = { null }, start = {
            error("Choosing later must suppress foreground and reconnect checks")
        }))
        var covers = 0
        var metadata = 0
        val first = requireNotNull(reopened.download(manual = true, covers = { covers++ },
            metadata = { metadata++ }, missingMetadata = { metadata == 0 }))
        assertEquals(true, saved)
        first.await()
        requireNotNull(reopened.download(manual = true, covers = { covers++ }, metadata = { metadata++ })).await()
        assertEquals(2, covers)
        assertEquals(1, metadata)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun testReconnectDuringOfflineLaunchResumesSilentlyAfterEachCooldown() = runTest {
        supervisorScope {
            val failedAt = 1_000_000L
            fun now() = failedAt + testScheduler.currentTime
            val setup = CatalogSetup(this, now = ::now) { error("Already opted in") }
            setup.restore(saved = true, hasCoverPacks = false)
            assertNull(setup.networkChanged(null, retryDate = { null }, start = { null }))
            val target = CatalogSyncTarget.SONGS
            var missing = true
            val checks = mutableListOf<Long>()
            var recovered: Deferred<Unit>? = null
            val launch = requireNotNull(setup.download(manual = false, covers = {
                throw IOException("offline")
            }, metadata = {}, missingMetadata = { missing }, notice = { error("Silent launch") }))
            val resume = requireNotNull(setup.networkChanged(1L, retryDate = {
                target.retryDate(if (missing) failedAt else null, now())
            }, start = {
                checks += now() - failedAt
                recovered = setup.download(manual = false, covers = {}, metadata = {
                    if (target.mode(lastSync = null, attempted = failedAt, now = now()) != null) missing = false
                }, missingMetadata = { missing }, notice = { error("Silent recovery") })
                recovered
            }))
            assertNull(setup.networkChanged(1L, retryDate = { null }, start = { error("Duplicate callback") }))
            assertTrue(runCatching { launch.await() }.exceptionOrNull() is IOException)
            resume.join()
            requireNotNull(recovered).await()
            assertFalse(missing)
            assertEquals(listOf(15_000L, 600_000L), checks)
            assertEquals(CatalogSetupPhase.READY, setup.phase)
            assertEquals(failedAt + 300_000L, CatalogSyncTarget.STATS.retryDate(failedAt, now()))
            assertNull(target.retryDate(now() + 1L, now()))
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun testRouteHandoffRetriesUnavailableManifestEvenWhenCachedResourcesWereComplete() = runTest {
        val setup = CatalogSetup(this, now = { testScheduler.currentTime }) { }
        setup.restore(saved = true, hasCoverPacks = true)
        val offline = Fixture(emptyMap(), offline = true)
        val batch = offline.batch()
        val checks = mutableListOf<Long>()
        fun route(id: Long) = setup.networkChanged(id, retryDate = { null }, start = {
            checks += testScheduler.currentTime
            null
        })
        val launch = requireNotNull(setup.download(manual = false, covers = {}, metadata = {
            batch.publishedRelease()
            setup.manifestUnavailable = batch.manifestUnavailable()
        }, missingMetadata = { false }))
        assertNull(route(1L))
        val handoff = requireNotNull(route(2L))
        assertNull(route(2L))
        launch.await()
        handoff.join()
        assertEquals(listOf(CatalogRequest.AUTOMATIC), offline.requests)
        assertEquals(listOf(15_000L), checks)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun testBackgroundDiscardsQueuedRetryAndNextForegroundRecoversOnce() = runTest {
        supervisorScope {
            val setup = CatalogSetup(this, now = { testScheduler.currentTime }) { }
            setup.restore(saved = true, hasCoverPacks = false)
            val offline = requireNotNull(setup.download(manual = false, covers = {
                throw IOException("offline")
            }, metadata = {}))
            assertTrue(runCatching { offline.await() }.exceptionOrNull() is IOException)
            var starts = 0
            var download: Deferred<Unit>? = null
            fun connection(available: Boolean) = setup.networkChanged(if (available) 1L else null, retryDate = { null }, start = {
                starts++
                download = setup.download(manual = false, covers = {}, metadata = {})
                download
            })
            connection(false)
            connection(true)
            testScheduler.advanceTimeBy(1_000L)
            connection(false)
            testScheduler.advanceTimeBy(19_000L)
            assertEquals(0, starts)
            connection(true)?.join()
            requireNotNull(download).await()
            connection(false)
            connection(true)?.join()
            assertEquals(1, starts)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun testForegroundRecoveryYieldsToManualAndCancelsOnlyTheWaiter() = runTest {
        val now = 1_000_000L
        val setup = CatalogSetup(this, now = { now }) { }
        setup.restore(saved = true, hasCoverPacks = true)
        var missing = true
        var starts = 0
        fun connection(available: Boolean) = setup.networkChanged(if (available) 1L else null, retryDate = {
            CatalogSyncTarget.STATS.retryDate(if (missing) now else null, now)
        }, start = {
            starts++
            null
        })
        connection(false)
        val pending = requireNotNull(connection(true))
        val manual = requireNotNull(setup.download(manual = true, covers = {}, metadata = {
            kotlinx.coroutines.yield()
            missing = false
        }, missingMetadata = { missing }))
        assertNull(connection(false))
        val foreground = requireNotNull(connection(true))
        manual.await()
        pending.join()
        foreground.join()
        assertFalse(missing)
        assertEquals(0, starts)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun testManualOptInWithCompleteMetadataOnlyChecksCovers() = runTest {
        var saved: Boolean? = null
        val setup = CatalogSetup(this) { saved = it }
        setup.restore(saved = false, hasCoverPacks = false)
        var covers = 0
        requireNotNull(setup.download(manual = true, covers = { covers++ },
            metadata = { error("Metadata already complete") }, missingMetadata = { false })).await()
        assertEquals(true, saved)
        assertEquals(1, covers)
        assertTrue(setup.allowsRefresh(manual = false))
    }

    @Test
    fun testSettingsJoinsSilentLaunchWithoutHidingIncompleteMetadata() = runTest {
        supervisorScope {
            val setup = CatalogSetup(this) { }
            setup.restore(saved = true, hasCoverPacks = true)
            val launch = requireNotNull(setup.download(manual = false, covers = {}, metadata = {},
                missingMetadata = { true }, notice = { error("Silent launch") }))
            val joined = requireNotNull(setup.download(manual = true, covers = { error("Duplicate") },
                metadata = { error("Duplicate") }))
            assertTrue(launch === joined)
            assertTrue(runCatching { joined.await() }.exceptionOrNull() is CatalogDownloadException)
        }
    }

    @Test
    fun testCatalogSetupConsumesChoiceOnceAndKeepsBackgroundWork() = runTest {
        val writes = mutableListOf<Boolean>()
        val setup = CatalogSetup(this) { writes += it }
        setup.restore(saved = null, hasCoverPacks = false)
        assertTrue(setup.choose(true))
        assertFalse(setup.choose(false))
        assertEquals(CatalogSetupPhase.DOWNLOADING, setup.phase)
        var downloads = 0
        var metadata = 0
        val task = requireNotNull(setup.download(manual = false, covers = { downloads++ }, metadata = { metadata++ }))
        setup.continueInBackground()
        assertEquals(CatalogSetupPhase.READY, setup.phase)
        val joined = requireNotNull(setup.download(manual = true, covers = { error("Duplicated work") }, metadata = { error("Duplicated work") }))
        joined.await()
        task.await()
        assertEquals(1, downloads)
        assertEquals(1, metadata)
        assertEquals(listOf(true), writes)

        val reopened = CatalogSetup(this) { writes += it }
        reopened.restore(saved = writes.last(), hasCoverPacks = false)
        assertEquals(CatalogSetupPhase.READY, reopened.phase)
        val silent = requireNotNull(reopened.download(manual = false, covers = { downloads++ }, metadata = { metadata++ }))
        assertEquals(CatalogSetupPhase.READY, reopened.phase)
        silent.await()
        assertEquals(2, downloads)
        assertEquals(2, metadata)
        assertEquals(listOf(true), writes)
    }

    @Test
    fun testCatalogSetupMigratesBothPacksAndLeavesDownloadingOnFailure() = runTest {
        val writes = mutableListOf<Boolean>()
        val upgraded = CatalogSetup(this) { writes += it }
        upgraded.restore(saved = null, hasCoverPacks = true)
        assertEquals(CatalogSetupPhase.READY, upgraded.phase)
        assertTrue(upgraded.enabled)
        assertEquals(listOf(true), writes)

        supervisorScope {
            val fresh = CatalogSetup(this) { }
            fresh.restore(saved = null, hasCoverPacks = false)
            assertTrue(fresh.choose(true))
            var finishedMetadata = false
            val failed = requireNotNull(fresh.download(manual = false, covers = {
                throw IOException("offline")
            }, metadata = {
                kotlinx.coroutines.yield()
                finishedMetadata = true
            }))
            val joined = requireNotNull(fresh.download(manual = true, covers = { error("Duplicate") }, metadata = { error("Duplicate") }))
            assertTrue(runCatching { joined.await() }.exceptionOrNull() is IOException)
            assertTrue(runCatching { failed.await() }.isFailure)
            assertTrue(finishedMetadata)
            assertEquals(CatalogSetupPhase.READY, fresh.phase)
            assertTrue(fresh.enabled)
        }
    }

    @Test
    fun testCancelledStatsWaitsForCoversWithoutNoticeOrAutomaticReplay() = runTest {
        for (coverFails in listOf(false, true)) {
            val setup = CatalogSetup(this) { }
            setup.restore(saved = true, hasCoverPacks = true)
            val actions = CatalogResourceActions()
            val batch = CatalogSync(CatalogRequest.RETRY_INCOMPLETE, release = { stubRelease(1L) },
                dataset = { _, _ -> throw IOException("Canceled") }, direct = { error("No fallback") })
            var finished = false
            val task = requireNotNull(setup.download(manual = true, covers = {
                kotlinx.coroutines.yield()
                finished = true
                if (coverFails) throw IOException("Bad response")
            }, metadata = {
                batch.stats(0)
                setup.manifestUnavailable = batch.manifestUnavailable()
            }, missingMetadata = { true }, notice = { error("Unexpected banner") }))
            assertNull(setup.networkChanged(1L, retryDate = { null }, start = { null }))
            val pending = requireNotNull(setup.networkChanged(2L, retryDate = { null }, start = {
                error("A cancellation must not start another download")
            }))
            val outcome = runCatching {
                actions.perform(CatalogResourceActions.Action.UPDATE, actions.revision) { task.await() }
            }
            pending.join()
            assertTrue(outcome.exceptionOrNull() is CancellationException)
            assertNull(actions.takeNotice(0L))
            assertTrue(finished)
            assertFalse(setup.retrying)
            requireNotNull(setup.download(manual = true, covers = {}, metadata = {})).await()
        }
    }

    @Test
    fun testCancelledCoverRequestReleasesSetupAndAllowsRetry() = runTest {
        val setup = CatalogSetup(this) { }
        setup.restore(saved = null, hasCoverPacks = false)
        assertTrue(setup.choose(true))
        var metadataFinished = false
        val task = requireNotNull(setup.download(manual = false, covers = {
            throw CancellationException("Cancelled cover request")
        }, metadata = {
            kotlinx.coroutines.yield()
            metadataFinished = true
        }))
        assertTrue(runCatching { task.await() }.exceptionOrNull() is CancellationException)
        assertTrue(metadataFinished)
        assertEquals(CatalogSetupPhase.READY, setup.phase)
        requireNotNull(setup.download(manual = true, covers = {}, metadata = { error("Unexpected retry") })).await()
    }

    @Test
    fun testFirstDownloadReportsOnceAndImmediatelyRetriesOnlyIncompleteResources() = runTest {
        supervisorScope {
            val setup = CatalogSetup(this) { }
            setup.restore(saved = null, hasCoverPacks = false)
            assertTrue(setup.choose(true))
            val notices = mutableListOf<DataSyncNotice?>()
            var missing = true
            var metadata = 0
            var covers = 0
            fun start(retry: Boolean) = setup.download(manual = retry, retry = retry, covers = {
                covers++
                if (covers == 1) throw IOException("offline")
            }, metadata = {
                metadata++
                if (metadata == 3) missing = false
            }, missingMetadata = { missing }, notice = { notices += it })
            val initial = requireNotNull(start(retry = false))
            setup.continueInBackground()
            assertTrue(runCatching { initial.await() }.isFailure)
            assertEquals(CatalogSetupPhase.READY, setup.phase)
            assertEquals(1, notices.size)
            assertEquals(DataSyncNotice.Kind.RESOURCES, notices.single()?.kind)
            val partial = requireNotNull(start(retry = true))
            assertTrue(setup.retrying)
            assertTrue(start(retry = true) === partial)
            assertTrue(runCatching { partial.await() }.isFailure)
            assertFalse(setup.retrying)
            assertEquals(2, notices.size)
            assertEquals(DataSyncNotice.Kind.RESOURCES, notices.last()?.kind)
            requireNotNull(start(retry = true)).await()
            assertNull(start(retry = true))
            assertEquals(3, notices.size)
            assertNull(notices.last())
            assertEquals(3, metadata)
            assertEquals(2, covers)
        }
    }

    @Test
    fun testCoverOnlyRetrySkipsMetadataAndLaterLaunchFailureIsSilent() = runTest {
        supervisorScope {
            val setup = CatalogSetup(this) { }
            setup.restore(saved = null, hasCoverPacks = false)
            assertTrue(setup.choose(true))
            var notice: DataSyncNotice? = null
            val initial = requireNotNull(setup.download(manual = false, covers = {
                throw IOException("offline")
            }, metadata = {}, notice = { notice = it }))
            assertTrue(runCatching { initial.await() }.isFailure)
            assertEquals(DataSyncNotice.Kind.RESOURCES, notice?.kind)
            var retries = 0
            requireNotNull(setup.download(manual = true, retry = true, covers = { retries++ },
                metadata = { error("Already complete") }, notice = { notice = it })).await()
            assertEquals(1, retries)
            assertNull(notice)
            val reopened = CatalogSetup(this) { }
            reopened.restore(saved = true, hasCoverPacks = false)
            val silent = requireNotNull(reopened.download(manual = false, covers = {
                throw IOException("offline")
            }, metadata = {}, missingMetadata = { true }, notice = { error("Silent launch") }))
            assertTrue(runCatching { silent.await() }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun testResourceRetryIsImmediateAndReusesCommittedData() {
        val now = 100_000_000L
        for (target in CatalogSyncTarget.entries) {
            assertNull(target.mode(now - 900_000_000L, null, now, CatalogRequest.RETRY_INCOMPLETE, publication = stubRelease(2L)))
            assertEquals(CatalogSyncMode.REFRESH, target.mode(null, now, now, CatalogRequest.RETRY_INCOMPLETE))
            val failed = now
            val saved = now - 600_000L
            assertEquals(CatalogSyncMode(allowOrigin = false, signedVersion = 2L), target.mode(
                saved, failed, now, CatalogRequest.RETRY_INCOMPLETE, signedVersion = 2L, publication = stubRelease(2L)))
            assertNull(target.mode(saved, failed, now, CatalogRequest.RETRY_INCOMPLETE, signedVersion = 2L,
                publication = stubRelease(1L)))
        }
    }

    @Test
    fun testAutomaticBatchDoesNotInheritConcurrentSetupRetry() = runTest {
        val setup = CatalogSetup(this) { }
        setup.restore(saved = true, hasCoverPacks = true)
        val automatic = Fixture(emptyMap())
        val repair = Fixture(emptyMap())
        val now = 100_000L
        var missing = true
        requireNotNull(setup.download(manual = true, covers = {}, metadata = {
            val background = automatic.batch()
            val retry = repair.batch(CatalogRequest.RETRY_INCOMPLETE)
            val backgroundRelease = async { background.publishedRelease() }
            val retryRelease = async { retry.publishedRelease() }
            val first = backgroundRelease.await()
            val second = retryRelease.await()
            assertTrue(setup.retrying)
            for (target in listOf(CatalogSyncTarget.OVERSEAS, CatalogSyncTarget.STATS)) {
                assertNull(target.mode(null, now, now, background.request, publication = first))
                assertEquals(CatalogSyncMode.REFRESH, target.mode(null, now, now, retry.request, publication = second))
            }
            missing = false
        }, missingMetadata = { missing })).await()
        assertEquals(listOf(CatalogRequest.AUTOMATIC), automatic.requests)
        assertEquals(listOf(CatalogRequest.RETRY_INCOMPLETE), repair.requests)
    }

    @Test
    fun testSilentCatalogActivityReservesWorkUntilFinished() {
        val activity = CatalogSyncActivity()
        assertTrue(activity.begin(silent = true))
        assertTrue(activity.busy)
        assertFalse(activity.begin(silent = true))
        assertFalse(activity.showsProgress)
        var message: String? = null
        assertFalse(activity.begin(silent = false) { message = it })
        assertEquals("正在检查更新，请稍后重试。", message)
        assertFalse(activity.showsProgress)
        activity.finish()
        assertFalse(activity.busy)
        assertFalse(activity.showsProgress)
        assertTrue(activity.begin(silent = false))
        assertTrue(activity.showsProgress)
    }

    @Test
    fun testSongRecoveryCanReplaySignedAliasesWithoutBypassingFailureOrOriginProtection() = runTest {
        val now = 2_000_000_000L
        val names = """{"aliases":[{"song_id":8,"aliases":["Old"]},{"song_id":9,"aliases":["Added"]}]}"""
        val seed = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val old = Fixture(mapOf("aliases" to names)).batch().aliases(seed)
        val newer = songs.replace("\"songs\":[", "\"songs\":[$addedSong,")
        val fixture = Fixture(mapOf("songs" to newer, "aliases" to names))
        val batch = fixture.batch()
        val recovered = batch.songs(old.value)
        assertNull(recovered.value.first { it.numericId == 10009 }.alias?.firstOrNull())

        fun mode(replay: Boolean, attempted: Long? = null, origin: Long? = null, request: CatalogRequest = CatalogRequest.AUTOMATIC,
                 published: Long = 1L) = CatalogSyncTarget.ALIASES.mode(
            now, attempted, now, request, signedVersion = 1L, originVersion = origin,
            publication = stubRelease(published), reapplyAliases = replay
        )
        assertNull(mode(false))
        assertNull(mode(true, attempted = now))
        assertNull(mode(true, origin = 1L))
        assertEquals(mode(true), mode(true, request = CatalogRequest.MANUAL))
        assertNull(mode(true, request = CatalogRequest.RETRY_INCOMPLETE, published = 0L))
        assertNull(mode(true, published = 0L))
        val replay = requireNotNull(mode(true))
        assertFalse(replay.allowOrigin)
        val applied = batch.aliases(recovered.value, replay)
        assertEquals(listOf("Added"), applied.value.first { it.numericId == 10009 }.alias)
        assertEquals(listOf("1/songs", "1/aliases"), fixture.reads)
        assertTrue(fixture.origins.isEmpty())
    }

    @Test
    fun testManualSongRecoveryReusesValidatedOriginAliasesAndProtectsTheirReceipt() = runTest {
        val seed = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val names = """{"aliases":[{"song_id":8,"aliases":["Old"]},{"song_id":9,"aliases":["Added"]}]}"""
        val first = Fixture(emptyMap(), direct = mapOf("aliases" to names), offline = true).batch()
        assertTrue(runCatching { first.songs(seed) }.isFailure)
        val initial = first.aliases(seed)
        assertEquals(CatalogSyncSource.Origin(0L), initial.source)
        val newer = songs.replace("\"songs\":[", "\"songs\":[$addedSong,")
        val now = 100_000L
        for (request in listOf(CatalogRequest.RETRY_INCOMPLETE, CatalogRequest.MANUAL)) {
            val fixture = Fixture(mapOf("songs" to newer, "aliases" to aliases), direct = mapOf("aliases" to names),
                firstVersion = 200L, verifiedAt = mapOf("aliases" to 100L))
            val batch = fixture.batch(request)
            val publication = if (request == CatalogRequest.MANUAL) null else batch.publishedRelease()
            assertNull(CatalogSyncTarget.ALIASES.mode(now, null, now, batch.request,
                originVersion = 0L, publication = publication))
            val songMode = requireNotNull(CatalogSyncTarget.SONGS.mode(null, now, now, batch.request, publication = publication))
            val recovered = batch.songs(initial.value, songMode)
            val mode = requireNotNull(CatalogSyncTarget.ALIASES.mode(now, null, now, batch.request,
                originVersion = 0L, publication = publication, reapplyAliases = true))
            assertEquals(100L, mode.originThrough)
            val replay = batch.aliases(recovered.value, mode, replay = initial.response)
            assertNull("Replaying a local response must not advance its origin receipt", replay.source)
            assertEquals(listOf("Added"), replay.value.first { it.numericId == 10009 }.alias)
            assertTrue(fixture.origins.isEmpty())
            // After a restart the response is gone. Stale signed aliases must still be rejected.
            val fallback = batch.aliases(recovered.value, mode)
            assertEquals(CatalogSyncSource.Origin(200L), fallback.source)
            assertEquals(listOf("Added"), fallback.value.first { it.numericId == 10009 }.alias)
            assertEquals(listOf("aliases"), fixture.origins)
            assertEquals(listOf("200/songs"), fixture.reads)
        }
    }

    @Test
    fun testAutomaticProbeUsesOnlyNewerSignedDataAndSharesPin() = runTest {
        val now = 2_000_000_000L
        val fixture = Fixture(mapOf("songs" to songs), direct = mapOf("stats" to stats), firstVersion = 42L)
        val batch = fixture.batch()
        val publication = batch.publishedRelease()
        assertEquals(42L, publication?.configVersion)
        for (target in CatalogSyncTarget.entries) {
            fun check(signed: Long, lastSync: Long?) = target.mode(
                lastSync, null, now, signedVersion = signed, publication = publication
            )
            assertEquals(false, check(41L, now)?.allowOrigin)
            assertNull(check(42L, now))
            assertNull(check(42L, now - 700_000_000L))
            assertNull(check(43L, now))
            assertEquals(true, check(42L, null)?.allowOrigin)
        }
        val mode = requireNotNull(CatalogSyncTarget.SONGS.mode(
            now, null, now, signedVersion = 41L, publication = publication
        ))
        assertEquals(42L, batch.songs(emptyList(), mode).version)
        assertTrue(runCatching { batch.stats(0, mode) }.isFailure)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fixture.requests)
        assertTrue(fixture.origins.isEmpty())
    }

    @Test
    fun testSeedAndFailureUseSeparateClocksFromSuccessfulRefreshes() {
        val now = 2_000_000_000L
        for (target in CatalogSyncTarget.entries) {
            val auto = if (target == CatalogSyncTarget.STATS) 432_000_000L else 604_800_000L
            val manual = if (target == CatalogSyncTarget.STATS) 300_000L else 600_000L
            fun due(age: Long?, attempt: Long? = null, request: CatalogRequest = CatalogRequest.AUTOMATIC, backfill: Boolean = false) =
                target.mode(age?.let { now - it }, attempt?.let { now - it }, now, request, backfill, signedVersion = 1L) != null
            assertEquals(CatalogSyncMode.REFRESH, target.mode(null, null, now))
            assertEquals(CatalogSyncMode.SIGNED_ONLY, target.mode(now, null, now))
            assertNull(target.mode(now, now, now))
            assertNull(target.mode(now, null, now, CatalogRequest.MANUAL))
            assertNull(target.mode(now, null, now, originVersion = 0L))
            assertTrue(due(null))
            assertFalse(due(null, attempt = manual - 1))
            assertTrue(due(null, attempt = manual))
            assertTrue(due(null, attempt = 0, request = CatalogRequest.MANUAL))
            assertTrue(due(1, attempt = 0, request = CatalogRequest.MANUAL))
            assertFalse(due(1, attempt = 0))
            assertFalse(due(auto - 1))
            assertTrue(due(auto))
            assertFalse(due(manual - 1, request = CatalogRequest.MANUAL))
            assertTrue(due(manual, request = CatalogRequest.MANUAL))
            assertTrue(due(manual, backfill = true))
            assertTrue(due(-1, attempt = -1))
        }
    }

    @Test
    fun testManualFailureRetryPreservesOriginFloorAndRecoversWithoutWaiting() = runTest {
        val saved = 1_000_000L
        val now = saved + 1_000L
        val stale = stubRelease(1_005L, mapOf("songs" to 999L))
        val target = CatalogSyncTarget.SONGS
        for (request in listOf(CatalogRequest.MANUAL, CatalogRequest.RETRY_INCOMPLETE)) {
            val mode = requireNotNull(target.mode(
                saved, now, now, request, originVersion = 900L, publication = stale
            ))
            assertEquals(1_000L, mode.originThrough)
            assertFalse(mode.accepts(stale, CatalogSync.Key.SONGS))
            val fixture = Fixture(
                mapOf("songs" to "invalid"), direct = mapOf("songs" to songs),
                firstVersion = 1_005L, verifiedAt = mapOf("songs" to 999L)
            )
            val retry = fixture.batch(request).songs(emptyList(), mode)
            assertEquals(CatalogSyncSource.Origin(1_005L), retry.source)
            assertTrue(fixture.reads.isEmpty())
            assertEquals(listOf("songs"), fixture.origins)
        }
        assertNull(target.mode(saved, now, now, originVersion = 900L, publication = stale))
    }

    @Test
    fun testUnknownSongRetriesRemainAutomatic() {
        val now = 100_000_000L
        val failed = now - 1_000L
        assertFalse(CatalogSyncTarget.unknownSongDue(now - 43_199_999L, now))
        assertTrue(CatalogSyncTarget.unknownSongDue(now - 43_200_000L, now))
        assertNull(CatalogSyncTarget.SONGS.mode(null, failed, now, CatalogRequest.UNKNOWN_SONG))
        assertNull(CatalogSyncTarget.SONGS.mode(null, now - 30_000L, now, CatalogRequest.UNKNOWN_SONG))
        val unknown = requireNotNull(CatalogSyncTarget.SONGS.mode(
            now, null, now, CatalogRequest.UNKNOWN_SONG, signedVersion = 3L
        ))
        assertTrue(unknown.allowOrigin)
        assertFalse(unknown.accepts(stubRelease(2L), CatalogSync.Key.SONGS))
        assertTrue(unknown.accepts(stubRelease(3L), CatalogSync.Key.SONGS))
    }

    @Test
    fun testDirectSuccessProtectsSongsAndStatsFromAnOlderPublication() = runTest {
        val data = mapOf("songs" to songs, "stats" to stats)
        val fallback = Fixture(emptyMap(), direct = data).batch()
        val cn = fallback.songs(emptyList())
        val fit = fallback.stats(0)
        assertEquals(CatalogSyncSource.Origin(1L), cn.source)
        assertEquals(CatalogSyncSource.Origin(1L), fit.source)
        val saved = 100_000L
        val now = saved + 600_000L
        val mode = requireNotNull(CatalogSyncTarget.SONGS.mode(saved, null, now, originVersion = 1L))
        val statsMode = requireNotNull(CatalogSyncTarget.STATS.mode(saved, null, now, originVersion = 1L))
        assertFalse(mode.allowOrigin)
        assertFalse(mode.accepts(stubRelease(100L, mapOf("songs" to 101L)), CatalogSync.Key.SONGS))
        assertFalse(mode.accepts(stubRelease(101L), CatalogSync.Key.SONGS))
        assertFalse(mode.accepts(stubRelease(101L, mapOf("songs" to 100L)), CatalogSync.Key.SONGS))
        assertTrue(mode.accepts(stubRelease(101L, mapOf("songs" to 101L)), CatalogSync.Key.SONGS))
        val old = Fixture(data, direct = data)
        val batch = old.batch()
        assertTrue(runCatching { batch.songs(cn.value, mode) }.isFailure)
        assertTrue(runCatching { batch.stats(1, statsMode) }.isFailure)
        assertTrue(old.reads.isEmpty() && old.origins.isEmpty())
        val newer = Fixture(data, firstVersion = 101L, verifiedAt = mapOf("songs" to 101L)).batch()
        assertEquals(CatalogSyncSource.Signed(101L), newer.songs(cn.value, mode).source)

        // No manifest was available during the direct fetch, or its clock ran ahead.
        val unobserved = requireNotNull(CatalogSyncTarget.STATS.mode(saved, null, now, originVersion = 0L))
        assertFalse(unobserved.accepts(stubRelease(99L, mapOf("stats" to 99L)), CatalogSync.Key.STATS))
        val ahead = requireNotNull(CatalogSyncTarget.SONGS.mode(saved, null, now, request = CatalogRequest.MANUAL, originVersion = 120L))
        assertFalse(ahead.accepts(stubRelease(120L, mapOf("songs" to 120L)), CatalogSync.Key.SONGS))
        assertTrue(ahead.accepts(stubRelease(121L, mapOf("songs" to 121L)), CatalogSync.Key.SONGS))
        val legacy = requireNotNull(CatalogSyncTarget.SONGS.mode(now, null, now))
        assertTrue(legacy.accepts(stubRelease(1L), CatalogSync.Key.SONGS))

        // A forced retry may use the origin, but must carry forward the signed floor.
        val manual = requireNotNull(CatalogSyncTarget.SONGS.mode(saved, null, now, request = CatalogRequest.MANUAL, signedVersion = 120L))
        val older = Fixture(data, direct = data, firstVersion = 119L)
        val retried = older.batch(CatalogRequest.MANUAL).songs(cn.value, manual)
        assertEquals(CatalogSyncSource.Origin(120L), retried.source)
        assertTrue(older.reads.isEmpty())
    }

    @Test
    fun testNewPublicationCannotReplaceFresherOriginDataWithReusedObjects() = runTest {
        val data = mapOf("songs" to songs, "stats" to stats, "aliases" to aliases, "plate" to plates)
        val protectedMode = CatalogSyncMode(allowOrigin = false, originThrough = 100L)
        val fixture = Fixture(data, direct = data, firstVersion = 200L,
            verifiedAt = mapOf("songs" to 99L, "aliases" to 100L, "stats" to 150L))
        val batch = fixture.batch()
        val publication = batch.publishedRelease()
        assertNull(CatalogSyncTarget.SONGS.mode(
            100_000L, null, 6_100_000L, originVersion = 0L, publication = publication
        ))
        assertEquals(protectedMode, CatalogSyncTarget.STATS.mode(
            100_000L, null, 6_100_000L, originVersion = 0L, publication = publication
        ))
        val initial = Fixture(data).batch().songs(emptyList()).value
        assertTrue(runCatching { batch.songs(initial, protectedMode) }.isFailure)
        assertTrue(runCatching { batch.aliases(initial, protectedMode) }.isFailure)
        assertTrue(runCatching { batch.plates(1, protectedMode) }.isFailure)
        assertEquals(CatalogSyncSource.Signed(200L), batch.stats(1, protectedMode).source)
        assertEquals(listOf("200/stats"), fixture.reads)
        assertTrue(fixture.origins.isEmpty())

        val expired = protectedMode.copy(allowOrigin = true)
        val refresh = batch.songs(initial, expired)
        assertEquals(CatalogSyncSource.Origin(200L), refresh.source)
        assertEquals(listOf("songs"), fixture.origins)
    }

    @Test
    fun testAutomaticProbeSkipsStaleSourcesAfterDirectSuccessAndResumesWhenVerified() = runTest {
        val saved = 100_000L
        val now = saved + 6_000_000L
        val data = mapOf("aliases" to aliases, "plate" to plates)
        val seed = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val direct = Fixture(emptyMap(), direct = data, offline = true).batch()
        val names = direct.aliases(seed)
        val rules = direct.plates(0)
        assertEquals(CatalogSyncSource.Origin(0L), names.source)
        assertEquals(CatalogSyncSource.Origin(0L), rules.source)

        // A cached release, a new publication reusing old objects, and missing verification.
        val stale = listOf(
            99L to mapOf("aliases" to 99L, "plate" to 99L), 200L to mapOf("aliases" to 100L, "plate" to 99L),
            200L to emptyMap<String, Long>()
        )
        for ((version, times) in stale) {
            val fixture = Fixture(data, direct = data, firstVersion = version, verifiedAt = times)
            val batch = fixture.batch()
            val publication = batch.publishedRelease()
            for (target in listOf(CatalogSyncTarget.ALIASES, CatalogSyncTarget.PLATE)) {
                assertNull(target.mode(saved, null, now, originVersion = 0L, publication = publication))
                assertEquals(true, target.mode(null, null, now, originVersion = 0L, publication = publication)?.allowOrigin)
                assertEquals(CatalogSyncMode.SIGNED_ONLY, target.mode(saved, null, now, publication = publication))
                assertEquals(true, target.mode(saved, null, now, CatalogRequest.MANUAL, originVersion = 0L, publication = publication)?.allowOrigin)
            }
            assertNull(CatalogSyncTarget.ALIASES.mode(
                saved, null, now, originVersion = 0L, publication = publication, reapplyAliases = true
            ))
            assertTrue(fixture.reads.isEmpty() && fixture.origins.isEmpty())
            val due = requireNotNull(CatalogSyncTarget.PLATE.mode(
                saved, null, saved + 7 * 86_400_000L, originVersion = 0L, publication = publication
            ))
            assertTrue(due.allowOrigin)
            val renewed = batch.plates(1, due)
            assertEquals(CatalogSyncSource.Origin(maxOf(100L, version)), renewed.source)
            assertEquals(listOf(CatalogRequest.AUTOMATIC), fixture.requests)
        }

        val fresh = Fixture(data, firstVersion = 201L, verifiedAt = mapOf("aliases" to 101L, "plate" to 100L))
        val batch = fresh.batch()
        val publication = batch.publishedRelease()
        assertNull(CatalogSyncTarget.PLATE.mode(saved, null, now, originVersion = 0L, publication = publication))
        assertNull(CatalogSyncTarget.ALIASES.mode(saved, now, now, originVersion = 0L, publication = publication))
        val mode = requireNotNull(CatalogSyncTarget.ALIASES.mode(
            saved, null, now, originVersion = 0L, publication = publication
        ))
        assertFalse(mode.allowOrigin)
        val recovered = batch.aliases(names.value, mode)
        assertEquals(CatalogSyncSource.Signed(201L), recovered.source)
        assertEquals(listOf("201/aliases"), fresh.reads)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fresh.requests)
    }

    @Test
    fun testBothOverseasSourcesMustBeVerifiedAfterTheOriginFetch() = runTest {
        val data = mapOf("zetaraku" to overseas, "dxrating" to mapping)
        val protectedMode = CatalogSyncMode(allowOrigin = false, originThrough = 100L)
        val stale = listOf(emptyMap(), mapOf("zetaraku" to 110L), mapOf("dxrating" to 110L),
            mapOf("zetaraku" to 110L, "dxrating" to 99L), mapOf("zetaraku" to 100L, "dxrating" to 110L))
        for (times in stale) {
            val fixture = Fixture(data, direct = data, firstVersion = 200L, verifiedAt = times)
            val batch = fixture.batch()
            val publication = batch.publishedRelease()
            assertNull(CatalogSyncTarget.OVERSEAS.mode(
                100_000L, null, 6_100_000L, originVersion = 0L, publication = publication
            ))
            assertTrue(runCatching { batch.overseas(null, null, protectedMode) }.isFailure)
            assertTrue(fixture.reads.isEmpty() && fixture.origins.isEmpty())
        }
        val fresh = Fixture(data, firstVersion = 200L, verifiedAt = mapOf("zetaraku" to 110L, "dxrating" to 101L))
        val batch = fresh.batch()
        val publication = batch.publishedRelease()
        val scheduled = requireNotNull(CatalogSyncTarget.OVERSEAS.mode(
            100_000L, null, 6_100_000L, originVersion = 0L, publication = publication
        ))
        assertEquals(protectedMode, scheduled)
        val pair = batch.overseas(null, null, scheduled)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fresh.requests)
        assertEquals(CatalogSyncSource.Signed(200L), pair.source)
    }

    @Test
    fun testOverseasPublishesWhilePlatesAreBlocked() = runTest {
        val fixture = Fixture(mapOf("zetaraku" to overseas, "dxrating" to mapping, "plate" to plates))
        val batch = fixture.batch()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val published = CompletableDeferred<Unit>()
        val work = async {
            CatalogSync.syncRegions(
                overseasMode = CatalogSyncMode.REFRESH,
                cn = {
                    started.complete(Unit)
                    resume.await()
                    batch.plates(0).value.groups.size
                },
                overseas = { mode ->
                    started.await()
                    batch.overseas(null, null, mode)
                    null
                },
                publishIfEmpty = {
                    published.complete(Unit)
                    7
                }
            )
        }
        published.await()
        assertFalse(work.isCompleted)
        resume.complete(Unit)
        val (count, error, projection) = work.await()
        assertEquals(1, count)
        assertNull(error)
        assertEquals(7, projection)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fixture.requests)
    }

    @Test
    fun testFirstProjectionRequiresSuccessfulOverseasAndNoUsableCurrentSongs() = runTest {
        val visible = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val cn = MaimaiConstants.ServerRegion.CN
        for (region in listOf(MaimaiConstants.ServerRegion.JP, MaimaiConstants.ServerRegion.INTL)) {
            assertTrue(CatalogSync.Overseas.needsFirstProjection(region, null, emptyList()))
            assertTrue(CatalogSync.Overseas.needsFirstProjection(region, region, emptyList()))
            assertTrue(CatalogSync.Overseas.needsFirstProjection(region, cn, visible))
            assertFalse(CatalogSync.Overseas.needsFirstProjection(region, region, visible))
        }
        assertFalse(CatalogSync.Overseas.needsFirstProjection(cn, null, emptyList()))
        for (mode in listOf(CatalogSyncMode.REFRESH, null)) {
            val (_, error, projection) = CatalogSync.syncRegions(
                overseasMode = mode, cn = { true }, overseas = { IOException("offline") },
                publishIfEmpty = { error("No fresh pair to publish") }
            )
            assertEquals(mode != null, error != null)
            assertNull(projection)
        }
    }

    @Test
    fun testPendingSongsMergeOnceAndRecheckCurrentScoresAndCatalog() = runTest {
        val known = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val catalog = known.associateBy { it.numericId }
        fun scores(vararg ids: Int) = ids.map {
            ProberRecord(achievements = 100.0, ds = 5.0, levelIndex = 0, songId = it, title = "Test", type = "DX")
        }
        val scope = CatalogSync.PendingSongs.Scope(identityId = "a", identityEpoch = 1, regionEpoch = 2)
        val pending = CatalogSync.PendingSongs()
        pending.enqueue(scores(0, 10008, 10009, 10010), scope, emptyMap())
        assertTrue(pending.take(scope, scores(10009), emptyMap(), busy = true).isEmpty())
        pending.enqueue(scores(10008, 10011, 10011), scope, emptyMap())
        val current = scores(0, 10008, 10009, 10011, 10012)
        assertTrue(pending.take(scope, current, emptyMap(), busy = true).isEmpty())
        assertEquals(setOf(10009, 10011), pending.take(scope, current, catalog))
        assertTrue(pending.take(scope, current, emptyMap()).isEmpty())
        pending.enqueue(scores(10008), scope, emptyMap())
        assertTrue(pending.take(scope, current, catalog).isEmpty())

        for (changed in listOf(scope.copy(identityId = "b"), scope.copy(identityEpoch = 3), scope.copy(regionEpoch = 4))) {
            pending.enqueue(current, scope, emptyMap())
            assertTrue(pending.take(changed, current, emptyMap()).isEmpty())
            pending.enqueue(current, scope, emptyMap())
            pending.enqueue(scores(10011), changed, emptyMap())
            assertEquals(setOf(10011), pending.take(changed, current, emptyMap()))
        }
    }

    @Test
    fun testUnknownSongRetriesTheOriginOnlyWhenTheMirrorMissesItsID() = runTest {
        val newer = songs.replace("\"songs\":[", "\"songs\":[$addedSong,")
        val initial = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val stale = Fixture(mapOf("songs" to songs), direct = mapOf("songs" to newer))
        val result = stale.batch(CatalogRequest.UNKNOWN_SONG).songs(initial, unknownSongIds = setOf(10009))
        assertEquals(listOf(CatalogRequest.UNKNOWN_SONG), stale.requests)
        assertEquals(CatalogSyncSource.Origin(1L), result.source)
        assertEquals(setOf(10008, 10009), result.value.map { it.numericId }.toSet())
        assertEquals(listOf("songs"), stale.origins)

        val current = Fixture(mapOf("songs" to newer))
        val signed = current.batch(CatalogRequest.UNKNOWN_SONG).songs(initial, unknownSongIds = setOf(10009))
        assertEquals(CatalogSyncSource.Signed(1L), signed.source)
        assertTrue(current.origins.isEmpty())

        val unresolved = Fixture(mapOf("songs" to songs), direct = mapOf("songs" to songs))
        assertTrue(runCatching { unresolved.batch(CatalogRequest.UNKNOWN_SONG).songs(initial, unknownSongIds = setOf(10009)) }.isFailure)
        assertEquals(listOf("songs"), unresolved.origins)
    }

    @Test
    fun testPartialUnknownSongMatchesPreferAValidatedSuperset() = runTest {
        val newer = songs.replace("\"songs\":[", "\"songs\":[$addedSong,")
        val pending = setOf(10008, 10009)
        val partial = Fixture(mapOf("songs" to songs), direct = mapOf("songs" to newer))
        val complete = partial.batch().songs(emptyList(), unknownSongIds = pending)
        assertEquals(CatalogSyncSource.Origin(1L), complete.source)
        assertEquals(pending, complete.value.map { it.numericId }.toSet())
        assertEquals(listOf("songs"), partial.origins)

        val other = songs.replace("\"id\":8", "\"id\":9")
        val disjoint = Fixture(mapOf("songs" to songs), direct = mapOf("songs" to other))
        val retained = disjoint.batch().songs(emptyList(), unknownSongIds = pending)
        assertEquals(CatalogSyncSource.Signed(1L), retained.source)
        assertEquals(10008, retained.value.single().numericId)
        assertEquals(listOf("songs"), disjoint.origins)
    }

    @Test
    fun testCNProjectionReusesOneCorrectionTableWithoutChangingTheBaseline() = runTest {
        val early = songs.replace("26000", "25000")
        val later = songs.replace("26000", "25500").replace("\"id\":8", "\"id\":9")
        val first = Fixture(mapOf("songs" to early)).batch().songs(emptyList()).value
        val second = Fixture(mapOf("songs" to later)).batch().songs(emptyList()).value
        var reads = 0
        val projection = CatalogPolicy.CNProjection {
            reads++
            CN2027DSFallback(targetVersion = 26000, overrides = mapOf("10008" to CN2027DSOverride(listOf(5.6), listOf("5+"))))
        }
        val raw = projection.baseline(first + second, null)
        assertEquals(listOf(false, true), raw.map { it.basicInfo.isNew })
        val display = projection.display(raw)
        assertEquals(listOf(5.6), display.first().ds)
        assertEquals(listOf(5.2), display.first().oldDs)
        assertEquals(display, projection.display(raw))
        assertEquals(listOf(5.2), raw.first().ds)
        val current = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        assertEquals(current, projection.display(current))
        assertEquals(1, reads)
    }

    @Test
    fun testVersionTableCannotAdvanceAloneAndErasePreviousConstants() = runTest {
        val previous = songs.replace("26000", "25500").replace("5.2", "4.8")
        val history = Fixture(mapOf("songs" to previous)).batch().songs(emptyList()).value
        val current = Fixture(mapOf("songs" to songs)).batch().songs(history).value
        assertEquals(listOf(4.8), current.single().oldDs)
        for (version in listOf("26500", "25500")) {
            val mismatch = mapOf("songs" to songs.replaceFirst("26000", version))
            val fixture = Fixture(mismatch, direct = mismatch)
            assertTrue(runCatching { fixture.batch().songs(current) }.isFailure)
        }
        val restored = Fixture(mapOf("songs" to songs)).batch().songs(current).value
        assertEquals(listOf(4.8), restored.single().oldDs)
        assertEquals(listOf(5.2), restored.single().ds)
    }

    @Test
    fun testPlaceholderStatsAreNotMeasurementsAndDoNotShiftDifficultySlots() = runTest {
        val placeholders = """{"charts":{"8":[{}],"9":[{"fit_diff":0}],"10":[{"fit_diff":-2}],"0":[{"fit_diff":5}]}}"""
        val valid = """{"charts":{"8":[{},{"fit_diff":5.2}],"9":[{}]}}"""
        val fixture = Fixture(mapOf("stats" to placeholders), direct = mapOf("stats" to valid))
        val download = fixture.batch().stats(1)
        assertEquals(CatalogSyncSource.Origin(1L), download.source)
        val response = download.value.stats
        assertEquals(1, CatalogPolicy.usableStats(response))
        assertEquals(2, response.charts.getValue("8").size)
        assertEquals(5.2, response.charts.getValue("8").last().fitDiff ?: 0.0, 0.001)
        val local = mapOf(8 to response.charts.getValue("8"), 9 to response.charts.getValue("9"),
            10 to listOf(ChartStatEntry(fitDiff = Double.NaN)))
        assertEquals(1, CatalogPolicy.usableStats(local))
    }

    @Test
    fun testB50AllowsFirstAssetPublicationButOnlyReusesStableCompleteRenders() {
        val record = ProberRecord(achievements = 100.0, ds = 5.2, levelIndex = 0, songId = 10008, title = "Track", type = "DX")
        val started = DataStore.B50RenderSignature(
            listOf(record), emptyList(), MaimaiConstants.ServerRegion.CN, "A", PlayerDecoration(nameplateId = 7), "first", 1, 10L
        )
        val published = started.copy(assetRevision = 11L)
        assertTrue(started.canDisplay(published))
        assertFalse(started.canReuse(published, missingCoverCount = 0))
        assertTrue(started.canReuse(started.copy(), missingCoverCount = 0))
        assertFalse(started.canReuse(started.copy(), missingCoverCount = 1))
        val changes = listOf(started.copy(identityId = "second"), started.copy(region = MaimaiConstants.ServerRegion.JP),
            started.copy(catalogRevision = 2), started.copy(b35 = listOf(record.copy(achievements = 99.0))),
            started.copy(decoration = PlayerDecoration(nameplateId = 8)))
        for (changed in changes) {
            assertFalse(started.canDisplay(changed))
            assertFalse(started.canReuse(changed, missingCoverCount = 0))
        }
    }

    @Test
    fun testConcurrentBatchPinsOneReleaseAndUsesOnlyRequestedDatasets() = runTest {
        val fixture = Fixture(mapOf("songs" to songs, "aliases" to aliases, "plate" to plates,
            "stats" to stats, "zetaraku" to overseas, "dxrating" to mapping))
        val batch = fixture.batch(CatalogRequest.MANUAL)
        val songsTask = async { batch.songs(emptyList()) }
        val statsTask = async { batch.stats(0) }
        val overseasTask = async { batch.overseas(null, null) }
        val cn = songsTask.await()
        val fit = statsTask.await()
        val pair = overseasTask.await()
        val names = batch.aliases(cn.value)
        val plate = batch.plates(0)
        assertEquals(listOf(1L, 1L, 1L, 1L), listOf(cn.version, fit.version, pair.version, plate.version))
        assertEquals(CatalogSyncSource.Signed(1L), names.source)
        assertEquals(10008, cn.value.single().numericId)
        assertEquals(listOf("Name"), names.value.single().alias)
        assertEquals(1, plate.value.groups.size)
        assertEquals(5.4, fit.value.stats.charts.getValue("10008").single().fitDiff ?: 0.0, 0.001)
        assertEquals(98.2, fit.value.stats.diffData?.get("5")?.achievements ?: 0.0, 0.001)
        assertEquals(10042, pair.value.idMap.idsByKey.values.single())
        assertNotNull(pair.value.idMap.versionConstantsByKey)
        assertEquals(listOf(CatalogRequest.MANUAL), fixture.requests)
        assertEquals(listOf("1/aliases", "1/dxrating", "1/plate", "1/songs", "1/stats", "1/zetaraku"), fixture.reads.sorted())
        assertTrue(fixture.origins.isEmpty())
    }

    @Test
    fun testFailedPinIsSharedAndDoesNotMarkDirectDataAsSigned() = runTest {
        val fixture = Fixture(emptyMap(), direct = mapOf("stats" to stats, "songs" to songs), offline = true)
        val batch = fixture.batch()
        assertEquals(CatalogSyncSource.Origin(0L), batch.songs(emptyList()).source)
        assertEquals(CatalogSyncSource.Origin(0L), batch.stats(0).source)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fixture.requests)
        assertTrue(fixture.reads.isEmpty())
    }

    @Test
    fun testRetryOfFreshDirectOrLegacyDataNeverPollsTheOrigin() = runTest {
        val fixture = Fixture(emptyMap(), direct = mapOf("stats" to stats), offline = true)
        val batch = fixture.batch()
        val publication = batch.publishedRelease()
        val now = 2_000_000_000L
        assertNull(publication)
        assertNull(CatalogSyncTarget.STATS.mode(now, null, now, signedVersion = 1L, publication = publication))
        assertTrue(runCatching { batch.stats(1, CatalogSyncMode.SIGNED_ONLY) }.isFailure)
        assertEquals(listOf(CatalogRequest.AUTOMATIC), fixture.requests)
        assertTrue(fixture.origins.isEmpty())
    }

    @Test
    fun testSemanticRejectionUsesValidatedOriginAndKeepsPriorDataWhenBothFail() = runTest {
        val initial = Fixture(mapOf("songs" to songs)).batch().songs(emptyList()).value
        val regressed = songs.replace("26000", "25500")
        val fixture = Fixture(mapOf("songs" to regressed, "stats" to stats, "aliases" to """{"aliases":[]}""",
            "plate" to """{"plates":[]}"""), direct = mapOf("songs" to songs, "aliases" to aliases))
        val batch = fixture.batch()
        val cn = batch.songs(initial)
        val names = batch.aliases(cn.value)
        assertNull(cn.version)
        assertEquals(CatalogSyncSource.Origin(1L), names.source)
        assertEquals(listOf("Name"), names.value.single().alias)
        assertTrue(runCatching { batch.stats(100) }.isFailure)
        assertTrue(runCatching { batch.plates(1) }.isFailure)
        assertEquals(listOf("songs", "aliases", "stats", "plate"), fixture.origins)
    }

    @Test
    fun testOverseasFallsBackAsAPairAndNeverCombinesSources() = runTest {
        val original = overseas.replace("Overseas", "Origin")
        val originalMapping = mapping.replace("Overseas", "Origin")
        val fixture = Fixture(mapOf("zetaraku" to overseas, "dxrating" to """{"songs":[]}"""),
            direct = mapOf("zetaraku" to original, "dxrating" to originalMapping))
        val result = fixture.batch().overseas(null, null)
        assertNull(result.version)
        assertEquals("Origin", result.value.catalog.songs.single().title)
        assertTrue(result.value.idMap.idsByKey.keys.single().startsWith("Origin|"))
        assertEquals(listOf("dxrating", "zetaraku"), fixture.origins.sorted())

        val incomplete = Fixture(mapOf("zetaraku" to overseas), direct = mapOf("dxrating" to originalMapping))
        assertTrue(runCatching { incomplete.batch().overseas(null, null) }.isFailure)
    }

    @Test
    fun testNewOverseasPairCannotEraseKnownHistory() = runTest {
        val initial = Fixture(mapOf("zetaraku" to overseas, "dxrating" to mapping))
        val previous = initial.batch().overseas(null, null).value
        val idsOnly = mapping.replace(""","internalLevelValue":5.2""", "")
        val data = mapOf("zetaraku" to overseas, "dxrating" to idsOnly)
        val degraded = Fixture(data, direct = data)
        assertTrue(runCatching { degraded.batch().overseas(previous.catalog, previous.idMap) }.isFailure)
        assertEquals(listOf("dxrating", "zetaraku"), degraded.origins.sorted())
    }

    @Test
    fun testCancellationDoesNotStartDirectFallback() = runTest {
        for (cause in listOf(CancellationException("cancelled"), IOException("Canceled"))) {
            val batch = CatalogSync(release = { throw cause },
                direct = { error("Cancelled catalog request retried at origin") })
            assertTrue(runCatching { batch.stats(0) }.exceptionOrNull() is CancellationException)
        }
    }

    @Test
    fun testDeferredManualDownloadRebuildsOldOverseasMapOnceWithCompleteReceipts() = runTest {
        val fixture = Fixture(mapOf("zetaraku" to overseas, "dxrating" to mapping))
        val batch = fixture.batch(CatalogRequest.RETRY_INCOMPLETE)
        val now = 1_000_000L
        val setup = CatalogSetup(this) { }
        setup.restore(saved = false, hasCoverPacks = true)
        var map = DXDataIdMap(
            idsByKey = mapOf("Overseas|舞萌|DX" to 10042),
            versionConstantsByKey = mapOf("Overseas|舞萌|DX" to mapOf("V" to listOf(5.2)))
        )
        var runs = 0
        fun start(manual: Boolean) = setup.download(manual = manual, covers = {}, metadata = {
            runs++
            assertTrue(setup.retrying)
            val publication = batch.publishedRelease()
            val target = CatalogSyncTarget.OVERSEAS
            assertEquals(false, target.mode(
                now, now, now, batch.request, signedVersion = 1L, publication = publication, overseasMap = map
            )?.allowOrigin)
            val mode = requireNotNull(target.mode(
                now, null, now, batch.request, signedVersion = 1L, publication = publication, overseasMap = map
            ))
            assertFalse(mode.allowOrigin)
            map = batch.overseas(null, map, mode).value.idMap
        }, overseasMap = map, missingMetadata = { false })
        assertNull(start(manual = false))
        requireNotNull(start(manual = true)).await()
        assertEquals(0, map.utageByTitle?.size)
        requireNotNull(start(manual = true)).await()
        assertEquals(1, runs)
        assertTrue(fixture.origins.isEmpty())
    }

    @Test
    fun testOldOverseasPairRebuildsOnceWithoutInvalidatingOfflineData() = runTest {
        val root = Files.createTempDirectory("catalog-replay").toFile()
        try {
            val pair = File(root, "pair")
            val legacy = File(root, "songs")
            val ids = File(root, "ids")
            val previous = """
                {"catalog":$overseas,"idMap":{"idsByKey":{"Overseas|舞萌|DX":10042},
                 "versionConstantsByKey":{"Overseas|舞萌|DX":{"V":[5.2]}}}}
            """
            pair.writeText(previous)
            val old = CatalogSync.localOverseas(pair, legacy, ids, expectsPair = true)
            assertFalse(old.needsRefresh)
            assertEquals("Overseas", old.catalog?.songs?.single()?.title)
            val map = requireNotNull(old.idMap)
            assertNull(map.utageByTitle)
            assertNotNull(map.versionConstantsByKey)

            val now = 1_000_000L
            val target = CatalogSyncTarget.OVERSEAS
            val replay = requireNotNull(target.mode(
                now, null, now, signedVersion = 2L, publication = stubRelease(2L), overseasMap = map
            ))
            assertFalse(replay.allowOrigin)
            assertFalse(replay.accepts(stubRelease(1L), CatalogSync.Key.ZETARAKU))
            assertNull(target.mode(now, null, now, signedVersion = 2L, publication = stubRelease(1L), overseasMap = map))
            assertEquals(2L, target.mode(now, now, now, CatalogRequest.MANUAL, signedVersion = 2L, overseasMap = map)?.signedVersion)
            assertEquals(replay, target.mode(now, null, now, CatalogRequest.MANUAL, signedVersion = 2L, overseasMap = map))
            assertNull(target.mode(now, null, now, CatalogRequest.MANUAL, originVersion = 1L, overseasMap = map))
            val protectedMode = requireNotNull(target.mode(
                now - 600_000L, null, now, originVersion = 1L, overseasMap = map
            ))
            assertFalse(protectedMode.allowOrigin)
            assertFalse(protectedMode.accepts(stubRelease(401L, mapOf("zetaraku" to 400L, "dxrating" to 400L)), CatalogSync.Key.ZETARAKU))
            assertTrue(protectedMode.accepts(stubRelease(401L, mapOf("zetaraku" to 401L, "dxrating" to 401L)), CatalogSync.Key.ZETARAKU))

            val offline = Fixture(emptyMap(), offline = true)
            assertTrue(runCatching { offline.batch().overseas(old.catalog, map, replay) }.isFailure)
            assertTrue(offline.origins.isEmpty())
            assertEquals(previous, pair.readText())

            val fixture = Fixture(mapOf("zetaraku" to overseas, "dxrating" to mapping), firstVersion = 2L)
            val result = fixture.batch().overseas(old.catalog, map, replay)
            assertEquals(CatalogSyncSource.Signed(2L), result.source)
            CatalogSync.persist(result.value, pair)
            val fresh = CatalogSync.localOverseas(pair, legacy, ids, expectsPair = true)
            assertFalse(fresh.needsRefresh)
            assertEquals(0, fresh.idMap?.utageByTitle?.size)
            assertNull(target.mode(
                now, null, now, signedVersion = 2L, publication = stubRelease(2L), overseasMap = fresh.idMap
            ))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun testOverseasSnapshotIsAtomicAndLegacyCacheStaysReadable() = runTest {
        val root = Files.createTempDirectory("catalog-sync").toFile()
        try {
            val pair = File(root, "pair")
            val legacy = File(root, "songs")
            val ids = File(root, "ids")
            val fixture = Fixture(mapOf("zetaraku" to overseas, "dxrating" to mapping))
            val value = fixture.batch().overseas(null, null).value
            legacy.writeText(overseas.replace("Overseas", "Legacy"))
            val old = CatalogSync.localOverseas(pair, legacy, ids)
            assertEquals("Legacy", old.catalog?.songs?.single()?.title)
            assertTrue(old.needsRefresh)
            CatalogSync.persist(value.idMap, ids)
            assertFalse(CatalogSync.localOverseas(pair, legacy, ids).needsRefresh)
            val missing = CatalogSync.localOverseas(pair, legacy, ids, expectsPair = true)
            assertTrue(missing.needsRefresh)
            assertEquals("Legacy", missing.catalog?.songs?.single()?.title)
            assertTrue(ids.delete())
            CatalogSync.persist(value, pair)
            val fresh = CatalogSync.localOverseas(pair, legacy, ids)
            assertFalse(fresh.needsRefresh)
            assertEquals("Overseas", fresh.catalog?.songs?.single()?.title)
            assertEquals(value.idMap.idsByKey, fresh.idMap?.idsByKey)
            val invalidMap = value.idMap.copy(versionConstantsByKey = mapOf("invalid" to mapOf("V" to listOf(Double.NaN))))
            assertTrue(runCatching { CatalogSync.persist(value.copy(idMap = invalidMap), pair) }.isFailure)
            assertTrue(runCatching { CatalogSync.persist(value, File(pair, "unwritable")) }.isFailure)
            assertEquals(value.idMap.idsByKey, CatalogSync.localOverseas(pair, legacy, ids).idMap?.idsByKey)
            pair.writeText("{}")
            val repaired = CatalogSync.localOverseas(pair, legacy, ids)
            assertTrue(repaired.needsRefresh)
            assertEquals("Legacy", repaired.catalog?.songs?.single()?.title)
            assertNull(repaired.idMap)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun testOnDemandTitlesAndTrophyUseStableProjections() = runTest {
        val music = """[{"id":"8","title":"　"},{"id":9,"title":"Track"},{"id":"10","title":""}]"""
        val titles = Fixture(mapOf("music" to music)).batch().musicTitles()
        assertEquals(mapOf(8 to "　", 9 to "Track"), titles.value)
        assertEquals(1L, titles.version)
        val data = """{"trophies":[{"id":5,"name":" Five ","color":" Gold ","extra":1},{"id":6,"name":" "} ]}"""
            .encodeToByteArray()
        assertEquals(TrophyMetadata("Five", "Gold"), CatalogSync.trophy(5, data))
        assertNull(CatalogSync.trophy(6, data))
        assertNull(CatalogSync.trophy(7, data))
        assertNull(CatalogSync.trophy(0, data))
    }
}
