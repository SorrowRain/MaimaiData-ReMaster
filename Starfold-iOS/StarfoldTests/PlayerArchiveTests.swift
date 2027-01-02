import XCTest
@testable import Starfold

final class PlayerArchiveTests: XCTestCase {
    private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private lazy var store = RecordRepository(directoryURL: directory)
    private var player = PlayerIdentity(selfHosted: SelfHostedBinding(
        externalUserId: 1, displayName: "A", playerRating: nil, boundAtEpochMs: 1, playCount: 999))

    override func setUpWithError() throws {
        try super.setUpWithError()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try player.recordBindingChange(.selfHosted, from: nil)
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: directory)
        try super.tearDownWithError()
    }

    private func score(_ song: Int, _ value: Double = 99, level: Int = 3, ds: Double = 12) -> ProberRecord {
        ProberRecord(achievements: value, ds: ds, levelIndex: level, songId: song, title: "Track \(song)", type: "SD")
    }

    private func change(_ song: Int, _ level: Int, _ before: Double?, _ after: Double,
                        _ kind: ArchiveChangeKind) -> ArchiveChange {
        func value(_ achievement: Double) -> ArchiveScoreValue {
            ArchiveScoreValue(achievements: achievement, dxScore: 0, fc: "", fs: "")
        }
        return ArchiveChange(songId: song, levelIndex: level, title: "Track \(song)",
                             before: before.map(value), after: value(after), kind: kind, type: "SD")
    }

    private func comparison(_ seq: Int64) throws -> ArchiveComparison {
        try XCTUnwrap(store.loadArchiveReview(player, seq: seq).comparison)
    }

    private func chart(_ song: Int, _ count: Int, level: Int = 3) -> ArchiveChart {
        ArchiveChart(key: "\(song):\(level)", songId: song, levelIndex: level, playCount: count)
    }

    private func sample(_ source: String, _ time: Int64, coverage: String = "complete",
                        charts: [ArchiveChart] = [], fields: [String: String] = [:]) -> ArchiveObservation {
        var result = SourceSample(source: source, coverage: coverage, charts: charts, fields: fields).observation(for: player)
        result.observedAt = time
        return result
    }

    private func save(_ time: Int64, _ rows: [ProberRecord], _ samples: [ArchiveObservation]) throws {
        try store.save(rows, for: player, ticket: SyncGenerations().capture(player.id),
                       mode: samples.contains { $0.source == "cn.full" } ? .full : .quick,
                       time: time, observations: samples, songs: [:])
    }

    private func writeLegacyHistory(validCount: Int = 102) throws {
        var legacy = Data()
        for n in 1...102 {
            let invalid = n > validCount
            let row = SyncHistoryEntry(identityId: player.id, timestampEpochMs: Int64(n), syncMode: .quick,
                                       cnRating: invalid && n % 3 == 0 ? -1 : n,
                                       b35Rating: invalid && n % 3 == 1 ? -1 : n,
                                       b15Rating: invalid && n % 3 == 2 ? -1 : 0,
                                       recordCount: 1, playedSongsCount: 1, isBadgeBaseline: false)
            legacy.append(try JSONEncoder().encode(row))
            legacy.append(10)
        }
        try legacy.write(to: directory.appendingPathComponent("history_identity_\(player.id).jsonl"))
    }

    func testInvalidRatingsAreFilteredBeforeHistoryLimitWithoutChangingStoredHistory() throws {
        try writeLegacyHistory(validCount: 13)
        try save(200, [score(1)], [sample("cn.quick", 201)])
        let preview = try store.loadPlayerArchive(player)
        XCTAssertEqual(preview.batches.compactMap { $0.rating?.cnRating }, Array(1...13))
        let stored = try store.loadHistory(for: player)
        XCTAssertEqual(stored.count, 100)
        XCTAssertEqual(stored.last?.cnRating, -1)
    }

    func testExistingArchiveGainsChangeIndexOnlyOnTheNextCommit() throws {
        try save(1, [score(1)], [sample("cn.quick", 1)])
        let file = directory.appendingPathComponent("ScoreArchives/\(player.id).sqlite")
        let index = "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='score_end_sequence'"
        try ArchiveDatabase(file, create: false).run("DROP INDEX score_end_sequence")
        XCTAssertEqual(try store.loadPlayerArchive(player).currentCharts, 1)
        XCTAssertEqual(try ArchiveDatabase(file, create: false).scalar(index), "0")
        try save(1, [score(1, 100)], [sample("cn.quick", 1)])
        XCTAssertEqual(try ArchiveDatabase(file, create: false).scalar(index), "1")
        XCTAssertEqual(try comparison(2).changes, [change(1, 3, 99, 100, .achievement)])
    }

    func testOptionalIndexFailureCannotRejectAValidScoreCommit() throws {
        try save(10, [score(1)], [sample("cn.quick", 10)])
        let file = directory.appendingPathComponent("ScoreArchives/\(player.id).sqlite")
        try ArchiveDatabase(file, create: false).run("DROP INDEX score_end_sequence")
        // This name collision fails the DDL deterministically, without filling the test device.
        try ArchiveDatabase(file, create: false).run("CREATE VIEW score_end_sequence AS SELECT 1")
        try save(20, [score(1, 100)], [sample("cn.quick", 20)])
        XCTAssertEqual(try comparison(2).changes, [change(1, 3, 99, 100, .achievement)])
        try ArchiveDatabase(file, create: false).run("DROP VIEW score_end_sequence")
        try save(30, [score(1, 100)], [sample("cn.quick", 30)])
        let index = "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='score_end_sequence'"
        XCTAssertEqual(try ArchiveDatabase(file, create: false).scalar(index), "1")
        XCTAssertTrue(try comparison(3).changes.isEmpty)
    }

    func testPendingSavesCompareAdjacentChartsButNeverLegacyHistory() throws {
        XCTAssertEqual(try store.loadPlayerArchive(player), .empty)
        try writeLegacyHistory()
        try JSONEncoder().encode([score(1, 50)]).write(to: directory.appendingPathComponent("records_identity_\(player.id).json"))
        try save(200, [score(1), score(4)], [sample("lxns", 201)])
        let first = try store.loadPlayerArchive(player)
        let initial = try XCTUnwrap(first.batches.last)
        XCTAssertEqual(initial.observedAtMs, 200)
        XCTAssertFalse(initial.isLegacy)
        XCTAssertNil(initial.rating)
        XCTAssertNil(try store.loadArchiveReview(player, seq: initial.seq).comparison)
        XCTAssertNil(first.profile)
        XCTAssertNil(try store.loadArchivePlays(player))
        try save(300, [score(1), score(1, 97, level: 2), score(2, 100), score(3)], [sample("divingFish", 301)])
        let second = try XCTUnwrap(store.loadPlayerArchive(player).batches.last)
        let current = [score(4, 100), score(5), score(3, ds: 13), score(2, 98), score(1, 100.1234), score(1, 99, level: 2)]
        try save(250, current, [sample("cn.quick", 333)])
        let result = try store.loadPlayerArchive(player)
        let history = result.batches.compactMap(\.rating)
        XCTAssertEqual(history.map(\.cnRating), Array(3...102))
        XCTAssertEqual(history, try store.loadHistory(for: player))
        XCTAssertEqual(result.currentCharts, 6)
        XCTAssertEqual(result.currentSongs, 5)
        let selected = try XCTUnwrap(result.batches.last)
        XCTAssertEqual(selected.observedAtMs, 250)
        XCTAssertNil(selected.rating)
        XCTAssertEqual(result.batches.filter { !$0.isLegacy }, [selected])
        XCTAssertEqual(try comparison(second.seq).previousAtMs, 200)
        XCTAssertEqual(try comparison(selected.seq), ArchiveComparison(previousAtMs: 300, changes: [
            change(1, 2, 97, 99, .achievement),
            change(1, 3, 99, 100.1234, .achievement),
            change(5, 3, nil, 99, .newChart),
            change(4, 3, nil, 100, .restored),
            change(2, 3, 100, 98, .correction)
        ]))
        let earlier = try store.loadArchiveChart(player, songId: 4, levelIndex: 3, through: second.seq)
        XCTAssertEqual(earlier.points.map(\.observedAtMs), [200])
        let restored = try store.loadArchiveChart(player, songId: 4, levelIndex: 3, through: selected.seq)
        XCTAssertEqual(restored.points.map(\.observedAtMs), [250, 200])
        XCTAssertEqual(restored.points.map(\.isRestored), [true, false])

        try save(400, current, [sample("cn.quick", 401)])
        let unchanged = try XCTUnwrap(store.loadPlayerArchive(player).batches.last)
        XCTAssertEqual(unchanged.observedAtMs, 400)
        let review = try store.loadArchiveReview(player, seq: unchanged.seq)
        XCTAssertEqual(review.comparison, ArchiveComparison(previousAtMs: 250, changes: []))
    }

    func testDXOnlyComparisonRemainsSeparateFromDefaultChanges() throws {
        let dx = ProberRecord(achievements: 100, ds: 12, levelIndex: 3, songId: 1, title: "Track 1", type: "SD", dxScore: 100)
        try save(1, [score(1)], [sample("cn.quick", 1)])
        try save(2, [score(1, 100)], [sample("cn.quick", 2)])
        try save(3, [dx], [sample("cn.quick", 3)])
        let onlyDX = try store.loadArchiveReview(player, seq: 3)
        XCTAssertEqual(onlyDX.comparison?.changes.map(\.kind), [.dx])
        XCTAssertEqual(onlyDX.comparison?.defaultChanges, [])
    }

    func testProfileIsOneObservationIncludingMissingAndUnchangedFields() throws {
        let fields = ["playCount": "3000000000", "highestRating": "14500", "firstPlayDate": #""2020/1/2""#,
                      "lastPlayDate": #""2026-12-31 10:00""#, "lastDataVersion": #""1.23""#,
                      "iconId": "1", "plateId": "2", "frameId": "3", "partnerId": "4", "titleId": "5"]
        for n: Int64 in [10, 20] {
            try save(n, [score(1)], [sample("cn.profile", n + 1, fields: fields)])
        }
        try save(30, [score(1)], [sample("cn.profile", 31, coverage: "failed"),
                                 sample("cn.preview", 32, fields: ["iconId": "999"]),
                                 sample("lxns", 33, fields: ["frameId": "999"])])
        XCTAssertEqual(try store.loadPlayerArchive(player).profile, ArchiveGameProfile(
            observedAtMs: 21, playCount: 3_000_000_000, highestRating: 14500,
            firstPlayDate: "2020/1/2", lastPlayDate: "2026-12-31 10:00", lastDataVersion: "1.23",
            iconId: 1, nameplateId: 2, frameId: 3, partnerId: 4))
        try save(40, [score(1)], [sample("backend.full", 41, fields: ["playCount": "0", "lastPlayDate": "null",
                                                                     "lastDataVersion": #"" ""#])])
        let full = try XCTUnwrap(store.loadPlayerArchive(player).profile)
        XCTAssertEqual(full.observedAtMs, 41)
        XCTAssertEqual(full.playCount, 0)
        XCTAssertNil(full.highestRating)
        XCTAssertNil(full.lastPlayDate)
        XCTAssertNil(full.lastDataVersion)
        try save(50, [score(1)], [sample("backend.quick", 51, fields: ["iconId": "6"])])
        let quick = try XCTUnwrap(store.loadPlayerArchive(player).profile)
        XCTAssertEqual(quick.observedAtMs, 51)
        XCTAssertEqual(quick.iconId, 6)
        XCTAssertNil(quick.playCount)
        XCTAssertNil(quick.frameId)
        try save(60, [score(1)], [sample("cn.profile", 61, coverage: "partial", fields: ["highestRating": "15000"])])
        let partial = try XCTUnwrap(store.loadPlayerArchive(player).profile)
        XCTAssertEqual(partial.highestRating, 15000)
        XCTAssertNil(partial.iconId)
        XCTAssertNil(partial.firstPlayDate)
    }

    func testDecorationAliasesPreferTheirOwnSourceWithinOneProfile() throws {
        let aliases = ["nameplateId": "11", "trophyId": "12"]
        let both = aliases.merging(["plateId": "21", "titleId": "22"]) { _, value in value }
        for (source, fields, expected) in [("cn.profile", aliases, 11), ("cn.profile", both, 21),
                                           ("backend.full", both, 11), ("backend.quick", aliases, 11)] {
            try save(10, [score(1)], [sample(source, 11, fields: fields)])
            let profile = try XCTUnwrap(store.loadPlayerArchive(player).profile)
            XCTAssertEqual(profile.nameplateId, expected)
        }
    }

    func testPlaysUseCompleteScopeBeforeLimitAndExcludeLaterPartialVersions() throws {
        let rows = [score(1), score(1, level: 2)]
        let dropped = (10...70).map { chart($0, 500) }
        try save(10, rows, [sample("cn.full", 11, charts: dropped + [chart(1, 9), chart(2, 40)])])
        try save(20, rows, [sample("cn.full", 21, charts: [chart(3, 10), chart(2, 0), chart(1, 9), chart(1, 9, level: 2)])])
        try save(30, rows, [sample("cn.full", 31, coverage: "partial", charts: [chart(1, 100)]),
                            sample("cn.quick", 32, charts: [chart(1, 200)])])
        XCTAssertEqual(try store.loadArchivePlays(player), ArchivePlayTable(observedAtMs: 21, entries: [
            ArchivePlayEntry(songId: 3, levelIndex: 3, playCount: 10, title: "ID 3"),
            ArchivePlayEntry(songId: 1, levelIndex: 2, playCount: 9, title: "Track 1"),
            ArchivePlayEntry(songId: 1, levelIndex: 3, playCount: 9, title: "Track 1")
        ], previousAtMs: 11))
        try save(40, rows, [sample("cn.full", 41, charts: [chart(1, 0)])])
        XCTAssertEqual(try store.loadArchivePlays(player), ArchivePlayTable(observedAtMs: 41, entries: []))
        try save(50, rows, [sample("cn.full", 51)])
        XCTAssertEqual(try store.loadArchivePlays(player), ArchivePlayTable(observedAtMs: 51, entries: []))
    }

    func testUtageUsesRawScopeThenRanksCanonicalChartsAcrossChunks() throws {
        let rows = [score(100_000, level: 10), score(100_000, level: 11)]
        try save(10, rows, [sample("cn.full", 11, charts: [chart(100_000, 999, level: 10)])])
        var charts = [chart(100_000, 7, level: 4), chart(100_000, 9, level: 1)]
        charts += (1...510).map { chart($0, 1) }
        charts += [chart(100_000, 9, level: 0), chart(100_001, 12, level: 4)]
        try save(20, rows, [sample("cn.full", 21, charts: charts)])
        let entries = try XCTUnwrap(store.loadArchivePlays(player)).entries
        XCTAssertEqual(entries.count, 50)
        XCTAssertEqual(Array(entries.prefix(3)), [
            ArchivePlayEntry(songId: 100_001, levelIndex: 10, playCount: 12, title: "ID 100001"),
            ArchivePlayEntry(songId: 100_000, levelIndex: 10, playCount: 9, title: "Track 100000"),
            ArchivePlayEntry(songId: 100_000, levelIndex: 11, playCount: 9, title: "Track 100000")
        ])
        XCTAssertEqual(entries.dropFirst(3).map(\.songId), Array(1...47))
    }

    func testDeltasFilterAndRankAtFourDecimalPlaces() throws {
        let before = (1...31).map { score($0) } + [score(32, 99.000049), score(33, 99.123351), score(34, 98.99999)]
        let after = (1...31).map { score($0, 99.000001) } + [score(32, 99.000051), score(33, 99.123549), score(34, 98.99989)]
        try save(10, before, [sample("cn.quick", 11)])
        try save(20, after, [sample("cn.quick", 21)])
        XCTAssertEqual(try comparison(2).changes, [
            change(32, 3, 99, 99.0001, .achievement),
            change(33, 3, 99.1234, 99.1235, .achievement),
            change(34, 3, 99, 98.9999, .correction)
        ])
    }

    func testMatchingUsesSongAndDifficultyAcrossSources() throws {
        func lower(_ song: Int, _ value: Double) -> ProberRecord {
            ProberRecord(achievements: value, ds: 12, levelIndex: 3, songId: song, title: "Track \(song)", type: "sd")
        }
        try save(1, [lower(1, 99), score(2, 99.9), lower(2, 98), score(3, 100)], [sample("lxns", 1)])
        try save(2, [score(1, 100), score(2, 98), lower(2, 99.8), score(3, 100, level: 2)], [sample("cn.quick", 2)])
        let result = try store.loadPlayerArchive(player)
        XCTAssertEqual(result.currentCharts, 3)
        XCTAssertEqual(result.currentSongs, 3)
        XCTAssertEqual(try comparison(2).changes, [
            change(1, 3, 99, 100, .achievement),
            change(3, 2, nil, 100, .newChart),
            change(2, 3, 99.9, 99.8, .correction)
        ])
    }

    func testLargeAndSmallScopesRankTheSameCharts() throws {
        // Each difficulty contributes independently to the top 50.
        let charts = (1...95).reversed().flatMap { song in
            (0...4).map { level in chart(song, 100 - song, level: level) }
        }
        try save(10, [score(1)], [sample("cn.full", 11, charts: charts)])
        let expected = try XCTUnwrap(store.loadArchivePlays(player)).entries
        XCTAssertEqual(expected.count, 50)
        XCTAssertEqual(expected.last?.songId, 10)
        XCTAssertEqual(expected.last?.levelIndex, 4)
        let extra = (100...800).map { chart($0, 0) }
        try save(20, [score(1)], [sample("cn.full", 21, charts: extra + charts)])
        XCTAssertEqual(try store.loadArchivePlays(player)?.entries, expected)
    }

    func testReviewAndChartUseSelectedSaveAndRetainQuickSyncBadges() throws {
        func record(_ id: Int, _ dx: Int, _ fc: String, _ fs: String) -> ProberRecord {
            ProberRecord(achievements: 99, ds: 12, fc: fc, fs: fs, levelIndex: 3,
                         songId: id, title: "Track \(id)", type: "SD", dxScore: dx)
        }
        let first: Int64 = 1_700_000_000_000
        let next = first + 86_400_000
        try save(first, [record(1, 500, "FC", "FS"), record(2, 500, "FC", "FS")],
                 [sample("cn.full", first - 500, charts: [chart(2, 4)])])
        try save(next, [record(1, 500, "fcp", "fsp"), record(2, 510, "", "")], [sample("cn.quick", next - 500)])
        let file = directory.appendingPathComponent("ScoreArchives/\(player.id).sqlite")
        let original = try Data(contentsOf: file)
        let initial = ArchiveScoreValue(achievements: 99, dxScore: 500, fc: "fc", fs: "fs")
        let dx = ArchiveScoreValue(achievements: 99, dxScore: 510, fc: "fc", fs: "fs")
        let badges = ArchiveScoreValue(achievements: 99, dxScore: 500, fc: "fcp", fs: "fsp")
        let review = try store.loadArchiveReview(player, seq: 2)
        XCTAssertEqual(review.playsAtMs, first - 500)
        XCTAssertTrue(review.preview.isEmpty)
        XCTAssertEqual(review.comparison, ArchiveComparison(previousAtMs: first, changes: [
            ArchiveChange(songId: 2, levelIndex: 3, title: "Track 2", before: initial, after: dx, kind: .dx, type: "SD"),
            ArchiveChange(songId: 1, levelIndex: 3, title: "Track 1", before: initial, after: badges, kind: .badge, type: "SD")
        ]))
        let history = try store.loadArchiveChart(player, songId: 2, levelIndex: 3, through: review.seq)
        XCTAssertEqual(history.points.map(\.value), [dx, initial])
        XCTAssertEqual(history.points.map(\.observedAtMs), [next, first])
        XCTAssertEqual(history.count, ArchivePlayCount(observedAtMs: first - 500, playCount: 4))
        XCTAssertEqual(try store.loadArchivePlays(player, through: review.seq)?.observedAtMs, first - 500)
        XCTAssertEqual(try Data(contentsOf: file), original)
    }

    func testBindingAndVersionBoundaries() throws {
        try save(10, [score(1)], [sample("cn.profile", 11, fields: ["playCount": "5"]),
                                  sample("cn.full", 12, charts: [chart(1, 5)])])
        XCTAssertEqual(try store.loadPlayerArchive(PlayerIdentity()), .empty)
        var unbound = player
        unbound.selfHosted = nil
        var renewed = player
        try renewed.recordBindingChange(.selfHosted, from: player)
        for identity in [unbound, renewed] {
            let result = try store.loadPlayerArchive(identity)
            XCTAssertEqual(result.currentCharts, 1)
            XCTAssertNil(result.profile)
            XCTAssertNil(try store.loadArchivePlays(identity))
            let review = try store.loadArchiveReview(identity, seq: 1)
            XCTAssertNil(review.playsAtMs)
            XCTAssertTrue(review.preview.isEmpty)
            let history = try store.loadArchiveChart(identity, songId: 1, levelIndex: 3)
            XCTAssertNil(history.count)
            XCTAssertEqual(history.points.map(\.observedAtMs), [10])
        }
        let stale = player
        player = renewed
        try save(20, [score(1)], [sample("cn.quick", 21)])
        var foreign = renewed
        try foreign.recordBindingChange(.selfHosted, from: nil)
        for identity in [stale, foreign] {
            XCTAssertThrowsError(try store.loadArchiveReview(identity, seq: 1)) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
            }
            XCTAssertThrowsError(try store.loadArchivePlays(identity, through: 1)) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
            }
            XCTAssertThrowsError(try store.loadArchiveChart(identity, songId: 1, levelIndex: 3, through: 1)) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
            }
            XCTAssertThrowsError(try store.loadPlayerArchive(identity)) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
            }
        }
    }

    func testOnlyPlaysAreLimitedWhenCountsAndGainsTie() throws {
        let ids = (1...60).reversed()
        try save(10, ids.map { score($0) }, [sample("cn.full", 11, charts: ids.map { chart($0, 8) })])
        try save(20, ids.map { score($0, 100) }, [sample("cn.quick", 21)])
        let plays = try XCTUnwrap(store.loadArchivePlays(player, through: 2))
        XCTAssertEqual(plays.entries.map(\.songId), Array(1...50))
        let first = try store.loadArchiveReview(player, seq: 1)
        XCTAssertNil(first.comparison)
        XCTAssertEqual(first.playsAtMs, 11)
        XCTAssertEqual(first.preview, Array(plays.entries.prefix(3)))
        XCTAssertEqual(try comparison(2).changes.map(\.songId), Array(1...60))
    }
}
