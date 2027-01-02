import UIKit
import XCTest
@testable import Starfold

final class RatingWidgetLayoutTests: XCTestCase {
    private func access(_ signedIn: Bool, dxEnabled: Bool = true) -> RatingToolAccess {
        RatingToolAccess(signedIn: signedIn, dxEnabled: dxEnabled)
    }

    private func layoutContext(active: Set<RatingWidgetKind>, signedIn: Bool,
                               groups: RatingWidgetGroups = [:]) -> RatingLayoutContext {
        RatingLayoutContext(active: active, access: access(signedIn), groups: groups)
    }

    private func queuedBoard(checklists: [ChecklistGoal] = []) -> RatingBoard {
        let song = SongData(
            basicInfo: .init(artist: "Test", bpm: 120, from: "", genre: "Test", isNew: false, title: "Fixture", version: ""),
            charts: Array(repeating: .init(charter: "", notes: [1, 2, 3, 4]), count: 4),
            ds: [4, 7, 11, 13], oldDs: nil, id: "1", level: ["4", "7", "11", "13"], title: "Fixture", type: "SD"
        )
        var board = RatingBoard(checklists: checklists)
        board.setWaiting(PlayQueue(charts: [ChartRef(song: song, index: 3)]))
        return board
    }

    func testOnlyASufficientVerticalDragCanMinimizeTheBar() {
        var state = AppTabBarState()
        state.scroll(to: 52, hasQuery: false)
        XCTAssertFalse(state.compact)
        state.beginDrag(at: 1)
        state.scroll(to: 2, hasQuery: false)
        XCTAssertFalse(state.compact)
        state.scroll(to: 5, hasQuery: false)
        XCTAssertTrue(state.compact)
        state.endDrag()
        state.scroll(to: 0, hasQuery: false)
        XCTAssertTrue(state.compact, "A relayout is not a reverse drag")
        state.beginDrag(at: 6)
        state.scroll(to: 4, hasQuery: false)
        XCTAssertFalse(state.compact)
    }

    func testShortPanDoesNotCountMomentumOrContentResizingAsADrag() {
        var state = AppTabBarState()
        state.beginDrag(at: 20)
        state.scroll(to: 21, hasQuery: false)
        state.endDrag()
        state.scroll(to: 25, hasQuery: false)
        XCTAssertFalse(state.compact)
    }

    func testQuerySurvivesResultRelayoutAndOnlyExplicitExpansionRevealsTabs() {
        var state = AppTabBarState()
        state.setCompact(true)
        state.beginDrag(at: 10)
        state.scroll(to: 0, hasQuery: true)
        XCTAssertTrue(state.compact)
        state.setCompact(false)
        state.scroll(to: 22, hasQuery: true)
        XCTAssertFalse(state.compact)
        XCTAssertEqual(AppRootTab.allCases.map(\.rawValue), [0, 1, 2])
        XCTAssertEqual(AppRootTab.allCases.map(\.title), ["曲库", "Rating 与查分", "设置与数据"])
    }

    func testDefaultPageHidesEmptyQueueAndDXAndAddingDXSurvivesRelaunch() throws {
        let layout = RatingBoard().layout
        XCTAssertEqual(layout, .standard)
        let expected: [RatingWidgetKind] = [.history, .changes, .showcase, .practice, .shortcuts]
        XCTAssertEqual(layout.visible(active: [], signedIn: true), expected)
        let all = Set(RatingWidgetKind.allCases.filter { $0.isAvailable(signedIn: true) })
        let active = layout.visible(active: all, signedIn: true)
        XCTAssertEqual(active, [.history, .changes, .next, .showcase, .plate, .level, .near, .practice, .shortcuts])
        XCTAssertEqual(all.subtracting(active), [.plays, .stars])
        XCTAssertEqual(all.count, 11)

        let context = layoutContext(active: [], signedIn: true)
        var board = RatingBoard()
        board.layout = context.adding(layout, kind: .stars)
        let restored = try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board))
        XCTAssertEqual(context.visible(restored.layout), [.history, .changes, .showcase, .practice, .stars, .shortcuts])
        XCTAssertEqual(context.hiding(restored.layout, kind: .stars), .standard)
        XCTAssertEqual(layoutContext(active: [], signedIn: false).adding(layout, kind: .stars), layout)
    }

    private func rows(_ layout: RatingWidgetLayout, active: Set<RatingWidgetKind>) -> [[RatingWidgetKind]] {
        RatingTileRow.make(kinds: layout.visible(active: active, signedIn: true), cards: [],
                           singleColumn: false, layout: layout)
            .map { [$0.first.kind, $0.second?.kind].compactMap { $0 } }
    }

    func testAutomaticRowsAppearOnlyWithSomethingToShow() {
        let cases: [(Set<RatingWidgetKind>, [[RatingWidgetKind]])] = [
            ([], [[.history, .changes], [.showcase], [.practice], [.shortcuts]]),
            ([.next], [[.history, .changes], [.next], [.showcase], [.practice], [.shortcuts]]),
            ([.plate], [[.history, .changes], [.showcase], [.plate], [.practice], [.shortcuts]]),
            ([.level], [[.history, .changes], [.showcase], [.level], [.practice], [.shortcuts]]),
            ([.plate, .level], [[.history, .changes], [.showcase], [.plate, .level], [.practice], [.shortcuts]]),
            ([.plate, .near], [[.history, .changes], [.showcase], [.plate], [.near], [.practice], [.shortcuts]]),
            ([.plate, .level, .near],
             [[.history, .changes], [.showcase], [.plate, .level], [.near], [.practice], [.shortcuts]])
        ]
        for (active, expected) in cases { XCTAssertEqual(rows(.standard, active: active), expected) }
        // Hiding the rows between them does not pair trends with a goal.
        let context = layoutContext(active: [.plate], signedIn: true)
        let reduced = context.hiding(context.hiding(.standard, kind: .history), kind: .showcase)
        XCTAssertEqual(rows(reduced, active: [.plate]), [[.changes], [.plate], [.practice], [.shortcuts]])
    }

    func testManualHideWinsOverAutomaticShowUntilAddedAgain() throws {
        let dynamic: Set<RatingWidgetKind> = [.next, .plate, .level, .near]
        let context = layoutContext(active: dynamic, signedIn: true)
        let empty = layoutContext(active: [], signedIn: true)
        let full = context.visible(.standard)
        for kind in dynamic {
            let hidden = context.hiding(.standard, kind: kind)
            XCTAssertTrue(hidden.isHidden(kind))
            XCTAssertEqual(context.visible(hidden), full.filter { $0 != kind })
            XCTAssertEqual(context.visible(hidden.automaticOrder()), full.filter { $0 != kind })
            var board = RatingBoard()
            board.layout = hidden
            let restored = try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board))
            XCTAssertEqual(restored.layout, hidden)
            XCTAssertEqual(context.visible(context.adding(restored.layout, kind: kind)), full)

            // Adding a card with nothing to show keeps it on the page.
            let pinned = empty.adding(.standard, kind: kind)
            XCTAssertNotEqual(pinned, .standard)
            XCTAssertTrue(empty.visible(pinned).contains(kind))
            let saved = try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONEncoder().encode(pinned))
            XCTAssertEqual(saved, pinned)
            XCTAssertFalse(empty.visible(empty.hiding(pinned, kind: kind)).contains(kind))
        }
    }

    func testSortingOtherRowsDoesNotPinDormantCards() {
        let empty = layoutContext(active: [], signedIn: true)
        let sorted = empty.moved(.standard, kind: .shortcuts, to: 0)
        XCTAssertEqual(sorted.visible(active: [], signedIn: true), empty.visible(sorted))
        XCTAssertEqual(sorted.visible(active: [.next, .plate, .level, .near], signedIn: true),
                       empty.visible(sorted) + [.next, .plate, .level, .near])
    }

    func testFrequentPlaysIsOptIn() throws {
        let context = layoutContext(active: [], signedIn: true)
        XCTAssertTrue(RatingWidgetLayout.standard.isHidden(.plays))
        let added = context.adding(.standard, kind: .plays)
        XCTAssertEqual(context.visible(added), [.history, .changes, .showcase, .practice, .plays, .shortcuts])
        let saved = try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONEncoder().encode(added))
        XCTAssertEqual(saved, added)
        XCTAssertEqual(context.hiding(saved, kind: .plays), .standard)
        XCTAssertEqual(layoutContext(active: [], signedIn: false).adding(.standard, kind: .plays), .standard)
    }

    func testShortcutsDefaultToSixAndRememberThree() throws {
        XCTAssertEqual(access(true).shortcuts(.standard), [.plate, .level, .course, .plays, .calculator, .profile])
        XCTAssertEqual(access(false).shortcuts(.standard), [.practice, .calculator, .course, .plate, .level, .profile])
        var layout = RatingWidgetLayout.standard
        layout.resizeShortcuts(3)
        XCTAssertNotEqual(layout, .standard)
        XCTAssertEqual(access(true).shortcuts(layout), [.plate, .level, .course])
        let saved = try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONEncoder().encode(layout))
        XCTAssertEqual(saved, layout)
        layout.resizeShortcuts(6)
        XCTAssertEqual(layout, .standard)
    }

    func testDistanceCandidateIsPreparedBeforeItsCardIsVisible() {
        let base = RatingDeckQuery(scope: "a/cn", revision: 1, board: RatingBoard(), input: RatingInput())
        XCTAssertFalse(RatingTileRequest(base: base, kinds: []).near)
        XCTAssertTrue(RatingTileRequest(base: base, kinds: [], includesNear: true).near)
        XCTAssertEqual(RatingBoard().activeWidgets(hasNear: true), [.near])
    }

    func testQueueVisibilityAndManualChoiceSurviveEditsAndRelaunch() throws {
        let standard = RatingWidgetLayout.standard
        for signedIn in [true, false] {
            let empty = layoutContext(active: [], signedIn: signedIn)
            let filled = layoutContext(active: queuedBoard().activeWidgets(), signedIn: signedIn)
            let defaults = empty.visible(standard)
            XCTAssertFalse(defaults.contains(.next))
            var queued = defaults
            queued.insert(.next, at: signedIn ? 2 : 0)
            XCTAssertEqual(filled.visible(standard), queued)
            let moved = empty.moved(standard, kind: .shortcuts, to: 0)
            XCTAssertFalse(empty.visible(moved).contains(.next))
            XCTAssertEqual(filled.visible(moved), empty.visible(moved) + [.next])
            XCTAssertEqual(moved.automaticOrder(), standard)

            let added = empty.adding(standard, kind: .next)
            XCTAssertNotEqual(added, standard)
            XCTAssertEqual(empty.visible(added).filter { $0 == .next }.count, 1)
            XCTAssertEqual(filled.visible(added), queued)
            var board = RatingBoard()
            board.layout = added
            let restored = try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board))
            XCTAssertEqual(restored.layout, added)
            XCTAssertEqual(empty.visible(restored.layout), empty.visible(added))
            let ordered = empty.moved(added, kind: .next, to: 0)
            XCTAssertEqual(empty.visible(ordered), [.next] + defaults)
            XCTAssertEqual(ordered.automaticOrder(), added)
            let hidden = empty.hiding(added, kind: .next)
            XCTAssertEqual(empty.visible(hidden), defaults)
            XCTAssertEqual(filled.visible(hidden), defaults)
            XCTAssertEqual(empty.adding(hidden, kind: .next), added)
        }
        let unresolved = Data(#"{"checklists":[],"stars":[],"playQueue":{"charts":[],"unresolved":["1_3"]}}"#.utf8)
        let board = try JSONDecoder().decode(RatingBoard.self, from: unresolved)
        XCTAssertEqual(board.activeWidgets(), [.next])
        XCTAssertEqual(board.layout.visible(active: board.activeWidgets(), signedIn: true).prefix(3), [.history, .changes, .next])
    }

    func testQueueShortcutCanBeAssignedByGuest() {
        XCTAssertEqual(RatingWidgetKind.next.shortcut, .plan)
        XCTAssertTrue(RatingShortcut.plan.isAvailable(signedIn: false))
        var guest = RatingWidgetLayout.standard
        guest.setShortcut(.plan, at: 1, access: access(false))
        guest.resizeShortcuts(6)
        XCTAssertEqual(access(false).shortcuts(guest), [.practice, .plan, .course, .plate, .level, .profile])
    }

    func testWidgetRoutesMatchTheToolGallery() {
        let widgets = RatingWidgetKind.allCases.filter { $0.isAvailable(signedIn: true) }
        XCTAssertEqual(widgets.filter { $0.shortcut == nil }, [.shortcuts])
        let destinations = widgets.compactMap(\.shortcut)
        XCTAssertEqual(destinations, [.best, .history, .changes, .plays, .near, .plate, .level, .practice, .plan, .stars])
        XCTAssertEqual(RatingWidgetKind.showcase.title, "B50")
        XCTAssertEqual(destinations.map(\.title), ["B50 榜单", "Rating 趋势", "成绩变化", "常玩谱面", "临门一脚",
                                                  "牌子进度", "等级进度", "随便看看", "接下来…", "DX 星级"])
        XCTAssertEqual([RatingShortcut.archive, .profile, .calculator].map(\.title), ["玩家详情", "档案管理", "Rating 计算器"])
        for kind in widgets where kind != .showcase {
            if let tool = kind.shortcut { XCTAssertEqual(kind.title, tool.title) }
        }
    }

    func testGalleryHasNineSignedInToolsAndKeepsAllGuestEntries() {
        let groups = access(true).groups
        XCTAssertEqual(groups.map(\.title), ["练习与推分", "进度与挑战", "查分与工具"])
        XCTAssertEqual(groups.map(\.tools), [[.practice, .plan, .near], [.plate, .level, .course],
                                           [.export, .calculator, .stars]])
        XCTAssertEqual(Set(groups.flatMap(\.tools)).count, 9)
        let guest = [RatingShortcut.profile] + access(false).groups.flatMap(\.tools)
        XCTAssertEqual(guest, [.profile, .practice, .plan, .calculator, .plate, .level, .course])
        XCTAssertEqual(Set(guest), Set(RatingShortcut.allCases.filter { $0.isAvailable(signedIn: false) }))
    }

    func testDXAccessKeepsGalleryRowsFullAndShortcutChoicesComplete() {
        XCTAssertEqual(RatingWidgetKind.near.title, "临门一脚")
        XCTAssertEqual(RatingShortcut.near.title, "临门一脚")
        XCTAssertEqual(RatingWidgetKind.near.rawValue, "near")
        for signedIn in [false, true] {
            let full = access(signedIn)
            for dxEnabled in [false, true] {
                let current = RatingToolAccess(signedIn: signedIn, dxEnabled: dxEnabled)
                for kind in RatingWidgetKind.allCases {
                    XCTAssertEqual(current.allows(kind), kind.isAvailable(signedIn: signedIn) && (dxEnabled || kind != .stars))
                }
                for tool in RatingShortcut.allCases {
                    XCTAssertEqual(current.allows(tool), tool.isAvailable(signedIn: signedIn) && (dxEnabled || tool != .stars))
                }
                let gallery = current.groups
                XCTAssertEqual(gallery.map(\.title), full.groups.map(\.title))
                if signedIn && !dxEnabled {
                    XCTAssertEqual(gallery.map(\.tools), [[.practice, .plan, .near], [.plate, .level, .course],
                                                         [.export, .calculator, .archive]])
                } else {
                    XCTAssertEqual(gallery.map(\.tools), full.groups.map(\.tools))
                }
                let choices = current.shortcutGroups
                XCTAssertEqual(choices.map { $0.tools.count }, signedIn ? [5, dxEnabled ? 5 : 4, 5] : [3, 4])
                let tools = choices.flatMap(\.tools)
                XCTAssertEqual(Set(tools).count, tools.count)
                XCTAssertEqual(Set(tools), Set(RatingShortcut.allCases.filter { current.allows($0) }))
                XCTAssertEqual(current.shortcuts(.standard), full.shortcuts(.standard))
            }
        }
    }

    func testDisablingDXPreservesPlacedWidgetAndPairThroughOtherLayoutEdits() throws {
        let enabled = RatingLayoutContext(active: [.stars], access: .init(signedIn: true, dxEnabled: true))
        let disabled = RatingLayoutContext(active: [.stars], access: .init(signedIn: true, dxEnabled: false))
        var layout = enabled.adding(.standard, kind: .stars)
        layout.arrange([.plate, .level, .stars, .history, .changes])
        layout = enabled.placing(layout, kind: .stars, at: 2, row: .init(first: .stars), preserving: [])
        let original = enabled.visible(layout)
        XCTAssertEqual(original.prefix(3), [.plate, .level, .stars])
        XCTAssertEqual(disabled.visible(layout), original.filter { $0 != .stars })
        XCTAssertEqual(disabled.adding(.standard, kind: .stars), .standard)
        XCTAssertEqual(disabled.hiding(layout, kind: .stars), layout)
        XCTAssertEqual(disabled.moved(layout, kind: .stars, to: 0), layout)

        // Editing history with DX hidden must not discard the row saved for the DX card.
        let edited = disabled.placing(layout, kind: .history, at: 2, row: .init(first: .history),
                                      preserving: [.init(first: .plate, second: .level)])
        let saved = try JSONEncoder().encode(edited)
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains("dxEnabled"))
        let restored = try JSONDecoder().decode(RatingWidgetLayout.self, from: saved)
        XCTAssertTrue(restored.occupiesRow(.history))
        XCTAssertEqual(enabled.visible(restored), original)
        XCTAssertTrue(restored.occupiesRow(.stars))
        let rows = RatingTileRow.make(kinds: enabled.visible(restored), cards: [], singleColumn: false, layout: restored)
        XCTAssertNil(try XCTUnwrap(rows.first { $0.first.kind == .stars }).second)
    }

    func testGuestHasUsableToolsAndCanStillEdit() {
        var guest = RatingWidgetLayout.standard
        let guestAccess = access(false)
        XCTAssertEqual(guest.visible(active: [], signedIn: false), [.practice, .shortcuts])
        XCTAssertEqual(guestAccess.shortcuts(guest), [.practice, .calculator, .course, .plate, .level, .profile])
        guest.resizeShortcuts(3)
        XCTAssertEqual(guestAccess.shortcuts(guest), [.practice, .calculator, .course])
        guest.resizeShortcuts(6)
        guest.setShortcut(.profile, at: 0, access: guestAccess)
        guest.setShortcut(.export, at: 1, access: guestAccess)
        XCTAssertEqual(guestAccess.shortcuts(guest), [.profile, .calculator, .course, .plate, .level, .practice])
        guest.hide(.practice)
        XCTAssertEqual(guest.visible(active: queuedBoard().activeWidgets(), signedIn: false), [.next, .shortcuts])
    }

    func testOnlyVisibleActivitiesArePromotedAndCanBeRestored() {
        var layout = RatingWidgetLayout.standard
        let plate = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        let current = queuedBoard(checklists: [plate]).activeWidgets()
        layout.hide(.plate)
        let rows = layout.visible(active: current, signedIn: true)
        XCTAssertEqual(rows.prefix(4), [.history, .changes, .next, .showcase])
        XCTAssertFalse(rows.contains(.plate))
        layout.add(.plate)
        layout.add(.plate)
        XCTAssertEqual(layout.visible(active: current, signedIn: true).prefix(5),
                       [.history, .changes, .next, .showcase, .plate])
        XCTAssertEqual(layout.visible(active: [], signedIn: true).filter { $0 == .plate }.count, 1)
        XCTAssertFalse(layout.isHidden(.plate))
    }

    func testSortedBoardKeepsThePlayersOrderIncludingRestoredSlots() {
        let context = layoutContext(active: [.plate, .level], signedIn: true)
        var layout = RatingWidgetLayout.standard
        let requested = Array(context.visible(layout).reversed())
        layout.arrange(requested)
        XCTAssertEqual(layout.visible(active: queuedBoard().activeWidgets(), signedIn: true), requested + [.next])
        layout.hide(.plate)
        var reduced = requested.filter { $0 != .plate }
        XCTAssertEqual(context.moved(layout, kind: reduced[0], to: -1), layout)
        XCTAssertEqual(context.moved(layout, kind: .plate, to: 1), layout)
        layout = context.moved(layout, kind: reduced[1], to: 0)
        reduced.swapAt(0, 1)
        XCTAssertEqual(layout.visible(active: [.plate], signedIn: true), reduced)
        layout.add(.plate)
        var restored = requested
        restored.swapAt(0, 1)
        XCTAssertEqual(layout.visible(active: [.plate, .level], signedIn: true), restored)
    }

    func testEveryDragUsesTheFinalVisibleSlotInEitherDirection() {
        let context = layoutContext(active: [.next, .stars], signedIn: true)
        for layout in [RatingWidgetLayout.standard, context.hiding(.standard, kind: .showcase),
                       context.adding(.standard, kind: .stars)] {
            let draft = RatingLayoutDraft(scope: "player", context: context, layout: layout)
            let units = context.visible(layout)
            for kind in units {
                for (index, target) in units.enumerated() {
                    var expected = units.filter { $0 != kind }
                    expected.insert(kind, at: index)
                    let moved = draft.moving(kind, onto: target)
                    XCTAssertEqual(moved, context.moved(layout, kind: kind, to: index))
                    XCTAssertEqual(context.visible(moved), expected)
                    XCTAssertEqual(context.visible(moved).firstIndex(of: kind), index)
                }
            }
        }
    }

    func testFixedHeaderIgnoresLegacyScoreVisibilityAndOrder() throws {
        let context = layoutContext(active: [], signedIn: true)
        func legacy(_ hidden: [String]) throws -> RatingWidgetLayout {
            let json: [String: Any] = [
                "added": [], "hidden": hidden, "order": ["rating", "plate", "best", "showcase", "history"],
                "stackSimilar": false, "joinedScore": false, "expanded": false, "slots": []
            ]
            return try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONSerialization.data(withJSONObject: json))
        }
        let original = try legacy([])
        for layout in [original, try legacy(["rating"]), try legacy(["best"]), try legacy(["rating", "best"])] {
            XCTAssertEqual(layout, original)
            XCTAssertEqual(context.visible(layout).prefix(3), [.plate, .showcase, .history])
        }
        let hidden = try legacy(["rating", "changes"])
        let saved = try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONEncoder().encode(hidden))
        XCTAssertFalse(context.visible(saved).contains(.changes))
        XCTAssertEqual(context.visible(saved), context.visible(hidden))
    }

    func testRetiredOptionsAreIgnoredWithoutChangingLayoutEquality() throws {
        let json = Data(#"""
        {"added":["stars"],"base":["stars"],"hidden":["best","stars"],"order":["best"],
         "stackSimilar":false,"joinedScore":true,"widths":{"history":"full"},"expanded":false,"slots":[]}
        """#.utf8)
        let legacy = try JSONDecoder().decode(RatingWidgetLayout.self, from: json)
        let context = layoutContext(active: [.plate], signedIn: true)
        XCTAssertEqual(legacy, .standard)
        XCTAssertEqual(context.visible(legacy), context.visible(.standard))
        XCTAssertFalse(legacy.hasCustomOrder)
        var draft = RatingLayoutDraft(scope: "a/cn", context: context, layout: legacy)
        draft.apply(.standard)
        XCTAssertFalse(draft.isDirty)
        XCTAssertFalse(draft.canUndo)

        let hidden = context.hiding(legacy, kind: .history)
        let sorted = context.moved(hidden, kind: .plate, to: 0)
        XCTAssertNotEqual(legacy, hidden)
        XCTAssertNotEqual(sorted, hidden)
        XCTAssertEqual(sorted.automaticOrder(), hidden)
        let data = try JSONEncoder().encode(sorted)
        let restored = try JSONDecoder().decode(RatingWidgetLayout.self, from: data)
        XCTAssertEqual(restored, sorted)
        XCTAssertEqual(context.visible(restored).first, .plate)
        XCTAssertFalse(context.visible(restored).contains(.history))
    }

    func testLegacyDuplicateBestShortcutsKeepOtherSlotsInPlace() throws {
        let json = Data(#"""
        {"added":[],"hidden":[],"order":[],"stackSimilar":true,"expanded":true,
         "slots":["showcase","course","best","near","plate","level"]}
        """#.utf8)
        let signedIn = access(true)
        var layout = try JSONDecoder().decode(RatingWidgetLayout.self, from: json)
        XCTAssertEqual(signedIn.shortcuts(layout), [.best, .course, .plays, .near, .plate, .level])
        layout.setShortcut(.best, at: 3, access: signedIn)
        XCTAssertEqual(signedIn.shortcuts(layout), [.near, .course, .plays, .best, .plate, .level])
        XCTAssertEqual(access(false).shortcuts(layout), [.practice, .course, .calculator, .profile, .plate, .level])
    }

    func testAutomaticOrderOnlyClearsSortingAndKeepsHiddenSlotsAndGoalChoices() {
        let context = layoutContext(active: [.plate, .level], signedIn: true,
                                    groups: [.plate: [.init(id: "a", title: "A"), .init(id: "b", title: "B")]])
        let hidden = context.hiding(.standard, kind: .showcase)
        let moved = context.moved(hidden, kind: .plate, to: 0)
        XCTAssertEqual(context.visible(context.adding(moved, kind: .showcase))[2], .showcase)
        var custom = hidden
        custom.toggleMember("b")
        custom.resizeShortcuts(6)
        custom.setShortcut(.history, at: 3, access: access(true))
        custom.resizeShortcuts(3)
        let reordered = context.moved(custom, kind: .level, to: 0)
        XCTAssertTrue(reordered.hasCustomOrder)
        XCTAssertEqual(reordered.automaticOrder(), custom)
        var pinned = reordered
        pinned.add(.plate)
        XCTAssertEqual(context.adding(context.hiding(reordered, kind: .plate), kind: .plate), pinned)
        XCTAssertEqual(context.visible(pinned), context.visible(reordered))
        var none = reordered
        none.toggleMember("a")
        XCTAssertFalse(context.visible(none).contains(.plate))
        XCTAssertEqual(context.adding(none, kind: .plate).counts(context.groups)[.plate], 2)
    }

    func testEmptyBoardIsIntentionalAndResetIsLocal() {
        var board = RatingBoard()
        var layout = board.layout
        let all = Set(RatingWidgetKind.allCases.filter { $0.isAvailable(signedIn: true) })
        for kind in all { layout.hide(kind) }
        board.layout = layout
        XCTAssertTrue(board.layout.visible(active: all, signedIn: true).isEmpty)
        board.layout = .standard
        XCTAssertNil(board.dashboard)
        XCTAssertEqual(board, RatingBoard())
    }

    func testDraftOnlyCommitsChangesToItsOriginalScopeAndUndoesDistinctSteps() {
        let context = layoutContext(active: [], signedIn: true)
        let scope = RatingModules.scope("Example", .cn)
        var draft = RatingLayoutDraft(scope: scope, context: context, layout: .standard)
        draft.undo()
        draft.apply(.standard)
        XCTAssertFalse(draft.canUndo)
        XCTAssertFalse(draft.isDirty)
        XCTAssertNil(draft.commit(for: scope))

        let moved = draft.moving(.history, onto: .showcase)
        draft.apply(moved)
        draft.apply(moved)
        let hidden = context.hiding(moved, kind: .showcase)
        draft.apply(hidden)
        XCTAssertTrue(draft.canUndo)
        XCTAssertTrue(draft.isDirty)
        XCTAssertEqual(draft.commit(for: scope), hidden)
        XCTAssertNil(draft.commit(for: RatingModules.scope("Other", .cn)))
        XCTAssertNil(draft.commit(for: RatingModules.scope("Example", .jp)))
        XCTAssertEqual(draft.original, .standard)

        draft.apply(.standard)
        XCTAssertNil(draft.commit(for: scope))
        draft.undo()
        XCTAssertEqual(draft.layout, hidden)
        draft.undo()
        XCTAssertEqual(draft.layout, moved)
        draft.undo()
        XCTAssertEqual(draft.layout, .standard)
        XCTAssertFalse(draft.canUndo)
        XCTAssertFalse(draft.isDirty)
    }

    @MainActor
    func testCardHoldCanWaitForButtonPressButNeverSharesAScrollPan() {
        let probe = CardReorderGesture.Probe()
        let hold = UILongPressGestureRecognizer()
        let buttonPress = UITapGestureRecognizer()
        let scroll = UIScrollView()
        XCTAssertTrue(probe.gestureRecognizer(hold, shouldRecognizeSimultaneouslyWith: buttonPress))
        XCTAssertFalse(probe.gestureRecognizer(hold, shouldRecognizeSimultaneouslyWith: scroll.panGestureRecognizer))
    }

    @MainActor
    func testStationaryCardHoldYieldsToMotionAndTheGoalSwitcher() {
        XCTAssertEqual(RatingCardHold.editDelay, 0.26)
        XCTAssertGreaterThan(RatingCardHold.browseDelay, RatingCardHold.editDelay)
        XCTAssertEqual(RatingCardHold.movement, 16)
        XCTAssertTrue(RatingCardHold.accepts(editing: false, overSwitcher: false, travel: 0))
        XCTAssertFalse(RatingCardHold.accepts(editing: false, overSwitcher: true, travel: 0))
        XCTAssertTrue(RatingCardHold.accepts(editing: true, overSwitcher: true, travel: 0))
        for travel in [CGSize(width: 16, height: 0), CGSize(width: 0, height: -16), CGSize(width: 12, height: 12)] {
            XCTAssertFalse(RatingCardHold.accepts(editing: false, overSwitcher: false,
                                                  travel: hypot(travel.width, travel.height)))
        }
        let editor = RatingPageEditor()
        editor.start(RatingLayoutDraft(scope: "hold", context: layoutContext(active: [], signedIn: true),
                                       layout: .standard), at: .showcase)
        XCTAssertTrue(editor.acceptsCardGesture)
        editor.library()
        XCTAssertFalse(editor.acceptsCardGesture)
        editor.dismissPanel()
        editor.move(.showcase, onto: .history)
        editor.cancel()
        XCTAssertFalse(editor.acceptsCardGesture)
        editor.prompt = nil
        editor.undo()
        XCTAssertNil(editor.destination)
    }

    private let dragActive: Set<RatingWidgetKind> = [.plate, .level, .near]

    private func dragContext() -> RatingLayoutContext { layoutContext(active: dragActive, signedIn: true) }

    private func dragLayout() -> RatingWidgetLayout {
        var result = RatingWidgetLayout.standard
        for kind in [RatingWidgetKind.showcase, .plays, .practice, .shortcuts] { result.hide(kind) }
        return result
    }

    private func dragRows(_ layout: RatingWidgetLayout, cards: [RatingCard] = [], large: Bool = false) -> [[RatingWidgetKind]] {
        let order = layout.visible(active: dragActive, signedIn: true)
        return RatingTileRow.make(kinds: order, cards: cards, singleColumn: large, layout: layout)
            .map { [$0.first.kind, $0.second?.kind].compactMap { $0 } }
    }

    private func pickup(_ kind: RatingWidgetKind, rows: [[RatingWidgetKind]], rtl: Bool = false,
                        canPair: Bool = true) -> RatingDropSlots {
        var frames: [RatingWidgetKind: CGRect] = [:]
        for (index, row) in rows.enumerated() {
            for (column, item) in row.enumerated() {
                let right = row.count == 2 && (column == 1) != rtl
                frames[item] = CGRect(x: right ? 166 : 0, y: CGFloat(index * 112),
                                      width: row.count == 2 ? 154 : 320, height: 100)
            }
        }
        let source = frames[kind, default: .zero]
        return RatingDropSlots(source: kind, origin: source, anchor: CGPoint(x: source.midX, y: source.midY),
                               frames: frames, pairable: canPair ? Set(frames.keys) : [], rightToLeft: rtl)
    }

    func testRowGapCanChangeOnlyWidthAndBothHalvesRestoreAPair() throws {
        let layout = dragLayout()
        let context = dragContext()
        var draft = RatingLayoutDraft(scope: "a/cn", context: context, layout: layout)
        let slots = pickup(.changes, rows: dragRows(layout))
        let gap = slots.landing(at: CGPoint(x: 244, y: 106), keeping: .original, atBottom: false, tolerance: 8)
        XCTAssertEqual(gap, .row(before: .plate))
        let preview = draft.dropping(slots, at: gap)
        XCTAssertEqual(context.visible(preview), context.visible(layout))
        XCTAssertEqual(dragRows(preview), [[.history], [.changes], [.plate, .level], [.near]])
        XCTAssertTrue(preview.hasCustomOrder)
        XCTAssertEqual(preview.automaticOrder(), layout)
        XCTAssertFalse(draft.canUndo)
        // With an existing order this is purely a width change. It must still be a saveable edit.
        var sorted = layout
        sorted.arrange(context.visible(layout))
        let manual = RatingLayoutDraft(scope: "a/cn", context: context, layout: sorted)
        let resized = manual.dropping(slots, at: gap)
        XCTAssertNotEqual(resized, sorted)
        XCTAssertEqual(context.visible(resized), context.visible(sorted))
        XCTAssertEqual(dragRows(resized), dragRows(preview))
        draft.apply(preview)
        XCTAssertNil(draft.commit(for: "a/jp"))
        let saved = try XCTUnwrap(draft.commit(for: "a/cn"))
        let restored = try JSONDecoder().decode(RatingWidgetLayout.self, from: JSONEncoder().encode(saved))
        XCTAssertEqual(restored, preview)
        XCTAssertEqual(dragRows(restored), dragRows(preview))

        let again = pickup(.changes, rows: dragRows(restored))
        for leading in [true, false] {
            let target = again.landing(at: CGPoint(x: leading ? 60 : 260, y: 50), keeping: .original, atBottom: false, tolerance: 8)
            XCTAssertEqual(target, .half(partner: .history, leading: leading))
            let paired = draft.dropping(again, at: target)
            let pair: [RatingWidgetKind] = leading ? [.changes, .history] : [.history, .changes]
            XCTAssertEqual(dragRows(paired), [pair, [.plate, .level], [.near]])
            XCTAssertFalse(paired.occupiesRow(.changes))
        }
        draft.undo()
        XCTAssertEqual(draft.layout, layout)
        XCTAssertFalse(draft.canUndo)
    }

    func testDragBetweenRowsPreservesNeighboursAndColumnSeamSplitsAPair() {
        let layout = dragLayout()
        let draft = RatingLayoutDraft(scope: "a/cn", context: dragContext(), layout: layout)
        let rows = dragRows(layout)
        func drop(_ kind: RatingWidgetKind, _ x: CGFloat, _ y: CGFloat, bottom: Bool = false) -> [[RatingWidgetKind]] {
            let slots = pickup(kind, rows: rows)
            let landing = slots.landing(at: CGPoint(x: x, y: y), keeping: .original, atBottom: bottom, tolerance: 8)
            return dragRows(draft.dropping(slots, at: landing))
        }
        XCTAssertEqual(drop(.changes, 200, 218), [[.history], [.plate, .level], [.changes], [.near]])
        // The full-width distance card takes another card's place and never joins it.
        XCTAssertEqual(drop(.near, 80, 160), [[.history, .changes], [.near], [.plate, .level]])
        XCTAssertEqual(drop(.near, 240, 160), [[.history, .changes], [.plate], [.near], [.level]])
        XCTAssertEqual(drop(.history, 240, 50), [[.changes, .history], [.plate, .level], [.near]])
        XCTAssertEqual(drop(.near, 160, -2), [[.near], [.history, .changes], [.plate, .level]])
        XCTAssertEqual(drop(.changes, 80, 160, bottom: true), [[.history], [.plate, .level], [.near], [.changes]])
        XCTAssertEqual(drop(.changes, 80, 340), [[.history], [.plate, .level], [.near], [.changes]])
    }

    func testFrozenDropThresholdsAndFullWidthConstraints() {
        let layout = dragLayout()
        let draft = RatingLayoutDraft(scope: "a/cn", context: dragContext(), layout: layout)
        let rows: [[RatingWidgetKind]] = [[.history], [.plate, .level], [.changes]]
        let slots = pickup(.changes, rows: rows)
        let gap = RatingDropTarget.row(before: .plate)
        let seam = RatingDropTarget.row(before: .level)
        XCTAssertEqual(slots.landing(at: CGPoint(x: 68, y: 127), keeping: gap, atBottom: false, tolerance: 8), gap)
        XCTAssertEqual(slots.landing(at: CGPoint(x: 68, y: 137), keeping: gap, atBottom: false, tolerance: 8),
                       .half(partner: .plate, leading: true))
        XCTAssertEqual(slots.landing(at: CGPoint(x: 175, y: 162), keeping: seam, atBottom: false, tolerance: 8), seam)
        XCTAssertEqual(slots.landing(at: slots.anchor, keeping: .row(before: nil), atBottom: true, tolerance: 8), .original)
        XCTAssertEqual(draft.dropping(slots, at: .original), layout)
        XCTAssertEqual(draft.dropping(slots, at: .row(before: .shortcuts)), layout)
        let rtl = pickup(.changes, rows: rows, rtl: true)
        XCTAssertEqual(rtl.landing(at: CGPoint(x: 245, y: 162), keeping: .original, atBottom: false, tolerance: 8),
                       .half(partner: .plate, leading: true))
        let single = pickup(.changes, rows: dragRows(layout, large: true), canPair: false)
        XCTAssertEqual(draft.dropping(single, at: gap), layout)
        let full = pickup(.level, rows: [[.history, .changes], [.practice], [.level]])
        XCTAssertEqual(full.landing(at: CGPoint(x: 260, y: 141), keeping: .original, atBottom: false, tolerance: 8),
                       .row(before: .practice))
        XCTAssertEqual(full.landing(at: CGPoint(x: 260, y: 182), keeping: .original, atBottom: false, tolerance: 8),
                       .row(before: nil))
        let paired = draft.dropping(slots, at: .half(partner: .plate, leading: true))
        let goals = ["a", "b"].map { RatingCard(id: $0, kind: .plate, title: $0, detail: "") }
        XCTAssertTrue(dragRows(paired, cards: goals).contains([.changes, .plate]))
        XCTAssertTrue(dragRows(paired, cards: goals, large: true).allSatisfy { $0.count == 1 })
    }

    @MainActor
    func testDropCommitsOneStepAndIgnoresCancelledOrBlockedGestures() {
        let editor = RatingPageEditor()
        let layout = dragLayout()
        let draft = RatingLayoutDraft(scope: "a/cn", context: dragContext(), layout: layout)
        let slots = pickup(.changes, rows: dragRows(layout))
        let target = RatingDropTarget.row(before: .plate)
        editor.start(draft, at: .changes)
        editor.drop(slots, at: .original)
        XCTAssertFalse(editor.draft?.canUndo ?? true)
        editor.library()
        editor.drop(slots, at: target)
        XCTAssertFalse(editor.draft?.isDirty ?? true)
        editor.dismissPanel()
        editor.drop(slots, at: target)
        XCTAssertEqual(editor.draft?.layout, draft.dropping(slots, at: target))
        XCTAssertEqual(editor.destination, .changes)
        editor.cancel()
        XCTAssertEqual(editor.prompt, .discard)
        editor.prompt = nil
        editor.undo()
        XCTAssertEqual(editor.draft?.layout, layout)
        XCTAssertFalse(editor.draft?.canUndo ?? true)
        editor.cancel()
        XCTAssertFalse(editor.editing)
    }

    func testReturningToPickupCancelsBottomSnapAndTheColumnSeamIsStable() {
        let origin = CGRect(x: 0, y: 0, width: 320, height: 110)
        let frames: [RatingWidgetKind: CGRect] = [
            .level: CGRect(x: 166, y: 122, width: 154, height: 124),
            .plate: CGRect(x: 0, y: 122, width: 154, height: 124), .history: origin
        ]
        let slots = RatingDropSlots(source: .history, origin: origin, anchor: CGPoint(x: 160, y: 35), frames: frames)
        let seam = CGPoint(x: 160, y: 99)
        XCTAssertEqual(slots.target(at: seam, keeping: .history, atBottom: false, tolerance: 8), .plate)
        XCTAssertEqual(slots.target(at: seam, keeping: .level, atBottom: false, tolerance: 8), .level)
        XCTAssertEqual(slots.target(at: CGPoint(x: 182, y: 99), keeping: .plate, atBottom: true, tolerance: 8), .level)
        XCTAssertEqual(slots.target(at: CGPoint(x: 162, y: 38), keeping: .level, atBottom: true, tolerance: 8), .history)
    }

    func testDragThresholdsAreStableWhenCardsHaveDifferentHeights() {
        let frames: [RatingWidgetKind: CGRect] = [
            .history: CGRect(x: 0, y: 0, width: 320, height: 120),
            .showcase: CGRect(x: 0, y: 132, width: 320, height: 350),
            .plate: CGRect(x: 0, y: 494, width: 154, height: 136),
            .level: CGRect(x: 166, y: 494, width: 154, height: 136)
        ]
        let tall = RatingDropSlots(source: .showcase, origin: frames[.showcase, default: .zero],
                                   anchor: CGPoint(x: 112, y: 166), frames: frames)
        func target(_ y: CGFloat, keeping current: RatingWidgetKind = .showcase, bottom: Bool = false) -> RatingWidgetKind {
            tall.target(at: CGPoint(x: 112, y: y), keeping: current, atBottom: bottom, tolerance: 8)
        }
        XCTAssertEqual(target(166), .showcase)
        XCTAssertEqual(target(105), .history)
        XCTAssertEqual(target(230), .plate)
        XCTAssertEqual(target(196, keeping: .plate), .plate)
        XCTAssertEqual(target(170, keeping: .plate), .showcase)
        XCTAssertEqual(target(206, bottom: true), .plate)
        let half = RatingDropSlots(source: .plate, origin: frames[.plate, default: .zero],
                                   anchor: CGPoint(x: 13, y: 540), frames: frames)
        XCTAssertEqual(half.target(at: CGPoint(x: 155, y: 540), keeping: .plate, atBottom: false, tolerance: 8), .level)
    }

    func testDraftRejectsRemovedOrUnavailableDropTargets() {
        let context = layoutContext(active: [], signedIn: true)
        let layout = context.hiding(.standard, kind: .history)
        let draft = RatingLayoutDraft(scope: "example", context: context, layout: layout)
        XCTAssertEqual(draft.position(of: .showcase), 1)
        XCTAssertEqual(draft.position(of: .changes), 0)
        XCTAssertNil(draft.position(of: .history))
        XCTAssertEqual(draft.moving(.history, onto: .showcase), layout)
        XCTAssertEqual(draft.moving(.showcase, onto: .history), layout)
        let guest = layoutContext(active: [], signedIn: false)
        XCTAssertEqual(guest.visible(layout), [.practice, .shortcuts])
        XCTAssertEqual(guest.adding(layout, kind: .history), layout)
        XCTAssertEqual(guest.hiding(layout, kind: .history), layout)
        XCTAssertEqual(guest.visible(guest.moved(layout, kind: .shortcuts, to: 0)), [.shortcuts, .practice])
    }

    @MainActor
    func testEditingKeepsTheAnchorAndOnlyOpensMeaningfulSettings() {
        let members = [RatingWidgetMember(id: "1", title: "橙"), RatingWidgetMember(id: "2", title: "舞")]
        let context = layoutContext(active: [.plate], signedIn: true, groups: [.plate: members])
        let editor = RatingPageEditor()
        editor.start(RatingLayoutDraft(scope: "player", context: context, layout: .standard), at: .showcase)
        XCTAssertEqual(editor.focused, .showcase)
        XCTAssertNil(editor.destination)
        editor.configure(.showcase)
        XCTAssertNil(editor.panel)
        XCTAssertTrue(editor.canConfigure(.shortcuts))
        editor.configure(.plate)
        XCTAssertEqual(editor.panel?.kind, .plate)
        editor.dismissPanel()
        editor.panelDidDismiss()
        XCTAssertNil(editor.destination)
        editor.move(.showcase, onto: .shortcuts)
        XCTAssertEqual(editor.draft.flatMap { context.visible($0.layout).last }, .showcase)
        XCTAssertEqual(editor.destination, .showcase)
        editor.located()
        editor.undo()
        XCTAssertEqual(editor.draft?.layout, RatingWidgetLayout.standard)
        XCTAssertFalse(editor.draft?.canUndo ?? true)
        editor.moveBy(.history, delta: -1)
        XCTAssertNil(editor.destination)
        XCTAssertFalse(editor.draft?.canUndo ?? true)
        editor.moveBy(.history, delta: 1)
        XCTAssertEqual(editor.destination, .history)
        XCTAssertEqual(editor.draft?.position(of: .history), 1)
        editor.located()
        editor.moveBy(.history, delta: -1)
        XCTAssertEqual(editor.destination, .history)
        XCTAssertEqual(editor.draft?.position(of: .history), 0)
        editor.located()
        editor.hide(.history)
        XCTAssertNil(editor.focused)
        XCTAssertNil(editor.destination)
    }

    @MainActor
    func testEmptyLayoutCanRecoverWithoutSavingOrLeakingToAnotherPlayer() {
        let editor = RatingPageEditor()
        let context = layoutContext(active: [], signedIn: true)
        let empty = context.visible(.standard).reduce(RatingWidgetLayout.standard) { context.hiding($0, kind: $1) }
        editor.start(RatingLayoutDraft(scope: "player", context: context, layout: empty), at: nil)
        XCTAssertNotNil(editor.panel)
        editor.apply(context.adding(empty, kind: .showcase))
        editor.locate(.showcase)
        XCTAssertNil(editor.panel)
        XCTAssertNil(editor.draft?.commit(for: "another"))
        editor.cancel()
        XCTAssertEqual(editor.prompt, .discard)
        editor.close()
        editor.panelDidDismiss()
        XCTAssertFalse(editor.editing)
        XCTAssertNil(editor.destination)
        XCTAssertNil(editor.prompt)
    }

    func testOptInDXCardStaysBelowTheAutomaticRows() {
        var layout = RatingWidgetLayout.standard
        layout.add(.stars)
        XCTAssertEqual(layout.visible(active: [.plate, .stars], signedIn: true),
                       [.history, .changes, .showcase, .plate, .practice, .stars, .shortcuts])
    }

    func testDefaultRowsAndLargeTextRetainEveryWidgetInOrder() {
        let kinds = RatingWidgetLayout.standard.visible(active: [.next, .plate, .level, .near], signedIn: true)
        let rows = RatingTileRow.make(kinds: kinds, cards: [], singleColumn: false)
        let rendered = rows.map { [$0.first.kind, $0.second?.kind].compactMap { $0 } }
        XCTAssertEqual(rendered, [[.history, .changes], [.next], [.showcase], [.plate, .level], [.near],
                                  [.practice], [.shortcuts]])
        XCTAssertEqual(rendered.flatMap { $0 }, kinds)
        XCTAssertEqual(Set(rows.map(\.id)).count, rows.count)
        let large = RatingTileRow.make(kinds: kinds, cards: [], singleColumn: true)
        XCTAssertEqual(large.map(\.first.kind), kinds)
        XCTAssertTrue(large.allSatisfy { $0.second == nil })
    }

    func testCustomOrderPacksOnlyCompatibleNeighboursAndLeavesSingletonsFullWidth() {
        let board = queuedBoard()
        var layout = board.layout
        for kind in [RatingWidgetKind.practice, .near, .shortcuts] { layout.hide(kind) }
        layout.add(.plays)
        layout.arrange([.history, .plate, .level, .plays, .changes, .showcase, .next])
        let kinds = layout.visible(active: board.activeWidgets(), signedIn: true)
        let rows = RatingTileRow.make(kinds: kinds, cards: [], singleColumn: false, layout: layout)
        XCTAssertEqual(rows.map { [$0.first.kind, $0.second?.kind].compactMap { $0 } },
                       [[.history, .plate], [.level], [.plays], [.changes], [.showcase], [.next]])
    }

    func testTemporaryDXShortcutReservesBothRowsAndSurvivesUnrelatedEdits() throws {
        let enabled = RatingToolAccess(signedIn: true, dxEnabled: true)
        let disabled = RatingToolAccess(signedIn: true, dxEnabled: false)
        var layout = RatingWidgetLayout.standard
        layout.resizeShortcuts(3)
        layout.setShortcut(.stars, at: 0, access: enabled)
        XCTAssertEqual(disabled.shortcuts(layout), [.archive, .level, .course])
        XCTAssertEqual(enabled.shortcutSwapIndex(.stars, at: 1, in: layout), 0)
        XCTAssertNil(disabled.shortcutSwapIndex(.stars, at: 1, in: layout))
        XCTAssertNil(disabled.shortcutSwapIndex(.archive, at: 1, in: layout))
        XCTAssertNil(disabled.shortcutSwapIndex(.level, at: 1, in: layout))
        XCTAssertNil(disabled.shortcutSwapIndex(.calculator, at: 4, in: layout))
        XCTAssertEqual(disabled.shortcutSwapIndex(.course, at: 0, in: layout), 2)
        let original = layout
        layout.setShortcut(.stars, at: 2, access: disabled)
        layout.setShortcut(.archive, at: 0, access: disabled)
        XCTAssertEqual(layout, original)

        layout.resizeShortcuts(6)
        layout.setShortcut(.archive, at: 4, access: disabled)
        layout.resizeShortcuts(3)
        XCTAssertEqual(disabled.shortcuts(layout), [.plate, .level, .course])
        XCTAssertEqual(disabled.shortcutSwapIndex(.archive, at: 1, in: layout), 4)
        XCTAssertNil(disabled.shortcutSwapIndex(.plate, at: 1, in: layout))
        var swapped = layout
        swapped.setShortcut(.archive, at: 1, access: disabled)
        swapped.resizeShortcuts(6)
        XCTAssertEqual(enabled.shortcuts(swapped), [.stars, .archive, .course, .plays, .level, .profile])
        layout.setShortcut(.course, at: 1, access: disabled)
        layout.setShortcut(.history, at: 4, access: disabled)
        layout.resizeShortcuts(6)
        let saved = try JSONEncoder().encode(layout)
        var restored = try JSONDecoder().decode(RatingWidgetLayout.self, from: saved)
        XCTAssertEqual(disabled.shortcuts(restored), [.plate, .course, .level, .plays, .archive, .profile])
        XCTAssertEqual(enabled.shortcuts(restored), [.stars, .course, .level, .plays, .archive, .profile])

        restored.setShortcut(.course, at: 0, access: disabled)
        XCTAssertEqual(enabled.shortcuts(restored), [.course, .plate, .level, .plays, .archive, .profile])
        for index in 0..<6 {
            var placed = RatingWidgetLayout.standard
            placed.resizeShortcuts(6)
            placed.setShortcut(.stars, at: index, access: enabled)
            placed.resizeShortcuts(3)
            placed.setShortcut(.history, at: index == 0 ? 1 : 0, access: disabled)
            placed.resizeShortcuts(6)
            XCTAssertEqual(enabled.shortcuts(placed)[index], .stars)
            XCTAssertEqual(Set(disabled.shortcuts(placed)).count, 6)
            XCTAssertFalse(disabled.shortcuts(placed).contains(.stars))
        }
    }

    func testShortcutsSwapAndRememberSecondRow() {
        let signedIn = access(true)
        var layout = RatingWidgetLayout()
        layout.resizeShortcuts(6)
        layout.setShortcut(.near, at: 4, access: signedIn)
        layout.setShortcut(.course, at: 0, access: signedIn)
        XCTAssertEqual(signedIn.shortcuts(layout), [.course, .level, .plate, .plays, .near, .profile])
        layout.resizeShortcuts(3)
        layout.resizeShortcuts(4)
        layout.setShortcut(.history, at: 5, access: signedIn)
        XCTAssertEqual(signedIn.shortcuts(layout), [.course, .level, .plate])
        layout.setShortcut(.plan, at: 1, access: signedIn)
        layout.resizeShortcuts(6)
        XCTAssertEqual(signedIn.shortcuts(layout), [.course, .plan, .plate, .plays, .near, .profile])
        XCTAssertEqual(Set(signedIn.shortcuts(layout)).count, 6)
        layout.setShortcut(.export, at: 1, access: signedIn)
        XCTAssertEqual(signedIn.shortcuts(layout)[1], .export)
    }

    func testSavedPracticeFiltersDoNotPromoteAWidgetOrCreateAGoal() throws {
        let saved = PracticeQuery.automatic()
        let board = RatingBoard(practice: saved)
        let active = board.activeWidgets()
        XCTAssertTrue(active.isEmpty)
        XCTAssertTrue(board.waiting.isEmpty)
        let kinds = board.layout.visible(active: active, signedIn: true)
        XCTAssertEqual(kinds, RatingWidgetLayout.standard.visible(active: [], signedIn: true))
        let input = RatingInput()
        let base = RatingDeckQuery(scope: "a/cn", revision: 1, board: board, input: input)
        let deck = RatingDeck.project(base, input: input)
        XCTAssertEqual(deck.practice?.query.filterKey, saved.filterKey)
        XCTAssertTrue(deck.cards.isEmpty)
        let row = try XCTUnwrap(RatingTileRow.make(kinds: kinds, cards: deck.cards, singleColumn: false)
            .first { $0.first.kind == .practice })
        XCTAssertTrue(row.first.cards.isEmpty)
    }

    func testBookingPromotesOnlyNextBelowRatingAndRespectsManualOrder() {
        let layout = RatingWidgetLayout.standard
        let plate = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        let level = ChecklistGoal(isPlate: false, key: "13", mode: .sss)
        let contexts: [[ChecklistGoal]] = [[], [plate], [level], [plate, level]]
        for goals in contexts {
            let active = RatingBoard(checklists: goals).activeWidgets()
            let before = layout.visible(active: active, signedIn: true)
            var board = queuedBoard(checklists: goals)
            let booked = board.activeWidgets()
            let after = layout.visible(active: booked, signedIn: true)
            XCTAssertEqual(after.prefix(4), [.history, .changes, .next, .showcase])
            XCTAssertEqual(after.filter { $0 != .next }, before.filter { $0 != .next })
            var manual = layout
            let sorted = before + [.next]
            manual.arrange(sorted)
            XCTAssertEqual(manual.visible(active: booked, signedIn: true), sorted)
            manual.hide(.next)
            XCTAssertEqual(manual.visible(active: booked, signedIn: true), before)
            manual.add(.next)
            XCTAssertEqual(manual.visible(active: booked, signedIn: true), sorted)
            XCTAssertEqual(manual.automaticOrder().visible(active: booked, signedIn: true), after)
            board.setWaiting(PlayQueue())
            XCTAssertEqual(layout.visible(active: board.activeWidgets(), signedIn: true), before)
        }
    }

    func testLegacyOptionsDoNotSplitGoalsOrOverrideAutomaticPairing() throws {
        let json = Data(#"""
        {"added":[],"hidden":[],"order":[],"stackSimilar":false,"expanded":false,"slots":[],
         "widths":{"futureWidget":"paired","plate":"full","history":"full"},"hiddenMembers":["b"]}
        """#.utf8)
        let layout = try JSONDecoder().decode(RatingWidgetLayout.self, from: json)
        let cards = ["a", "b", "c"].map { RatingCard(id: $0, kind: .plate, title: $0, detail: "") }
        let kinds: [RatingWidgetKind] = [.plate, .plate, .level, .near, .plays, .history, .changes]
        let rows = RatingTileRow.make(kinds: kinds, cards: cards, singleColumn: false, layout: layout)
        XCTAssertEqual(rows.map(\.first.kind), [.plate, .near, .plays, .history])
        XCTAssertEqual(rows.map(\.second?.kind), [.level, nil, nil, .changes])
        XCTAssertEqual(rows.first?.first.cards.map(\.id), ["a", "c"])
        XCTAssertTrue(try XCTUnwrap(rows.first).first.pagesGoals)
        let large = RatingTileRow.make(kinds: kinds, cards: cards, singleColumn: true, layout: layout)
        XCTAssertEqual(large.count, 6)
        XCTAssertEqual(large.first?.first.cards.map(\.id), ["a", "c"])
    }

    private var pagedGoals: [RatingCard] {
        let plates = ["橙極", "舞極"].map { RatingCard(id: $0, kind: .plate, title: $0, detail: "") }
        let levels = ["LV 13", "LV 13+", "LV 14"].map { RatingCard(id: $0, kind: .level, title: $0, detail: "") }
        return plates + levels
    }

    func testGoalPagersShareARowAndKeepEachVisibleGroupInOrder() throws {
        var layout = RatingWidgetLayout.standard
        layout.add(.stars)
        func rows(_ kinds: [RatingWidgetKind], large: Bool = false) -> [RatingTileRow] {
            RatingTileRow.make(kinds: kinds, cards: pagedGoals, singleColumn: large, layout: layout)
        }
        let kinds: [RatingWidgetKind] = [.plate, .level, .near, .stars]
        let compact = rows(kinds)
        XCTAssertEqual(compact.map(\.first.kind), [.plate, .near, .stars])
        XCTAssertEqual(compact.map(\.second?.kind), [.level, nil, nil])
        let plate = try XCTUnwrap(compact.first?.first)
        let level = try XCTUnwrap(compact.first?.second)
        XCTAssertTrue(plate.pagesGoals && level.pagesGoals)
        XCTAssertEqual(plate.goalHeader.titles, ["橙極", "舞極"])
        let narrow = RatingTile.GoalHeader(titles: ["熊舞舞 / 華舞舞", "舞極"], includesMode: false)
        XCTAssertEqual(narrow.wrappedTitle(at: 0), "熊舞舞\n華舞舞")
        XCTAssertEqual(narrow.wrappedTitle(at: 1), "舞極")
        XCTAssertEqual(level.goalHeader.titles, ["LV 13", "LV 13+", "LV 14"])
        XCTAssertFalse(plate.goalHeader.allowsTabs(wide: false))
        XCTAssertTrue(plate.goalHeader.allowsTabs(wide: true))
        XCTAssertFalse(level.goalHeader.allowsTabs(wide: true))
        XCTAssertEqual(rows(kinds, large: true).map(\.first.kind), kinds)
        layout.toggleMember("LV 13+")
        layout.toggleMember("橙極")
        let reversed = try XCTUnwrap(rows([.level, .plate]).first)
        XCTAssertTrue(reversed.first.pagesGoals)
        XCTAssertEqual(reversed.first.goalHeader.titles, ["LV 13", "LV 14"])
        XCTAssertFalse(reversed.first.goalHeader.allowsTabs(wide: false))
        XCTAssertTrue(reversed.first.goalHeader.allowsTabs(wide: true))
        XCTAssertEqual(reversed.second?.cards.map(\.id), ["舞極"])
        XCTAssertEqual(reversed.second?.pagesGoals, false)
    }

    func testGoalPagersCanSplitRejoinInReverseAndUndo() {
        var layout = dragLayout()
        for kind in [RatingWidgetKind.history, .changes, .near] { layout.hide(kind) }
        let context = layoutContext(active: [.plate, .level], signedIn: true)
        var draft = RatingLayoutDraft(scope: "a/cn", context: context, layout: layout)
        func rows() -> [[RatingWidgetKind]] { dragRows(draft.layout, cards: pagedGoals) }
        XCTAssertEqual(rows(), [[.plate, .level]])
        let split = draft.dropping(pickup(.plate, rows: rows()), at: .row(before: .level))
        draft.apply(split)
        XCTAssertTrue(draft.layout.occupiesRow(.plate))
        XCTAssertEqual(rows(), [[.plate], [.level]])
        let join = draft.dropping(pickup(.plate, rows: rows()), at: .half(partner: .level, leading: false))
        draft.apply(join)
        XCTAssertEqual(rows(), [[.level, .plate]])
        XCTAssertEqual(dragRows(join, cards: pagedGoals, large: true), [[.level], [.plate]])
        XCTAssertEqual(draft.commit(for: "a/cn"), join)
        draft.undo()
        XCTAssertEqual(draft.layout, split)
        draft.undo()
        XCTAssertEqual(rows(), [[.plate, .level]])
        XCTAssertFalse(draft.isDirty)
    }

    func testMemberVisibilityIsLocalAndNeverUnfollows() throws {
        var board = RatingBoard()
        let first = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        let second = ChecklistGoal(isPlate: true, key: "舞", mode: .fc)
        board.setChecklist(first, tracked: true)
        board.setChecklist(second, tracked: true)
        let groups = board.widgetGroups(input: .init())
        var layout = RatingWidgetLayout.standard
        layout.toggleMember(second.id)
        board.layout = layout
        XCTAssertEqual(board.layout.counts(groups)[.plate], 1)
        XCTAssertEqual(RatingWidgetLayout.standard.counts(groups)[.plate], 2)
        XCTAssertEqual(board.checklists, [first, second])
        let cards = [first, second].map { RatingCard(id: $0.id, kind: .plate, title: $0.key, detail: "") }
        for single in [false, true] {
            let rows = RatingTileRow.make(kinds: [.plate], cards: cards, singleColumn: single, layout: layout)
            XCTAssertEqual(rows.first?.first.cards.map(\.id), [first.id])
            XCTAssertFalse(try XCTUnwrap(rows.first).first.pagesGoals)
        }
        layout.toggleMember(first.id)
        XCTAssertFalse(layout.visible(active: [.plate], signedIn: true, groups: groups).contains(.plate))
        layout.add(.plate, members: groups[.plate] ?? [])
        XCTAssertEqual(layout.counts(groups)[.plate], 2)
        XCTAssertEqual(try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board)), board)
    }

    func testPreviousDemoLayoutsDoNotHideTheSinglePageOrLoseGoals() throws {
        let old = Data(#"{"checklists":[],"stars":[],"collapsed":true}"#.utf8)
        let legacy = try JSONDecoder().decode(RatingBoard.self, from: old)
        XCTAssertNil(legacy.dashboard)
        XCTAssertEqual(legacy.layout, .standard)

        let previous = Data(#"""
        {"checklists":[],"stars":[],"collapsed":false,"widgetStyle":"arcade",
         "widgets":{"added":[],"hidden":["showcase"],"order":["rating"],"stackSimilar":false,"expanded":false,"slots":[]},
         "widgetVariants":{"arcade":{"added":[],"hidden":["plate"],"order":["practice"],"base":["practice"],"stackSimilar":false,"expanded":false,"slots":["plate","level","plan"]}}}
        """#.utf8)
        let board = try JSONDecoder().decode(RatingBoard.self, from: previous)
        XCTAssertEqual(board.layout, .standard)
        XCTAssertEqual(board.layout.visible(active: [], signedIn: true).count, 5)
        let scope = RatingModules.scope("Example", .cn)
        var state = RatingModules()
        state.update(scope) { saved in
            saved = board
            saved.setChecklist(.init(isPlate: true, key: "demo", mode: .fc), tracked: true)
            saved.setChecklist(.init(isPlate: true, key: "demo", mode: .ap), tracked: true)
            saved.layout.hide(.history)
            saved.layout.setShortcut(.near, at: 1, access: access(true))
        }
        let restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        let current = restored.board(for: scope)
        XCTAssertEqual(restored, state)
        XCTAssertEqual(current.checklists.count, 2)
        XCTAssertTrue(current.layout.isHidden(.history))
        XCTAssertEqual(access(true).shortcuts(current.layout)[1], .near)
        XCTAssertEqual(restored.board(for: RatingModules.scope("Example", .jp)).layout, .standard)
        XCTAssertEqual(restored.board(for: RatingModules.scope("Other", .cn)).layout, .standard)
    }

    func testNormalizedSlotEqualityAndRetiredBoardPruning() throws {
        let showcaseJSON = Data(#"""
        {"added":[],"hidden":[],"order":[],"expanded":true,
         "slots":["showcase","course","plan","near","plate","level"]}
        """#.utf8)
        let bestJSON = Data(#"""
        {"added":[],"hidden":[],"order":[],"expanded":true,
         "slots":["best","course","plan","near","plate","level"]}
        """#.utf8)
        let legacySlots = try JSONDecoder().decode(RatingWidgetLayout.self, from: showcaseJSON)
        let normalizedSlots = try JSONDecoder().decode(RatingWidgetLayout.self, from: bestJSON)
        XCTAssertEqual(legacySlots, normalizedSlots)
        let duplicateShowcase = Data(#"""
        {"added":[],"hidden":[],"order":[],"expanded":true,
         "slots":["showcase","course","best","near","plate","level"]}
        """#.utf8)
        let duplicateBest = Data(#"""
        {"added":[],"hidden":[],"order":[],"expanded":true,
         "slots":["best","course","best","near","plate","level"]}
        """#.utf8)
        XCTAssertEqual(
            try JSONDecoder().decode(RatingWidgetLayout.self, from: duplicateShowcase),
            try JSONDecoder().decode(RatingWidgetLayout.self, from: duplicateBest)
        )

        let retiredJSON = Data(#"""
        {"checklists":[],"collapsed":false,"widgetStyle":"arcade",
         "widgets":{"added":[],"hidden":["showcase"],"order":["rating"],"expanded":false,"slots":[]},
         "widgetVariants":{"arcade":{"added":[],"hidden":["plate"],"order":["practice"],"expanded":false,"slots":["plate","level","plan"]}}}
        """#.utf8)
        let retired = try JSONDecoder().decode(RatingBoard.self, from: retiredJSON)
        XCTAssertEqual(retired, RatingBoard())
        let scope = RatingModules.scope("Example", .cn)
        var modules = RatingModules()
        modules.update(scope) { $0 = retired }
        XCTAssertEqual(modules, RatingModules())
    }
}
