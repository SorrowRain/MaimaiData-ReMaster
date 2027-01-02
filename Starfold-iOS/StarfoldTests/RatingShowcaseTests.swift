import XCTest
@testable import Starfold

final class RatingShowcaseTests: XCTestCase {
    private func fixture() throws -> RatingInput {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(
            forResource: "chart_tags_v1_sample", withExtension: "json", subdirectory: "shared_test_vectors"
        ))
        let old = [record(1, index: 2), record(1, combo: "fc"), record(1, index: 4, combo: "app"), record(72, combo: "fcp")]
        let current = [record(10001, type: "DX", combo: "ap")]
        return RatingInput(
            songsById: [1: song(1), 10001: song(10001, type: "DX", notes: [1, 2, 3, 0, 4])],
            best50: Best50Summary(b35: old, b15: current),
            tags: try ChartTagIndex(data: Data(contentsOf: url)), hasScores: true
        )
    }

    private func song(_ id: Int, type: String = "SD", notes: [Int] = [1, 2, 3, 4]) -> SongData {
        SongData(
            basicInfo: .init(artist: "", bpm: 120, from: "", genre: "Test", isNew: false, title: "Fixture", version: ""),
            charts: Array(repeating: .init(charter: "", notes: notes), count: 5),
            ds: [5, 11, 11, 13.8, 14], oldDs: nil, id: String(id), level: ["5", "11", "11", "13+", "14"],
            title: "Fixture", type: type
        )
    }

    private func record(_ id: Int, index: Int = 3, type: String = "SD", combo: String = "", title: String = "Fixture") -> ProberRecord {
        ProberRecord(achievements: 100, ds: 13.8, fc: combo, levelIndex: index, songId: id, title: title, type: type)
    }

    func testWallReadsBothCachedGroupsWithoutReorderingOrFiltering() throws {
        let input = try fixture()
        let board = RatingShowcase(input: input)
        XCTAssertEqual(board.items.map(\.entry.record), input.best50.b35 + input.best50.b15)
        XCTAssertEqual(board.items.map(\.entry.rank), [1, 2, 3, 4, 1])
        XCTAssertEqual(board.items.map(\.bucket), [0, 0, 0, 0, 1])
        let item = try XCTUnwrap(board.selection(nil))
        XCTAssertEqual(item.accessibilityLabel, "B35，\(item.entry.accessibilityLabel)")
        XCTAssertEqual(board.selection("removed")?.id, item.id)
        XCTAssertEqual(board.selection(item.id)?.id, item.id)
        XCTAssertEqual(board.region, input.region)
    }

    func testCardBadgeKeepsTheValueAndHandlesMissingLevels() {
        let chart = song(1)
        XCTAssertEqual(DifficultyType.master.ratingLevel(PracticePicker.badge(for: chart, index: 3)), "13.8")
        let level = ArchiveDisplay.level(chart, index: 3)
        XCTAssertEqual(level.text, "MAS 13+")
        XCTAssertEqual(level.difficulty.ratingLevel(level.text), "13+")
        XCTAssertEqual(DifficultyType.remaster.ratingLevel("Re:MAS 14.0"), "14.0")
        XCTAssertEqual(DifficultyType.utagePlayer2.ratingLevel("2P 13"), "13")
        XCTAssertEqual(DifficultyType.utagePlayer2.ratingLevel("2P"), "—")
        XCTAssertEqual(DifficultyType.expert.ratingLevel("EXP"), "—")
        XCTAssertEqual(DifficultyType.basic.ratingLevel("1"), "1")
    }

    func testLevelCardKeepsTheExactLevelSeparateFromItsCondition() {
        let input = RatingInput()
        for level in ["1", "13+"] {
            let goal = ChecklistGoal(isPlate: false, key: level, mode: .fc)
            let tile = RatingCheckTile(goal: goal, progress: .project(goal: goal, input: input), input: input)
            XCTAssertEqual(tile.headline, "LV \(level)")
            XCTAssertEqual(tile.subtitle, "FC")
        }
    }

    func testHitTestingAndAccessibleTraversalSkipUnfilledSlots() throws {
        XCTAssertFalse(RatingShowcase.isSweep(dx: 2, dy: 30))
        XCTAssertFalse(RatingShowcase.isSweep(dx: -12, dy: -12))
        XCTAssertTrue(RatingShowcase.isSweep(dx: -24, dy: 6))
        let board = RatingShowcase(input: try fixture())
        let first = try XCTUnwrap(board.hit(x: 0.05, y: 0.5))
        let last = try XCTUnwrap(board.hit(x: 0.75, y: 0.5))
        XCTAssertEqual(first.group, "B35")
        XCTAssertEqual(last.group, "B15")
        XCTAssertEqual(first.entry.rank, 1)
        XCTAssertEqual(last.entry.rank, 1)
        XCTAssertTrue(last.accessibilityLabel.hasPrefix("B15，第 1 名，"))
        XCTAssertNil(board.hit(x: 0.5, y: 0.5))
        XCTAssertNil(board.hit(x: 1, y: 0))
        XCTAssertNil(board.hit(x: -0.01, y: 1))
        XCTAssertNil(board.hit(x: .nan, y: 0.5))
        XCTAssertEqual(board.selection(last.id, step: 1)?.id, first.id)
        XCTAssertEqual(board.selection(first.id, step: -1)?.id, last.id)
    }

    func testFullGridAndSingleBucketHaveNoInventedCovers() {
        let old = (1...35).map { record($0) }
        let current = (36...50).map { record($0) }
        var input = RatingInput(best50: .init(b35: old, b15: current), hasScores: true)
        let board = RatingShowcase(input: input)
        XCTAssertEqual(board.lines, 5)
        XCTAssertEqual(board.wall.count, 50)
        XCTAssertEqual(board.wall[40]?.entry.rank, 29)
        XCTAssertEqual(board.wall[46]?.entry.rank, 35)
        XCTAssertEqual(board.wall[49]?.entry.rank, 15)
        input.best50 = .init(b35: old, b15: [])
        let legacy = RatingShowcase(input: input)
        XCTAssertEqual(legacy.columns, 7)
        XCTAssertEqual(legacy.selection(nil)?.entry.rank, 1)
        XCTAssertEqual(legacy.selection(nil, step: -1)?.entry.rank, 35)
        XCTAssertEqual(legacy.selection(nil)?.group, "B35")
        input.best50 = .init(b35: [], b15: current)
        let recent = RatingShowcase(input: input)
        XCTAssertEqual(recent.columns, 5)
        XCTAssertEqual(recent.lines, 3)
        XCTAssertEqual(recent.selection(nil)?.entry.rank, 1)
        XCTAssertEqual(recent.selection(nil, step: -1)?.entry.rank, 15)
        XCTAssertEqual(recent.selection(nil)?.group, "B15")
        XCTAssertEqual(recent.items.map(\.entry.record), current)
    }

    func testCatalogConflictAndMissingSnapshotNeverBorrowNavigation() throws {
        var input = try fixture()
        input.songsById[1] = song(1, notes: [1, 2, 4, 3])
        input.best50 = .init(b35: [record(1), record(1, index: 4, title: "Old name")],
                            b15: [record(10001, type: "SD")])
        let board = RatingShowcase(input: input)
        XCTAssertEqual(board.items.compactMap { $0.entry.song?.id }, ["1"])
        input.catalogReady = false
        XCTAssertTrue(RatingShowcase(input: input).wall.isEmpty)
        input.catalogReady = true
        input.hasScores = false
        let empty = RatingShowcase(input: input)
        XCTAssertTrue(empty.items.isEmpty)
        XCTAssertNil(empty.hit(x: 0, y: 0))
    }
}
