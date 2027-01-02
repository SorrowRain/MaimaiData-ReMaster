import XCTest
@testable import Starfold

final class ChecklistProgressTests: XCTestCase {
    private func song(_ id: Int, slots: Int = 5, title: String = "Fixture", genre: String = "Test",
                      masterDS: Double = 14.8, type: String = "SD", expert: Int = 12) -> SongData {
        SongData(
            basicInfo: .init(artist: "", bpm: 120, from: "A", genre: genre, isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "", notes: [1, 2, 3, 4]), count: slots),
            ds: [5, 8, Double(expert), masterDS, 14.9], oldDs: nil, id: String(id),
            level: ["5", "8", String(expert), "14+", "14+"],
            title: title, type: type
        )
    }

    private func score(_ id: Int, _ index: Int, _ value: Double = 100, type: String = "SD", badges: Bool = true,
                       fc: String? = nil, fs: String? = nil) -> ProberRecord {
        ProberRecord(achievements: value, ds: 12, fc: fc ?? (badges ? "app" : ""), fs: fs ?? (badges ? "fsdp" : ""),
                     levelIndex: index, songId: id, title: "Fixture", type: type)
    }

    private func plate(_ id: String, regular: Set<Int> = [1], remaster: Set<Int> = []) -> PlateCheckScope {
        PlateCheckScope(id: id, title: "\(id) · A", versionAsset: "maimaidx_2026",
                        rule: .explicitIds(basicToMaster: regular, remaster: remaster),
                        goal: id == "覇者" ? .clear : .standard, hasJiangBadge: id != "真")
    }

    func testGoalPickerKeepsFollowOrderAndMovesConflictingModesToHeader() {
        let input = RatingInput(songs: [song(1)], scopes: [plate("橙"), plate("舞")], hasScores: true)
        func titles(_ kind: RatingWidgetKind, _ goals: [ChecklistGoal]) -> [String] {
            let query = RatingDeckQuery(scope: "fixture/cn", revision: 1, board: RatingBoard(checklists: goals), input: input)
            let cards = RatingDeck.project(query, input: input, includePractice: false).cards
            let header = RatingTile(kind: kind, cards: cards).goalHeader
            XCTAssertEqual(header.includesMode, kind == .level && Set(goals.map(\.key)).count < goals.count)
            return header.titles
        }
        let first = ChecklistGoal(isPlate: false, key: "13", mode: .sss)
        let other = ChecklistGoal(isPlate: false, key: "13+", mode: .fc)
        let sameLevel = ChecklistGoal(isPlate: false, key: "13", mode: .ap)
        XCTAssertEqual(titles(.level, [first, other]), ["LV 13", "LV 13+"])
        XCTAssertEqual(titles(.level, [first, other, sameLevel]), ["LV 13 SSS", "LV 13+ FC", "LV 13 AP"])
        XCTAssertEqual(titles(.plate, [.init(isPlate: true, key: "舞", mode: .fc),
                                       .init(isPlate: true, key: "橙", mode: .fc)]), ["舞極", "橙極"])
    }

    func testDirectLevelSelectionRequiresAnExactDisplayLevelAndKeepsBothSlots() {
        let levels = Array(MaimaiConstants.allLevels.dropFirst())
        for (index, level) in levels.enumerated() {
            XCTAssertEqual(ChecklistGoal(isPlate: false, key: level, mode: .ap).levelIndex, index)
        }
        for key in ["ALL", "", "13.7", "13 +", "16"] {
            XCTAssertNil(ChecklistGoal(isPlate: false, key: key, mode: .fc).levelIndex)
        }
        XCTAssertNil(ChecklistGoal(isPlate: false, key: "13+", mode: .clear).levelIndex)
        XCTAssertNil(ChecklistGoal(isPlate: true, key: "13+", mode: .fc).levelIndex)
        let fixture = song(1)
        let buckets = [4, 3].map { index -> LevelCheckDSBucket in
            let chart = fixture.resolvedCharts[index]
            return LevelCheckDSBucket(ds: chart.ds, items: [LevelCheckChartItem(song: fixture, chart: chart)])
        }
        let input = RatingInput(songs: [fixture], recordsByKey: ["1_3": score(1, 3)], previousRecords: [:],
                                levelBuckets: ["14+": buckets], hasScores: true)
        let goal = ChecklistGoal(isPlate: false, key: "14+", mode: .ap)
        let table = ChecklistProgress.table(goal: goal, input: input)
        XCTAssertEqual(table.stats.totalCount, 2)
        XCTAssertEqual(table.stats.count(for: .ap), 1)
        XCTAssertEqual(table.groups(for: .remaining).flatMap(\.items).map(\.index), [4])
        XCTAssertEqual(table.groups(for: .recent).flatMap(\.items).map(\.index), [3])
        XCTAssertEqual(table.tableFilter(.recent), .recent)
        XCTAssertEqual(table.stats.totalCount, ChecklistProgress.project(goal: goal, input: input).total)
    }

    func testDirectPlateUsesTheCardDenominatorAndLocalRangeChanges() {
        let scope = plate("橙", regular: [1, 2], remaster: [1, 3])
        let input = RatingInput(
            songs: [song(1), song(2)],
            recordsByKey: ["1_3": score(1, 3, 99, fc: "fc", fs: "fs"), "1_4": score(1, 4, 100, badges: false),
                           "2_3": score(2, 3)],
            previousRecords: ["1_3": score(1, 3, 99, badges: false), "2_3": score(2, 3)], scopes: [scope], hasScores: true
        )
        let cache = ChecklistProgress.PlateCharts(scope: scope, songs: input.songs, allDifficulties: true)
        let goal = ChecklistGoal(isPlate: true, key: scope.id, mode: .fc)
        let card = ChecklistProgress.project(goal: goal, input: input)
        let table = ChecklistProgress.table(goal: goal, input: input, plate: cache)
        XCTAssertEqual(goal.shortTitle(for: scope), "橙極")
        let query = RatingDeckQuery(scope: "fixture/cn", revision: 1, board: RatingBoard(checklists: [goal]), input: input)
        let lineup = RatingLineup.make(deck: RatingDeck.project(query, input: input), input: input)
        XCTAssertEqual(lineup[0].rows.first?.goalMode, .fc)
        XCTAssertEqual(lineup[0].rows.first?.goalCue, "目标 FC")
        XCTAssertEqual(table.stats.totalCount, card.total)
        XCTAssertEqual(table.stats.totalCount, 4)
        XCTAssertEqual(table.stats.count(for: .fc), card.completed)
        XCTAssertEqual(table.stats.count(for: .sss), 2)
        XCTAssertEqual(table.stats.count(for: .ap), 1)
        XCTAssertEqual(table.stats.count(for: .fsd), 1)
        XCTAssertEqual(table.unknown, 1)
        XCTAssertEqual(table.groups(for: .remaining).flatMap(\.items).map(\.id), ["1_4"])
        XCTAssertEqual(table.groups(for: .recent).flatMap(\.items).map(\.id), ["1_3"])
        let sss = ChecklistGoal(isPlate: true, key: scope.id, mode: .sss)
        XCTAssertEqual(sss.shortTitle(for: scope), "橙将")
        let switched = ChecklistProgress.table(goal: sss, input: input, plate: cache)
        XCTAssertEqual(switched.remainingGroups.flatMap(\.items).map(\.id), ["1_3"])
        XCTAssertEqual(switched.stats, table.stats)
        let purple = ChecklistProgress.table(goal: goal, input: input, plate: cache, selection: .single(.master))
        XCTAssertEqual(purple.total, 2)
        XCTAssertTrue(purple.isComplete)
        let white = ChecklistProgress.table(goal: goal, input: input, plate: cache, selection: .single(.remaster))
        XCTAssertEqual(white.total, 2)
        XCTAssertEqual(white.unknown, 1)
        XCTAssertEqual(white.tableFilter(.recent), .remaining)
        let full = ChecklistProgress.table(goal: goal, input: input, plate: cache, selection: .all)
        XCTAssertEqual(full.total, 10)
        XCTAssertEqual(full.total, ChecklistProgress.project(goal: goal, input: input, allDifficulties: true).total)
        let tool = ChecklistProgress.table(goal: goal, input: input, plate: cache, selection: .single(.remaster), tool: true)
        XCTAssertEqual(tool.total, 1)
        XCTAssertEqual(ChecklistProgress.table(goal: goal, input: input, plate: cache).total, card.total)
    }

    func testProgressTableNeverInfersCompletionOrRecentBadgesFromMissingData() {
        let scope = plate("舞", remaster: [1])
        let goal = ChecklistGoal(isPlate: true, key: scope.id, mode: .fc)
        var input = RatingInput(songs: [song(1)], recordsByKey: ["1_3": score(1, 3), "1_4": score(1, 4, type: "DX")],
                                previousRecords: [:], scopes: [scope], hasScores: true, isQuickSync: true)
        let cache = ChecklistProgress.PlateCharts(scope: scope, songs: input.songs, allDifficulties: true)
        let quick = ChecklistProgress.table(goal: goal, input: input, plate: cache)
        XCTAssertEqual(quick.stats.count(for: .fc), 1)
        XCTAssertEqual(quick.unknown, 1)
        XCTAssertEqual(quick.remaining, 0)
        XCTAssertFalse(quick.isComplete)
        XCTAssertEqual(quick.newlyCompleted, 0)
        input.hasScores = false
        let empty = ChecklistProgress.table(goal: goal, input: input, plate: cache)
        XCTAssertEqual(empty.stats.count(for: .fc), 0)
        XCTAssertEqual(empty.tableFilter(.remaining), .all)
        XCTAssertEqual(empty.groups.flatMap(\.items).count, 2)
        input.scopes = []
        XCTAssertNotNil(ChecklistProgress.table(goal: goal, input: input, plate: cache).unavailable)
    }

    func testStatsUseTheSameThresholdsAndBadgesAsIndividualCharts() {
        let records = [
            score(1, 3, 79.9999, badges: false),
            score(2, 3, 80, fc: "fc", fs: "fs"),
            score(3, 3, 99.9999, fc: "fcp", fs: "fsp"),
            score(4, 3, 100, fc: "ap", fs: "fsd"),
            score(5, 3, 100.5, fc: "app", fs: "fsdp"),
            score(6, 3, 0, fc: "other", fs: "sync")
        ]
        let stats = ChecklistStats(records: records, totalCount: 8)
        XCTAssertEqual(stats.totalCount, 8)
        XCTAssertEqual(CheckDisplayMode.allCases.map { stats.count(for: $0) }, [2, 5, 2, 2, 4])
        for mode in CheckDisplayMode.allCases {
            XCTAssertFalse(mode.isCompleted(nil))
            XCTAssertEqual(stats.count(for: mode), records.filter { mode.isCompleted($0) }.count)
        }
    }

    func testLargeGoalRanksTheWholePoolAndKeepsAllThreeFiltersIndependent() {
        let songs = (1...1024).reversed().map { song($0, masterDS: $0 == 9 ? 0 : 14.8) }
        let input = RatingInput(
            songs: songs, recordsByKey: [
                "1_3": score(1, 3), "2_3": score(2, 3), "3_3": score(3, 3, type: "DX"),
                "4_3": score(4, 3, 99.9999), "5_3": score(5, 3, 99.5), "6_3": score(6, 3, 99.5),
                "7_3": score(7, 3, 98)
            ],
            previousRecords: ["1_3": score(1, 3, 99), "2_3": score(2, 3)],
            scopes: [plate("舞", regular: Set(1...1025))],
            excluded: ["4_3"], hasScores: true
        )
        let goal = ChecklistGoal(isPlate: true, key: "舞", mode: .sss)
        let progress = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(ChecklistProgress.Filter.allCases.map(\.rawValue), ["只看剩余", "全部", "新达成"])
        XCTAssertEqual(progress.total, 1025)
        XCTAssertEqual(progress.unknown, 2)
        XCTAssertEqual(progress.missingCharts, 1)
        XCTAssertEqual(progress.completed, 2)
        XCTAssertEqual(progress.groups(for: .all).flatMap(\.items).count, 1024)
        XCTAssertEqual(progress.groups(for: .recent).flatMap(\.items).map(\.id), ["1_3"])
        let pending = progress.groups(for: .remaining).flatMap(\.items)
        XCTAssertEqual(pending.count, 1021)
        XCTAssertEqual(pending.count, progress.remaining)
        XCTAssertTrue(pending.contains { $0.id == "4_3" })
        XCTAssertTrue(pending.contains { $0.id == "9_3" })
        let picks = progress.arcadePicks
        XCTAssertEqual(picks.count, 1019)
        XCTAssertEqual(picks.map(\.songID), (5...1024).filter { $0 != 9 }.map { String($0) })
        XCTAssertEqual(progress.suggestion, picks.first)
        let charts = ChecklistProgress.PlateCharts(scope: input.scopes[0], songs: songs, allDifficulties: true)
        let table = ChecklistProgress.table(goal: goal, input: input, plate: charts)
        XCTAssertTrue(table.arcadePicks.isEmpty)
        XCTAssertNil(table.suggestion)
        XCTAssertEqual(table.stats, progress.stats)
        XCTAssertEqual(table.remaining, progress.remaining)
        XCTAssertEqual(table.unknown, progress.unknown)
    }

    func testExplicitLevel13KeepsRedChartsBeyondTheFirstTwelveQueuedPicks() throws {
        let songs = (1...30).map { song($0, title: "Track \($0)", expert: 13) }
        let rows = songs.reversed().map { LevelCheckChartItem(song: $0, chart: $0.resolvedCharts[2]) }
        let bucket = LevelCheckDSBucket(ds: 13, items: rows)
        let goal = ChecklistGoal(isPlate: false, key: "13", mode: .sss)
        let all = songs.map { ChartRef(song: $0, index: 2) }
        let queued = Set(all.prefix(12))
        var board = RatingBoard(checklists: [goal])
        board.setWaiting(PlayQueue(charts: Array(all.prefix(12))))
        let input = RatingInput(
            songs: songs, songsById: Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) }),
            levelBuckets: ["13": [bucket]], hasScores: true, queued: queued
        )
        let query = RatingDeckQuery(scope: "fixture/cn", revision: 1, board: board, input: input)
        let deck = RatingDeck.project(query, input: input)
        let card = try XCTUnwrap(deck.cards.first)
        XCTAssertEqual(card.picks, all)
        XCTAssertEqual(card.check?.total, 30)
        XCTAssertEqual(card.check?.completed, 0)
        let summary = try XCTUnwrap(RatingDeck.project(query, input: input, includePractice: false).cards.first)
        XCTAssertTrue(summary.picks.isEmpty)
        XCTAssertEqual(summary.preview?.song.id, all.first?.songID)
        XCTAssertEqual(summary.preview?.index, 2)

        let lineup = RatingLineup.make(deck: deck, input: input)
        XCTAssertTrue(lineup.canReroll)
        var cursor = 0
        var seen: [ChartRef] = []
        for _ in 0..<6 {
            let hand = lineup[cursor]
            XCTAssertEqual(hand.rows.count, 3)
            XCTAssertTrue(hand.rows.allSatisfy { $0.index == 2 && $0.level == "13" && $0.goalMode != nil })
            seen.append(contentsOf: hand.rows.map(\.ref))
            cursor = hand.next
        }
        XCTAssertEqual(seen, Array(all.dropFirst(12)))
        let restored = lineup.skipping([])
        XCTAssertEqual(restored[0].rows.map(\.ref), Array(all.prefix(3)))
        let advanced = restored.skipping(queued)
        XCTAssertEqual(advanced[restored[0].next].rows.map(\.ref), Array(all[12..<15]))
        XCTAssertEqual(restored[0].rows.map(\.ref), Array(all.prefix(3)))
        let empty = advanced.skipping(Set(all))
        XCTAssertTrue(empty[0].rows.isEmpty)
        XCTAssertEqual(empty.skipping(Set(all.dropFirst()))[0].rows.map(\.ref), [all[0]])
    }

    func testMissingConstantsCanEarnCreditButInvalidChartsStayUnknown() {
        let goal = ChecklistGoal(isPlate: true, key: "舞", mode: .sss)
        let input = RatingInput(
            songs: [song(1, masterDS: 0), song(2, masterDS: 0), song(3, type: "?")],
            recordsByKey: ["1_3": score(1, 3)], previousRecords: [:],
            scopes: [plate("舞", regular: [1, 2, 3])], hasScores: true
        )
        let progress = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(progress.total, 3)
        XCTAssertEqual(progress.completed, 1)
        XCTAssertEqual(progress.unknown, 1)
        XCTAssertEqual(progress.groups(for: .recent).flatMap(\.items).map(\.id), ["1_3"])
        XCTAssertEqual(progress.groups(for: .remaining).flatMap(\.items).map(\.id), ["2_3"])
        XCTAssertTrue(progress.arcadePicks.isEmpty)
        XCTAssertNil(progress.suggestion)
    }

    func testGoalMessagesRespectHiddenWidgetsAndHiddenMembers() {
        let goal = ChecklistGoal(isPlate: true, key: "舞", mode: .sss)
        let scope = plate("舞", remaster: [1])
        let level = ChecklistGoal(isPlate: false, key: "14+", mode: .ap)
        let shown = "已将「舞将」设为目标，可在 Rating 页查看进度"
        let hidden = "已将「舞将」设为目标，可在 Rating 页编辑布局以显示进度"
        XCTAssertEqual(goal.changeMessage(for: scope, isSaved: true, layout: .standard), shown)
        XCTAssertEqual(goal.changeMessage(for: scope, isSaved: false, layout: .standard), "已移除目标「舞将」")
        var layout = RatingWidgetLayout.standard
        layout.toggleMember(goal.id)
        XCTAssertEqual(goal.changeMessage(for: scope, isSaved: true, layout: layout), hidden)
        layout.toggleMember(goal.id)
        layout.hide(.plate)
        XCTAssertEqual(goal.changeMessage(for: scope, isSaved: true, layout: layout), hidden)
        XCTAssertEqual(level.changeMessage(for: nil, isSaved: true, layout: layout), "已将「等级 14+ · AP」设为目标，可在 Rating 页查看进度")
    }

    func testPlateKeepsMissingIDsAndWhiteSlotsWithoutCountingDisabledSongs() {
        let scope = plate("舞", regular: [1, 2, 3, 4], remaster: [1, 2])
        var retired = song(4)
        retired.isDisabled = true
        var records: [String: ProberRecord] = [:]
        for id in 1...2 {
            for index in 0..<5 { records["\(id)_\(index)"] = score(id, index) }
        }
        let goal = ChecklistGoal(isPlate: true, key: "舞", mode: .fc)
        let input = RatingInput(songs: [song(1), song(2, slots: 4), retired], recordsByKey: records,
                                scopes: [scope], hasScores: true)
        let progress = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(progress.title, "舞極 · 紫白谱")
        XCTAssertEqual(progress.total, 5)
        XCTAssertEqual(progress.completed, 3)
        XCTAssertEqual(progress.missingCharts, 2)
        XCTAssertEqual(progress.unknown, 2)
        let full = ChecklistProgress.project(goal: goal, input: input, allDifficulties: true)
        XCTAssertEqual(full.total, 14)
        XCTAssertEqual(full.completed, 9)
        XCTAssertEqual(full.missingCharts, 5)
        XCTAssertEqual(progress.remaining, 0)
        XCTAssertEqual(progress.statusText, "待确认 2 张")
        XCTAssertFalse(progress.isComplete)
        XCTAssertNil(progress.suggestion)
        XCTAssertTrue(progress.remainingGroups.isEmpty)
    }

    func testMissingOfficialWhiteChartsStayUnknownAndFullAuditIsTemporary() {
        let goal = ChecklistGoal(isPlate: true, key: "橙", mode: .fc)
        var input = RatingInput(
            songs: [song(1)], recordsByKey: ["1_3": score(1, 3), "1_0": score(1, 0)],
            previousRecords: ["1_3": score(1, 3)], scopes: [plate("橙")], hasScores: true
        )
        let purple = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(purple.title, "橙極 · 紫谱")
        XCTAssertEqual(purple.total, 1)
        XCTAssertEqual(purple.statusText, "紫谱已清")
        XCTAssertEqual(purple.newlyCompleted, 0)
        XCTAssertNil(purple.suggestion)
        XCTAssertEqual(purple.groups.flatMap(\.items).map(\.index), [3])

        let audit = ChecklistProgress.project(goal: goal, input: input, allDifficulties: true)
        XCTAssertEqual(audit.total, 4)
        XCTAssertEqual(audit.remaining, 2)
        XCTAssertEqual(audit.newlyCompleted, 1)
        XCTAssertEqual(audit.suggestion?.index, 1)
        XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input).total, 1)

        input.scopes = [plate("橙", remaster: [2])]
        let missing = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(missing.rangeLabel, "紫白谱")
        XCTAssertEqual(missing.total, 2)
        XCTAssertEqual(missing.unknown, 1)
        XCTAssertFalse(missing.isComplete)
        XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input, allDifficulties: true).missingCharts, 1)
        var retired = song(2)
        retired.isDisabled = true
        input.songs.append(retired)
        let retiredWhite = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(retiredWhite.rangeLabel, "紫谱")
        XCTAssertEqual(retiredWhite.statusText, "紫谱已清")
        XCTAssertEqual(retiredWhite.unknown, 0)

        input.scopes = [plate("橙", remaster: [1])]
        input.songs = [song(1, slots: 4)]
        let missingSlot = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(missingSlot.title, "橙極 · 紫白谱")
        XCTAssertEqual(missingSlot.unknown, 1)
        XCTAssertFalse(missingSlot.isComplete)

        input.songs = [song(1)]
        input.recordsByKey["1_4"] = score(1, 4)
        let both = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(both.total, 2)
        XCTAssertEqual(both.statusText, "紫白已清")
        XCTAssertEqual(both.recentGroups.flatMap(\.items).map(\.index), [4])
        XCTAssertNil(both.suggestion)
    }

    func testLevelCountsTwoSlotsOnOneSongAndSuggestsTheRemainingChart() {
        let fixture = song(1)
        let buckets = [4, 3].map { index -> LevelCheckDSBucket in
            let chart = fixture.resolvedCharts[index]
            return LevelCheckDSBucket(ds: chart.ds, items: [LevelCheckChartItem(song: fixture, chart: chart)])
        }
        let goal = ChecklistGoal(isPlate: false, key: "14+", mode: .sss)
        var input = RatingInput(songs: [fixture], recordsByKey: ["1_3": score(1, 3)],
                                previousRecords: ["1_3": score(1, 3, 99.9999)], levelBuckets: ["14+": buckets],
                                hasScores: true, isQuickSync: true)
        let result = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(result.title, "14+ · SSS")
        XCTAssertEqual(result.total, 2)
        XCTAssertEqual(result.completed, 1)
        XCTAssertEqual(result.remaining, 1)
        XCTAssertEqual(result.suggestion, ChartRef(song: fixture, index: 4))
        XCTAssertEqual(result.remainingGroups.first?.items.first?.index, 4)
        XCTAssertEqual(result.newlyCompleted, 1)
        XCTAssertEqual(result.recentGroups.first?.items.first?.index, 3)
        input.recordsByKey["1_4"] = score(1, 4, type: "DX")
        let conflict = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(conflict.unknown, 1)
        XCTAssertEqual(conflict.remaining, 0)
        XCTAssertNil(conflict.suggestion)
        XCTAssertFalse(conflict.isComplete)
    }

    func testTrueHasNoJiangAndHasyaIncludesRemasterAtEightyPercent() {
        let trueGoal = ChecklistGoal(isPlate: true, key: "真", mode: .sss)
        let clear = ChecklistGoal(isPlate: true, key: "覇者", mode: .clear)
        let scope = plate("覇者", remaster: [1])
        var input = RatingInput(songs: [song(1)], scopes: [plate("真"), scope], hasScores: true)
        XCTAssertNotNil(ChecklistProgress.project(goal: trueGoal, input: input).unavailable)
        XCTAssertFalse(ChecklistGoal(isPlate: true, key: "覇者", mode: .fc).supports(scope))
        for index in 0..<4 { input.recordsByKey["1_\(index)"] = score(1, index, 80) }
        input.recordsByKey["1_4"] = score(1, 4, 79.9999)
        let result = ChecklistProgress.project(goal: clear, input: input)
        XCTAssertEqual(result.completed, 1)
        XCTAssertEqual(result.total, 2)
        XCTAssertEqual(result.suggestion?.index, 4)
        input.recordsByKey["1_4"] = score(1, 4, 80)
        XCTAssertTrue(ChecklistProgress.project(goal: clear, input: input).isComplete)
    }

    func testQuickSyncRetainsBadgesButOnlyVerifiedFullSyncConfirmsNewOnes() {
        for mode in [CheckDisplayMode.fc, .ap, .fsd] {
            let goal = ChecklistGoal(isPlate: true, key: "橙", mode: mode)
            var input = RatingInput(
                songs: [song(1), song(2)], recordsByKey: ["1_3": score(1, 3)], previousRecords: ["1_3": score(1, 3, badges: false)],
                scopes: [plate("橙", regular: [1, 2])], hasScores: true, isQuickSync: true
            )
            let quick = ChecklistProgress.project(goal: goal, input: input)
            XCTAssertEqual(quick.completed, 1)
            XCTAssertEqual(quick.remaining, 1)
            XCTAssertEqual(quick.newlyCompleted, 0)
            XCTAssertTrue(quick.needsBadgeSync)
            input.isQuickSync = false
            XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input).newlyCompleted, 1)
            input.previousRecords = input.recordsByKey
            XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input).newlyCompleted, 0)
            input.previousRecords = ["1_3": score(1, 3, type: "DX", badges: false)]
            XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input).newlyCompleted, 0)
            input.previousRecords = nil
            XCTAssertEqual(ChecklistProgress.project(goal: goal, input: input).newlyCompleted, 0)
        }
    }

    func testOverseasExclusionsAndOfflineWhiteChartsUseScopeRules() {
        let scope = PlateCheckScope(
            id: "舞", title: "舞 · Test", versionAsset: "test",
            rule: .versions(includedVersions: ["A"], excludedIds: [853], excludedStandardTitles: ["Skip"],
                            sdRemasterIds: [1], sdRemasterFallbackTitles: ["Fixture"])
        )
        let songs = [song(1), song(2), song(-1), song(853), song(3, title: "Skip"), song(4, genre: MaimaiConstants.genreUtage)]
        for region in [MaimaiConstants.ServerRegion.intl, .jp] {
            let result = ChecklistProgress.project(
                goal: ChecklistGoal(isPlate: true, key: "舞", mode: .sss),
                input: RatingInput(songs: songs, recordsByKey: ["1_3": score(1, 3)], region: region,
                                   scopes: [scope], hasScores: true)
            )
            XCTAssertEqual(result.total, 5)
            XCTAssertEqual(result.completed, 1)
            XCTAssertEqual(result.unknown, 2)
            XCTAssertEqual(result.remaining, 2)
            XCTAssertEqual(result.suggestion, ChartRef(song: songs[1], index: 3))
            let noWhite = ChecklistProgress.project(
                goal: ChecklistGoal(isPlate: true, key: "舞", mode: .sss),
                input: RatingInput(songs: [song(2)], recordsByKey: ["2_3": score(2, 3)], region: region,
                                   scopes: [scope], hasScores: true)
            )
            XCTAssertEqual(noWhite.statusText, "紫谱已清")
        }
    }

    func testNoScoresShowsAllInScopeWithoutFiltersOrSuggestion() {
        let goal = ChecklistGoal(isPlate: true, key: "舞", mode: .ap)
        let result = ChecklistProgress.project(
            goal: goal, input: RatingInput(songs: [song(1)], scopes: [plate("舞", remaster: [1])], hasScores: false)
        )
        XCTAssertFalse(result.canFilter)
        XCTAssertTrue(result.arcadePicks.isEmpty)
        XCTAssertTrue(result.groups(for: .recent).isEmpty)
        XCTAssertEqual(result.groups.flatMap(\.items).map(\.index), [4, 3])
        XCTAssertEqual(result.unavailable, "同步成绩后可确认进度")
        XCTAssertEqual(result.unknown, 2)
        XCTAssertFalse(result.isComplete)
        XCTAssertNil(result.suggestion)
    }

    func testSuggestionsRespectScoreAndExclusionsWithoutChangingRemainingRows() {
        let goal = ChecklistGoal(isPlate: true, key: "橙", mode: .sss)
        let songs = [song(1, masterDS: 14.7), song(2), song(3, masterDS: 14.9), song(4, masterDS: 0), song(5)]
        var input = RatingInput(
            songs: songs, recordsByKey: ["1_3": score(1, 3, 99.95), "2_3": score(2, 3, 99.99), "5_3": score(5, 3)],
            scopes: [plate("橙", regular: [1, 2, 3, 4, 5])], hasScores: true
        )
        let near = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(near.arcadePicks.map(\.songID), ["2", "1", "3"])
        XCTAssertEqual(near.suggestion?.songID, "2")
        input.excluded = ["2_3"]
        let next = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertEqual(next.suggestion?.songID, "1")
        input.excluded = ["3_3", "1_3", "2_3"]
        let excluded = ChecklistProgress.project(goal: goal, input: input)
        XCTAssertNil(excluded.suggestion)
        XCTAssertEqual(excluded.total, 5)
        XCTAssertEqual(excluded.remaining, 4)
        XCTAssertEqual(excluded.remainingGroups.flatMap(\.items).map(\.id), near.remainingGroups.flatMap(\.items).map(\.id))
    }

    func testSuggestionsUsePriorBadgesThenConstantAndStableSongID() {
        let songs = [song(3, masterDS: 14.7), song(2), song(1), song(4, masterDS: 14.9)]
        let records = ["1_3": score(1, 3, 78, badges: false), "2_3": score(2, 3, 78, badges: false),
                       "4_3": score(4, 3, 79.99, badges: false)]
        func pick(_ mode: CheckDisplayMode, _ scores: [String: ProberRecord]) -> ChecklistProgress {
            let name = mode == .clear ? "覇者" : "舞"
            return ChecklistProgress.project(
                goal: ChecklistGoal(isPlate: true, key: name, mode: mode),
                input: RatingInput(songs: songs, recordsByKey: scores,
                                   scopes: [plate(name, regular: [1, 2, 3, 4])], hasScores: true)
            )
        }
        XCTAssertEqual(pick(.clear, records).suggestion?.songID, "4")
        XCTAssertEqual(pick(.fc, records).suggestion?.songID, "1")
        var badges = records
        badges["1_3"] = score(1, 3, badges: false, fc: "fc", fs: "fsp")
        badges["4_3"] = score(4, 3, badges: false, fc: "fcp", fs: "fs")
        XCTAssertEqual(pick(.ap, badges).arcadePicks.map(\.songID), ["4", "1", "2", "3"])
        XCTAssertEqual(pick(.fsd, badges).arcadePicks.map(\.songID), ["1", "4", "2", "3"])
        XCTAssertEqual(pick(.fc, [:]).suggestion?.songID, "3")
    }

    func testMissingCatalogScoresAndRulesCannotComplete() {
        let goal = ChecklistGoal(isPlate: true, key: "橙", mode: .ap)
        for input in [
            RatingInput(songs: [song(1)], scopes: [plate("真")], hasScores: true),
            RatingInput(songs: [song(1)], scopes: [plate("橙")], hasScores: true, catalogReady: false),
            RatingInput(songs: [song(1)], scopes: [plate("橙", regular: [])], hasScores: true),
            RatingInput(songs: [song(1)], scopes: [plate("橙")], hasScores: false)
        ] {
            let result = ChecklistProgress.project(goal: goal, input: input)
            XCTAssertFalse(result.isComplete)
            XCTAssertNotNil(result.unavailable)
            XCTAssertEqual(result.total, result.unknown)
            XCTAssertNil(result.suggestion)
        }
    }

    func testPreviewNeedsUniqueOfficialReplacementAndRemovalPreservesOtherGoals() throws {
        let preview = ChecklistGoal(isPlate: true, key: "current_舞萌DX 2026", mode: .fc)
        let official = ChecklistGoal(isPlate: true, key: "彩", mode: .fc)
        let level = ChecklistGoal(isPlate: false, key: "14+", mode: .ap)
        let scopes = [plate("彩")]
        XCTAssertEqual(preview.resolve(in: scopes, region: .cn)?.id, "彩")
        XCTAssertNil(preview.resolve(in: scopes, region: .intl))
        XCTAssertNil(preview.resolve(in: scopes + [plate("鏡")], region: .cn))
        XCTAssertEqual(preview.resolve(in: scopes + [plate(preview.key)], region: .cn)?.id, preview.key)
        XCTAssertNil(official.resolve(in: [plate("真")], region: .cn))
        let invalid = ChecklistGoal(isPlate: true, key: "current_maimai", mode: .fc)
        let classic = PlateCheckScope(id: "真", title: "真", versionAsset: "maimai", rule: plate("真").rule)
        XCTAssertNil(invalid.resolve(in: [classic], region: .cn))
        var board = RatingBoard()
        board.setChecklist(level, tracked: true)
        board.setChecklist(preview, tracked: true)
        board.setChecklist(preview, tracked: true)
        XCTAssertEqual(board.checklists, [level, preview])
        XCTAssertEqual(board.selections, [.plate: preview.id, .level: level.id])
        let saved = try XCTUnwrap(board.trackedChecklist(official, scopes: scopes, region: .cn))
        XCTAssertEqual(saved, preview)
        XCTAssertEqual(try JSONDecoder().decode(ChecklistGoal.self, from: JSONEncoder().encode(saved)), saved)
        board.setChecklist(saved, tracked: false)
        XCTAssertEqual(board.selections, [.level: level.id])
        XCTAssertEqual(board.checklists, [level])
    }
}
