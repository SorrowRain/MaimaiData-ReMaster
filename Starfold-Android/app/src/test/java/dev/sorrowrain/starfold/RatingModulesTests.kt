package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.services.RatingTileData
import dev.sorrowrain.starfold.services.RatingTileRequest
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.withChecklist
import dev.sorrowrain.starfold.models.withPractice
import dev.sorrowrain.starfold.services.LevelCheckChartItem
import dev.sorrowrain.starfold.services.LevelCheckDSBucket
import dev.sorrowrain.starfold.services.RatingCard
import dev.sorrowrain.starfold.services.RatingDeck
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.activeWidgets
import dev.sorrowrain.starfold.services.RatingModules
import dev.sorrowrain.starfold.services.RecommendPlanStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingModulesTests {
    private fun track(id: Int = 12, type: String = "SD", title: String = "Sample") = SongData(
        basicInfo = SongData.BasicInfo("Test", 158, "", "Test", false, title, ""),
        charts = List(4) { SongData.RawChart("", listOf(100, 20, 10, 4)) },
        ds = listOf(4.0, 7.0, 11.5, 13.0), id = id.toString(),
        level = listOf("4", "7", "11", "13"), title = title, type = type
    )

    @Test
    fun independentPlansAndOneTimeInheritance() {
        var state = RatingModules().inherit(listOf("A", "b"), setOf("12_3"), setOf("12_3", "12_2"))
        assertEquals(setOf("12_2"), state.plan("a").excluded)
        assertEquals(setOf("12_3"), state.plan("b").pinned)
        state = state.updatePlan("A") { it.setting(RecommendPlanStatus.EXCLUDED, "12_3") }
        assertTrue(state.plan("a").pinned.isEmpty())
        assertEquals(setOf("12_3"), state.plan("B").pinned)
        state = state.updatePlan("a") { RatingModules.Plan() }
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
            .inherit(listOf("a", "b", "c"), setOf("12_3"), emptySet())
        assertEquals(RatingModules.Plan(), restored.plan("a"))
        assertEquals(RatingModules.Plan(), restored.plan("c"))
        assertEquals(RatingModules.Plan(), restored.plan(null))
        assertNull(RatingModules.restore("broken"))
    }

    @Test
    fun guestTransferCanResumeOnlyForTheIntendedProfileAfterRestart() {
        val region = MaimaiConstants.ServerRegion.CN
        val guest = RatingModules.scope(null, region)
        val account = RatingModules.scope("A", region)
        val ref = ChartRef(track(), 3)
        val state = RatingModules().update(guest) { it.withWaiting(PlayQueue(listOf(ref))) }
            .prepareGuestQueue("A", region)
        val bytes = Json.encodeToString(state)
        val restored = requireNotNull(RatingModules.restore(bytes))
        assertEquals(listOf(ref), restored.board(guest).waiting.charts)
        val resumed = restored.finishGuestQueue(listOf("a"))
        assertEquals(listOf(ref), resumed.board(account).waiting.charts)
        assertTrue(resumed.board(guest).waiting.isEmpty)
        val removed = resumed.update(account) { it.withWaiting(PlayQueue()) }.finishGuestQueue(listOf("A"))
        assertTrue(removed.board(account).waiting.isEmpty)

        for (profiles in listOf(emptyList(), listOf("B"))) {
            val cancelled = requireNotNull(RatingModules.restore(bytes)).finishGuestQueue(profiles)
                .finishGuestQueue(listOf("A"))
            assertEquals(listOf(ref), cancelled.board(guest).waiting.charts)
            assertTrue(cancelled.board(account).waiting.isEmpty)
        }
        assertEquals(listOf(ref), state.forget("a").finishGuestQueue(listOf("A")).board(guest).waiting.charts)
    }

    @Test
    fun guestQueueTransfersOnFirstBindingOnlyInTheBoundRegion() {
        val guest = RatingModules.scope(null, MaimaiConstants.ServerRegion.CN)
        val guestJP = RatingModules.scope(null, MaimaiConstants.ServerRegion.JP)
        val cn = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val jp = RatingModules.scope("A", MaimaiConstants.ServerRegion.JP)
        val other = RatingModules.scope("B", MaimaiConstants.ServerRegion.CN)
        val red = ChartRef(track(), 2)
        val purple = ChartRef(track(), 3)
        val another = ChartRef(track(13), 3)
        val first = ChartRef(track(14), 3)
        val practice = PracticeQuery("11", 2)
        val state = RatingModules().inherit(emptyList(), setOf("12_3"), setOf("12_2"))
            .update(guest) { it.withPractice(practice).withWaiting(PlayQueue(listOf(another, purple, red), setOf("99_3", "14_3"))) }
            .update(guestJP) { it.withWaiting(PlayQueue(listOf(red))) }
            .update(cn) { it.withWaiting(PlayQueue(listOf(first, purple))) }
            .adoptGuestQueue("A", MaimaiConstants.ServerRegion.CN)
        assertEquals(listOf(first, purple, another, red), state.board(cn).waiting.charts)
        assertEquals(setOf("99_3"), state.board(cn).waiting.unresolved)
        assertTrue(state.board(guest).waiting.isEmpty)
        assertEquals(practice, state.board(guest).practice)
        assertNull(state.board(cn).practice)
        assertEquals(listOf(red), state.board(guestJP).waiting.charts)
        assertTrue(state.board(jp).waiting.isEmpty)
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
            .inherit(listOf("A", "B"), setOf("12_3"), setOf("12_2"))
            .adoptGuestQueue("B", MaimaiConstants.ServerRegion.CN)
        assertEquals(state, restored)
        assertEquals(RatingModules.Plan(), restored.plan("a"))
        assertEquals(RatingModules.Plan(), restored.plan("b"))
        assertTrue(restored.board(other).waiting.isEmpty)
    }

    @Test
    fun legacyGuestBookmarkStaysInItsRegionUntilAdoption() {
        val cn = RatingModules.scope(null, MaimaiConstants.ServerRegion.CN)
        val jp = RatingModules.scope(null, MaimaiConstants.ServerRegion.JP)
        val player = RatingModules.scope("A", MaimaiConstants.ServerRegion.JP)
        val chart = ChartRef(track(), 2)
        var state = RatingModules().update(jp) { RatingBoard(next = chart) }
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(title = "Different edition")))
        assertTrue(state.board(cn).waiting.isEmpty)
        state = state.upgradeQueues(MaimaiConstants.ServerRegion.JP, emptyMap())
        assertNull(state.board(jp).next)
        assertEquals(listOf(chart), state.board(jp).waiting.charts)
        state = state.adoptGuestQueue("A", MaimaiConstants.ServerRegion.JP)
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
        assertEquals(listOf(chart), restored.board(player).waiting.charts)
        assertTrue(restored.board(jp).waiting.isEmpty)
        assertTrue(restored.board(RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)).waiting.isEmpty)
    }

    @Test
    fun intentSurvivesRestartAndDuplicatesButNotRemoval() {
        val ref = ChartRef(track(), 3)
        val other = ChartRef(track(type = "DX"), 3)
        val choices = CheckDisplayMode.entries.map { PlayIntent.goal(it) } + listOf(
            PlayIntent.grade("SSS+"), PlayIntent.dx(5), PlayIntent.pushGrade("SS+"), PlayIntent.practice
        )
        for (intent in choices) {
            val queue = PlayQueue().setting(true, ref, intent).setting(true, other, PlayIntent.dx(4))
                .setting(true, ref, PlayIntent.goal(CheckDisplayMode.AP)).setting(true, ref)
            val board = RatingBoard().withWaiting(queue)
            var saved = Json.decodeFromString<RatingBoard>(Json.encodeToString(board)).waiting
            assertEquals(listOf(other, ref), saved.charts)
            assertEquals(intent, saved.intent(ref))
            assertEquals(PlayIntent.dx(4), saved.intent(other))
            saved = saved.setting(false, ref, PlayIntent.practice)
            assertNull(saved.intent(ref))
            saved = saved.setting(true, ref)
            assertNull(saved.intent(ref))
            saved = saved.setting(false, ref).setting(true, ref, PlayIntent.grade("SSS"))
            assertEquals(PlayIntent.grade("SSS"), saved.intent(ref))
            assertEquals(PlayIntent.dx(4), saved.intent(other))
        }
    }

    @Test
    fun guestMergeAndLegacyBindingOnlyFillMissingIntents() {
        val region = MaimaiConstants.ServerRegion.CN
        val player = RatingModules.scope("A", region)
        val guest = RatingModules.scope(null, region)
        val red = ChartRef(track(), 2)
        val purple = ChartRef(track(), 3)
        val other = ChartRef(track(13), 3)
        val legacy = ChartRef(track(14), 2)
        val account = PlayQueue(listOf(purple)).setting(true, red, PlayIntent.goal(CheckDisplayMode.FC))
        val imported = PlayQueue().setting(true, other, PlayIntent.practice)
            .setting(true, purple, PlayIntent.dx(4)).setting(true, red, PlayIntent.pushGrade("SS"))
        val state = RatingModules().inherit(listOf("a"), setOf("12_3", "14_2"), emptySet())
            .update(player) { it.withWaiting(account) }.update(guest) { it.withWaiting(imported) }
            .prepareGuestQueue("A", region)
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
            .finishGuestQueue(listOf("a")).upgradeQueues(region, mapOf(12 to track(), 14 to track(14)))
        val saved = restored.board(player).waiting
        assertEquals(listOf(red, purple, other, legacy), saved.charts)
        assertEquals(PlayIntent.goal(CheckDisplayMode.FC), saved.intent(red))
        assertEquals(PlayIntent.dx(4), saved.intent(purple))
        assertEquals(PlayIntent.practice, saved.intent(other))
        assertNull(saved.intent(legacy))
        assertTrue(restored.board(guest).waiting.isEmpty)
        assertNull(restored.board(RatingModules.scope("a", MaimaiConstants.ServerRegion.JP)).waiting.intent(purple))
    }

    @Test
    fun badIntentMetadataCannotEraseTheQueueOrAttachToAnotherChart() {
        val red = ChartRef(track(), 2)
        val purple = ChartRef(track(), 3)
        val old = ChartRef(track(title = "Previous"), 3)
        val a = Json.encodeToString(red)
        val b = Json.encodeToString(purple)
        val c = Json.encodeToString(old)
        val scope = RatingModules.scope("a", MaimaiConstants.ServerRegion.CN)
        fun restore(extra: String): PlayQueue {
            val text = """
                {"inherited":true,"plans":{},"boards":{"$scope":{"checklists":[],"stars":[],
                 "playQueue":{"charts":[$a,$b,$a],"unresolved":["14_2"]$extra}}}}
            """
            return requireNotNull(RatingModules.restore(text)).board(scope).waiting
        }
        val original = restore("")
        assertEquals(listOf(red, purple), original.charts)
        assertNull(original.intent(red))
        assertEquals(original, restore(",\"intents\":true"))
        val dirty = restore("""
            ,"intents":[null,42,{"chart":{},"intent":"practice"},{"chart":$a,"intent":"future"},
              {"chart":$b,"intent":"dx:6"},{"chart":$b,"intent":"pushGrade:SSSS"},
              {"chart":$c,"intent":"goal:FC"},{"chart":$a,"intent":"grade:SSS+"},{"chart":$a,"intent":"push"}]
        """)
        assertEquals(original.charts, dirty.charts)
        assertEquals(original.unresolved, dirty.unresolved)
        assertEquals(PlayIntent.grade("SSS+"), dirty.intent(red))
        assertNull(dirty.intent(purple))
        assertNull(dirty.intent(old))
    }

    @Test
    fun queueKeepsExactChartsNewestFirstAndRemovesOnlyTheRequestedColor() {
        val red = ChartRef(track(), 2)
        val purple = ChartRef(track(), 3)
        val other = ChartRef(track(13), 3)
        var queue = PlayQueue()
        for (chart in listOf(red, purple, other, red)) queue = queue.setting(true, chart)
        assertEquals(3, queue.count)
        assertEquals(listOf(other, purple, red), queue.charts)
        queue = queue.setting(false, ChartRef(track(type = "DX"), 3))
            .setting(false, ChartRef(track(title = "Renamed"), 3))
        assertEquals(3, queue.count)
        queue = queue.setting(false, purple).setting(false, purple)
        assertEquals(listOf(other, red), queue.charts)
        queue = queue.setting(true, purple)
        assertEquals(listOf(purple, other, red), queue.charts)
        val board = RatingBoard().withWaiting(queue)
        val restored = Json.decodeFromString<RatingBoard>(Json.encodeToString(board))
        assertEquals(queue, restored.waiting)
        assertEquals(setOf(RatingWidgetKind.NEXT), restored.activeWidgets())
        val cleared = board.withWaiting(PlayQueue())
        assertEquals(RatingBoard(), cleared)
        assertTrue(cleared.activeWidgets().isEmpty())
    }

    @Test
    fun legacyPinsSeedEachRegionOnceAndOnlyResolveAgainstItsOwnCatalog() {
        val cn = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val intl = RatingModules.scope("a", MaimaiConstants.ServerRegion.INTL)
        val jp = RatingModules.scope("A", MaimaiConstants.ServerRegion.JP)
        val other = RatingModules.scope("B", MaimaiConstants.ServerRegion.CN)
        val first = ChartRef(track(13), 2)
        val red = ChartRef(track(), 2)
        val purple = ChartRef(track(), 3)
        val old = """
            {"inherited":true,"plans":{"a":{"pinned":["12_3","12_2","13_2","99_3"],"excluded":["14_3"]}},
             "boards":{"$cn":{"checklists":[],"stars":[],"next":{"songID":"13","type":"SD","index":2,"title":"Sample"}}}}
        """.trimIndent()
        var state = requireNotNull(RatingModules.restore(old))
        assertEquals(listOf(first), state.board(cn).waiting.charts)
        state = state.upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(), 13 to track(13)))
        val migrated = state.board(cn)
        assertNull(migrated.next)
        assertEquals(listOf(first, red, purple), migrated.waiting.charts)
        assertEquals(setOf("99_3"), migrated.waiting.unresolved)
        assertEquals(4, migrated.waiting.count)
        assertTrue(state.plan("A").pinned.isEmpty())
        assertEquals(setOf("14_3"), state.plan("A").excluded)
        assertTrue(state.board(other).waiting.isEmpty)
        for (scope in listOf(intl, jp)) {
            assertEquals(setOf("12_3", "12_2", "13_2", "99_3"), state.board(scope).waiting.unresolved)
            assertTrue(state.board(scope).waiting.charts.isEmpty())
        }
        state = state.update(cn) { it.withWaiting(it.waiting.setting(false, red).removingUnresolved("99_3")) }
        var restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
            .inherit(listOf("A", "B"), setOf("12_2", "99_3"), emptySet())
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(), 13 to track(13), 99 to track(99)))
        assertEquals(listOf(first, purple), restored.board(cn).waiting.charts)
        assertTrue(restored.board(cn).waiting.unresolved.isEmpty())
        val imported = track(title = "Overseas")
        restored = restored.upgradeQueues(MaimaiConstants.ServerRegion.INTL, mapOf(12 to imported, 99 to track(99)))
        assertEquals(listOf(ChartRef(imported, 2), ChartRef(imported, 3), ChartRef(track(99), 3)),
            restored.board(intl).waiting.charts)
        assertEquals(setOf("13_2"), restored.board(intl).waiting.unresolved)
        assertEquals(state.board(jp), restored.board(jp))
        assertEquals(state.board(cn), restored.board(cn))
        assertTrue(restored.board(other).waiting.isEmpty)
    }

    @Test
    fun coldMigrationDoesNotResurrectAnExplicitlyRemovedLegacyBookmark() {
        val cn = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val chart = ChartRef(track(), 3)
        val state = RatingModules().inherit(listOf("A"), setOf("12_3"), emptySet())
            .update(cn) { RatingBoard(next = chart) }
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, emptyMap())
        assertEquals(1, state.board(cn).waiting.count)
        assertEquals(listOf(chart), state.board(cn).waiting.charts)
        val cleared = state.update(cn) { it.withWaiting(it.waiting.setting(false, chart)) }
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(cleared)))
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track()))
        assertTrue(restored.board(cn).waiting.isEmpty)
    }

    @Test
    fun unknownAndDisabledPinsCanRecoverOrBeRemovedWithoutAffectingExclusions() {
        val cn = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val other = RatingModules.scope("B", MaimaiConstants.ServerRegion.CN)
        val disabled = track(13).copy(isDisabled = true)
        var state = RatingModules().inherit(listOf("A", "B"), setOf("12_2", "13_3", "012_2", "12_8"), setOf("12_3"))
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(), 13 to disabled))
        assertEquals(setOf("13_3", "012_2", "12_8"), state.board(cn).waiting.unresolved)
        val excludedChart = ChartRef(track(), 3)
        state = state.update(cn) {
            it.withWaiting(it.waiting.removingUnresolved("012_2").removingUnresolved("12_8").setting(true, excludedChart))
        }
        assertEquals(setOf("12_3"), state.plan("a").excluded)
        val before = state.board(cn).waiting
        state = state.updatePlan("A") { it.setting(RecommendPlanStatus.NONE, "12_3") }
        assertEquals(before, state.board(cn).waiting)
        assertEquals(setOf("12_3"), state.plan("B").excluded)
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
            .upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(), 13 to track(13)))
        val recovered = restored.board(cn).waiting
        assertEquals(listOf(excludedChart, ChartRef(track(), 2), ChartRef(track(13), 3)), recovered.charts)
        assertTrue(recovered.unresolved.isEmpty())
        assertEquals(setOf("012_2", "12_8"), restored.board(other).waiting.unresolved)
        assertFalse(excludedChart in restored.board(other).waiting.charts)
        assertEquals(restored, restored.upgradeQueues(MaimaiConstants.ServerRegion.CN, mapOf(12 to track(), 13 to track(13))))
    }

    @Test
    fun scopeRoundTripDeletionAndGuest() {
        val cn = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val jp = RatingModules.scope("a", MaimaiConstants.ServerRegion.JP)
        val guest = RatingModules.scope(null, MaimaiConstants.ServerRegion.CN)
        val other = RatingModules.scope("aaa", MaimaiConstants.ServerRegion.CN)
        val ref = ChartRef(track(), 3)
        val goal = ChecklistGoal(true, "demo", CheckDisplayMode.FC)
        val state = RatingModules().update(cn) {
            RatingBoard().withChecklist(goal, true).withChecklist(goal, true)
                .withPractice(PracticeQuery("11", 2, batch = 3))
        }.update(guest) { it.withWaiting(PlayQueue(listOf(ref))) }.update(other) { it.withWaiting(PlayQueue(listOf(ref))) }
        var decoded = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
        assertEquals(state, decoded)
        assertEquals(RatingBoard(), decoded.board(jp))
        val board = decoded.board(cn)
        assertEquals(PracticeQuery("11", 2, batch = 3), board.practice)
        assertEquals(listOf(goal), board.checklists)
        assertEquals(mapOf(RatingWidgetKind.PLATE to goal.id), board.selections)
        decoded = decoded.update(jp) { it.withWaiting(PlayQueue(listOf(ref))) }.forget("a")
        assertEquals(RatingBoard(), decoded.board(cn))
        assertEquals(RatingBoard(), decoded.board(jp))
        assertEquals(listOf(ref), decoded.board(other).waiting.charts)
        decoded = decoded.resetProfiles()
        assertEquals(RatingBoard(), decoded.board(other))
        assertEquals(listOf(ref), decoded.board(guest).waiting.charts)
    }

    @Test
    fun goalSelectionsMigrateIndependentlyAndStayInTheirOwnProfile() {
        val plate = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        val otherPlate = ChecklistGoal(true, "舞", CheckDisplayMode.AP)
        val level = ChecklistGoal(false, "12", CheckDisplayMode.SSS)
        val otherLevel = ChecklistGoal(false, "13", CheckDisplayMode.AP)
        val goals = listOf(plate, otherPlate, level, otherLevel)
        val a = RatingModules.scope("A", MaimaiConstants.ServerRegion.CN)
        val b = RatingModules.scope("B", MaimaiConstants.ServerRegion.CN)
        val storedGoals = Json.encodeToString(goals)
        val legacy = """
            {"inherited":false,"plans":{},"boards":{
              "$a":{"checklists":$storedGoals,"stars":[],"selectedID":"${plate.id}","collapsed":true},
              "$b":{"checklists":$storedGoals,"stars":[],"selectedID":"practice"}
            }}
        """.trimIndent()
        var state = requireNotNull(RatingModules.restore(legacy))
        assertEquals(mapOf(RatingWidgetKind.PLATE to plate.id), state.board(a).selections)
        assertTrue(state.board(b).selections.isEmpty())
        state = state.update(a) {
            val selected = it.selecting(level.id)
            assertEquals(plate.id, selected.selections[RatingWidgetKind.PLATE])
            selected.selecting(otherPlate.id).withPractice(PracticeQuery("13", 3)).withWaiting(PlayQueue(listOf(ChartRef(track(), 2))))
                .selecting("practice").selecting("next")
        }.update(b) { it.selecting(plate.id).selecting(otherLevel.id) }
        val encoded = Json.encodeToString(state)
        assertFalse("\"selectedID\"" in encoded)
        val restored = requireNotNull(RatingModules.restore(encoded))
        assertEquals(mapOf(RatingWidgetKind.PLATE to otherPlate.id, RatingWidgetKind.LEVEL to level.id),
            restored.board(a).selections)
        assertEquals(mapOf(RatingWidgetKind.PLATE to plate.id, RatingWidgetKind.LEVEL to otherLevel.id),
            restored.board(b).selections)
        assertTrue(restored.board(RatingModules.scope("A", MaimaiConstants.ServerRegion.JP)).selections.isEmpty())
        val removed = restored.update(a) {
            val retained = it.withChecklist(otherLevel, false)
            assertEquals(level.id, retained.selections[RatingWidgetKind.LEVEL])
            retained.withChecklist(otherPlate, false).withWaiting(PlayQueue()).withPractice(null)
        }
        val afterRemoval = requireNotNull(RatingModules.restore(Json.encodeToString(removed)))
        assertEquals(listOf(plate, level), afterRemoval.board(a).checklists)
        assertEquals(mapOf(RatingWidgetKind.LEVEL to level.id), afterRemoval.board(a).selections)
        assertEquals(state.board(b), afterRemoval.board(b))
    }

    @Test
    fun neverResolveAnotherEditionOrStaleProfile() {
        val ref = ChartRef(track(), 3)
        for (song in listOf(track(10012), track(type = "DX"), track(title = "Renamed"))) {
            assertNull(ref.resolve(RatingInput(songs = listOf(song))))
        }
        assertNull(ref.resolve(RatingInput(songs = listOf(track()), catalogReady = false)))
        val score = ProberRecord(99.0, 13.0, levelIndex = 3, songId = 12, title = "Sample", type = "SD")
        val input = RatingInput(songs = listOf(track()), recordsByKey = mapOf("12_3" to score), hasScores = true)
        assertEquals(99.0, requireNotNull(input.record(track(), 3)).achievements, 0.0)
        assertNull(input.record(track(type = "DX"), 3))
        assertNull(RatingInput(recordsByKey = mapOf("12_3" to score)).record(track(), 3))
        assertNull(ChartRef(track(), 4).resolve(input))
    }

    @Test
    fun preparedSectionsAreReusableOnlyForTheSameSnapshot() {
        val song = track()
        val input = RatingInput(songs = listOf(song), songsById = mapOf(12 to song), hasScores = true)
        val base = RatingDeckQuery("a/cn", 1, RatingBoard(), input)
        val picker = RatingTileRequest(base, listOf(RatingWidgetKind.PRACTICE, RatingWidgetKind.NEAR))
        val wall = RatingTileRequest(base, listOf(RatingWidgetKind.SHOWCASE)).reusing(picker)
        assertTrue(wall.practice && wall.near && wall.showcase)
        assertEquals(wall, RatingTileRequest(base, listOf(RatingWidgetKind.HISTORY)).reusing(wall))
        val changed = listOf(base.copy(scope = "b/cn"), base.copy(scope = "a/jp"), base.copy(revision = 2),
            base.copy(quickSync = true), base.copy(excluded = setOf("12_3")), base.copy(catalogReady = false))
        for (query in changed) {
            val request = RatingTileRequest(query, listOf(RatingWidgetKind.HISTORY)).reusing(wall)
            assertFalse(request.practice || request.near || request.showcase)
        }
        val prepared = RatingTileData.project(picker, input)
        val cursor = PracticeQuery.automatic().nextBatch()
        val next = RatingTileData.project(wall, input, cursor, prepared)
        assertEquals(cursor.batch, next.deck.practice?.query?.batch)
        assertTrue(next.showcase != null)
    }

    @Test
    fun clearingPracticeDraftRestoresSavedPickerAndLineupFromTheSameSnapshot() {
        val songs = (12..17).map { id ->
            val base = track(id, title = "Song $id")
            base.copy(charts = base.charts + base.charts.last(), ds = listOf(4.0, 7.0, 11.5, 12.0, 13.0),
                level = listOf("4", "7", "11", "12", "13"))
        }
        val chart = songs.first().resolvedCharts[2]
        val bucket = LevelCheckDSBucket(chart.ds, listOf(LevelCheckChartItem(songs.first(), chart)))
        val goal = ChecklistGoal(false, "11", CheckDisplayMode.SSS)
        val input = RatingInput(songs = songs, songsById = songs.associateBy { it.numericId },
            levelBuckets = mapOf("11" to listOf(bucket)), hasScores = true)
        val saved = PracticeQuery.automatic()
        val draft = saved.nextBatch()
        val base = RatingDeckQuery("a/cn", 1, RatingBoard(checklists = listOf(goal), practice = saved), input)
        val request = RatingTileRequest(base, listOf(RatingWidgetKind.PRACTICE, RatingWidgetKind.LEVEL))
        val original = RatingTileData.project(request, input)
        val edited = RatingTileData.project(request, input, draft, original)
        val restored = RatingTileData.project(request, input, draft = null, reusing = edited)
        for ((data, expected) in listOf(original to saved, edited to draft, restored to saved)) {
            assertEquals(saved, data.request.base.practice)
            assertEquals(expected, data.practiceQuery)
            assertEquals(expected.filterKey, data.deck.practice?.query?.filterKey)
            assertEquals(expected.batch, data.deck.practice?.query?.batch)
            assertEquals(listOf(0, 0, 0), data.deck.practice?.rows?.map { it.index })
            assertEquals(listOf(2, 0, 0), data.lineup[0].rows.map { it.index })
        }
        assertNotEquals(original.lineup[0].rows.map { it.ref }, edited.lineup[0].rows.map { it.ref })
        assertEquals(original.lineup[0].rows.map { it.ref }, restored.lineup[0].rows.map { it.ref })
    }

    @Test
    fun addingToQueueKeepsTheVisibleHandUntilTheNextBatch() {
        val songs = (12..15).map { track(it, title = "Song $it") }
        val byId = songs.associateBy { it.numericId }
        var input = RatingInput(songs = songs, songsById = byId)
        var board = RatingBoard(practice = PracticeQuery.automatic())
        fun request(): RatingTileRequest {
            val query = RatingDeckQuery("a/cn", 1, board, input)
            return RatingTileRequest(query, listOf(RatingWidgetKind.PRACTICE))
        }
        val original = RatingTileData.project(request(), input)
        val page = requireNotNull(original.deck.practice)
        val baseline = RatingTileData.project(request(), input, page.nextBatch, original)
        val nextRefs = requireNotNull(baseline.deck.practice).rows.map { it.ref }
        val held = page.rows.map { it.ref }.first { it in nextRefs }
        board = board.withWaiting(PlayQueue(listOf(held)))
        input = RatingInput(songs = songs, songsById = byId, queued = setOf(held))
        assertEquals(original.request, request())
        val unchanged = RatingTileData.project(request(), input, reusing = original)
        assertEquals(page.rows.map { it.ref }, unchanged.deck.practice?.rows?.map { it.ref })
        val refreshed = RatingTileData.project(request(), input, page.nextBatch, unchanged)
        val visible = requireNotNull(refreshed.deck.practice).rows.map { it.ref }
        assertEquals(3, visible.size)
        assertFalse(held in visible)
    }

    @Test
    fun deckProjectsOnceForPagingAndRestoresByStableID() {
        val song = track()
        val ref = ChartRef(song, 2)
        var input = RatingInput(songs = listOf(song), songsById = mapOf(12 to song), queued = setOf(ref))
        val level = ChecklistGoal(false, "11", CheckDisplayMode.AP)
        val plate = ChecklistGoal(true, "lost", CheckDisplayMode.SSS)
        var board = RatingBoard(checklists = listOf(level, plate))
            .withWaiting(PlayQueue(listOf(ref))).withPractice(PracticeQuery.automatic())
        fun query() = RatingDeckQuery("a/cn", 7, board, input)
        val initial = query()
        val deck = RatingDeck.project(initial, input)
        assertEquals(listOf(RatingCard.Kind.PLATE, RatingCard.Kind.LEVEL), deck.cards.map { it.kind })
        assertTrue(board.selections.isEmpty())
        assertEquals(setOf(RatingWidgetKind.NEXT, RatingWidgetKind.PLATE, RatingWidgetKind.LEVEL),
            board.activeWidgets())
        assertEquals(board.practice?.filterKey, deck.practice?.query?.filterKey)
        assertFalse(deck.cards.first().complete)
        board = board.selecting(plate.id).selecting(level.id)
        val selections = mapOf(RatingWidgetKind.PLATE to plate.id, RatingWidgetKind.LEVEL to level.id)
        assertEquals(selections, board.selections)
        assertEquals(initial, query())
        board = board.withWaiting(PlayQueue())
        input = RatingInput(songs = listOf(song), songsById = mapOf(12 to song))
        assertTrue(board.waiting.isEmpty)
        assertEquals(initial, query())
        assertEquals(selections, board.selections)
        assertTrue(RatingDeck.project(initial, RatingInput(catalogReady = false)).cards.isEmpty())
    }
}
