import XCTest
@testable import Starfold

final class ArchiveRatingCardTests: XCTestCase {
    private func entry(_ rating: Int, b35: Int? = nil, b15: Int = 0) -> SyncHistoryEntry {
        SyncHistoryEntry(identityId: "sample", timestampEpochMs: 1_700_000_000_000, syncMode: .quick,
                         cnRating: rating, b35Rating: b35 ?? max(0, rating), b15Rating: b15,
                         recordCount: 50, playedSongsCount: 50, isBadgeBaseline: false)
    }

    func testNegativeRatingsAreRemovedBeforeWindowAndDelta() {
        let invalid = [entry(.min), entry(-1), entry(23, b35: -1), entry(45, b15: .min)]
        XCTAssertTrue(ArchiveRatingSeries(history: invalid).samples.isEmpty)
        let visible = (1...12).map { entry($0) }
        let history = [entry(20)] + invalid + visible + invalid
        let series = ArchiveRatingSeries(history: history)
        XCTAssertEqual(series.samples.map(\.entry), visible)
        XCTAssertEqual(series.samples.first?.delta, -19)
        XCTAssertEqual(series.samples.last?.delta, 1)
    }

    func testExtremeRatingsKeepExactDeltasAndBoundedCoordinates() {
        let series = ArchiveRatingSeries(history: [entry(.min), entry(0), entry(.max), entry(.min), entry(0)])
        XCTAssertEqual(series.samples.map(\.delta), [nil, Int.max, -Int.max])
        XCTAssertEqual(series.samples.map(\.y), [1, 0, 1])
        let adjacent = ArchiveRatingSeries(history: [entry(Int.max - 1), entry(.max)])
        XCTAssertEqual(adjacent.samples.last?.delta, 1)
        XCTAssertEqual(adjacent.samples.map(\.y), [1, 0])
    }

    func testBackfillInvalidatesSelectionEvenWithSameLengthAndTimestamps() {
        let history = [entry(10), entry(20)]
        let selection = ArchiveRatingSeries.Selection(history: history, index: 0)
        XCTAssertEqual(selection.index(in: history), 0)
        XCTAssertNil(selection.index(in: [entry(15), entry(20)]))
        XCTAssertNil(selection.index(in: history + [entry(30)]))
    }

    func testWindowKeepsSyncOrderAndPreviousRatingDespiteEqualTimestamps() {
        let history = (0..<100).map { entry(15_000 - $0) }
        let series = ArchiveRatingSeries(history: history)
        XCTAssertEqual(series.samples.map(\.entry), Array(history.suffix(12)))
        XCTAssertEqual(series.samples.first?.delta, -1)
        XCTAssertEqual(series.samples.first?.y, 0)
        XCTAssertEqual(series.samples.last?.y, 1)
        XCTAssertEqual(series.index(at: -0.1), 0)
        XCTAssertEqual(series.index(at: 0.5), 6)
        XCTAssertEqual(series.index(at: 1.1), 11)
        for (index, sample) in series.samples.enumerated() {
            XCTAssertEqual(series.index(at: sample.x), index)
        }
    }

    func testEmptySingleAndFlatHistory() {
        XCTAssertNil(ArchiveRatingSeries(history: []).index(at: 0.5))
        let single = ArchiveRatingSeries(history: [entry(15000)]).samples.first
        XCTAssertNil(single?.delta)
        XCTAssertEqual(single?.x, 0.5)
        XCTAssertEqual(single?.y, 0.5)
        let flat = ArchiveRatingSeries(history: [entry(15000), entry(15000)])
        XCTAssertEqual(flat.samples.map(\.y), [0.5, 0.5])
        XCTAssertEqual(flat.samples.last?.delta, 0)
    }
}
