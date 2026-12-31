package dev.sorrowrain.maimaidata

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.sorrowrain.maimaidata.bridges.clampPanOffset
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.SongCardRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongCardRendererTests {

    private fun makeFiveChartSong(
        id: String = "11451",
        title: String = "测试曲目",
        aliases: List<String>? = listOf("别称A", "别称B", "  别称A  ", "测试曲目", "")
    ): SongData = SongData(
        basicInfo = SongData.BasicInfo(
            artist = "测试曲师",
            bpm = 185,
            from = "舞萌DX 2025",
            genre = "舞萌",
            isNew = false,
            title = title,
            version = "25000"
        ),
        charts = listOf(
            SongData.RawChart(charter = "-", notes = listOf(100, 10, 5, 0, 2)),
            SongData.RawChart(charter = "-", notes = listOf(180, 20, 10, 5, 5)),
            SongData.RawChart(charter = "ExpertCharter", notes = listOf(400, 40, 60, 20, 15)),
            SongData.RawChart(charter = "MasterCharter", notes = listOf(600, 80, 120, 40, 30)),
            SongData.RawChart(charter = "ReMasterCharter", notes = listOf(720, 90, 140, 50, 40))
        ),
        ds = listOf(5.0, 8.2, 12.6, 14.5, 14.8),
        oldDs = null,
        id = id,
        level = listOf("5", "8", "12+", "14+", "14+"),
        title = title,
        type = MaimaiConstants.CHART_TYPE_DX,
        alias = aliases
    )

    @Test
    fun resolvedSelectedChartPicksRequestedOrFallsBackToHighest() {
        val song = makeFiveChartSong()
        assertEquals(DifficultyType.EXPERT, SongCardRenderer.resolvedSelectedChart(song, 2)?.difficulty)
        assertEquals(DifficultyType.REMASTER, SongCardRenderer.resolvedSelectedChart(song, 4)?.difficulty)
        assertEquals(DifficultyType.REMASTER, SongCardRenderer.resolvedSelectedChart(song, 99)?.difficulty)
    }

    @Test
    fun exportOnlyNamesTheLastSuccessfullyRenderedDifficulty() {
        val song = makeFiveChartSong()
        fun prefix(selected: Int, rendered: Int?) = SongCardRenderer.exportFilePrefix(song, selected, rendered)
        assertNull(prefix(3, null))
        val original = prefix(3, 3)
        assertTrue(original?.endsWith("_" + DifficultyType.MASTER.shortName) == true)
        assertNull(prefix(4, 3))
        assertNull(prefix(3, 4)) // A late result must not overwrite a rollback.
        assertTrue(prefix(4, 4)?.endsWith("_" + DifficultyType.REMASTER.shortName) == true)
        assertEquals(prefix(4, 4), prefix(99, 99)) // Same fallback as the actual drawing.
    }

    @Test
    fun ratingTierGridComputesSixTiersDescending() {
        val grid = SongCardRenderer.ratingTierGrid(15.0)
        assertEquals(listOf("SSS+", "SSS", "SS+", "SS", "S+", "S"), grid.map { it.label })
        assertEquals(337, grid.first().rating)
        assertTrue(grid.zipWithNext().all { (a, b) -> a.rating > b.rating })
        assertTrue(SongCardRenderer.ratingTierGrid(0.0).isEmpty())
    }

    @Test
    fun displayAliasesTrimsDeduplicatesAndRemovesExactTitle() {
        val song = makeFiveChartSong()
        assertEquals(listOf("别称A", "别称B"), SongCardRenderer.displayAliases(song))
    }

    @Test
    fun previewResetsAtFitAndClampsZoomAgainstTheMeasuredViewport() {
        val viewport = IntSize(360, 640)
        assertEquals(Offset.Zero, clampPanOffset(60f, -20f, 1f, viewport))
        assertEquals(Offset.Zero, clampPanOffset(60f, -20f, 3f, IntSize.Zero))
        assertEquals(Offset(180f, -320f), clampPanOffset(900f, -900f, 2f, viewport))
        assertEquals(Offset(-45f, 56f), clampPanOffset(-45f, 56f, 4.5f, viewport))
    }

    @Test
    fun canvasKeepsClearanceAboveHeroAndBelowFooter() {
        assertEquals(96, (SongCardRenderer.TOP_INSET * SongCardRenderer.OUTPUT_SCALE).toInt())
        assertEquals(72, (SongCardRenderer.FOOTER_INSET * SongCardRenderer.OUTPUT_SCALE).toInt())
    }

    @Test
    fun logicalGeometryMatches1170pxWidth() {
        assertEquals(1170, (SongCardRenderer.LOGICAL_WIDTH * SongCardRenderer.OUTPUT_SCALE).toInt())
    }
}
