import XCTest
@testable import Starfold

final class PlayQueueProjectionTests: XCTestCase {
    private func song(_ id: Int = 421, title: String = "Sample", type: String = "SD",
                      disabled: Bool = false, count: Int = 5) -> SongData {
        SongData(
            basicInfo: .init(artist: "Artist", bpm: 120, from: "A", genre: "Test",
                             isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "-", notes: type == "SD" ? [1, 2, 3, 4] : [1, 2, 3, 4, 5]), count: count),
            ds: Array([4.0, 7.0, 10.0, 13.7, 14.0].prefix(count)), oldDs: nil, id: String(id),
            level: Array(["4", "7", "10", "13+", "14"].prefix(count)), title: title, type: type, isDisabled: disabled
        )
    }

    private func score(_ index: Int, _ value: Double, type: String = "SD", fc: String = "", dx: Int = 0) -> ProberRecord {
        ProberRecord(achievements: value, ds: [4.0, 7.0, 10.0, 13.7, 14.0][index],
                     fc: fc, levelIndex: index, songId: 421, title: "Sample", type: type, dxScore: dx)
    }

    private func plate(white: Bool = false) -> PlateCheckScope {
        PlateCheckScope(id: "orange", title: "橙 · A", versionAsset: "A",
                        rule: .explicitIds(basicToMaster: [421], remaster: white ? [421] : []))
    }

    func testExplicitIntentsStayOnTheirOriginalColorsAfterRestartAndSync() throws {
        let track = song()
        var queue = PlayQueue()
        queue.set(true, chart: ChartRef(song: track, index: 2), intent: .goal(.fc))
        queue.set(true, chart: ChartRef(song: track, index: 3), intent: .grade("SSS"))
        queue.set(true, chart: ChartRef(song: track, index: 4), intent: .dx(4))
        let restored = try JSONDecoder().decode(PlayQueue.self, from: JSONEncoder().encode(queue))
        let goals = [ChecklistGoal(isPlate: true, key: "orange", mode: .ap),
                     ChecklistGoal(isPlate: false, key: "10", mode: .sss)]
        var input = RatingInput(songs: [track], scopes: [plate(white: true)])
        func contexts(dxEnabled: Bool = true) -> [String?] {
            PlayQueueProjection.rows(waiting: restored, input: input, goals: goals, dxEnabled: dxEnabled).map(\.context)
        }
        XCTAssertEqual(contexts(), ["目标 DX 四星", "目标 SSS", "目标 FC"])
        input.hasScores = true
        input.recordsByKey = ["421_2": score(2, 99), "421_3": score(3, 99.9877), "421_4": score(4, 100, dx: 26)]
        XCTAssertEqual(contexts(dxEnabled: false).first, "目标 DX 四星")
        XCTAssertEqual(contexts(), ["目标 DX 四星  还差 3 分", "目标 SSS  还差 0.0123%", "目标 FC"])
        input.isQuickSync = true
        input.recordsByKey = ["421_2": score(2, 100), "421_3": score(3, 99.9999), "421_4": score(4, 100, dx: 28)]
        XCTAssertEqual(contexts(), ["目标 DX 四星  还差 1 分", "目标 SSS  还差 0.0001%", "目标 FC  待完整同步"])
        input.recordsByKey = ["421_2": score(2, 100, fc: "fcp"), "421_3": score(3, 100.4), "421_4": score(4, 100, dx: 29)]
        XCTAssertEqual(contexts(), ["已达成 DX 四星", "已达成 SSS", "已达成 FC"])
        input.recordsByKey["421_2"] = score(2, 100, type: "DX", fc: "app")
        input.recordsByKey["421_3"] = score(3, 100, type: "DX")
        input.recordsByKey["421_4"] = score(4, 100, type: "DX", dx: 30)
        XCTAssertEqual(contexts(), Array(repeating: "成绩待核对", count: 3))
    }

    func testDashboardNotesKeepGoalsAndGainsSeparateFromTheCurrentScore() {
        let track = song()
        var queue = PlayQueue()
        queue.set(true, chart: ChartRef(song: track, index: 1), intent: .goal(.fc))
        queue.set(true, chart: ChartRef(song: track, index: 2), intent: .pushGrade("SS"))
        queue.set(true, chart: ChartRef(song: track, index: 3), intent: .grade("SSS"))
        queue.set(true, chart: ChartRef(song: track, index: 4), intent: .dx(4))
        let red = score(2, 98.5)
        let input = RatingInput(songs: [track], recordsByKey: [
            "421_1": score(1, 99), "421_2": red, "421_3": score(3, 99.9877), "421_4": score(4, 100, dx: 26)
        ], best50: Best50Summary(b35: [red], b15: []), hasScores: true)
        let rows = PlayQueueProjection.rows(waiting: queue, input: input)
        XCTAssertEqual(rows.map(\.note), [
            PlayQueueNote("目标 DX 四星"), PlayQueueNote("目标 SSS", "还差 0.0123%"),
            PlayQueueNote("目标 SS", "可加 6 分"), PlayQueueNote("目标 FC")
        ])
        XCTAssertEqual(rows.map(\.context), ["目标 DX 四星", "目标 SSS  还差 0.0123%", "目标 SS  可加 6 分", "目标 FC"])
        XCTAssertEqual(rows.map(\.currentText), ["100.0000%", "99.9877%", "98.5000%", "99.0000%"])
        let enabled = PlayQueueProjection.rows(waiting: queue, input: input, dxEnabled: true)
        XCTAssertEqual(enabled.first?.note, PlayQueueNote("目标 DX 四星", "还差 3 分"))
        XCTAssertEqual(enabled.dropFirst().map(\.note), rows.dropFirst().map(\.note))
    }

    func testUnreportedQuickChartKeepsThePracticeGainWithoutClaimingAnUnplayedScore() throws {
        let track = song()
        let other = score(2, 98.5)
        var input = RatingInput(songs: [track], recordsByKey: ["421_2": other],
                                best50: Best50Summary(b35: [other], b15: []), hasScores: true, isQuickSync: true)
        let suggestion = try XCTUnwrap(PracticePicker.chart(track, 3, input))
        let gain = try XCTUnwrap(suggestion.gainTier)
        var queue = PlayQueue()
        queue.set(true, chart: suggestion.ref, intent: suggestion.queueIntent)
        let row = try XCTUnwrap(PlayQueueProjection.rows(waiting: queue, input: input).first)
        XCTAssertNil(row.currentText)
        XCTAssertEqual(row.context, "目标 \(gain.label)  可加 \(gain.gain) 分")
        input.hasScores = false
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input).first?.context, "目标 \(gain.label)")
    }

    func testFixedPushGradeRecomputesOnlyItsOwnGainAndNeverAdvances() {
        let track = song()
        let ref = ChartRef(song: track, index: 2)
        let goals = [ChecklistGoal(isPlate: false, key: "10", mode: .ap)]
        var queue = PlayQueue()
        queue.set(true, chart: ref, intent: .pushGrade("SS"))
        func hint(_ value: Double, full: Bool = false) -> String? {
            let own = score(2, value)
            let bucket = full ? Array(repeating: score(3, 100), count: 35) : [own]
            let input = RatingInput(songs: [track], recordsByKey: ["421_2": own],
                                    best50: Best50Summary(b35: bucket, b15: []), hasScores: true)
            return PlayQueueProjection.rows(waiting: queue, input: input, goals: goals).first?.context
        }
        XCTAssertEqual(hint(97), "目标 SS  可加 11 分")
        XCTAssertEqual(hint(98.5), "目标 SS  可加 6 分")
        XCTAssertEqual(hint(98.5, full: true), "目标 SS")
        XCTAssertEqual(hint(99), "已达成 SS")
        XCTAssertEqual(hint(100.5), "已达成 SS")
        queue.set(false, chart: ref)
        queue.set(true, chart: ref, intent: .practice)
        XCTAssertEqual(hint(98.5), "目标 SS  可加 6 分")
        XCTAssertEqual(hint(100.5), "练习")
    }

    func testGreenAndYellowPracticeKeepTheirRealGainEvenWhenExcluded() {
        let track = song()
        var queue = PlayQueue()
        queue.set(true, chart: ChartRef(song: track, index: 0), intent: .practice)
        queue.set(true, chart: ChartRef(song: track, index: 1), intent: .pushGrade("SS"))
        let green = score(0, 98.5)
        let yellow = score(1, 98.5)
        let input = RatingInput(songs: [track], recordsByKey: ["421_0": green, "421_1": yellow],
                                best50: Best50Summary(b35: [yellow, green], b15: []),
                                excluded: ["421_0", "421_1"], hasScores: true)
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input).map(\.context),
                       ["目标 SS  可加 5 分", "目标 SS  可加 3 分"])
    }

    func testNearPlusAndFiveStarsUseIndependentCurrentMetrics() {
        let track = song()
        var queue = PlayQueue()
        queue.set(true, chart: ChartRef(song: track, index: 3), intent: .grade("SSS+"))
        queue.set(true, chart: ChartRef(song: track, index: 4), intent: .dx(5))
        var input = RatingInput(songs: [track], recordsByKey: [
            "421_3": score(3, 100.4999), "421_4": score(4, 0, dx: 29)
        ], hasScores: true)
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input).first?.context, "目标 DX 五星")
        let rows = PlayQueueProjection.rows(waiting: queue, input: input, dxEnabled: true)
        XCTAssertNil(rows.first?.currentText)
        XCTAssertEqual(rows.map(\.context), ["目标 DX 五星  还差 1 分", "目标 SSS+  还差 0.0001%"])
        input.recordsByKey = ["421_3": score(3, 100.5), "421_4": score(4, 100, dx: 31)]
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input, dxEnabled: true).map(\.context), ["目标 DX 五星", "已达成 SSS+"])
    }

    func testAPOnlyPushUsesTheLiveTableAndNeverPromisesAnUnconfirmedBonus() throws {
        let track = song()
        var queue = PlayQueue()
        queue.set(true, chart: ChartRef(song: track, index: 3), intent: .pushGrade("AP"))
        let saved = try JSONDecoder().decode(PlayQueue.self, from: JSONEncoder().encode(queue))
        let purple = score(3, 100.5)
        func hint(_ record: ProberRecord, quick: Bool = false, projected: [ProberRecord]) -> String? {
            let input = RatingInput(songs: [track], recordsByKey: ["421_3": record],
                                    best50: Best50Summary(b35: projected, b15: []), hasScores: true, isQuickSync: quick)
            return PlayQueueProjection.rows(waiting: saved, input: input).first?.context
        }
        XCTAssertEqual(hint(purple, projected: [purple]), "目标 AP  可加 1 分")
        XCTAssertEqual(hint(purple, projected: []), "目标 AP")
        XCTAssertEqual(hint(purple, quick: true, projected: [purple]), "目标 AP  待完整同步")
        XCTAssertEqual(hint(purple, projected: [score(3, 100.5, type: "DX")]), "成绩待核对")
        for badge in ["ap", "app"] {
            let earned = score(3, 100.5, fc: badge)
            XCTAssertEqual(hint(earned, quick: true, projected: [earned]), "已达成 AP")
        }
    }

    func testSavedOrderAndStableIDsSurviveExclusionCompletionAndRemoval() {
        let track = song()
        let red = ChartRef(song: track, index: 2)
        let purple = ChartRef(song: track, index: 3)
        var waiting = PlayQueue()
        waiting.set(true, chart: red)
        waiting.set(true, chart: purple)
        waiting.set(true, chart: red)
        let played = score(2, 98.5)
        let input = RatingInput(songsById: [421: track], recordsByKey: ["421_3": score(3, 100.5, fc: "app"), "421_2": played],
                                scopes: [plate()], best50: Best50Summary(b35: [played], b15: []),
                                excluded: ["421_3", "421_2"], hasScores: true)
        let goals = [ChecklistGoal(isPlate: true, key: "orange", mode: .fc)]
        let rows = PlayQueueProjection.rows(waiting: waiting, input: input, goals: goals)
        XCTAssertEqual(rows.compactMap(\.chart), [purple, red])
        XCTAssertEqual(rows.compactMap(\.badge), ["MAS 13.7", "EXP 10.0"])
        XCTAssertEqual(rows.compactMap(\.currentText), ["100.5000%", "98.5000%"])
        XCTAssertEqual(rows.compactMap(\.context), ["已达成 FC", "目标 SS  可加 6 分"])
        waiting.set(false, chart: purple)
        XCTAssertEqual(PlayQueueProjection.rows(waiting: waiting, input: input, goals: goals).first?.id, rows.last?.id)
        XCTAssertTrue(PlayQueueProjection.rows(waiting: PlayQueue(), input: input).isEmpty)
    }

    func testOnlyTheExactGoalAndPrimaryPlateRangeCanClaimAChart() {
        let track = song()
        let waiting = PlayQueue(charts: [2, 3, 4].map { ChartRef(song: track, index: $0) })
        let plateGoal = ChecklistGoal(isPlate: true, key: "orange", mode: .fc)
        let level = ChecklistGoal(isPlate: false, key: "13+", mode: .sss)
        let other = ChecklistGoal(isPlate: false, key: "13", mode: .ap)
        var input = RatingInput(songs: [track], recordsByKey: [
            "421_2": score(2, 100.5), "421_3": score(3, 99.9876, fc: "fc"), "421_4": score(4, 100.5)
        ], scopes: [plate()], hasScores: true)
        let rows = PlayQueueProjection.rows(waiting: waiting, input: input, goals: [plateGoal, other, level])
        XCTAssertEqual(rows.map(\.context), [nil, "目标 SSS", nil])
        input.scopes = [plate(white: true)]
        let plateRows = PlayQueueProjection.rows(waiting: waiting, input: input, goals: [plateGoal, other])
        XCTAssertEqual(plateRows.map(\.context), [nil, "已达成 FC", "目标 FC"])
        input.isQuickSync = true
        XCTAssertEqual(PlayQueueProjection.rows(waiting: waiting, input: input, goals: [plateGoal]).last?.context,
                       "目标 FC  待完整同步")
        input.scopes = [plate(), plate()]
        XCTAssertNil(PlayQueueProjection.rows(waiting: waiting, input: input, goals: [plateGoal]).last?.context)
    }

    func testUnavailableReferencesAndLegacyKeysNeverBorrowASongOrScore() {
        let track = song()
        let ref = ChartRef(song: track, index: 4)
        var queue = PlayQueue(charts: [ref])
        queue.bind(["bad", "421_3"], songsById: [:])
        var input = RatingInput(songs: [track], recordsByKey: ["421_4": score(4, 100)], hasScores: true)
        for other in [song(422), song(title: "Replacement"), song(type: "DX"), song(disabled: true), song(count: 4)] {
            input.songsById = [other.numericId: other]
            let rows = PlayQueueProjection.rows(waiting: queue, input: input)
            XCTAssertEqual(rows.first?.chart, ref)
            XCTAssertEqual(rows.first?.title, "Sample")
            XCTAssertEqual(rows.first?.context, "当前区服暂无此谱")
            XCTAssertTrue(rows.allSatisfy { $0.song == nil && $0.currentText == nil })
            XCTAssertEqual(rows.compactMap(\.unresolvedKey), ["421_3", "bad"])
            XCTAssertEqual(Set(rows.map(\.id)).count, 3)
        }
        input.songsById = [421: track]
        input.catalogReady = false
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input).first?.context, "当前区服曲库未就绪")
        input.catalogReady = true
        let restored = PlayQueueProjection.rows(waiting: queue, input: input)
        XCTAssertEqual(restored.first?.song?.id, track.id)
        XCTAssertTrue(restored.dropFirst().allSatisfy { $0.chart == nil && $0.song == nil })
        XCTAssertEqual(restored.dropFirst().first?.badge, "MAS")
    }

    func testOnlyTheExactEditionCanUseCachedScoresAndMissingRequiresFullRecords() {
        let track = song()
        let stale = ChartRef(song: song(title: "Previous"), index: 2)
        let current = ChartRef(song: track, index: 2)
        let unplayed = ChartRef(song: track, index: 1)
        let waiting = PlayQueue(charts: [stale, current, unplayed])
        let played = score(2, 98.5)
        let input = RatingInput(songs: [track], best50: Best50Summary(b35: [played], b15: []), hasScores: true)
        let rows = PlayQueueProjection.rows(waiting: waiting, input: input)
        XCTAssertEqual(rows.map(\.currentText), [nil, "98.5000%", nil])
        XCTAssertEqual(rows.map(\.context), ["当前区服暂无此谱", "目标 SS  可加 6 分", nil])
        XCTAssertEqual(Set(rows.map(\.id)).count, rows.count)
        var complete = input
        complete.recordsByKey = ["421_2": played]
        XCTAssertEqual(PlayQueueProjection.rows(waiting: waiting, input: complete).last?.currentText, "未游玩")
        complete.isQuickSync = true
        XCTAssertNil(PlayQueueProjection.rows(waiting: waiting, input: complete).last?.currentText)
        let ambiguous = RatingInput(songs: [track, song(type: "DX")], hasScores: true)
        XCTAssertTrue(PlayQueueProjection.rows(waiting: waiting, input: ambiguous).allSatisfy { $0.song == nil })
    }

    func testConflictingAndMissingScoresDoNotInventProgress() {
        let track = song()
        let queue = PlayQueue(charts: [3, 2].map { ChartRef(song: track, index: $0) })
        let red = score(2, 98.5)
        var input = RatingInput(songs: [track], recordsByKey: ["421_2": red], scopes: [plate()],
                                best50: Best50Summary(b35: [red], b15: []), hasScores: true)
        let goals = [ChecklistGoal(isPlate: true, key: "orange", mode: .fc)]
        for bad in [score(3, 100, type: "DX"), score(2, 100), score(3, .nan), score(3, 0), score(3, 102)] {
            input.recordsByKey["421_3"] = bad
            let rows = PlayQueueProjection.rows(waiting: queue, input: input, goals: goals)
            XCTAssertEqual(rows.first?.song?.id, track.id)
            XCTAssertNil(rows.first?.currentText)
            XCTAssertEqual(rows.first?.context, "成绩待核对")
            XCTAssertEqual(rows.last?.context, "目标 SS  可加 6 分")
        }
        input.recordsByKey["421_3"] = score(3, 99.9, fc: "fc")
        input.best50 = Best50Summary(b35: [score(3, 99.9, type: "DX")], b15: [])
        XCTAssertEqual(PlayQueueProjection.rows(waiting: queue, input: input, goals: goals).first?.context, "成绩待核对")
        input.hasScores = false
        let guest = PlayQueueProjection.rows(waiting: queue, input: input, goals: goals)
        XCTAssertTrue(guest.allSatisfy { $0.currentText == nil && $0.context == nil && $0.song != nil })
    }
}
