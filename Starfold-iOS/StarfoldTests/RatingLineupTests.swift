import XCTest
@testable import Starfold

final class RatingLineupTests: XCTestCase {
    private func song(_ id: Int, title: String? = nil, artist: String = "Artist", type: String = "SD",
                      master: Double = 14.8, disabled: Bool = false, genre: String = "Test",
                      hasRemaster: Bool = true) -> SongData {
        let name = title ?? "Track \(id)"
        let notes = type == "SD" ? [70, 10, 10, 10] : [70, 10, 10, 7, 3]
        let count = hasRemaster ? 5 : 4
        return SongData(
            basicInfo: .init(artist: artist, bpm: 120, from: "A", genre: genre, isNew: false, title: name, version: ""),
            charts: Array(repeating: .init(charter: "", notes: notes), count: count),
            ds: Array([5, 8, 12, master, 14.9].prefix(count)), oldDs: nil, id: String(id),
            level: Array(["5", "8", "12", "14+", "14+"].prefix(count)),
            title: name, type: type, isDisabled: disabled
        )
    }

    private func score(_ id: Int, index: Int = 3, type: String = "SD", value: Double = 98,
                       combo: String = "", dx: Int = 0) -> ProberRecord {
        ProberRecord(achievements: value, ds: 14.8, fc: combo, levelIndex: index,
                     songId: id, title: "Track \(id)", type: type, dxScore: dx)
    }

    private func plate(_ id: String, ids: Set<Int>, remaster: Set<Int> = []) -> PlateCheckScope {
        PlateCheckScope(id: id, title: "\(id) · Test", versionAsset: "maimaidx_2026",
                        rule: .explicitIds(basicToMaster: ids, remaster: remaster), goal: .standard, hasJiangBadge: true)
    }

    private func input(_ songs: [SongData]) -> RatingInput {
        RatingInput(songs: songs, songsById: Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) }),
                    hasScores: true)
    }

    private func query(_ input: RatingInput, _ board: RatingBoard = RatingBoard()) -> RatingDeckQuery {
        RatingDeckQuery(scope: "test", revision: 1, board: board, input: input)
    }

    private func levelLineup(_ songs: [SongData], queued: Set<ChartRef> = []) -> RatingLineup {
        var data = input(songs)
        let items = songs.map { LevelCheckChartItem(song: $0, chart: $0.resolvedCharts[3]) }
        data.levelBuckets = ["14+": [LevelCheckDSBucket(ds: 14.8, items: items)]]
        data.queued = queued
        let board = RatingBoard(checklists: [.init(isPlate: false, key: "14+", mode: .fc)])
        return .make(deck: RatingDeck.project(query(data, board), input: data), input: data)
    }

    func testOnlyArcadeProjectsOverlappingBadgesAndRotatesInALevel() {
        let songs = (1...4).map { song($0) }
        var data = input(songs)
        data.scopes = [plate("橙", ids: [1, 2]), plate("舞", ids: [1, 4])]
        data.recordsByKey = ["4_3": score(4, combo: "fc")]
        let item = LevelCheckChartItem(song: songs[2], chart: songs[2].resolvedCharts[3])
        data.levelBuckets = ["14+": [LevelCheckDSBucket(ds: 14.8, items: [item])]]
        let board = RatingBoard(checklists: [
            .init(isPlate: true, key: "橙", mode: .fc), .init(isPlate: true, key: "舞", mode: .fc),
            .init(isPlate: false, key: "14+", mode: .sss)
        ])
        let hidden = RatingDeck.project(query(data, board), input: data, includePractice: false)
        XCTAssertTrue(hidden.cards.allSatisfy { $0.picks.isEmpty })
        XCTAssertNil(hidden.practice)
        let deck = RatingDeck.project(query(data, board), input: data)
        let lineup = RatingLineup.make(deck: deck, input: data)
        let rows = lineup[0].rows
        XCTAssertEqual(rows.map(\.song.numericId), [1, 3, 2])
        XCTAssertEqual(rows.compactMap(\.goalMode), [.fc, .sss, .fc])
        XCTAssertEqual(rows.compactMap(\.goalCue), ["目标 FC", "目标 SSS", "目标 FC"])
        XCTAssertFalse(lineup.canReroll)
        let visible = board.layout.visible(active: board.activeWidgets(), signedIn: true)
        let request = RatingTileRequest(base: query(data, board), kinds: visible)
        let projected = RatingTileData.project(request, input: data)
        XCTAssertEqual(projected.lineup[0].rows.map(\.ref), rows.map(\.ref))
    }

    func testLegacyStarsDoNotCreateGoalsOrExcludeQuickLookupCandidates() throws {
        let songs = (1...4).map { song($0) }
        var data = input(songs)
        data.queued = [ChartRef(song: songs[3], index: 1)]
        data.recordsByKey = ["1_3": score(1, dx: 290), "2_3": score(2, dx: 291), "3_3": score(3, dx: 301)]
        let raw = #"{"checklists":[],"stars":[{"chart":{"songID":"1","type":"SD","index":3,"title":"Track 1"},"stars":5}]}"#
        var board = try JSONDecoder().decode(RatingBoard.self, from: Data(raw.utf8))
        XCTAssertTrue(board.activeWidgets().isEmpty)
        var waiting = PlayQueue()
        waiting.set(true, chart: ChartRef(song: songs[3], index: 1))
        board.setWaiting(waiting)
        let base = query(data, board)
        XCTAssertEqual(base, query(data))
        XCTAssertEqual(board.activeWidgets(), [.next])
        XCTAssertTrue(board.widgetGroups(input: data).isEmpty)
        let request = RatingTileRequest(base: base, kinds: [.stars, .practice, .next])
        let projected = RatingTileData.project(request, input: data)
        XCTAssertEqual(projected.dx?.song.numericId, 1)
        XCTAssertEqual(projected.dx?.index, 3)
        XCTAssertEqual(projected.dx?.distanceTarget, .five)
        XCTAssertEqual(projected.dx?.note, "距五星还差 1 分")
        XCTAssertTrue(projected.deck.cards.isEmpty)
        XCTAssertTrue(projected.lineup[0].rows.isEmpty)
    }

    func testOnlyIdenticalChartsShareGoalsAndTheQueueDoesNotHideAnotherEdition() {
        let sd = song(1, title: "Same")
        let dx = song(10001, title: "Same", type: "DX")
        let other = song(2, title: "Same", artist: "Other")
        var data = input([sd, dx, other])
        data.scopes = [plate("橙", ids: [1, 2]), plate("舞", ids: [10001], remaster: [10001])]
        let item = LevelCheckChartItem(song: dx, chart: dx.resolvedCharts[4])
        data.levelBuckets = ["14+": [LevelCheckDSBucket(ds: 14.9, items: [item])]]
        let board = RatingBoard(checklists: [
            .init(isPlate: true, key: "橙", mode: .fc), .init(isPlate: true, key: "舞", mode: .sss),
            .init(isPlate: false, key: "14+", mode: .fc)
        ])
        let deck = RatingDeck.project(query(data, board), input: data)
        let sdPurple = ChartRef(song: sd, index: 3)
        let dxPurple = ChartRef(song: dx, index: 3)
        let dxWhite = ChartRef(song: dx, index: 4)
        let distinct = ChartRef(song: other, index: 3)
        let lineup = RatingLineup.make(deck: deck, input: data)
        XCTAssertEqual(lineup[0].rows.map(\.ref), [dxWhite, distinct])
        XCTAssertEqual(lineup[0].rows.first?.goalMode, .sss)
        data.queued = [dxWhite]
        let differentEdition = RatingLineup.make(deck: deck, input: data)
        XCTAssertEqual(differentEdition[0].rows.map(\.ref), [sdPurple, distinct])
        XCTAssertEqual(differentEdition[0].rows.first?.goalMode, .fc)
        let differentDifficulty = lineup.skipping([dxWhite, sdPurple])
        XCTAssertEqual(differentDifficulty[0].rows.map(\.ref), [dxPurple, distinct])
        XCTAssertEqual(differentDifficulty[0].rows.first?.goalMode, .sss)
        XCTAssertEqual(lineup.skipping([sdPurple, dxPurple, dxWhite])[0].rows.map(\.ref), [distinct])
    }

    func testInvalidSlotsScoresAndExcludedOrRetiredChartsNeverEnterTheHand() {
        var snapshot = input((1...12).map { song($0) })
        snapshot.scopes = [plate("橙", ids: Set(1...10), remaster: [11]), plate("舞", ids: [12])]
        snapshot.recordsByKey = ["12_3": score(12, combo: "fc")]
        let board = RatingBoard(checklists: [
            .init(isPlate: true, key: "橙", mode: .fc), .init(isPlate: true, key: "舞", mode: .fc)
        ])
        let deck = RatingDeck.project(query(snapshot, board), input: snapshot)
        XCTAssertEqual(deck.cards.first?.picks.count, 11)
        XCTAssertEqual(deck.cards.last?.complete, true)
        let songs = (1...5).map { song($0) } + [
            song(6, disabled: true), song(7, master: 0), song(8, title: "Replacement"),
            song(9, genre: MaimaiConstants.genreUtage), song(10, type: "?"), song(11, hasRemaster: false), song(12)
        ]
        var data = input(songs)
        data.excluded = ["5_3"]
        data.recordsByKey = ["1_3": score(1, type: "DX"), "2_3": score(2, index: 2), "3_3": score(3, value: .nan)]
        data.best50 = Best50Summary(b35: [score(4, type: "DX")], b15: [])
        XCTAssertTrue(RatingLineup.make(deck: deck, input: data)[0].rows.isEmpty)
        snapshot.catalogReady = false
        XCTAssertTrue(RatingLineup.make(deck: deck, input: snapshot)[0].rows.isEmpty)
    }

    func testFreePracticeFillsOnlyOpenSlotsAndCannotCreateGoals() {
        let songs = (1...4).map { song($0) }
        var data = input(songs)
        data.scopes = [plate("橙", ids: [4])]
        data.recordsByKey = ["1_2": score(1, index: 2, value: 91)]
        let board = RatingBoard(checklists: [.init(isPlate: true, key: "橙", mode: .fc)])
        let practice = PracticeQuery.automatic()
        let deck = RatingDeck.project(query(data, board), input: data, draft: practice)
        let lineup = RatingLineup.make(deck: deck, input: data)
        let rows = lineup[0].rows
        XCTAssertEqual(rows.map(\.song.numericId), [4, 3, 2])
        XCTAssertEqual(rows.map(\.index), [3, 2, 2])
        XCTAssertEqual(rows.compactMap(\.goalCue), ["目标 FC"])
        XCTAssertNil(rows.first?.gainTier)
        XCTAssertTrue(rows.dropFirst().allSatisfy { $0.goalMode == nil && $0.gainTier != nil })
        XCTAssertFalse(lineup.canReroll)
        XCTAssertTrue(RatingLineup.empty[1].rows.isEmpty)
        let noGoals = RatingDeck.project(query(data), input: data, draft: practice)
        XCTAssertTrue(RatingLineup.make(deck: noGoals, input: data)[0].rows.isEmpty)
        data.queued = [ChartRef(song: songs[2], index: 2)]
        XCTAssertEqual(RatingLineup.make(deck: deck, input: data)[0].rows.map(\.song.numericId), [4, 2])
        XCTAssertEqual(lineup.skipping(Set(rows.dropFirst().map(\.ref)))[0].rows.map(\.song.numericId), [4])
        XCTAssertTrue(lineup.skipping([ChartRef(song: songs[3], index: 3)])[0].rows.isEmpty)
    }

    func testShufflingPracticeReusesChecklistCardsAndRefreshesOnlyPracticeAndFill() throws {
        let songs = (1...7).map { song($0) }
        var data = input(songs)
        data.scopes = [plate("橙", ids: [7])]
        data.recordsByKey = ["1_2": score(1, index: 2, value: 91)]
        let goal = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        let initialBoard = RatingBoard(checklists: [goal], practice: .automatic())
        let firstReq = RatingTileRequest(base: query(data, initialBoard), kinds: [.practice, .plate, .showcase])
        let first = RatingTileData.project(firstReq, input: data)
        let nextCursor = try XCTUnwrap(first.deck.practice?.nextBatch)
        XCTAssertNotEqual(nextCursor, .automatic())

        // Mutate the scope in a second input with the same snapshot key: reused checklist cards
        // keep their original projection while the practice page and lineup fill advance.
        var shifted = data
        shifted.scopes = []
        let nextBoard = RatingBoard(checklists: [goal], practice: nextCursor)
        let nextReq = RatingTileRequest(base: query(shifted, nextBoard), kinds: [.practice, .plate], reusing: firstReq)
        XCTAssertTrue(nextReq.showcase)
        let next = RatingTileData.project(nextReq, input: shifted, reusing: first)
        XCTAssertEqual(next.deck.cards.map(\.id), first.deck.cards.map(\.id))
        XCTAssertEqual(next.deck.cards.first?.detail, first.deck.cards.first?.detail)
        XCTAssertNotEqual(next.deck.practice?.rows.map(\.ref), first.deck.practice?.rows.map(\.ref))
        XCTAssertEqual(next.lineup[0].rows.first?.song.numericId, 7)
        XCTAssertNotEqual(next.lineup[0].rows.dropFirst().map(\.ref), first.lineup[0].rows.dropFirst().map(\.ref))
    }

    func testCrossGoalsFollowSavedPriorityAndOnlyPendingGoalsCanWin() {
        let songs = (1...2).map { song($0) }
        var data = input(songs)
        data.scopes = [plate("橙", ids: [1, 2])]
        data.recordsByKey = ["1_3": score(1, value: 99.4)]
        let item = LevelCheckChartItem(song: songs[0], chart: songs[0].resolvedCharts[3])
        data.levelBuckets = ["14+": [LevelCheckDSBucket(ds: 14.8, items: [item])]]
        let board = RatingBoard(checklists: [
            .init(isPlate: true, key: "橙", mode: .fc), .init(isPlate: false, key: "14+", mode: .sss)
        ])
        let deck = RatingDeck.project(query(data, board), input: data)
        let rows = RatingLineup.make(deck: deck, input: data)[0].rows
        XCTAssertEqual(rows.compactMap(\.goalMode), [.fc, .fc])
        var reversed = board
        reversed.checklists.reverse()
        let levelFirst = RatingDeck.project(query(data, reversed), input: data)
        let reordered = RatingLineup.make(deck: levelFirst, input: data)[0].rows
        XCTAssertEqual(reordered.map(\.ref), rows.map(\.ref))
        XCTAssertEqual(reordered.compactMap(\.goalMode), [.sss, .fc])
        XCTAssertEqual(reordered.compactMap(\.goalCue), ["目标 SSS", "目标 FC"])
        data.recordsByKey = ["1_3": score(1, value: 99.4, combo: "fc")]
        let completed = RatingDeck.project(query(data, board), input: data)
        let pending = RatingLineup.make(deck: completed, input: data)[0].rows
        XCTAssertEqual(pending.first { $0.song.numericId == 1 }?.goalMode, .sss)
        XCTAssertEqual(pending.first { $0.song.numericId == 2 }?.goalMode, .fc)
    }

    func testGoalCueNeverBorrowsNamesOrRequirementsFromOtherSources() {
        var data = input([song(1)])
        data.scopes = [plate("current_Demo", ids: [1]), plate("测试 / 复合", ids: [1]), plate("橙", ids: [1])]
        let board = RatingBoard(checklists: [
            .init(isPlate: true, key: "current_Demo", mode: .fc),
            .init(isPlate: true, key: "测试 / 复合", mode: .ap),
            .init(isPlate: true, key: "橙", mode: .fc),
            .init(isPlate: true, key: "橙", mode: .fsd)
        ])
        let deck = RatingDeck.project(query(data, board), input: data)
        let lineup = RatingLineup.make(deck: deck, input: data)
        XCTAssertEqual(lineup[0].rows.first?.goalMode, .fc)
        XCTAssertEqual(lineup[0].rows.first?.goalCue, "目标 FC")
        var reordered = board
        reordered.checklists.reverse()
        let reversed = RatingDeck.project(query(data, reordered), input: data)
        XCTAssertEqual(RatingLineup.make(deck: reversed, input: data)[0].rows.first?.goalCue, "目标 FSD")
    }

    func testQueueChangesDoNotMutateTheVisibleHandAndCanRestoreRemovedEntries() {
        let songs = (1...9).map { song($0) }
        let refs = songs.map { ChartRef(song: $0, index: 3) }
        let original = levelLineup(songs)
        let before = original[0]
        let queued: Set<ChartRef> = [refs[0], refs[3], refs[5]]
        let filtered = original.skipping(queued)
        XCTAssertEqual(original[0].rows.map(\.ref), before.rows.map(\.ref))
        XCTAssertEqual(filtered[before.next].rows.map(\.song.numericId), [5, 7, 8])
        XCTAssertEqual(levelLineup(songs, queued: queued)[0].rows.map(\.ref), filtered[0].rows.map(\.ref))
        for offset in refs.indices {
            let current = filtered[offset]
            let picked = Set(current.rows.map(\.ref))
            XCTAssertEqual(picked.count, 3)
            XCTAssertTrue(picked.isDisjoint(with: queued))
            XCTAssertTrue(picked.isDisjoint(with: filtered[current.next].rows.map(\.ref)))
        }
        let scarce = filtered.skipping(Set(refs.dropLast(2)))
        XCTAssertFalse(scarce.canReroll)
        XCTAssertEqual(scarce[0].rows.map(\.ref), Array(refs.suffix(2)))
        XCTAssertTrue(scarce.skipping(Set(refs))[0].rows.isEmpty)
        XCTAssertEqual(scarce.skipping([])[0].rows.map(\.ref), before.rows.map(\.ref))
    }

    func testQueuedFirstSongPreservesTheCursorForTheFollowingHand() {
        let songs = (1...7).map { song($0) }
        let lineup = levelLineup(songs, queued: [ChartRef(song: songs[0], index: 3)])
        XCTAssertEqual(lineup[0].rows.map(\.song.numericId), [2, 3, 4])
        let next = lineup[0].next
        XCTAssertEqual(next, 4)
        XCTAssertEqual(lineup[next].rows.map(\.song.numericId), [5, 6, 7])
        XCTAssertEqual(RatingLineup.empty[.max].next, 0)
    }

    func testEveryStartAndQueueRetainNeighboursAndMinimizeOverlap() {
        for size in 1...11 {
            let songs = (1...size).map { song($0) }
            let refs = songs.map { ChartRef(song: $0, index: 3) }
            let original = levelLineup(songs)
            let queues = [Set<ChartRef>()] + refs.map { Set([$0]) } + [Set(refs.prefix(3)), Set(refs.suffix(2))]
            for queued in queues {
                let lineup = levelLineup(songs, queued: queued)
                let eligible = Set(refs).subtracting(queued)
                let handSize = min(3, eligible.count)
                XCTAssertEqual(lineup.canReroll, eligible.count > 3)
                for offset in Array(0..<size) + [47, -1, .min, .max] {
                    let before = original[offset].rows.map(\.ref).filter { !queued.contains($0) }
                    let current = lineup[offset].rows.map(\.ref)
                    XCTAssertEqual(Set(current).count, handSize)
                    XCTAssertTrue(Set(current).isSubset(of: eligible))
                    XCTAssertEqual(Array(current.prefix(before.count)), before)
                    let cursor = lineup[offset].next
                    XCTAssertTrue((0..<size).contains(cursor))
                    let following = lineup[cursor].rows.map(\.ref)
                    XCTAssertEqual(Set(current).intersection(following).count, max(0, 2 * handSize - eligible.count))
                    if !lineup.canReroll { XCTAssertEqual(current, following) }
                }
                var cursor = 47
                var visited = Set<ChartRef>()
                for _ in 0..<size {
                    visited.formUnion(lineup[cursor].rows.map(\.ref))
                    cursor = lineup[cursor].next
                }
                XCTAssertEqual(visited, eligible)
            }
        }
    }
}
