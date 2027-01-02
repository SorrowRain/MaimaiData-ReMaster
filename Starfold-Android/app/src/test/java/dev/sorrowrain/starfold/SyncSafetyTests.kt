package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.*
import dev.sorrowrain.starfold.services.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLHandshakeException

class SyncSafetyTests {
    @Test
    fun pullSyncRearmsOnlyAtThresholdAndRespectsTheActualChannel() {
        assertNull(SyncPlan.None.actionTitle)
        assertEquals("快速同步", SyncPlan.CNDirectQuick.actionTitle)
        assertEquals("同步成绩", SyncPlan.SingleProber(SyncChannelKind.LXNS).actionTitle)
        assertEquals("同步成绩", SyncPlan.MergedProbers.actionTitle)
        val path = listOf(0f, 0.5f, 1f, 1.2f, 0.8f, 0f, Float.NaN)
        assertEquals(
            listOf(SyncPullPhase.IDLE, SyncPullPhase.PULLING, SyncPullPhase.ARMED, SyncPullPhase.ARMED,
                SyncPullPhase.PULLING, SyncPullPhase.IDLE, SyncPullPhase.IDLE),
            path.map { SyncPullPhase.resolve(it, enabled = true, refreshing = false) }
        )
        assertEquals(SyncPullPhase.IDLE, SyncPullPhase.resolve(2f, enabled = false, refreshing = false))
        assertEquals(SyncPullPhase.REFRESHING, SyncPullPhase.resolve(2f, enabled = false, refreshing = true))
        assertEquals("继续下拉快速同步", SyncPullPhase.PULLING.message("快速同步"))
        assertEquals("松开快速同步", SyncPullPhase.ARMED.message("快速同步"))
        assertEquals("正在快速同步", SyncPullPhase.REFRESHING.message("快速同步"))
    }

    @Test
    fun reloadPreservesOnlyReadableScoresForTheSameProfile() {
        assertTrue(RatingSyncState.canKeepSnapshot("a", "A", hasRecords = true, failed = false))
        for (target in listOf(null, "b", "")) {
            assertFalse(RatingSyncState.canKeepSnapshot("a", target, hasRecords = true, failed = false))
        }
        assertFalse(RatingSyncState.canKeepSnapshot(null, null, hasRecords = true, failed = false))
        assertFalse(RatingSyncState.canKeepSnapshot("a", "a", hasRecords = false, failed = false))
        assertFalse(RatingSyncState.canKeepSnapshot("a", "a", hasRecords = true, failed = true))
    }

    private val id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private fun withDirectory(body: (File) -> Unit) {
        val directory = Files.createTempDirectory("sync-safety").toFile()
        try { body(directory) } finally { directory.deleteRecursively() }
    }

    private fun score(song: Int = 1) = ProberRecord(achievements = 99.25, ds = 12.7, fc = "fc", fs = "fsd",
        levelIndex = 3, songId = song, title = "Track", type = "SD")

    private fun observation(plays: Int = 12): ArchiveObservation {
        val chart = ArchiveChart("1:3", 1, 3, achievements = "992500", dxScore = 1700, playCount = plays,
            rate = "8", fc = "1", fs = "2")
        return ArchiveObservation("cn.full", id, 0, "complete", charts = listOf(chart),
            fields = mapOf("slot" to "[null,0]", "empty" to "[]", "enabled" to "false",
                "name" to "\"玩家A\"", "plays" to "123"))
    }

    private fun save(store: RecordRepository, rows: List<ProberRecord>, owner: String = id,
                     full: Boolean = false, hasMemoryRecords: Boolean = false) {
        store.save(rows, PlayerIdentity(id = owner), SyncGenerations().capture(owner), if (full) SyncMode.FULL else SyncMode.QUICK,
            138, listOf(observation().copy(bindingId = owner)), emptyMap(), hasMemoryRecords)
    }

    private fun database(directory: File) = TestArchiveDatabase(File(directory, "ScoreArchives/$id.sqlite"), false)

    @Test
    fun testGoalCelebratesOnlyWhenNewSyncFinishesIt() {
        val previous = RatingCheckTile.Completion(complete = false, comparison = 4, hasNewResults = true)
        val finished = previous.copy(complete = true, comparison = 5)
        assertTrue(finished.justCompletedAfter(previous))
        assertFalse(finished.justCompletedAfter(finished))
        assertFalse(finished.copy(comparison = 4).justCompletedAfter(previous))
        assertFalse(finished.copy(comparison = null).justCompletedAfter(previous))
        assertFalse(finished.copy(hasNewResults = false).justCompletedAfter(previous))
    }

    @Test
    fun testRatingSyncKeepsPreSyncScoresAndQuickModeAcrossCatalogProjections() {
        val song = SongData(
            basicInfo = SongData.BasicInfo("", 120, "A", "Test", false, "Track", ""),
            charts = List(4) { SongData.RawChart("", listOf(70, 10, 10, 10)) },
            ds = listOf(5.0, 8.0, 10.0, 12.0), id = "1", level = listOf("5", "8", "10", "12"), title = "Track", type = "SD"
        )
        val scope = PlateCheckScope("A", "A", "A", PlateCheckScope.Rule.ExplicitIds(setOf(1), emptySet()))
        val prior = ProberRecord(achievements = 99.0, levelIndex = 3, songId = 1, title = "", type = "SD", dxScore = 284)
        val incoming = prior.copy(achievements = 100.0, fc = "app", fs = "fsdp", dxScore = 285)
        val cn = MaimaiConstants.ServerRegion.CN
        val current = mapOf("1_3" to incoming.projected(song, cn))
        val state = RatingSyncState()
        val request = state.request(1, id, cn, mapOf("1_3" to prior))
        state.reproject() // Catalog work can finish while the sync is in flight.
        assertNull(state.previousRatingRecords)
        state.commit(request, id, cn, SyncMode.QUICK)
        val committed = state.revision
        val comparison = state.comparisonRevision
        assertNotNull(comparison)
        // Catalog replacement, plate rules and post-download record projection.
        repeat(3) { state.reproject() }
        assertTrue(state.revision > committed)
        assertEquals(comparison, state.comparisonRevision)
        assertEquals(mapOf("1_3" to prior), state.previousRatingRecords)
        assertEquals(SyncMode.QUICK, state.mode)

        fun input() = RatingInput(songs = listOf(song), recordsByKey = current,
            previousRecords = state.previousRatingRecords, scopes = listOf(scope),
            hasScores = true, isQuickSync = state.mode == SyncMode.QUICK)
        val sss = ChecklistGoal(true, "A", CheckDisplayMode.SSS)
        assertEquals(1, ChecklistProgress.project(sss, input()).newlyCompleted)
        for (mode in listOf(CheckDisplayMode.FC, CheckDisplayMode.AP, CheckDisplayMode.FSD)) {
            val progress = ChecklistProgress.project(ChecklistGoal(true, "A", mode), input())
            assertEquals(1, progress.completed)
            assertEquals(0, progress.newlyCompleted)
            assertTrue(progress.needsBadgeSync)
        }

        // The next import changes only title and chart metadata, without a score gain.
        val unchanged = mapOf("1_3" to incoming)
        assertNotEquals(unchanged, current)
        val next = state.request(1, id, cn, unchanged)
        assertEquals(mapOf("1_3" to prior), state.previousRatingRecords)
        state.commit(next, id, cn, SyncMode.FULL)
        state.reproject()
        assertNotEquals(comparison, state.comparisonRevision)
        assertEquals(unchanged, state.previousRatingRecords)
        assertEquals(0, ChecklistProgress.project(sss, input()).newlyCompleted)
    }

    @Test
    fun testRatingSyncRejectsMissingForeignAndRevokedSnapshots() {
        val state = RatingSyncState()
        val cn = MaimaiConstants.ServerRegion.CN
        val scores = mapOf("1_3" to score())
        for (records in listOf<Map<String, ProberRecord>?>(null, emptyMap())) {
            val request = state.request(0, id, cn, records)
            state.commit(request, id, cn, SyncMode.FULL)
            assertNull(state.previousRatingRecords)
            assertNull(state.comparisonRevision)
        }
        val valid = state.request(0, id, cn, scores)
        state.commit(valid, id, cn, SyncMode.FULL)
        assertEquals(scores, state.previousRatingRecords)
        val pending = state.request(0, id, cn, scores)
        state.reset() // An unbind, credential rollback, cache restore or round trip through another scope.
        assertNull(state.previousRatingRecords)
        assertNull(state.comparisonRevision)
        assertNull(state.mode)
        state.commit(pending, id, cn, SyncMode.FULL)
        assertNull(state.previousRatingRecords)
        val other = state.request(1, "other", cn, scores)
        state.commit(other, id, cn, SyncMode.FULL)
        assertNull(state.previousRatingRecords)
        val moved = state.request(1, id, MaimaiConstants.ServerRegion.JP, scores)
        state.commit(moved, id, cn, SyncMode.FULL)
        assertNull(state.previousRatingRecords)
    }

    @Test
    fun testArchiveNotificationFollowsPublicationAndSurvivesCancellationAfterSave() = runBlocking {
        val caller = Thread.currentThread()
        val events = mutableListOf<String>()
        fun notified(published: Boolean) {
            assertSame(caller, Thread.currentThread())
            events += "notified=$published"
        }
        saveRecordSnapshot(
            save = { listOf(score()) },
            publish = {
                assertSame(caller, Thread.currentThread())
                assertEquals(listOf(score()), it)
                events += "published"
            },
            didCommit = ::notified
        )
        assertEquals(listOf("published", "notified=true"), events)
        events.clear()
        for (saved in listOf(false, true)) {
            try {
                saveRecordSnapshot(
                    save = { if (!saved) throw IOException("save") else listOf(score()) },
                    publish = { throw IOException("metadata") },
                    didCommit = ::notified
                )
                fail("Expected a failed write")
            } catch (error: IOException) {
                assertEquals(if (saved) "metadata" else "save", error.message)
            }
            assertEquals(if (saved) listOf("notified=false") else emptyList(), events)
            events.clear()
        }
        val sync = launch {
            val job = currentCoroutineContext().job
            saveRecordSnapshot(
                save = { job.cancel(); listOf(score()) },
                publish = { fail("A cancelled save must not publish scores") },
                didCommit = ::notified
            )
        }
        sync.join()
        assertTrue(sync.isCancelled)
        assertEquals(listOf("notified=false"), events)
    }

    @Test
    fun testUnpublishedBatchRestoresModeEvenWhenScoresMatch() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val player = PlayerIdentity(id = id)
        val state = RatingSyncState()
        val scores = mapOf("1_3" to score())
        val cn = MaimaiConstants.ServerRegion.CN
        save(store, listOf(score()), full = true)
        state.commit(state.request(1, id, cn, scores), id, cn, SyncMode.FULL)
        val comparison = state.comparisonRevision
        assertNotNull(comparison)
        val first = store.loadSnapshot(player)
        state.restore(first.mode, recordsChanged = first.records != listOf(score()))
        assertEquals(comparison, state.comparisonRevision)

        // Same timestamp, no rating yet, same rows. The newest batch is quick.
        save(store, listOf(score()))
        state.markUnpublished()
        assertNull(state.previousRatingRecords)
        assertNull(state.comparisonRevision)
        val quick = store.loadSnapshot(player)
        assertEquals(first.records, quick.records)
        state.restore(quick.mode, recordsChanged = quick.records != first.records)
        assertEquals(SyncMode.QUICK, state.mode)
        assertNull(state.comparisonRevision)
        state.invalidateComparison() // Region changes do not change the saved mode.
        assertEquals(SyncMode.QUICK, state.mode)

        state.commit(state.request(1, id, cn, scores), id, cn, SyncMode.QUICK)
        assertEquals(scores, state.previousRatingRecords)
        save(store, listOf(score(2)), full = true)
        state.markUnpublished()
        val changed = store.loadSnapshot(player)
        assertEquals(listOf(score(2)), changed.records)
        state.restore(changed.mode, recordsChanged = changed.records != quick.records)
        assertEquals(SyncMode.FULL, state.mode)
        assertNull(state.previousRatingRecords)
        assertNull(state.comparisonRevision)
    }

    @Test
    fun testSnapshotRejectsMismatchedLatestBatchInsteadOfUsingOlderMode() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        save(store, listOf(score()), full = true)
        save(store, listOf(score()))
        database(directory).use {
            it.run("UPDATE batches SET record_count=2 WHERE seq=(SELECT MAX(seq) FROM batches)")
        }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.loadSnapshot(PlayerIdentity(id = id)) }
    }

    @Test
    fun testRetryCannotCompareAgainstUnpublishedOrSupersededScores() {
        val scores = mapOf("1_3" to score())
        val cn = MaimaiConstants.ServerRegion.CN
        for (readSucceeded in listOf(false, true)) {
            val state = RatingSyncState()
            val old = state.request(1, id, cn, scores)
            state.markUnpublished()
            state.invalidateComparison()
            // A failed read leaves the older visible rows ineligible for the next request.
            val retry = state.request(1, id, cn, scores)
            if (readSucceeded) state.restore(SyncMode.QUICK, recordsChanged = false)
            state.commit(if (readSucceeded) old else retry, id, cn, SyncMode.FULL)
            assertNull(state.comparisonRevision)
            state.reset()
            assertNull(state.mode)
        }
    }

    @Test
    fun testLegacyHistoryKeepsEqualTimesAndBaselineBeyondRecentWindow() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val file = File(directory, "history_identity_$id.jsonl")
        val legacy = java.io.ByteArrayOutputStream().apply {
            for (n in 1..137) {
                if (n == 110) {
                    write(byteArrayOf(-1, 10))
                    write(ByteArray(80_000) { 65 })
                    write(byteArrayOf(10, 123, 10))
                }
                val row = SyncHistoryEntry(id, (n / 2).toLong(), if (n == 1) SyncMode.FULL else SyncMode.QUICK,
                    n, n, 0, n, n, n == 1)
                write(MaimaiAPI.json.encodeToString(row).encodeToByteArray())
                if (n != 137) write(10)
            }
        }.toByteArray()
        file.writeBytes(legacy)
        assertEquals((38..137).toList(), store.loadHistory(PlayerIdentity(id = id)).map { it.cnRating })
        assertNull(store.loadSnapshot(PlayerIdentity(id = id)).mode)
        assertFalse(file.exists())
        save(store, listOf(score()), full = true)
        database(directory).use { db ->
            assertEquals(listOf(listOf("138", "1")), db.rows("SELECT COUNT(*),SUM(baseline) FROM batches"))
            assertEquals(listOf(listOf("137", "3")), db.rows("SELECT valid,damaged FROM legacy_files"))
        }
    }

    @Test
    fun testForeignHistoryRollsBackAndCorruptionPreservesOriginalFiles() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val file = File(directory, "records_identity_$id.json")
        val backup = File(file.path + ".bak")
        val quarantine = File(file.path + ".corrupt.1")
        val history = File(directory, "history_identity_$id.jsonl")
        val foreign = SyncHistoryEntry(java.util.UUID.randomUUID().toString(), 1, SyncMode.FULL, 1, 1, 0, 1, 1, true)
        val local = foreign.copy(identityId = id, cnRating = 2, b35Rating = 2)
        val lines = MaimaiAPI.json.encodeToString(local) + "\n" + MaimaiAPI.json.encodeToString(foreign)
        val primary = "[" + MaimaiAPI.json.encodeToString(score()) + ",{},null]"
        val spare = MaimaiAPI.json.encodeToString(listOf(score(2)))
        file.writeText(primary)
        backup.writeText(spare)
        quarantine.writeText("[broken")
        history.writeText(lines)
        assertThrows(RecordRepository.Failure.ForeignHistory::class.java) { store.load(PlayerIdentity(id = id)) }
        assertEquals(lines, history.readText())
        val root = File(directory, "ScoreArchives")
        assertFalse(File(root, "$id.sqlite").exists())
        assertFalse(File(root, "$id.ready").exists())
        val staging = File(root, "$id.import")
        TestArchiveDatabase(staging, false).use {
            assertEquals("0", it.scalar("SELECT COUNT(*) FROM sqlite_master WHERE name='batches'"))
        }
        assertEquals(primary, file.readText())
        assertEquals(spare, backup.readText())
        assertTrue(quarantine.exists())
        history.writeText(MaimaiAPI.json.encodeToString(local))
        staging.writeText("torn")
        File(root, "$id.import-journal").writeText("torn")
        val reopened = RecordRepository(directory, ::TestArchiveDatabase)
        assertEquals(listOf(1, 2), reopened.load(PlayerIdentity(id = id)).map { it.songId })
        assertEquals(listOf(local), reopened.loadHistory(PlayerIdentity(id = id)))
        assertTrue(listOf(file, backup, quarantine).none { it.exists() })
        database(directory).use { assertEquals("0", it.scalar("SELECT COUNT(*) FROM observations")) }
    }

    @Test
    fun testEmptyPrimaryRetainsBackupOnlyAsVariant() = withDirectory { directory ->
        val player = PlayerIdentity(id = id)
        val primary = File(directory, "records_identity_$id.json")
        val backup = File(primary.path + ".bak")
        primary.writeText("[]")
        backup.writeText(MaimaiAPI.json.encodeToString(listOf(score(2))))
        File(primary.path + ".corrupt.1").writeText("[broken")
        repeat(2) {
            assertTrue(RecordRepository(directory, ::TestArchiveDatabase).load(player).isEmpty())
        }
        database(directory).use { db ->
            val variant = checkNotNull(db.scalar("SELECT payload FROM legacy_variants WHERE name=?", backup.name))
            assertEquals(score(2), MaimaiAPI.json.decodeFromString<ProberRecord>(variant))
            assertEquals("0", db.scalar("SELECT COUNT(*) FROM display_scores"))
        }
        assertFalse(backup.exists())
    }

    @Test
    fun testLegacyPrimaryWinsWithoutFollowingAnotherOwnersFile() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val other = PlayerIdentity()
        val otherFile = File(directory, "records_identity_${other.id}.json")
        val old = File(directory, "records_identity_$id.json")
        val backup = File(old.path + ".bak")
        val pending = File(old.path + ".${java.util.UUID.randomUUID()}.tmp")
        val foreign = MaimaiAPI.json.encodeToString(listOf(score(3)))
        otherFile.writeText(foreign)
        Files.createSymbolicLink(old.toPath(), otherFile.toPath())
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.load(PlayerIdentity(id = id)) }
        assertEquals(foreign, otherFile.readText())
        assertTrue(old.delete())
        // 1.2.5 wrote camel-case dxScore. An uncommitted Android temporary file is not a backup.
        old.writeText("""[{"song_id":1,"level_index":3,"achievements":99.25,"dxScore":1777,"title":"Track","type":"SD"}]""")
        backup.writeText(MaimaiAPI.json.encodeToString(listOf(score(2))))
        pending.writeText(foreign)
        val records = store.load(PlayerIdentity(id = id))
        assertEquals(listOf(1), records.map { it.songId })
        assertEquals(1777, records.single().dxScore)
        database(directory).use { db ->
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM legacy_variants WHERE name=?", backup.name))
            assertEquals("2", db.scalar("SELECT COUNT(*) FROM legacy_files"))
        }
        assertTrue(listOf(old, backup, pending).none { it.exists() })
        assertEquals(listOf(3), store.load(other).map { it.songId })
    }

    @Test
    fun testEmptyProberResponsesNeverReplaceLocalScores() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        assertTrue(store.load(PlayerIdentity(id = id)).isEmpty())
        save(store, listOf(score()))
        for (raw in listOf("", "{}", """{"records":null}""", """{"records":[],"success":false}""")) {
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) {
                MaimaiAPI.decodeDivingFishRecords(200, raw.encodeToByteArray())
            }
        }
        for ((status, raw) in listOf(404 to "", 200 to """{"success":false,"code":404,"data":null}""",
            200 to """{"success":true,"code":200,"data":null}""", 200 to "{}")) {
            val error = assertThrows(MaimaiAPIException::class.java) {
                MaimaiAPI.decodeLXNSData<List<ProberRecord>>(status, raw.encodeToByteArray())
            }
            if (status == 404 || "404" in raw) assertTrue(error is MaimaiAPIException.NoPlayerData)
        }
        val df = MaimaiAPI.decodeDivingFishRecords(200, """{"records":[]}""".encodeToByteArray())
        val lx = MaimaiAPI.decodeLXNSData<List<ProberRecord>>(200,
            """{"code":200,"success":true,"data":[]}""".encodeToByteArray())
        for (empty in listOf(df.records, lx)) {
            assertThrows(RecordRepository.Failure.EmptyResponse::class.java) { save(store, empty) }
            assertEquals(listOf(score()), store.load(PlayerIdentity(id = id)))
        }
        val other = java.util.UUID.randomUUID().toString()
        assertThrows(RecordRepository.Failure.EmptyResponse::class.java) {
            save(store, emptyList(), other, hasMemoryRecords = true)
        }
        save(store, emptyList(), other)
    }

    @Test
    fun testCorruptAndUnreadableCachesBlockQuickMergeAcrossRestarts() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val file = File(directory, "records_profile_$id.json")
        file.writeText("[{},null]")
        File(file.path + ".bak").writeText("[]")
        repeat(2) {
            assertThrows(RecordRepository.Failure.Corrupt::class.java) { store.load(PlayerIdentity(id = id)) }
            assertThrows(RecordRepository.Failure.Corrupt::class.java) { save(store, listOf(score())) }
        }
        assertThrows(RecordRepository.Failure.Corrupt::class.java) { save(store, emptyList(), full = true) }
        // The replacement failed after the first display score and source rows were written.
        assertThrows(RecordRepository.Failure.InvalidBatch::class.java) { save(store, listOf(score(), score()), full = true) }
        assertEquals("[{},null]", file.readText())
        database(directory).use { db ->
            assertEquals(listOf(listOf("-1", "1")), db.rows("SELECT current_count,cleanup_pending FROM archive"))
            for (table in listOf("display_scores", "observations", "chart_versions", "profile_fields", "batches")) {
                assertEquals("0", db.scalar("SELECT COUNT(*) FROM $table"))
            }
        }
        assertThrows(RecordRepository.Failure.Corrupt::class.java) {
            save(RecordRepository(directory, ::TestArchiveDatabase), listOf(score(2)))
        }
        save(store, listOf(score()), full = true)
        assertEquals("fsd", store.load(PlayerIdentity(id = id)).first().fs)
        assertFalse(file.exists())
        val other = java.util.UUID.randomUUID().toString()
        val unreadable = File(directory, "records_identity_$other.json")
        assertTrue(unreadable.mkdir())
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.load(PlayerIdentity(id = other)) }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { save(store, listOf(score()), other) }
        assertTrue(unreadable.isDirectory)
    }

    @Test
    fun testArchiveIdempotenceVersioningAndRollback() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val ticket = SyncGenerations().capture(id)
        repeat(2) { store.save(listOf(score()), PlayerIdentity(id = id), ticket, SyncMode.FULL, 1, listOf(observation()), emptyMap()) }
        save(store, listOf(score()), full = true)
        for (plays in listOf(15, 9)) {
            store.save(listOf(score()), PlayerIdentity(id = id), SyncGenerations().capture(id), SyncMode.FULL, 2, listOf(observation(plays)), emptyMap())
        }
        assertThrows(RecordRepository.Failure::class.java) {
            store.save(listOf(score(2)), PlayerIdentity(id = id), SyncGenerations().capture(id), SyncMode.FULL, 4,
                listOf(observation(7), observation(8)), emptyMap())
        }
        assertEquals(listOf(score()), store.load(PlayerIdentity(id = id)))
        database(directory).use { db ->
            assertEquals("4", db.scalar("SELECT COUNT(*) FROM batches"))
            assertEquals("4", db.scalar("SELECT COUNT(*) FROM observations"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM display_scores"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM profile_versions"))
            assertEquals(listOf(
                listOf("empty", "ints", "0"), listOf("enabled", "bool", "0"), listOf("name", "text", "玩家A"),
                listOf("plays", "int", "123"), listOf("slot", "ints", "2"), listOf("slot[0]", "null", null),
                listOf("slot[1]", "int", "0")
            ), db.rows("SELECT name,kind,value FROM profile_fields ORDER BY name"))
            assertEquals(listOf(listOf("1", "3", "99.25", "12.7", "fc", "fsd")),
                db.rows("SELECT song_id,level_index,achievements,ds,fc,fs FROM display_scores"))
            assertEquals(listOf("12", "15", "9"), db.rows("SELECT play_count FROM chart_versions ORDER BY seq").map { it[0] })
        }
    }

    @Test
    fun testMergedSourcesKeepTheirOwnFactsAndOnlyOneLocalScore() = withDirectory { directory ->
        val owner = PlayerIdentity(id = id)
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val body = """{"username":"private","nickname":"Nick","records":[{"song_id":1,"level_index":3,"achievements":98.5,"dx_score":321,"title":"Track","type":"SD"}]}"""
        val df = MaimaiAPI.decodeDivingFishRecords(200, body.encodeToByteArray())
        val lx = MaimaiAPI.json.decodeFromString<LXNSScore>(
            """{"id":1,"level_index":3,"achievements":99.25,"type":"standard","fc":"fc","fs":"fsd"}""")
        val merged = ScoreSyncEngine.mergeQuickSync(listOf(score()), df.records)
        store.save(merged, owner, SyncGenerations().capture(id), SyncMode.LXNS, 1,
            listOf(SourceSample.lxns(null, listOf(lx)).observation(owner), SourceSample.divingFish(df).observation(owner)),
            emptyMap())
        val saved = store.load(owner).single()
        assertEquals(99.25, saved.achievements, 0.0)
        assertEquals(321, saved.dxScore)
        assertEquals("fc", saved.fc)
        database(directory).use { db ->
            assertEquals(listOf(listOf("divingFish", "98.5", "321", null), listOf("lxns", "99.25", null, "fc")),
                db.rows("SELECT source,achievements,dx_score,fc FROM chart_versions ORDER BY source"))
            assertEquals(listOf(listOf("nickname", "Nick")), db.rows("SELECT name,value FROM profile_fields"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM display_scores"))
        }
    }

    @Test
    fun testSQLiteFullRollsBackBatchAndRetryCommitsOnce() = withDirectory { directory ->
        val player = PlayerIdentity(id = id)
        val ticket = SyncGenerations().capture(id)
        save(RecordRepository(directory, ::TestArchiveDatabase), listOf(score()))
        database(directory).use { db ->
            val pages = checkNotNull(db.scalar("PRAGMA page_count"))
            assertEquals(pages, db.scalar("PRAGMA max_page_count=$pages"))
            // Restrict only this connection. The next growth forces SQLITE_FULL.
            val error = assertThrows(java.sql.SQLException::class.java) {
                db.transaction(id, ticket) {
                    val seq = SyncHistoryStore.insert(db, ticket.batchId, SyncMode.FULL, 7, listOf(score(2)))
                    db.run("UPDATE display_scores SET end_seq=?", seq)
                    RecordRepository.insertScore(score(2), seq, db)
                    db.run("UPDATE chart_versions SET play_count=99")
                    db.run("UPDATE display_scores SET title=zeroblob(1048576) WHERE end_seq IS NULL")
                }
            }
            assertEquals(13, error.errorCode)
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM batches"))
            assertEquals("12", db.scalar("SELECT play_count FROM chart_versions"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM display_scores"))
        }
        val reopened = RecordRepository(directory, ::TestArchiveDatabase)
        assertEquals(listOf(score()), reopened.load(player))
        repeat(2) {
            reopened.save(listOf(score(2)), player, ticket, SyncMode.FULL, 7, listOf(observation(99)), emptyMap())
        }
        assertEquals(listOf(score(2)), reopened.load(player))
        database(directory).use { assertEquals(listOf(listOf("2", "1")), it.rows("SELECT COUNT(*),SUM(baseline) FROM batches")) }
    }

    @Test
    fun testCutoverRecoveryNeverFallsBackToStaleJSON() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        save(store, listOf(score()))
        val old = File(directory, "records_identity_$id.json")
        old.writeText(MaimaiAPI.json.encodeToString(listOf(score(2))))
        val root = File(directory, "ScoreArchives")
        // Process exited after the cutover commit and before file cleanup.
        database(directory).use { it.run("UPDATE archive SET cleanup_pending=1") }
        assertTrue(File(root, "$id.ready").delete())
        assertEquals(listOf(score()), store.load(PlayerIdentity(id = id)))
        assertFalse(old.exists())
        database(directory).use { assertEquals("0", it.scalar("SELECT cleanup_pending FROM archive")) }
        old.writeText(MaimaiAPI.json.encodeToString(listOf(score(2))))
        database(directory).use { it.run("PRAGMA user_version=7") }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.load(PlayerIdentity(id = id)) }
        assertTrue(File(root, "$id.sqlite").delete())
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { save(store, listOf(score(3)), full = true) }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.load(PlayerIdentity(id = id)) }
        assertTrue(old.exists())
    }

    @Test
    fun testCutoverRechecksHistoryAndScoresBeforeRetryingCleanup() = withDirectory { directory ->
        val player = PlayerIdentity(id = id)
        val old = File(directory, "records_identity_$id.json")
        val history = File(directory, "history_identity_$id.jsonl")
        val scores = MaimaiAPI.json.encodeToString(listOf(score()))
        val entry = SyncHistoryEntry(id, 12, SyncMode.FULL, 9, 9, 0, 1, 1, true)
        val line = MaimaiAPI.json.encodeToString(entry)
        val ready = File(directory, "ScoreArchives/$id.ready")
        fun reopen() = RecordRepository(directory, ::TestArchiveDatabase)
        old.writeText(scores)
        history.writeText(line)
        assertEquals(listOf(entry), reopen().loadHistory(player))
        val token = ready.readText()
        // After rename, before the marker. SQLite quick_check alone cannot detect a lost baseline.
        old.writeText(scores)
        history.writeText(line)
        database(directory).use { it.run("UPDATE archive SET cleanup_pending=1") }
        assertTrue(ready.delete())
        database(directory).use { it.run("UPDATE batches SET baseline=0") }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopen().load(player) }
        assertFalse(ready.exists())
        database(directory).use { it.run("UPDATE batches SET baseline=1") }
        ready.writeText("wrong generation")
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopen().load(player) }
        // After the marker, before retirement. A mismatched count cannot retire either file.
        ready.writeText(token)
        database(directory).use { it.run("UPDATE archive SET current_count=0") }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopen().loadHistory(player) }
        assertEquals(scores, old.readText())
        assertEquals(line, history.readText())
        database(directory).use { it.run("UPDATE archive SET current_count=1") }
        // Cleanup cannot remove a directory or its contents. A later sync remains authoritative.
        assertTrue(old.delete())
        assertTrue(old.mkdir())
        val sentinel = File(old, "unrelated")
        sentinel.writeText(scores)
        save(reopen(), listOf(score(2)))
        assertEquals(scores, sentinel.readText())
        database(directory).use { assertEquals("1", it.scalar("SELECT cleanup_pending FROM archive")) }
        assertTrue(old.deleteRecursively())
        assertEquals(listOf(score(2)), reopen().load(player))
        assertEquals(listOf(entry), reopen().loadHistory(player))
        assertEquals(token, ready.readText())
        assertFalse(history.exists())
        database(directory).use { assertEquals("0", it.scalar("SELECT cleanup_pending FROM archive")) }
    }

    @Test
    fun testDeletionFailureIsIsolatedAndOnlyValidMarkersCanResume() = withDirectory { directory ->
        val root = File(directory, "ScoreArchives")
        val other = java.util.UUID.randomUUID().toString()
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        save(store, listOf(score()))
        save(store, listOf(score(2)), other)
        store.planDeletion(id)
        store.planDeletion(other)
        val attempted = mutableSetOf<String>()
        assertThrows(RecordRepository.Failure.Unreadable::class.java) {
            store.recoverDeletions(emptyList()) { attempted.add(it); false }
        }
        assertEquals(setOf(id, other), attempted)
        val marker = File(root, "$id.delete")
        marker.writeText(other)
        val survivor = PlayerIdentity(id = other.uppercase())
        val reopened = RecordRepository(directory, ::TestArchiveDatabase)
        assertThrows(RecordRepository.Failure.Unreadable::class.java) {
            reopened.recoverDeletions(listOf(survivor)) { fail("Unexpected deletion"); true }
        }
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopened.load(PlayerIdentity(id = id)) }
        assertEquals(listOf(score(2)), reopened.load(survivor))
        assertTrue(File(root, "$id.sqlite").exists())
        marker.writeText(id)
        val blocked = File(directory, "records_identity_$id.json")
        assertTrue(blocked.mkdir())
        assertThrows(RecordRepository.Failure.Unreadable::class.java) {
            reopened.recoverDeletions(listOf(survivor)) { it == id }
        }
        assertTrue(marker.exists())
        assertTrue(blocked.delete())
        reopened.recoverDeletions(listOf(survivor)) { it == id }
        assertFalse(root.list().orEmpty().any { it.startsWith("$id.") })
        File(root, "reset").writeText("")
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopened.recoverDeletions(emptyList()) { true } }
        assertTrue(File(root, "$other.sqlite").exists())
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { reopened.reset { false } }
        reopened.recoverDeletions(listOf(survivor)) { false }
        assertEquals(listOf(score(2)), reopened.load(survivor))
    }

    @Test
    fun testDeletionResumeAndExplicitResetIncludeUndecodableAccounts() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        val other = java.util.UUID.randomUUID().toString()
        save(store, listOf(score()))
        save(store, listOf(score(2)), other)
        store.planDeletion(id)
        store.recoverDeletions(emptyList()) { it == id }
        assertTrue(store.load(PlayerIdentity(id = id)).isEmpty())
        assertEquals(listOf(score(2)), store.load(PlayerIdentity(id = other)))
        File(directory, "records_profile_unknown.json.bak").writeText("")
        File(directory, "history_identity_unknown.jsonl").writeText("")
        File(directory, "songdata.json").writeText("")
        store.reset { true }
        assertEquals(setOf("songdata.json", "ScoreArchives"), directory.list().orEmpty().toSet())
        assertTrue(store.load(PlayerIdentity(id = other)).isEmpty())
    }

    @Test
    fun testBindingGenerationAndSourceIsolation() = withDirectory { directory ->
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        fun player(version: Long, binding: String) = PlayerIdentity(id = id,
            archiveLinks = mapOf("selfHosted" to ArchiveLink(binding, version, null, null)))
        val link = java.util.UUID.randomUUID().toString()
        val owner = player(2, link)
        val full = ArchiveObservation("cn.full", link, 2, "complete", observedAt = 10, charts = observation().charts)
        val quick = ArchiveObservation("cn.quick", link, 2, "complete", observedAt = 11, charts = listOf(ArchiveChart("1:3", 1, 3)))
        val failed = ArchiveObservation("cn.rival", link, 2, "failed")
        store.save(listOf(score()), owner, SyncGenerations().capture(id), SyncMode.FULL, 10, listOf(full), emptyMap())
        store.save(listOf(score().copy(apBonusEnabled = true)), owner, SyncGenerations().capture(id),
            SyncMode.QUICK, 11, listOf(quick, failed), emptyMap())
        assertThrows(RecordRepository.Failure.BindingMismatch::class.java) { store.load(player(1, link)) }
        assertThrows(RecordRepository.Failure.BindingMismatch::class.java) { store.loadSnapshot(player(1, link)) }
        assertThrows(RecordRepository.Failure.BindingMismatch::class.java) {
            store.loadHistory(player(2, java.util.UUID.randomUUID().toString()))
        }
        val newer = player(3, link)
        assertEquals(listOf(score()), store.load(newer))
        assertThrows(RecordRepository.Failure.BindingMismatch::class.java) {
            store.save(listOf(score(2)), newer, SyncGenerations().capture(id), SyncMode.FULL, 12, listOf(full), emptyMap())
        }
        database(directory).use { db ->
            assertEquals(listOf(listOf("cn.full", "12"), listOf("cn.quick", null)),
                db.rows("SELECT source,play_count FROM chart_versions ORDER BY seq"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM display_scores"))
            assertEquals("1", db.scalar("SELECT COUNT(*) FROM observations WHERE coverage='failed'"))
        }
    }

    @Test
    fun testLegacyUsernameCopyRequiresUnambiguousOwnership() = withDirectory { directory ->
        val name = "synthetic"
        val binding = DivingFishBinding(ScoreAuthMethod.DIVING_FISH_PASSWORD, name, name, "", 0)
        val player = PlayerIdentity(id = id, divingFish = binding)
        val other = PlayerIdentity(divingFish = binding)
        val file = File(directory, "records_${name.sha256Hex()}.json")
        val copy = File(directory, "records_identity_$id.json")
        val raw = MaimaiAPI.json.encodeToString(listOf(score()))
        file.writeText(raw)
        copy.writeText(raw)
        val store = RecordRepository(directory, ::TestArchiveDatabase)
        store.recoverDeletions(listOf(player, other)) { false }
        assertTrue(store.load(other).isEmpty())
        store.recoverDeletions(listOf(player)) { false }
        assertEquals(listOf(1), store.load(player).map { it.songId })
        assertFalse(file.exists())
        assertFalse(copy.exists())
        store.planDeletion(id)
        store.recoverDeletions(listOf(player)) { error("Still bound") }
        assertEquals(listOf(1), store.load(player).map { it.songId })
    }

    @Test
    fun testV2IdentifiersCheckedBeforeMigration() {
        val profile = ScoreProfile(id, ScoreProvider.LXNS, ScoreAuthMethod.LXNS_OAUTH, "synthetic", "", "")
        val valid = MaimaiAPI.json.encodeToString(listOf(profile)).encodeToByteArray()
        assertEquals(1, AccountCredentialStore.decodeLegacyProfiles(valid)?.size)
        for (batch in listOf(listOf(profile, profile.copy(id = id.uppercase())), listOf(profile.copy(id = "../bad")))) {
            assertNull(AccountCredentialStore.decodeLegacyProfiles(MaimaiAPI.json.encodeToString(batch).encodeToByteArray()))
        }
        assertNull(AccountCredentialStore.decodeLegacyProfiles(byteArrayOf(-1) + valid))
    }

    @Test
    fun testDivingFish400IsNeverAReauthenticationSignal() {
        for (code in listOf(400, 401, 403, 404, 429, 500)) {
            val error = assertThrows(MaimaiAPIException.HttpError::class.java) {
                MaimaiAPI.decodeDivingFishRecords(code, byteArrayOf())
            }
            assertEquals(code, error.code)
            assertEquals(code == 401 || code == 403, MaimaiAPI.shouldRetryLogin(error))
            assertEquals(code == 401 || code == 403, MaimaiAPI.shouldRetryUploadLogin(error))
        }
        assertFalse(MaimaiAPI.shouldRetryLogin(MaimaiAPIException.Unauthorized("local failure")))
    }

    @Test
    fun testBadUploadResultsAndOAuthCallbackConfusionAreRejected() {
        for (raw in listOf("""{"status":"ERROR"}""", """{"success":false}""", """{"data":{"status":"error"}}""")) {
            assertThrows(MaimaiAPIException.InvalidPayload::class.java) { MaimaiAPI.validateUploadBody(raw.encodeToByteArray()) }
        }
        for (raw in listOf("", "ok", """{"success":true}""")) MaimaiAPI.validateUploadBody(raw.encodeToByteArray())
        val good = "maimaidata://oauth/lxns?state=test&code=ok"
        assertEquals("ok", MaimaiAPI.parseOAuthCallback(good, "test"))
        for (callback in listOf(good.replace("oauth", "other"), good.replace("oauth", "user@oauth"),
            good.replace("oauth", "oauth:80"), good.replace("lxns", "lxns/extra"), "$good#fragment",
            "$good&code=extra", "$good&state=test")) {
            assertThrows(MaimaiAPIException::class.java) { MaimaiAPI.parseOAuthCallback(callback, "test") }
        }
        assertTrue(LXNSSecret(grantedScopes = "read_player write_player").allowsWrite(false))
        assertFalse(LXNSSecret(grantedScopes = "read_player").allowsWrite(true))
        assertFalse(LXNSSecret(grantedScopes = "").allowsWrite(true))
        assertTrue(LXNSSecret().allowsWrite(true))
    }

    @Test
    fun testAuthRedirectsDisabledAndImageFallbackDiskKeysSeparate() {
        assertFalse(MaimaiAPI.httpClient.followRedirects)
        assertFalse(MaimaiAPI.httpClient.followSslRedirects)
        val key = "jacket_1"
        val first = CoverImageManager.candidateDiskKey(key, "https://one.example/1.png")
        val second = CoverImageManager.candidateDiskKey(key, "https://two.example/1.png")
        assertNotEquals(first, second)
        assertEquals(first, CoverImageManager.candidateDiskKey(key, "https://one.example/1.png"))
    }

    @Test
    fun testPartialIdentityListsStayReadOnlyAndSecretStatesAreDistinct() {
        val valid = """{"id":"$id","label":"one"}"""
        for (raw in listOf("[$valid,{}]", "[$valid,$valid]", "[$valid,null]")) {
            val snapshot = AccountCredentialStore.identitySnapshot(raw, id)
            assertEquals(listOf(id), snapshot.identities.map { it.id })
            assertTrue(snapshot.loadFailed)
        }
        assertFalse(AccountCredentialStore.identitySnapshot("[]", null).loadFailed)
        val old = """{"syncToken":"legacy"}""".encodeToByteArray()
        val channel = SyncChannelKind.SELF_HOSTED
        val read = AccountCredentialStore.decodeSecret(channel, AccountCredentialStore.Read.Found(old))
        val secret = AccountCredentialStore.checkedSecret(read, "100") as SelfHostedSecret
        assertEquals("legacy", secret.syncToken)
        assertEquals("100", secret.accountKey)
        assertThrows(AccountCredentialStore.StorageError.AccountMismatch::class.java) {
            AccountCredentialStore.checkedSecret(AccountCredentialStore.Read.Found(secret), "200")
        }
        assertNull(AccountCredentialStore.decodeSecret(channel, AccountCredentialStore.Read.NotFound).valueOrNull())
        for (failed in listOf(AccountCredentialStore.Read.Failed, AccountCredentialStore.Read.Found(byteArrayOf()))) {
            assertThrows(AccountCredentialStore.StorageError.ReadFailed::class.java) {
                AccountCredentialStore.decodeSecret(channel, failed).valueOrNull()
            }
        }
    }

    @Test
    fun testV1CleanupRequiresAllCommittedOwnersAndReadableSecrets() {
        val old = AccountCredentialStore.LegacyV1(listOf(SavedAccount("A", "one")), "B", "two", "session")
        fun account(name: String) = PlayerIdentity(divingFish =
            DivingFishBinding(ScoreAuthMethod.DIVING_FISH_PASSWORD, name, name, "", 1))
        val a = account("A")
        val b = account("B")
        fun snapshot(players: List<PlayerIdentity>, failed: Boolean = false) =
            AccountCredentialStore.LoadedIdentities(players, b.id, failed)
        val committed = snapshot(listOf(a, b))
        val slots = mutableMapOf(a.id to DivingFishSecret("A", "one", accountKey = "A"),
            b.id to DivingFishSecret("B", "two", "session", accountKey = "B"))
        assertTrue(old.canRetire(committed) { slots[it] })
        fun extra(name: String, password: String) = AccountCredentialStore.LegacyV1(
            old.accounts + SavedAccount(name, password), old.username, old.password, old.cookie)
        assertTrue(extra("A", "one").canRetire(committed) { slots[it] })
        assertFalse(extra("A", "different").canRetire(committed) { slots[it] })
        assertFalse(extra("B", "different").canRetire(committed) { slots[it] })
        val conflict = AccountCredentialStore.LegacyV1(listOf(SavedAccount("B", "two")), "B", "different", "session")
        assertFalse(conflict.canRetire(committed) { slots[it] })
        assertFalse(old.canRetire(snapshot(listOf(a))) { slots[it] })
        assertFalse(old.canRetire(snapshot(listOf(a, b, account("A")))) { slots[it] })
        assertFalse(old.canRetire(snapshot(listOf(a, b), failed = true)) { error("Partial metadata") })
        assertThrows(AccountCredentialStore.StorageError.ReadFailed::class.java) {
            old.canRetire(committed) { throw AccountCredentialStore.StorageError.ReadFailed() }
        }
        slots[b.id] = slots.getValue(b.id).copy(accountKey = "A")
        assertFalse(old.canRetire(committed) { slots[it] })
        slots[b.id] = DivingFishSecret("B", "two", accountKey = "B")
        assertFalse(old.canRetire(committed) { slots[it] })
        slots.remove(b.id)
        assertFalse(old.canRetire(committed) { slots[it] })
    }

    @Test
    fun testInterruptedUnbindOnlyRetiresItsOwnCommittedSlot() {
        val binding = DivingFishBinding(ScoreAuthMethod.DIVING_FISH_PASSWORD, "A", "A", "", 1)
        val bound = PlayerIdentity(id = id, divingFish = binding)
        val unbound = bound.copy(divingFish = null).recordBindingChange(SyncChannelKind.DIVING_FISH, bound)
        val data = MaimaiAPI.json.encodeToString(listOf(unbound, PlayerIdentity(divingFish = binding)))
        val snapshot = AccountCredentialStore.identitySnapshot(data, id)
        var deleted = 0
        fun remove(owner: String, channel: SyncChannelKind): Boolean {
            assertEquals(id, owner)
            assertEquals(SyncChannelKind.DIVING_FISH, channel)
            deleted++
            return true
        }
        val slot = DivingFishSecret("A", accountKey = "A")
        val partial = snapshot.copy(loadFailed = true)
        assertThrows(AccountCredentialStore.StorageError.ReadFailed::class.java) {
            AccountCredentialStore.recoverUnbindings(partial, { _, _ -> slot }, ::remove)
        }
        val damaged = unbound.copy(archiveLinks = mapOf("divingFish" to ArchiveLink(id, 2, "torn", null)))
        val invalid = snapshot.copy(identities = listOf(damaged))
        AccountCredentialStore.recoverUnbindings(invalid, { _, _ -> DivingFishSecret() }, ::remove)
        assertThrows(AccountCredentialStore.StorageError.ReadFailed::class.java) {
            AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> throw AccountCredentialStore.StorageError.ReadFailed() }, ::remove)
        }
        AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> DivingFishSecret(accountKey = "B") }, ::remove)
        AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> DivingFishSecret(username = "B") }, ::remove)
        assertThrows(AccountCredentialStore.StorageError.WriteFailed::class.java) {
            AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> slot }, { _, _ -> false })
        }
        assertEquals(0, deleted)
        AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> slot }, ::remove)
        AccountCredentialStore.recoverUnbindings(snapshot, { _, _ -> null }, ::remove)
        val rebound = unbound.copy(divingFish = binding).recordBindingChange(SyncChannelKind.DIVING_FISH, unbound)
        val current = AccountCredentialStore.LoadedIdentities(listOf(rebound), id, false)
        AccountCredentialStore.recoverUnbindings(current, { _, _ -> error("Still bound") }, ::remove)
        assertEquals(1, deleted)
    }

    @Test
    fun testCredentialCommitOrdersWritesAndRollsBackMetadataFailure() {
        val old = "old".encodeToByteArray()
        val new = "new".encodeToByteArray()
        for (original in listOf(old, null)) {
            val writes = mutableListOf<ByteArray?>()
            val previous = original?.let { AccountCredentialStore.Read.Found(it) } ?: AccountCredentialStore.Read.NotFound
            assertThrows(AccountCredentialStore.StorageError.WriteFailed::class.java) {
                AccountCredentialStore.replaceSlot(previous, new, { writes.add(it) }) {
                    assertEquals(listOf(new), writes)
                    false
                }
            }
            assertEquals(listOf(new, original), writes)
        }
        assertThrows(AccountCredentialStore.StorageError.ReadFailed::class.java) {
            AccountCredentialStore.replaceSlot(AccountCredentialStore.Read.Failed, new,
                { error("Unreadable secret was overwritten") }, { error("Metadata was written") })
        }
        assertThrows(AccountCredentialStore.StorageError.WriteFailed::class.java) {
            AccountCredentialStore.replaceSlot(AccountCredentialStore.Read.Found(old), new, { false }, { error("Missing key") })
        }
        assertThrows(AccountCredentialStore.StorageError.RollbackFailed::class.java) {
            AccountCredentialStore.replaceSlot(AccountCredentialStore.Read.Found(old), new, { it === new }, { false })
        }
    }

    @Test
    fun testLegacyAesGcmMigratesOnSaveAndNewSlotsCannotBeSwapped() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val payload = """{"syncToken":"legacy"}""".encodeToByteArray()
        val slot = "identity_sh_$id"
        val legacy = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key)
            byteArrayOf(iv.size.toByte()) + iv + doFinal(payload)
        }
        val plaintext = AccountCredentialStore.decryptPayload(legacy, slot, key)
        assertArrayEquals(payload, plaintext)
        val upgraded = AccountCredentialStore.encryptPayload(plaintext, slot, key)
        assertTrue(upgraded[0].toInt() and 0x80 != 0)
        assertArrayEquals(payload, AccountCredentialStore.decryptPayload(upgraded, slot, key))
        assertThrows(java.security.GeneralSecurityException::class.java) {
            AccountCredentialStore.decryptPayload(upgraded, "identity_df_$id", key)
        }
        val modified = upgraded.copyOf()
        modified[modified.lastIndex] = (modified.last().toInt() xor 1).toByte()
        assertThrows(java.security.GeneralSecurityException::class.java) {
            AccountCredentialStore.decryptPayload(modified, slot, key)
        }
        assertThrows(IllegalArgumentException::class.java) { AccountCredentialStore.decryptPayload(byteArrayOf(1), slot, key) }
    }

    @Test
    fun testStoreOwnedSyncSurvivesAwaitingViewCancellation() = runBlocking {
        val coordinator = SyncCoordinator(this)
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Int>()
        val caller = launch {
            coordinator.run(id) {
                started.complete(Unit)
                resume.await()
                currentCoroutineContext().ensureActive()
                result.complete(42)
            }
        }
        started.await()
        caller.cancelAndJoin()
        assertTrue(coordinator.busy)
        resume.complete(Unit)
        assertEquals(42, withTimeout(5000) { result.await() })
        assertFalse(coordinator.busy)
    }

    @Test
    fun testRemovalDrainsSyncAndInvalidatesLateWritesAndOAuthCallbacks() = runBlocking {
        val coordinator = SyncCoordinator(this)
        val authorization = coordinator.generations.capture(id)
        val other = coordinator.generations.capture("other")
        val started = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val caller = launch {
            coordinator.run(id) {
                val captured = checkNotNull(currentCoroutineContext()[SyncGenerations.Ticket])
                started.complete(Unit)
                try { delay(10_000) } catch (_: CancellationException) { }
                withContext(NonCancellable + Dispatchers.Default) {
                    assertThrows(CancellationException::class.java) { captured.commit(id) { events.add("stale-write") } }
                    events.add("logout")
                }
            }
        }
        started.await()
        coordinator.mutate(id) { events.add("remove") }
        caller.join()
        assertTrue(caller.isCancelled)
        assertEquals(listOf("logout", "remove"), events)
        assertFalse(coordinator.busy)
        assertThrows(CancellationException::class.java) { authorization.check(id) }
        other.check("other")
        val beforeRebind = coordinator.generations.capture(id)
        coordinator.run(id, binding = true) {
            assertThrows(CancellationException::class.java) { beforeRebind.check(id) }
            checkNotNull(currentCoroutineContext()[SyncGenerations.Ticket]).check(id)
        }
        coordinator.generations.invalidate(null)
        assertThrows(CancellationException::class.java) { other.check("other") }
        Unit
    }

    @Test
    fun testDirectTrustRefusalAndAmbiguousTLSAreDistinctFromTransport() {
        val tls = CNDirectSyncEngine.transferFailure(SSLHandshakeException("untrusted"))
        assertEquals(CNDirectSyncError.Category.TLS, tls.category)
        assertTrue(tls.isConfigRefreshable)
        assertTrue(tls.isAmbiguousLogin)
        assertFalse(CNDirectSyncEngine.transferFailure(IOException("cancelled")).isConfigRefreshable)
        assertNull(recordSyncFailureMessage(CancellationException("cancelled")))
    }

    @Test
    fun testDirectResponseAndPaginationBounds() {
        val exact = okio.Buffer().writeUtf8("1234")
        assertEquals("1234", CNDirectSyncEngine.readBoundedBody(exact, 4).decodeToString())
        val tooLarge = okio.Buffer().writeUtf8("12345")
        assertThrows(CNDirectSyncError::class.java) { CNDirectSyncEngine.readBoundedBody(tooLarge, 4) }
        assertEquals(50_000, CNDirectSyncEngine.checkedTotal(49_999, 1))
        assertThrows(CNDirectSyncError::class.java) { CNDirectSyncEngine.checkedTotal(50_000, 1) }
        assertThrows(CNDirectSyncError::class.java) { CNDirectSyncEngine.checkedTotal(1, Int.MAX_VALUE) }
    }

    @Test
    fun testOneTimeQRAndSessionRequestsNeverReplay() = runBlocking {
        for (kind in CNDirectSyncEngine.RequestKind.entries) {
            var attempts = 0
            val error = runCatching {
                CNDirectSyncEngine.retry<Unit>(kind) {
                    attempts++
                    throw CNDirectSyncError(CNDirectSyncError.Category.TRANSPORT)
                }
            }.exceptionOrNull()
            assertTrue(error is CNDirectSyncError)
            assertEquals(if (kind == CNDirectSyncEngine.RequestKind.READ) 2 else 1, attempts)
        }
    }

    @Test
    fun testCatalogSanityPerSourceRefreshAndSignedAndroidRelease() {
        assertThrows(IllegalArgumentException::class.java) { MaimaiAPI.json.decodeFromString<LXNSSongListResponse>("{}") }
        assertThrows(IllegalArgumentException::class.java) {
            MaimaiAPI.json.decodeFromString<LXNSSongDifficulties>("""{"standard":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            MaimaiAPI.json.decodeFromString<LXNSAPIEnvelope<List<LXNSScore>>>("""{"success":true,"data":[]}""")
        }
        assertFalse(CatalogPolicy.accepts(0, 0))
        assertFalse(CatalogPolicy.accepts(499, 1000))
        assertTrue(CatalogPolicy.accepts(500, 1000))
        assertTrue(CatalogPolicy.needsRefresh(null, 1000, 600))
        assertFalse(CatalogPolicy.needsRefresh(401, 1000, 600))
        assertTrue(CatalogPolicy.needsRefresh(400, 1000, 600))
        assertTrue(CatalogPolicy.needsRefresh(1001, 1000, 600))
        var edge = EdgeReleaseInfo("1.0.0", "signed", androidDownloadUrl = "https://example.org/app.apk",
            androidSha256 = "AB".repeat(32))
        val atom = AppReleaseInfo("99.0.0", "unsigned", "https://example.org/new")
        fun merged() = BootstrapService.mergeLatestRelease(edge, atom, "android", "sideload")
        assertEquals("ab".repeat(32), merged()?.androidSha256)
        assertEquals("1.0.0", merged()?.version)
        edge = edge.copy(androidSha256 = "z".repeat(64))
        assertNull(merged())
        edge = edge.copy(githubReleaseUrl = "https://example.org/signed")
        assertEquals(edge.githubReleaseUrl, merged()?.htmlUrl)
        assertNull(merged()?.androidSha256)
        assertEquals(atom, BootstrapService.mergeLatestRelease(null, atom, "android", "sideload"))
    }

    @Test
    fun testFeedbackRedactsPastedErrorsAndBothAttachmentsButKeepsExplicitContact() {
        val diagnostic = "Authorization: Basic secret1\nuserId=4321\nCookie: session=abc; second=xyz"
        val text = FeedbackService.buildRequestBody(FeedbackCategory.SYNC, "failed pwd=one two; three",
            "me@example.org", "1", "17", diagnostic,
            "Failed to connect to secret.example.org/192.0.2.1:443\nMAIDsecret2").decodeToString()
        for (secret in listOf("secret1", "4321", "xyz", "three", "secret.example.org", "secret2")) {
            assertFalse(text.contains(secret))
        }
        assertTrue(text.contains("me@example.org"))
    }

    @Test
    fun testOverseasFailureOnlyClaimsCacheForVisibleRegion() {
        fun message(displayed: MaimaiConstants.ServerRegion?, songs: Boolean, failed: Boolean = true) =
            CatalogPolicy.failureMessage(MaimaiConstants.ServerRegion.JP, displayed, songs, failed, "offline")
        val retry = "日服曲库获取失败，请稍后重试。\noffline"
        assertEquals(retry, message(null, false))
        assertEquals(retry, message(MaimaiConstants.ServerRegion.JP, false))
        assertEquals(retry, message(MaimaiConstants.ServerRegion.CN, true))
        assertEquals(retry, message(MaimaiConstants.ServerRegion.INTL, true))
        assertEquals("日服曲库获取失败，正在使用本地缓存。\noffline", message(MaimaiConstants.ServerRegion.JP, true))
        assertFalse(message(MaimaiConstants.ServerRegion.JP, true, failed = false).contains("缓存"))
    }

    @Test
    fun testOfflineVersionCheckCannotClaimLatestButRetainsKnownUpdates() {
        for (platform in listOf("ios", "android")) {
            val edge = EdgeReleaseInfo("1.3.0", "", githubReleaseUrl = "https://example.org/release", build = 10)
            val prior = AppReleaseInfo("1.4.0", "", "https://example.org/new")
            fun check(
                cached: EdgeReleaseInfo?, confirmed: Boolean = false, atom: AppReleaseInfo? = null,
                known: AppReleaseInfo? = null, build: Int = 10
            ) = BootstrapService.resolveReleaseCheck(cached, confirmed, atom, platform, "sideload", "1.3.0", build, known)
            assertNull(check(null))
            assertNull(check(edge))
            assertNull(check(edge, build = 11))
            assertEquals(BootstrapService.ReleaseSource.EDGE, check(edge, confirmed = true)?.source)
            assertEquals(BootstrapService.ReleaseSource.GITHUB, check(null, atom = prior)?.source)
            assertEquals(prior, check(edge, known = prior)?.release)
            assertEquals(BootstrapService.ReleaseSource.CACHE, check(null, known = prior)?.source)
            val cached = checkNotNull(check(edge, build = 9))
            assertEquals(BootstrapService.ReleaseSource.CACHE, cached.source)
            assertEquals(10, cached.release.build)
            val bothCached = checkNotNull(check(edge, known = prior, build = 9))
            assertEquals(BootstrapService.ReleaseSource.CACHE, bothCached.source)
            assertEquals(if (platform == "android") cached.release else prior, bothCached.release)
        }
    }
}
