package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingCalculator
import dev.sorrowrain.starfold.models.SongChartSelection
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.ScoreRecommender
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongChartSelectionTests {
    private fun song(
        count: Int = 4, id: String = "912", type: String = "SD", title: String = "Sample",
        genre: String = "Test", disabled: Boolean = false, master: Double = 13.0
    ) = SongData(
        basicInfo = SongData.BasicInfo("Test", 120, "A", genre, false, title, ""),
        charts = List(count) { SongData.RawChart("-", if (type == "SD") listOf(1, 2, 3, 4) else listOf(1, 2, 3, 4, 5)) },
        ds = listOf(4.0, 7.0, 10.0, master, 14.0).take(count), id = id,
        level = listOf("4", "7", "10", "13", "14").take(count), title = title, type = type, isDisabled = disabled
    )

    @Test
    fun savedNavigationChoicePrecedesTheFirstDetailComposition() {
        val title = "白 / 紫 & + ? # : 100%"
        val before = SongChartSelection(song(title = title), 3)
        val restored = Json.decodeFromString<SongChartSelection>(Json.encodeToString(before))
        assertEquals(before, restored)
        assertEquals(3, restored.chart(song(count = 5, title = title))?.index)
        assertNull(restored.chart(song(type = "DX", title = title)))
        assertNull(restored.chart(song(count = 5, title = "Another edition")))
    }

    @Test
    fun newRemasterDoesNotRetargetAnOpenMasterSelection() {
        val original = song()
        val refreshed = song(5, master = 13.4)
        val fromRating = SongChartSelection(original, DifficultyType.MASTER.recordLevelIndex)
        assertEquals(SongChartSelection(original), fromRating)
        val chart = requireNotNull(fromRating.chart(refreshed))
        assertEquals(3, chart.index)
        assertEquals(DifficultyType.MASTER, chart.difficulty)
        assertEquals(13.4, chart.ds, 0.00001)
        assertEquals(ChartRef(original, 3), ChartRef(refreshed, chart.index))
        assertEquals(4, SongChartSelection(refreshed).index)
    }

    @Test
    fun removedSlotNeedsAnExplicitChoiceAndCanReturn() {
        val selection = SongChartSelection(song(5), 4)
        val trimmed = song()
        assertTrue(selection.matches(trimmed))
        assertNull(selection.chart(trimmed))
        assertNull(selection.selecting(4, trimmed))
        assertNull(SongChartSelection(trimmed, 4).chart(trimmed))
        assertEquals(DifficultyType.REMASTER, selection.chart(song(5))?.difficulty)
        val chosen = requireNotNull(selection.selecting(2, trimmed))
        assertEquals(DifficultyType.EXPERT, chosen.chart(song(5))?.difficulty)
        assertNull(chosen.chart(song(0)))
        assertNull(SongChartSelection(song(0)).chart(trimmed))
    }

    @Test
    fun onlyAnExplicitEditionSwitchChangesIdentity() {
        val sd = song(5)
        val dx = song(4, id = "10912", type = "DX")
        val purple = SongChartSelection(sd, 3)
        assertNull(purple.chart(dx))
        val switched = requireNotNull(purple.switching(dx))
        assertEquals(dx.id, switched.songId)
        assertEquals(DifficultyType.MASTER, switched.chart(dx)?.difficulty)
        assertNull(switched.chart(sd))
        val white = SongChartSelection(sd, 4)
        val unavailable = requireNotNull(white.switching(dx))
        assertNull(unavailable.chart(dx))
        assertEquals(white, unavailable.switching(sd))
    }

    @Test
    fun catalogReplacementOrRetirementCannotSilentlyAdoptTheSelection() {
        val selection = SongChartSelection(song())
        for (candidate in listOf(song(id = "913"), song(type = "DX"), song(title = "Replacement"),
            song(genre = MaimaiConstants.GENRE_UTAGE), song(disabled = true))) {
            assertFalse(selection.matches(candidate))
            assertNull(selection.chart(candidate))
            assertNull(selection.selecting(2, candidate))
            assertNull(selection.switching(candidate))
        }
    }

    @Test
    fun utagePlayerTwoDoesNotFallBackToPlayerOne() {
        val pair = song(2, genre = MaimaiConstants.GENRE_UTAGE)
        val second = SongChartSelection(pair, 11)
        assertEquals(1, second.index)
        assertEquals(11, second.chart(pair)?.recordLevelIndex)
        assertEquals(0, SongChartSelection(pair, 10).chart(pair)?.index)
        assertNull(second.chart(song(1, genre = MaimaiConstants.GENRE_UTAGE)))
    }

    @Test
    fun comparisonCanSwitchToEitherLowerDifficultyWithoutLosingTheOthers() {
        val source = song(5)
        val white = SongChartSelection(source)
        for (index in listOf(4, 2, 3)) {
            val selected = requireNotNull(white.selecting(index, source))
            val comparison = ScoreRecommender.detailComparison(
                source, selected.index, emptyMap(), Best50Summary(emptyList(), emptyList()),
                hasScores = true, includeAPBonus = false
            )
            assertEquals(listOf(4, 3, 2), comparison.rows.map { it.chart.index })
            assertEquals(2, comparison.recommendedChartIndex)
            val chart = requireNotNull(selected.chart(source))
            val ceiling = RatingCalculator.singleSongRating(chart.ds, 100.5, isAP = false, apBonusEnabled = false)
            assertEquals(ceiling, comparison.tierRows.first().singleRating)
        }
        assertNull(white.selecting(white.index, song()))
    }

    @Test
    fun comparisonKeepsTheOriginalTieBreakAndExcludesOnlyFromTheRecommendation() {
        val source = song(5, master = 14.0)
        val best = Best50Summary(emptyList(), emptyList())
        val tied = ScoreRecommender.detailComparison(
            source, 2, emptyMap(), best, hasScores = true, includeAPBonus = false, excludedKeys = setOf("912_2")
        )
        assertEquals(3, tied.recommendedChartIndex)
        assertEquals(listOf(4, 3, 2), tied.rows.map { it.chart.index })
        assertTrue(tied.rows.last().tiers.isNotEmpty())

        val other = ProberRecord(achievements = 99.0, ds = 14.0, levelIndex = 3, songId = 912, title = "Sample", type = "DX")
        val conflict = ScoreRecommender.detailComparison(
            source, 3, mapOf("912_3" to other), best, hasScores = true,
            includeAPBonus = false, excludedKeys = setOf("912_2")
        )
        assertEquals(listOf(4, 3, 2), conflict.rows.map { it.chart.index })
        assertTrue(conflict.rows[1].conflict)
        assertTrue(conflict.rows[1].tiers.isEmpty())
        assertNull(conflict.rows[1].record)
        assertFalse(conflict.showB50)
        assertTrue(conflict.tierRows.all { it.b50Gain == null })
        assertEquals(4, conflict.recommendedChartIndex)
    }
}
