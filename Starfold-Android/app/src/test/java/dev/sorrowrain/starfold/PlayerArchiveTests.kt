package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.*
import dev.sorrowrain.starfold.services.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayerArchiveTests {
    @get:Rule val directory = TemporaryFolder()
    private val store by lazy { RecordRepository(directory.root, ::TestArchiveDatabase) }
    private val channel = SyncChannelKind.SELF_HOSTED
    private var player = PlayerIdentity(selfHosted = SelfHostedBinding(
        externalUserId = 1, displayName = "A", boundAtEpochMs = 1, playCount = 999))
        .recordBindingChange(channel, null)

    private fun score(song: Int, value: Double = 99.0, level: Int = 3, ds: Double = 12.0) =
        ProberRecord(achievements = value, ds = ds, levelIndex = level, songId = song, title = "Track $song", type = "SD")

    private fun change(song: Int, level: Int, before: Double?, after: Double, kind: ArchiveChangeKind): ArchiveChange {
        fun value(achievement: Double) = ArchiveScoreValue(achievement, 0, "", "")
        return ArchiveChange(song, level, "Track $song", before?.let(::value), value(after), kind, "SD")
    }

    private fun comparison(seq: Long) = requireNotNull(store.loadArchiveReview(player, seq).comparison)

    private fun chart(song: Int, count: Int, level: Int = 3) =
        ArchiveChart("$song:$level", song, level, playCount = count)

    private fun sample(source: String, time: Long, coverage: String = "complete",
                       charts: List<ArchiveChart> = emptyList(), fields: Map<String, String> = emptyMap()) =
        SourceSample(source, coverage, charts, fields).observation(player).copy(observedAt = time)

    private fun save(time: Long, rows: List<ProberRecord>, vararg samples: ArchiveObservation) {
        val mode = if (samples.any { it.source == "cn.full" }) SyncMode.FULL else SyncMode.QUICK
        store.save(rows, player, SyncGenerations().capture(player.id), mode, time, samples.toList(), emptyMap())
    }

    private fun writeLegacyHistory(validCount: Int = 102) {
        val legacy = (1..102).joinToString("\n") { n ->
            val invalid = n > validCount
            val row = SyncHistoryEntry(player.id, n.toLong(), SyncMode.QUICK,
                if (invalid && n % 3 == 0) -1 else n,
                if (invalid && n % 3 == 1) -1 else n,
                if (invalid && n % 3 == 2) -1 else 0, 1, 1, false)
            RecordRepository.json.encodeToString(row)
        }
        File(directory.root, "history_identity_" + player.id + ".jsonl").writeText(legacy)
    }

    @Test fun invalidRatingsAreFilteredBeforeHistoryLimitWithoutChangingStoredHistory() {
        writeLegacyHistory(validCount = 13)
        save(200, listOf(score(1)), sample("cn.quick", 201))
        val preview = store.loadPlayerArchive(player)
        assertEquals((1..13).toList(), preview.batches.mapNotNull { it.rating?.cnRating })
        val stored = store.loadHistory(player)
        assertEquals(100, stored.size)
        assertEquals(-1, stored.last().cnRating)
    }

    @Test fun existingArchiveGainsChangeIndexOnlyOnTheNextCommit() {
        save(1, listOf(score(1)), sample("cn.quick", 1))
        val file = File(directory.root, "ScoreArchives/" + player.id + ".sqlite")
        val index = "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='score_end_sequence'"
        TestArchiveDatabase(file, false).use { it.run("DROP INDEX score_end_sequence") }
        assertEquals(1, store.loadPlayerArchive(player).currentCharts)
        assertEquals("0", TestArchiveDatabase(file, false).use { it.scalar(index) })
        save(1, listOf(score(1, 100.0)), sample("cn.quick", 1))
        assertEquals("1", TestArchiveDatabase(file, false).use { it.scalar(index) })
        assertEquals(listOf(change(1, 3, 99.0, 100.0, ArchiveChangeKind.ACHIEVEMENT)), comparison(2).changes)
    }

    @Test fun optionalIndexFailureCannotRejectAValidScoreCommit() {
        save(10, listOf(score(1)), sample("cn.quick", 10))
        val file = File(directory.root, "ScoreArchives/" + player.id + ".sqlite")
        TestArchiveDatabase(file, false).use {
            it.run("DROP INDEX score_end_sequence")
            // This name collision fails the DDL deterministically without filling the device.
            it.run("CREATE VIEW score_end_sequence AS SELECT 1")
        }
        save(20, listOf(score(1, 100.0)), sample("cn.quick", 20))
        assertEquals(listOf(change(1, 3, 99.0, 100.0, ArchiveChangeKind.ACHIEVEMENT)), comparison(2).changes)
        TestArchiveDatabase(file, false).use { it.run("DROP VIEW score_end_sequence") }
        save(30, listOf(score(1, 100.0)), sample("cn.quick", 30))
        val index = "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='score_end_sequence'"
        assertEquals("1", TestArchiveDatabase(file, false).use { it.scalar(index) })
        assertTrue(comparison(3).changes.isEmpty())
    }

    @Test fun pendingSavesCompareAdjacentChartsButNeverLegacyHistory() {
        assertEquals(PlayerArchiveSnapshot.empty, store.loadPlayerArchive(player))
        writeLegacyHistory()
        File(directory.root, "records_identity_${player.id}.json").writeText(
            RecordRepository.json.encodeToString(listOf(score(1, 50.0))))
        save(200, listOf(score(1), score(4)), sample("lxns", 201))
        val first = store.loadPlayerArchive(player)
        val initial = first.batches.last()
        assertEquals(200L, initial.observedAtMs)
        assertFalse(initial.isLegacy)
        assertNull(initial.rating)
        assertNull(store.loadArchiveReview(player, initial.seq).comparison)
        assertNull(first.profile)
        assertNull(store.loadArchivePlays(player))
        save(300, listOf(score(1), score(1, 97.0, level = 2), score(2, 100.0), score(3)), sample("divingFish", 301))
        val second = store.loadPlayerArchive(player).batches.last()
        val current = listOf(score(4, 100.0), score(5), score(3, ds = 13.0), score(2, 98.0),
            score(1, 100.1234), score(1, 99.0, level = 2))
        save(250, current, sample("cn.quick", 333))
        val result = store.loadPlayerArchive(player)
        val history = result.batches.mapNotNull { it.rating }
        assertEquals((3..102).toList(), history.map { it.cnRating })
        assertEquals(store.loadHistory(player), history)
        assertEquals(6, result.currentCharts)
        assertEquals(5, result.currentSongs)
        val selected = result.batches.last()
        assertEquals(250L, selected.observedAtMs)
        assertNull(selected.rating)
        assertEquals(listOf(selected), result.batches.filterNot { it.isLegacy })
        assertEquals(200L, comparison(second.seq).previousAtMs)
        assertEquals(ArchiveComparison(300, listOf(
            change(1, 2, 97.0, 99.0, ArchiveChangeKind.ACHIEVEMENT),
            change(1, 3, 99.0, 100.1234, ArchiveChangeKind.ACHIEVEMENT),
            change(5, 3, null, 99.0, ArchiveChangeKind.NEW_CHART),
            change(4, 3, null, 100.0, ArchiveChangeKind.RESTORED),
            change(2, 3, 100.0, 98.0, ArchiveChangeKind.CORRECTION)
        )), comparison(selected.seq))
        val earlier = store.loadArchiveChart(player, 4, 3, second.seq)
        assertEquals(listOf(200L), earlier.points.map { it.observedAtMs })
        val restored = store.loadArchiveChart(player, 4, 3, selected.seq)
        assertEquals(listOf(250L, 200L), restored.points.map { it.observedAtMs })
        assertEquals(listOf(true, false), restored.points.map { it.isRestored })

        save(400, current, sample("cn.quick", 401))
        val unchanged = store.loadPlayerArchive(player).batches.last()
        assertEquals(400L, unchanged.observedAtMs)
        val review = store.loadArchiveReview(player, unchanged.seq)
        assertEquals(ArchiveComparison(250, emptyList()), review.comparison)
    }

    @Test fun dxOnlyComparisonRemainsSeparateFromDefaultChanges() {
        val dx = score(1, 100.0).copy(dxScore = 100)
        save(1, listOf(score(1)), sample("cn.quick", 1))
        save(2, listOf(score(1, 100.0)), sample("cn.quick", 2))
        save(3, listOf(dx), sample("cn.quick", 3))
        val onlyDX = store.loadArchiveReview(player, 3)
        assertEquals(listOf(ArchiveChangeKind.DX), onlyDX.comparison?.changes?.map { it.kind })
        assertTrue(requireNotNull(onlyDX.comparison).defaultChanges.isEmpty())
    }

    @Test fun profileIsOneObservationIncludingMissingAndUnchangedFields() {
        val fields = mapOf("playCount" to "3000000000", "highestRating" to "14500", "firstPlayDate" to "\"2020/1/2\"",
            "lastPlayDate" to "\"2026-12-31 10:00\"", "lastDataVersion" to "\"1.23\"",
            "iconId" to "1", "plateId" to "2", "frameId" to "3", "partnerId" to "4", "titleId" to "5")
        for (n in listOf(10L, 20L)) {
            save(n, listOf(score(1)), sample("cn.profile", n + 1, fields = fields))
        }
        save(30, listOf(score(1)), sample("cn.profile", 31, coverage = "failed"),
            sample("cn.preview", 32, fields = mapOf("iconId" to "999")),
            sample("lxns", 33, fields = mapOf("frameId" to "999")))
        assertEquals(ArchiveGameProfile(21, 3_000_000_000, 14500,
            "2020/1/2", "2026-12-31 10:00", "1.23", 1, 2, 3, 4), store.loadPlayerArchive(player).profile)
        save(40, listOf(score(1)), sample("backend.full", 41, fields = mapOf(
            "playCount" to "0", "lastPlayDate" to "null", "lastDataVersion" to "\" \"")))
        val full = requireNotNull(store.loadPlayerArchive(player).profile)
        assertEquals(41L, full.observedAtMs)
        assertEquals(0L, full.playCount)
        assertNull(full.highestRating)
        assertNull(full.lastPlayDate)
        assertNull(full.lastDataVersion)
        save(50, listOf(score(1)), sample("backend.quick", 51, fields = mapOf("iconId" to "6")))
        val quick = requireNotNull(store.loadPlayerArchive(player).profile)
        assertEquals(51L, quick.observedAtMs)
        assertEquals(6, quick.iconId)
        assertNull(quick.playCount)
        assertNull(quick.frameId)
        save(60, listOf(score(1)), sample("cn.profile", 61, coverage = "partial", fields = mapOf("highestRating" to "15000")))
        val partial = requireNotNull(store.loadPlayerArchive(player).profile)
        assertEquals(15000, partial.highestRating)
        assertNull(partial.iconId)
        assertNull(partial.firstPlayDate)
    }

    @Test fun decorationAliasesPreferTheirOwnSourceWithinOneProfile() {
        val aliases = mapOf("nameplateId" to "11", "trophyId" to "12")
        val both = aliases + mapOf("plateId" to "21", "titleId" to "22")
        for ((source, fields, expected) in listOf(Triple("cn.profile", aliases, 11), Triple("cn.profile", both, 21),
            Triple("backend.full", both, 11), Triple("backend.quick", aliases, 11))) {
            save(10, listOf(score(1)), sample(source, 11, fields = fields))
            val profile = requireNotNull(store.loadPlayerArchive(player).profile)
            assertEquals(expected, profile.nameplateId)
        }
    }

    @Test fun playsUseCompleteScopeBeforeLimitAndExcludeLaterPartialVersions() {
        val rows = listOf(score(1), score(1, level = 2))
        val dropped = (10..70).map { chart(it, 500) }
        save(10, rows, sample("cn.full", 11, charts = dropped + listOf(chart(1, 9), chart(2, 40))))
        save(20, rows, sample("cn.full", 21, charts = listOf(chart(3, 10), chart(2, 0), chart(1, 9), chart(1, 9, level = 2))))
        save(30, rows, sample("cn.full", 31, coverage = "partial", charts = listOf(chart(1, 100))),
            sample("cn.quick", 32, charts = listOf(chart(1, 200))))
        assertEquals(ArchivePlayTable(21, listOf(
            ArchivePlayEntry(3, 3, 10, "ID 3"),
            ArchivePlayEntry(1, 2, 9, "Track 1"),
            ArchivePlayEntry(1, 3, 9, "Track 1")
        ), previousAtMs = 11), store.loadArchivePlays(player))
        save(40, rows, sample("cn.full", 41, charts = listOf(chart(1, 0))))
        assertEquals(ArchivePlayTable(41, emptyList()), store.loadArchivePlays(player))
        save(50, rows, sample("cn.full", 51))
        assertEquals(ArchivePlayTable(51, emptyList()), store.loadArchivePlays(player))
    }

    @Test fun utageUsesRawScopeThenRanksCanonicalChartsAcrossChunks() {
        val rows = listOf(score(100_000, level = 10), score(100_000, level = 11))
        save(10, rows, sample("cn.full", 11, charts = listOf(chart(100_000, 999, level = 10))))
        val charts = listOf(chart(100_000, 7, level = 4), chart(100_000, 9, level = 1)) +
            (1..510).map { chart(it, 1) } + listOf(chart(100_000, 9, level = 0), chart(100_001, 12, level = 4))
        save(20, rows, sample("cn.full", 21, charts = charts))
        val entries = requireNotNull(store.loadArchivePlays(player)).entries
        assertEquals(50, entries.size)
        assertEquals(listOf(
            ArchivePlayEntry(100_001, 10, 12, "ID 100001"),
            ArchivePlayEntry(100_000, 10, 9, "Track 100000"),
            ArchivePlayEntry(100_000, 11, 9, "Track 100000")
        ), entries.take(3))
        assertEquals((1..47).toList(), entries.drop(3).map { it.songId })
    }

    @Test fun deltasFilterAndRankAtFourDecimalPlaces() {
        val before = (1..31).map { score(it) } + listOf(score(32, 99.000049), score(33, 99.123351), score(34, 98.99999))
        val after = (1..31).map { score(it, 99.000001) } + listOf(score(32, 99.000051), score(33, 99.123549), score(34, 98.99989))
        save(10, before, sample("cn.quick", 11))
        save(20, after, sample("cn.quick", 21))
        assertEquals(listOf(
            change(32, 3, 99.0, 99.0001, ArchiveChangeKind.ACHIEVEMENT),
            change(33, 3, 99.1234, 99.1235, ArchiveChangeKind.ACHIEVEMENT),
            change(34, 3, 99.0, 98.9999, ArchiveChangeKind.CORRECTION)
        ), comparison(2).changes)
    }

    @Test fun matchingUsesSongAndDifficultyAcrossSources() {
        fun lower(song: Int, value: Double) = score(song, value).copy(type = "sd")
        save(1, listOf(lower(1, 99.0), score(2, 99.9), lower(2, 98.0), score(3, 100.0)), sample("lxns", 1))
        save(2, listOf(score(1, 100.0), score(2, 98.0), lower(2, 99.8), score(3, 100.0, level = 2)), sample("cn.quick", 2))
        val result = store.loadPlayerArchive(player)
        assertEquals(3, result.currentCharts)
        assertEquals(3, result.currentSongs)
        assertEquals(listOf(
            change(1, 3, 99.0, 100.0, ArchiveChangeKind.ACHIEVEMENT),
            change(3, 2, null, 100.0, ArchiveChangeKind.NEW_CHART),
            change(2, 3, 99.9, 99.8, ArchiveChangeKind.CORRECTION)
        ), comparison(2).changes)
    }

    @Test fun largeAndSmallScopesRankTheSameCharts() {
        // Each difficulty contributes independently to the top 50.
        val charts = (95 downTo 1).flatMap { song ->
            (0..4).map { level -> chart(song, 100 - song, level = level) }
        }
        save(10, listOf(score(1)), sample("cn.full", 11, charts = charts))
        val expected = requireNotNull(store.loadArchivePlays(player)).entries
        assertEquals(50, expected.size)
        assertEquals(10, expected.last().songId)
        assertEquals(4, expected.last().levelIndex)
        val extra = (100..800).map { chart(it, 0) }
        save(20, listOf(score(1)), sample("cn.full", 21, charts = extra + charts))
        assertEquals(expected, store.loadArchivePlays(player)?.entries)

        var portableQueries = 0
        val oldSQLite = RecordRepository(directory.root) { file, create ->
            val connection = TestArchiveDatabase(file, create)
            object : ArchiveDatabase by connection {
                override fun scalar(sql: String, vararg args: String): String? {
                    if ("json_each" in sql) throw java.sql.SQLException("no such table: json_each")
                    return connection.scalar(sql, *args)
                }
                override fun rows(sql: String, vararg args: String): List<List<String?>> {
                    if ("json_each" in sql) throw java.sql.SQLException("no such table: json_each")
                    if ("VALUES (?)" in sql) portableQueries++
                    return connection.rows(sql, *args)
                }
            }
        }
        assertEquals(expected, oldSQLite.loadArchivePlays(player)?.entries)
        // Bound round trips across both complete scopes, allowing different chunk sizes.
        assertTrue("Scope queries: $portableQueries", portableQueries in 1..8)
    }

    @Test fun reviewAndChartUseSelectedSaveAndRetainQuickSyncBadges() {
        fun record(id: Int, dx: Int, fc: String, fs: String) = score(id).copy(dxScore = dx, fc = fc, fs = fs)
        val first = 1_700_000_000_000L
        val next = first + 86_400_000
        save(first, listOf(record(1, 500, "FC", "FS"), record(2, 500, "FC", "FS")),
            sample("cn.full", first - 500, charts = listOf(chart(2, 4))))
        save(next, listOf(record(1, 500, "fcp", "fsp"), record(2, 510, "", "")), sample("cn.quick", next - 500))
        val file = File(directory.root, "ScoreArchives/" + player.id + ".sqlite")
        val original = file.readBytes()
        val initial = ArchiveScoreValue(99.0, 500, "fc", "fs")
        val dx = initial.copy(dxScore = 510)
        val badges = initial.copy(fc = "fcp", fs = "fsp")
        val review = store.loadArchiveReview(player, 2)
        assertEquals(first - 500, review.playsAtMs)
        assertTrue(review.preview.isEmpty())
        assertEquals(ArchiveComparison(first, listOf(
            ArchiveChange(2, 3, "Track 2", initial, dx, ArchiveChangeKind.DX, "SD"),
            ArchiveChange(1, 3, "Track 1", initial, badges, ArchiveChangeKind.BADGE, "SD")
        )), review.comparison)
        val history = store.loadArchiveChart(player, 2, 3, review.seq)
        assertEquals(listOf(dx, initial), history.points.map { it.value })
        assertEquals(listOf(next, first), history.points.map { it.observedAtMs })
        assertEquals(ArchivePlayCount(first - 500, 4), history.count)
        assertEquals(first - 500, store.loadArchivePlays(player, review.seq)?.observedAtMs)
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun bindingAndVersionBoundaries() {
        save(10, listOf(score(1)), sample("cn.profile", 11, fields = mapOf("playCount" to "5")),
            sample("cn.full", 12, charts = listOf(chart(1, 5))))
        assertEquals(PlayerArchiveSnapshot.empty, store.loadPlayerArchive(PlayerIdentity()))
        val unbound = player.copy(selfHosted = null)
        val renewed = player.recordBindingChange(channel, player)
        for (identity in listOf(unbound, renewed)) {
            val result = store.loadPlayerArchive(identity)
            assertEquals(1, result.currentCharts)
            assertNull(result.profile)
            assertNull(store.loadArchivePlays(identity))
            val review = store.loadArchiveReview(identity, 1)
            assertNull(review.playsAtMs)
            assertTrue(review.preview.isEmpty())
            val history = store.loadArchiveChart(identity, 1, 3)
            assertNull(history.count)
            assertEquals(listOf(10L), history.points.map { it.observedAtMs })
        }
        val stale = player
        player = renewed
        save(20, listOf(score(1)), sample("cn.quick", 21))
        val foreign = renewed.recordBindingChange(channel, null)
        for (identity in listOf(stale, foreign)) {
            val mismatch = RecordRepository.Failure.BindingMismatch::class.java
            assertThrows(mismatch) { store.loadArchiveReview(identity, 1) }
            assertThrows(mismatch) { store.loadArchivePlays(identity, 1) }
            assertThrows(mismatch) { store.loadArchiveChart(identity, 1, 3, 1) }
            assertThrows(mismatch) { store.loadPlayerArchive(identity) }
        }
    }

    @Test fun onlyPlaysAreLimitedWhenCountsAndGainsTie() {
        val ids = 60 downTo 1
        save(10, ids.map { score(it) }, sample("cn.full", 11, charts = ids.map { chart(it, 8) }))
        save(20, ids.map { score(it, 100.0) }, sample("cn.quick", 21))
        val plays = requireNotNull(store.loadArchivePlays(player, 2))
        assertEquals((1..50).toList(), plays.entries.map { it.songId })
        val first = store.loadArchiveReview(player, 1)
        assertNull(first.comparison)
        assertEquals(11L, first.playsAtMs)
        assertEquals(plays.entries.take(3), first.preview)
        assertEquals((1..60).toList(), comparison(2).changes.map { it.songId })
    }
}
