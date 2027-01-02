package dev.sorrowrain.starfold

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.lazySectionItemCount
import dev.sorrowrain.starfold.components.resolveChecklistGridLayout
import dev.sorrowrain.starfold.components.segmentHighlightIndex
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.components.withLoadedContent
import dev.sorrowrain.starfold.theme.MIN_ADAPTIVE_DENSITY_SCALE
import dev.sorrowrain.starfold.theme.MIN_LOGICAL_SHORTEST_WIDTH_DP
import dev.sorrowrain.starfold.theme.resolveAdaptiveDensityScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutAdaptationTests {
    private fun <T : Any, Saved : Any> restored(value: T, saver: Saver<T, Saved>): T {
        val saved = with(saver) { SaverScope { true }.save(value) }
        return checkNotNull(saver.restore(checkNotNull(saved)))
    }

    @Test
    fun testSegmentLabelHighlightTracksTheNearestPageInBothDirections() {
        val drag = listOf(-0.1f, 0f, 0.49f, 0.5f, 0.51f, 1.49f, 1.5f, 2.1f, 1.5f, 1.49f, 0.49f)
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2, 2, 2, 1, 0), drag.map { segmentHighlightIndex(it, 3) })
        assertEquals(0, segmentHighlightIndex(0.7f, 1))
    }

    @Test
    fun testVersionListWaitsForGroupsBeforeMeasuringRestoredIndex() {
        val state = restored(LazyListState(83, 29), LazyListState.Saver)
        val frames = mutableListOf<String>()
        for (groups in listOf(null, List(120) { it })) {
            state.withLoadedContent(groups, mounted = false, loading = { frames += "loading" }) { restored, rows ->
                frames += "row ${checkNotNull(rows)[restored.firstVisibleItemIndex]} at ${restored.firstVisibleItemScrollOffset}"
            }
        }
        assertEquals(listOf("loading", "row 83 at 29"), frames)
    }

    @Test
    fun testDiscoveryKeepsScrollOffsetUntilBothBucketsAreReadyIncludingEmptyResults() {
        val state = restored(ScrollState(1840), ScrollState.Saver)
        val frames = mutableListOf<Int>()
        val buckets = mapOf("B35" to listOf(1, 2), "B15" to emptyList())
        for (groups in listOf(null, buckets)) {
            state.withLoadedContent(groups, mounted = false, loading = { frames += -1 }) { restored, ready ->
                assertTrue(checkNotNull(ready).getValue("B15").isEmpty())
                frames += restored.value
            }
        }
        assertEquals(listOf(-1, 1840), frames)
    }

    @Test
    fun testRefreshKeepsControlsMountedAndClearsPreviousResults() {
        val state = ScrollState(0)
        val frames = mutableListOf<String>()
        var mounted = false
        for (result in listOf(null, "first", null, "second")) {
            state.withLoadedContent(result, mounted, loading = { frames += "initial" }) { current, rows ->
                assertTrue(current === state)
                mounted = true
                frames += rows ?: "refreshing"
            }
        }
        assertEquals(listOf("initial", "first", "refreshing", "second"), frames)
    }

    // MARK: - resolveAdaptiveDensityScale

    @Test
    fun testAdaptiveDensityScale_360dpFloorsTo392Baseline() {
        // OnePlus 9 Pro reports 360dp in both 1080p@480dpi and 2K@640dpi modes.
        val expected = 360f / MIN_LOGICAL_SHORTEST_WIDTH_DP
        assertEquals(expected, resolveAdaptiveDensityScale(360), 0.0001f)
        assertEquals(360f / 392f, resolveAdaptiveDensityScale(360), 0.0001f)
    }

    @Test
    fun testAdaptiveDensityScale_AtOrAbove392IsUntouched() {
        assertEquals(1f, resolveAdaptiveDensityScale(392), 0f)
        assertEquals(1f, resolveAdaptiveDensityScale(411), 0f)
        assertEquals(1f, resolveAdaptiveDensityScale(600), 0f)
    }

    @Test
    fun testAdaptiveDensityScale_VeryNarrowHitsFloor() {
        assertEquals(MIN_ADAPTIVE_DENSITY_SCALE, resolveAdaptiveDensityScale(300), 0f)
        assertEquals(0.85f, resolveAdaptiveDensityScale(300), 0f)
        assertEquals(MIN_ADAPTIVE_DENSITY_SCALE, resolveAdaptiveDensityScale(1), 0f)
    }

    @Test
    fun testAdaptiveDensityScale_UndefinedOrNegativeIsUntouched() {
        // Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED == 0
        assertEquals(1f, resolveAdaptiveDensityScale(0), 0f)
        assertEquals(1f, resolveAdaptiveDensityScale(-1), 0f)
    }

    @Test
    fun testCourseAndPlateHeadersStackAtLargeFontSizes() {
        assertTrue(!shouldStackHeader(1.19f))
        assertTrue(shouldStackHeader(1.2f))
        assertTrue(shouldStackHeader(1.3f))
    }

    @Test
    fun testLazySectionCountsIncludeOneHeaderAndPartialFinalRow() {
        assertEquals(0, lazySectionItemCount(0, 2))
        assertEquals(2, lazySectionItemCount(1, 4))
        assertEquals(2, lazySectionItemCount(4, 4))
        assertEquals(3, lazySectionItemCount(5, 4))
        assertEquals(101, lazySectionItemCount(400, 4))
        // Profile and tools stay at indices 0 and 1 with or without an announcement.
        assertEquals(21, 2 + lazySectionItemCount(35, 2))
        assertEquals(9, lazySectionItemCount(15, 2))
        // Headerless sections count only the visible rows.
        assertEquals(0, lazySectionItemCount(0, 2, hasHeader = false))
        assertEquals(1, lazySectionItemCount(4, 4, hasHeader = false))
        assertEquals(2, lazySectionItemCount(5, 4, hasHeader = false))
    }

    // MARK: - resolveChecklistGridLayout

    @Test
    fun testGridLayout_Standard392dpPhoneGets4x72() {
        val layout = resolveChecklistGridLayout(availableWidth = 328.dp)
        assertEquals(4, layout.columns)
        assertEquals(72.dp, layout.tileSize)
    }

    @Test
    fun testGridLayout_Unscaled360dpPhoneGetsElastic4Columns() {
        // 296dp available: natural = 3 columns at 72dp, but 4 columns fit at <=72dp tiles.
        val layout = resolveChecklistGridLayout(availableWidth = 296.dp)
        assertEquals(4, layout.columns)
        assertEquals(68.dp, layout.tileSize)
        assertTrue(layout.tileSize in 60.dp..72.dp)
    }

    @Test
    fun testGridLayout_LargeScreenGets5x72() {
        val layout = resolveChecklistGridLayout(availableWidth = 440.dp)
        assertEquals(5, layout.columns)
        assertEquals(72.dp, layout.tileSize)
    }

    @Test
    fun testGridLayout_UltraNarrowSplitScreenDegradesGracefully() {
        val layout = resolveChecklistGridLayout(availableWidth = 200.dp)
        assertEquals(3, layout.columns)
        assertTrue(layout.tileSize in 60.dp..72.dp)
        // Total occupied width must not exceed the available width.
        val occupied = layout.tileSize * layout.columns + 8.dp * (layout.columns - 1)
        assertTrue(occupied <= 200.dp)
    }

    @Test
    fun testGridLayout_NonPositiveWidthFallsBackToSinglePreferredTile() {
        val layout = resolveChecklistGridLayout(availableWidth = 0.dp)
        assertEquals(1, layout.columns)
        assertEquals(72.dp, layout.tileSize)
    }
}
