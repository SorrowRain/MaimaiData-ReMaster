import XCTest
@testable import Starfold

final class RatingModulesTests: XCTestCase {
    private func track(_ id: Int = 12, type: String = "SD", title: String = "Sample") -> SongData {
        SongData(
            basicInfo: .init(artist: "Test", bpm: 158, from: "", genre: "Test", isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "", notes: [100, 20, 10, 4]), count: 4),
            ds: [4, 7, 11.5, 13.0], oldDs: nil, id: String(id), level: ["4", "7", "11", "13"],
            title: title, type: type
        )
    }

    func testIndependentPlansAndOneTimeInheritance() throws {
        var state = RatingModules()
        state.inherit(profiles: ["A", "b"], pinned: ["12_3"], excluded: ["12_3", "12_2"])
        XCTAssertEqual(state.plan(for: "a").excluded, ["12_2"])
        XCTAssertEqual(state.plan(for: "b").pinned, ["12_3"])
        state.updatePlan("A") { $0.set(.excluded, key: "12_3") }
        XCTAssertTrue(state.plan(for: "a").pinned.isEmpty)
        XCTAssertEqual(state.plan(for: "B").pinned, ["12_3"])
        state.updatePlan("a") { $0 = .init() }
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.inherit(profiles: ["a", "b", "c"], pinned: ["12_3"], excluded: [])
        XCTAssertEqual(restored.plan(for: "a"), .init())
        XCTAssertEqual(restored.plan(for: "c"), .init())
        XCTAssertEqual(restored.plan(for: nil), .init())
        XCTAssertNil(RatingModules.restore(Data("broken".utf8)))
    }

    func testGuestTransferCanResumeOnlyForTheIntendedProfileAfterRestart() throws {
        let guest = RatingModules.scope(nil, .cn)
        let account = RatingModules.scope("A", .cn)
        let ref = ChartRef(song: track(), index: 3)
        var state = RatingModules()
        state.update(guest) { $0.setWaiting(PlayQueue(charts: [ref])) }
        state.prepareGuestQueue(for: "A", region: .cn)
        let bytes = try JSONEncoder().encode(state)
        var resumed = try XCTUnwrap(RatingModules.restore(bytes))
        XCTAssertEqual(resumed.board(for: guest).waiting.charts, [ref])
        resumed.finishGuestQueue(profiles: ["a"])
        XCTAssertEqual(resumed.board(for: account).waiting.charts, [ref])
        XCTAssertTrue(resumed.board(for: guest).waiting.isEmpty)
        resumed.update(account) { $0.setWaiting(PlayQueue()) }
        resumed.finishGuestQueue(profiles: ["A"])
        XCTAssertTrue(resumed.board(for: account).waiting.isEmpty)

        for profiles in [[], ["B"]] {
            var cancelled = try XCTUnwrap(RatingModules.restore(bytes))
            cancelled.finishGuestQueue(profiles: profiles)
            cancelled.finishGuestQueue(profiles: ["A"])
            XCTAssertEqual(cancelled.board(for: guest).waiting.charts, [ref])
            XCTAssertTrue(cancelled.board(for: account).waiting.isEmpty)
        }
        state.forget("a")
        state.finishGuestQueue(profiles: ["A"])
        XCTAssertEqual(state.board(for: guest).waiting.charts, [ref])
    }

    func testGuestQueueTransfersOnFirstBindingOnlyInTheBoundRegion() throws {
        let guest = RatingModules.scope(nil, .cn)
        let guestJP = RatingModules.scope(nil, .jp)
        let cn = RatingModules.scope("A", .cn)
        let jp = RatingModules.scope("A", .jp)
        let other = RatingModules.scope("B", .cn)
        let red = ChartRef(song: track(), index: 2)
        let purple = ChartRef(song: track(), index: 3)
        let another = ChartRef(song: track(13), index: 3)
        let first = ChartRef(song: track(14), index: 3)
        let practice = PracticeQuery(level: "11", index: 2)
        var state = RatingModules()
        state.inherit(profiles: [], pinned: ["12_3"], excluded: ["12_2"])
        state.update(guest) {
            $0.setPractice(practice)
            $0.setWaiting(PlayQueue(charts: [another, purple, red], unresolved: ["99_3", "14_3"]))
        }
        state.update(guestJP) { $0.setWaiting(PlayQueue(charts: [red])) }
        state.update(cn) { $0.setWaiting(PlayQueue(charts: [first, purple])) }
        state.adoptGuestQueue(for: "A", region: .cn)
        XCTAssertEqual(state.board(for: cn).waiting.charts, [first, purple, another, red])
        XCTAssertEqual(state.board(for: cn).waiting.unresolved, ["99_3"])
        XCTAssertTrue(state.board(for: guest).waiting.isEmpty)
        XCTAssertEqual(state.board(for: guest).practice, practice)
        XCTAssertNil(state.board(for: cn).practice)
        XCTAssertEqual(state.board(for: guestJP).waiting.charts, [red])
        XCTAssertTrue(state.board(for: jp).waiting.isEmpty)
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.inherit(profiles: ["A", "B"], pinned: ["12_3"], excluded: ["12_2"])
        restored.adoptGuestQueue(for: "B", region: .cn)
        XCTAssertEqual(restored, state)
        XCTAssertEqual(restored.plan(for: "a"), .init())
        XCTAssertEqual(restored.plan(for: "b"), .init())
        XCTAssertTrue(restored.board(for: other).waiting.isEmpty)
    }

    func testLegacyGuestBookmarkStaysInItsRegionUntilAdoption() throws {
        let cn = RatingModules.scope(nil, .cn)
        let jp = RatingModules.scope(nil, .jp)
        let player = RatingModules.scope("A", .jp)
        let chart = ChartRef(song: track(), index: 2)
        var state = RatingModules()
        state.update(jp) { $0 = RatingBoard(next: chart) }
        state.upgradeQueues(region: .cn, songsById: [12: track(title: "Different edition")])
        XCTAssertTrue(state.board(for: cn).waiting.isEmpty)
        state.upgradeQueues(region: .jp, songsById: [:])
        XCTAssertNil(state.board(for: jp).next)
        XCTAssertEqual(state.board(for: jp).waiting.charts, [chart])
        state.adoptGuestQueue(for: "A", region: .jp)
        let restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        XCTAssertEqual(restored.board(for: player).waiting.charts, [chart])
        XCTAssertTrue(restored.board(for: jp).waiting.isEmpty)
        XCTAssertTrue(restored.board(for: RatingModules.scope("A", .cn)).waiting.isEmpty)
    }

    func testIntentSurvivesRestartAndDuplicatesButNotRemoval() throws {
        let ref = ChartRef(song: track(), index: 3)
        let other = ChartRef(song: track(type: "DX"), index: 3)
        let choices: [PlayIntent] = [.goal(.fc), .goal(.sss), .goal(.ap), .goal(.fsd), .goal(.clear),
                                     .grade("SSS+"), .dx(5), .pushGrade("SS+"), .practice]
        for intent in choices {
            var queue = PlayQueue()
            queue.set(true, chart: ref, intent: intent)
            queue.set(true, chart: other, intent: .dx(4))
            queue.set(true, chart: ref, intent: .goal(.ap))
            queue.set(true, chart: ref)
            var board = RatingBoard()
            board.setWaiting(queue)
            var saved = try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board)).waiting
            XCTAssertEqual(saved.charts, [other, ref])
            XCTAssertEqual(saved.intent(for: ref), intent)
            XCTAssertEqual(saved.intent(for: other), .dx(4))
            saved.set(false, chart: ref, intent: .practice)
            XCTAssertNil(saved.intent(for: ref))
            saved.set(true, chart: ref)
            XCTAssertNil(saved.intent(for: ref))
            saved.set(false, chart: ref)
            saved.set(true, chart: ref, intent: .grade("SSS"))
            XCTAssertEqual(saved.intent(for: ref), .grade("SSS"))
            XCTAssertEqual(saved.intent(for: other), .dx(4))
        }
    }

    func testGuestMergeAndLegacyBindingOnlyFillMissingIntents() throws {
        let player = RatingModules.scope("A", .cn)
        let guest = RatingModules.scope(nil, .cn)
        let red = ChartRef(song: track(), index: 2)
        let purple = ChartRef(song: track(), index: 3)
        let other = ChartRef(song: track(13), index: 3)
        let legacy = ChartRef(song: track(14), index: 2)
        var account = PlayQueue(charts: [purple])
        account.set(true, chart: red, intent: .goal(.fc))
        var imported = PlayQueue()
        imported.set(true, chart: other, intent: .practice)
        imported.set(true, chart: purple, intent: .dx(4))
        imported.set(true, chart: red, intent: .pushGrade("SS"))
        var state = RatingModules()
        state.inherit(profiles: ["a"], pinned: ["12_3", "14_2"], excluded: [])
        state.update(player) { $0.setWaiting(account) }
        state.update(guest) { $0.setWaiting(imported) }
        state.prepareGuestQueue(for: "A", region: .cn)
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.finishGuestQueue(profiles: ["a"])
        restored.upgradeQueues(region: .cn, songsById: [12: track(), 14: track(14)])
        let saved = restored.board(for: player).waiting
        XCTAssertEqual(saved.charts, [red, purple, other, legacy])
        XCTAssertEqual(saved.intent(for: red), .goal(.fc))
        XCTAssertEqual(saved.intent(for: purple), .dx(4))
        XCTAssertEqual(saved.intent(for: other), .practice)
        XCTAssertNil(saved.intent(for: legacy))
        XCTAssertTrue(restored.board(for: guest).waiting.isEmpty)
        XCTAssertNil(restored.board(for: RatingModules.scope("a", .jp)).waiting.intent(for: purple))
    }

    func testBadIntentMetadataCannotEraseTheQueueOrAttachToAnotherChart() throws {
        let red = ChartRef(song: track(), index: 2)
        let purple = ChartRef(song: track(), index: 3)
        let old = ChartRef(song: track(title: "Previous"), index: 3)
        func encoded(_ chart: ChartRef) throws -> String {
            String(decoding: try JSONEncoder().encode(chart), as: UTF8.self)
        }
        let a = try encoded(red)
        let b = try encoded(purple)
        let c = try encoded(old)
        let scope = RatingModules.scope("a", .cn)
        func restore(_ extra: String) throws -> PlayQueue {
            let text = """
            {"inherited":true,"plans":{},"boards":{"\(scope)":{"checklists":[],"stars":[],
             "playQueue":{"charts":[\(a),\(b),\(a)],"unresolved":["14_2"]\(extra)}}}}
            """
            return try XCTUnwrap(RatingModules.restore(Data(text.utf8))).board(for: scope).waiting
        }
        let original = try restore("")
        XCTAssertEqual(original.charts, [red, purple])
        XCTAssertNil(original.intent(for: red))
        XCTAssertEqual(try restore(",\"intents\":true"), original)
        let dirty = try restore("""
        ,"intents":[null,42,{"chart":{},"intent":"practice"},{"chart":\(a),"intent":"future"},
          {"chart":\(b),"intent":"dx:6"},{"chart":\(b),"intent":"pushGrade:SSSS"},
          {"chart":\(c),"intent":"goal:FC"},{"chart":\(a),"intent":"grade:SSS+"},{"chart":\(a),"intent":"push"}]
        """)
        XCTAssertEqual(dirty.charts, original.charts)
        XCTAssertEqual(dirty.unresolved, original.unresolved)
        XCTAssertEqual(dirty.intent(for: red), .grade("SSS+"))
        XCTAssertNil(dirty.intent(for: purple))
        XCTAssertNil(dirty.intent(for: old))
    }

    func testQueueKeepsExactChartsNewestFirstAndRemovesOnlyTheRequestedColor() throws {
        let red = ChartRef(song: track(), index: 2)
        let purple = ChartRef(song: track(), index: 3)
        let other = ChartRef(song: track(13), index: 3)
        var queue = PlayQueue()
        for chart in [red, purple, other, red] { queue.set(true, chart: chart) }
        XCTAssertEqual(queue.count, 3)
        XCTAssertEqual(queue.charts, [other, purple, red])
        queue.set(false, chart: ChartRef(song: track(type: "DX"), index: 3))
        queue.set(false, chart: ChartRef(song: track(title: "Renamed"), index: 3))
        XCTAssertEqual(queue.count, 3)
        queue.set(false, chart: purple)
        queue.set(false, chart: purple)
        XCTAssertEqual(queue.charts, [other, red])
        queue.set(true, chart: purple)
        XCTAssertEqual(queue.charts, [purple, other, red])
        var board = RatingBoard()
        board.setWaiting(queue)
        let restored = try JSONDecoder().decode(RatingBoard.self, from: JSONEncoder().encode(board))
        XCTAssertEqual(restored.waiting, queue)
        XCTAssertEqual(restored.activeWidgets(), [.next])
        board.setWaiting(PlayQueue())
        XCTAssertEqual(board, RatingBoard())
        XCTAssertTrue(board.activeWidgets().isEmpty)
    }

    func testLegacyPinsSeedEachRegionOnceAndOnlyResolveAgainstItsOwnCatalog() throws {
        let cn = RatingModules.scope("A", .cn)
        let intl = RatingModules.scope("a", .intl)
        let jp = RatingModules.scope("A", .jp)
        let other = RatingModules.scope("B", .cn)
        let first = ChartRef(song: track(13), index: 2)
        let red = ChartRef(song: track(), index: 2)
        let purple = ChartRef(song: track(), index: 3)
        let old = """
        {"inherited":true,"plans":{"a":{"pinned":["12_3","12_2","13_2","99_3"],"excluded":["14_3"]}},
         "boards":{"\(cn)":{"checklists":[],"stars":[],"next":{"songID":"13","type":"SD","index":2,"title":"Sample"}}}}
        """
        var state = try XCTUnwrap(RatingModules.restore(Data(old.utf8)))
        XCTAssertEqual(state.board(for: cn).waiting.charts, [first])
        state.upgradeQueues(region: .cn, songsById: [12: track(), 13: track(13)])
        let migrated = state.board(for: cn)
        XCTAssertNil(migrated.next)
        XCTAssertEqual(migrated.waiting.charts, [first, red, purple])
        XCTAssertEqual(migrated.waiting.unresolved, ["99_3"])
        XCTAssertEqual(migrated.waiting.count, 4)
        XCTAssertTrue(state.plan(for: "A").pinned.isEmpty)
        XCTAssertEqual(state.plan(for: "A").excluded, ["14_3"])
        XCTAssertTrue(state.board(for: other).waiting.isEmpty)
        for scope in [intl, jp] {
            XCTAssertEqual(state.board(for: scope).waiting.unresolved, ["12_3", "12_2", "13_2", "99_3"])
            XCTAssertTrue(state.board(for: scope).waiting.charts.isEmpty)
        }
        state.update(cn) { board in
            var list = board.waiting
            list.set(false, chart: red)
            list.removeUnresolved("99_3")
            board.setWaiting(list)
        }
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.inherit(profiles: ["A", "B"], pinned: ["12_2", "99_3"], excluded: [])
        restored.upgradeQueues(region: .cn, songsById: [12: track(), 13: track(13), 99: track(99)])
        XCTAssertEqual(restored.board(for: cn).waiting.charts, [first, purple])
        XCTAssertTrue(restored.board(for: cn).waiting.unresolved.isEmpty)
        let imported = track(title: "Overseas")
        restored.upgradeQueues(region: .intl, songsById: [12: imported, 99: track(99)])
        XCTAssertEqual(restored.board(for: intl).waiting.charts, [
            ChartRef(song: imported, index: 2), ChartRef(song: imported, index: 3), ChartRef(song: track(99), index: 3)
        ])
        XCTAssertEqual(restored.board(for: intl).waiting.unresolved, ["13_2"])
        XCTAssertEqual(restored.board(for: jp), state.board(for: jp))
        XCTAssertEqual(restored.board(for: cn), state.board(for: cn))
        XCTAssertTrue(restored.board(for: other).waiting.isEmpty)
    }

    func testColdMigrationDoesNotResurrectAnExplicitlyRemovedLegacyBookmark() throws {
        let cn = RatingModules.scope("A", .cn)
        let chart = ChartRef(song: track(), index: 3)
        var state = RatingModules()
        state.inherit(profiles: ["A"], pinned: ["12_3"], excluded: [])
        state.update(cn) { $0 = RatingBoard(next: chart) }
        state.upgradeQueues(region: .cn, songsById: [:])
        XCTAssertEqual(state.board(for: cn).waiting.count, 1)
        XCTAssertEqual(state.board(for: cn).waiting.charts, [chart])
        state.update(cn) { board in
            var queue = board.waiting
            queue.set(false, chart: chart)
            board.setWaiting(queue)
        }
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.upgradeQueues(region: .cn, songsById: [12: track()])
        XCTAssertTrue(restored.board(for: cn).waiting.isEmpty)
    }

    func testUnknownAndDisabledPinsCanRecoverOrBeRemovedWithoutAffectingExclusions() throws {
        let cn = RatingModules.scope("A", .cn)
        let other = RatingModules.scope("B", .cn)
        var state = RatingModules()
        state.inherit(profiles: ["A", "B"], pinned: ["12_2", "13_3", "012_2", "12_8"], excluded: ["12_3"])
        var disabled = track(13)
        disabled.isDisabled = true
        state.upgradeQueues(region: .cn, songsById: [12: track(), 13: disabled])
        XCTAssertEqual(state.board(for: cn).waiting.unresolved, ["13_3", "012_2", "12_8"])
        let excludedChart = ChartRef(song: track(), index: 3)
        state.update(cn) { board in
            var queue = board.waiting
            queue.removeUnresolved("012_2")
            queue.removeUnresolved("12_8")
            queue.set(true, chart: excludedChart)
            board.setWaiting(queue)
        }
        XCTAssertEqual(state.plan(for: "a").excluded, ["12_3"])
        let before = state.board(for: cn).waiting
        state.updatePlan("A") { $0.set(.none, key: "12_3") }
        XCTAssertEqual(state.board(for: cn).waiting, before)
        XCTAssertEqual(state.plan(for: "B").excluded, ["12_3"])
        var restored = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        restored.upgradeQueues(region: .cn, songsById: [12: track(), 13: track(13)])
        let recovered = restored.board(for: cn).waiting
        XCTAssertEqual(recovered.charts, [excludedChart, ChartRef(song: track(), index: 2), ChartRef(song: track(13), index: 3)])
        XCTAssertTrue(recovered.unresolved.isEmpty)
        XCTAssertEqual(restored.board(for: other).waiting.unresolved, ["012_2", "12_8"])
        XCTAssertFalse(restored.board(for: other).waiting.charts.contains(excludedChart))
        let once = restored
        restored.upgradeQueues(region: .cn, songsById: [12: track(), 13: track(13)])
        XCTAssertEqual(restored, once)
    }

    func testScopeRoundTripDeletionAndGuest() throws {
        let cn = RatingModules.scope("A", .cn)
        let jp = RatingModules.scope("a", .jp)
        let guest = RatingModules.scope(nil, .cn)
        let other = RatingModules.scope("aaa", .cn)
        let ref = ChartRef(song: track(), index: 3)
        let goal = ChecklistGoal(isPlate: true, key: "demo", mode: .fc)
        var state = RatingModules()
        state.update(cn) {
            $0 = RatingBoard()
            $0.setChecklist(goal, tracked: true)
            $0.setChecklist(goal, tracked: true)
            $0.setPractice(PracticeQuery(level: "11", index: 2, batch: 3))
        }
        state.update(guest) { $0.setWaiting(PlayQueue(charts: [ref])) }
        state.update(other) { $0.setWaiting(PlayQueue(charts: [ref])) }
        var decoded = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(state)))
        XCTAssertEqual(decoded, state)
        XCTAssertEqual(decoded.board(for: jp), RatingBoard())
        let board = decoded.board(for: cn)
        XCTAssertEqual(board.practice, PracticeQuery(level: "11", index: 2, batch: 3))
        XCTAssertEqual(board.checklists, [goal])
        XCTAssertEqual(board.selections, [.plate: goal.id])
        decoded.update(jp) { $0.setWaiting(PlayQueue(charts: [ref])) }
        decoded.forget("a")
        XCTAssertEqual(decoded.board(for: cn), RatingBoard())
        XCTAssertEqual(decoded.board(for: jp), RatingBoard())
        XCTAssertEqual(decoded.board(for: other).waiting.charts, [ref])
        decoded.resetProfiles()
        XCTAssertEqual(decoded.board(for: other), RatingBoard())
        XCTAssertEqual(decoded.board(for: guest).waiting.charts, [ref])
    }

    func testGoalSelectionsMigrateIndependentlyAndStayInTheirOwnProfile() throws {
        let plate = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        let otherPlate = ChecklistGoal(isPlate: true, key: "舞", mode: .ap)
        let level = ChecklistGoal(isPlate: false, key: "12", mode: .sss)
        let otherLevel = ChecklistGoal(isPlate: false, key: "13", mode: .ap)
        let goals = [plate, otherPlate, level, otherLevel]
        let a = RatingModules.scope("A", .cn)
        let b = RatingModules.scope("B", .cn)
        let storedGoals = String(decoding: try JSONEncoder().encode(goals), as: UTF8.self)
        let legacy = """
        {"inherited":false,"plans":{},"boards":{
          "\(a)":{"checklists":\(storedGoals),"stars":[],"selectedID":"\(plate.id)","collapsed":true},
          "\(b)":{"checklists":\(storedGoals),"stars":[],"selectedID":"practice"}
        }}
        """
        var state = try XCTUnwrap(RatingModules.restore(Data(legacy.utf8)))
        XCTAssertEqual(state.board(for: a).selections, [.plate: plate.id])
        XCTAssertTrue(state.board(for: b).selections.isEmpty)
        state.update(a) {
            $0.select(level.id)
            XCTAssertEqual($0.selections[.plate], plate.id)
            $0.select(otherPlate.id)
            $0.setPractice(.init(level: "13", index: 3))
            $0.setWaiting(PlayQueue(charts: [ChartRef(song: track(), index: 2)]))
            $0.select("practice")
            $0.select("next")
        }
        state.update(b) {
            $0.select(plate.id)
            $0.select(otherLevel.id)
        }
        let encoded = try JSONEncoder().encode(state)
        XCTAssertFalse(String(decoding: encoded, as: UTF8.self).contains(#""selectedID""#))
        var restored = try XCTUnwrap(RatingModules.restore(encoded))
        XCTAssertEqual(restored.board(for: a).selections, [.plate: otherPlate.id, .level: level.id])
        XCTAssertEqual(restored.board(for: b).selections, [.plate: plate.id, .level: otherLevel.id])
        XCTAssertTrue(restored.board(for: RatingModules.scope("A", .jp)).selections.isEmpty)
        restored.update(a) {
            $0.setChecklist(otherLevel, tracked: false)
            XCTAssertEqual($0.selections[.level], level.id)
            $0.setChecklist(otherPlate, tracked: false)
            $0.setWaiting(PlayQueue())
            $0.setPractice(nil)
        }
        let afterRemoval = try XCTUnwrap(RatingModules.restore(try JSONEncoder().encode(restored)))
        XCTAssertEqual(afterRemoval.board(for: a).checklists, [plate, level])
        XCTAssertEqual(afterRemoval.board(for: a).selections, [.level: level.id])
        XCTAssertEqual(afterRemoval.board(for: b), state.board(for: b))
    }

    func testNeverResolveAnotherEditionOrStaleProfile() {
        let ref = ChartRef(song: track(), index: 3)
        for song in [track(10012), track(type: "DX"), track(title: "Renamed")] {
            XCTAssertNil(ref.resolve(in: RatingInput(songs: [song])))
        }
        XCTAssertNil(ref.resolve(in: RatingInput(songs: [track()], catalogReady: false)))
        let score = ProberRecord(achievements: 99, ds: 13, levelIndex: 3, songId: 12, title: "Sample", type: "SD")
        let input = RatingInput(songs: [track()], recordsByKey: ["12_3": score], hasScores: true)
        XCTAssertEqual(input.record(song: track(), index: 3)?.achievements, 99)
        XCTAssertNil(input.record(song: track(type: "DX"), index: 3))
        XCTAssertNil(RatingInput(recordsByKey: ["12_3": score]).record(song: track(), index: 3))
        XCTAssertNil(ChartRef(song: track(), index: 4).resolve(in: input))
    }

    func testPreparedSectionsAreReusableOnlyForTheSameSnapshot() {
        let song = track()
        let input = RatingInput(songs: [song], songsById: [12: song], hasScores: true)
        func base(_ owner: String = "a/cn", _ revision: Int = 1, _ snapshot: RatingInput? = nil) -> RatingDeckQuery {
            RatingDeckQuery(scope: owner, revision: revision, board: RatingBoard(), input: snapshot ?? input)
        }
        let picker = RatingTileRequest(base: base(), kinds: [.practice, .near])
        let wall = RatingTileRequest(base: base(), kinds: [.showcase], reusing: picker)
        XCTAssertTrue(wall.practice && wall.near && wall.showcase)
        XCTAssertEqual(wall, RatingTileRequest(base: base(), kinds: [.history], reusing: wall))
        var quick = input
        quick.isQuickSync = true
        var excluded = input
        excluded.excluded = ["12_3"]
        var cold = input
        cold.catalogReady = false
        let changed = [base("b/cn"), base("a/jp"), base("a/cn", 2),
                       base("a/cn", 1, quick), base("a/cn", 1, excluded), base("a/cn", 1, cold)]
        for query in changed {
            let request = RatingTileRequest(base: query, kinds: [.history], reusing: wall)
            XCTAssertFalse(request.practice || request.near || request.showcase)
        }
        let prepared = RatingTileData.project(picker, input: input)
        let cursor = PracticeQuery.automatic().nextBatch()
        let next = RatingTileData.project(wall, input: input, draft: cursor, reusing: prepared)
        XCTAssertEqual(next.deck.practice?.query.batch, cursor.batch)
        XCTAssertNotNil(next.showcase)
    }

    func testClearingPracticeDraftRestoresSavedPickerAndLineupFromTheSameSnapshot() {
        let songs = (12...17).map { id -> SongData in
            let base = track(id, title: "Song \(id)")
            return SongData(basicInfo: base.basicInfo, charts: base.charts + [base.charts[3]],
                            ds: [4, 7, 11.5, 12, 13], oldDs: nil, id: base.id, level: ["4", "7", "11", "12", "13"],
                            title: base.title, type: base.type)
        }
        let chart = songs[0].resolvedCharts[2]
        let bucket = LevelCheckDSBucket(ds: chart.ds, items: [LevelCheckChartItem(song: songs[0], chart: chart)])
        let goal = ChecklistGoal(isPlate: false, key: "11", mode: .sss)
        let input = RatingInput(songs: songs, songsById: Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) }),
                                levelBuckets: ["11": [bucket]], hasScores: true)
        let saved = PracticeQuery.automatic()
        let draft = saved.nextBatch()
        let base = RatingDeckQuery(scope: "a/cn", revision: 1, board: RatingBoard(checklists: [goal], practice: saved),
                                   input: input)
        let request = RatingTileRequest(base: base, kinds: [.practice, .level])
        let original = RatingTileData.project(request, input: input)
        let edited = RatingTileData.project(request, input: input, draft: draft, reusing: original)
        let restored = RatingTileData.project(request, input: input, draft: nil, reusing: edited)
        for (data, expected) in [(original, saved), (edited, draft), (restored, saved)] {
            XCTAssertEqual(data.request.base.practice, saved)
            XCTAssertEqual(data.practiceQuery, expected)
            XCTAssertEqual(data.deck.practice?.query.filterKey, expected.filterKey)
            XCTAssertEqual(data.deck.practice?.query.batch, expected.batch)
            XCTAssertEqual(data.deck.practice?.rows.map(\.index), [0, 0, 0])
            XCTAssertEqual(data.lineup[0].rows.map(\.index), [2, 0, 0])
        }
        XCTAssertNotEqual(edited.lineup[0].rows.map(\.ref), original.lineup[0].rows.map(\.ref))
        XCTAssertEqual(restored.lineup[0].rows.map(\.ref), original.lineup[0].rows.map(\.ref))
    }

    func testAddingToQueueKeepsTheVisibleHandUntilTheNextBatch() throws {
        let songs = (12...15).map { track($0, title: "Song \($0)") }
        var input = RatingInput(songs: songs, songsById: Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) }))
        var board = RatingBoard(practice: .automatic())
        func request() -> RatingTileRequest {
            let query = RatingDeckQuery(scope: "a/cn", revision: 1, board: board, input: input)
            return RatingTileRequest(base: query, kinds: [.practice])
        }
        let original = RatingTileData.project(request(), input: input)
        let page = try XCTUnwrap(original.deck.practice)
        let baseline = RatingTileData.project(request(), input: input, draft: page.nextBatch, reusing: original)
        let nextRefs = try XCTUnwrap(baseline.deck.practice).rows.map(\.ref)
        let held = try XCTUnwrap(page.rows.map(\.ref).first { nextRefs.contains($0) })
        board.setWaiting(PlayQueue(charts: [held]))
        input.queued = [held]
        XCTAssertEqual(request(), original.request)
        let unchanged = RatingTileData.project(request(), input: input, reusing: original)
        XCTAssertEqual(unchanged.deck.practice?.rows.map(\.ref), page.rows.map(\.ref))
        let refreshed = RatingTileData.project(request(), input: input, draft: page.nextBatch, reusing: unchanged)
        let visible = try XCTUnwrap(refreshed.deck.practice).rows.map(\.ref)
        XCTAssertEqual(visible.count, 3)
        XCTAssertFalse(visible.contains(held))
    }

    func testDeckProjectsOnceForPagingAndRestoresByStableID() throws {
        let song = track()
        let ref = ChartRef(song: song, index: 2)
        var input = RatingInput(songs: [song], songsById: [12: song], queued: [ref])
        let level = ChecklistGoal(isPlate: false, key: "11", mode: .ap)
        let plate = ChecklistGoal(isPlate: true, key: "lost", mode: .sss)
        var board = RatingBoard(checklists: [level, plate])
        board.setWaiting(PlayQueue(charts: [ref]))
        board.setPractice(.automatic())
        func query() -> RatingDeckQuery {
            RatingDeckQuery(scope: "a/cn", revision: 7, board: board, input: input)
        }
        let initial = query()
        let deck = RatingDeck.project(initial, input: input)
        XCTAssertEqual(deck.cards.map(\.kind), [.plate, .level])
        XCTAssertTrue(board.selections.isEmpty)
        XCTAssertEqual(board.activeWidgets(), [.next, .plate, .level])
        XCTAssertEqual(deck.practice?.query.filterKey, board.practice?.filterKey)
        XCTAssertFalse(try XCTUnwrap(deck.cards.first).complete)
        board.select(plate.id)
        board.select(level.id)
        XCTAssertEqual(board.selections, [.plate: plate.id, .level: level.id])
        XCTAssertEqual(query(), initial)
        board.setWaiting(PlayQueue())
        input.queued = []
        XCTAssertTrue(board.waiting.isEmpty)
        XCTAssertEqual(query(), initial)
        XCTAssertEqual(board.selections, [.plate: plate.id, .level: level.id])
        XCTAssertTrue(RatingDeck.project(initial, input: .init(catalogReady: false)).cards.isEmpty)
    }
}
