package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveLink
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.services.*
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveTimelineTests {
    @get:Rule val directory = TemporaryFolder()
    private lateinit var db: TestArchiveDatabase

    @Before fun setUp() {
        db = TestArchiveDatabase(directory.newFile(), true)
        ArchiveSQL.schema.forEach { db.run(it) }
    }

    @After fun tearDown() = db.close()

    private fun batch(seq: Long, mode: SyncMode = SyncMode.FULL) {
        db.run("""
            INSERT INTO batches(seq,id,observed_ms,mode,record_count,played_songs,baseline)
            VALUES(?,?,?,?,1,1,0)
        """, seq, "batch-$seq", 1000 - seq, RecordRepository.json.encodeToString(mode).trim('"'))
    }

    private fun score(
        song: Int, seq: Long, to: Long? = null, level: Int = 3, type: String = "SD",
        achievement: Double = 99.0, dx: Int = 1, fc: String = "", fs: String = "",
        ds: Double = 12.0, title: String = "Track"
    ) {
        val record = ProberRecord(achievements = achievement, ds = ds, fc = fc, fs = fs, levelIndex = level,
            songId = song, title = title, type = type, dxScore = dx)
        RecordRepository.insertScore(record, seq, db)
        if (to != null) {
            db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND first_seq=?", to, record.id, seq)
        }
    }

    private fun history(song: Int, level: Int = 3, through: Long? = null) =
        ArchiveTimelineReader.history(db, song, level, through)

    @Test fun trendFiltersBeforeLimitAndOnlyAppendsLatestPendingSave() {
        db.transaction("local") {
            for (n in 1..104) {
                db.run("""
                    INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline,cn,b35,b15,catalog,rules)
                    VALUES(?,?,'quick',2,1,0,?,?,?,'legacy','legacy')
                """, "legacy:$n", n, if (n == 102) -1 else n, if (n == 103) -1 else n, if (n == 104) -1 else 0)
            }
        }
        batch(105, SyncMode.LXNS)
        batch(107, SyncMode.DIVING_FISH)
        db.run("PRAGMA query_only=ON")
        val result = ArchiveTimelineReader.batches(db, "local")
        assertEquals((2L..101L).toList() + 107L, result.map { it.seq })
        assertTrue(result.dropLast(1).all { it.isLegacy })
        assertEquals("local", result.first().rating?.identityId)
        assertEquals(SyncMode.DIVING_FISH, result.last().mode)
        assertNull(result.last().rating)
        assertNull(ArchiveTimelineReader.compare(db, 101))
        assertNull(ArchiveTimelineReader.compare(db, 105))
        assertNull(ArchiveTimelineReader.compare(db, 108))
        assertEquals(ArchiveComparison(895, emptyList()), ArchiveTimelineReader.compare(db, 107))
    }

    @Test fun settledSelectionUsesPendingPredecessorAndAliasEndingWithoutReplacement() {
        batch(1)
        batch(2, SyncMode.QUICK)
        batch(3)
        db.run("UPDATE batches SET cn=10,b35=7,b15=3,catalog='v1',rules='r1' WHERE seq=3")
        score(1, 1)
        score(1, 2, to = 3, type = "sd", achievement = 100.0)
        val batches = ArchiveTimelineReader.batches(db, "local")
        assertEquals(listOf(3L), batches.map { it.seq })
        assertEquals("v1", batches.single().catalog)
        assertEquals("r1", batches.single().rules)
        assertEquals(3, batches.single().rating?.b15Rating)
        val comparison = requireNotNull(ArchiveTimelineReader.compare(db, 3))
        assertEquals(998L, comparison.previousAtMs)
        assertEquals(ArchiveChangeKind.CORRECTION, comparison.changes.single().kind)
        assertEquals(100.0, requireNotNull(comparison.changes.single().before).achievements, 0.0)
        assertEquals(listOf(99.0, 100.0, 99.0), history(1).map { it.value.achievements })
    }

    @Test fun quickBadgesAndMetadataDoNotCreateSpuriousChanges() {
        batch(1)
        batch(2, SyncMode.QUICK)
        batch(3, SyncMode.QUICK)
        batch(4, SyncMode.LXNS)
        score(1, 1, to = 2, achievement = 99.000049, fc = "FC", fs = "FS")
        score(1, 2, to = 3, ds = 13.0, title = "Renamed")
        score(1, 3, to = 4, achievement = 99.000051, fc = "fcp")
        score(1, 4, achievement = 99.000051, dx = 3, fc = "fcp")
        assertEquals(emptyList<ArchiveChange>(), ArchiveTimelineReader.compare(db, 2)?.changes)
        val change = requireNotNull(ArchiveTimelineReader.compare(db, 3)).changes.single()
        assertEquals(ArchiveChangeKind.ACHIEVEMENT, change.kind)
        assertEquals(ArchiveScoreValue(99.0, 1, "fc", "fs"), change.before)
        assertEquals(ArchiveScoreValue(99.0001, 1, "fcp", "fs"), change.after)
        assertEquals(ArchiveChangeKind.CORRECTION, ArchiveTimelineReader.compare(db, 4)?.changes?.single()?.kind)
        assertEquals(listOf(3L, 1L), history(1, through = 3).map { it.seq })
        assertEquals(listOf(4L, 3L, 1L), history(1).map { it.seq })
        assertEquals(change.after, history(1)[1].value)
    }

    @Test fun allGroupsAndRestorationIncludingAnUndatedBaseline() {
        batch(1)
        batch(2)
        batch(3)
        score(1, 0, to = 3)
        score(1, 3, achievement = 100.0)
        score(2, 1, to = 3)
        score(2, 3, dx = 2)
        score(3, 2, to = 3, fs = "fs")
        score(3, 3, fs = "fsp")
        score(4, 3)
        score(5, 1, to = 2)
        score(5, 3)
        score(6, 2, to = 3)
        score(6, 3, achievement = 98.0)
        db.run(ArchiveSQL.indexScoreEnds)
        val changes = requireNotNull(ArchiveTimelineReader.compare(db, 3)).changes
        assertEquals(ArchiveChangeKind.entries, changes.map { it.kind })
        assertEquals((1..6).toList(), changes.map { it.songId })
        assertNull(changes.single { it.kind == ArchiveChangeKind.RESTORED }.before)
        assertTrue(history(1, through = 2).isEmpty())
        assertEquals(listOf(3L), history(1).map { it.seq })
        assertEquals(listOf(true, false), history(5).map { it.isRestored })
        assertEquals(listOf(1L), history(5, through = 2).map { it.seq })
    }

    @Test fun typeAliasesCombineBestFieldsWithoutMixingTypesLevelsOrUtageSides() {
        batch(1, SyncMode.DIVING_FISH)
        batch(2, SyncMode.LXNS)
        score(1, 1, to = 2, type = "sd", achievement = 98.0, dx = 9, fc = "fc")
        score(1, 1, achievement = 99.0, fs = "FS")
        score(1, 2, type = "sd", achievement = 100.0, dx = 9, fc = "fc")
        score(1, 1, type = "DX", achievement = 101.0)
        score(1, 1, level = 2)
        score(100_001, 1, level = 10, type = "utage")
        score(100_001, 1, to = 2, level = 11, type = "utage")
        score(100_001, 2, level = 11, type = "UTAGE", dx = 2)
        val changes = requireNotNull(ArchiveTimelineReader.compare(db, 2)).changes
        assertEquals(listOf(3, 11), changes.map { it.levelIndex })
        assertEquals(ArchiveScoreValue(99.0, 9, "fc", "fs"), changes.first().before)
        assertEquals(listOf(100.0, 99.0), history(1).map { it.value.achievements })
        val dx = ArchiveTimelineReader.history(db, 1, 3, null, "dx")
        assertEquals(listOf(101.0), dx.map { it.value.achievements })
        assertEquals(listOf(1L), history(100_001, level = 10).map { it.seq })
        assertEquals(listOf(2L, 1L), history(100_001, level = 11).map { it.seq })
    }

    @Test fun hidingDXOnlyChangesKeepsSimultaneousBadgeGains() {
        batch(1)
        batch(2)
        for (id in 1..4) score(id, 1, to = 2, fc = "fc", fs = "fs")
        score(1, 2, dx = 2, fc = "fcp", fs = "fs")
        score(2, 2, dx = 2, fc = "fc", fs = "fsp")
        score(3, 2, dx = 2, fc = "fc", fs = "fs")
        score(4, 2, achievement = 100.0, dx = 2, fc = "ap", fs = "fsp")
        val comparison = requireNotNull(ArchiveTimelineReader.compare(db, 2))
        assertEquals(listOf(4, 1, 2), comparison.defaultChanges.map { it.songId })
        assertEquals(listOf(ArchiveChangeKind.ACHIEVEMENT, ArchiveChangeKind.BADGE, ArchiveChangeKind.BADGE),
            comparison.defaultChanges.map { it.kind })
        assertEquals(listOf(3), comparison.changes.filter { it.kind == ArchiveChangeKind.DX }.map { it.songId })
    }

    @Test fun equalGainsUseTypeAsTheFinalOrderingKeyAndKeepRawDXChanges() {
        batch(1)
        batch(2)
        for (type in listOf("SD", "DX")) {
            score(1, 1, to = 2, type = type)
            score(1, 2, type = type, achievement = 100.0, dx = 2)
        }
        score(2, 1, to = 2)
        score(2, 2, dx = 3)
        score(3, 1, to = 2, dx = 4)
        score(3, 2, dx = 3)
        val comparison = requireNotNull(ArchiveTimelineReader.compare(db, 2))
        assertEquals(listOf(ArchiveChangeKind.ACHIEVEMENT, ArchiveChangeKind.ACHIEVEMENT,
            ArchiveChangeKind.DX, ArchiveChangeKind.CORRECTION), comparison.changes.map { it.kind })
        assertEquals(listOf("DX", "SD", "SD"), comparison.defaultChanges.map { it.type })
        assertEquals(listOf(ArchiveChangeKind.ACHIEVEMENT, ArchiveChangeKind.ACHIEVEMENT, ArchiveChangeKind.CORRECTION),
            comparison.defaultChanges.map { it.kind })
        assertTrue(comparison.hasDXChanges)
        assertEquals(listOf(3, 1), history(2).map { it.value.dxScore })
    }

    @Test fun completeObservationDatesUnchangedMigrationWithoutInventingGains() {
        val link = ArchiveLink("binding", 2, null, null)
        batch(1, SyncMode.QUICK)
        batch(2)
        batch(3, SyncMode.QUICK)
        score(1, 0, to = 3)
        score(1, 3, achievement = 100.0)
        score(2, 0, to = 2)
        score(2, 2, ds = 13.0) // Only the catalog changed.
        score(100_001, 0, level = 11, type = "utage")
        score(100_001, 0, level = 10, type = "utage")
        db.run("INSERT INTO scopes VALUES('keys',?)", """["1:3","2:3","100001:1"]""")
        db.run("INSERT INTO observations VALUES(2,0,'cn.full','binding',2,900,'complete',1,'keys')")
        for ((song, level) in listOf(1 to 3, 2 to 3, 100_001 to 1)) {
            db.run("""
                INSERT INTO chart_versions(source,binding,version,chart_key,seq,song_id,level_index,achievements,dx_score,play_count,fields)
                VALUES('cn.full','binding',2,?,2,?,?,'99',1,5,'{}')
            """, "$song:$level", song, level)
        }
        fun points(song: Int, level: Int, through: Long? = null) =
            ArchiveTimelineReader.history(db, song, level, through, link = link)
        assertTrue(points(1, 3, 1).isEmpty())
        assertEquals(listOf(3L, 2L), points(1, 3).map { it.seq })
        assertEquals(998L, points(1, 3, 2).first().observedAtMs)
        assertEquals(listOf(2L), points(2, 3).map { it.seq })
        assertEquals(listOf(2L), points(100_001, 11).map { it.seq })
        assertTrue(points(100_001, 10).isEmpty())
        assertTrue(requireNotNull(ArchiveTimelineReader.compare(db, 2)).changes.isEmpty())
        db.run("UPDATE observations SET coverage='partial'")
        assertTrue(points(1, 3, 2).isEmpty())
        db.run("UPDATE observations SET coverage='complete',version=3")
        db.run("UPDATE chart_versions SET version=3")
        assertTrue(points(2, 3).isEmpty())
    }

    @Test fun largeBatchRanksRoundedGainsWithoutTruncation() {
        batch(1)
        batch(2)
        for (song in 61 downTo 1) {
            score(song, 1, to = 2, achievement = if (song == 1) 99.123351 else 99.000049)
            score(song, 2, achievement = when (song) {
                1 -> 99.123549
                61 -> 100.0
                else -> 99.000051
            })
        }
        val changes = requireNotNull(ArchiveTimelineReader.compare(db, 2)).changes
        assertEquals(listOf(61) + (1..60), changes.map { it.songId })
    }
}
