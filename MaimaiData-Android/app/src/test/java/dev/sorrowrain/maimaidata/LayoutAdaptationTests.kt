package dev.sorrowrain.maimaidata

import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.resolveChecklistGridLayout
import dev.sorrowrain.maimaidata.theme.MIN_ADAPTIVE_DENSITY_SCALE
import dev.sorrowrain.maimaidata.theme.MIN_LOGICAL_SHORTEST_WIDTH_DP
import dev.sorrowrain.maimaidata.theme.resolveAdaptiveDensityScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutAdaptationTests {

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
