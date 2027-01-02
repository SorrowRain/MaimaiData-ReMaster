package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.PlayQueueNote
import dev.sorrowrain.starfold.services.PlayQueueProjection
import dev.sorrowrain.starfold.services.PracticePicker
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayQueueProjectionTests {
    private fun song(
        id: Int = 421, title: String = "Sample", type: String = "SD", disabled: Boolean = false, count: Int = 5
    ) = SongData(
        basicInfo = SongData.BasicInfo("Artist", 120, "A", "Test", false, title, ""),
        charts = List(count) { SongData.RawChart("-", if (type == "SD") listOf(1, 2, 3, 4) else listOf(1, 2, 3, 4, 5)) },
        ds = listOf(4.0, 7.0, 10.0, 13.7, 14.0).take(count), id = id.toString(),
        level = listOf("4", "7", "10", "13+", "14").take(count), title = title, type = type, isDisabled = disabled
    )

    private fun score(index: Int, value: Double, type: String = "SD", fc: String = "", dx: Int = 0) =
        ProberRecord(achievements = value, ds = listOf(4.0, 7.0, 10.0, 13.7, 14.0)[index],
            fc = fc, levelIndex = index, songId = 421, title = "Sample", type = type, dxScore = dx)

    private fun plate(white: Boolean = false) = PlateCheckScope(
        id = "orange", title = "橙 · A", versionAsset = "A",
        rule = PlateCheckScope.Rule.ExplicitIds(setOf(421), if (white) setOf(421) else emptySet())
    )

    @Test
    fun explicitIntentsStayOnTheirOriginalColorsAfterRestartAndSync() {
        val track = song()
        val queue = PlayQueue().setting(true, ChartRef(track, 2), PlayIntent.goal(CheckDisplayMode.FC))
            .setting(true, ChartRef(track, 3), PlayIntent.grade("SSS"))
            .setting(true, ChartRef(track, 4), PlayIntent.dx(4))
        val restored = Json.decodeFromString<PlayQueue>(Json.encodeToString(queue))
        val goals = listOf(ChecklistGoal(true, "orange", CheckDisplayMode.AP), ChecklistGoal(false, "10", CheckDisplayMode.SSS))
        fun contexts(vararg scores: ProberRecord, quick: Boolean = false, dxEnabled: Boolean = true): List<String?> {
            val input = RatingInput(
                songs = listOf(track), scopes = listOf(plate(white = true)), recordsByKey = scores.associateBy { "421_${it.levelIndex}" },
                hasScores = scores.isNotEmpty(), isQuickSync = quick
            )
            return PlayQueueProjection.rows(restored, input, goals, dxEnabled).map { it.context }
        }
        assertEquals(listOf("目标 DX 四星", "目标 SSS", "目标 FC"), contexts())
        assertEquals("目标 DX 四星", contexts(score(4, 100.0, dx = 26), dxEnabled = false).first())
        assertEquals(listOf("目标 DX 四星  还差 3 分", "目标 SSS  还差 0.0123%", "目标 FC"),
            contexts(score(2, 99.0), score(3, 99.9877), score(4, 100.0, dx = 26)))
        assertEquals(listOf("目标 DX 四星  还差 1 分", "目标 SSS  还差 0.0001%", "目标 FC  待完整同步"),
            contexts(score(2, 100.0), score(3, 99.9999), score(4, 100.0, dx = 28), quick = true))
        assertEquals(listOf("已达成 DX 四星", "已达成 SSS", "已达成 FC"),
            contexts(score(2, 100.0, fc = "fcp"), score(3, 100.4), score(4, 100.0, dx = 29), quick = true))
        assertEquals(List(3) { "成绩待核对" }, contexts(
            score(2, 100.0, type = "DX", fc = "app"), score(3, 100.0, type = "DX"), score(4, 100.0, type = "DX", dx = 30)
        ))
    }

    @Test
    fun dashboardNotesKeepGoalsAndGainsSeparateFromTheCurrentScore() {
        val track = song()
        val queue = PlayQueue().setting(true, ChartRef(track, 1), PlayIntent.goal(CheckDisplayMode.FC))
            .setting(true, ChartRef(track, 2), PlayIntent.pushGrade("SS"))
            .setting(true, ChartRef(track, 3), PlayIntent.grade("SSS"))
            .setting(true, ChartRef(track, 4), PlayIntent.dx(4))
        val red = score(2, 98.5)
        val input = RatingInput(songs = listOf(track), recordsByKey = mapOf(
            "421_1" to score(1, 99.0), "421_2" to red, "421_3" to score(3, 99.9877), "421_4" to score(4, 100.0, dx = 26)
        ), best50 = Best50Summary(listOf(red), emptyList()), hasScores = true)
        val rows = PlayQueueProjection.rows(queue, input)
        assertEquals(listOf(
            PlayQueueNote("目标 DX 四星"), PlayQueueNote("目标 SSS", "还差 0.0123%"),
            PlayQueueNote("目标 SS", "可加 6 分"), PlayQueueNote("目标 FC")
        ), rows.map { it.note })
        assertEquals(listOf("目标 DX 四星", "目标 SSS  还差 0.0123%", "目标 SS  可加 6 分", "目标 FC"), rows.map { it.context })
        assertEquals(listOf("100.0000%", "99.9877%", "98.5000%", "99.0000%"), rows.map { it.currentText })
        val enabled = PlayQueueProjection.rows(queue, input, dxEnabled = true)
        assertEquals(PlayQueueNote("目标 DX 四星", "还差 3 分"), enabled.first().note)
        assertEquals(rows.drop(1).map { it.note }, enabled.drop(1).map { it.note })
    }

    @Test
    fun unreportedQuickChartKeepsThePracticeGainWithoutClaimingAnUnplayedScore() {
        val track = song()
        val other = score(2, 98.5)
        val input = RatingInput(songs = listOf(track), recordsByKey = mapOf("421_2" to other),
            best50 = Best50Summary(listOf(other), emptyList()), hasScores = true, isQuickSync = true)
        val suggestion = requireNotNull(PracticePicker.chart(track, 3, input))
        val gain = requireNotNull(suggestion.gainTier)
        val queue = PlayQueue().setting(true, suggestion.ref, suggestion.queueIntent)
        val row = PlayQueueProjection.rows(queue, input).single()
        assertNull(row.currentText)
        assertEquals("目标 ${gain.label}  可加 ${gain.gain} 分", row.context)
        val guest = RatingInput(songs = listOf(track), recordsByKey = input.recordsByKey, best50 = input.best50,
            hasScores = false, isQuickSync = true)
        assertEquals("目标 ${gain.label}", PlayQueueProjection.rows(queue, guest).single().context)
    }

    @Test
    fun fixedPushGradeRecomputesOnlyItsOwnGainAndNeverAdvances() {
        val track = song()
        val ref = ChartRef(track, 2)
        val goals = listOf(ChecklistGoal(false, "10", CheckDisplayMode.AP))
        var queue = PlayQueue().setting(true, ref, PlayIntent.pushGrade("SS"))
        fun hint(value: Double, full: Boolean = false): String? {
            val own = score(2, value)
            val bucket = if (full) List(35) { score(3, 100.0) } else listOf(own)
            val input = RatingInput(songs = listOf(track), recordsByKey = mapOf("421_2" to own),
                best50 = Best50Summary(bucket, emptyList()), hasScores = true)
            return PlayQueueProjection.rows(queue, input, goals).single().context
        }
        assertEquals("目标 SS  可加 11 分", hint(97.0))
        assertEquals("目标 SS  可加 6 分", hint(98.5))
        assertEquals("目标 SS", hint(98.5, full = true))
        assertEquals("已达成 SS", hint(99.0))
        assertEquals("已达成 SS", hint(100.5))
        queue = queue.setting(false, ref).setting(true, ref, PlayIntent.practice)
        assertEquals("目标 SS  可加 6 分", hint(98.5))
        assertEquals("练习", hint(100.5))
    }

    @Test
    fun greenAndYellowPracticeKeepTheirRealGainEvenWhenExcluded() {
        val track = song()
        val queue = PlayQueue().setting(true, ChartRef(track, 0), PlayIntent.practice)
            .setting(true, ChartRef(track, 1), PlayIntent.pushGrade("SS"))
        val green = score(0, 98.5)
        val yellow = score(1, 98.5)
        val input = RatingInput(songs = listOf(track), recordsByKey = mapOf("421_0" to green, "421_1" to yellow),
            best50 = Best50Summary(listOf(yellow, green), emptyList()), excluded = setOf("421_0", "421_1"), hasScores = true)
        assertEquals(listOf("目标 SS  可加 5 分", "目标 SS  可加 3 分"),
            PlayQueueProjection.rows(queue, input).map { it.context })
    }

    @Test
    fun nearPlusAndFiveStarsUseIndependentCurrentMetrics() {
        val track = song()
        val queue = PlayQueue().setting(true, ChartRef(track, 3), PlayIntent.grade("SSS+"))
            .setting(true, ChartRef(track, 4), PlayIntent.dx(5))
        fun input(purple: ProberRecord, white: ProberRecord) = RatingInput(
            songs = listOf(track), recordsByKey = mapOf("421_3" to purple, "421_4" to white), hasScores = true
        )
        val sample = input(score(3, 100.4999), score(4, 0.0, dx = 29))
        assertEquals("目标 DX 五星", PlayQueueProjection.rows(queue, sample).first().context)
        val rows = PlayQueueProjection.rows(queue, sample, dxEnabled = true)
        assertNull(rows.first().currentText)
        assertEquals(listOf("目标 DX 五星  还差 1 分", "目标 SSS+  还差 0.0001%"), rows.map { it.context })
        val updated = input(score(3, 100.5), score(4, 100.0, dx = 31))
        assertEquals(listOf("目标 DX 五星", "已达成 SSS+"), PlayQueueProjection.rows(queue, updated, dxEnabled = true).map { it.context })
    }

    @Test
    fun apOnlyPushUsesTheLiveTableAndNeverPromisesAnUnconfirmedBonus() {
        val track = song()
        val queue = PlayQueue().setting(true, ChartRef(track, 3), PlayIntent.pushGrade("AP"))
        val saved = Json.decodeFromString<PlayQueue>(Json.encodeToString(queue))
        val purple = score(3, 100.5)
        fun hint(record: ProberRecord, projected: List<ProberRecord>, quick: Boolean = false): String? {
            val input = RatingInput(songs = listOf(track), recordsByKey = mapOf("421_3" to record),
                best50 = Best50Summary(projected, emptyList()), hasScores = true, isQuickSync = quick)
            return PlayQueueProjection.rows(saved, input).single().context
        }
        assertEquals("目标 AP  可加 1 分", hint(purple, listOf(purple)))
        assertEquals("目标 AP", hint(purple, emptyList()))
        assertEquals("目标 AP  待完整同步", hint(purple, listOf(purple), quick = true))
        assertEquals("成绩待核对", hint(purple, listOf(score(3, 100.5, type = "DX"))))
        for (badge in listOf("ap", "app")) {
            val earned = score(3, 100.5, fc = badge)
            assertEquals("已达成 AP", hint(earned, listOf(earned), quick = true))
        }
    }

    @Test
    fun savedOrderAndStableIDsSurviveExclusionCompletionAndRemoval() {
        val track = song()
        val red = ChartRef(track, 2)
        val purple = ChartRef(track, 3)
        val waiting = PlayQueue().setting(true, red).setting(true, purple).setting(true, red)
        val played = score(2, 98.5)
        val input = RatingInput(
            songsById = mapOf(421 to track), recordsByKey = mapOf("421_3" to score(3, 100.5, fc = "app"), "421_2" to played),
            scopes = listOf(plate()), best50 = Best50Summary(listOf(played), emptyList()),
            excluded = setOf("421_3", "421_2"), hasScores = true
        )
        val goals = listOf(ChecklistGoal(true, "orange", CheckDisplayMode.FC))
        val rows = PlayQueueProjection.rows(waiting, input, goals)
        assertEquals(listOf(purple, red), rows.map { it.chart })
        assertEquals(listOf("MAS 13.7", "EXP 10.0"), rows.map { it.badge })
        assertEquals(listOf("100.5000%", "98.5000%"), rows.map { it.currentText })
        assertEquals(listOf("已达成 FC", "目标 SS  可加 6 分"), rows.map { it.context })
        assertEquals(rows.last().id, PlayQueueProjection.rows(waiting.setting(false, purple), input, goals).single().id)
        assertTrue(PlayQueueProjection.rows(PlayQueue(), input).isEmpty())
    }

    @Test
    fun onlyTheExactGoalAndPrimaryPlateRangeCanClaimAChart() {
        val track = song()
        val waiting = PlayQueue(listOf(2, 3, 4).map { ChartRef(track, it) })
        val plateGoal = ChecklistGoal(true, "orange", CheckDisplayMode.FC)
        val level = ChecklistGoal(false, "13+", CheckDisplayMode.SSS)
        val other = ChecklistGoal(false, "13", CheckDisplayMode.AP)
        fun input(vararg scopes: PlateCheckScope, quick: Boolean = false) = RatingInput(
            songs = listOf(track), recordsByKey = mapOf(
                "421_2" to score(2, 100.5), "421_3" to score(3, 99.9876, fc = "fc"), "421_4" to score(4, 100.5)
            ), scopes = scopes.toList(), hasScores = true, isQuickSync = quick
        )
        val rows = PlayQueueProjection.rows(waiting, input(plate()), listOf(plateGoal, other, level))
        assertEquals(listOf(null, "目标 SSS", null), rows.map { it.context })
        val plateRows = PlayQueueProjection.rows(waiting, input(plate(white = true)), listOf(plateGoal, other))
        assertEquals(listOf(null, "已达成 FC", "目标 FC"), plateRows.map { it.context })
        val quick = input(plate(white = true), quick = true)
        assertEquals("目标 FC  待完整同步", PlayQueueProjection.rows(waiting, quick, listOf(plateGoal)).last().context)
        assertNull(PlayQueueProjection.rows(waiting, input(plate(), plate()), listOf(plateGoal)).last().context)
    }

    @Test
    fun unavailableReferencesAndLegacyKeysNeverBorrowASongOrScore() {
        val track = song()
        val ref = ChartRef(track, 4)
        val queue = PlayQueue(listOf(ref)).binding(setOf("bad", "421_3"), emptyMap())
        fun input(other: SongData, ready: Boolean = true) = RatingInput(
            songs = listOf(track), songsById = mapOf(other.numericId to other),
            recordsByKey = mapOf("421_4" to score(4, 100.0)), hasScores = true, catalogReady = ready
        )
        for (other in listOf(song(422), song(title = "Replacement"), song(type = "DX"), song(disabled = true), song(count = 4))) {
            val rows = PlayQueueProjection.rows(queue, input(other))
            assertEquals(ref, rows.first().chart)
            assertEquals("Sample", rows.first().title)
            assertEquals("当前区服暂无此谱", rows.first().context)
            assertTrue(rows.all { it.song == null && it.currentText == null })
            assertEquals(listOf("421_3", "bad"), rows.mapNotNull { it.unresolvedKey })
            assertEquals(3, rows.map { it.id }.toSet().size)
        }
        assertEquals("当前区服曲库未就绪", PlayQueueProjection.rows(queue, input(track, ready = false)).first().context)
        val restored = PlayQueueProjection.rows(queue, input(track))
        assertEquals(track.id, restored.first().song?.id)
        assertTrue(restored.drop(1).all { it.chart == null && it.song == null })
        assertEquals("MAS", restored[1].badge)
    }

    @Test
    fun onlyTheExactEditionCanUseCachedScoresAndMissingRequiresFullRecords() {
        val track = song()
        val stale = ChartRef(song(title = "Previous"), 2)
        val current = ChartRef(track, 2)
        val unplayed = ChartRef(track, 1)
        val waiting = PlayQueue(listOf(stale, current, unplayed))
        val played = score(2, 98.5)
        val input = RatingInput(songs = listOf(track), best50 = Best50Summary(listOf(played), emptyList()), hasScores = true)
        val rows = PlayQueueProjection.rows(waiting, input)
        assertEquals(listOf(null, "98.5000%", null), rows.map { it.currentText })
        assertEquals(listOf("当前区服暂无此谱", "目标 SS  可加 6 分", null), rows.map { it.context })
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        fun withRecords(quick: Boolean) = RatingInput(
            songs = listOf(track), recordsByKey = mapOf("421_2" to played), hasScores = true, isQuickSync = quick
        )
        assertEquals("未游玩", PlayQueueProjection.rows(waiting, withRecords(false)).last().currentText)
        assertNull(PlayQueueProjection.rows(waiting, withRecords(true)).last().currentText)
        val ambiguous = RatingInput(songs = listOf(track, song(type = "DX")), hasScores = true)
        assertTrue(PlayQueueProjection.rows(waiting, ambiguous).all { it.song == null })
    }

    @Test
    fun conflictingAndMissingScoresDoNotInventProgress() {
        val track = song()
        val queue = PlayQueue(listOf(3, 2).map { ChartRef(track, it) })
        val red = score(2, 98.5)
        fun input(purple: ProberRecord, best: ProberRecord = red, hasScores: Boolean = true) = RatingInput(
            songs = listOf(track), recordsByKey = mapOf("421_2" to red, "421_3" to purple), scopes = listOf(plate()),
            best50 = Best50Summary(listOf(best), emptyList()), hasScores = hasScores
        )
        val goals = listOf(ChecklistGoal(true, "orange", CheckDisplayMode.FC))
        for (bad in listOf(score(3, 100.0, type = "DX"), score(2, 100.0), score(3, Double.NaN), score(3, 0.0), score(3, 102.0))) {
            val rows = PlayQueueProjection.rows(queue, input(bad), goals)
            assertEquals(track.id, rows.first().song?.id)
            assertNull(rows.first().currentText)
            assertEquals("成绩待核对", rows.first().context)
            assertEquals("目标 SS  可加 6 分", rows.last().context)
        }
        val purple = score(3, 99.9, fc = "fc")
        val conflict = input(purple, best = score(3, 99.9, type = "DX"))
        assertEquals("成绩待核对", PlayQueueProjection.rows(queue, conflict, goals).first().context)
        val guest = PlayQueueProjection.rows(queue, input(purple, hasScores = false), goals)
        assertTrue(guest.all { it.currentText == null && it.context == null && it.song != null })
    }
}
