import XCTest
@testable import Starfold

final class RatingBestListTests: XCTestCase {
    private func record(_ id: Int, index: Int = 3, combo: String = "", title: String = "Song") -> ProberRecord {
        ProberRecord(achievements: 100.5 - Double(id) / 100, ds: 13.5, fc: combo, levelIndex: index,
                     songId: id, title: title, type: "SD")
    }

    private func song(_ id: Int, type: String = "SD", title: String = "Song") -> SongData {
        SongData(
            basicInfo: .init(artist: "Demo", bpm: 150, from: "", genre: "Demo", isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "", notes: [100, 20, 10, 4]), count: 4),
            ds: [4, 7, 11.5, 13.5], oldDs: nil, id: String(id), level: ["4", "7", "11", "13"],
            title: title, type: type, alias: ["Alias \(id)"]
        )
    }

    func testRestingIndicatorFollowsTheSelectedPageEvenAfterALateOriginMeasurement() {
        let metrics = PagerMetrics<Int>(position: 1)
        XCTAssertEqual(metrics.position(for: 1), 1)
        metrics.measure(0)
        XCTAssertEqual(metrics.position(for: 1), 1)
        metrics.measure(0.375)
        XCTAssertEqual(metrics.position(for: 1), 0.375)
        XCTAssertEqual(metrics.position(for: 0), 0.375)
        metrics.measure(0.99999)
        XCTAssertEqual(metrics.position(for: 0), 0)
        metrics.measure(.nan)
        XCTAssertEqual(metrics.position(for: 1), 1)
    }

    func testTabTapTransitionHoldsOriginUntilScrollViewAdvances() {
        let metrics = PagerMetrics<Int>(position: 0)
        metrics.beginTransition(from: 0, to: 1)
        // Frame 0: selectedIndex is already 1, but scroll offset has not moved yet.
        XCTAssertEqual(metrics.position(for: 1), 0)
        // Pre-animation origin report must not teleport to 1.
        metrics.measure(0)
        XCTAssertEqual(metrics.position(for: 1), 0)
        // Scroll view starts advancing smoothly.
        metrics.measure(0.06)
        XCTAssertEqual(metrics.position(for: 1), 0.06)
        // Arrival settles cleanly and hands back control to selectedIndex.
        metrics.measure(1)
        XCTAssertEqual(metrics.position(for: 1), 1)
        // Interrupted transition that snaps back to 0 also settles cleanly.
        metrics.beginTransition(from: 1, to: 0)
        metrics.measure(0.92)
        XCTAssertEqual(metrics.position(for: 0), 0.92)
        metrics.measure(1)
        XCTAssertEqual(metrics.position(for: 1), 1)
    }

    func testPagerUsesTheRequestedCachedGroupAndPreservesOriginalRanks() {
        let old = [record(8), record(1, index: 2), record(1)]
        let current = (10...24).map { record($0) }
        let summary = Best50Summary(b35: old, b15: current)
        let catalog = [1: song(1)]
        XCTAssertEqual(RecommendBucket.allCases, [.b35, .b15])
        XCTAssertEqual(RatingBestList.bucket(for: 0), .b35)
        XCTAssertEqual(RatingBestList.bucket(for: 1), .b15)
        XCTAssertEqual(RatingBestList.bucket(for: -1), .b35)
        XCTAssertEqual(RatingBestList.bucket(for: 2), .b35)
        let first = RatingBestList(summary: summary, bucket: .b35, songsById: catalog)
        let second = RatingBestList(summary: summary, bucket: .b15, songsById: catalog)
        XCTAssertEqual(first.entries.map(\.record), old)
        XCTAssertEqual(first.entries.map(\.rank), [1, 2, 3])
        XCTAssertEqual(first.entries.compactMap { $0.song == nil ? nil : $0.record.levelIndex }, [2, 3])
        XCTAssertEqual(second.entries.map(\.record), current)
        XCTAssertEqual(second.entries.map(\.rank), Array(1...15))
        XCTAssertEqual(RatingBestList(summary: summary, index: 1, songsById: catalog).entries.map(\.record), current)
        let noOld = Best50Summary(b35: [], b15: current)
        XCTAssertTrue(RatingBestList(summary: noOld, index: 0, songsById: catalog).entries.isEmpty)
    }

    func testRecordDescriptionUsesGameStatusesAndNeverDisplaysDXPoints() {
        let score = ProberRecord(achievements: 100.5, ds: 13.5, fc: "app", fs: "fsdp", levelIndex: 3,
                                 rate: "sssp", songId: 1, title: "Fixture", type: "DX", dxScore: 654321)
        let description = score.bestRecordLabel(rank: 4, group: "B15", matched: true)
        XCTAssertEqual(description,
                       "B15，第 4 名，Fixture，DX，MAS，定数 13.5，达成率 100.5000%，Rating \(score.computedRating)，评级 SSS+，连击状态 AP+，同步状态 FSD+")
        let unknown = record(2, combo: "unknown").bestRecordLabel(rank: nil, matched: false)
        XCTAssertFalse(unknown.contains("连击状态"))
        XCTAssertFalse(unknown.contains("同步状态"))
        XCTAssertTrue(unknown.hasSuffix("谱面待核对"))
    }

    func testFixedHeaderOpensAPopulatedGroupWithoutReranking() {
        let current = (1...15).map { record($0) }
        let old = [record(18)]
        let summary = Best50Summary(b35: old, b15: current)
        XCTAssertEqual(summary.initialBestPage, 0)
        XCTAssertEqual(summary.b35Rating, old[0].computedRating)
        XCTAssertEqual(summary.b15Rating, current.reduce(0) { $0 + $1.computedRating })
        XCTAssertEqual(Best50Summary(b35: [], b15: current).initialBestPage, 1)
        XCTAssertEqual(Best50Summary(b35: old, b15: []).initialBestPage, 0)
        XCTAssertEqual(Best50Summary(b35: [], b15: []).initialBestPage, 0)
    }

    func testUnmatchedChartKeepsItsScoreWithoutOpeningAnotherChart() {
        let records = [record(1), record(2, index: 4), record(3), record(4)]
        let list = RatingBestList(summary: .init(b35: records, b15: []), index: 0,
                                  songsById: [1: song(1, type: "DX"), 2: song(2), 3: song(3), 4: song(5)])
        XCTAssertEqual(list.entries.map(\.record), records)
        XCTAssertEqual(list.entries.compactMap { $0.song?.id }, ["3"])
        XCTAssertTrue(list.entries[0].accessibilityLabel.contains("谱面待核对"))
    }

    func testCachedTitleAndChartTypeAreCheckedBeforeShowingOrOpeningSong() throws {
        let original = song(7, title: "Original")
        let summary = ScoreSyncEngine.best50(records: [record(7)], songsById: [7: original], region: .cn)
        let cached = try XCTUnwrap(summary.b35.first)
        var disabled = original
        disabled.isDisabled = true
        for other in [song(7, type: "DX", title: "Original"), song(7, title: "Replacement"), disabled] {
            let catalog = [7: other]
            XCTAssertNil(RatingBestList.matchedSong(cached, in: catalog))
            let list = RatingBestList(summary: summary, index: 0, songsById: catalog)
            XCTAssertEqual(list.entries.first?.record, cached)
            XCTAssertNil(list.entries.first?.song)
            let input = RatingInput(songsById: catalog, best50: summary, hasScores: true)
            XCTAssertNil(RatingShowcase(input: input).items.first?.entry.song)
        }
        let differentType = [7: song(7, type: "DX")]
        let reprojected = ScoreSyncEngine.best50(records: [record(7)], songsById: differentType, region: .cn)
        XCTAssertNil(RatingBestList.matchedSong(try XCTUnwrap(reprojected.b35.first), in: differentType))
    }

    func testRegionalProjectionUsesLocalizedTitlesForNavigation() throws {
        for region in MaimaiConstants.ServerRegion.allCases {
            let local = song(9, title: region == .cn ? "示例曲" : "サンプル")
            let catalog = [9: local]
            let raw = record(9, title: "Alias 9")
            let summary = ScoreSyncEngine.best50(records: [raw], songsById: catalog, region: region)
            let projected = try XCTUnwrap(summary.b35.first)
            XCTAssertEqual(projected.title, local.title)
            XCTAssertEqual(RatingBestList.matchedSong(projected, in: catalog), local)
            let list = RatingBestList(summary: summary, index: 0, songsById: catalog)
            XCTAssertEqual(list.entries.first?.song, local)
        }
        let blank = song(11, title: "\u{3000}")
        XCTAssertEqual(RatingBestList.matchedSong(record(11, title: blank.title), in: [11: blank]), blank)
    }
}
