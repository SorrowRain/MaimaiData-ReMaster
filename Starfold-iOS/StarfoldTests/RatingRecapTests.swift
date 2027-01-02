import XCTest
@testable import Starfold

final class RatingRecapTests: XCTestCase {
    private let time: Int64 = 1_700_000_000_000

    private func batch(_ seq: Int64, _ total: Int?, catalog: String = "cn", mode: SyncMode = .quick,
                       b35: Int? = nil, b15: Int = 0, hasScoreChange: Bool = true) -> ArchiveBatch {
        let rating = total.map {
            SyncHistoryEntry(identityId: "sample", timestampEpochMs: time, syncMode: mode,
                             cnRating: $0, b35Rating: b35 ?? max(0, $0), b15Rating: b15,
                             recordCount: 12, playedSongsCount: 10, isBadgeBaseline: false)
        }
        return ArchiveBatch(seq: seq, observedAtMs: time, mode: mode, rating: rating,
                            catalog: catalog, rules: "v1", isLegacy: catalog == "legacy",
                            hasScoreChange: hasScoreChange)
    }

    private func archive(_ batches: ArchiveBatch...) -> PlayerArchiveSnapshot {
        PlayerArchiveSnapshot(batches: batches, currentCharts: 12, currentSongs: 10, profile: nil)
    }

    private func review(_ seq: Int64, kinds: [ArchiveChangeKind]?, preview: [ArchivePlayEntry] = [],
                        before: ArchiveScoreValue? = nil) -> ArchiveReview {
        let comparison = kinds.map { kinds in
            let changes = kinds.enumerated().map { index, kind in
                ArchiveChange(songId: index + 1, levelIndex: 3, title: "Sample", before: index == 0 ? before : nil,
                              after: ArchiveScoreValue(achievements: 99, dxScore: 100, fc: "", fs: ""),
                              kind: kind, type: "DX")
            }
            return ArchiveComparison(previousAtMs: time, changes: changes)
        }
        return ArchiveReview(seq: seq, comparison: comparison, playsAtMs: time - 500, preview: preview)
    }

    private var ranked: [ArchivePlayEntry] {
        [21, 10, 7, 7].enumerated().map { index, count in
            ArchivePlayEntry(songId: index + 1, levelIndex: 3, playCount: Int64(count), title: "Sample")
        }
    }

    func testUnchangedLatestSyncKeepsLastTrendPointAndShowsUnchangedReview() {
        let snapshot = archive(
            batch(1, 15_000, hasScoreChange: true),
            batch(2, 15_014, hasScoreChange: true),
            batch(3, 15_014, hasScoreChange: false)
        )
        let latestReview = review(3, kinds: [])
        let recap = RatingRecap(archive: snapshot, review: latestReview)
        XCTAssertEqual(recap.series.samples.map(\.seq), [1, 2])
        XCTAssertEqual(recap.latest?.batch.seq, 2)
        XCTAssertEqual(recap.delta, 14)
        XCTAssertEqual(recap.historyStatus, "+14")
        XCTAssertEqual(recap.changeCount, 0)
        XCTAssertEqual(recap.changeStatus, "成绩未变")
    }

    func testEmptyLegacyAndStaleReviewsHaveNoComparison() {
        let stale = review(2, kinds: [.newChart])
        for snapshot in [PlayerArchiveSnapshot.empty, archive(batch(2, 100, catalog: "legacy")),
                         archive(batch(1, 100), batch(2, 101), batch(3, -1)), archive(batch(3, 100))] {
            let recap = RatingRecap(archive: snapshot, review: stale, includePlays: true)
            XCTAssertNil(recap.delta)
            XCTAssertNil(recap.review)
            XCTAssertNil(recap.changeCount)
            XCTAssertTrue(recap.review?.comparison?.changes.isEmpty ?? true)
            XCTAssertNil(recap.leadingChange)
            XCTAssertNil(recap.playTimestamp)
            XCTAssertTrue(recap.popular.isEmpty)
        }
    }

    func testSameTimestampKeepsSequenceAndLeadingChange() {
        let snapshot = archive(batch(8, 100), batch(9, 108))
        let latest = review(9, kinds: [.achievement, .dx, .badge, .newChart, .newChart, .restored, .correction],
                            before: ArchiveScoreValue(achievements: 98.875, dxScore: 100, fc: "", fs: ""))
        let recap = RatingRecap(archive: snapshot, review: latest)
        XCTAssertEqual(recap.delta, 8)
        XCTAssertEqual(recap.changeCount, 6)
        XCTAssertEqual(recap.review?.comparison?.changes.count, 7)
        XCTAssertEqual(latest.comparison?.changes.count, 7)
        XCTAssertEqual(RatingHistoryStatus.summary(latest).title, "查看 6 张谱面变化")
        XCTAssertEqual(recap.historyStatus, "+8")
        XCTAssertEqual(recap.leadingChange?.row, latest.comparison?.changes.first)
        XCTAssertEqual(recap.leadingChange?.label, "达成率 +0.1250%")
        XCTAssertEqual(RatingHistoryStatus.summary(latest).action, .open)
    }

    func testPendingOrChangedCatalogKeepsScoreComparisonWithoutReusingAnOldDelta() {
        let latest = review(3, kinds: [])
        for last in [batch(3, nil), batch(3, 130, catalog: "new")] {
            let recap = RatingRecap(archive: archive(batch(1, 100), batch(2, 111), last), review: latest)
            XCTAssertNil(recap.delta)
            XCTAssertEqual(recap.changeCount, 0)
            XCTAssertTrue(recap.review?.comparison?.changes.isEmpty ?? true)
            XCTAssertNil(recap.leadingChange)
            XCTAssertEqual(recap.historyStatus, last.rating == nil ? "Rating 待计算" : "曲库或算分规则已变，无法比较增量")
            XCTAssertEqual(recap.changeStatus, "成绩未变")
            XCTAssertNil(RatingHistoryStatus.summary(latest).action)
            XCTAssertEqual(RatingHistoryStatus.summary(latest).title, "成绩未变")
        }
    }

    func testFirstSaveUsesExistingPreviewOnlyWhenRequested() {
        let snapshot = archive(batch(1, 100))
        let first = review(1, kinds: nil, preview: Array(ranked.prefix(3)))
        let recap = RatingRecap(archive: snapshot, review: first, includePlays: true)
        XCTAssertNil(recap.changeCount)
        XCTAssertEqual(recap.historyStatus, "首次结算")
        XCTAssertEqual(recap.changeStatus, "本机首次收录")
        XCTAssertEqual(recap.popular, first.preview)
        XCTAssertTrue(RatingRecap(archive: snapshot, review: first).popular.isEmpty)
        XCTAssertEqual(RatingHistoryStatus.summary(first).title, "本机首次收录")
        XCTAssertNil(RatingHistoryStatus.summary(first).action)
    }

    func testQuickSyncKeepsEarlierFullObservationAndOnlyItsTopThreeTotals() {
        let snapshot = archive(batch(1, 100), batch(2, 100))
        let stamp = time - 86_400_000
        let latest = ArchiveReview(seq: 2, comparison: review(2, kinds: []).comparison,
                                   playsAtMs: stamp, preview: [])
        let table = ArchivePlayTable(observedAtMs: stamp, entries: ranked, increases: Array(ranked.reversed()))
        let recap = RatingRecap(archive: snapshot, review: latest, includePlays: true, plays: table)
        XCTAssertEqual(recap.delta, 0)
        XCTAssertEqual(recap.popular.map(\.songId), [1, 2, 3])
        XCTAssertEqual(recap.review?.playsAtMs, stamp)
        XCTAssertEqual(recap.playTimestamp, ArchiveDisplay.time(stamp) + " 完整同步")
        let stale = ArchivePlayTable(observedAtMs: time, entries: ranked)
        XCTAssertTrue(RatingRecap(archive: snapshot, review: latest, includePlays: true, plays: stale).popular.isEmpty)
    }

    func testInvalidComponentsAndLegacyRecordsNeverCreateAComparison() {
        for last in [batch(2, 100, b35: -1), batch(2, 100, b15: -1)] {
            let recap = RatingRecap(archive: archive(batch(1, 90), last), review: review(2, kinds: [.newChart]))
            XCTAssertNil(recap.latest)
            XCTAssertNil(recap.leadingChange)
            XCTAssertNil(recap.delta)
        }
        let legacy = RatingRecap(archive: archive(batch(1, 100, catalog: "legacy")))
        XCTAssertEqual(legacy.historyStatus, "旧版摘要")
        XCTAssertEqual(legacy.changeStatus, "旧版摘要")
    }

    func testSameSongKeepsSeparateChartCountsAndFullObservationTime() {
        let rows = [0, 1, 2].map { ArchivePlayEntry(songId: 21, levelIndex: $0, playCount: 12, title: "Sample") }
        let first = ArchiveReview(seq: 1, comparison: nil, playsAtMs: time, preview: rows)
        let full = archive(batch(1, 100, mode: .full))
        let recap = RatingRecap(archive: full, review: first, includePlays: true)
        XCTAssertEqual(recap.popular, rows)
        XCTAssertEqual(recap.playTimestamp, ArchiveDisplay.time(time) + " 完整同步")
        XCTAssertEqual(RatingRecap(archive: full).emptyPlayStatus, "等待完整同步")
        let empty = RatingRecap(archive: full, review: review(1, kinds: nil), includePlays: true)
        XCTAssertEqual(empty.emptyPlayStatus, "暂无常玩谱面")
    }

    func testDXOnlyReviewRequiresOptInWithoutHidingOtherChanges() {
        let snapshot = archive(batch(1, 90), batch(2, 100))
        let old = ArchiveScoreValue(achievements: 99, dxScore: 98, fc: "", fs: "")
        let latest = review(2, kinds: [.dx], before: old)
        let dx = RatingRecap(archive: snapshot, review: latest)
        XCTAssertEqual(dx.review?.comparison?.hasDXChanges, true)
        XCTAssertEqual(dx.changeCount, 0)
        XCTAssertNil(dx.leadingChange)
        XCTAssertEqual(dx.changeStatus, "成绩未变")
        XCTAssertNil(RatingHistoryStatus.summary(latest).action)
        XCTAssertEqual(latest.comparison?.changes.first?.rowText.detail, "DX 98 → 100")
        let mixed = review(2, kinds: [.dx, .badge, .newChart, .correction], before: old)
        let recap = RatingRecap(archive: snapshot, review: mixed)
        XCTAssertEqual(recap.changeCount, 3)
        XCTAssertEqual(recap.leadingChange?.row.kind, .badge)
        XCTAssertEqual(recap.changeStatus, "查看 3 张谱面变化")
        XCTAssertEqual(mixed.comparison?.defaultChanges.map(\.kind), [.badge, .newChart, .correction])
        let correction = RatingRecap(archive: snapshot, review: review(2, kinds: [.correction], before: old))
        XCTAssertEqual(correction.leadingChange?.label, "成绩修正")
        for kind in ArchiveChangeKind.allCases where kind != .dx {
            let noBaseline = RatingRecap(archive: snapshot, review: review(2, kinds: [kind]))
            XCTAssertEqual(noBaseline.leadingChange?.label, kind.heading)
        }
    }

    func testDXOnlyPreferenceUpdatesCachedHistoryAndRecap() {
        let snapshot = archive(batch(1, 100), batch(2, 100))
        let latest = review(2, kinds: [.dx], before: ArchiveScoreValue(achievements: 99, dxScore: 98, fc: "", fs: ""))
        let status = RatingHistoryStatus.summary(latest)
        let shown = RatingRecap(archive: snapshot, review: latest, includeDXChanges: true)
        XCTAssertEqual(shown.leadingChange?.label, "DX 分提升")
        XCTAssertEqual(shown.changeCount, 1)
        XCTAssertEqual(shown.changeStatus, "查看 1 张谱面变化")
        XCTAssertEqual(status.visible(includeDX: true).title, shown.changeStatus)
        XCTAssertEqual(status.visible(includeDX: false).title, "成绩未变")
        XCTAssertNil(status.visible(includeDX: false).action)
        XCTAssertEqual(status.visible(includeDX: true).action, .open)
        XCTAssertEqual(RatingHistoryStatus.summary(review(2, kinds: [])).visible(includeDX: true).title, "成绩未变")
    }

    func testDXPreferenceAndPlayPreviewAreIndependent() throws {
        let snapshot = archive(batch(1, 100), batch(2, 100))
        let latest = review(2, kinds: [.dx, .badge, .correction])
        let comparison = try XCTUnwrap(latest.comparison)
        let table = ArchivePlayTable(observedAtMs: try XCTUnwrap(latest.playsAtMs), entries: ranked)
        let status = RatingHistoryStatus.summary(latest)
        for includeDX in [false, true] {
            let rows = comparison.visibleChanges(includeDX: includeDX)
            XCTAssertEqual(rows.map(\.kind), includeDX ? [.dx, .badge, .correction] : [.badge, .correction])
            for includePlays in [false, true] {
                let recap = RatingRecap(archive: snapshot, review: latest, includePlays: includePlays,
                                        plays: table, includeDXChanges: includeDX)
                XCTAssertEqual(recap.changeCount, rows.count)
                XCTAssertEqual(recap.leadingChange?.row, rows.first)
                XCTAssertEqual(recap.changeStatus, "查看 \(rows.count) 张谱面变化")
                XCTAssertEqual(status.visible(includeDX: includeDX).title, recap.changeStatus)
                XCTAssertEqual(recap.popular, includePlays ? Array(ranked.prefix(3)) : [])
            }
        }
    }

    func testJacketMustMatchTitleDomesticIdTypeAndChart() {
        func song(_ id: Int, _ type: String) -> SongData {
            SongData(basicInfo: .init(artist: "Demo", bpm: 120, from: "", genre: "Demo", isNew: false,
                                      title: "Sample", version: ""),
                     charts: [.init(charter: "", notes: [1, 2, 3, 4])], ds: [3], oldDs: nil,
                     id: String(id), level: ["3"], title: "Sample", type: type)
        }
        func entry(_ index: Int = 0, title: String = "Sample") -> ArchivePlayEntry {
            ArchivePlayEntry(songId: 21, levelIndex: index, playCount: 2, title: title)
        }
        let match = song(21, "SD")
        XCTAssertEqual(entry().matchedSong(in: [21: match]), match)
        XCTAssertNil(entry().matchedSong(in: [21: song(22, "SD")]))
        XCTAssertNil(entry().matchedSong(in: [21: song(21, "DX")]))
        XCTAssertNil(entry(1).matchedSong(in: [21: match]))
        XCTAssertNil(entry(title: "Other").matchedSong(in: [21: match]))
        var overseas = match
        overseas.preferRemoteCover = true
        XCTAssertNil(entry().matchedSong(in: [21: overseas]))
    }
}
