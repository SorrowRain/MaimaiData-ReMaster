package dev.sorrowrain.starfold

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.sorrowrain.starfold.bridges.PendingPreviewSave
import dev.sorrowrain.starfold.bridges.PreviewSaveTarget
import dev.sorrowrain.starfold.bridges.clampPanOffset
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.SongCardRenderer
import dev.sorrowrain.starfold.views.songCardPreviewRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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
    fun songCardPreviewKeepsRealCoverAndRetriesOnlyAfterAMiss() {
        fun request(rendered: Int?, missing: Long?, revision: Long) =
            songCardPreviewRequest(3, rendered, missing, revision)

        val initial = request(null, null, 0)
        assertEquals(3, initial?.index)
        assertEquals(initial, request(null, null, 1)) // Don't interrupt the initial render.
        assertNull(request(3, null, 1))
        assertNull(request(3, null, 2))
        assertEquals(request(4, null, 2), initial) // Explicit difficulty switch.
        assertNull(request(3, 0, 0))
        val retry = request(3, 0, 1)
        assertEquals(0L, retry?.retryAfter)
        assertNotEquals(initial, retry)
        assertEquals(retry, request(3, 0, 2)) // Coalesce updates during the retry.
        assertNull(request(3, 1, 1))
        assertEquals(1L, request(3, 1, 2)?.retryAfter)
    }

    @Test
    fun legacySaveHoldsOriginalImageAndPrefixUntilConsumedOrDiscarded() {
        val pending = PendingPreviewSave<Any>()
        val original = PreviewSaveTarget(Any(), "first")
        val replacement = PreviewSaveTarget(Any(), "second")
        assertTrue(pending.begin(original))
        assertFalse(pending.begin(replacement))
        val granted = pending.take()
        assertSame(original.image, granted?.image)
        assertEquals("first", granted?.prefix)
        assertNull(pending.take())
        assertTrue(pending.begin(replacement))
        pending.take() // Permission denied, launch failed or preview disposed.
        assertNull(pending.take())
        assertTrue(pending.begin(original))
    }

    @Test
    fun exportOnlyNamesTheLastSuccessfullyRenderedDifficulty() {
        val song = makeFiveChartSong()
        fun prefix(selected: Int, rendered: Int?) = SongCardRenderer.exportFilePrefix(song, selected, rendered)
        assertNull(prefix(3, null))
        val original = prefix(3, 3)
        assertEquals("Starfold_Song_${song.id}_${DifficultyType.MASTER.shortName}", original)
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
