import XCTest
@testable import Starfold

final class ArchiveRatingCardTests: XCTestCase {
    private func batch(_ seq: Int64, _ rating: Int?, b35: Int? = nil, b15: Int = 0,
                       time: Int64 = 1_700_000_000_000, mode: SyncMode = .quick,
                       catalog: String? = "cn", rules: String? = "v1", legacy: Bool = false,
                       hasScoreChange: Bool = true) -> ArchiveBatch {
        let entry = rating.map {
            SyncHistoryEntry(identityId: "sample", timestampEpochMs: time, syncMode: mode,
                             cnRating: $0, b35Rating: b35 ?? max(0, $0), b15Rating: b15,
                             recordCount: 50, playedSongsCount: 50, isBadgeBaseline: false)
        }
        return ArchiveBatch(seq: seq, observedAtMs: time, mode: mode, rating: entry,
                            catalog: catalog, rules: rules, isLegacy: legacy, hasScoreChange: hasScoreChange)
    }

    func testWindowKeepsSequenceAndPredecessorDespiteEqualTimestamps() {
        let history = (1...100).map { batch(Int64($0), 15_000 - $0) }
        let series = ArchiveRatingSeries(batches: history + [batch(101, nil)])
        XCTAssertEqual(series.samples.map(\.seq), Array(Int64(89)...100))
        XCTAssertEqual(series.selection(for: 89)?.delta, ArchiveRatingSeries.Delta(total: -1, b35: -1, b15: 0))
        XCTAssertEqual(series.selection(for: 2)?.batch, history[1])
        XCTAssertEqual(series.samples.first?.y, 0)
        XCTAssertEqual(series.samples.last?.y, 1)
        XCTAssertEqual(series.seq(at: -0.1), 89)
        XCTAssertEqual(series.seq(at: 0.5), 95)
        XCTAssertEqual(series.seq(at: 1.1), 100)
        for sample in series.samples {
            XCTAssertEqual(series.seq(at: sample.x), sample.seq)
        }
    }

    func testInvalidOrMissingSettlementCannotBeSkippedForDelta() {
        let history = [batch(1, 10), batch(2, Int.min), batch(3, 23, b35: -1), batch(4, 45, b15: .min),
                       batch(5, 20), batch(6, nil), batch(7, 30), batch(9, 40), batch(10, -1)]
        let series = ArchiveRatingSeries(batches: history)
        XCTAssertEqual(series.samples.map(\.seq), [1, 5, 7, 9])
        for seq in [Int64(5), 7, 9] {
            XCTAssertNil(series.selection(for: seq)?.delta)
            XCTAssertEqual(series.selection(for: seq)?.note, "缺少上次结算记录")
        }
    }

    func testMissingOrChangedInputsHideDeltaWhileLegacyComputesDelta() throws {
        let first = batch(1, 10)
        for pair in [
            [first, batch(2, 11, catalog: "new")], [first, batch(2, 11, rules: "v2")],
            [batch(1, 10, catalog: nil), batch(2, 11, catalog: nil)],
            [batch(1, 10, rules: ""), batch(2, 11, rules: "")]
        ] {
            let selected = try XCTUnwrap(ArchiveRatingSeries(batches: pair).selection(for: 2))
            XCTAssertNil(selected.delta)
            XCTAssertFalse(selected.value.contains("较上次"))
            XCTAssertNotNil(selected.note)
            XCTAssertEqual(selected.batch.rating?.cnRating, 11)
        }
        for pair in [
            [batch(1, 15_000, b35: 10_490, b15: 4_510, legacy: true),
             batch(2, 15_014, b35: 10_504, b15: 4_510)],
            [batch(1, 15_000, b35: 10_490, b15: 4_510, legacy: true),
             batch(2, 15_014, b35: 10_504, b15: 4_510, legacy: true)]
        ] {
            let selected = try XCTUnwrap(ArchiveRatingSeries(batches: pair).selection(for: 2))
            XCTAssertEqual(selected.delta, ArchiveRatingSeries.Delta(total: 14, b35: 14, b15: 0))
            XCTAssertNil(selected.note)
        }
        let soloLegacy = try XCTUnwrap(ArchiveRatingSeries(batches: [batch(1, 15_000, legacy: true)]).selection(for: 1))
        XCTAssertNil(soloLegacy.delta)
        XCTAssertEqual(soloLegacy.note, "旧版摘要")
    }

    func testUnchangedSyncsAreSkippedWithoutBreakingContiguousDelta() throws {
        let series = ArchiveRatingSeries(batches: [
            batch(1, 15_000, b35: 10_490, b15: 4_510, hasScoreChange: true),
            batch(2, 15_000, b35: 10_490, b15: 4_510, hasScoreChange: false),
            batch(3, 15_000, b35: 10_490, b15: 4_510, hasScoreChange: false),
            batch(4, 15_000, b35: 10_490, b15: 4_510, hasScoreChange: true),
            batch(5, 15_000, b35: 10_490, b15: 4_510, hasScoreChange: false),
            batch(6, 15_014, b35: 10_504, b15: 4_510, hasScoreChange: true)
        ])
        XCTAssertEqual(series.batches.map(\.seq), [1, 4, 6])
        XCTAssertEqual(series.samples.map(\.seq), [1, 4, 6])
        XCTAssertEqual(series.selection(for: 4)?.delta, ArchiveRatingSeries.Delta(total: 0, b35: 0, b15: 0))
        XCTAssertEqual(series.selection(for: 6)?.delta, ArchiveRatingSeries.Delta(total: 14, b35: 14, b15: 0))
        XCTAssertNil(series.selection(for: 6)?.note)
    }

    func testPendingIsSelectableAndBackfillKeepsSequence() throws {
        let first = batch(1, 14_900, mode: .lxns)
        let pending = batch(2, nil, time: 1_700_000_120_000, mode: .divingFish)
        let series = ArchiveRatingSeries(batches: [first, pending])
        let selected = try XCTUnwrap(series.selection(for: 2))
        XCTAssertEqual(selected.timestamp, ArchiveDisplay.time(pending.observedAtMs) + " · " + ArchiveDisplay.mode(.divingFish))
        XCTAssertEqual(selected.note, "最近结算 \(ArchiveDisplay.time(first.observedAtMs)) · 14900")
        XCTAssertTrue(selected.value.contains("Rating 待计算"))
        XCTAssertFalse(selected.value.contains("B35"))
        XCTAssertNil(selected.delta)
        XCTAssertEqual(series.selection(for: 999)?.batch, pending)
        XCTAssertEqual(series.samples.map(\.seq), [1])
        let settled = batch(2, 15_000, b35: 10_000, b15: 5_000, time: pending.observedAtMs, mode: pending.mode)
        let updated = ArchiveRatingSeries(batches: [first, settled])
        let result = try XCTUnwrap(updated.selection(for: selected.batch.seq))
        XCTAssertEqual(result.delta, ArchiveRatingSeries.Delta(total: 100, b35: -4900, b15: 5000))
        XCTAssertTrue(result.value.contains("总分 15000，较上次增加 100，B35 10000，较上次减少 4900，B15 5000，较上次增加 5000"))
        XCTAssertNil(result.note)
    }

    func testFlatTotalKeepsOppositeComponentChangesAndShortDates() throws {
        let first = batch(1, 15_000, b35: 10_000, b15: 5_000)
        let last = batch(2, 15_000, b35: 10_042, b15: 4_958, time: 1_700_172_800_000, mode: .lxns)
        let series = ArchiveRatingSeries(batches: [first, last])
        let selected = try XCTUnwrap(series.selection(for: 2))
        let delta = try XCTUnwrap(selected.delta)
        XCTAssertEqual(delta, ArchiveRatingSeries.Delta(total: 0, b35: 42, b15: -42))
        XCTAssertEqual([delta.total, delta.b35, delta.b15].map(ArchiveRatingSeries.Delta.label), ["持平", "+42", "-42"])
        XCTAssertEqual(selected.value, selected.timestamp + "，总分 15000，与上次持平，B35 10042，较上次增加 42，B15 4958，较上次减少 42")
        XCTAssertEqual(selected.shortTimestamp, String(ArchiveDisplay.time(last.observedAtMs).suffix(11)) + " · " + ArchiveDisplay.mode(.lxns))
        XCTAssertEqual(series.samples.map(\.day), [first, last].map { String(ArchiveDisplay.time($0.observedAtMs).suffix(11).prefix(5)) })
    }

    func testExtremeRatingsKeepExactDeltasAndBoundedCoordinates() {
        let series = ArchiveRatingSeries(batches: [batch(1, 0), batch(2, Int.max), batch(3, 0)])
        XCTAssertEqual(series.selection(for: 2)?.delta?.total, Int.max)
        XCTAssertEqual(series.selection(for: 3)?.delta?.total, -Int.max)
        XCTAssertEqual(series.samples.map(\.y), [1, 0, 1])
        let adjacent = ArchiveRatingSeries(batches: [batch(1, Int.max - 1), batch(2, Int.max)])
        XCTAssertEqual(adjacent.selection(for: 2)?.delta?.total, 1)
        XCTAssertEqual(adjacent.samples.map(\.y), [1, 0])
    }

    func testEmptyPendingOnlySingleAndFlatHistory() {
        let empty = ArchiveRatingSeries(batches: [])
        XCTAssertNil(empty.seq(at: 0.5))
        XCTAssertNil(empty.selection(for: 1))
        let pending = ArchiveRatingSeries(batches: [batch(1, nil)])
        XCTAssertTrue(pending.samples.isEmpty)
        XCTAssertNil(pending.selection(for: 1)?.note)
        XCTAssertEqual(pending.selection(for: 1)?.batch.seq, 1)
        let single = ArchiveRatingSeries(batches: [batch(1, 15_000)])
        XCTAssertNil(single.selection(for: 1)?.delta)
        XCTAssertEqual(single.samples.first?.x, 0.5)
        XCTAssertEqual(single.samples.first?.y, 0.5)
        let flat = ArchiveRatingSeries(batches: [batch(1, 15_000), batch(2, 15_000)])
        XCTAssertEqual(flat.samples.map(\.y), [0.5, 0.5])
        XCTAssertEqual(flat.selection(for: 2)?.delta, ArchiveRatingSeries.Delta(total: 0, b35: 0, b15: 0))
    }
}
