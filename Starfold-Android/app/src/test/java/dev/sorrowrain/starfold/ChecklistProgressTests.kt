package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.ChecklistStats
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.trackedChecklist
import dev.sorrowrain.starfold.models.withChecklist
import dev.sorrowrain.starfold.services.ChecklistProgress
import dev.sorrowrain.starfold.services.ChecklistProgress.Filter
import dev.sorrowrain.starfold.services.ChecklistProgress.PlateSelection
import dev.sorrowrain.starfold.services.LevelCheckChartItem
import dev.sorrowrain.starfold.services.LevelCheckDSBucket
import dev.sorrowrain.starfold.services.RatingDeck
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.RatingLineup
import dev.sorrowrain.starfold.services.RatingTile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecklistProgressTests {
    private fun song(id: Int, slots: Int = 5, title: String = "Fixture", genre: String = "Test",
                     masterDS: Double = 14.8, expert: Int = 12) = SongData(
        basicInfo = SongData.BasicInfo("", 120, "A", genre, false, title, ""),
        charts = List(slots) { SongData.RawChart("", listOf(1, 2, 3, 4)) },
        ds = listOf(5.0, 8.0, expert.toDouble(), masterDS, 14.9), id = id.toString(),
        level = listOf("5", "8", expert.toString(), "14+", "14+"),
        title = title, type = "SD"
    )

    private fun score(id: Int, index: Int, value: Double = 100.0, type: String = "SD", badges: Boolean = true,
                      fc: String? = null, fs: String? = null) =
        ProberRecord(achievements = value, ds = 12.0, fc = fc ?: if (badges) "app" else "", fs = fs ?: if (badges) "fsdp" else "",
            levelIndex = index, songId = id, title = "Fixture", type = type)

    private fun plate(id: String, regular: Set<Int> = setOf(1), remaster: Set<Int> = emptySet()) =
        PlateCheckScope(id = id, title = "$id · A", versionAsset = "maimaidx_2026",
            rule = PlateCheckScope.Rule.ExplicitIds(regular, remaster),
            goal = if (id == "覇者") PlateCheckScope.Goal.CLEAR else PlateCheckScope.Goal.STANDARD,
            hasJiangBadge = id != "真")

    @Test
    fun testGoalPickerKeepsFollowOrderAndMovesConflictingModesToHeader() {
        val input = RatingInput(songs = listOf(song(1)), scopes = listOf(plate("橙"), plate("舞")), hasScores = true)
        fun titles(kind: RatingWidgetKind, vararg goals: ChecklistGoal): List<String> {
            val query = RatingDeckQuery("fixture/cn", 1, RatingBoard(checklists = goals.toList()), input)
            val cards = RatingDeck.project(query, input, includePractice = false).cards
            val header = RatingTile(kind, cards).goalHeader
            assertEquals(kind == RatingWidgetKind.LEVEL && goals.distinctBy { it.key }.size < goals.size, header.includesMode)
            return header.titles
        }
        val first = ChecklistGoal(false, "13", CheckDisplayMode.SSS)
        val other = ChecklistGoal(false, "13+", CheckDisplayMode.FC)
        val sameLevel = ChecklistGoal(false, "13", CheckDisplayMode.AP)
        assertEquals(listOf("LV 13", "LV 13+"), titles(RatingWidgetKind.LEVEL, first, other))
        assertEquals(listOf("LV 13 SSS", "LV 13+ FC", "LV 13 AP"), titles(RatingWidgetKind.LEVEL, first, other, sameLevel))
        assertEquals(listOf("舞極", "橙極"), titles(RatingWidgetKind.PLATE, ChecklistGoal(true, "舞", CheckDisplayMode.FC),
            ChecklistGoal(true, "橙", CheckDisplayMode.FC)))
    }

    @Test
    fun testDirectLevelSelectionRequiresAnExactDisplayLevelAndKeepsBothSlots() {
        MaimaiConstants.allLevels.drop(1).forEachIndexed { index, level ->
            assertEquals(index, ChecklistGoal(false, level, CheckDisplayMode.AP).levelIndex)
        }
        for (key in listOf("ALL", "", "13.7", "13 +", "16")) {
            assertNull(ChecklistGoal(false, key, CheckDisplayMode.FC).levelIndex)
        }
        assertNull(ChecklistGoal(false, "13+", CheckDisplayMode.CLEAR).levelIndex)
        assertNull(ChecklistGoal(true, "13+", CheckDisplayMode.FC).levelIndex)
        val fixture = song(1)
        val buckets = listOf(4, 3).map { index ->
            val chart = fixture.resolvedCharts[index]
            LevelCheckDSBucket(chart.ds, listOf(LevelCheckChartItem(fixture, chart)))
        }
        val input = RatingInput(songs = listOf(fixture), recordsByKey = mapOf("1_3" to score(1, 3)),
            previousRecords = emptyMap(), levelBuckets = mapOf("14+" to buckets), hasScores = true)
        val goal = ChecklistGoal(false, "14+", CheckDisplayMode.AP)
        val table = ChecklistProgress.table(goal, input)
        assertEquals(2, table.stats.totalCount)
        assertEquals(1, table.stats.count(CheckDisplayMode.AP))
        assertEquals(listOf(4), table.groups(Filter.REMAINING).flatMap { it.items }.map { it.index })
        assertEquals(listOf(3), table.groups(Filter.RECENT).flatMap { it.items }.map { it.index })
        assertEquals(Filter.RECENT, table.tableFilter(Filter.RECENT))
        assertEquals(ChecklistProgress.project(goal, input).total, table.stats.totalCount)
    }

    @Test
    fun testDirectPlateUsesTheCardDenominatorAndLocalRangeChanges() {
        val scope = plate("橙", regular = setOf(1, 2), remaster = setOf(1, 3))
        val input = RatingInput(
            songs = listOf(song(1), song(2)),
            recordsByKey = mapOf("1_3" to score(1, 3, 99.0, fc = "fc", fs = "fs"),
                "1_4" to score(1, 4, 100.0, badges = false), "2_3" to score(2, 3)),
            previousRecords = mapOf("1_3" to score(1, 3, 99.0, badges = false), "2_3" to score(2, 3)),
            scopes = listOf(scope), hasScores = true
        )
        val cache = ChecklistProgress.PlateCharts(scope, input.songs, allDifficulties = true)
        val goal = ChecklistGoal(true, scope.id, CheckDisplayMode.FC)
        val card = ChecklistProgress.project(goal, input)
        val table = ChecklistProgress.table(goal, input, cache)
        assertEquals("橙極", goal.shortTitle(scope))
        val query = RatingDeckQuery("fixture/cn", 1, RatingBoard(checklists = listOf(goal)), input)
        val lineup = RatingLineup.make(RatingDeck.project(query, input), input)
        assertEquals(CheckDisplayMode.FC, lineup[0].rows.first().goalMode)
        assertEquals("目标 FC", lineup[0].rows.first().goalCue)
        assertEquals(card.total, table.stats.totalCount)
        assertEquals(4, table.stats.totalCount)
        assertEquals(card.completed, table.stats.count(CheckDisplayMode.FC))
        assertEquals(2, table.stats.count(CheckDisplayMode.SSS))
        assertEquals(1, table.stats.count(CheckDisplayMode.AP))
        assertEquals(1, table.stats.count(CheckDisplayMode.FSD))
        assertEquals(1, table.unknown)
        assertEquals(listOf("1_4"), table.groups(Filter.REMAINING).flatMap { it.items }.map { it.id })
        assertEquals(listOf("1_3"), table.groups(Filter.RECENT).flatMap { it.items }.map { it.id })
        val sss = goal.copy(mode = CheckDisplayMode.SSS)
        assertEquals("橙将", sss.shortTitle(scope))
        val switched = ChecklistProgress.table(sss, input, cache)
        assertEquals(listOf("1_3"), switched.remainingGroups.flatMap { it.items }.map { it.id })
        assertEquals(table.stats, switched.stats)
        val purple = ChecklistProgress.table(goal, input, cache, PlateSelection.MASTER)
        assertEquals(2, purple.total)
        assertTrue(purple.isComplete)
        val white = ChecklistProgress.table(goal, input, cache, PlateSelection.REMASTER)
        assertEquals(2, white.total)
        assertEquals(1, white.unknown)
        assertEquals(Filter.REMAINING, white.tableFilter(Filter.RECENT))
        val full = ChecklistProgress.table(goal, input, cache, PlateSelection.ALL)
        assertEquals(10, full.total)
        assertEquals(ChecklistProgress.project(goal, input, allDifficulties = true).total, full.total)
        val tool = ChecklistProgress.table(goal, input, cache, PlateSelection.REMASTER, tool = true)
        assertEquals(1, tool.total)
        assertEquals(card.total, ChecklistProgress.table(goal, input, cache).total)
    }

    @Test
    fun testProgressTableNeverInfersCompletionOrRecentBadgesFromMissingData() {
        val scope = plate("舞", remaster = setOf(1))
        val goal = ChecklistGoal(true, scope.id, CheckDisplayMode.FC)
        fun input(hasScores: Boolean, scopes: List<PlateCheckScope> = listOf(scope)) = RatingInput(
            songs = listOf(song(1)), recordsByKey = mapOf("1_3" to score(1, 3), "1_4" to score(1, 4, type = "DX")),
            previousRecords = emptyMap(), scopes = scopes, hasScores = hasScores, isQuickSync = true)
        val cache = ChecklistProgress.PlateCharts(scope, listOf(song(1)), allDifficulties = true)
        val quick = ChecklistProgress.table(goal, input(true), cache)
        assertEquals(1, quick.stats.count(CheckDisplayMode.FC))
        assertEquals(1, quick.unknown)
        assertEquals(0, quick.remaining)
        assertFalse(quick.isComplete)
        assertEquals(0, quick.newlyCompleted)
        val empty = ChecklistProgress.table(goal, input(false), cache)
        assertEquals(0, empty.stats.count(CheckDisplayMode.FC))
        assertEquals(Filter.ALL, empty.tableFilter(Filter.REMAINING))
        assertEquals(2, empty.groups.flatMap { it.items }.size)
        assertNotNull(ChecklistProgress.table(goal, input(false, emptyList()), cache).unavailable)
    }

    @Test
    fun testStatsUseTheSameThresholdsAndBadgesAsIndividualCharts() {
        val records = listOf(
            score(1, 3, 79.9999, badges = false),
            score(2, 3, 80.0, fc = "fc", fs = "fs"),
            score(3, 3, 99.9999, fc = "fcp", fs = "fsp"),
            score(4, 3, 100.0, fc = "ap", fs = "fsd"),
            score(5, 3, 100.5, fc = "app", fs = "fsdp"),
            score(6, 3, 0.0, fc = "other", fs = "sync")
        )
        val stats = ChecklistStats(records = records, totalCount = 8)
        assertEquals(8, stats.totalCount)
        assertEquals(listOf(2, 5, 2, 2, 4), CheckDisplayMode.entries.map { stats.count(it) })
        for (mode in CheckDisplayMode.entries) {
            assertFalse(mode.isCompleted(null))
            assertEquals(records.count { mode.isCompleted(it) }, stats.count(mode))
        }
    }

    @Test
    fun testLargeGoalRanksTheWholePoolAndKeepsAllThreeFiltersIndependent() {
        val songs = (1..1024).reversed().map { song(it, masterDS = if (it == 9) 0.0 else 14.8) }
        val input = RatingInput(
            songs = songs, recordsByKey = mapOf(
                "1_3" to score(1, 3), "2_3" to score(2, 3), "3_3" to score(3, 3, type = "DX"),
                "4_3" to score(4, 3, 99.9999), "5_3" to score(5, 3, 99.5), "6_3" to score(6, 3, 99.5),
                "7_3" to score(7, 3, 98.0)
            ),
            previousRecords = mapOf("1_3" to score(1, 3, 99.0), "2_3" to score(2, 3)),
            scopes = listOf(plate("舞", regular = (1..1025).toSet())),
            excluded = setOf("4_3"), hasScores = true
        )
        val goal = ChecklistGoal(true, "舞", CheckDisplayMode.SSS)
        val progress = ChecklistProgress.project(goal, input)
        assertEquals(listOf("只看剩余", "全部", "新达成"), ChecklistProgress.Filter.entries.map { it.title })
        assertEquals(1025, progress.total)
        assertEquals(2, progress.unknown)
        assertEquals(1, progress.missingCharts)
        assertEquals(2, progress.completed)
        assertEquals(1024, progress.groups(ChecklistProgress.Filter.ALL).sumOf { it.items.size })
        assertEquals(listOf("1_3"), progress.groups(ChecklistProgress.Filter.RECENT).flatMap { it.items }.map { it.id })
        val pending = progress.groups(ChecklistProgress.Filter.REMAINING).flatMap { it.items }
        assertEquals(1021, pending.size)
        assertEquals(progress.remaining, pending.size)
        assertTrue(pending.any { it.id == "4_3" })
        assertTrue(pending.any { it.id == "9_3" })
        val picks = progress.arcadePicks
        assertEquals(1019, picks.size)
        assertEquals((5..1024).filter { it != 9 }.map { it.toString() }, picks.map { it.songID })
        assertEquals(picks.first(), progress.suggestion)
        val charts = ChecklistProgress.PlateCharts(input.scopes.first(), songs, allDifficulties = true)
        val table = ChecklistProgress.table(goal, input, charts)
        assertTrue(table.arcadePicks.isEmpty())
        assertNull(table.suggestion)
        assertEquals(progress.stats, table.stats)
        assertEquals(progress.remaining, table.remaining)
        assertEquals(progress.unknown, table.unknown)
    }

    @Test
    fun testExplicitLevel13KeepsRedChartsBeyondTheFirstTwelveQueuedPicks() {
        val songs = (1..30).map { song(it, title = "Track $it", expert = 13) }
        val rows = songs.asReversed().map { LevelCheckChartItem(it, it.resolvedCharts[2]) }
        val bucket = LevelCheckDSBucket(13.0, rows)
        val goal = ChecklistGoal(false, "13", CheckDisplayMode.SSS)
        val all = songs.map { ChartRef(it, 2) }
        val queued = all.take(12).toSet()
        val board = RatingBoard(checklists = listOf(goal)).withWaiting(PlayQueue(all.take(12)))
        val input = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId },
            levelBuckets = mapOf("13" to listOf(bucket)), hasScores = true, queued = queued
        )
        val query = RatingDeckQuery("fixture/cn", 1, board, input)
        val deck = RatingDeck.project(query, input)
        val card = deck.cards.single()
        assertEquals(all, card.picks)
        assertEquals(30, card.check?.total)
        assertEquals(0, card.check?.completed)
        val summary = RatingDeck.project(query, input, includePractice = false).cards.single()
        assertTrue(summary.picks.isEmpty())
        assertEquals(all.first().songID, summary.preview?.song?.id)
        assertEquals(2, summary.preview?.index)

        val lineup = RatingLineup.make(deck, input)
        assertTrue(lineup.canReroll)
        var cursor = 0
        val seen = mutableListOf<ChartRef>()
        repeat(6) {
            val hand = lineup[cursor]
            assertEquals(3, hand.rows.size)
            assertTrue(hand.rows.all { it.index == 2 && it.level == "13" && it.goalMode != null })
            seen += hand.rows.map { it.ref }
            cursor = hand.next
        }
        assertEquals(all.drop(12), seen)
        val restored = lineup.skipping(emptySet())
        assertEquals(all.take(3), restored[0].rows.map { it.ref })
        val advanced = restored.skipping(queued)
        assertEquals(all.subList(12, 15), advanced[restored[0].next].rows.map { it.ref })
        assertEquals(all.take(3), restored[0].rows.map { it.ref })
        val empty = advanced.skipping(all.toSet())
        assertTrue(empty[0].rows.isEmpty())
        assertEquals(listOf(all.first()), empty.skipping(all.drop(1).toSet())[0].rows.map { it.ref })
    }

    @Test
    fun testMissingConstantsCanEarnCreditButInvalidChartsStayUnknown() {
        val goal = ChecklistGoal(true, "舞", CheckDisplayMode.SSS)
        val input = RatingInput(
            songs = listOf(song(1, masterDS = 0.0), song(2, masterDS = 0.0), song(3).copy(type = "?")),
            recordsByKey = mapOf("1_3" to score(1, 3)), previousRecords = emptyMap(),
            scopes = listOf(plate("舞", regular = setOf(1, 2, 3))), hasScores = true
        )
        val progress = ChecklistProgress.project(goal, input)
        assertEquals(3, progress.total)
        assertEquals(1, progress.completed)
        assertEquals(1, progress.unknown)
        assertEquals(listOf("1_3"), progress.groups(ChecklistProgress.Filter.RECENT).flatMap { it.items }.map { it.id })
        assertEquals(listOf("2_3"), progress.groups(ChecklistProgress.Filter.REMAINING).flatMap { it.items }.map { it.id })
        assertTrue(progress.arcadePicks.isEmpty())
        assertNull(progress.suggestion)
    }

    @Test
    fun testGoalMessagesRespectHiddenWidgetsAndHiddenMembers() {
        val goal = ChecklistGoal(true, "舞", CheckDisplayMode.SSS)
        val scope = plate("舞", remaster = setOf(1))
        val level = ChecklistGoal(false, "14+", CheckDisplayMode.AP)
        val shown = "已将「舞将」设为目标，可在 Rating 页查看进度"
        val hidden = "已将「舞将」设为目标，可在 Rating 页编辑布局以显示进度"
        val standard = RatingWidgetLayout.standard
        assertEquals(shown, goal.changeMessage(scope, true, standard))
        assertEquals("已移除目标「舞将」", goal.changeMessage(scope, false, standard))
        assertEquals(hidden, goal.changeMessage(scope, true, standard.togglingMember(goal.id)))
        val layout = standard.hiding(RatingWidgetKind.PLATE)
        assertEquals(hidden, goal.changeMessage(scope, true, layout))
        assertEquals("已将「等级 14+ · AP」设为目标，可在 Rating 页查看进度", level.changeMessage(null, true, layout))
    }

    @Test
    fun testPlateKeepsMissingIDsAndWhiteSlotsWithoutCountingDisabledSongs() {
        val scope = plate("舞", regular = setOf(1, 2, 3, 4), remaster = setOf(1, 2))
        val retired = song(4).copy(isDisabled = true)
        val records = buildMap {
            for (id in 1..2) {
                for (index in 0..4) put("${id}_$index", score(id, index))
            }
        }
        val goal = ChecklistGoal(true, "舞", CheckDisplayMode.FC)
        val input = RatingInput(songs = listOf(song(1), song(2, slots = 4), retired), recordsByKey = records,
            scopes = listOf(scope), hasScores = true)
        val progress = ChecklistProgress.project(goal, input)
        assertEquals("舞極 · 紫白谱", progress.title)
        assertEquals(5, progress.total)
        assertEquals(3, progress.completed)
        assertEquals(2, progress.missingCharts)
        assertEquals(2, progress.unknown)
        val full = ChecklistProgress.project(goal, input, allDifficulties = true)
        assertEquals(14, full.total)
        assertEquals(9, full.completed)
        assertEquals(5, full.missingCharts)
        assertEquals(0, progress.remaining)
        assertEquals("待确认 2 张", progress.statusText)
        assertFalse(progress.isComplete)
        assertNull(progress.suggestion)
        assertTrue(progress.remainingGroups.isEmpty())
    }

    @Test
    fun testMissingOfficialWhiteChartsStayUnknownAndFullAuditIsTemporary() {
        val goal = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        fun input(white: Set<Int> = emptySet(), clearedWhite: Boolean = false, songs: List<SongData> = listOf(song(1))) = RatingInput(
            songs = songs, recordsByKey = buildMap {
                put("1_3", score(1, 3))
                put("1_0", score(1, 0))
                if (clearedWhite) put("1_4", score(1, 4))
            },
            previousRecords = mapOf("1_3" to score(1, 3)), scopes = listOf(plate("橙", remaster = white)), hasScores = true
        )
        val purple = ChecklistProgress.project(goal, input())
        assertEquals("橙極 · 紫谱", purple.title)
        assertEquals(1, purple.total)
        assertEquals("紫谱已清", purple.statusText)
        assertEquals(0, purple.newlyCompleted)
        assertNull(purple.suggestion)
        assertEquals(listOf(3), purple.groups.flatMap { it.items }.map { it.index })

        val audit = ChecklistProgress.project(goal, input(), allDifficulties = true)
        assertEquals(4, audit.total)
        assertEquals(2, audit.remaining)
        assertEquals(1, audit.newlyCompleted)
        assertEquals(1, audit.suggestion?.index)
        assertEquals(1, ChecklistProgress.project(goal, input()).total)

        val noMatch = input(setOf(2))
        val missing = ChecklistProgress.project(goal, noMatch)
        assertEquals("紫白谱", missing.rangeLabel)
        assertEquals(2, missing.total)
        assertEquals(1, missing.unknown)
        assertFalse(missing.isComplete)
        assertEquals(1, ChecklistProgress.project(goal, noMatch, allDifficulties = true).missingCharts)
        val retired = song(2).copy(isDisabled = true)
        val retiredWhite = ChecklistProgress.project(goal, input(setOf(2), songs = listOf(song(1), retired)))
        assertEquals("紫谱", retiredWhite.rangeLabel)
        assertEquals("紫谱已清", retiredWhite.statusText)
        assertEquals(0, retiredWhite.unknown)

        val missingSlot = ChecklistProgress.project(goal, input(setOf(1), songs = listOf(song(1, slots = 4))))
        assertEquals("橙極 · 紫白谱", missingSlot.title)
        assertEquals(1, missingSlot.unknown)
        assertFalse(missingSlot.isComplete)

        val both = ChecklistProgress.project(goal, input(setOf(1), clearedWhite = true))
        assertEquals(2, both.total)
        assertEquals("紫白已清", both.statusText)
        assertEquals(listOf(4), both.recentGroups.flatMap { it.items }.map { it.index })
        assertNull(both.suggestion)
    }

    @Test
    fun testLevelCountsTwoSlotsOnOneSongAndSuggestsTheRemainingChart() {
        val fixture = song(1)
        val buckets = listOf(4, 3).map { index ->
            val chart = fixture.resolvedCharts[index]
            LevelCheckDSBucket(chart.ds, listOf(LevelCheckChartItem(fixture, chart)))
        }
        val goal = ChecklistGoal(false, "14+", CheckDisplayMode.SSS)
        fun project(scores: Map<String, ProberRecord>) = ChecklistProgress.project(
            goal, RatingInput(songs = listOf(fixture), recordsByKey = scores,
                previousRecords = mapOf("1_3" to score(1, 3, 99.9999)), levelBuckets = mapOf("14+" to buckets),
                hasScores = true, isQuickSync = true)
        )
        val result = project(mapOf("1_3" to score(1, 3)))
        assertEquals("14+ · SSS", result.title)
        assertEquals(2, result.total)
        assertEquals(1, result.completed)
        assertEquals(1, result.remaining)
        assertEquals(ChartRef(fixture, 4), result.suggestion)
        assertEquals(4, result.remainingGroups.first().items.first().index)
        assertEquals(1, result.newlyCompleted)
        assertEquals(3, result.recentGroups.first().items.first().index)
        val conflict = project(mapOf("1_3" to score(1, 3), "1_4" to score(1, 4, type = "DX")))
        assertEquals(1, conflict.unknown)
        assertEquals(0, conflict.remaining)
        assertNull(conflict.suggestion)
        assertFalse(conflict.isComplete)
    }

    @Test
    fun testTrueHasNoJiangAndHasyaIncludesRemasterAtEightyPercent() {
        val trueGoal = ChecklistGoal(true, "真", CheckDisplayMode.SSS)
        val clear = ChecklistGoal(true, "覇者", CheckDisplayMode.CLEAR)
        val scope = plate("覇者", remaster = setOf(1))
        fun input(white: Double) = RatingInput(songs = listOf(song(1)),
            recordsByKey = (0..4).associate { "1_$it" to score(1, it, if (it == 4) white else 80.0) },
            scopes = listOf(plate("真"), scope), hasScores = true)
        assertNotNull(ChecklistProgress.project(trueGoal, input(80.0)).unavailable)
        assertFalse(ChecklistGoal(true, "覇者", CheckDisplayMode.FC).supports(scope))
        val result = ChecklistProgress.project(clear, input(79.9999))
        assertEquals(1, result.completed)
        assertEquals(2, result.total)
        assertEquals(4, result.suggestion?.index)
        assertTrue(ChecklistProgress.project(clear, input(80.0)).isComplete)
    }

    @Test
    fun testQuickSyncRetainsBadgesButOnlyVerifiedFullSyncConfirmsNewOnes() {
        for (mode in listOf(CheckDisplayMode.FC, CheckDisplayMode.AP, CheckDisplayMode.FSD)) {
            val goal = ChecklistGoal(true, "橙", mode)
            val scores = mapOf("1_3" to score(1, 3))
            val before = mapOf("1_3" to score(1, 3, badges = false))
            fun project(previous: Map<String, ProberRecord>?, quick: Boolean = false) = ChecklistProgress.project(
                goal, RatingInput(songs = listOf(song(1), song(2)), recordsByKey = scores, previousRecords = previous,
                    scopes = listOf(plate("橙", regular = setOf(1, 2))), hasScores = true, isQuickSync = quick)
            )
            val quick = project(before, true)
            assertEquals(1, quick.completed)
            assertEquals(1, quick.remaining)
            assertEquals(0, quick.newlyCompleted)
            assertTrue(quick.needsBadgeSync)
            assertEquals(1, project(before).newlyCompleted)
            assertEquals(0, project(scores).newlyCompleted)
            assertEquals(0, project(mapOf("1_3" to score(1, 3, type = "DX", badges = false))).newlyCompleted)
            assertEquals(0, project(null).newlyCompleted)
        }
    }

    @Test
    fun testOverseasExclusionsAndOfflineWhiteChartsUseScopeRules() {
        val scope = PlateCheckScope(
            id = "舞", title = "舞 · Test", versionAsset = "test",
            rule = PlateCheckScope.Rule.Versions(includedVersions = setOf("A"), excludedIds = setOf(853),
                excludedStandardTitles = setOf("Skip"), sdRemasterIds = setOf(1), sdRemasterFallbackTitles = setOf("Fixture"))
        )
        val songs = listOf(song(1), song(2), song(-1), song(853), song(3, title = "Skip"), song(4, genre = MaimaiConstants.GENRE_UTAGE))
        for (region in listOf(MaimaiConstants.ServerRegion.INTL, MaimaiConstants.ServerRegion.JP)) {
            val result = ChecklistProgress.project(
                ChecklistGoal(true, "舞", CheckDisplayMode.SSS),
                RatingInput(songs = songs, recordsByKey = mapOf("1_3" to score(1, 3)), region = region,
                    scopes = listOf(scope), hasScores = true)
            )
            assertEquals(5, result.total)
            assertEquals(1, result.completed)
            assertEquals(2, result.unknown)
            assertEquals(2, result.remaining)
            assertEquals(ChartRef(songs[1], 3), result.suggestion)
            val noWhite = ChecklistProgress.project(
                ChecklistGoal(true, "舞", CheckDisplayMode.SSS),
                RatingInput(songs = listOf(song(2)), recordsByKey = mapOf("2_3" to score(2, 3)), region = region,
                    scopes = listOf(scope), hasScores = true)
            )
            assertEquals("紫谱已清", noWhite.statusText)
        }
    }

    @Test
    fun testNoScoresShowsAllInScopeWithoutFiltersOrSuggestion() {
        val goal = ChecklistGoal(true, "舞", CheckDisplayMode.AP)
        val result = ChecklistProgress.project(
            goal, RatingInput(songs = listOf(song(1)), scopes = listOf(plate("舞", remaster = setOf(1))), hasScores = false)
        )
        assertFalse(result.canFilter)
        assertTrue(result.arcadePicks.isEmpty())
        assertTrue(result.groups(ChecklistProgress.Filter.RECENT).isEmpty())
        assertEquals(listOf(4, 3), result.groups.flatMap { it.items }.map { it.index })
        assertEquals("同步成绩后可确认进度", result.unavailable)
        assertEquals(2, result.unknown)
        assertFalse(result.isComplete)
        assertNull(result.suggestion)
    }

    @Test
    fun testSuggestionsRespectScoreAndExclusionsWithoutChangingRemainingRows() {
        val goal = ChecklistGoal(true, "橙", CheckDisplayMode.SSS)
        val songs = listOf(song(1, masterDS = 14.7), song(2), song(3, masterDS = 14.9), song(4, masterDS = 0.0), song(5))
        fun project(excluded: Set<String>) = ChecklistProgress.project(
            goal, RatingInput(songs = songs,
                recordsByKey = mapOf("1_3" to score(1, 3, 99.95), "2_3" to score(2, 3, 99.99), "5_3" to score(5, 3)),
                scopes = listOf(plate("橙", regular = setOf(1, 2, 3, 4, 5))), excluded = excluded, hasScores = true)
        )
        val near = project(emptySet())
        assertEquals(listOf("2", "1", "3"), near.arcadePicks.map { it.songID })
        assertEquals("2", near.suggestion?.songID)
        val next = project(setOf("2_3"))
        assertEquals("1", next.suggestion?.songID)
        val excluded = project(setOf("3_3", "1_3", "2_3"))
        assertNull(excluded.suggestion)
        assertEquals(5, excluded.total)
        assertEquals(4, excluded.remaining)
        assertEquals(near.remainingGroups.flatMap { it.items }.map { it.id },
            excluded.remainingGroups.flatMap { it.items }.map { it.id })
    }

    @Test
    fun testSuggestionsUsePriorBadgesThenConstantAndStableSongID() {
        val songs = listOf(song(3, masterDS = 14.7), song(2), song(1), song(4, masterDS = 14.9))
        val records = mapOf("1_3" to score(1, 3, 78.0, badges = false), "2_3" to score(2, 3, 78.0, badges = false),
            "4_3" to score(4, 3, 79.99, badges = false))
        fun pick(mode: CheckDisplayMode, scores: Map<String, ProberRecord>): ChecklistProgress {
            val name = if (mode == CheckDisplayMode.CLEAR) "覇者" else "舞"
            return ChecklistProgress.project(
                ChecklistGoal(true, name, mode),
                RatingInput(songs = songs, recordsByKey = scores, scopes = listOf(plate(name, regular = setOf(1, 2, 3, 4))),
                    hasScores = true)
            )
        }
        assertEquals("4", pick(CheckDisplayMode.CLEAR, records).suggestion?.songID)
        assertEquals("1", pick(CheckDisplayMode.FC, records).suggestion?.songID)
        val badges = records + mapOf(
            "1_3" to score(1, 3, badges = false, fc = "fc", fs = "fsp"),
            "4_3" to score(4, 3, badges = false, fc = "fcp", fs = "fs")
        )
        assertEquals(listOf("4", "1", "2", "3"), pick(CheckDisplayMode.AP, badges).arcadePicks.map { it.songID })
        assertEquals(listOf("1", "4", "2", "3"), pick(CheckDisplayMode.FSD, badges).arcadePicks.map { it.songID })
        assertEquals("3", pick(CheckDisplayMode.FC, emptyMap()).suggestion?.songID)
    }

    @Test
    fun testMissingCatalogScoresAndRulesCannotComplete() {
        val goal = ChecklistGoal(true, "橙", CheckDisplayMode.AP)
        for (input in listOf(
            RatingInput(songs = listOf(song(1)), scopes = listOf(plate("真")), hasScores = true),
            RatingInput(songs = listOf(song(1)), scopes = listOf(plate("橙")), hasScores = true, catalogReady = false),
            RatingInput(songs = listOf(song(1)), scopes = listOf(plate("橙", regular = emptySet())), hasScores = true),
            RatingInput(songs = listOf(song(1)), scopes = listOf(plate("橙")), hasScores = false)
        )) {
            val result = ChecklistProgress.project(goal, input)
            assertFalse(result.isComplete)
            assertNotNull(result.unavailable)
            assertEquals(result.total, result.unknown)
            assertNull(result.suggestion)
        }
    }

    @Test
    fun testPreviewNeedsUniqueOfficialReplacementAndRemovalPreservesOtherGoals() {
        val preview = ChecklistGoal(true, "current_舞萌DX 2026", CheckDisplayMode.FC)
        val official = ChecklistGoal(true, "彩", CheckDisplayMode.FC)
        val level = ChecklistGoal(false, "14+", CheckDisplayMode.AP)
        val scopes = listOf(plate("彩"))
        assertEquals("彩", preview.resolve(scopes, MaimaiConstants.ServerRegion.CN)?.id)
        assertNull(preview.resolve(scopes, MaimaiConstants.ServerRegion.INTL))
        assertNull(preview.resolve(scopes + plate("鏡"), MaimaiConstants.ServerRegion.CN))
        assertEquals(preview.key, preview.resolve(scopes + plate(preview.key), MaimaiConstants.ServerRegion.CN)?.id)
        assertNull(official.resolve(listOf(plate("真")), MaimaiConstants.ServerRegion.CN))
        val invalid = ChecklistGoal(true, "current_maimai", CheckDisplayMode.FC)
        val classic = plate("真").copy(versionAsset = "maimai")
        assertNull(invalid.resolve(listOf(classic), MaimaiConstants.ServerRegion.CN))
        val board = RatingBoard().withChecklist(level, tracked = true)
            .withChecklist(preview, tracked = true).withChecklist(preview, tracked = true)
        assertEquals(listOf(level, preview), board.checklists)
        assertEquals(mapOf(RatingWidgetKind.PLATE to preview.id, RatingWidgetKind.LEVEL to level.id), board.selections)
        val saved = requireNotNull(board.trackedChecklist(official, scopes, MaimaiConstants.ServerRegion.CN))
        assertEquals(preview, saved)
        assertEquals(saved, Json.decodeFromString<ChecklistGoal>(Json.encodeToString(saved)))
        val removed = board.withChecklist(saved, tracked = false)
        assertEquals(mapOf(RatingWidgetKind.LEVEL to level.id), removed.selections)
        assertEquals(listOf(level), removed.checklists)
    }
}
