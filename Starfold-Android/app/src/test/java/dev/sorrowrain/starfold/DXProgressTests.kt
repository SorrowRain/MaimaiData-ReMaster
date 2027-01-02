package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.DXProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DXProgressTests {
    private fun song(
        notes: List<Int> = listOf(70, 10, 10, 8, 3), type: String = "DX",
        title: String = "Test", disabled: Boolean = false, isNew: Boolean = false
    ) = SongData(
        basicInfo = SongData.BasicInfo("Test", 120, "-", "舞萌", isNew, title, "20000"),
        charts = List(4) { SongData.RawChart("-", if (it == 3) notes else listOf(1, 0, 0, 0, 0)) },
        ds = listOf(4.0, 6.0, 10.0, 12.0), id = if (type == "SD") "421" else "10421",
        level = listOf("4", "6", "10", "12"), title = title, type = type, isDisabled = disabled
    )

    private fun score(dx: Int, id: Int = 10421, index: Int = 3, type: String = "DX") =
        ProberRecord(achievements = 100.0, ds = 12.0, levelIndex = index, songId = id,
            title = "Test", type = type, dxScore = dx)

    private fun project(current: ProberRecord?): DXProgress? {
        val track = song()
        return DXProgress.project(
            track, 3,
            RatingInput(songs = listOf(track), recordsByKey = current?.let { mapOf("10421_3" to it) }.orEmpty(),
                hasScores = true)
        )
    }

    @Test
    fun earnedStarsUseTheSameCeilingAsEveryThreshold() {
        for ((offset, minimum) in listOf(258, 273, 282, 288, 294).withIndex()) {
            val stars = offset + 1
            assertEquals(minimum, DXProgress.threshold(303, stars))
            assertEquals(stars, DXProgress.earnedStars(minimum, 303))
            assertEquals(offset.takeIf { it > 0 }, DXProgress.earnedStars(minimum - 1, 303))
        }
        for (score in listOf(-1, 0, 304)) assertNull(DXProgress.earnedStars(score, 303))
        for (stars in listOf(0, 6)) assertNull(DXProgress.threshold(303, stars))
        for (maximum in listOf(-1, 0)) {
            assertNull(DXProgress.earnedStars(1, maximum))
            assertNull(DXProgress.threshold(maximum, 5))
        }
        assertEquals(2_083_059_138, DXProgress.threshold(Int.MAX_VALUE, 5))
        assertEquals(4, DXProgress.earnedStars(2_083_059_137, Int.MAX_VALUE))
        assertEquals(5, DXProgress.earnedStars(2_083_059_138, Int.MAX_VALUE))
        assertEquals(285, DXProgress.threshold(300, 4))
        assertEquals(291, DXProgress.threshold(300, 5))
    }

    @Test
    fun unknownScoreIsNotZeroOrComplete() {
        for (value in listOf(null, score(0), score(-1), score(304), score(300, id = 421),
            score(300, index = 2), score(300, type = "SD"))) {
            assertNull(project(value))
        }
        val track = song()
        val loading = RatingInput(songs = listOf(track), recordsByKey = mapOf("10421_3" to score(303)), hasScores = false)
        assertNull(DXProgress.project(track, 3, loading))
    }

    @Test
    fun rejectsUnverifiedCatalogAndAcceptsStandardCharts() {
        for (invalid in listOf(
            song(emptyList()), song(listOf(0, 0, 0, 0, 0)), song(listOf(102, -1, 0, 0, 0)),
            song(listOf(Int.MAX_VALUE, 1, 0, 0, 0)), song(listOf(70, 10, 10, 11)),
            song(disabled = true)
        )) {
            val input = RatingInput(songs = listOf(invalid), recordsByKey = mapOf("10421_3" to score(287)), hasScores = true)
            assertNull(DXProgress.project(invalid, 3, input))
        }
        val track = song()
        assertNull(DXProgress.project(track, 3,
            RatingInput(songs = listOf(track), recordsByKey = mapOf("10421_3" to score(287)), hasScores = true, catalogReady = false)))
        val sd = song(listOf(70, 10, 10, 11), type = "SD")
        val input = RatingInput(songs = listOf(sd), recordsByKey = mapOf("421_3" to score(294, 421, type = "SD")),
            hasScores = true)
        val result = requireNotNull(DXProgress.project(sd, 3, input))
        assertEquals(5, result.stars)
        assertEquals(303, result.maximum)
        assertEquals(294, result.current)
        assertEquals(0, result.gap)
    }

    @Test
    fun automaticTargetMovesFromFourToFiveWithoutAStoredGoal() {
        val track = song()
        for ((dx, stars, gap) in listOf(
            Triple(283, 4, 5), Triple(287, 4, 1), Triple(288, 5, 6),
            Triple(293, 5, 1), Triple(294, 5, 0), Triple(303, 5, 0)
        )) {
            val input = RatingInput(songs = listOf(track), recordsByKey = mapOf("10421_3" to score(dx)), hasScores = true)
            val row = requireNotNull(DXProgress.project(track, 3, input))
            assertEquals(stars, row.stars)
            assertEquals(303, row.maximum)
            assertEquals(dx, row.current)
            assertEquals(gap, row.gap)
        }
    }

    @Test
    fun conflictingBestScoreRejectsProjection() {
        for (isNew in listOf(false, true)) {
            val track = song(isNew = isNew)
            val current = score(294)
            fun progress(best: List<ProberRecord>): DXProgress? {
                val cached = if (isNew) Best50Summary(emptyList(), best) else Best50Summary(best, emptyList())
                val input = RatingInput(
                    songs = listOf(track), recordsByKey = mapOf("10421_3" to current),
                    best50 = cached, hasScores = true
                )
                return DXProgress.project(track, 3, input)
            }
            assertEquals(0, progress(emptyList())?.gap)
            assertNull(progress(listOf(current, score(294, type = "SD"))))
            assertEquals(0, progress(listOf(score(1, index = 2, type = "SD")))?.gap)
        }
    }
}
