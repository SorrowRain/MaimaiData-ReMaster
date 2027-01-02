package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveRatingSeries
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.services.ArchiveBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveRatingCardTests {
    private fun batch(
        seq: Long, rating: Int?, b35: Int? = null, b15: Int = 0,
        time: Long = 1_700_000_000_000L, mode: SyncMode = SyncMode.QUICK,
        catalog: String? = "cn", rules: String? = "v1", legacy: Boolean = false,
        hasScoreChange: Boolean = true
    ): ArchiveBatch {
        val entry = rating?.let {
            SyncHistoryEntry(
                identityId = "sample", timestampEpochMs = time, syncMode = mode,
                cnRating = it, b35Rating = b35 ?: it.coerceAtLeast(0), b15Rating = b15,
                recordCount = 50, playedSongsCount = 50, isBadgeBaseline = false
            )
        }
        return ArchiveBatch(seq, time, mode, entry, catalog, rules, legacy, hasScoreChange)
    }

    @Test
    fun windowKeepsSequenceAndPredecessorDespiteEqualTimestamps() {
        val history = (1..100).map { batch(it.toLong(), 15_000 - it) }
        val series = ArchiveRatingSeries(history + batch(101, null))
        assertEquals((89L..100L).toList(), series.samples.map { it.seq })
        assertEquals(ArchiveRatingSeries.Delta(-1, -1, 0), series.selection(89)?.delta)
        assertEquals(history[1], series.selection(2)?.batch)
        assertEquals(0f, series.samples.first().y, 0f)
        assertEquals(1f, series.samples.last().y, 0f)
        assertEquals(89L, series.seqAt(-0.1f))
        assertEquals(95L, series.seqAt(0.5f))
        assertEquals(100L, series.seqAt(1.1f))
        series.samples.forEach { assertEquals(it.seq, series.seqAt(it.x)) }
    }

    @Test
    fun invalidOrMissingSettlementCannotBeSkippedForDelta() {
        val history = listOf(
            batch(1, 10), batch(2, Int.MIN_VALUE), batch(3, 23, b35 = -1), batch(4, 45, b15 = Int.MIN_VALUE),
            batch(5, 20), batch(6, null), batch(7, 30), batch(9, 40), batch(10, -1)
        )
        val series = ArchiveRatingSeries(history)
        assertEquals(listOf(1L, 5L, 7L, 9L), series.samples.map { it.seq })
        for (seq in listOf(5L, 7L, 9L)) {
            assertNull(series.selection(seq)?.delta)
            assertEquals("缺少上次结算记录", series.selection(seq)?.note)
        }
    }

    @Test
    fun missingOrChangedInputsHideDeltaWhileLegacyComputesDelta() {
        val first = batch(1, 10)
        for (pair in listOf(
            listOf(first, batch(2, 11, catalog = "new")), listOf(first, batch(2, 11, rules = "v2")),
            listOf(batch(1, 10, catalog = null), batch(2, 11, catalog = null)),
            listOf(batch(1, 10, rules = ""), batch(2, 11, rules = ""))
        )) {
            val selected = requireNotNull(ArchiveRatingSeries(pair).selection(2))
            assertNull(selected.delta)
            assertFalse(selected.value.contains("较上次"))
            assertNotNull(selected.note)
            assertEquals(11, selected.batch.rating?.cnRating)
        }
        for (pair in listOf(
            listOf(batch(1, 15_000, b35 = 10_490, b15 = 4_510, legacy = true),
                batch(2, 15_014, b35 = 10_504, b15 = 4_510)),
            listOf(batch(1, 15_000, b35 = 10_490, b15 = 4_510, legacy = true),
                batch(2, 15_014, b35 = 10_504, b15 = 4_510, legacy = true))
        )) {
            val selected = requireNotNull(ArchiveRatingSeries(pair).selection(2))
            assertEquals(ArchiveRatingSeries.Delta(14, 14, 0), selected.delta)
            assertNull(selected.note)
        }
        val soloLegacy = requireNotNull(ArchiveRatingSeries(listOf(batch(1, 15_000, legacy = true))).selection(1))
        assertNull(soloLegacy.delta)
        assertEquals("旧版摘要", soloLegacy.note)
    }

    @Test
    fun unchangedSyncsAreSkippedWithoutBreakingContiguousDelta() {
        val series = ArchiveRatingSeries(listOf(
            batch(1, 15_000, b35 = 10_490, b15 = 4_510, hasScoreChange = true),
            batch(2, 15_000, b35 = 10_490, b15 = 4_510, hasScoreChange = false),
            batch(3, 15_000, b35 = 10_490, b15 = 4_510, hasScoreChange = false),
            batch(4, 15_000, b35 = 10_490, b15 = 4_510, hasScoreChange = true),
            batch(5, 15_000, b35 = 10_490, b15 = 4_510, hasScoreChange = false),
            batch(6, 15_014, b35 = 10_504, b15 = 4_510, hasScoreChange = true)
        ))
        assertEquals(listOf(1L, 4L, 6L), series.batches.map { it.seq })
        assertEquals(listOf(1L, 4L, 6L), series.samples.map { it.seq })
        assertEquals(ArchiveRatingSeries.Delta(0, 0, 0), series.selection(4)?.delta)
        assertEquals(ArchiveRatingSeries.Delta(14, 14, 0), series.selection(6)?.delta)
        assertNull(series.selection(6)?.note)
    }

    @Test
    fun pendingIsSelectableAndBackfillKeepsSequence() {
        val first = batch(1, 14_900, mode = SyncMode.LXNS)
        val pending = batch(2, null, time = 1_700_000_120_000L, mode = SyncMode.DIVING_FISH)
        val series = ArchiveRatingSeries(listOf(first, pending))
        val selected = requireNotNull(series.selection(2))
        assertEquals(ArchiveDisplay.time(pending.observedAtMs) + " · " + ArchiveDisplay.mode(SyncMode.DIVING_FISH), selected.timestamp)
        assertEquals("最近结算 ${ArchiveDisplay.time(first.observedAtMs)} · 14900", selected.note)
        assertTrue(selected.value.contains("Rating 待计算"))
        assertFalse(selected.value.contains("B35"))
        assertNull(selected.delta)
        assertEquals(pending, series.selection(999)?.batch)
        assertEquals(listOf(1L), series.samples.map { it.seq })
        val settled = batch(2, 15_000, b35 = 10_000, b15 = 5_000, time = pending.observedAtMs, mode = pending.mode)
        val updated = ArchiveRatingSeries(listOf(first, settled))
        val result = requireNotNull(updated.selection(selected.batch.seq))
        assertEquals(ArchiveRatingSeries.Delta(100, -4900, 5000), result.delta)
        assertTrue(result.value.contains("总分 15000，较上次增加 100，B35 10000，较上次减少 4900，B15 5000，较上次增加 5000"))
        assertNull(result.note)
    }

    @Test
    fun flatTotalKeepsOppositeComponentChangesAndShortDates() {
        val first = batch(1, 15_000, b35 = 10_000, b15 = 5_000)
        val last = batch(2, 15_000, b35 = 10_042, b15 = 4_958, time = 1_700_172_800_000L, mode = SyncMode.LXNS)
        val series = ArchiveRatingSeries(listOf(first, last))
        val selected = requireNotNull(series.selection(2))
        val delta = requireNotNull(selected.delta)
        assertEquals(ArchiveRatingSeries.Delta(0, 42, -42), delta)
        assertEquals(listOf("持平", "+42", "-42"), listOf(delta.total, delta.b35, delta.b15).map { ArchiveRatingSeries.Delta.label(it) })
        assertEquals(selected.timestamp + "，总分 15000，与上次持平，B35 10042，较上次增加 42，B15 4958，较上次减少 42", selected.value)
        assertEquals(ArchiveDisplay.time(last.observedAtMs).takeLast(11) + " · " + ArchiveDisplay.mode(SyncMode.LXNS), selected.shortTimestamp)
        assertEquals(listOf(first, last).map { ArchiveDisplay.time(it.observedAtMs).takeLast(11).take(5) }, series.samples.map { it.day })
    }

    @Test
    fun extremeRatingsKeepExactDeltasAndBoundedCoordinates() {
        val series = ArchiveRatingSeries(listOf(batch(1, 0), batch(2, Int.MAX_VALUE), batch(3, 0)))
        assertEquals(Int.MAX_VALUE, series.selection(2)?.delta?.total)
        assertEquals(-Int.MAX_VALUE, series.selection(3)?.delta?.total)
        assertEquals(listOf(1f, 0f, 1f), series.samples.map { it.y })
        val adjacent = ArchiveRatingSeries(listOf(batch(1, Int.MAX_VALUE - 1), batch(2, Int.MAX_VALUE)))
        assertEquals(1, adjacent.selection(2)?.delta?.total)
        assertEquals(listOf(1f, 0f), adjacent.samples.map { it.y })
    }

    @Test
    fun emptyPendingOnlySingleAndFlatHistory() {
        val empty = ArchiveRatingSeries(emptyList())
        assertNull(empty.seqAt(0.5f))
        assertNull(empty.selection(1))
        val pending = ArchiveRatingSeries(listOf(batch(1, null)))
        assertTrue(pending.samples.isEmpty())
        assertNull(pending.selection(1)?.note)
        assertEquals(1L, pending.selection(1)?.batch?.seq)
        val single = ArchiveRatingSeries(listOf(batch(1, 15_000)))
        assertNull(single.selection(1)?.delta)
        assertEquals(0.5f, single.samples.single().x, 0f)
        assertEquals(0.5f, single.samples.single().y, 0f)
        val flat = ArchiveRatingSeries(listOf(batch(1, 15_000), batch(2, 15_000)))
        assertEquals(listOf(0.5f, 0.5f), flat.samples.map { it.y })
        assertEquals(ArchiveRatingSeries.Delta(0, 0, 0), flat.selection(2)?.delta)
    }
}
