package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.components.ArchiveRatingSeries
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveRatingCardTests {
    private fun entry(rating: Int, b35: Int = rating.coerceAtLeast(0), b15: Int = 0) = SyncHistoryEntry(
        identityId = "sample", timestampEpochMs = 1_700_000_000_000L, syncMode = SyncMode.QUICK,
        cnRating = rating, b35Rating = b35, b15Rating = b15,
        recordCount = 50, playedSongsCount = 50, isBadgeBaseline = false
    )

    @Test
    fun negativeRatingsAreRemovedBeforeWindowAndDelta() {
        val invalid = listOf(entry(Int.MIN_VALUE), entry(-1), entry(23, b35 = -1), entry(45, b15 = Int.MIN_VALUE))
        assertEquals(0, ArchiveRatingSeries(invalid).samples.size)
        val visible = (1..12).map { entry(it) }
        val history = listOf(entry(20)) + invalid + visible + invalid
        val series = ArchiveRatingSeries(history)
        assertEquals(visible, series.samples.map { it.entry })
        assertEquals(-19, series.samples.first().delta)
        assertEquals(1, series.samples.last().delta)
    }

    @Test
    fun extremeRatingsKeepExactDeltasAndBoundedCoordinates() {
        val series = ArchiveRatingSeries(
            listOf(entry(Int.MIN_VALUE), entry(0), entry(Int.MAX_VALUE), entry(Int.MIN_VALUE), entry(0))
        )
        assertEquals(listOf(null, Int.MAX_VALUE, -Int.MAX_VALUE), series.samples.map { it.delta })
        assertEquals(listOf(1f, 0f, 1f), series.samples.map { it.y })
        val adjacent = ArchiveRatingSeries(listOf(entry(Int.MAX_VALUE - 1), entry(Int.MAX_VALUE)))
        assertEquals(1, adjacent.samples.last().delta)
        assertEquals(listOf(1f, 0f), adjacent.samples.map { it.y })
    }

    @Test
    fun windowKeepsSyncOrderAndPreviousRatingDespiteEqualTimestamps() {
        val history = List(100) { entry(15_000 - it) }
        val series = ArchiveRatingSeries(history)
        assertEquals(history.takeLast(12), series.samples.map { it.entry })
        assertEquals(-1, series.samples.first().delta)
        assertEquals(0f, series.samples.first().y, 0f)
        assertEquals(1f, series.samples.last().y, 0f)
        assertEquals(0, series.indexAt(-0.1f))
        assertEquals(6, series.indexAt(0.5f))
        assertEquals(11, series.indexAt(1.1f))
        series.samples.forEachIndexed { index, sample ->
            assertEquals(index, series.indexAt(sample.x))
        }
    }

    @Test
    fun emptySingleAndFlatHistory() {
        assertNull(ArchiveRatingSeries(emptyList()).indexAt(0.5f))
        val single = ArchiveRatingSeries(listOf(entry(15000))).samples.single()
        assertNull(single.delta)
        assertEquals(0.5f, single.x, 0f)
        assertEquals(0.5f, single.y, 0f)
        val flat = ArchiveRatingSeries(listOf(entry(15000), entry(15000)))
        assertEquals(listOf(0.5f, 0.5f), flat.samples.map { it.y })
        assertEquals(0, flat.samples.last().delta)
    }
}
