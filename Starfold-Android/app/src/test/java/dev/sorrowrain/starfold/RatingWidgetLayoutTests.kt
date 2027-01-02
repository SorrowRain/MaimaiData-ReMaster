package dev.sorrowrain.starfold

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sorrowrain.starfold.views.RatingPageEditor
import dev.sorrowrain.starfold.models.RatingCardHold
import dev.sorrowrain.starfold.models.RatingDropSlots
import dev.sorrowrain.starfold.models.RatingDropTarget
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingLayoutContext
import dev.sorrowrain.starfold.models.RatingLayoutDraft
import dev.sorrowrain.starfold.models.RatingToolAccess
import dev.sorrowrain.starfold.models.RatingWidgetGroups
import dev.sorrowrain.starfold.models.RatingWidgetMember
import dev.sorrowrain.starfold.models.RatingWidgetRow
import dev.sorrowrain.starfold.services.RatingCard
import dev.sorrowrain.starfold.services.RatingDeck
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.activeWidgets
import dev.sorrowrain.starfold.services.widgetGroups
import dev.sorrowrain.starfold.models.RatingShortcut as Tool
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetKind.*
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.models.withChecklist
import dev.sorrowrain.starfold.services.RatingModules
import dev.sorrowrain.starfold.services.RatingTile
import dev.sorrowrain.starfold.services.RatingTileRequest
import dev.sorrowrain.starfold.services.RatingTileRow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingWidgetLayoutTests {
    private val lenientJson = Json { ignoreUnknownKeys = true }

    private fun access(signedIn: Boolean, dxEnabled: Boolean = true) = RatingToolAccess(signedIn, dxEnabled)

    private fun layoutContext(
        active: Set<RatingWidgetKind>, signedIn: Boolean, groups: RatingWidgetGroups = emptyMap()
    ) = RatingLayoutContext(active, access(signedIn), groups)

    private fun queuedBoard(checklists: List<ChecklistGoal> = emptyList()): RatingBoard =
        RatingBoard(checklists = checklists).withWaiting(PlayQueue(listOf(ChartRef("1", "SD", 3, "Fixture"))))

    @Test
    fun defaultPageHidesEmptyQueueAndDXAndAddingDXSurvivesRelaunch() {
        val layout = RatingBoard().layout
        assertEquals(RatingWidgetLayout.standard, layout)
        assertEquals(listOf(HISTORY, CHANGES, SHOWCASE, PRACTICE, SHORTCUTS), layout.visible(emptySet(), true))
        val all = RatingWidgetKind.entries.filter { it.isAvailable(true) }.toSet()
        val active = layout.visible(all, true)
        assertEquals(listOf(HISTORY, CHANGES, NEXT, SHOWCASE, PLATE, LEVEL, NEAR, PRACTICE, SHORTCUTS), active)
        assertEquals(setOf(PLAYS, STARS), all - active.toSet())
        assertEquals(11, all.size)

        val context = layoutContext(emptySet(), true)
        val board = RatingBoard().withLayout(context.adding(layout, STARS))
        val restored = Json.decodeFromString<RatingBoard>(Json.encodeToString(board))
        assertEquals(listOf(HISTORY, CHANGES, SHOWCASE, PRACTICE, STARS, SHORTCUTS), context.visible(restored.layout))
        assertEquals(RatingWidgetLayout.standard, context.hiding(restored.layout, STARS))
        assertEquals(layout, layoutContext(emptySet(), false).adding(layout, STARS))
    }

    private fun rows(layout: RatingWidgetLayout, active: Set<RatingWidgetKind>) =
        RatingTileRow.make(layout.visible(active, true), emptyList(), false, layout)
            .map { listOfNotNull(it.first.kind, it.second?.kind) }

    @Test
    fun automaticRowsAppearOnlyWithSomethingToShow() {
        val top = listOf(listOf(HISTORY, CHANGES))
        val bottom = listOf(listOf(PRACTICE), listOf(SHORTCUTS))
        val cases = listOf(
            emptySet<RatingWidgetKind>() to listOf(listOf(SHOWCASE)),
            setOf(NEXT) to listOf(listOf(NEXT), listOf(SHOWCASE)),
            setOf(PLATE) to listOf(listOf(SHOWCASE), listOf(PLATE)),
            setOf(LEVEL) to listOf(listOf(SHOWCASE), listOf(LEVEL)),
            setOf(PLATE, LEVEL) to listOf(listOf(SHOWCASE), listOf(PLATE, LEVEL)),
            setOf(PLATE, NEAR) to listOf(listOf(SHOWCASE), listOf(PLATE), listOf(NEAR)),
            setOf(PLATE, LEVEL, NEAR) to listOf(listOf(SHOWCASE), listOf(PLATE, LEVEL), listOf(NEAR))
        )
        for ((active, middle) in cases) assertEquals(top + middle + bottom, rows(RatingWidgetLayout.standard, active))
        // Hiding the rows between them does not pair trends with a goal.
        val context = layoutContext(setOf(PLATE), true)
        val reduced = context.hiding(context.hiding(RatingWidgetLayout.standard, HISTORY), SHOWCASE)
        assertEquals(listOf(listOf(CHANGES), listOf(PLATE)) + bottom, rows(reduced, setOf(PLATE)))
    }

    @Test
    fun manualHideWinsOverAutomaticShowUntilAddedAgain() {
        val dynamic = setOf(NEXT, PLATE, LEVEL, NEAR)
        val context = layoutContext(dynamic, true)
        val empty = layoutContext(emptySet(), true)
        val standard = RatingWidgetLayout.standard
        val full = context.visible(standard)
        for (kind in dynamic) {
            val hidden = context.hiding(standard, kind)
            assertTrue(hidden.isHidden(kind))
            assertEquals(full - kind, context.visible(hidden))
            assertEquals(full - kind, context.visible(hidden.automaticOrder()))
            val restored = Json.decodeFromString<RatingBoard>(Json.encodeToString(RatingBoard().withLayout(hidden)))
            assertEquals(hidden, restored.layout)
            assertEquals(full, context.visible(context.adding(restored.layout, kind)))

            // Adding a card with nothing to show keeps it on the page.
            val pinned = empty.adding(standard, kind)
            assertNotEquals(standard, pinned)
            assertTrue(kind in empty.visible(pinned))
            val saved = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(pinned))
            assertEquals(pinned, saved)
            assertEquals(pinned.hashCode(), saved.hashCode())
            assertFalse(kind in empty.visible(empty.hiding(pinned, kind)))
        }
    }

    @Test
    fun sortingOtherRowsDoesNotPinDormantCards() {
        val empty = layoutContext(emptySet(), true)
        val sorted = empty.moved(RatingWidgetLayout.standard, SHORTCUTS, 0)
        assertEquals(empty.visible(sorted), sorted.visible(emptySet(), true))
        assertEquals(empty.visible(sorted) + listOf(NEXT, PLATE, LEVEL, NEAR),
            sorted.visible(setOf(NEXT, PLATE, LEVEL, NEAR), true))
    }

    @Test
    fun frequentPlaysIsOptIn() {
        val context = layoutContext(emptySet(), true)
        val standard = RatingWidgetLayout.standard
        assertTrue(standard.isHidden(PLAYS))
        val added = context.adding(standard, PLAYS)
        assertEquals(listOf(HISTORY, CHANGES, SHOWCASE, PRACTICE, PLAYS, SHORTCUTS), context.visible(added))
        val saved = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(added))
        assertEquals(added, saved)
        assertEquals(standard, context.hiding(saved, PLAYS))
        assertEquals(standard, layoutContext(emptySet(), false).adding(standard, PLAYS))
    }

    @Test
    fun shortcutsDefaultToSixAndRememberThree() {
        val standard = RatingWidgetLayout.standard
        assertEquals(listOf(Tool.PLATE, Tool.LEVEL, Tool.COURSE, Tool.PLAYS, Tool.CALCULATOR, Tool.PROFILE),
            access(true).shortcuts(standard))
        assertEquals(listOf(Tool.PRACTICE, Tool.CALCULATOR, Tool.COURSE, Tool.PLATE, Tool.LEVEL, Tool.PROFILE),
            access(false).shortcuts(standard))
        val layout = standard.resizeShortcuts(3)
        assertNotEquals(standard, layout)
        assertEquals(listOf(Tool.PLATE, Tool.LEVEL, Tool.COURSE), access(true).shortcuts(layout))
        val saved = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(layout))
        assertEquals(layout, saved)
        assertEquals(layout.hashCode(), saved.hashCode())
        assertEquals(standard, layout.resizeShortcuts(6))
    }

    @Test
    fun distanceCandidateIsPreparedBeforeItsCardIsVisible() {
        val base = RatingDeckQuery("a/cn", 1, RatingBoard(), RatingInput())
        assertFalse(RatingTileRequest(base, emptyList()).near)
        assertTrue(RatingTileRequest(base, emptyList(), includesNear = true).near)
        assertEquals(setOf(NEAR), RatingBoard().activeWidgets(hasNear = true))
    }

    @Test
    fun queueVisibilityAndManualChoiceSurviveEditsAndRelaunch() {
        val standard = RatingWidgetLayout.standard
        for (signedIn in listOf(true, false)) {
            val empty = layoutContext(emptySet(), signedIn)
            val filled = layoutContext(queuedBoard().activeWidgets(), signedIn)
            val defaults = empty.visible(standard)
            assertFalse(NEXT in defaults)
            val queued = defaults.toMutableList().apply { add(if (signedIn) 2 else 0, NEXT) }
            assertEquals(queued, filled.visible(standard))
            val moved = empty.moved(standard, SHORTCUTS, 0)
            assertFalse(NEXT in empty.visible(moved))
            assertEquals(empty.visible(moved) + NEXT, filled.visible(moved))
            assertEquals(standard, moved.automaticOrder())

            val added = empty.adding(standard, NEXT)
            assertNotEquals(standard, added)
            assertEquals(1, empty.visible(added).count { it == NEXT })
            assertEquals(queued, filled.visible(added))
            val board = RatingBoard().withLayout(added)
            val restored = Json.decodeFromString<RatingBoard>(Json.encodeToString(board))
            assertEquals(added, restored.layout)
            assertEquals(empty.visible(added), empty.visible(restored.layout))
            val ordered = empty.moved(added, NEXT, 0)
            assertEquals(listOf(NEXT) + defaults, empty.visible(ordered))
            assertEquals(added, ordered.automaticOrder())
            val hidden = empty.hiding(added, NEXT)
            assertEquals(defaults, empty.visible(hidden))
            assertEquals(defaults, filled.visible(hidden))
            assertEquals(added, empty.adding(hidden, NEXT))
        }
        val unresolved = """{"checklists":[],"stars":[],"playQueue":{"charts":[],"unresolved":["1_3"]}}"""
        val board = lenientJson.decodeFromString<RatingBoard>(unresolved)
        assertEquals(setOf(NEXT), board.activeWidgets())
        assertEquals(listOf(HISTORY, CHANGES, NEXT), board.layout.visible(board.activeWidgets(), true).take(3))
    }

    @Test
    fun queueShortcutCanBeAssignedByGuest() {
        assertEquals(Tool.PLAN, NEXT.shortcut)
        assertTrue(Tool.PLAN.isAvailable(false))
        val guest = RatingWidgetLayout.standard.setShortcut(Tool.PLAN, 1, access(false)).resizeShortcuts(6)
        assertEquals(listOf(Tool.PRACTICE, Tool.PLAN, Tool.COURSE, Tool.PLATE, Tool.LEVEL, Tool.PROFILE),
            access(false).shortcuts(guest))
    }

    @Test
    fun widgetRoutesMatchTheToolGallery() {
        val widgets = RatingWidgetKind.entries.filter { it.isAvailable(true) }
        assertEquals(listOf(SHORTCUTS), widgets.filter { it.shortcut == null })
        val destinations = widgets.mapNotNull { it.shortcut }
        assertEquals(listOf(Tool.BEST, Tool.HISTORY, Tool.CHANGES, Tool.PLAYS, Tool.NEAR,
            Tool.PLATE, Tool.LEVEL, Tool.PRACTICE, Tool.PLAN, Tool.STARS), destinations)
        assertEquals("B50", SHOWCASE.title)
        assertEquals(listOf("B50 榜单", "Rating 趋势", "成绩变化", "常玩谱面", "临门一脚",
            "牌子进度", "等级进度", "随便看看", "接下来…", "DX 星级"), destinations.map { it.title })
        assertEquals(listOf("玩家详情", "档案管理", "Rating 计算器"),
            listOf(Tool.ARCHIVE, Tool.PROFILE, Tool.CALCULATOR).map { it.title })
        widgets.filterNot { it == SHOWCASE }.forEach { kind ->
            kind.shortcut?.let { assertEquals(kind.title, it.title) }
        }
    }

    @Test
    fun galleryHasNineSignedInToolsAndKeepsAllGuestEntries() {
        val groups = access(true).groups
        assertEquals(listOf("练习与推分", "进度与挑战", "查分与工具"), groups.map { it.first })
        assertEquals(listOf(listOf(Tool.PRACTICE, Tool.PLAN, Tool.NEAR), listOf(Tool.PLATE, Tool.LEVEL, Tool.COURSE),
            listOf(Tool.EXPORT, Tool.CALCULATOR, Tool.STARS)), groups.map { it.second })
        assertEquals(9, groups.flatMap { it.second }.toSet().size)
        val guest = listOf(Tool.PROFILE) + access(false).groups.flatMap { it.second }
        assertEquals(listOf(Tool.PROFILE, Tool.PRACTICE, Tool.PLAN, Tool.CALCULATOR, Tool.PLATE, Tool.LEVEL, Tool.COURSE), guest)
        assertEquals(Tool.entries.filter { it.isAvailable(false) }.toSet(), guest.toSet())
    }

    @Test
    fun dxAccessKeepsGalleryRowsFullAndShortcutChoicesComplete() {
        assertEquals("临门一脚", NEAR.title)
        assertEquals("临门一脚", Tool.NEAR.title)
        assertEquals("\"near\"", Json.encodeToString(NEAR))
        for (signedIn in listOf(false, true)) {
            val full = access(signedIn)
            for (dxEnabled in listOf(false, true)) {
                val current = RatingToolAccess(signedIn, dxEnabled)
                for (kind in RatingWidgetKind.entries) {
                    assertEquals(kind.isAvailable(signedIn) && (dxEnabled || kind != STARS), current.allows(kind))
                }
                for (tool in Tool.entries) {
                    assertEquals(tool.isAvailable(signedIn) && (dxEnabled || tool != Tool.STARS), current.allows(tool))
                }
                val gallery = current.groups
                assertEquals(full.groups.map { it.first }, gallery.map { it.first })
                if (signedIn && !dxEnabled) {
                    assertEquals(listOf(listOf(Tool.PRACTICE, Tool.PLAN, Tool.NEAR), listOf(Tool.PLATE, Tool.LEVEL, Tool.COURSE),
                        listOf(Tool.EXPORT, Tool.CALCULATOR, Tool.ARCHIVE)), gallery.map { it.second })
                } else {
                    assertEquals(full.groups, gallery)
                }
                val choices = current.shortcutGroups
                assertEquals(if (signedIn) listOf(5, if (dxEnabled) 5 else 4, 5) else listOf(3, 4),
                    choices.map { it.second.size })
                val tools = choices.flatMap { it.second }
                assertEquals(tools.size, tools.toSet().size)
                assertEquals(Tool.entries.filter { current.allows(it) }.toSet(), tools.toSet())
                assertEquals(full.shortcuts(RatingWidgetLayout.standard), current.shortcuts(RatingWidgetLayout.standard))
            }
        }
    }

    @Test
    fun disablingDXPreservesPlacedWidgetAndPairThroughOtherLayoutEdits() {
        val enabled = RatingLayoutContext(setOf(STARS), RatingToolAccess(signedIn = true, dxEnabled = true))
        val disabled = RatingLayoutContext(setOf(STARS), RatingToolAccess(signedIn = true, dxEnabled = false))
        val arranged = enabled.adding(RatingWidgetLayout.standard, STARS)
            .arranging(listOf(PLATE, LEVEL, STARS, HISTORY, CHANGES))
        val layout = enabled.placing(arranged, STARS, 2, RatingWidgetRow(STARS), emptyList())
        val original = enabled.visible(layout)
        assertEquals(listOf(PLATE, LEVEL, STARS), original.take(3))
        assertEquals(original - STARS, disabled.visible(layout))
        assertEquals(RatingWidgetLayout.standard, disabled.adding(RatingWidgetLayout.standard, STARS))
        assertEquals(layout, disabled.hiding(layout, STARS))
        assertEquals(layout, disabled.moved(layout, STARS, 0))

        // Editing history with DX hidden must not discard the row saved for the DX card.
        val edited = disabled.placing(layout, HISTORY, 2, RatingWidgetRow(HISTORY),
            listOf(RatingWidgetRow(PLATE, LEVEL)))
        val saved = Json.encodeToString(edited)
        assertFalse("dxEnabled" in saved)
        val restored = Json.decodeFromString<RatingWidgetLayout>(saved)
        assertTrue(restored.occupiesRow(HISTORY))
        assertEquals(original, enabled.visible(restored))
        assertTrue(restored.occupiesRow(STARS))
        val rows = RatingTileRow.make(enabled.visible(restored), emptyList(), false, restored)
        assertNull(rows.single { it.first.kind == STARS }.second)
    }

    @Test
    fun guestHasUsableToolsAndCanStillEdit() {
        var guest = RatingWidgetLayout.standard
        val guestAccess = access(false)
        assertEquals(listOf(PRACTICE, SHORTCUTS), guest.visible(emptySet(), false))
        assertEquals(listOf(Tool.PRACTICE, Tool.CALCULATOR, Tool.COURSE, Tool.PLATE, Tool.LEVEL, Tool.PROFILE),
            guestAccess.shortcuts(guest))
        guest = guest.resizeShortcuts(3)
        assertEquals(listOf(Tool.PRACTICE, Tool.CALCULATOR, Tool.COURSE), guestAccess.shortcuts(guest))
        guest = guest.resizeShortcuts(6).setShortcut(Tool.PROFILE, 0, guestAccess).setShortcut(Tool.EXPORT, 1, guestAccess)
        assertEquals(listOf(Tool.PROFILE, Tool.CALCULATOR, Tool.COURSE, Tool.PLATE, Tool.LEVEL, Tool.PRACTICE),
            guestAccess.shortcuts(guest))
        assertEquals(listOf(NEXT, SHORTCUTS), guest.hiding(PRACTICE).visible(queuedBoard().activeWidgets(), false))
    }

    @Test
    fun onlyVisibleActivitiesArePromotedAndCanBeRestored() {
        var layout = RatingWidgetLayout.standard.hiding(PLATE)
        val plate = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        val current = queuedBoard(listOf(plate)).activeWidgets()
        val rows = layout.visible(current, true)
        assertEquals(listOf(HISTORY, CHANGES, NEXT, SHOWCASE), rows.take(4))
        assertFalse(PLATE in rows)
        layout = layout.adding(PLATE).adding(PLATE)
        assertEquals(listOf(HISTORY, CHANGES, NEXT, SHOWCASE, PLATE), layout.visible(current, true).take(5))
        assertEquals(1, layout.visible(emptySet(), true).count { it == PLATE })
        assertFalse(layout.isHidden(PLATE))
    }

    @Test
    fun sortedBoardKeepsThePlayersOrderIncludingRestoredSlots() {
        val context = layoutContext(setOf(PLATE, LEVEL), true)
        val requested = context.visible(RatingWidgetLayout.standard).reversed()
        var layout = RatingWidgetLayout.standard.arranging(requested)
        assertEquals(requested + NEXT, layout.visible(queuedBoard().activeWidgets(), true))
        layout = layout.hiding(PLATE)
        val reduced = requested.filter { it != PLATE }.toMutableList()
        assertEquals(layout, context.moved(layout, reduced.first(), -1))
        assertEquals(layout, context.moved(layout, PLATE, 1))
        layout = context.moved(layout, reduced[1], 0)
        java.util.Collections.swap(reduced, 0, 1)
        assertEquals(reduced, layout.visible(setOf(PLATE), true))
        layout = layout.adding(PLATE)
        val restored = requested.toMutableList().also { java.util.Collections.swap(it, 0, 1) }
        assertEquals(restored, layout.visible(setOf(PLATE, LEVEL), true))
    }

    @Test
    fun everyDragUsesTheFinalVisibleSlotInEitherDirection() {
        val context = layoutContext(setOf(NEXT, STARS), true)
        val standard = RatingWidgetLayout.standard
        for (layout in listOf(standard, context.hiding(standard, SHOWCASE), context.adding(standard, STARS))) {
            val draft = RatingLayoutDraft("player", context, layout)
            val units = context.visible(layout)
            for (kind in units) {
                for ((index, target) in units.withIndex()) {
                    val expected = (units - kind).toMutableList().apply { add(index, kind) }
                    val moved = draft.moving(kind, target)
                    assertEquals(context.moved(layout, kind, index), moved)
                    assertEquals(expected, context.visible(moved))
                    assertEquals(index, context.visible(moved).indexOf(kind))
                }
            }
        }
    }

    @Test
    fun fixedHeaderIgnoresLegacyScoreVisibilityAndOrder() {
        val context = layoutContext(emptySet(), true)
        fun legacy(vararg hidden: String): RatingWidgetLayout {
            val json = """
                {"added":[],"hidden":${Json.encodeToString(hidden.toList())},
                 "order":["rating","plate","best","showcase","history"],
                 "stackSimilar":false,"joinedScore":false,"expanded":false,"slots":[]}
            """.trimIndent()
            return lenientJson.decodeFromString<RatingWidgetLayout>(json)
        }
        val original = legacy()
        for (layout in listOf(original, legacy("rating"), legacy("best"), legacy("rating", "best"))) {
            assertEquals(original, layout)
            assertEquals(original.hashCode(), layout.hashCode())
            assertEquals(listOf(PLATE, SHOWCASE, HISTORY), context.visible(layout).take(3))
        }
        val hidden = legacy("rating", "changes")
        val saved = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(hidden))
        assertFalse(CHANGES in context.visible(saved))
        assertEquals(context.visible(hidden), context.visible(saved))
    }

    @Test
    fun retiredOptionsAreIgnoredWithoutChangingLayoutEquality() {
        val json = """
            {"added":["stars"],"base":["stars"],"hidden":["best","stars"],"order":["best"],
             "stackSimilar":false,"joinedScore":true,"widths":{"history":"full"},"expanded":false,"slots":[]}
        """.trimIndent()
        val legacy = lenientJson.decodeFromString<RatingWidgetLayout>(json)
        val context = layoutContext(setOf(PLATE), true)
        val standard = RatingWidgetLayout.standard
        assertEquals(standard, legacy)
        assertEquals(standard.hashCode(), legacy.hashCode())
        assertEquals(context.visible(standard), context.visible(legacy))
        assertFalse(legacy.hasCustomOrder)
        val draft = RatingLayoutDraft("a/cn", context, legacy).applying(standard)
        assertFalse(draft.isDirty)
        assertFalse(draft.canUndo)

        val hidden = context.hiding(legacy, HISTORY)
        val sorted = context.moved(hidden, PLATE, 0)
        assertNotEquals(legacy, hidden)
        assertNotEquals(hidden, sorted)
        assertEquals(hidden, sorted.automaticOrder())
        val encoded = Json.encodeToString(sorted)
        val restored = Json.decodeFromString<RatingWidgetLayout>(encoded)
        assertEquals(sorted, restored)
        assertEquals(sorted.hashCode(), restored.hashCode())
        assertEquals(PLATE, context.visible(restored).first())
        assertFalse(HISTORY in context.visible(restored))
    }

    @Test
    fun legacyDuplicateBestShortcutsKeepOtherSlotsInPlace() {
        val json = """
            {"added":[],"hidden":[],"order":[],"stackSimilar":true,"expanded":true,
             "slots":["showcase","course","best","near","plate","level"]}
        """.trimIndent()
        val signedIn = access(true)
        var layout = lenientJson.decodeFromString<RatingWidgetLayout>(json)
        assertEquals(listOf(Tool.BEST, Tool.COURSE, Tool.PLAYS, Tool.NEAR, Tool.PLATE, Tool.LEVEL), signedIn.shortcuts(layout))
        layout = layout.setShortcut(Tool.BEST, 3, signedIn)
        assertEquals(listOf(Tool.NEAR, Tool.COURSE, Tool.PLAYS, Tool.BEST, Tool.PLATE, Tool.LEVEL), signedIn.shortcuts(layout))
        assertEquals(listOf(Tool.PRACTICE, Tool.COURSE, Tool.CALCULATOR, Tool.PROFILE, Tool.PLATE, Tool.LEVEL),
            access(false).shortcuts(layout))
    }

    @Test
    fun automaticOrderOnlyClearsSortingAndKeepsHiddenSlotsAndGoalChoices() {
        val context = layoutContext(setOf(PLATE, LEVEL), true,
            mapOf(PLATE to listOf(RatingWidgetMember("a", "A"), RatingWidgetMember("b", "B"))))
        val hidden = context.hiding(RatingWidgetLayout.standard, SHOWCASE)
        val moved = context.moved(hidden, PLATE, 0)
        assertEquals(SHOWCASE, context.visible(context.adding(moved, SHOWCASE))[2])
        val custom = hidden.togglingMember("b").resizeShortcuts(6).setShortcut(Tool.HISTORY, 3, access(true)).resizeShortcuts(3)
        val reordered = context.moved(custom, LEVEL, 0)
        assertTrue(reordered.hasCustomOrder)
        assertEquals(custom, reordered.automaticOrder())
        val pinned = reordered.adding(PLATE)
        assertEquals(pinned, context.adding(context.hiding(reordered, PLATE), PLATE))
        assertEquals(context.visible(reordered), context.visible(pinned))
        val none = reordered.togglingMember("a")
        assertFalse(PLATE in context.visible(none))
        assertEquals(2, context.adding(none, PLATE).counts(context.groups)[PLATE])
    }

    @Test
    fun emptyBoardIsIntentionalAndResetIsLocal() {
        val all = RatingWidgetKind.entries.filter { it.isAvailable(true) }.toSet()
        val hidden = all.fold(RatingWidgetLayout.standard) { layout, kind -> layout.hiding(kind) }
        val board = RatingBoard().withLayout(hidden)
        assertTrue(board.layout.visible(all, true).isEmpty())
        val restored = board.withLayout(RatingWidgetLayout.standard)
        assertNull(restored.dashboard)
        assertEquals(RatingBoard(), restored)
    }

    @Test
    fun draftOnlyCommitsChangesToItsOriginalScopeAndUndoesDistinctSteps() {
        val context = layoutContext(emptySet(), true)
        val scope = RatingModules.scope("Example", MaimaiConstants.ServerRegion.CN)
        var draft = RatingLayoutDraft(scope, context, RatingWidgetLayout.standard)
        draft = draft.undoing().applying(RatingWidgetLayout.standard)
        assertFalse(draft.canUndo)
        assertFalse(draft.isDirty)
        assertNull(draft.commit(scope))

        val moved = draft.moving(HISTORY, SHOWCASE)
        draft = draft.applying(moved).applying(moved)
        val hidden = context.hiding(moved, SHOWCASE)
        draft = draft.applying(hidden)
        assertTrue(draft.canUndo)
        assertTrue(draft.isDirty)
        assertEquals(hidden, draft.commit(scope))
        assertNull(draft.commit(RatingModules.scope("Other", MaimaiConstants.ServerRegion.CN)))
        assertNull(draft.commit(RatingModules.scope("Example", MaimaiConstants.ServerRegion.JP)))
        assertEquals(RatingWidgetLayout.standard, draft.original)

        draft = draft.applying(RatingWidgetLayout.standard)
        assertNull(draft.commit(scope))
        draft = draft.undoing()
        assertEquals(hidden, draft.layout)
        draft = draft.undoing()
        assertEquals(moved, draft.layout)
        draft = draft.undoing()
        assertEquals(RatingWidgetLayout.standard, draft.layout)
        assertFalse(draft.canUndo)
        assertFalse(draft.isDirty)
    }

    @Test
    fun stationaryCardHoldYieldsToMotionAndTheGoalSwitcher() {
        val slop = 16f
        assertEquals(260L, RatingCardHold.EDIT_DELAY_MILLIS)
        assertTrue(RatingCardHold.accepts(false, false, 0f, slop))
        assertFalse(RatingCardHold.accepts(false, true, 0f, slop))
        assertTrue(RatingCardHold.accepts(true, true, 0f, slop))
        for (travel in listOf(Offset(16f, 0f), Offset(0f, -16f), Offset(12f, 12f))) {
            assertFalse(RatingCardHold.accepts(false, false, travel.getDistance(), slop))
        }
        val editor = RatingPageEditor()
        editor.start(RatingLayoutDraft("hold", layoutContext(emptySet(), true), RatingWidgetLayout.standard), SHOWCASE)
        assertTrue(editor.acceptsCardGesture)
        editor.library()
        assertFalse(editor.acceptsCardGesture)
        editor.dismissPanel()
        editor.move(SHOWCASE, HISTORY)
        editor.cancel()
        assertFalse(editor.acceptsCardGesture)
        editor.prompt = null
        editor.undo()
        assertNull(editor.destination)
    }

    private val dragActive = setOf(PLATE, LEVEL, NEAR)

    private fun dragContext() = layoutContext(dragActive, true)

    private fun dragLayout() = RatingWidgetLayout.standard.hiding(SHOWCASE).hiding(PLAYS).hiding(PRACTICE).hiding(SHORTCUTS)

    private fun dragRows(
        layout: RatingWidgetLayout, cards: List<RatingCard> = emptyList(), large: Boolean = false
    ): List<List<RatingWidgetKind>> {
        val order = layout.visible(dragActive, true)
        return RatingTileRow.make(order, cards, large, layout).map { listOfNotNull(it.first.kind, it.second?.kind) }
    }

    private fun pickup(
        kind: RatingWidgetKind, rows: List<List<RatingWidgetKind>>, rtl: Boolean = false, canPair: Boolean = true
    ): RatingDropSlots {
        val frames = mutableMapOf<RatingWidgetKind, Rect>()
        for ((index, row) in rows.withIndex()) {
            for ((column, item) in row.withIndex()) {
                val left = if (row.size == 2 && (column == 1) != rtl) 166f else 0f
                val top = index * 112f
                frames[item] = Rect(left, top, left + (if (row.size == 2) 154f else 320f), top + 100f)
            }
        }
        val source = frames.getValue(kind)
        return RatingDropSlots(kind, source, source.center, frames, if (canPair) frames.keys else emptySet(), rtl)
    }

    @Test
    fun rowGapCanChangeOnlyWidthAndBothHalvesRestoreAPair() {
        val layout = dragLayout()
        val context = dragContext()
        var draft = RatingLayoutDraft("a/cn", context, layout)
        val slots = pickup(CHANGES, dragRows(layout))
        val gap = slots.landing(Offset(244f, 106f), RatingDropTarget.Original, false, 8f)
        assertEquals(RatingDropTarget.Row(PLATE), gap)
        val preview = draft.dropping(slots, gap)
        assertEquals(context.visible(layout), context.visible(preview))
        assertEquals(listOf(listOf(HISTORY), listOf(CHANGES), listOf(PLATE, LEVEL), listOf(NEAR)), dragRows(preview))
        assertTrue(preview.hasCustomOrder)
        assertEquals(layout, preview.automaticOrder())
        assertFalse(draft.canUndo)
        // With an existing order this is purely a width change. It must still be a saveable edit.
        val sorted = layout.arranging(context.visible(layout))
        val manual = RatingLayoutDraft("a/cn", context, sorted)
        val resized = manual.dropping(slots, gap)
        assertNotEquals(sorted, resized)
        assertEquals(context.visible(sorted), context.visible(resized))
        assertEquals(dragRows(preview), dragRows(resized))
        draft = draft.applying(preview)
        assertNull(draft.commit("a/jp"))
        val saved = requireNotNull(draft.commit("a/cn"))
        val restored = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(saved))
        assertEquals(preview, restored)
        assertEquals(preview.hashCode(), restored.hashCode())
        assertEquals(dragRows(preview), dragRows(restored))

        val again = pickup(CHANGES, dragRows(restored))
        for (leading in listOf(true, false)) {
            val target = again.landing(Offset(if (leading) 60f else 260f, 50f), RatingDropTarget.Original, false, 8f)
            assertEquals(RatingDropTarget.Half(HISTORY, leading), target)
            val paired = draft.dropping(again, target)
            val pair = if (leading) listOf(CHANGES, HISTORY) else listOf(HISTORY, CHANGES)
            assertEquals(listOf(pair, listOf(PLATE, LEVEL), listOf(NEAR)), dragRows(paired))
            assertFalse(paired.occupiesRow(CHANGES))
        }
        draft = draft.undoing()
        assertEquals(layout, draft.layout)
        assertFalse(draft.canUndo)
    }

    @Test
    fun dragBetweenRowsPreservesNeighboursAndColumnSeamSplitsAPair() {
        val layout = dragLayout()
        val draft = RatingLayoutDraft("a/cn", dragContext(), layout)
        val rows = dragRows(layout)
        fun drop(kind: RatingWidgetKind, x: Float, y: Float, bottom: Boolean = false): List<List<RatingWidgetKind>> {
            val slots = pickup(kind, rows)
            val landing = slots.landing(Offset(x, y), RatingDropTarget.Original, bottom, 8f)
            return dragRows(draft.dropping(slots, landing))
        }
        assertEquals(listOf(listOf(HISTORY), listOf(PLATE, LEVEL), listOf(CHANGES), listOf(NEAR)), drop(CHANGES, 200f, 218f))
        // The full-width distance card takes another card's place and never joins it.
        assertEquals(listOf(listOf(HISTORY, CHANGES), listOf(NEAR), listOf(PLATE, LEVEL)), drop(NEAR, 80f, 160f))
        assertEquals(listOf(listOf(HISTORY, CHANGES), listOf(PLATE), listOf(NEAR), listOf(LEVEL)), drop(NEAR, 240f, 160f))
        assertEquals(listOf(listOf(CHANGES, HISTORY), listOf(PLATE, LEVEL), listOf(NEAR)), drop(HISTORY, 240f, 50f))
        assertEquals(listOf(listOf(NEAR), listOf(HISTORY, CHANGES), listOf(PLATE, LEVEL)), drop(NEAR, 160f, -2f))
        assertEquals(listOf(listOf(HISTORY), listOf(PLATE, LEVEL), listOf(NEAR), listOf(CHANGES)), drop(CHANGES, 80f, 160f, true))
        assertEquals(listOf(listOf(HISTORY), listOf(PLATE, LEVEL), listOf(NEAR), listOf(CHANGES)), drop(CHANGES, 80f, 340f))
    }

    @Test
    fun frozenDropThresholdsAndFullWidthConstraints() {
        val layout = dragLayout()
        val draft = RatingLayoutDraft("a/cn", dragContext(), layout)
        val rows = listOf(listOf(HISTORY), listOf(PLATE, LEVEL), listOf(CHANGES))
        val slots = pickup(CHANGES, rows)
        val gap = RatingDropTarget.Row(PLATE)
        val seam = RatingDropTarget.Row(LEVEL)
        assertEquals(gap, slots.landing(Offset(68f, 127f), gap, false, 8f))
        assertEquals(RatingDropTarget.Half(PLATE, true), slots.landing(Offset(68f, 137f), gap, false, 8f))
        assertEquals(seam, slots.landing(Offset(175f, 162f), seam, false, 8f))
        assertEquals(RatingDropTarget.Original, slots.landing(slots.anchor, RatingDropTarget.Row(null), true, 8f))
        assertEquals(layout, draft.dropping(slots, RatingDropTarget.Original))
        assertEquals(layout, draft.dropping(slots, RatingDropTarget.Row(SHORTCUTS)))
        val rtl = pickup(CHANGES, rows, rtl = true)
        assertEquals(RatingDropTarget.Half(PLATE, true), rtl.landing(Offset(245f, 162f), RatingDropTarget.Original, false, 8f))
        val single = pickup(CHANGES, dragRows(layout, large = true), canPair = false)
        assertEquals(layout, draft.dropping(single, gap))
        val full = pickup(LEVEL, listOf(listOf(HISTORY, CHANGES), listOf(PRACTICE), listOf(LEVEL)))
        assertEquals(RatingDropTarget.Row(PRACTICE), full.landing(Offset(260f, 141f), RatingDropTarget.Original, false, 8f))
        assertEquals(RatingDropTarget.Row(null), full.landing(Offset(260f, 182f), RatingDropTarget.Original, false, 8f))
        val paired = draft.dropping(slots, RatingDropTarget.Half(PLATE, true))
        val goals = listOf("a", "b").map { RatingCard(it, RatingCard.Kind.PLATE, it, "") }
        assertTrue(listOf(CHANGES, PLATE) in dragRows(paired, cards = goals))
        assertTrue(dragRows(paired, cards = goals, large = true).all { it.size == 1 })
    }

    @Test
    fun dropCommitsOneStepAndIgnoresCancelledOrBlockedGestures() {
        val editor = RatingPageEditor()
        val layout = dragLayout()
        val draft = RatingLayoutDraft("a/cn", dragContext(), layout)
        val slots = pickup(CHANGES, dragRows(layout))
        val target = RatingDropTarget.Row(PLATE)
        editor.start(draft, CHANGES)
        editor.drop(slots, RatingDropTarget.Original)
        assertFalse(requireNotNull(editor.draft).canUndo)
        editor.library()
        editor.drop(slots, target)
        assertFalse(requireNotNull(editor.draft).isDirty)
        editor.dismissPanel()
        editor.drop(slots, target)
        assertEquals(draft.dropping(slots, target), editor.draft?.layout)
        assertEquals(CHANGES, editor.destination)
        editor.cancel()
        assertEquals(RatingPageEditor.Prompt.DISCARD, editor.prompt)
        editor.prompt = null
        editor.undo()
        assertEquals(layout, editor.draft?.layout)
        assertFalse(requireNotNull(editor.draft).canUndo)
        editor.cancel()
        assertFalse(editor.editing)
    }

    @Test
    fun returningToPickupCancelsBottomSnapAndTheColumnSeamIsStable() {
        val origin = Rect(0f, 0f, 320f, 110f)
        val frames = mapOf(
            LEVEL to Rect(166f, 122f, 320f, 246f), PLATE to Rect(0f, 122f, 154f, 246f), HISTORY to origin
        )
        val slots = RatingDropSlots(HISTORY, origin, Offset(160f, 35f), frames)
        val seam = Offset(160f, 99f)
        assertEquals(PLATE, slots.target(seam, HISTORY, false, 8f))
        assertEquals(LEVEL, slots.target(seam, LEVEL, false, 8f))
        assertEquals(LEVEL, slots.target(Offset(182f, 99f), PLATE, true, 8f))
        assertEquals(HISTORY, slots.target(Offset(162f, 38f), LEVEL, true, 8f))
    }

    @Test
    fun dragThresholdsAreStableWhenCardsHaveDifferentHeights() {
        val frames = mapOf(
            HISTORY to Rect(0f, 0f, 320f, 120f),
            SHOWCASE to Rect(0f, 132f, 320f, 482f),
            PLATE to Rect(0f, 494f, 154f, 630f),
            LEVEL to Rect(166f, 494f, 320f, 630f)
        )
        val tall = RatingDropSlots(SHOWCASE, frames.getValue(SHOWCASE), Offset(112f, 166f), frames)
        fun target(y: Float, keeping: RatingWidgetKind = SHOWCASE, bottom: Boolean = false) =
            tall.target(Offset(112f, y), keeping, bottom, 8f)
        assertEquals(SHOWCASE, target(166f))
        assertEquals(HISTORY, target(105f))
        assertEquals(PLATE, target(230f))
        assertEquals(PLATE, target(196f, keeping = PLATE))
        assertEquals(SHOWCASE, target(170f, keeping = PLATE))
        assertEquals(PLATE, target(206f, bottom = true))
        val half = RatingDropSlots(PLATE, frames.getValue(PLATE), Offset(13f, 540f), frames)
        assertEquals(LEVEL, half.target(Offset(155f, 540f), PLATE, false, 8f))
    }

    @Test
    fun draftRejectsRemovedOrUnavailableDropTargets() {
        val context = layoutContext(emptySet(), true)
        val layout = context.hiding(RatingWidgetLayout.standard, HISTORY)
        val draft = RatingLayoutDraft("example", context, layout)
        assertEquals(1, draft.position(SHOWCASE))
        assertEquals(0, draft.position(CHANGES))
        assertNull(draft.position(HISTORY))
        assertEquals(layout, draft.moving(HISTORY, SHOWCASE))
        assertEquals(layout, draft.moving(SHOWCASE, HISTORY))
        val guest = layoutContext(emptySet(), false)
        assertEquals(listOf(PRACTICE, SHORTCUTS), guest.visible(layout))
        assertEquals(layout, guest.adding(layout, HISTORY))
        assertEquals(layout, guest.hiding(layout, HISTORY))
        assertEquals(listOf(SHORTCUTS, PRACTICE), guest.visible(guest.moved(layout, SHORTCUTS, 0)))
    }

    @Test
    fun editingKeepsTheAnchorAndOnlyOpensMeaningfulSettings() {
        val members = listOf(RatingWidgetMember("1", "橙"), RatingWidgetMember("2", "舞"))
        val context = layoutContext(setOf(PLATE), true, mapOf(PLATE to members))
        val editor = RatingPageEditor()
        editor.start(RatingLayoutDraft("player", context, RatingWidgetLayout.standard), SHOWCASE)
        assertEquals(SHOWCASE, editor.focused)
        assertNull(editor.destination)
        editor.configure(SHOWCASE)
        assertNull(editor.panel)
        assertTrue(editor.canConfigure(SHORTCUTS))
        editor.configure(PLATE)
        assertEquals(PLATE, editor.panel?.kind)
        editor.dismissPanel()
        assertNull(editor.destination)
        editor.move(SHOWCASE, SHORTCUTS)
        assertEquals(SHOWCASE, context.visible(requireNotNull(editor.draft).layout).last())
        assertEquals(SHOWCASE, editor.destination)
        editor.located()
        editor.undo()
        assertEquals(RatingWidgetLayout.standard, editor.draft?.layout)
        assertFalse(requireNotNull(editor.draft).canUndo)
        editor.moveBy(HISTORY, -1)
        assertNull(editor.destination)
        assertFalse(requireNotNull(editor.draft).canUndo)
        editor.moveBy(HISTORY, 1)
        assertEquals(HISTORY, editor.destination)
        assertEquals(1, editor.draft?.position(HISTORY))
        editor.located()
        editor.moveBy(HISTORY, -1)
        assertEquals(HISTORY, editor.destination)
        assertEquals(0, editor.draft?.position(HISTORY))
        editor.located()
        editor.hide(HISTORY)
        assertNull(editor.focused)
        assertNull(editor.destination)
    }

    @Test
    fun emptyLayoutCanRecoverWithoutSavingOrLeakingToAnotherPlayer() {
        val editor = RatingPageEditor()
        val context = layoutContext(emptySet(), true)
        val empty = context.visible(RatingWidgetLayout.standard).fold(RatingWidgetLayout.standard, context::hiding)
        editor.start(RatingLayoutDraft("player", context, empty), null)
        assertTrue(editor.panel != null)
        editor.apply(context.adding(empty, SHOWCASE))
        editor.locate(SHOWCASE)
        assertNull(editor.panel)
        assertNull(editor.draft?.commit("another"))
        editor.cancel()
        assertEquals(RatingPageEditor.Prompt.DISCARD, editor.prompt)
        editor.close()
        assertFalse(editor.editing)
        assertNull(editor.destination)
        assertNull(editor.prompt)
    }

    @Test
    fun optInDXCardStaysBelowTheAutomaticRows() {
        val layout = RatingWidgetLayout.standard.adding(STARS)
        assertEquals(listOf(HISTORY, CHANGES, SHOWCASE, PLATE, PRACTICE, STARS, SHORTCUTS),
            layout.visible(setOf(PLATE, STARS), true))
    }

    @Test
    fun defaultRowsAndLargeTextRetainEveryWidgetInOrder() {
        val kinds = RatingWidgetLayout.standard.visible(setOf(NEXT, PLATE, LEVEL, NEAR), true)
        val rows = RatingTileRow.make(kinds, emptyList(), false)
        val rendered = rows.map { listOfNotNull(it.first.kind, it.second?.kind) }
        assertEquals(listOf(listOf(HISTORY, CHANGES), listOf(NEXT), listOf(SHOWCASE), listOf(PLATE, LEVEL),
            listOf(NEAR), listOf(PRACTICE), listOf(SHORTCUTS)), rendered)
        assertEquals(kinds, rendered.flatten())
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        val large = RatingTileRow.make(kinds, emptyList(), true)
        assertEquals(kinds, large.map { it.first.kind })
        assertTrue(large.all { it.second == null })
    }

    @Test
    fun customOrderPacksOnlyCompatibleNeighboursAndLeavesSingletonsFullWidth() {
        val board = queuedBoard()
        val layout = board.layout.hiding(PRACTICE).hiding(NEAR).hiding(SHORTCUTS).adding(PLAYS)
            .arranging(listOf(HISTORY, PLATE, LEVEL, PLAYS, CHANGES, SHOWCASE, NEXT))
        val kinds = layout.visible(board.activeWidgets(), true)
        val rows = RatingTileRow.make(kinds, emptyList(), false, layout)
        assertEquals(listOf(listOf(HISTORY, PLATE), listOf(LEVEL), listOf(PLAYS), listOf(CHANGES), listOf(SHOWCASE),
            listOf(NEXT)), rows.map { listOfNotNull(it.first.kind, it.second?.kind) })
    }

    @Test
    fun temporaryDXShortcutReservesBothRowsAndSurvivesUnrelatedEdits() {
        val enabled = RatingToolAccess(signedIn = true, dxEnabled = true)
        val disabled = RatingToolAccess(signedIn = true, dxEnabled = false)
        val original = RatingWidgetLayout.standard.resizeShortcuts(3).setShortcut(Tool.STARS, 0, enabled)
        assertEquals(listOf(Tool.ARCHIVE, Tool.LEVEL, Tool.COURSE), disabled.shortcuts(original))
        assertEquals(0, enabled.shortcutSwapIndex(Tool.STARS, 1, original))
        assertNull(disabled.shortcutSwapIndex(Tool.STARS, 1, original))
        assertNull(disabled.shortcutSwapIndex(Tool.ARCHIVE, 1, original))
        assertNull(disabled.shortcutSwapIndex(Tool.LEVEL, 1, original))
        assertNull(disabled.shortcutSwapIndex(Tool.CALCULATOR, 4, original))
        assertEquals(2, disabled.shortcutSwapIndex(Tool.COURSE, 0, original))
        assertEquals(original, original.setShortcut(Tool.STARS, 2, disabled).setShortcut(Tool.ARCHIVE, 0, disabled))

        val collapsed = original.resizeShortcuts(6).setShortcut(Tool.ARCHIVE, 4, disabled).resizeShortcuts(3)
        assertEquals(listOf(Tool.PLATE, Tool.LEVEL, Tool.COURSE), disabled.shortcuts(collapsed))
        assertEquals(4, disabled.shortcutSwapIndex(Tool.ARCHIVE, 1, collapsed))
        assertNull(disabled.shortcutSwapIndex(Tool.PLATE, 1, collapsed))
        val swapped = collapsed.setShortcut(Tool.ARCHIVE, 1, disabled).resizeShortcuts(6)
        assertEquals(listOf(Tool.STARS, Tool.ARCHIVE, Tool.COURSE, Tool.PLAYS, Tool.LEVEL, Tool.PROFILE),
            enabled.shortcuts(swapped))
        val layout = collapsed.setShortcut(Tool.COURSE, 1, disabled)
            .setShortcut(Tool.HISTORY, 4, disabled).resizeShortcuts(6)
        val restored = Json.decodeFromString<RatingWidgetLayout>(Json.encodeToString(layout))
        assertEquals(listOf(Tool.PLATE, Tool.COURSE, Tool.LEVEL, Tool.PLAYS, Tool.ARCHIVE, Tool.PROFILE),
            disabled.shortcuts(restored))
        assertEquals(listOf(Tool.STARS, Tool.COURSE, Tool.LEVEL, Tool.PLAYS, Tool.ARCHIVE, Tool.PROFILE),
            enabled.shortcuts(restored))

        val replaced = restored.setShortcut(Tool.COURSE, 0, disabled)
        assertEquals(listOf(Tool.COURSE, Tool.PLATE, Tool.LEVEL, Tool.PLAYS, Tool.ARCHIVE, Tool.PROFILE),
            enabled.shortcuts(replaced))
        for (index in 0 until 6) {
            val placed = RatingWidgetLayout.standard.resizeShortcuts(6)
                .setShortcut(Tool.STARS, index, enabled).resizeShortcuts(3)
                .setShortcut(Tool.HISTORY, if (index == 0) 1 else 0, disabled).resizeShortcuts(6)
            assertEquals(Tool.STARS, enabled.shortcuts(placed)[index])
            assertEquals(6, disabled.shortcuts(placed).toSet().size)
            assertFalse(Tool.STARS in disabled.shortcuts(placed))
        }
    }

    @Test
    fun shortcutsSwapAndRememberSecondRow() {
        val signedIn = access(true)
        var layout = RatingWidgetLayout().resizeShortcuts(6).setShortcut(Tool.NEAR, 4, signedIn).setShortcut(Tool.COURSE, 0, signedIn)
        assertEquals(listOf(Tool.COURSE, Tool.LEVEL, Tool.PLATE, Tool.PLAYS, Tool.NEAR, Tool.PROFILE), signedIn.shortcuts(layout))
        layout = layout.resizeShortcuts(3).resizeShortcuts(4).setShortcut(Tool.HISTORY, 5, signedIn)
        assertEquals(listOf(Tool.COURSE, Tool.LEVEL, Tool.PLATE), signedIn.shortcuts(layout))
        layout = layout.setShortcut(Tool.PLAN, 1, signedIn).resizeShortcuts(6)
        assertEquals(listOf(Tool.COURSE, Tool.PLAN, Tool.PLATE, Tool.PLAYS, Tool.NEAR, Tool.PROFILE), signedIn.shortcuts(layout))
        assertEquals(6, signedIn.shortcuts(layout).toSet().size)
        assertEquals(Tool.EXPORT, signedIn.shortcuts(layout.setShortcut(Tool.EXPORT, 1, signedIn))[1])
    }

    @Test
    fun savedPracticeFiltersDoNotPromoteAWidgetOrCreateAGoal() {
        val saved = PracticeQuery.automatic()
        val board = RatingBoard(practice = saved)
        val active = board.activeWidgets()
        assertTrue(active.isEmpty())
        assertTrue(board.waiting.isEmpty)
        val kinds = board.layout.visible(active, true)
        assertEquals(RatingWidgetLayout.standard.visible(emptySet(), true), kinds)
        val input = RatingInput()
        val base = RatingDeckQuery("a/cn", 1, board, input)
        val deck = RatingDeck.project(base, input)
        assertEquals(saved.filterKey, deck.practice?.query?.filterKey)
        assertTrue(deck.cards.isEmpty())
        val row = RatingTileRow.make(kinds, deck.cards, false).single { it.first.kind == PRACTICE }
        assertTrue(row.first.cards.isEmpty())
    }

    @Test
    fun bookingPromotesOnlyNextBelowRatingAndRespectsManualOrder() {
        val layout = RatingWidgetLayout.standard
        val plate = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        val level = ChecklistGoal(false, "13", CheckDisplayMode.SSS)
        val contexts = listOf(emptyList(), listOf(plate), listOf(level), listOf(plate, level))
        for (goals in contexts) {
            val active = RatingBoard(checklists = goals).activeWidgets()
            val before = layout.visible(active, true)
            val board = queuedBoard(goals)
            val booked = board.activeWidgets()
            val after = layout.visible(booked, true)
            assertEquals(listOf(HISTORY, CHANGES, NEXT, SHOWCASE), after.take(4))
            assertEquals(before - NEXT, after - NEXT)
            val sorted = before + NEXT
            val manual = layout.arranging(sorted)
            assertEquals(sorted, manual.visible(booked, true))
            val hidden = manual.hiding(NEXT)
            assertEquals(before, hidden.visible(booked, true))
            assertEquals(sorted, hidden.adding(NEXT).visible(booked, true))
            assertEquals(after, manual.automaticOrder().visible(booked, true))
            assertEquals(before, layout.visible(board.withWaiting(PlayQueue()).activeWidgets(), true))
        }
    }

    @Test
    fun legacyOptionsDoNotSplitGoalsOrOverrideAutomaticPairing() {
        val json = """
            {"added":[],"hidden":[],"order":[],"stackSimilar":false,"expanded":false,"slots":[],
             "widths":{"futureWidget":"paired","plate":"full","history":"full"},"hiddenMembers":["b"]}
        """.trimIndent()
        val layout = lenientJson.decodeFromString<RatingWidgetLayout>(json)
        val cards = listOf("a", "b", "c").map { RatingCard(it, RatingCard.Kind.PLATE, it, "") }
        val kinds = listOf(PLATE, PLATE, LEVEL, NEAR, PLAYS, HISTORY, CHANGES)
        val rows = RatingTileRow.make(kinds, cards, false, layout)
        assertEquals(listOf(PLATE, NEAR, PLAYS, HISTORY), rows.map { it.first.kind })
        assertEquals(listOf(LEVEL, null, null, CHANGES), rows.map { it.second?.kind })
        assertEquals(listOf("a", "c"), rows.first().first.cards.map { it.id })
        assertTrue(rows.first().first.pagesGoals)
        val large = RatingTileRow.make(kinds, cards, true, layout)
        assertEquals(6, large.size)
        assertEquals(listOf("a", "c"), large.first().first.cards.map { it.id })
    }

    private val pagedGoals: List<RatingCard>
        get() {
            val plates = listOf("橙極", "舞極").map { RatingCard(it, RatingCard.Kind.PLATE, it, "") }
            val levels = listOf("LV 13", "LV 13+", "LV 14").map { RatingCard(it, RatingCard.Kind.LEVEL, it, "") }
            return plates + levels
        }

    @Test
    fun goalPagersShareARowAndKeepEachVisibleGroupInOrder() {
        var layout = RatingWidgetLayout.standard.adding(STARS)
        fun rows(kinds: List<RatingWidgetKind>, large: Boolean = false) = RatingTileRow.make(kinds, pagedGoals, large, layout)
        val kinds = listOf(PLATE, LEVEL, NEAR, STARS)
        val compact = rows(kinds)
        assertEquals(listOf(PLATE, NEAR, STARS), compact.map { it.first.kind })
        assertEquals(listOf(LEVEL, null, null), compact.map { it.second?.kind })
        val plate = compact.first().first
        val level = requireNotNull(compact.first().second)
        assertTrue(plate.pagesGoals && level.pagesGoals)
        assertEquals(listOf("橙極", "舞極"), plate.goalHeader.titles)
        val narrow = RatingTile.GoalHeader(listOf("熊舞舞 / 華舞舞", "舞極"), includesMode = false)
        assertEquals("熊舞舞\n華舞舞", narrow.wrappedTitle(0))
        assertEquals("舞極", narrow.wrappedTitle(1))
        assertEquals(listOf("LV 13", "LV 13+", "LV 14"), level.goalHeader.titles)
        assertFalse(plate.goalHeader.allowsTabs(wide = false))
        assertTrue(plate.goalHeader.allowsTabs(wide = true))
        assertFalse(level.goalHeader.allowsTabs(wide = true))
        assertEquals(kinds, rows(kinds, large = true).map { it.first.kind })
        layout = layout.togglingMember("LV 13+").togglingMember("橙極")
        val reversed = rows(listOf(LEVEL, PLATE)).single()
        assertTrue(reversed.first.pagesGoals)
        assertEquals(listOf("LV 13", "LV 14"), reversed.first.goalHeader.titles)
        assertFalse(reversed.first.goalHeader.allowsTabs(wide = false))
        assertTrue(reversed.first.goalHeader.allowsTabs(wide = true))
        assertEquals(listOf("舞極"), reversed.second?.cards?.map { it.id })
        assertEquals(false, reversed.second?.pagesGoals)
    }

    @Test
    fun goalPagersCanSplitRejoinInReverseAndUndo() {
        val layout = dragLayout().hiding(HISTORY).hiding(CHANGES).hiding(NEAR)
        val context = layoutContext(setOf(PLATE, LEVEL), true)
        var draft = RatingLayoutDraft("a/cn", context, layout)
        fun rows() = dragRows(draft.layout, cards = pagedGoals)
        assertEquals(listOf(listOf(PLATE, LEVEL)), rows())
        val split = draft.dropping(pickup(PLATE, rows()), RatingDropTarget.Row(LEVEL))
        draft = draft.applying(split)
        assertTrue(draft.layout.occupiesRow(PLATE))
        assertEquals(listOf(listOf(PLATE), listOf(LEVEL)), rows())
        val join = draft.dropping(pickup(PLATE, rows()), RatingDropTarget.Half(LEVEL, false))
        draft = draft.applying(join)
        assertEquals(listOf(listOf(LEVEL, PLATE)), rows())
        assertEquals(listOf(listOf(LEVEL), listOf(PLATE)), dragRows(join, cards = pagedGoals, large = true))
        assertEquals(join, draft.commit("a/cn"))
        draft = draft.undoing()
        assertEquals(split, draft.layout)
        draft = draft.undoing()
        assertEquals(listOf(listOf(PLATE, LEVEL)), rows())
        assertFalse(draft.isDirty)
    }

    @Test
    fun memberVisibilityIsLocalAndNeverUnfollows() {
        val first = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        val second = ChecklistGoal(true, "舞", CheckDisplayMode.FC)
        var layout = RatingWidgetLayout.standard.togglingMember(second.id)
        val board = RatingBoard().withChecklist(first, true).withChecklist(second, true)
            .withLayout(layout)
        val groups = board.widgetGroups(RatingInput())
        assertEquals(1, board.layout.counts(groups)[PLATE])
        assertEquals(2, RatingWidgetLayout.standard.counts(groups)[PLATE])
        assertEquals(listOf(first, second), board.checklists)
        val cards = listOf(first, second).map { RatingCard(it.id, RatingCard.Kind.PLATE, it.key, "") }
        for (single in listOf(false, true)) {
            val rows = RatingTileRow.make(listOf(PLATE), cards, single, layout)
            assertEquals(listOf(first.id), rows.first().first.cards.map { it.id })
            assertFalse(rows.first().first.pagesGoals)
        }
        layout = layout.togglingMember(first.id)
        assertFalse(layout.visible(setOf(PLATE), true, groups).contains(PLATE))
        layout = layout.adding(PLATE, groups[PLATE].orEmpty())
        assertEquals(2, layout.counts(groups)[PLATE])
        assertEquals(board, Json.decodeFromString<RatingBoard>(Json.encodeToString(board)))
    }

    @Test
    fun previousDemoLayoutsDoNotHideTheSinglePageOrLoseGoals() {
        val legacy = lenientJson.decodeFromString<RatingBoard>("""{"checklists":[],"stars":[],"collapsed":true}""")
        assertNull(legacy.dashboard)
        assertEquals(RatingWidgetLayout.standard, legacy.layout)
        val previous = """
            {"checklists":[],"stars":[],"collapsed":false,"widgetStyle":"arcade",
             "widgets":{"added":[],"hidden":["showcase"],"order":["rating"],"stackSimilar":false,"expanded":false,"slots":[]},
             "widgetVariants":{"arcade":{"added":[],"hidden":["plate"],"order":["practice"],"base":["practice"],"stackSimilar":false,"expanded":false,"slots":["plate","level","plan"]}}}
        """.trimIndent()
        val board = lenientJson.decodeFromString<RatingBoard>(previous)
        assertEquals(RatingWidgetLayout.standard, board.layout)
        assertEquals(5, board.layout.visible(emptySet(), true).size)
        val scope = RatingModules.scope("Example", MaimaiConstants.ServerRegion.CN)
        val layout = board.layout.hiding(HISTORY).setShortcut(Tool.NEAR, 1, access(true))
        val state = RatingModules().update(scope) {
            board.withChecklist(ChecklistGoal(true, "demo", CheckDisplayMode.FC), true)
                .withChecklist(ChecklistGoal(true, "demo", CheckDisplayMode.AP), true)
                .withLayout(layout)
        }
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
        val current = restored.board(scope)
        assertEquals(state, restored)
        assertEquals(2, current.checklists.size)
        assertTrue(current.layout.isHidden(HISTORY))
        assertEquals(Tool.NEAR, access(true).shortcuts(current.layout)[1])
        assertEquals(RatingWidgetLayout.standard, restored.board(RatingModules.scope("Example", MaimaiConstants.ServerRegion.JP)).layout)
        assertEquals(RatingWidgetLayout.standard, restored.board(RatingModules.scope("Other", MaimaiConstants.ServerRegion.CN)).layout)
    }

    @Test
    fun normalizedSlotEqualityAndRetiredBoardPruning() {
        val showcaseJson = """
            {"added":[],"hidden":[],"order":[],"expanded":true,
             "slots":["showcase","course","plan","near","plate","level"]}
        """.trimIndent()
        val bestJson = """
            {"added":[],"hidden":[],"order":[],"expanded":true,
             "slots":["best","course","plan","near","plate","level"]}
        """.trimIndent()
        val legacySlots = lenientJson.decodeFromString<RatingWidgetLayout>(showcaseJson)
        val normalizedSlots = lenientJson.decodeFromString<RatingWidgetLayout>(bestJson)
        assertEquals(normalizedSlots, legacySlots)
        assertEquals(normalizedSlots.hashCode(), legacySlots.hashCode())
        val duplicateShowcase = lenientJson.decodeFromString<RatingWidgetLayout>(
            """{"added":[],"hidden":[],"order":[],"expanded":true,"slots":["showcase","course","best","near","plate","level"]}"""
        )
        val duplicateBest = lenientJson.decodeFromString<RatingWidgetLayout>(
            """{"added":[],"hidden":[],"order":[],"expanded":true,"slots":["best","course","best","near","plate","level"]}"""
        )
        assertEquals(duplicateBest, duplicateShowcase)
        assertEquals(duplicateBest.hashCode(), duplicateShowcase.hashCode())

        val retiredJson = """
            {"checklists":[],"collapsed":false,"widgetStyle":"arcade",
             "widgets":{"added":[],"hidden":["showcase"],"order":["rating"],"expanded":false,"slots":[]},
             "widgetVariants":{"arcade":{"added":[],"hidden":["plate"],"order":["practice"],"expanded":false,"slots":["plate","level","plan"]}}}
        """.trimIndent()
        val retired = lenientJson.decodeFromString<RatingBoard>(retiredJson)
        assertEquals(RatingBoard(), retired)
        assertEquals(RatingBoard().hashCode(), retired.hashCode())
        val scope = RatingModules.scope("Example", MaimaiConstants.ServerRegion.CN)
        val modules = RatingModules().update(scope) { retired }
        assertEquals(RatingModules(), modules)
    }
}
