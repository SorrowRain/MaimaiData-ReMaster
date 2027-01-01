import XCTest
@testable import Starfold

final class ArchivePlaysTests: XCTestCase {
    private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private lazy var store = RecordRepository(directoryURL: directory)
    private var player = PlayerIdentity(selfHosted: SelfHostedBinding(
        externalUserId: 1, displayName: "A", playerRating: nil, boundAtEpochMs: 1))

    override func setUpWithError() throws {
        try super.setUpWithError()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try player.recordBindingChange(.selfHosted, from: nil)
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: directory)
        try super.tearDownWithError()
    }

    private func chart(_ song: Int, _ count: Int?, level: Int = 3, key: String? = nil) -> ArchiveChart {
        ArchiveChart(key: key ?? "\(song):\(level)", songId: song, levelIndex: level, playCount: count)
    }

    private func save(_ time: Int64, _ charts: [ArchiveChart], source: String = "cn.full",
                      coverage: String = "complete", parser: Int = 1, title: String = "Track") throws {
        var sample = SourceSample(source: source, coverage: coverage, charts: charts).observation(for: player)
        sample.observedAt = time
        sample.parserVersion = parser
        let score = ProberRecord(achievements: 99, ds: 12, levelIndex: 3, songId: 1, title: title, type: "SD")
        try store.save([score], for: player, ticket: SyncGenerations().capture(player.id),
                       mode: source == "cn.full" ? .full : .quick, time: time + 1000, observations: [sample], songs: [:])
    }

    private func count(_ song: Int, _ level: Int = 3, through seq: Int64? = nil) throws -> ArchivePlayCount? {
        try store.loadArchiveChart(player, songId: song, levelIndex: level, through: seq).count
    }

    func testIndependentLimitsIncludeTheFiftyFirstChartAndBreakTiesByIDThenLevel() throws {
        let ids = (1...50).reversed()
        try save(7, ids.map { chart($0, 100) } + [chart(51, 0), chart(1, 0, level: 2)])
        try save(7, ids.map { chart($0, 101) } + [chart(51, 30), chart(1, 1, level: 2)])
        let result = try XCTUnwrap(store.loadArchivePlays(player))
        XCTAssertEqual(result.observedAtMs, 7)
        XCTAssertEqual(result.previousAtMs, 7)
        XCTAssertEqual(result.entries.map(\.songId), Array(1...50))
        XCTAssertEqual(result.increases.map(\.songId), [51, 1] + Array(1...48))
        XCTAssertEqual(result.increases.prefix(3).map(\.levelIndex), [3, 2, 3])
        XCTAssertEqual(result.increases.first, ArchivePlayEntry(
            songId: 51, levelIndex: 3, playCount: 30, title: "ID 51", previousCount: 0))
        XCTAssertEqual(try count(51), ArchivePlayCount(observedAtMs: 7, playCount: 30))
        XCTAssertEqual(try count(51, through: 1), ArchivePlayCount(observedAtMs: 7, playCount: 0))
        XCTAssertNil(try store.loadArchivePlays(player, through: 1)?.previousAtMs)
    }

    func testAsOfSequenceUsesActualScopeAndReusedVersionsAcrossPartialAndQuickSaves() throws {
        try save(80, [chart(1, 3), chart(2, 7), chart(3, 10)], title: "First")
        try save(90, [chart(1, 6), chart(2, 99)], coverage: "partial")
        try save(95, [chart(1, 70)], source: "cn.quick")
        try save(60, [chart(1, 6), chart(3, 10), chart(4, 8)], title: "Next")
        try save(100, [chart(1, 90)], coverage: "partial", title: "Later")

        let db = try XCTUnwrap(ArchiveMigration(directory: directory).openPublished(player.id))
        let link = player.archiveLink(for: .selfHosted)
        XCTAssertNil(try ArchivePlaysReader.stamp(db, link: link, through: 0))
        XCTAssertEqual(try ArchivePlaysReader.stamp(db, link: link, through: 3), 80)
        XCTAssertEqual(try ArchivePlaysReader.stamp(db, link: link, through: nil), 60)
        XCTAssertEqual(try count(1, through: 3), ArchivePlayCount(observedAtMs: 80, playCount: 3))
        XCTAssertEqual(try count(3), ArchivePlayCount(observedAtMs: 60, playCount: 10))
        XCTAssertNil(try count(2))
        let result = try XCTUnwrap(store.loadArchivePlays(player, through: 4))
        XCTAssertEqual(result.entries.map(\.songId), [3, 4, 1])
        XCTAssertEqual(result.previousAtMs, 80)
        XCTAssertEqual(result.increases, [ArchivePlayEntry(
            songId: 1, levelIndex: 3, playCount: 6, title: "Next", previousCount: 3)])
        XCTAssertEqual(try store.loadArchivePlays(player, through: 1)?.entries.last?.title, "First")
    }

    func testMissingInvalidAndResetCountsNeverBecomeGains() throws {
        try save(1, [chart(1, 15), chart(2, 1), chart(3, 2), chart(4, 0), chart(5, nil)])
        try save(2, [chart(1, 3), chart(2, nil), chart(3, -1), chart(4, 0), chart(5, 8)])
        let result = try XCTUnwrap(store.loadArchivePlays(player))
        XCTAssertEqual(result.entries.map(\.songId), [5, 1])
        XCTAssertEqual(result.previousAtMs, 1) // Even 0 → 0 is comparable.
        XCTAssertTrue(result.increases.isEmpty)
        XCTAssertNil(try count(2))
        XCTAssertNil(try count(3))
        XCTAssertEqual(try count(4)?.playCount, 0)
        try save(3, [chart(1, 4), chart(2, 9), chart(3, 9)])
        XCTAssertEqual(try store.loadArchivePlays(player)?.increases.compactMap(\.increase), [1])
        try save(4, [chart(7, 2)])
        XCTAssertNil(try store.loadArchivePlays(player)?.previousAtMs)
        try save(5, [])
        XCTAssertEqual(try store.loadArchivePlays(player), ArchivePlayTable(observedAtMs: 5, entries: []))
    }

    func testParserAndBindingChangesCannotReachThroughToAnOlderBaseline() throws {
        try save(1, [chart(1, 1)])
        try save(2, [chart(1, 2)], parser: 2)
        try save(3, [chart(1, 3)])
        XCTAssertNil(try store.loadArchivePlays(player)?.previousAtMs)
        var unbound = player
        unbound.selfHosted = nil
        try unbound.recordBindingChange(.selfHosted, from: player)
        XCTAssertNil(try store.loadArchivePlays(unbound))
        XCTAssertNil(try store.loadArchiveChart(unbound, songId: 1, levelIndex: 3).count)
        try player.recordBindingChange(.selfHosted, from: unbound)
        try save(4, [chart(1, 8)], source: "cn.quick")
        XCTAssertNil(try store.loadArchivePlays(player))
        XCTAssertNil(try count(1))
        try save(5, [chart(1, 9)])
        XCTAssertNil(try store.loadArchivePlays(player)?.previousAtMs)
        XCTAssertEqual(try count(1)?.playCount, 9)
    }

    func testExplicitTypesMustAgreeWithTheDirectSongID() throws {
        try save(1, [chart(1, 3), chart(10_001, 4)])
        try save(2, [
            ArchiveChart(key: "sd:1:3", songId: 1, levelIndex: 3, type: "Standard", playCount: 5),
            ArchiveChart(key: "dx:1:3", songId: 1, levelIndex: 3, type: "DX", playCount: 999),
            ArchiveChart(key: "dx:10001:3", songId: 10_001, levelIndex: 3, type: "dx", playCount: 7)
        ])
        XCTAssertEqual(try count(1)?.playCount, 5)
        XCTAssertEqual(try store.loadArchivePlays(player)?.increases.compactMap(\.increase), [3, 2])
    }

    func testAliasesAcrossChunksKeepUtageSidesAndOrdinaryChartsSeparate() throws {
        try save(1, [chart(100_001, 5, level: 10), chart(100_001, 6, level: 11),
                     chart(1, 9), chart(10_001, 5), chart(1, 3, level: 4)])
        let filler = (100...1099).map { chart($0, 0) }
        let first = [chart(100_001, 7, level: 4), chart(100_001, 7, level: 1), chart(1, 10, key: "sd:1:3")]
        let last = [chart(100_001, 11, level: 0), chart(10_001, 9), chart(1, 5, level: 4), chart(1, 99, level: 5)]
        try save(2, first + filler + last)
        let result = try XCTUnwrap(store.loadArchivePlays(player))
        XCTAssertEqual(result.entries.map(\.playCount), [11, 10, 9, 7, 5])
        XCTAssertEqual(result.increases.map(\.songId), [100_001, 10_001, 1, 1, 100_001])
        XCTAssertEqual(result.increases.map(\.levelIndex), [10, 3, 4, 3, 11])
        XCTAssertEqual(result.increases.compactMap(\.increase), [6, 4, 2, 1, 1])
        XCTAssertEqual(try count(100_001, 10)?.playCount, 11)
        XCTAssertEqual(try count(100_001, 11)?.playCount, 7)
        XCTAssertEqual(try count(1)?.playCount, 10)
        XCTAssertNil(try count(1, 5))
    }
}
