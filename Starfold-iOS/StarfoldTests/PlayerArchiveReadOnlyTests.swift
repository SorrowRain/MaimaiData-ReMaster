import XCTest
@testable import Starfold

final class PlayerArchiveReadOnlyTests: XCTestCase {
    private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private let files = FileManager.default
    private let player = PlayerIdentity()
    private lazy var store = RecordRepository(directoryURL: directory)
    private var root: URL { directory.appendingPathComponent("ScoreArchives") }
    private var database: URL { root.appendingPathComponent(player.id + ".sqlite") }
    private var ready: URL { root.appendingPathComponent(player.id + ".ready") }
    private var legacy: URL { directory.appendingPathComponent("records_identity_\(player.id).json") }
    private let score = ProberRecord(achievements: 99, ds: 12, levelIndex: 3, songId: 1, title: "Track", type: "SD")

    override func setUpWithError() throws {
        try super.setUpWithError()
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try files.removeItem(at: directory)
        try super.tearDownWithError()
    }

    private func publish() throws {
        let sample = ArchiveObservation(source: "cn.full", bindingId: player.id, bindingVersion: 0, coverage: "complete")
        try store.save([score], for: player, ticket: SyncGenerations().capture(player.id),
                       mode: .full, time: 1, observations: [sample], songs: [:])
    }

    private func update(_ sql: String) throws {
        try ArchiveDatabase(database, create: false).run(sql)
    }

    private func assertUnreadable(file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertThrowsError(try store.loadPlayerArchive(player), file: file, line: line) {
            XCTAssertEqual($0 as? RecordRepository.Failure, .unreadable, file: file, line: line)
        }
    }

    func testOnlyAbsentStorageIsEmptyAndLegacyFilesWaitForPrepare() throws {
        XCTAssertEqual(try store.loadPlayerArchive(player), .empty)
        XCTAssertFalse(files.fileExists(atPath: root.path))
        let data = try JSONEncoder().encode([score])
        for name in ["records_profile_\(player.id).json.bak", "history_identity_\(player.id).jsonl", legacy.lastPathComponent] {
            let file = directory.appendingPathComponent(name)
            try data.write(to: file)
            assertUnreadable()
            XCTAssertEqual(try Data(contentsOf: file), data)
            XCTAssertFalse(files.fileExists(atPath: root.path))
            try files.removeItem(at: file)
        }
        try data.write(to: legacy)
        try store.prepare(player, songs: [:])
        XCTAssertFalse(files.fileExists(atPath: legacy.path))
        XCTAssertEqual(try store.loadPlayerArchive(player).currentCharts, 1)
    }

    func testPendingCleanupIsVerifiedWithoutMutatingFilesOrFlags() throws {
        try publish()
        try update("UPDATE archive SET cleanup_pending=1")
        let data = Data("[]".utf8)
        try data.write(to: legacy)
        let token = try Data(contentsOf: ready)
        let bytes = try Data(contentsOf: database)
        let names = try files.subpathsOfDirectory(atPath: directory.path).sorted()
        XCTAssertEqual(try store.loadPlayerArchive(player).currentCharts, 1)
        XCTAssertEqual(try Data(contentsOf: legacy), data)
        XCTAssertEqual(try Data(contentsOf: database), bytes)
        XCTAssertEqual(try Data(contentsOf: ready), token)
        XCTAssertEqual(try files.subpathsOfDirectory(atPath: directory.path).sorted(), names)
        XCTAssertEqual(try ArchiveDatabase(database, create: false).scalar("SELECT cleanup_pending FROM archive"), "1")
        try update("INSERT INTO legacy_files VALUES('history_identity_lost.jsonl',1,0,1)")
        assertUnreadable()
        XCTAssertEqual(try Data(contentsOf: legacy), data)
    }

    func testPublishedConnectionRejectsWrites() throws {
        try publish()
        let db = try XCTUnwrap(ArchiveMigration(directory: directory).openPublished(player.id))
        XCTAssertThrowsError(try db.run("UPDATE archive SET current_count=0"))
        XCTAssertEqual(try db.scalar("SELECT current_count FROM archive"), "1")
    }

    func testInterruptedCutoverNeverWritesMarkerOrCreatesMissingDatabase() throws {
        try publish()
        let token = try Data(contentsOf: ready)
        try files.removeItem(at: ready)
        assertUnreadable()
        XCTAssertFalse(files.fileExists(atPath: ready.path))
        let staging = root.appendingPathComponent(player.id + ".import")
        try files.moveItem(at: database, to: staging)
        assertUnreadable()
        XCTAssertTrue(files.fileExists(atPath: staging.path))
        try files.removeItem(at: staging)
        try token.write(to: ready)
        assertUnreadable()
        XCTAssertFalse(files.fileExists(atPath: database.path))
    }

    func testTombstonesAndWrongGenerationBlockReads() throws {
        try publish()
        for name in ["reset", player.id + ".delete"] {
            let marker = root.appendingPathComponent(name)
            try Data("1".utf8).write(to: marker)
            assertUnreadable()
            try files.removeItem(at: marker)
        }
        try Data("wrong".utf8).write(to: ready)
        assertUnreadable()
        XCTAssertEqual(try Data(contentsOf: ready), Data("wrong".utf8))
    }

    func testWrongBindingOwnerVersionAndCorruptDatabaseFailClosed() throws {
        try publish()
        try update("UPDATE observations SET version=1")
        XCTAssertThrowsError(try store.loadPlayerArchive(player)) {
            XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
        }
        try update("UPDATE observations SET version=0")
        try update("UPDATE archive SET owner='\(PlayerIdentity().id)'")
        assertUnreadable()
        try update("UPDATE archive SET owner='\(player.id)'")
        try update("PRAGMA user_version=7")
        assertUnreadable()
        let broken = Data("broken".utf8)
        try broken.write(to: database)
        try Data("[]".utf8).write(to: legacy)
        assertUnreadable()
        XCTAssertEqual(try Data(contentsOf: database), broken)
        XCTAssertTrue(files.fileExists(atPath: legacy.path))
    }
}
