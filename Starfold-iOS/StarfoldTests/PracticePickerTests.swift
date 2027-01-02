import XCTest
@testable import Starfold

final class PracticePickerTests: XCTestCase {
    private func song(_ id: Int, red: String = "12", purple: String = "13", genre: String = "Test",
                      name: String? = nil, artist: String = "Artist", constants: [Double]? = nil,
                      isNew: Bool = false, type: String = "SD") -> SongData {
        let title = name ?? "Song \(id)"
        let levels = ["3", "7", red, purple, "14"]
        let notes = type == "DX" ? [220, 24, 100, 6, 8] : [220, 24, 100, 8]
        return SongData(
            basicInfo: .init(artist: artist, bpm: 100, from: "", genre: genre, isNew: isNew, title: title, version: ""),
            charts: Array(repeating: .init(charter: "", notes: notes), count: levels.count),
            ds: constants ?? levels.map { Double($0.replacingOccurrences(of: "+", with: ".7")) ?? 0 },
            oldDs: nil, id: String(id), level: levels, title: title, type: type
        )
    }

    private func records(_ ids: [Int], index: Int = 2, achievement: Double = 91) -> [String: ProberRecord] {
        Dictionary(uniqueKeysWithValues: ids.map { id in
            ("\(id)_\(index)", ProberRecord(achievements: achievement, ds: 1, levelIndex: index,
                                          songId: id, title: "Old", type: "SD"))
        })
    }

    private struct TrialSample {
        var heads = 50
        var inserted = 1
        var peak = 14
    }

    private func legacyAutomatic(_ style: ChartStyle, pushOnly: Bool = false, batch: Int = 0) throws -> PracticeQuery {
        let raw = """
        {"level":"7","index":1,"batch":\(batch),"tryMaster":false,
         "automaticOptions":{"style":"\(style.rawValue)","pushOnly":\(pushOnly)}}
        """
        return try JSONDecoder().decode(PracticeQuery.self, from: Data(raw.utf8))
    }

    private func tags(_ songs: [SongData], _ labels: [Int: [String]] = [:],
                      trials: [Int: TrialSample] = [:]) throws -> ChartTagIndex {
        let entries: [[String: Any]] = songs.compactMap { song in
            guard let names = labels[song.numericId] else { return nil }
            return ["id": song.numericId, "type": song.type, "title": song.title, "index": 3,
                    "notes": song.charts[3].notes, "level": song.level[3], "tags": names]
        }
        let measured: [[String: Any]] = songs.compactMap { song in
            guard let sample = trials[song.numericId] else { return nil }
            return ["id": song.numericId, "type": song.type, "title": song.title,
                    "notes": song.charts[3].notes, "level": song.level[3], "heads": sample.heads,
                    "inserted": sample.inserted, "peak": sample.peak]
        }
        let terms = Dictionary(uniqueKeysWithValues: Set(labels.values.flatMap { $0 }).map { ($0, $0) })
        return try ChartTagIndex(data: JSONSerialization.data(withJSONObject: [
            "version": 1, "terms": terms, "charts": entries, "trials": measured
        ]))
    }

    private func candidates(_ page: PracticePage) -> [PracticeChart] {
        page.groups.flatMap(\.rows)
    }

    func testBadgePrefersTheConstantWithoutChangingPracticeCues() throws {
        let example = song(1, purple: "13+", constants: [3, 7, 12, 13.6, 14])
        var row = try XCTUnwrap(PracticePicker.chart(example, 3, RatingInput(songs: [example])))
        XCTAssertEqual(row.badge, "MAS 13.6")
        XCTAssertNil(row.goalCue)
        row.goalMode = .sss
        XCTAssertEqual(row.goalCue, "目标 SSS")

        let invalid: [[Double]] = [[3, 7, 12], [3, 7, 12, 0], [3, 7, 12, .nan]]
        for constants in invalid {
            let missing = song(2, purple: "13+", constants: constants)
            XCTAssertEqual(PracticePicker.badge(for: missing, index: 3), "MAS 13+")
            XCTAssertNil(PracticePicker.chart(missing, 3, RatingInput(songs: [missing])))
        }
    }

    func testPracticeCursorsStayWithThePlayerAndRegion() throws {
        let cn = RatingModules.scope("Demo", .cn)
        let jp = RatingModules.scope("Demo", .jp)
        let guest = RatingModules.scope(nil, .cn)
        let other = RatingModules.scope("Other", .cn)
        let held = ChartRef(song: song(7), index: 3)
        let suggested = PracticeQuery.automatic()
        let paged = suggested.nextBatch()
        let stepped = suggested.nextBatch(stride: 6)

        var state = RatingModules()
        state.update(cn) { $0 = RatingBoard(next: held) }
        let original = state.board(for: cn)
        state.update(cn) { $0.setPractice(paged) }
        state.update(jp) { $0.setPractice(stepped) }
        state.update(guest) { $0.setPractice(suggested) }
        var restored = try XCTUnwrap(RatingModules.restore(JSONEncoder().encode(state)))
        XCTAssertEqual(restored.board(for: cn).practice, paged)
        XCTAssertEqual(restored.board(for: cn).next, held)
        restored.update(cn) { $0.setPractice(nil) }
        XCTAssertEqual(restored.board(for: cn), original)
        XCTAssertEqual(restored.board(for: jp).practice, stepped)
        XCTAssertEqual(restored.board(for: guest).practice, suggested)
        XCTAssertNil(restored.board(for: other).practice)
    }

    func testChartValidationChecksOriginalScoreSlotExclusionsAndNormalizedTags() throws {
        let songs = (1...8).map { song($0, name: $0 == 5 ? "Song 4" : nil) }
        let hints = try tags(songs, [
            1: ["错位"], 2: ["错位"], 3: ["轴三角"], 4: ["轴交互", "错位"],
            5: ["轴交互"], 6: ["定拍"], 7: ["错位"], 8: ["定拍"]
        ])
        func conflict(_ id: Int, _ index: Int) -> ProberRecord {
            ProberRecord(achievements: 97, ds: 13, levelIndex: index, songId: id, title: "Song \(id)", type: "DX")
        }
        var raw = records([4], index: 3, achievement: 100.5)
        raw["1_3"] = conflict(1, 3)
        raw["6_2"] = conflict(6, 2)
        let input = RatingInput(songs: songs, recordsByKey: raw, best50: .init(b35: [conflict(2, 3)], b15: []),
                                tags: hints, excluded: ["7_3"], hasScores: true)
        for conflictSong in songs.prefix(2) {
            XCTAssertNil(PracticePicker.chart(conflictSong, 3, input))
        }
        let normalized = try XCTUnwrap(PracticePicker.chart(songs[2], 3, input))
        XCTAssertEqual(normalized.labels, ["轴交互"])
        let played = try XCTUnwrap(PracticePicker.chart(songs[3], 3, input))
        XCTAssertEqual(played.scoreText, "100.5000%")
        XCTAssertNil(played.detail)
        let unplayed = try XCTUnwrap(PracticePicker.chart(songs[5], 3, input))
        XCTAssertEqual(unplayed.scoreText, "未游玩")
        XCTAssertNil(unplayed.detail)
        XCTAssertNil(PracticePicker.chart(songs[6], 3, input))
    }

    func testMissingScoresNeedFullCoverageToConfirmUnplayedInBothHandAndList() {
        let songs = (1...3).map { song($0) }
        let raw = records([1], achievement: 97)
        let cached = Best50Summary(b35: Array(records([2], achievement: 99).values), b15: [])
        func scores(_ input: RatingInput) -> [String] {
            let page = PracticePicker.page(query: nil, input: input)
            let list = candidates(page)
            XCTAssertEqual(page.tileRows.map(\.ref), list.map(\.ref))
            XCTAssertEqual(page.tileRows.map(\.scoreText), list.map(\.scoreText))
            XCTAssertTrue(page.tileRows.allSatisfy { $0.accessibilityLabel.contains($0.scoreText) })
            return page.tileRows.sorted { $0.song.numericId < $1.song.numericId }.map(\.scoreText)
        }
        XCTAssertEqual(scores(RatingInput(songs: songs)), ["暂无成绩", "暂无成绩", "暂无成绩"])
        var input = RatingInput(songs: songs, best50: cached, hasScores: true)
        XCTAssertEqual(scores(input), ["暂无成绩", "99.0000%", "暂无成绩"])
        input.recordsByKey = raw
        input.isQuickSync = true
        XCTAssertEqual(scores(input), ["97.0000%", "99.0000%", "暂无成绩"])
        input.isQuickSync = false
        XCTAssertEqual(scores(input), ["97.0000%", "99.0000%", "未游玩"])
    }

    func testGuestAndYellowDoNotPromptAndOneHighRedCannotRaiseTheLevel() {
        let songs = [song(1, red: "11+"), song(2, red: "11+"), song(3, red: "11+"), song(4, red: "13")]
        let guest = RatingInput(songs: songs)
        let beginner = PracticePicker.page(query: nil, input: guest)
        XCTAssertNil(beginner.preview.suggestion)
        XCTAssertEqual(beginner.rows.map(\.index), [0, 0, 0])
        let yellow = RatingInput(songs: songs, recordsByKey: records([1, 2, 3], index: 1), hasScores: true)
        let gentle = PracticePicker.page(query: nil, input: yellow)
        XCTAssertNil(gentle.preview.suggestion)
        XCTAssertEqual(gentle.rows.map(\.index), [1, 1, 1])
        let input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3, 4]), hasScores: true)
        let page = PracticePicker.page(query: nil, input: input)
        XCTAssertTrue(page.query.isAutomatic)
        XCTAssertEqual(page.query.level, "11+")
        XCTAssertEqual(page.query.index, 2)
        XCTAssertTrue(page.rows.allSatisfy { $0.index == 2 && $0.level == "11+" })
        let pending = RatingInput(songs: songs, catalogReady: false)
        XCTAssertTrue(PracticePicker.page(query: nil, input: pending).rows.isEmpty)
    }

    func testCachedColourMajorityOverridesOldYellowClears() {
        let songs = (1...36).map { song($0, purple: $0 <= 4 ? "14" : "13") }
        var scores = records(Array(1...36), index: 1)
        scores.merge(records(Array(1...10), index: 3)) { _, new in new }
        scores.merge(records(Array(11...20))) { _, new in new }
        let purple = (1...10).compactMap { scores["\($0)_3"] }
        let red = (11...20).compactMap { scores["\($0)_2"] }
        let cache = Best50Summary(b35: Array(purple.prefix(8)), b15: Array(purple.suffix(2)) + Array(red.prefix(5)))
        var input = RatingInput(songs: songs, recordsByKey: scores, best50: cache, hasScores: true)
        let matched = PracticePicker.page(query: nil, input: input)
        XCTAssertTrue(matched.query.isAutomatic)
        XCTAssertEqual(matched.query.level, "13")
        XCTAssertEqual(matched.query.index, 3)
        input.best50 = Best50Summary(b35: red, b15: Array(purple.prefix(5)))
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).query.index, 2)

        // Nine purple and five red clears are insufficient even with duplicate, failed or mismatched rows.
        let almost = Array(purple.prefix(9)) + Array(red.prefix(5))
        let failed = ProberRecord(achievements: 79, ds: 1, levelIndex: 3, songId: 10, title: "", type: "SD")
        let wrong = ProberRecord(achievements: 92, ds: 1, levelIndex: 3, songId: 10, title: "", type: "DX")
        let missing = ProberRecord(achievements: 92, ds: 1, levelIndex: 5, songId: 10, title: "", type: "SD")
        input.best50 = Best50Summary(b35: almost, b15: [purple[0], failed, wrong, missing])
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).query.index, 1)
        let white = ProberRecord(achievements: 92, ds: 1, levelIndex: 4, songId: 10, title: "", type: "SD")
        input.best50 = Best50Summary(b35: almost, b15: [white])
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).query.index, 1)
    }

    func testFailedOutliersAndFiveMastersCannotOverrideAPlayersMainClearRange() {
        let songs = (1...12).map { song($0, red: $0 <= 9 ? "11+" : "13") }
        var scores = records(Array(1...9), achievement: 80)
        scores.merge(records([10, 11, 12], achievement: 79.9999)) { _, new in new }
        scores.merge(records(Array(1...5), index: 3)) { _, new in new }
        var input = RatingInput(songs: songs, recordsByKey: scores, hasScores: true)
        let red = PracticePicker.page(query: nil, input: input)
        XCTAssertTrue(red.query.isAutomatic)
        XCTAssertEqual(red.query.level, "11+")
        XCTAssertEqual(red.query.index, 2)
        input.recordsByKey.merge(records(Array(6...10), index: 3)) { _, new in new }
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).query.index, 3)
        input.recordsByKey.merge(records(Array(1...11), index: 1)) { _, new in new }
        XCTAssertNil(PracticePicker.page(query: nil, input: input).preview.suggestion)
        input.recordsByKey = records([10, 11, 12], achievement: 79)
        XCTAssertNil(PracticePicker.page(query: nil, input: input).preview.suggestion)
    }

    func testThreeUpperRedsEnableOneMeasuredAutomaticTrial() throws {
        for grade in ["12", "12+", "13"] {
            let bridge = grade == "13" ? (6...10).map { song($0, red: "12+") } : []
            let songs = (1...5).map { song($0, red: grade) } + bridge + [song(30, red: "9", purple: "11+")]
            let hints = try tags(songs, trials: [30: .init()])
            for clears in 1...3 {
                let input = RatingInput(songs: songs, recordsByKey: records(Array(1...clears)),
                                        tags: hints, hasScores: true)
                let initial = PracticePicker.page(query: nil, input: input)
                XCTAssertTrue(initial.query.isAutomatic)
                XCTAssertEqual(initial.query.level, grade == "13" ? "12+" : grade)
                XCTAssertTrue(initial.rows.allSatisfy { $0.ds < 13 })
                XCTAssertEqual(initial.query.index, 2)
                XCTAssertTrue(initial.preview.hint.isEmpty)
                XCTAssertEqual(initial.rows.map(\.index), clears == 3 ? [2, 2, 3] : [2, 2, 2])
                XCTAssertEqual(initial.tileRows.map(\.ref), initial.rows.map(\.ref))
                XCTAssertTrue(initial.rows.allSatisfy { $0.detail == nil && $0.goalCue == nil })
            }
        }
    }

    func testFilterKeyIgnoresOnlyTheTwoCursors() {
        let saved = PracticeQuery(level: "12", index: 2)
        let paged = PracticeQuery(level: "12", index: 2, batch: 6, trialOffset: 4)
        XCTAssertTrue(paged.matchesFilters(saved))
        XCTAssertEqual(paged.filterKey, saved)
        XCTAssertTrue(PracticeQuery(level: "12", index: 2, batch: 6, tryMaster: true, trialOffset: 4)
            .matchesFilters(PracticeQuery(level: "12", index: 2, tryMaster: true)))
        XCTAssertFalse(paged.matchesFilters(nil))
        XCTAssertFalse(paged.matchesFilters(PracticeQuery(level: "12+", index: 2)))
        XCTAssertFalse(paged.matchesFilters(PracticeQuery(level: "12", index: 3)))
        XCTAssertFalse(paged.matchesFilters(PracticeQuery(level: "12", index: 2, tag: "定拍")))
        XCTAssertFalse(paged.matchesFilters(PracticeQuery(level: "12", index: 2, tryMaster: true)))
    }

    func testThreeUpperRedClearsDoNotReplaceTheWholeRangeButACachedMajorityCan() throws {
        let low = (1...18).map { song($0, red: "10") }
        let high = (19...28).map { song($0) }
        let songs = low + high + [song(30, red: "9", purple: "11+")]
        let hints = try tags(songs, trials: [30: .init()])
        var input = RatingInput(songs: songs, recordsByKey: records(Array(1...8) + [19, 20, 21, 30]),
                                tags: hints, hasScores: true)
        let mixed = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(mixed.query.level, "10")
        XCTAssertEqual(mixed.rows.map(\.index), [2, 2, 2])
        XCTAssertTrue(candidates(mixed).allSatisfy { $0.index == 2 && $0.ds == 10 })

        // The same colour's full history still has more low clears, but ten of fifteen best rows are high reds.
        let purple = records(Array(1...5), index: 3)
        input.recordsByKey = records(Array(1...28)).merging(purple) { first, _ in first }
        input.best50 = .init(b35: Array(records(Array(19...28)).values) + Array(purple.values), b15: [])
        let majority = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(majority.query.level, "12")
        XCTAssertEqual(majority.rows.map(\.index), [2, 2, 3])
    }

    func testDuplicateEvidenceAndWrongTypeAreIgnored() throws {
        let songs = (1...6).map { song($0) } + [song(30, red: "9", purple: "11")]
        let hints = try tags(songs, [30: ["定拍"]], trials: [30: .init()])
        var scores = records([1])
        scores["30_2"] = ProberRecord(achievements: 99, ds: 9, levelIndex: 2, songId: 30, title: "Song 30", type: "DX")
        let input = RatingInput(songs: songs + [songs[0], songs[0]], recordsByKey: scores,
                                tags: hints, hasScores: true)
        let original = PracticePicker.page(query: nil, input: input)
        XCTAssertNil(original.preview.suggestion)
        XCTAssertFalse(original.preview.hint.contains("紫谱入门"))
        XCTAssertEqual(original.rows.map(\.index), [2, 2, 2])
        let trial = try XCTUnwrap(PracticePicker.trial(songs[6], input))
        XCTAssertNil(trial.row.redLevel)
    }

    func testNoSubstitutionForUnknownRiskyOrExcludedTrialCharts() throws {
        let songs = [731, 11135, 20, 21, 22, 23, 24].map { song($0, red: "9", purple: "11") }
        let hints = try tags(songs, [
            731: ["错位"], 11135: ["定拍"], 20: ["星星", "散点"], 21: ["一笔画"],
            22: ["双押接三角", "定拍"], 23: ["定拍"], 24: ["散点"]
        ], trials: [731: .init(), 11135: .init(), 20: .init(), 21: .init(), 22: .init(), 23: .init()])
        let input = RatingInput(songs: songs, tags: hints, excluded: ["23_3"])
        XCTAssertTrue(songs.allSatisfy { PracticePicker.trial($0, input) == nil })
    }

    func testMeasuredUntaggedPurpleTwelveCanBeTriedButTagsAloneCannotAdmitAChart() throws {
        let songs = (4...8).map { song($0, red: "9", purple: $0 == 4 ? "12" : "11") }
        let hints = try tags(songs, [5: ["散点"]], trials: [
            4: .init(), 6: .init(), 7: .init(inserted: 5), 8: .init()
        ])
        var input = RatingInput(songs: songs, recordsByKey: records([8], index: 3), tags: hints,
                                excluded: ["6_3"], hasScores: true)
        let trials = songs.compactMap { PracticePicker.trial($0, input) }
        XCTAssertEqual(trials.map(\.row.ref), [ChartRef(song: songs[0], index: 3)])
        XCTAssertEqual(trials.first?.row.level, "12")
        XCTAssertTrue(trials.first?.row.labels.isEmpty == true)
        input.queued = [ChartRef(song: songs[0], index: 3)]
        XCTAssertNil(PracticePicker.trial(songs[0], input))
    }

    func testTrialOrderUsesFamiliarityThenInsertionSharePeakConstantAndStableID() throws {
        let songs = (30...35).map {
            song($0, red: "9", purple: $0 == 31 || $0 == 32 ? "11" : "12")
        }
        let hints = try tags(songs, trials: [
            30: .init(heads: 100, inserted: 2, peak: 13), 31: .init(heads: 20, inserted: 1, peak: 5),
            32: .init(), 33: .init(), 34: .init(), 35: .init(inserted: 4, peak: 18)
        ])
        let input = RatingInput(songs: songs, recordsByKey: records([35]), tags: hints, hasScores: true)
        let ordered = songs.compactMap { PracticePicker.trial($0, input) }.sorted(by: PracticePicker.trialOrder)
        XCTAssertEqual(ordered.map(\.row.song.numericId), [35, 30, 32, 34, 33, 31])
        XCTAssertEqual(ordered.first?.row.redLevel, "9")
        XCTAssertEqual(ordered.first?.row.detail, "同曲红谱 9 有成绩 · 起滑前插键较少")
        let zeroInserted = song(40, red: "9", purple: "11")
        let cleanHints = try tags([zeroInserted], trials: [40: .init(inserted: 0)])
        let clean = try XCTUnwrap(PracticePicker.trial(zeroInserted, RatingInput(songs: [zeroInserted], tags: cleanHints)))
        XCTAssertNil(clean.row.redLevel)
        XCTAssertEqual(clean.row.detail, "起滑前未见插键")
    }

    func testLegacyQueryAndOverflowingCursorsRemainUsable() throws {
        let raw = #"{"level":"12","index":2,"batch":6,"tryMaster":true}"#
        let old = try JSONDecoder().decode(PracticeQuery.self, from: Data(raw.utf8))
        XCTAssertNil(old.trialOffset)
        let next = old.nextBatch(stride: 2)
        XCTAssertEqual(next.trialOffset, 1)
        XCTAssertEqual(try JSONDecoder().decode(PracticeQuery.self, from: JSONEncoder().encode(next)), next)
        let wrapped = PracticeQuery(level: "12", index: 2, batch: Int.max, tryMaster: true, trialOffset: Int.max).nextBatch()
        XCTAssertEqual(wrapped.batch, 0)
        XCTAssertEqual(wrapped.trialOffset, 0)
    }

    func testMasterPracticeStaysAtOneGrade() throws {
        let songs = (1...6).map { song($0) }
        let hints = try tags(songs, [1: ["轴三角"], 2: ["轴交互"], 3: ["错位"]])
        let input = RatingInput(songs: songs, recordsByKey: records(Array(1...5), index: 3), tags: hints, hasScores: true)
        let page = PracticePicker.page(query: nil, input: input)
        XCTAssertTrue(page.query.isAutomatic)
        XCTAssertEqual(page.query.level, "13")
        XCTAssertEqual(page.query.index, 3)
        XCTAssertTrue(page.rows.allSatisfy { $0.index == 3 && $0.level == "13" })
    }

    func testSharedTitlesNeverTransferFamiliarity() throws {
        let held = song(1)
        let version = song(2, name: held.title)
        let namesake = song(3, name: held.title, artist: "Other")
        let input = RatingInput(songs: [held, version, namesake], recordsByKey: records([1]), hasScores: true)
        XCTAssertEqual(try XCTUnwrap(PracticePicker.chart(held, 3, input)).redLevel, "12")
        XCTAssertNil(try XCTUnwrap(PracticePicker.chart(version, 3, input)).redLevel)
        XCTAssertNil(try XCTUnwrap(PracticePicker.chart(namesake, 3, input)).redLevel)
    }

    func testAutomaticOptionsRoundTripWithoutPinningAnInferredGrade() throws {
        let original = PracticeQuery.automatic()
        let next = original.nextBatch()
        let decoded = try JSONDecoder().decode(PracticeQuery.self, from: JSONEncoder().encode(next))
        XCTAssertEqual(decoded, next)
        XCTAssertTrue(decoded.matchesFilters(original))
        let old = try legacyAutomatic(.stars, pushOnly: true, batch: 3)
        XCTAssertEqual(Set([decoded, old]).count, 1)
        XCTAssertTrue(old.matchesFilters(original))
        let songs = (1...6).map { song($0) }
        let input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]), hasScores: true)
        let initial = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(initial.tileFilters, .automatic())
        let yellow = RatingInput(songs: songs, recordsByKey: records([1, 2, 3], index: 1), hasScores: true)
        let moved = PracticePicker.page(query: initial.nextBatch, input: yellow)
        XCTAssertEqual(moved.query.index, 1)
        XCTAssertEqual(moved.tileFilters, initial.tileFilters)
    }

    func testLegacyStylesDoNotChangeDeckTrialsOrPaging() throws {
        let songs = (1...40).map { song($0) } + [song(50, red: "9", purple: "11+")]
        let input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]),
                                tags: try tags(songs, trials: [50: .init()]), excluded: ["39_2"],
                                hasScores: true, queued: [ChartRef(song: songs[39], index: 2)])
        func request(_ query: PracticeQuery) -> RatingDeckQuery {
            RatingDeckQuery(scope: "test", revision: 1, board: RatingBoard(practice: query), input: input)
        }
        for pushOnly in [false, true] {
            let base = request(.automatic())
            let expected = try XCTUnwrap(RatingDeck.project(base, input: input).practice)
            XCTAssertEqual(expected.rows.map(\.index), [2, 2, 3])
            XCTAssertEqual(candidates(expected).count, 30)
            XCTAssertNotNil(expected.nextList)
            for style in ChartStyle.allCases {
                let old = request(try legacyAutomatic(style, pushOnly: pushOnly))
                XCTAssertEqual(old, base)
                let page = try XCTUnwrap(RatingDeck.project(old, input: input).practice)
                XCTAssertEqual(candidates(page).map(\.ref), candidates(expected).map(\.ref))
                XCTAssertEqual(page.nextBatch, expected.nextBatch)
                XCTAssertEqual(page.nextList, expected.nextList)
                XCTAssertFalse(String(decoding: try JSONEncoder().encode(page.nextBatch), as: UTF8.self).contains("\"style\""))
            }
        }
    }

    func testGoalRowsKeepOnlyStylesVerifiedAgainstTheExactChart() throws {
        let songs = (1...3).map { song($0) }
        let pack = try tags([songs[0], songs[1], song(3, name: "Previous title")],
                            [1: ["星星"], 2: ["星星", "键盘"], 3: ["星星"]])
        let items = songs.map { LevelCheckChartItem(song: $0, chart: $0.resolvedCharts[3]) }
        let input = RatingInput(songs: songs, songsById: Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) }),
                                levelBuckets: ["13": [LevelCheckDSBucket(ds: 13, items: items)]], tags: pack, hasScores: true)
        let board = RatingBoard(checklists: [.init(isPlate: false, key: "13", mode: .fc)])
        let query = RatingDeckQuery(scope: "test", revision: 1, board: board, input: input)
        let rows = RatingLineup.make(deck: RatingDeck.project(query, input: input), input: input)[0].rows
        XCTAssertEqual(rows.count, 3)
        XCTAssertTrue(rows.allSatisfy { $0.goalMode == .fc })
        let tagged = try XCTUnwrap(rows.first { $0.song.numericId == 1 })
        XCTAssertEqual(tagged.style, .stars)
        XCTAssertTrue(tagged.accessibilityLabel.contains(ChartStyle.stars.title))
        XCTAssertTrue(rows.filter { $0.song.numericId != 1 }.allSatisfy { $0.style == nil })
    }

    func testRelativeStyleEvidenceNeedsSeveralIndependentComparableChartsOnBothSides() {
        func sample(_ id: Int, _ style: ChartStyle?, _ score: Int, _ index: Int = 3,
                    _ ds: Int = 130) -> AutomaticPractice.Sample {
            .init(id: id, index: index, level: "13", tenths: ds, achievement: score, style: style, inBest: false)
        }
        let own = (1...3).map { sample($0, .stars, 997_000) }
        let peers = (4...6).map { sample($0, .keyboard, 987_000) }
        func bias(_ values: [AutomaticPractice.Sample], _ style: ChartStyle = .stars) -> Int {
            AutomaticPractice.affinity(style, index: 3, tenths: 130, samples: values)
        }
        XCTAssertEqual(bias(own + peers), 1)
        XCTAssertEqual(bias(own + peers, .keyboard), -1)
        XCTAssertEqual(bias(Array(repeating: own[0], count: 10) + peers), 0)
        XCTAssertEqual(bias(own + [peers[0]]), 0)
        XCTAssertEqual(bias(own + (4...6).map { sample($0, nil, 987_000) }), 0)
        XCTAssertEqual(bias(own + (4...6).map { sample($0, .keyboard, 987_000, 2) }), 0)
        XCTAssertEqual(bias(own + (4...6).map { sample($0, .keyboard, 987_000, 3, 135) }), 0)
        XCTAssertEqual(bias(own + (4...6).map { sample($0, .keyboard, 987_000, 3, 133) }), 0)
        XCTAssertEqual(bias(own + (4...6).map { sample($0, .keyboard, 996_900) }), 0)
        let oneHigh = [sample(1, .stars, 1_005_000), sample(2, .stars, 987_000), sample(3, .stars, 987_000)]
        XCTAssertEqual(bias(oneHigh + peers), 0)
    }

    func testAutomaticStyleVotesMoveUnplayedNeighboursWithoutInventingUnknownStyles() throws {
        let songs = (1...12).map { song($0) }
        let labels = [1: ["星星"], 2: ["星星"], 3: ["星星"], 4: ["错位", "散点"], 5: ["错位", "散点"],
                      6: ["错位", "散点"], 7: ["星星"], 8: ["星星"], 9: ["错位", "散点"],
                      10: ["错位", "散点"], 11: ["星星", "键盘"]]
        let hints = try tags(songs, labels)
        func input(_ star: Double, _ mixed: Double) -> RatingInput {
            var scores = records([1, 2, 3], index: 3, achievement: star)
            scores.merge(records([4, 5, 6], index: 3, achievement: mixed)) { _, new in new }
            return RatingInput(songs: songs, recordsByKey: scores, tags: hints, hasScores: true)
        }
        let strong = input(99.5, 98)
        let first = PracticePicker.page(query: nil, input: strong)
        let firstList = candidates(first)
        XCTAssertEqual(first.rows.prefix(2).map(\.song.numericId), [8, 7])
        XCTAssertEqual(firstList.count, 12)
        XCTAssertTrue(first.rows.allSatisfy { $0.labels.isEmpty && $0.detail == nil })
        let reversed = PracticePicker.page(query: nil, input: input(98, 99.5))
        XCTAssertEqual(reversed.rows.prefix(2).map(\.song.numericId), [10, 9])
        let restored = PracticePicker.page(query: try legacyAutomatic(.stars), input: strong)
        let restoredList = candidates(restored)
        XCTAssertEqual(restoredList.map(\.ref), firstList.map(\.ref))
        XCTAssertEqual(Set(restoredList.filter { $0.style == .stars }.map(\.song.numericId)), [1, 2, 3, 7, 8])
        XCTAssertEqual(Set(restoredList.filter { $0.style == .mixed }.map(\.song.numericId)), [4, 5, 6, 9, 10])
        XCTAssertEqual(Set(restoredList.filter { $0.style == nil }.map(\.song.numericId)), [11, 12])
        let pushing = PracticePicker.page(query: try legacyAutomatic(.keyboard, pushOnly: true), input: strong)
        let pushingList = candidates(pushing)
        XCTAssertEqual(pushingList.map(\.ref), firstList.map(\.ref))
        XCTAssertTrue(pushingList.allSatisfy { $0.gainTier != nil })
        var unknown = strong
        unknown.tags = ChartTagIndex()
        let unclassified = PracticePicker.page(query: try legacyAutomatic(.stamina), input: unknown)
        XCTAssertEqual(unclassified.rows.count, 3)
        XCTAssertTrue(candidates(unclassified).allSatisfy { $0.style == nil })
    }

    func testStrongExpertClearsKeepExpertRecommendationsBelowThirteen() {
        let red = (1...5).map { song($0, red: "13") }
        let lower = (6...10).map { song($0, red: "12+") }
        for ids in [[1, 2, 3], [6, 7, 8]] {
            let input = RatingInput(songs: red + lower, recordsByKey: records(ids, achievement: 100.5), hasScores: true)
            let page = PracticePicker.page(query: nil, input: input)
            let list = candidates(page)
            XCTAssertEqual(page.rows.count, 3)
            XCTAssertEqual(Set(list.map(\.song.numericId)), Set(6...10))
            XCTAssertTrue(list.allSatisfy { $0.index == 2 && $0.ds < 13 })
        }
    }

    func testModerateExplorationAndAutomaticExclusionsAreAppliedBeforePaging() {
        var disabled = song(13)
        disabled.isDisabled = true
        let songs = (1...5).map { song($0) } + [
            song(6, constants: [3, 7, 12.2, 13, 14]), song(7, red: "12+"),
            song(8), song(9), song(10), song(11), song(12), disabled, song(14, genre: MaimaiConstants.genreUtage)
        ]
        var scores = records([1, 2, 3], achievement: 98)
        scores["8_2"] = ProberRecord(achievements: .nan, ds: 12, levelIndex: 2, songId: 8, title: "", type: "SD")
        scores["9_2"] = ProberRecord(achievements: 91, ds: 12, levelIndex: 2, songId: 9, title: "", type: "DX")
        let conflict = ProberRecord(achievements: 90, ds: 12, levelIndex: 2, songId: 10, title: "", type: "DX")
        let input = RatingInput(songs: songs, recordsByKey: scores, best50: .init(b35: [conflict], b15: []),
                                excluded: ["11_2"], hasScores: true, queued: [ChartRef(song: songs[11], index: 2)])
        let page = PracticePicker.page(query: nil, input: input)
        let list = candidates(page)
        XCTAssertEqual(page.rows.map(\.song.numericId), [5, 4, 6])
        XCTAssertEqual(Set(list.map(\.song.numericId)), Set(1...6))
        XCTAssertTrue(list.allSatisfy { $0.index == 2 })
    }

    func testAutomaticBatchOrderIsStableDistinctAndAnchoredBeforeQueueRemoval() throws {
        let songs = (1...10).map { song($0) } + [song(11, name: "Song 10"), song(12, name: "Song 10", artist: "Other")]
        var input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]), hasScores: true)
        var query = PracticeQuery.automatic()
        for _ in 0..<12 {
            let page = PracticePicker.page(query: query, input: input)
            let list = candidates(page)
            let before = page.rows.map(\.ref)
            XCTAssertTrue(page.canRefresh)
            XCTAssertEqual(list.count, 11)
            XCTAssertEqual(before, list.prefix(3).map(\.ref))
            input.songs.reverse()
            XCTAssertEqual(before, PracticePicker.page(query: query, input: input).rows.map(\.ref))
            input.queued = [try XCTUnwrap(before.first)]
            let held = PracticePicker.page(query: query, input: input)
            let heldList = candidates(held)
            let names = songs.filter { !input.queued.contains(ChartRef(song: $0, index: 2)) }.map(PracticePicker.SongName.init)
            XCTAssertEqual(heldList.count, Set(names).count)
            XCTAssertTrue(Set(held.rows.map(\.ref)).isSuperset(of: before.dropFirst()))
            XCTAssertTrue(input.queued.isDisjoint(with: heldList.map(\.ref)))
            let next = PracticePicker.page(query: held.nextBatch, input: input)
            XCTAssertTrue(Set(held.rows.map(\.ref)).isDisjoint(with: next.rows.map(\.ref)))
            input.queued = []
            query = page.nextBatch
        }
    }

    func testQueuedEditionFallsBackToTheOtherExactChartWithoutMovingItsSongSlot() {
        let constants: [Double] = [3, 7, 11.9, 13, 14]
        let sd = song(145, red: "11+", name: "Starlight Disco", constants: constants)
        let dx = song(10145, red: "11+", name: sd.title, constants: constants, type: "DX")
        let songs = (1...9).map { song($0, red: "11+", constants: constants) } + [sd, dx]
        let selected = ChartRef(song: dx, index: 2)
        let replacement = ChartRef(song: sd, index: 2)
        var input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]), hasScores: true)
        let before = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(before.rows.first?.ref, selected)
        XCTAssertEqual(candidates(before).count, 10)
        input.queued = [selected]
        let after = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(after.rows.first?.ref, replacement)
        XCTAssertEqual(candidates(after).dropFirst().map(\.ref), candidates(before).dropFirst().map(\.ref))
        XCTAssertEqual(after.nextBatch, before.nextBatch)
        let following = PracticePicker.page(query: after.nextBatch, input: input)
        XCTAssertTrue(Set(after.rows.map(\.song.title)).isDisjoint(with: following.rows.map(\.song.title)))
        input.queued = [replacement, ChartRef(song: dx, index: 3)]
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).rows.first?.ref, selected)
        input.queued = [replacement, selected]
        let neither = PracticePicker.page(query: nil, input: input)
        let neitherList = candidates(neither)
        XCTAssertEqual(neitherList.count, 9)
        XCTAssertFalse(neitherList.contains { $0.song.title == sd.title })
    }

    func testQueuedTrialAndRegularSlotsUseOnlyValidAlternativesAndKeepTwoExpertSongs() throws {
        let shared = song(30, purple: "11")
        let songs = (1...8).map { song($0) } + [shared]
        let hints = try tags(songs, trials: [30: .init()])
        let red = ChartRef(song: shared, index: 2)
        let purple = ChartRef(song: shared, index: 3)
        var input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3, 30]), tags: hints, hasScores: true)
        let trial = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(trial.rows.last?.ref, purple)
        input.queued = [purple]
        let fallback = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(fallback.rows.last?.ref, red)
        XCTAssertEqual(fallback.rows.prefix(2).map(\.ref), trial.rows.prefix(2).map(\.ref))
        input.recordsByKey = records([1, 2, 3])
        input.queued = []
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).rows.first?.ref, red)
        input.queued = [red]
        let bridge = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(bridge.rows.map(\.index), [2, 2, 3])
        XCTAssertEqual(bridge.rows.last?.ref, purple)
        XCTAssertEqual(candidates(bridge).filter { $0.song.id == shared.id }.count, 1)
        input.queued.formUnion(songs.prefix(7).map { ChartRef(song: $0, index: 2) })
        let scarce = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(scarce.rows.map(\.ref), [ChartRef(song: songs[7], index: 2)])
    }

    func testAutomaticTrialRequiresIndependentMeasurementsAndNeverStacksAfterQueueChanges() throws {
        let reds = (1...15).map { song($0, red: $0 <= 5 ? "13" : "12+") }
        let purple = (20...25).map { song($0, red: "9", purple: "11") }
        let stale = song(26, red: "9", purple: "11", constants: [3, 7, 9, 13.4, 14])
        let songs = reds + purple + [stale]
        let scores = records([1, 2, 3, 4, 5])
        var input = RatingInput(songs: songs, recordsByKey: scores, hasScores: true)
        let plain = PracticePicker.page(query: nil, input: input)
        XCTAssertTrue(candidates(plain).allSatisfy { $0.index == 2 })
        let measurements = Dictionary(uniqueKeysWithValues: (20...26).map { ($0, TrialSample()) })
        input.tags = try tags(songs, [20: ["星星"]], trials: measurements)
        let first = PracticePicker.page(query: nil, input: input)
        let firstList = candidates(first)
        XCTAssertEqual(first.rows.map(\.index), [2, 2, 3])
        XCTAssertFalse(firstList.contains { $0.song.numericId == 20 || $0.song.numericId == 26 })
        input.queued = Set(firstList.filter { $0.index == 2 }.prefix(3).map(\.ref))
        var query = first.query
        for _ in 0..<10 {
            let page = PracticePicker.page(query: query, input: input)
            XCTAssertEqual(page.rows.count, 3)
            XCTAssertEqual(page.rows.prefix(2).map(\.index), [2, 2])
            XCTAssertFalse(page.rows.contains { $0.index == 3 && $0.ds >= 12.6 })
            XCTAssertTrue(input.queued.isDisjoint(with: page.rows.map(\.ref)))
            let next = PracticePicker.page(query: page.nextBatch, input: input)
            XCTAssertTrue(Set(page.rows.map(\.ref)).isDisjoint(with: next.rows.map(\.ref)))
            query = page.nextBatch
        }
    }

    func testWhiteOnlyHistoryStaysWhiteAndCachedPurpleScoresRemainIndependent() {
        let songs = (1...15).map { song($0) }
        var input = RatingInput(songs: songs, recordsByKey: records(Array(1...15), index: 4), hasScores: true)
        let white = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(white.rows.map(\.index), [4, 4, 4])
        XCTAssertEqual(white.query.level, "14")
        XCTAssertTrue(candidates(white).allSatisfy { $0.index == 4 && $0.achievement == 91 })
        input.recordsByKey.merge(records([1])) { first, _ in first }
        XCTAssertEqual(PracticePicker.page(query: nil, input: input).query.index, 2)
        let best = records(Array(1...15), index: 3, achievement: 99)
        input.best50 = .init(b35: Array(best.values), b15: [])
        let active = PracticePicker.page(query: nil, input: input)
        XCTAssertEqual(active.rows.map(\.index), [3, 3, 3])
        XCTAssertTrue(candidates(active).allSatisfy { $0.achievement == 99 })
    }

    func testSparseWhiteClearsCannotRaiseTheRangeOrBorrowAnotherColour() {
        let songs = [14.0, 14.5, 14.1, 14.0].enumerated().map { offset, ds in
            song(offset + 1, constants: [3, 7, 12, 13, ds])
        }
        for count in 1...2 {
            var input = RatingInput(songs: songs + Array(repeating: songs[0], count: 80),
                                    recordsByKey: records(Array(1...count), index: 4, achievement: 100.5),
                                    hasScores: true)
            let page = PracticePicker.page(query: nil, input: input)
            XCTAssertEqual(candidates(page).map(\.song.numericId).sorted(), [1, 4])
            XCTAssertTrue(page.rows.allSatisfy { $0.index == 4 && $0.ds == 14 })
            XCTAssertNil(page.preview.suggestion)
            input.queued = Set(page.rows.map(\.ref))
            XCTAssertTrue(PracticePicker.page(query: nil, input: input).rows.isEmpty)
        }
    }

    func testPracticeGroupsShareTheCurrentHandAndRotateBeyondTheThirtyRowWindow() {
        let songs = (1...40).map { song($0) }
        let input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]), excluded: ["39_2"],
                                hasScores: true, queued: [ChartRef(song: songs[39], index: 2)])
        var cursor = PracticeQuery.automatic()
        var visited = Set<ChartRef>()
        var previous = Set<ChartRef>()
        for _ in 0..<13 {
            let page = PracticePicker.page(query: cursor, input: input)
            XCTAssertEqual(page.groups.map(\.title), ["优先推荐", "常规推荐", "备选"])
            XCTAssertEqual(page.groups.map { $0.rows.count }, [6, 9, 15])
            let ordered = page.groups.flatMap(\.rows)
            XCTAssertEqual(Set(ordered.map(\.ref)).count, 30)
            XCTAssertEqual(ordered.prefix(3).map(\.ref), page.tileRows.map(\.ref))
            XCTAssertEqual(ordered.prefix(3).map(\.gainTier), page.tileRows.map(\.gainTier))
            XCTAssertTrue(ordered.allSatisfy { $0.index == 2 && $0.song.numericId <= 38 && $0.goalMode == nil })
            let hand = Set(page.tileRows.map(\.ref))
            XCTAssertTrue(previous.isDisjoint(with: hand))
            visited.formUnion(hand)
            previous = hand
            cursor = page.nextBatch
        }
        XCTAssertEqual(visited.count, 38)
    }

    func testFullListRefreshSkipsShownSongsAndStopsWhenEverythingFits() throws {
        let songs = (1...72).map { song($0) }
        let blocked = Set([2, 12, 18, 33].map { ChartRef(song: songs[$0], index: 2) })
        let input = RatingInput(songs: songs, recordsByKey: records([1, 2, 3]), hasScores: true, queued: blocked)
        let first = PracticePicker.page(query: .automatic(), input: input)
        let second = PracticePicker.page(query: try XCTUnwrap(first.nextList), input: input)
        let secondList = candidates(second)
        let old = Set(candidates(first).map(\.ref))
        let fresh = Set(secondList.map(\.ref))
        XCTAssertEqual(old.union(fresh).count, 60)
        XCTAssertTrue(blocked.isDisjoint(with: fresh))
        XCTAssertEqual(second.tileRows.map(\.ref), secondList.prefix(3).map(\.ref))
        let short = PracticePicker.page(query: .automatic(), input: RatingInput(songs: Array(songs.prefix(30))))
        XCTAssertNil(short.nextList)
        XCTAssertTrue(short.canRefresh)
    }

    func testGuestPracticeKeepsTheOldRankCutoffsWithoutEmptyBandsOrFictitiousGains() {
        for size in 0...31 {
            let input = RatingInput(songs: (0..<size).map { song($0 + 1) })
            let page = PracticePicker.page(query: nil, input: input)
            let count = min(size, 30)
            let expected = (0..<count).map { ScoreRecommender.tier(forRank: $0, totalCount: count, score: 100).subtitle }
            XCTAssertEqual(page.groups.flatMap { Array(repeating: $0.title, count: $0.rows.count) }, expected)
            XCTAssertTrue(page.groups.allSatisfy { !$0.rows.isEmpty })
            XCTAssertEqual(page.rows.count, min(3, size))
            XCTAssertTrue(candidates(page).allSatisfy { $0.gainTier == nil && $0.goalMode == nil })
        }
    }

    func testGainTierIsTheFirstPositiveMilestoneForTheExactBucketAndRecord() throws {
        let songs = (1...7).map { song($0, isNew: $0 == 7) }
        func score(_ id: Int, _ value: Double, ds: Double = 12) -> ProberRecord {
            ProberRecord(achievements: value, ds: ds, levelIndex: 2, songId: id, title: "Test", type: "SD")
        }
        let scores = ["1_2": score(1, 98.46), "2_2": score(2, 99), "3_2": score(3, 100.5),
                      "4_2": score(4, 97), "5_2": score(5, 100)]
        let floor = (101...132).map { score($0, 97, ds: 12.6) }
        let cache = Best50Summary(b35: [score(3, 100.5), score(5, 100), score(2, 99)] + floor, b15: [])
        let input = RatingInput(songs: songs, recordsByKey: scores, best50: cache, hasScores: true)
        let page = PracticePicker.page(query: nil, input: input)
        let list = candidates(page)
        XCTAssertEqual(list.count, 7)
        for row in list {
            let charts = ScoreRecommender.pushPotential(for: row.song, recordsByKey: scores, best50: cache)?.charts
            let own = try XCTUnwrap(charts?.first { $0.chart.index == row.index })
            XCTAssertEqual(row.gainTier, own.tiers.first)
        }
        let byID = Dictionary(uniqueKeysWithValues: list.map { ($0.song.numericId, $0) })
        XCTAssertEqual(byID[2]?.gainTier?.label, "SS+")
        XCTAssertNil(byID[3]?.gainTier)
        XCTAssertEqual(byID[5]?.gainTier?.label, "SSS+")
        XCTAssertEqual(byID[6]?.gainTier?.label, "SS")
        XCTAssertEqual(byID[6]?.gainTier?.gain, 3)
        XCTAssertEqual(byID[7]?.gainTier?.label, "S")
        XCTAssertTrue(page.rows.allSatisfy { $0.gainTier != nil })
        let guest = PracticePicker.page(query: nil, input: RatingInput(songs: songs))
        XCTAssertTrue(candidates(guest).allSatisfy { $0.gainTier == nil })
    }

    func testGainPriorityUsesBasicAndAdvancedConstantsWithoutBorrowingStyles() throws {
        let songs = (1...6).map { song($0, isNew: $0 > 4) }
        let hints = try tags(songs, [1: ["星星"], 5: ["星星"]])
        let query = PracticeQuery.automatic()
        for index in 0...1 {
            let ds = songs[0].ds[index]
            func score(_ id: Int, _ achievement: Double) -> ProberRecord {
                ProberRecord(achievements: achievement, ds: ds, levelIndex: index, songId: id, title: "Test", type: "SD")
            }
            let scores = ["1_\(index)": score(1, 99), "2_\(index)": score(2, 98), "4_\(index)": score(4, 100.5)]
            let floor = (101...135).map { score($0, 100.5) }
            var input = RatingInput(songs: songs, recordsByKey: scores,
                                    best50: .init(b35: [score(1, 99)], b15: Array(floor.prefix(15))),
                                    tags: hints, hasScores: true)
            let old = PracticePicker.page(query: query, input: input)
            let oldList = candidates(old)
            XCTAssertEqual(Set(old.rows.map(\.song.numericId)), [1, 2, 3])
            XCTAssertTrue(oldList.allSatisfy { $0.index == index && $0.ds == ds && $0.style == nil })
            XCTAssertEqual(oldList.first { $0.song.numericId == 1 }?.gainTier?.label, "SS+")
            XCTAssertTrue(old.rows.allSatisfy { ($0.gainTier?.gain ?? 0) > 0 })
            let restored = PracticePicker.page(query: try legacyAutomatic(.stars, pushOnly: true), input: input)
            XCTAssertEqual(candidates(restored).map(\.ref), oldList.map(\.ref))
            input.best50 = .init(b35: floor, b15: Array(floor.prefix(14)))
            let new = PracticePicker.page(query: query, input: input)
            XCTAssertEqual(Set(new.rows.prefix(2).map(\.song.numericId)), [5, 6])
            XCTAssertTrue(candidates(new).allSatisfy { $0.index == index && $0.style == nil })
        }
    }

    func testGainPriorityUsesTheActualBucketAndAllowsMoreThanFivePoints() throws {
        let songs = (1...8).map { song($0, isNew: $0 > 6) }
        var scores = records([1, 2, 3, 4, 5], index: 3, achievement: 99)
        scores.merge(records([6], index: 3, achievement: 100.5)) { _, new in new }
        func bucket(_ size: Int, _ ds: Double) -> [ProberRecord] {
            (1...size).map { ProberRecord(achievements: 100.5, ds: ds, levelIndex: 3,
                                         songId: 100 + $0, title: "Floor", type: "SD") }
        }
        let query = PracticeQuery.automatic()
        var input = RatingInput(songs: songs, recordsByKey: scores,
                                best50: .init(b35: bucket(35, 12), b15: bucket(15, 14)), hasScores: true)
        let first = PracticePicker.page(query: query, input: input)
        let firstList = candidates(first)
        XCTAssertEqual(Set(firstList.prefix(5).map(\.song.numericId)), Set(1...5))
        for row in firstList.prefix(5) {
            let potential = ScoreRecommender.pushPotential(for: row.song, recordsByKey: scores, best50: input.best50)
            let gain = try XCTUnwrap(potential?.charts.first { $0.chart.index == row.index })
            XCTAssertGreaterThan(gain.maxGain, 5)
        }
        input.best50 = .init(b35: bucket(35, 14), b15: bucket(14, 14))
        let second = PracticePicker.page(query: query, input: input)
        XCTAssertEqual(Set(second.rows.prefix(2).map(\.song.numericId)), [7, 8])
        input.hasScores = false
        XCTAssertFalse(PracticePicker.page(query: query, input: input).rows.isEmpty)
    }
}
