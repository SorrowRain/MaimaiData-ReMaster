package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.RatingDistances
import dev.sorrowrain.starfold.services.RatingDistances.Target
import dev.sorrowrain.starfold.services.RatingTileData
import dev.sorrowrain.starfold.services.RatingTileRequest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingDistancesTests {
    private fun song(
        id: Int = 421, type: String = "SD", disabled: Boolean = false, genre: String = "舞萌",
        notes: List<Int>? = null
    ): SongData {
        val counts = notes ?: if (type == "SD") listOf(70, 10, 10, 11) else listOf(70, 10, 10, 8, 3)
        return SongData(
            basicInfo = SongData.BasicInfo("Test", 120, "-", genre, false, "Track", "20000"),
            charts = List(5) { SongData.RawChart("-", counts) },
            ds = listOf(4.0, 6.0, 10.0, 12.0, 13.0), id = id.toString(),
            level = listOf("4", "6", "10", "12", "13"), title = "Track", type = type, isDisabled = disabled
        )
    }

    private fun score(index: Int = 3, achievement: Double = 99.9877, dx: Int = 283, id: Int = 421, type: String = "SD") =
        ProberRecord(achievements = achievement, ds = 12.0, levelIndex = index, songId = id,
            title = "Track", type = type, dxScore = dx)

    private fun input(
        vararg scores: ProberRecord, songs: List<SongData> = listOf(song()),
        excluded: Set<String> = emptySet(), best: List<ProberRecord> = emptyList(), queued: Set<ChartRef> = emptySet()
    ) = RatingInput(
        songs = songs, recordsByKey = scores.associateBy { "${it.songId}_${it.levelIndex}" },
        best50 = Best50Summary(best, emptyList()), excluded = excluded, hasScores = true, queued = queued
    )

    @Test
    fun ratingSplitsEachFourDecimalScoreIntoOnlyItsNextGrade() {
        assertEquals(listOf("距 SSS", "距 SSS+"), Target.options(false).map { it.tabTitle })
        val data = input(score(0, 100.35), score(1, 99.8499), score(2, 99.85), score(), score(4, 100.4999))
        val pages = RatingDistances.project(data, dx = false)
        assertEquals(setOf(Target.SSS, Target.SSSP), pages.keys)
        val sss = pages.getValue(Target.SSS)
        assertEquals(listOf(3, 2), sss.matches.map { it.ref.index })
        assertEquals(listOf(123, 1_500), sss.matches.map { it.gap })
        assertEquals("99.9877%", sss.matches.first().currentText)
        assertEquals("MAS 12.0", sss.matches.first().badge)
        assertEquals("距 SSS 还差 0.0123%", sss.matches.first().note)
        val plus = pages.getValue(Target.SSSP)
        assertEquals(listOf(4, 0), plus.matches.map { it.ref.index })
        assertEquals(listOf(1, 1_500), plus.matches.map { it.gap })
        assertEquals("距 SSS+ 还差 0.0001%", plus.matches.first().note)
        assertNull(RatingDistances.closest(input(score(3, 100.5)), dx = false))
    }

    @Test
    fun dxUsesCeilingsAndAnInclusiveTwoPercentWindowWithoutAConstant() {
        assertEquals(listOf("距四星", "距五星"), Target.options(true).map { it.tabTitle })
        // 101 notes give 303 points. The largest eligible gap is six points.
        val data = input(score(0, dx = 288), score(1, dx = 281), score(2, dx = 282), score(), score(4, dx = 288))
        val pages = RatingDistances.project(data, dx = true)
        assertEquals(setOf(Target.FOUR, Target.FIVE), pages.keys)
        val four = pages.getValue(Target.FOUR)
        assertEquals(listOf(3), four.matches.map { it.ref.index })
        assertEquals(listOf(5), four.matches.map { it.gap })
        assertEquals("283 / 303", four.matches.first().currentText)
        val five = pages.getValue(Target.FIVE)
        assertEquals(listOf(4), five.matches.map { it.ref.index })
        assertEquals("距五星还差 6 分", five.matches.first().note)

        val missing = input(score(), songs = listOf(song().copy(ds = emptyList())))
        val preview = requireNotNull(RatingDistances.closest(missing, dx = true))
        assertEquals(Target.FOUR, preview.distanceTarget)
        assertEquals("283 / 303", preview.currentText)
        assertEquals("距四星还差 5 分", preview.note)
        assertEquals(5, RatingDistances.project(missing, dx = true).getValue(Target.FOUR).matches.single().gap)
        assertNull(RatingDistances.closest(missing, dx = false))
    }

    @Test
    fun previewChoosesTheNearestAcrossBothPagesAndPrefersTheHigherTargetOnTies() {
        val high = score(4, 100.4999, dx = 293)
        val low = score(3, 99.9999, dx = 287)
        for (data in listOf(input(high), input(score(), high), input(low, high))) {
            val rating = requireNotNull(RatingDistances.closest(data, dx = false))
            assertEquals(4, rating.index)
            assertEquals(Target.SSSP, rating.distanceTarget)
            assertEquals("距 SSS+ 还差 0.0001%", rating.note)
            assertEquals("100.4999%", rating.currentText)
            val dx = requireNotNull(RatingDistances.closest(data, dx = true))
            assertEquals(4, dx.index)
            assertEquals(Target.FIVE, dx.distanceTarget)
            assertEquals("距五星还差 1 分", dx.note)
            assertEquals("293 / 303", dx.currentText)
        }
        val nearerLow = input(low, score(4, 100.4998, dx = 292))
        assertEquals(Target.SSS, RatingDistances.closest(nearerLow, dx = false)?.distanceTarget)
        assertEquals(Target.FOUR, RatingDistances.closest(nearerLow, dx = true)?.distanceTarget)
    }

    @Test
    fun previewMatchesDefaultRowsEvenWhenGreenAndYellowAreCloser() {
        val data = input(score(0, 99.9999, dx = 287), score(1, 99.9998, dx = 286),
            score(2, 99.9997, dx = 283), score(3, 99.9996, dx = 284), score(4, 99.9995, dx = 285))
        for (dx in listOf(false, true)) {
            val page = RatingDistances.project(data, dx).getValue(if (dx) Target.FOUR else Target.SSS)
            val expected = if (dx) listOf(4, 3) else listOf(2, 3, 4)
            assertEquals(if (dx) 0 else 2, page.lowerCount)
            assertEquals(if (dx) expected else listOf(0, 1) + expected, page.rows(includeLower = true).map { it.ref.index })
            val rows = page.rows(includeLower = false)
            assertEquals(expected, rows.map { it.ref.index })
            val preview = requireNotNull(RatingDistances.closest(data, dx))
            assertEquals(rows.first().song.id, preview.song.id)
            assertEquals(rows.first().ref.index, preview.index)
            assertEquals(rows.first().note, preview.note)
            assertEquals(rows.first().currentText, preview.currentText)
            assertEquals(rows.first().target, preview.distanceTarget)
        }
    }

    @Test
    fun queuedChartsRemainInTheirDistancePagesUntilExcluded() {
        val scores = arrayOf(score(3), score(4, 100.4, dx = 291))
        val data = input(*scores, queued = setOf(ChartRef(song(), 3), ChartRef(song(), 4)))
        for (dx in listOf(false, true)) {
            val pages = RatingDistances.project(data, dx)
            for (target in Target.options(dx)) {
                val entry = pages.getValue(target).matches.single()
                assertTrue(entry.ref in data.queued)
                assertTrue(entry.accessibilityLabel.contains("当前 ${entry.currentText}"))
                assertTrue(entry.accessibilityLabel.contains(entry.note))
            }
        }
        val excluded = input(*scores, queued = data.queued, excluded = setOf("421_3"))
        for (dx in listOf(false, true)) {
            assertEquals(4, RatingDistances.closest(excluded, dx)?.index)
            val pages = RatingDistances.project(excluded, dx)
            assertEquals(listOf(4), pages.values.flatMap { it.matches }.map { it.ref.index })
        }
    }

    @Test
    fun lowerScoresRemainExpandableWhenHigherChartsAreAbsentReachedExcludedOrConflicting() {
        val lower = arrayOf(score(0), score(1, 100.4, dx = 290))
        val excluded = input(*lower, score(), excluded = setOf("421_3"))
        val conflict = input(*lower, score(), best = listOf(score(type = "DX")))
        for (data in listOf(input(*lower), input(*lower, score(3, 100.5, dx = 294)), excluded, conflict)) {
            for (dx in listOf(false, true)) {
                assertNull(RatingDistances.closest(data, dx))
                val pages = RatingDistances.project(data, dx)
                for ((index, target) in Target.options(dx).withIndex()) {
                    val page = pages.getValue(target)
                    assertTrue(page.rows(includeLower = false).isEmpty())
                    assertEquals(if (dx) 0 else 1, page.lowerCount)
                    assertEquals(if (dx) emptyList() else listOf(index), page.rows(includeLower = true).map { it.ref.index })
                }
            }
        }
    }

    @Test
    fun legacyStarPreferencesNeverHideOrRetargetTheQuickLookup() {
        val saved = """
            {"checklists":[],"stars":[{"chart":{"songID":"421","type":"SD","index":3,"title":"Track"},"stars":5}]}
        """
        val decoder = Json { ignoreUnknownKeys = true }
        val board = decoder.decodeFromString<RatingBoard>(saved)
        val data = input(score())
        val query = RatingDeckQuery("demo/cn", 1, board, data)
        val request = RatingTileRequest(query, listOf(RatingWidgetKind.STARS))
        val tile = RatingTileData.project(request, data)
        assertTrue(tile.deck.cards.isEmpty())
        assertEquals(Target.FOUR, tile.dx?.distanceTarget)
        assertEquals("距四星还差 5 分", tile.dx?.note)
        assertEquals("283 / 303", tile.dx?.currentText)
        val hidden = RatingTileRequest(query, listOf(RatingWidgetKind.NEAR)).reusing(request)
        assertFalse(hidden.dx)
        assertNull(RatingTileData.project(hidden, data, reusing = tile).dx)
        val page = RatingDistances.project(data, dx = true).getValue(Target.FOUR)
        assertEquals(listOf(ChartRef(song(), 3)), page.rows(includeLower = false).map { it.ref })
    }

    @Test
    fun tiesUseTheExactSongAndDifficultyAndRespectExclusions() {
        val sd = song()
        val dx = song(10421, type = "DX")
        val records = input(score(3, id = 10421, type = "DX"), score(3), score(2)).recordsByKey
        fun data(excluded: Set<String>) = RatingInput(
            songs = listOf(dx, sd), songsById = mapOf(10421 to dx, 421 to sd),
            recordsByKey = records, hasScores = true, excluded = excluded
        )
        for (mode in listOf(true, false)) {
            val first = RatingDistances.closest(data(emptySet()), mode)
            assertEquals("SD", first?.song?.type)
            assertEquals(if (mode) 3 else 2, first?.index)
            val next = RatingDistances.closest(data(setOf("421_2", "421_3")), mode)
            assertEquals("10421", next?.song?.id)
            assertEquals(3, next?.index)
        }
    }

    @Test
    fun unavailableAndContradictoryRecordsNeverBecomeCandidates() {
        fun assertEmpty(data: RatingInput) {
            for (dx in listOf(false, true)) {
                assertNull(RatingDistances.closest(data, dx))
                val pages = RatingDistances.project(data, dx)
                assertEquals(2, pages.size)
                assertTrue(pages.values.all { it.matches.isEmpty() && it.emptyHint.isNotEmpty() })
            }
        }
        fun data(
            record: ProberRecord = score(), hasScores: Boolean = true, ready: Boolean = true
        ) = RatingInput(songs = listOf(song()), recordsByKey = mapOf("421_3" to record),
            hasScores = hasScores, catalogReady = ready)
        assertEmpty(input())
        assertEmpty(data(hasScores = false))
        assertEmpty(data(ready = false))
        assertEmpty(input(score(), songs = emptyList()))
        for (track in listOf(song(disabled = true), song(genre = MaimaiConstants.GENRE_UTAGE), song(49))) {
            assertEmpty(input(score(), songs = listOf(track)))
        }
        for (value in listOf(score(type = "DX"), score(id = 123), score(2))) assertEmpty(data(record = value))
        assertEmpty(input(score(), best = listOf(score(type = "DX"))))
    }

    @Test
    fun eachLookupRejectsMissingOrInvalidScoresForItsMetric() {
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 102.0)) {
            val data = input(score(3, value))
            assertNull(RatingDistances.closest(data, dx = false))
            assertTrue(RatingDistances.project(data, dx = false).values.all { it.matches.isEmpty() })
        }
        for (value in listOf(0, -1, 304)) {
            val data = input(score(dx = value))
            assertNull(RatingDistances.closest(data, dx = true))
            assertTrue(RatingDistances.project(data, dx = true).values.all { it.matches.isEmpty() })
        }
        val emptyNotes = input(score(), songs = listOf(song(notes = emptyList())))
        assertNull(RatingDistances.closest(emptyNotes, dx = true))
    }
}
