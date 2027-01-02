import XCTest
@testable import Starfold

final class SyncSafetyTests: XCTestCase {
    private let id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private func withDirectory(_ body: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try body(directory)
    }

    private func score(_ song: Int = 1) -> ProberRecord {
        ProberRecord(achievements: 99.25, ds: 12.7, fc: "fc", fs: "fsd", levelIndex: 3,
                     songId: song, title: "Track", type: "SD")
    }

    private func observation(_ plays: Int = 12) -> ArchiveObservation {
        let chart = ArchiveChart(key: "1:3", songId: 1, levelIndex: 3, achievements: "992500",
                                 dxScore: 1700, playCount: plays, rate: "8", fc: "1", fs: "2")
        return ArchiveObservation(source: "cn.full", bindingId: id, bindingVersion: 0, coverage: "complete",
                                  charts: [chart], fields: ["slot": "[null,0]", "empty": "[]", "enabled": "false",
                                                             "name": #""玩家A""#, "plays": "123"])
    }

    private func save(_ store: RecordRepository, _ rows: [ProberRecord], owner: String? = nil, full: Bool = false,
                      hasMemoryRecords: Bool = false) throws {
        let key = owner ?? id
        let sample = ArchiveObservation(source: "cn.full", bindingId: key, bindingVersion: 0, coverage: "complete",
                                        charts: observation().charts, fields: observation().fields)
        try store.save(rows, for: PlayerIdentity(id: key), ticket: SyncGenerations().capture(key), mode: full ? .full : .quick,
                       time: 138, observations: [sample], songs: [:], hasMemoryRecords: hasMemoryRecords)
    }

    private func database(_ directory: URL) throws -> ArchiveDatabase {
        try ArchiveDatabase(directory.appendingPathComponent("ScoreArchives/\(id).sqlite"), create: false)
    }

    func testPullSyncRearmsOnlyAtThresholdAndRespectsTheActualChannel() {
        XCTAssertNil(SyncPlan.none.actionTitle)
        XCTAssertEqual(SyncPlan.cnDirectQuick.actionTitle, "快速同步")
        XCTAssertEqual(SyncPlan.singleProber(.lxns).actionTitle, "同步成绩")
        XCTAssertEqual(SyncPlan.mergedProbers.actionTitle, "同步成绩")
        let path: [Double] = [0, 0.5, 1, 1.2, 0.8, 0, .nan]
        XCTAssertEqual(path.map { SyncPullPhase.resolve(fraction: $0, enabled: true, refreshing: false) },
                       [.idle, .pulling, .armed, .armed, .pulling, .idle, .idle])
        XCTAssertEqual(SyncPullPhase.resolve(fraction: 2, enabled: false, refreshing: false), .idle)
        XCTAssertEqual(SyncPullPhase.resolve(fraction: 2, enabled: false, refreshing: true), .refreshing)
        XCTAssertEqual(SyncPullPhase.pulling.message(action: "快速同步"), "继续下拉快速同步")
        XCTAssertEqual(SyncPullPhase.armed.message(action: "快速同步"), "松开快速同步")
        XCTAssertEqual(SyncPullPhase.refreshing.message(action: "快速同步"), "正在快速同步")
    }

    func testReloadPreservesOnlyReadableScoresForTheSameProfile() {
        XCTAssertTrue(RatingSyncState.canKeepSnapshot(owner: "a", target: "A", hasRecords: true, failed: false))
        for target: String? in [nil, "b", ""] {
            XCTAssertFalse(RatingSyncState.canKeepSnapshot(owner: "a", target: target, hasRecords: true, failed: false))
        }
        XCTAssertFalse(RatingSyncState.canKeepSnapshot(owner: nil, target: nil, hasRecords: true, failed: false))
        XCTAssertFalse(RatingSyncState.canKeepSnapshot(owner: "a", target: "a", hasRecords: false, failed: false))
        XCTAssertFalse(RatingSyncState.canKeepSnapshot(owner: "a", target: "a", hasRecords: true, failed: true))
    }

    func testGoalCelebratesOnlyWhenNewSyncFinishesIt() {
        typealias Completion = RatingCheckTile.Completion
        let previous = Completion(complete: false, comparison: 4, hasNewResults: true)
        let finished = Completion(complete: true, comparison: 5, hasNewResults: true)
        XCTAssertTrue(finished.justCompleted(after: previous))
        XCTAssertFalse(finished.justCompleted(after: finished))
        XCTAssertFalse(Completion(complete: true, comparison: 4, hasNewResults: true).justCompleted(after: previous))
        XCTAssertFalse(Completion(complete: true, comparison: nil, hasNewResults: true).justCompleted(after: previous))
        XCTAssertFalse(Completion(complete: true, comparison: 5, hasNewResults: false).justCompleted(after: previous))
    }

    func testRatingSyncKeepsPreSyncScoresAndQuickModeAcrossCatalogProjections() {
        let song = SongData(
            basicInfo: .init(artist: "", bpm: 120, from: "A", genre: "Test", isNew: false, title: "Track", version: ""),
            charts: Array(repeating: .init(charter: "", notes: [70, 10, 10, 10]), count: 4),
            ds: [5, 8, 10, 12], oldDs: nil, id: "1", level: ["5", "8", "10", "12"], title: "Track", type: "SD"
        )
        let scope = PlateCheckScope(id: "A", title: "A", versionAsset: "A", rule: .explicitIds(basicToMaster: [1], remaster: []))
        let prior = ProberRecord(achievements: 99, ds: 0, levelIndex: 3, songId: 1, title: "", type: "SD", dxScore: 284)
        let incoming = ProberRecord(achievements: 100, ds: 0, fc: "app", fs: "fsdp", levelIndex: 3,
                                    songId: 1, title: "", type: "SD", dxScore: 285)
        let current = ["1_3": incoming.projected(onto: song, region: .cn)]
        var state = RatingSyncState()
        let request = state.request(selectionEpoch: 1, owner: id, region: .cn, records: ["1_3": prior])
        state.reproject() // Catalog work can finish while the sync is in flight.
        XCTAssertNil(state.previousRatingRecords)
        state.commit(request, owner: id, region: .cn, mode: .quick)
        let committed = state.revision
        let comparison = state.comparisonRevision
        XCTAssertNotNil(comparison)
        // Catalog replacement, plate rules and post-download record projection.
        for _ in 0..<3 { state.reproject() }
        XCTAssertGreaterThan(state.revision, committed)
        XCTAssertEqual(state.comparisonRevision, comparison)
        XCTAssertEqual(state.previousRatingRecords, ["1_3": prior])
        XCTAssertEqual(state.mode, .quick)

        func input() -> RatingInput {
            RatingInput(songs: [song], recordsByKey: current, previousRecords: state.previousRatingRecords,
                        scopes: [scope], hasScores: true, isQuickSync: state.mode == .quick)
        }
        let sss = ChecklistGoal(isPlate: true, key: "A", mode: .sss)
        XCTAssertEqual(ChecklistProgress.project(goal: sss, input: input()).newlyCompleted, 1)
        for mode in [CheckDisplayMode.fc, .ap, .fsd] {
            let progress = ChecklistProgress.project(goal: .init(isPlate: true, key: "A", mode: mode), input: input())
            XCTAssertEqual(progress.completed, 1)
            XCTAssertEqual(progress.newlyCompleted, 0)
            XCTAssertTrue(progress.needsBadgeSync)
        }

        // The next import changes only title and chart metadata, without a score gain.
        let unchanged = ["1_3": incoming]
        XCTAssertNotEqual(unchanged, current)
        let next = state.request(selectionEpoch: 1, owner: id, region: .cn, records: unchanged)
        XCTAssertEqual(state.previousRatingRecords, ["1_3": prior])
        state.commit(next, owner: id, region: .cn, mode: .full)
        state.reproject()
        XCTAssertNotEqual(state.comparisonRevision, comparison)
        XCTAssertEqual(state.previousRatingRecords, unchanged)
        XCTAssertEqual(ChecklistProgress.project(goal: sss, input: input()).newlyCompleted, 0)
    }

    func testRatingSyncRejectsMissingForeignAndRevokedSnapshots() {
        var state = RatingSyncState()
        let scores = ["1_3": score()]
        let missing: [[String: ProberRecord]?] = [nil, [:]]
        for records in missing {
            let request = state.request(selectionEpoch: 0, owner: id, region: .cn, records: records)
            state.commit(request, owner: id, region: .cn, mode: .full)
            XCTAssertNil(state.previousRatingRecords)
            XCTAssertNil(state.comparisonRevision)
        }
        let valid = state.request(selectionEpoch: 0, owner: id, region: .cn, records: scores)
        state.commit(valid, owner: id, region: .cn, mode: .full)
        XCTAssertEqual(state.previousRatingRecords, scores)
        let pending = state.request(selectionEpoch: 0, owner: id, region: .cn, records: scores)
        state.reset() // An unbind, credential rollback, cache restore or round trip through another scope.
        XCTAssertNil(state.previousRatingRecords)
        XCTAssertNil(state.comparisonRevision)
        XCTAssertNil(state.mode)
        state.commit(pending, owner: id, region: .cn, mode: .full)
        XCTAssertNil(state.previousRatingRecords)
        let other = state.request(selectionEpoch: 1, owner: "other", region: .cn, records: scores)
        state.commit(other, owner: id, region: .cn, mode: .full)
        XCTAssertNil(state.previousRatingRecords)
        let moved = state.request(selectionEpoch: 1, owner: id, region: .jp, records: scores)
        state.commit(moved, owner: id, region: .cn, mode: .full)
        XCTAssertNil(state.previousRatingRecords)
    }

    func testUnpublishedBatchRestoresModeEvenWhenScoresMatch() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let player = PlayerIdentity(id: id)
            var state = RatingSyncState()
            let scores = ["1_3": score()]
            try save(store, [score()], full: true)
            let request = state.request(selectionEpoch: 1, owner: id, region: .cn, records: scores)
            state.commit(request, owner: id, region: .cn, mode: .full)
            let comparison = try XCTUnwrap(state.comparisonRevision)
            let first = try store.loadSnapshot(player)
            state.restore(mode: first.mode, recordsChanged: first.records != [score()])
            XCTAssertEqual(state.comparisonRevision, comparison)

            // Same timestamp, no rating yet, same rows. The newest batch is quick.
            try save(store, [score()])
            state.markUnpublished()
            XCTAssertNil(state.previousRatingRecords)
            XCTAssertNil(state.comparisonRevision)
            let quick = try store.loadSnapshot(player)
            XCTAssertEqual(quick.records, first.records)
            state.restore(mode: quick.mode, recordsChanged: quick.records != first.records)
            XCTAssertEqual(state.mode, .quick)
            XCTAssertNil(state.comparisonRevision)
            state.invalidateComparison() // Region changes do not change the saved mode.
            XCTAssertEqual(state.mode, .quick)

            let next = state.request(selectionEpoch: 1, owner: id, region: .cn, records: scores)
            state.commit(next, owner: id, region: .cn, mode: .quick)
            XCTAssertEqual(state.previousRatingRecords, scores)
            try save(store, [score(2)], full: true)
            state.markUnpublished()
            let changed = try store.loadSnapshot(player)
            XCTAssertEqual(changed.records, [score(2)])
            state.restore(mode: changed.mode, recordsChanged: changed.records != quick.records)
            XCTAssertEqual(state.mode, .full)
            XCTAssertNil(state.previousRatingRecords)
            XCTAssertNil(state.comparisonRevision)
        }
    }

    func testSnapshotRejectsMismatchedLatestBatchInsteadOfUsingOlderMode() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            try save(store, [score()], full: true)
            try save(store, [score()])
            try database(directory).run("UPDATE batches SET record_count=2 WHERE seq=(SELECT MAX(seq) FROM batches)")
            XCTAssertThrowsError(try store.loadSnapshot(PlayerIdentity(id: id))) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .unreadable)
            }
        }
    }

    func testRetryCannotCompareAgainstUnpublishedOrSupersededScores() {
        var state = RatingSyncState()
        let scores = ["1_3": score()]
        let old = state.request(selectionEpoch: 1, owner: id, region: .cn, records: scores)
        state.markUnpublished()
        state.invalidateComparison()
        // A failed read leaves the older visible rows ineligible for the next request.
        let retry = state.request(selectionEpoch: 1, owner: id, region: .cn, records: scores)
        var failed = state
        failed.commit(retry, owner: id, region: .cn, mode: .quick)
        XCTAssertNil(failed.comparisonRevision)
        state.restore(mode: .quick, recordsChanged: false)
        state.commit(old, owner: id, region: .cn, mode: .full)
        XCTAssertNil(state.comparisonRevision)
        state.reset()
        XCTAssertNil(state.mode)
    }

    func testLegacyHistoryKeepsEqualTimesAndBaselineBeyondRecentWindow() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let file = directory.appendingPathComponent("history_identity_\(id).jsonl")
            var legacy = Data()
            for n in 1...137 {
                if n == 110 {
                    legacy.append(contentsOf: [0xFF, 10])
                    legacy.append(Data(repeating: 65, count: 80_000))
                    legacy.append(contentsOf: [10, 123, 10])
                }
                let row = SyncHistoryEntry(identityId: id, timestampEpochMs: Int64(n / 2),
                    syncMode: n == 1 ? .full : .quick, cnRating: n, b35Rating: n, b15Rating: 0,
                    recordCount: n, playedSongsCount: n, isBadgeBaseline: n == 1)
                legacy.append(try JSONEncoder().encode(row))
                if n != 137 { legacy.append(10) }
            }
            try legacy.write(to: file)
            XCTAssertEqual(try store.loadHistory(for: PlayerIdentity(id: id)).map(\.cnRating), Array(38...137))
            XCTAssertNil(try store.loadSnapshot(PlayerIdentity(id: id)).mode)
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            try save(store, [score()], full: true)
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT COUNT(*),SUM(baseline) FROM batches"), [["138", "1"]])
            XCTAssertEqual(try db.rows("SELECT valid,damaged FROM legacy_files"), [["137", "3"]])
        }
    }

    func testForeignHistoryRollsBackAndCorruptionPreservesOriginalFiles() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let file = directory.appendingPathComponent("records_identity_\(id).json")
            let backup = file.appendingPathExtension("bak")
            let quarantine = file.appendingPathExtension("corrupt.1")
            let history = directory.appendingPathComponent("history_identity_\(id).jsonl")
            let foreign = SyncHistoryEntry(identityId: UUID().uuidString, timestampEpochMs: 1, syncMode: .full,
                cnRating: 1, b35Rating: 1, b15Rating: 0, recordCount: 1, playedSongsCount: 1, isBadgeBaseline: true)
            let local = SyncHistoryEntry(identityId: id, timestampEpochMs: 1, syncMode: .full,
                cnRating: 2, b35Rating: 2, b15Rating: 0, recordCount: 1, playedSongsCount: 1, isBadgeBaseline: true)
            let lines = try JSONEncoder().encode(local) + Data([10]) + JSONEncoder().encode(foreign)
            let primary = Data("[".utf8) + (try JSONEncoder().encode(score())) + Data(",{},null]".utf8)
            let spare = try JSONEncoder().encode([score(2)])
            try primary.write(to: file)
            try spare.write(to: backup)
            try Data("[broken".utf8).write(to: quarantine)
            try lines.write(to: history)
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id))) { XCTAssertEqual($0 as? RecordRepository.Failure, .foreignHistory) }
            XCTAssertEqual(try Data(contentsOf: history), lines)
            let root = directory.appendingPathComponent("ScoreArchives")
            XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent(id + ".sqlite").path))
            XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent(id + ".ready").path))
            let staging = root.appendingPathComponent(id + ".import")
            XCTAssertEqual(try ArchiveDatabase(staging, create: false).scalar("SELECT COUNT(*) FROM sqlite_master WHERE name='batches'"), "0")
            XCTAssertEqual(try Data(contentsOf: file), primary)
            XCTAssertEqual(try Data(contentsOf: backup), spare)
            XCTAssertTrue(FileManager.default.fileExists(atPath: quarantine.path))
            try JSONEncoder().encode(local).write(to: history)
            try Data("torn".utf8).write(to: staging)
            try Data("torn".utf8).write(to: root.appendingPathComponent(id + ".import-journal"))
            let reopened = RecordRepository(directoryURL: directory)
            XCTAssertEqual(try reopened.load(PlayerIdentity(id: id)).map(\.songId), [1, 2])
            XCTAssertEqual(try reopened.loadHistory(for: PlayerIdentity(id: id)), [local])
            XCTAssertTrue([file, backup, quarantine].allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
            XCTAssertEqual(try database(directory).scalar("SELECT COUNT(*) FROM observations"), "0")
        }
    }

    func testEmptyPrimaryRetainsBackupOnlyAsVariant() throws {
        try withDirectory { directory in
            let player = PlayerIdentity(id: id)
            let primary = directory.appendingPathComponent("records_identity_\(id).json")
            let backup = primary.appendingPathExtension("bak")
            try Data("[]".utf8).write(to: primary)
            try JSONEncoder().encode([score(2)]).write(to: backup)
            try Data("[broken".utf8).write(to: primary.appendingPathExtension("corrupt.1"))
            for _ in 0..<2 {
                XCTAssertTrue(try RecordRepository(directoryURL: directory).load(player).isEmpty)
            }
            let db = try database(directory)
            let variant = try XCTUnwrap(db.scalar("SELECT payload FROM legacy_variants WHERE name=?", [backup.lastPathComponent]))
            XCTAssertEqual(try JSONDecoder().decode(ProberRecord.self, from: Data(variant.utf8)), score(2))
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "0")
            XCTAssertFalse(FileManager.default.fileExists(atPath: backup.path))
        }
    }

    func testLegacyPrimaryWinsWithoutFollowingAnotherOwnersFile() throws {
        try withDirectory { directory in
            let files = FileManager.default
            let store = RecordRepository(directoryURL: directory)
            let other = PlayerIdentity()
            let otherFile = directory.appendingPathComponent("records_identity_\(other.id).json")
            let old = directory.appendingPathComponent("records_identity_\(id).json")
            let backup = old.appendingPathExtension("bak")
            let pending = old.appendingPathExtension(UUID().uuidString.lowercased() + ".tmp")
            let foreign = try JSONEncoder().encode([score(3)])
            try foreign.write(to: otherFile)
            try files.createSymbolicLink(at: old, withDestinationURL: otherFile)
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id)))
            XCTAssertEqual(try Data(contentsOf: otherFile), foreign)
            try files.removeItem(at: old)
            // 1.2.5 wrote camel-case dxScore. An uncommitted Android temporary file is not a backup.
            let primary = #"[{"song_id":1,"level_index":3,"achievements":99.25,"dxScore":1777,"title":"Track","type":"SD"}]"#
            try Data(primary.utf8).write(to: old)
            try JSONEncoder().encode([score(2)]).write(to: backup)
            try foreign.write(to: pending)
            let records = try store.load(PlayerIdentity(id: id))
            XCTAssertEqual(records.map(\.songId), [1])
            XCTAssertEqual(records.first?.dxScore, 1777)
            let db = try database(directory)
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM legacy_variants WHERE name=?", [backup.lastPathComponent]), "1")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM legacy_files"), "2")
            XCTAssertTrue([old, backup, pending].allSatisfy { !files.fileExists(atPath: $0.path) })
            XCTAssertEqual(try store.load(other).map(\.songId), [3])
        }
    }

    func testEmptyProberResponsesNeverReplaceLocalScores() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            XCTAssertTrue(try store.load(PlayerIdentity(id: id)).isEmpty)
            try save(store, [score()])
            for raw in ["", "{}", #"{"records":null}"#, #"{"records":[],"success":false}"#] {
                XCTAssertThrowsError(try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(raw.utf8)))
            }
            for (status, raw) in [(404, ""), (200, #"{"success":false,"code":404,"data":null}"#),
                                  (200, #"{"success":true,"code":200,"data":null}"#), (200, "{}")] {
                XCTAssertThrowsError(try MaimaiAPI.decodeLXNSData([ProberRecord].self, status: status, data: Data(raw.utf8))) {
                    if status == 404 || raw.contains("404") {
                        guard case MaimaiAPIError.noPlayerData = $0 else { return XCTFail("Expected no player") }
                    }
                }
            }
            let df = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(#"{"records":[]}"#.utf8))
            let lx = try MaimaiAPI.decodeLXNSData([ProberRecord].self, status: 200,
                data: Data(#"{"code":200,"success":true,"data":[]}"#.utf8))
            for empty in [df.records, lx] {
                XCTAssertThrowsError(try save(store, empty)) { XCTAssertEqual($0 as? RecordRepository.Failure, .emptyResponse) }
                XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            }
            let other = UUID().uuidString
            XCTAssertThrowsError(try save(store, [], owner: other, hasMemoryRecords: true))
            XCTAssertNoThrow(try save(store, [], owner: other))
        }
    }

    func testCorruptAndUnreadableCachesBlockQuickMergeAcrossRestarts() throws {
        try withDirectory { directory in
            let file = directory.appendingPathComponent("records_profile_\(id).json")
            try Data("[{},null]".utf8).write(to: file)
            try Data("[]".utf8).write(to: file.appendingPathExtension("bak"))
            let store = RecordRepository(directoryURL: directory)
            for _ in 0..<2 {
                XCTAssertThrowsError(try store.load(PlayerIdentity(id: id))) { XCTAssertEqual($0 as? RecordRepository.Failure, .corrupt) }
                XCTAssertThrowsError(try save(store, [score()]))
            }
            XCTAssertThrowsError(try save(store, [], full: true))
            // The replacement failed after the first display score and source rows were written.
            XCTAssertThrowsError(try save(store, [score(), score()], full: true)) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .invalidBatch)
            }
            XCTAssertEqual(try Data(contentsOf: file), Data("[{},null]".utf8))
            XCTAssertEqual(try database(directory).rows("SELECT current_count,cleanup_pending FROM archive"), [["-1", "1"]])
            for table in ["display_scores", "observations", "chart_versions", "profile_fields", "batches"] {
                XCTAssertEqual(try database(directory).scalar("SELECT COUNT(*) FROM " + table), "0")
            }
            XCTAssertThrowsError(try save(RecordRepository(directoryURL: directory), [score(2)]))
            try save(store, [score()], full: true)
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)).first?.fs, "fsd")
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            let other = UUID().uuidString.lowercased()
            let unreadable = directory.appendingPathComponent("records_identity_\(other).json")
            try FileManager.default.createDirectory(at: unreadable, withIntermediateDirectories: false)
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: other)))
            XCTAssertThrowsError(try save(store, [score()], owner: other))
            XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: unreadable.path).isEmpty)
        }
    }

    func testArchiveIdempotenceVersioningAndRollback() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let ticket = SyncGenerations().capture(id)
            for _ in 0..<2 {
                try store.save([score()], for: PlayerIdentity(id: id), ticket: ticket, mode: .full, time: 1, observations: [observation()], songs: [:])
            }
            try save(store, [score()], full: true)
            for plays in [15, 9] {
                try store.save([score()], for: PlayerIdentity(id: id), ticket: SyncGenerations().capture(id), mode: .full, time: 2,
                               observations: [observation(plays)], songs: [:])
            }
            XCTAssertThrowsError(try store.save([score(2)], for: PlayerIdentity(id: id), ticket: SyncGenerations().capture(id),
                mode: .full, time: 4, observations: [observation(7), observation(8)], songs: [:]))
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            let db = try database(directory)
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM batches"), "4")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM observations"), "4")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM profile_versions"), "1")
            XCTAssertEqual(try db.rows("SELECT name,kind,value FROM profile_fields ORDER BY name"), [
                ["empty", "ints", "0"], ["enabled", "bool", "0"], ["name", "text", "玩家A"],
                ["plays", "int", "123"], ["slot", "ints", "2"], ["slot[0]", "null", nil], ["slot[1]", "int", "0"]
            ])
            XCTAssertEqual(try db.rows("SELECT song_id,level_index,achievements,ds,fc,fs FROM display_scores"),
                           [["1", "3", "99.25", "12.7", "fc", "fsd"]])
            XCTAssertEqual(try db.rows("SELECT play_count FROM chart_versions ORDER BY seq"), [["12"], ["15"], ["9"]])
        }
    }

    func testMergedSourcesKeepTheirOwnFactsAndOnlyOneLocalScore() throws {
        try withDirectory { directory in
            let owner = PlayerIdentity(id: id)
            let store = RecordRepository(directoryURL: directory)
            let body = #"{"username":"private","nickname":"Nick","records":[{"song_id":1,"level_index":3,"achievements":98.5,"dx_score":321,"title":"Track","type":"SD"}]}"#
            let df = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(body.utf8))
            let lx = try JSONDecoder().decode(LXNSScore.self, from: Data(
                #"{"id":1,"level_index":3,"achievements":99.25,"type":"standard","fc":"fc","fs":"fsd"}"#.utf8))
            let merged = ScoreSyncEngine.mergeQuickSync(existing: [score()], incoming: df.records)
            try store.save(merged, for: owner, ticket: SyncGenerations().capture(id), mode: .lxns, time: 1,
                           observations: [SourceSample.lxns(nil, [lx]).observation(for: owner),
                                          SourceSample.divingFish(df).observation(for: owner)], songs: [:])
            let saved = try XCTUnwrap(try store.load(owner).first)
            XCTAssertEqual(saved.achievements, 99.25)
            XCTAssertEqual(saved.dxScore, 321)
            XCTAssertEqual(saved.fc, "fc")
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT source,achievements,dx_score,fc FROM chart_versions ORDER BY source"),
                           [["divingFish", "98.5", "321", nil], ["lxns", "99.25", nil, "fc"]])
            XCTAssertEqual(try db.rows("SELECT name,value FROM profile_fields"), [["nickname", "Nick"]])
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
        }
    }

    func testSQLiteFullRollsBackBatchAndRetryCommitsOnce() throws {
        try withDirectory { directory in
            let player = PlayerIdentity(id: id)
            let ticket = SyncGenerations().capture(id)
            try save(RecordRepository(directoryURL: directory), [score()])
            do {
                let db = try database(directory)
                let pages = try XCTUnwrap(db.scalar("PRAGMA page_count"))
                XCTAssertEqual(try db.scalar("PRAGMA max_page_count=" + pages), pages)
                // Restrict only this connection. The next growth forces SQLITE_FULL.
                XCTAssertThrowsError(try db.transaction(ticket: ticket, owner: id) { session in
                    let seq = try SyncHistoryStore.insert(session, batch: ticket.batchId, mode: .full, time: 7, records: [score(2)])
                    try session.run("UPDATE display_scores SET end_seq=?", [seq])
                    try RecordRepository.insertScore(score(2), seq: seq, db: session)
                    try session.run("UPDATE chart_versions SET play_count=99")
                    try session.run("UPDATE display_scores SET title=zeroblob(1048576) WHERE end_seq IS NULL")
                }) { error in
                    XCTAssertTrue(String(describing: error).lowercased().contains("full"), "\(error)")
                }
                XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM batches"), "1")
                XCTAssertEqual(try db.scalar("SELECT play_count FROM chart_versions"), "12")
                XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
            }
            let reopened = RecordRepository(directoryURL: directory)
            XCTAssertEqual(try reopened.load(player), [score()])
            for _ in 0..<2 {
                try reopened.save([score(2)], for: player, ticket: ticket, mode: .full, time: 7,
                                  observations: [observation(99)], songs: [:])
            }
            XCTAssertEqual(try reopened.load(player), [score(2)])
            XCTAssertEqual(try database(directory).rows("SELECT COUNT(*),SUM(baseline) FROM batches"), [["2", "1"]])
        }
    }

    func testCutoverRecoveryNeverFallsBackToStaleJSON() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            try save(store, [score()])
            let old = directory.appendingPathComponent("records_identity_\(id).json")
            try JSONEncoder().encode([score(2)]).write(to: old)
            let root = directory.appendingPathComponent("ScoreArchives")
            // Process exited after the cutover commit and before file cleanup.
            try database(directory).run("UPDATE archive SET cleanup_pending=1")
            try FileManager.default.removeItem(at: root.appendingPathComponent(id + ".ready"))
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            XCTAssertFalse(FileManager.default.fileExists(atPath: old.path))
            XCTAssertEqual(try database(directory).scalar("SELECT cleanup_pending FROM archive"), "0")
            try JSONEncoder().encode([score(2)]).write(to: old)
            try database(directory).run("PRAGMA user_version=7")
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id)))
            try FileManager.default.removeItem(at: root.appendingPathComponent(id + ".sqlite"))
            XCTAssertThrowsError(try save(store, [score(3)], full: true))
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id)))
            XCTAssertTrue(FileManager.default.fileExists(atPath: old.path))
        }
    }

    func testCutoverRechecksHistoryAndScoresBeforeRetryingCleanup() throws {
        try withDirectory { directory in
            let files = FileManager.default
            let player = PlayerIdentity(id: id)
            let old = directory.appendingPathComponent("records_identity_\(id).json")
            let history = directory.appendingPathComponent("history_identity_\(id).jsonl")
            let scores = try JSONEncoder().encode([score()])
            let entry = SyncHistoryEntry(identityId: id, timestampEpochMs: 12, syncMode: .full, cnRating: 9,
                                         b35Rating: 9, b15Rating: 0, recordCount: 1, playedSongsCount: 1, isBadgeBaseline: true)
            let line = try JSONEncoder().encode(entry)
            let ready = directory.appendingPathComponent("ScoreArchives/\(id).ready")
            func reopen() -> RecordRepository { RecordRepository(directoryURL: directory) }
            try scores.write(to: old)
            try line.write(to: history)
            XCTAssertEqual(try reopen().loadHistory(for: player), [entry])
            let token = try Data(contentsOf: ready)
            // After rename, before the marker. SQLite quick_check alone cannot detect a lost baseline.
            try scores.write(to: old)
            try line.write(to: history)
            try database(directory).run("UPDATE archive SET cleanup_pending=1")
            try files.removeItem(at: ready)
            try database(directory).run("UPDATE batches SET baseline=0")
            XCTAssertThrowsError(try reopen().load(player))
            XCTAssertFalse(files.fileExists(atPath: ready.path))
            try database(directory).run("UPDATE batches SET baseline=1")
            try Data("wrong generation".utf8).write(to: ready)
            XCTAssertThrowsError(try reopen().load(player))
            // After the marker, before retirement. A mismatched count cannot retire either file.
            try token.write(to: ready)
            try database(directory).run("UPDATE archive SET current_count=0")
            XCTAssertThrowsError(try reopen().loadHistory(for: player))
            XCTAssertEqual(try Data(contentsOf: old), scores)
            XCTAssertEqual(try Data(contentsOf: history), line)
            try database(directory).run("UPDATE archive SET current_count=1")
            // Cleanup cannot remove a directory or its contents. A later sync remains authoritative.
            try files.removeItem(at: old)
            try files.createDirectory(at: old, withIntermediateDirectories: false)
            let sentinel = old.appendingPathComponent("unrelated")
            try scores.write(to: sentinel)
            try save(reopen(), [score(2)])
            XCTAssertEqual(try Data(contentsOf: sentinel), scores)
            XCTAssertEqual(try database(directory).scalar("SELECT cleanup_pending FROM archive"), "1")
            try files.removeItem(at: old)
            XCTAssertEqual(try reopen().load(player), [score(2)])
            XCTAssertEqual(try reopen().loadHistory(for: player), [entry])
            XCTAssertEqual(try Data(contentsOf: ready), token)
            XCTAssertFalse(files.fileExists(atPath: history.path))
            XCTAssertEqual(try database(directory).scalar("SELECT cleanup_pending FROM archive"), "0")
        }
    }

    func testDeletionFailureIsIsolatedAndOnlyValidMarkersCanResume() throws {
        try withDirectory { directory in
            let files = FileManager.default
            let root = directory.appendingPathComponent("ScoreArchives")
            let other = UUID().uuidString.lowercased()
            let store = RecordRepository(directoryURL: directory)
            try save(store, [score()])
            try save(store, [score(2)], owner: other)
            try store.planDeletion(id)
            try store.planDeletion(other)
            var attempted = Set<String>()
            XCTAssertThrowsError(try store.recoverDeletions(identities: []) { attempted.insert($0); return false })
            XCTAssertEqual(attempted, Set([id, other]))
            let marker = root.appendingPathComponent(id + ".delete")
            try Data(other.utf8).write(to: marker)
            let survivor = PlayerIdentity(id: other.uppercased())
            let reopened = RecordRepository(directoryURL: directory)
            XCTAssertThrowsError(try reopened.recoverDeletions(identities: [survivor]) { _ in XCTFail("Unexpected deletion"); return true })
            XCTAssertThrowsError(try reopened.load(PlayerIdentity(id: id)))
            XCTAssertEqual(try reopened.load(survivor), [score(2)])
            XCTAssertTrue(files.fileExists(atPath: root.appendingPathComponent(id + ".sqlite").path))
            try Data(id.utf8).write(to: marker)
            let blocked = directory.appendingPathComponent("records_identity_\(id).json")
            try files.createDirectory(at: blocked, withIntermediateDirectories: false)
            XCTAssertThrowsError(try reopened.recoverDeletions(identities: [survivor]) { $0 == self.id })
            XCTAssertTrue(files.fileExists(atPath: marker.path))
            try files.removeItem(at: blocked)
            try reopened.recoverDeletions(identities: [survivor]) { $0 == self.id }
            XCTAssertFalse(try files.contentsOfDirectory(atPath: root.path).contains { $0.hasPrefix(id + ".") })
            let reset = root.appendingPathComponent("reset")
            try Data().write(to: reset)
            XCTAssertThrowsError(try reopened.recoverDeletions(identities: []) { _ in true })
            XCTAssertTrue(files.fileExists(atPath: root.appendingPathComponent(other + ".sqlite").path))
            XCTAssertThrowsError(try reopened.reset { false })
            try reopened.recoverDeletions(identities: [survivor]) { _ in false }
            XCTAssertEqual(try reopened.load(survivor), [score(2)])
        }
    }

    func testDeletionResumeAndExplicitResetIncludeUndecodableAccounts() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let other = UUID().uuidString.lowercased()
            try save(store, [score()])
            try save(store, [score(2)], owner: other)
            try store.planDeletion(id)
            try store.recoverDeletions(identities: []) { $0 == self.id }
            XCTAssertTrue(try store.load(PlayerIdentity(id: id)).isEmpty)
            XCTAssertEqual(try store.load(PlayerIdentity(id: other)), [score(2)])
            try Data().write(to: directory.appendingPathComponent("records_profile_unknown.json.bak"))
            try Data().write(to: directory.appendingPathComponent("history_identity_unknown.jsonl"))
            try Data().write(to: directory.appendingPathComponent("songdata.json"))
            try store.reset { true }
            XCTAssertEqual(Set(try FileManager.default.contentsOfDirectory(atPath: directory.path)), ["songdata.json", "ScoreArchives"])
            XCTAssertTrue(try store.load(PlayerIdentity(id: other)).isEmpty)
        }
    }

    func testBindingGenerationAndSourceIsolation() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            func player(_ version: Int64, binding: String) -> PlayerIdentity {
                var value = PlayerIdentity(id: id)
                value.archiveLinks["selfHosted"] = ArchiveLink(id: binding, version: version, accountProof: nil, friendProof: nil)
                return value
            }
            let link = UUID().uuidString.lowercased()
            let owner = player(2, binding: link)
            let full = ArchiveObservation(source: "cn.full", bindingId: link, bindingVersion: 2, coverage: "complete",
                                          observedAt: 10, charts: observation().charts)
            let quick = ArchiveObservation(source: "cn.quick", bindingId: link, bindingVersion: 2, coverage: "complete",
                                          observedAt: 11, charts: [ArchiveChart(key: "1:3", songId: 1, levelIndex: 3)])
            let failed = ArchiveObservation(source: "cn.rival", bindingId: link, bindingVersion: 2, coverage: "failed")
            try store.save([score()], for: owner, ticket: SyncGenerations().capture(id), mode: .full,
                           time: 10, observations: [full], songs: [:])
            var projected = score()
            projected.apBonusEnabled = true
            try store.save([projected], for: owner, ticket: SyncGenerations().capture(id), mode: .quick,
                           time: 11, observations: [quick, failed], songs: [:])
            XCTAssertThrowsError(try store.load(player(1, binding: link)))
            XCTAssertThrowsError(try store.loadSnapshot(player(1, binding: link))) {
                XCTAssertEqual($0 as? RecordRepository.Failure, .bindingMismatch)
            }
            XCTAssertThrowsError(try store.loadHistory(for: player(2, binding: UUID().uuidString)))
            let newer = player(3, binding: link)
            XCTAssertEqual(try store.load(newer), [score()])
            XCTAssertThrowsError(try store.save([score(2)], for: newer, ticket: SyncGenerations().capture(id), mode: .full,
                                               time: 12, observations: [full], songs: [:]))
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT source,play_count FROM chart_versions ORDER BY seq"),
                           [["cn.full", "12"], ["cn.quick", nil]])
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM observations WHERE coverage='failed'"), "1")
        }
    }

    func testLegacyUsernameCopyRequiresUnambiguousOwnership() throws {
        try withDirectory { directory in
            let name = "synthetic"
            let binding = DivingFishBinding(authMethod: .divingFishPassword, accountKey: name, username: name,
                                            nickname: "", boundAtEpochMs: 0)
            let player = PlayerIdentity(id: id, divingFish: binding)
            let other = PlayerIdentity(divingFish: binding)
            let file = directory.appendingPathComponent("records_\(name.sha256Hex).json")
            let copy = directory.appendingPathComponent("records_identity_\(id).json")
            let raw = try JSONEncoder().encode([score()])
            try raw.write(to: file)
            try raw.write(to: copy)
            let store = RecordRepository(directoryURL: directory)
            try store.recoverDeletions(identities: [player, other]) { _ in false }
            XCTAssertTrue(try store.load(other).isEmpty)
            try store.recoverDeletions(identities: [player]) { _ in false }
            XCTAssertEqual(try store.load(player).map(\.songId), [1])
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            XCTAssertFalse(FileManager.default.fileExists(atPath: copy.path))
            try store.planDeletion(id)
            try store.recoverDeletions(identities: [player]) { _ in XCTFail("Still bound"); return false }
            XCTAssertEqual(try store.load(player).map(\.songId), [1])
        }
    }

    func testV2IdentifiersCheckedBeforeMigration() throws {
        let profile = ScoreProfile(id: try XCTUnwrap(UUID(uuidString: id)), provider: .lxns, authMethod: .lxnsOAuth,
                                   accountKey: "synthetic", username: "", nickname: "")
        let valid = try JSONEncoder().encode([profile])
        XCTAssertEqual(AccountCredentialStore.decodeLegacyProfiles(valid)?.count, 1)
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(try JSONEncoder().encode([profile, profile])))
        let text = String(decoding: valid, as: UTF8.self).replacingOccurrences(of: id.uppercased(), with: "../bad")
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(Data(text.utf8)))
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(Data([255]) + valid))
    }

    func testDivingFish400IsNeverAReauthenticationSignal() {
        for code in [400, 401, 403, 404, 429, 500] {
            XCTAssertThrowsError(try MaimaiAPI.decodeDivingFishRecords(status: code, data: Data())) { error in
                guard case MaimaiAPIError.httpError(let status, _) = error else { return XCTFail("Missing HTTP status") }
                XCTAssertEqual(status, code)
                XCTAssertEqual(MaimaiAPI.shouldRetryLogin(after: error), code == 401 || code == 403)
                XCTAssertEqual(MaimaiAPI.shouldRetryUploadLogin(after: error), code == 401 || code == 403)
            }
        }
        XCTAssertFalse(MaimaiAPI.shouldRetryLogin(after: MaimaiAPIError.unauthorized("local failure")))
    }

    func testBadUploadResultsAndOAuthCallbackConfusionAreRejected() throws {
        for raw in [#"{"status":"ERROR"}"#, #"{"success":false}"#, #"{"data":{"status":"error"}}"#] {
            XCTAssertThrowsError(try MaimaiAPI.validateUploadBody(Data(raw.utf8)))
        }
        for raw in ["", "ok", #"{"success":true}"#] { try MaimaiAPI.validateUploadBody(Data(raw.utf8)) }
        let good = "maimaidata://oauth/lxns?state=test&code=ok"
        XCTAssertEqual(try MaimaiAPI.parseOAuthCallback(url: XCTUnwrap(URL(string: good)), expectedState: "test"), "ok")
        for callback in [good.replacingOccurrences(of: "oauth", with: "other"),
                         good.replacingOccurrences(of: "oauth", with: "user@oauth"),
                         good.replacingOccurrences(of: "oauth", with: "oauth:80"),
                         good.replacingOccurrences(of: "lxns", with: "lxns/extra"),
                         good + "#fragment", good + "&code=extra", good + "&state=test"] {
            let url = try XCTUnwrap(URL(string: callback))
            XCTAssertThrowsError(try MaimaiAPI.parseOAuthCallback(url: url, expectedState: "test"))
        }
        XCTAssertTrue(LXNSSecret(grantedScopes: "read_player write_player").allowsWrite(fallback: false))
        XCTAssertFalse(LXNSSecret(grantedScopes: "read_player").allowsWrite(fallback: true))
        XCTAssertFalse(LXNSSecret(grantedScopes: "").allowsWrite(fallback: true))
        XCTAssertTrue(LXNSSecret().allowsWrite(fallback: true))
    }

    func testPrivateSessionAndScopedOneTimeLegacyCookieCleanup() throws {
        let config = MaimaiAPI.privateSessionConfiguration()
        XCTAssertNil(config.httpCookieStorage)
        XCTAssertNil(config.urlCache)
        XCTAssertFalse(config.httpShouldSetCookies)
        XCTAssertEqual(config.httpCookieAcceptPolicy, .never)
        let storage = try XCTUnwrap(URLSessionConfiguration.ephemeral.httpCookieStorage)
        let cache = URLCache(memoryCapacity: 4 * 1024 * 1024, diskCapacity: 0, diskPath: nil)
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let hosts = ["www.diving-fish.com", "maimai.lxns.net", "notdiving-fish.com"]
        let cookies = try hosts.map { host in
            try XCTUnwrap(HTTPCookie(properties: [.domain: host, .path: "/", .name: "jwt_token", .value: "sample"]))
        }
        for cookie in cookies { storage.setCookie(cookie) }
        let url = try XCTUnwrap(URL(string: "https://www.diving-fish.com/test"))
        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
        let request = URLRequest(url: url)
        cache.storeCachedResponse(CachedURLResponse(response: response, data: Data("score".utf8),
                                                     storagePolicy: .allowedInMemoryOnly), for: request)
        XCTAssertNotNil(cache.cachedResponse(for: request))
        MaimaiAPI.clearLegacyProberCache(defaults: defaults, cookies: storage, cache: cache)
        XCTAssertEqual(storage.cookies?.map(\.domain), ["notdiving-fish.com"])
        XCTAssertNil(cache.cachedResponse(for: request))
        storage.setCookie(cookies[0])
        MaimaiAPI.clearLegacyProberCache(defaults: defaults, cookies: storage, cache: cache)
        XCTAssertEqual(storage.cookies?.count, 2)
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let redirect = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 302, httpVersion: nil, headerFields: nil))
        var rejected = false
        RejectRedirectsDelegate().urlSession(session, task: session.dataTask(with: url),
            willPerformHTTPRedirection: redirect, newRequest: request) { rejected = $0 == nil }
        XCTAssertTrue(rejected)
    }

    func testPartialIdentityListsStayReadOnlyAndSecretStatesAreDistinct() throws {
        let valid = #"{"id":"\#(id)","label":"one"}"#
        for raw in ["[\(valid),{}]", "[\(valid),\(valid)]", "[\(valid),null]"] {
            let snapshot = AccountCredentialStore.identitySnapshot(from: Data(raw.utf8), activeID: id)
            XCTAssertEqual(snapshot.identities.map(\.id), [id])
            XCTAssertTrue(snapshot.loadFailed)
        }
        XCTAssertFalse(AccountCredentialStore.identitySnapshot(from: Data("[]".utf8), activeID: nil).loadFailed)
        let old = Data(#"{"syncToken":"legacy"}"#.utf8)
        let read = AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .found(old))
        let secret = try XCTUnwrap(AccountCredentialStore.checkedSecret(read, accountKey: "100"))
        XCTAssertEqual(secret.syncToken, "legacy")
        XCTAssertEqual(secret.accountKey, "100")
        XCTAssertThrowsError(try AccountCredentialStore.checkedSecret(.found(secret), accountKey: "200"))
        XCTAssertNil(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .notFound).value())
        XCTAssertThrowsError(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .failed).value())
        XCTAssertThrowsError(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .found(Data())).value())
    }

    func testV1CleanupRequiresAllCommittedOwnersAndReadableSecrets() throws {
        typealias Store = AccountCredentialStore
        let old = Store.LegacyV1(accounts: [SavedAccount(username: "A", password: "one")],
                                 username: "B", password: "two", cookie: "session")
        func account(_ name: String) -> PlayerIdentity {
            PlayerIdentity(divingFish: DivingFishBinding(authMethod: .divingFishPassword, accountKey: name,
                                                          username: name, nickname: "", boundAtEpochMs: 1))
        }
        let a = account("A"), b = account("B")
        func snapshot(_ players: [PlayerIdentity], failed: Bool = false) -> Store.LoadedIdentities {
            .init(identities: players, activeIdentityId: b.id, loadFailed: failed)
        }
        let committed = snapshot([a, b])
        var slots = [a.id: DivingFishSecret(username: "A", password: "one", accountKey: "A"),
                     b.id: DivingFishSecret(username: "B", password: "two", cookie: "session", accountKey: "B")]
        XCTAssertTrue(try old.canRetire(committed) { slots[$0] })
        func extra(_ name: String, _ password: String) -> Store.LegacyV1 {
            Store.LegacyV1(accounts: old.accounts + [SavedAccount(username: name, password: password)],
                           username: old.username, password: old.password, cookie: old.cookie)
        }
        XCTAssertTrue(try extra("A", "one").canRetire(committed) { slots[$0] })
        XCTAssertFalse(try extra("A", "different").canRetire(committed) { slots[$0] })
        XCTAssertFalse(try extra("B", "different").canRetire(committed) { slots[$0] })
        let conflict = Store.LegacyV1(accounts: [SavedAccount(username: "B", password: "two")],
                                      username: "B", password: "different", cookie: "session")
        XCTAssertFalse(try conflict.canRetire(committed) { slots[$0] })
        XCTAssertFalse(try old.canRetire(snapshot([a])) { slots[$0] })
        XCTAssertFalse(try old.canRetire(snapshot([a, b, account("A")])) { slots[$0] })
        XCTAssertFalse(try old.canRetire(snapshot([a, b], failed: true)) { _ in XCTFail("Partial metadata"); return nil })
        XCTAssertThrowsError(try old.canRetire(committed) { _ in throw Store.StorageError.read })
        slots[b.id]?.accountKey = "A"
        XCTAssertFalse(try old.canRetire(committed) { slots[$0] })
        slots[b.id] = DivingFishSecret(username: "B", password: "two", accountKey: "B")
        XCTAssertFalse(try old.canRetire(committed) { slots[$0] })
        slots[b.id] = nil
        XCTAssertFalse(try old.canRetire(committed) { slots[$0] })
    }

    func testInterruptedUnbindOnlyRetiresItsOwnCommittedSlot() throws {
        typealias Store = AccountCredentialStore
        let binding = DivingFishBinding(authMethod: .divingFishPassword, accountKey: "A", username: "A",
                                        nickname: "", boundAtEpochMs: 1)
        let bound = PlayerIdentity(id: id, divingFish: binding)
        var unbound = bound
        unbound.divingFish = nil
        try unbound.recordBindingChange(.divingFish, from: bound)
        let data = try JSONEncoder().encode([unbound, PlayerIdentity(divingFish: binding)])
        let snapshot = Store.identitySnapshot(from: data, activeID: id)
        var deleted = 0
        func remove(_ owner: String, _ channel: SyncChannelKind) -> Bool {
            XCTAssertEqual(owner, id)
            XCTAssertEqual(channel, .divingFish)
            deleted += 1
            return true
        }
        let slot = DivingFishSecret(username: "A", accountKey: "A")
        let partial = Store.LoadedIdentities(identities: [unbound], activeIdentityId: id, loadFailed: true)
        XCTAssertThrowsError(try Store.recoverUnbindings(partial, read: { _, _ in slot }, remove: remove))
        var damaged = unbound
        damaged.archiveLinks["divingFish"] = ArchiveLink(id: id, version: 2, accountProof: "torn", friendProof: nil)
        let invalid = Store.LoadedIdentities(identities: [damaged], activeIdentityId: id, loadFailed: false)
        try Store.recoverUnbindings(invalid, read: { _, _ in DivingFishSecret() }, remove: remove)
        XCTAssertThrowsError(try Store.recoverUnbindings(snapshot, read: { _, _ in throw Store.StorageError.read }, remove: remove))
        try Store.recoverUnbindings(snapshot, read: { _, _ in DivingFishSecret(accountKey: "B") }, remove: remove)
        try Store.recoverUnbindings(snapshot, read: { _, _ in DivingFishSecret(username: "B") }, remove: remove)
        XCTAssertThrowsError(try Store.recoverUnbindings(snapshot, read: { _, _ in slot }, remove: { _, _ in false }))
        XCTAssertEqual(deleted, 0)
        try Store.recoverUnbindings(snapshot, read: { _, _ in slot }, remove: remove)
        try Store.recoverUnbindings(snapshot, read: { _, _ in nil }, remove: remove)
        var rebound = unbound
        rebound.divingFish = binding
        try rebound.recordBindingChange(.divingFish, from: unbound)
        let current = Store.LoadedIdentities(identities: [rebound], activeIdentityId: id, loadFailed: false)
        try Store.recoverUnbindings(current, read: { _, _ in XCTFail("Still bound"); return slot }, remove: remove)
        XCTAssertEqual(deleted, 1)
    }

    func testCredentialCommitOrdersWritesAndRollsBackMetadataFailure() throws {
        let old = Data("old".utf8), new = Data("new".utf8)
        for original: Data? in [old, nil] {
            var writes: [Data?] = []
            let previous: AccountCredentialStore.Read<Data> = original.map { .found($0) } ?? .notFound
            XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: previous, replacement: new, write: {
                writes.append($0)
                return true
            }, saveMetadata: {
                XCTAssertEqual(writes, [new])
                return false
            })) { XCTAssertEqual($0 as? AccountCredentialStore.StorageError, .write) }
            XCTAssertEqual(writes, [new, original])
        }
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .failed, replacement: new,
            write: { _ in XCTFail("Unreadable secret was overwritten"); return true },
            saveMetadata: { XCTFail("Metadata was written"); return true }))
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .found(old), replacement: new,
            write: { _ in false }, saveMetadata: { XCTFail("Missing key"); return true }))
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .found(old), replacement: new,
            write: { $0 == new }, saveMetadata: { false })) {
            XCTAssertEqual($0 as? AccountCredentialStore.StorageError, .rollback)
        }
    }

    @MainActor
    func testStoreOwnedSyncSurvivesAwaitingViewCancellation() async throws {
        let coordinator = SyncCoordinator()
        let started = AsyncStream<Void>.makeStream()
        let resume = AsyncStream<Void>.makeStream()
        let caller = Task {
            try await coordinator.run(id: id) {
                started.continuation.finish()
                for await _ in resume.stream {}
                try Task.checkCancellation()
                return 42
            }
        }
        for await _ in started.stream {}
        caller.cancel()
        XCTAssertTrue(coordinator.busy)
        resume.continuation.finish()
        let result = try await caller.value
        XCTAssertEqual(result, 42)
        XCTAssertFalse(coordinator.busy)
    }

    @MainActor
    func testRemovalDrainsSyncAndInvalidatesLateWritesAndOAuthCallbacks() async throws {
        let coordinator = SyncCoordinator()
        let authorization = coordinator.generations.capture(id)
        let other = coordinator.generations.capture("other")
        let started = AsyncStream<Void>.makeStream()
        var events: [String] = []
        let identity = id
        let caller = Task {
            try await coordinator.run(id: identity) {
                let captured = try XCTUnwrap(SyncGenerations.current)
                started.continuation.finish()
                do { try await Task.sleep(for: .seconds(10)) } catch {}
                // Simulate a non-cooperative callback on an independent worker.
                let stale = await Task.detached { (try? captured.check(identity)) == nil }.value
                XCTAssertTrue(stale)
                XCTAssertThrowsError(try captured.commit(for: identity) { events.append("stale-write") })
                events.append("logout")
            }
        }
        for await _ in started.stream {}
        try await coordinator.mutate(id: id) { events.append("remove") }
        guard case .failure(let error) = await caller.result else { return XCTFail("Expected cancellation") }
        XCTAssertTrue(error is CancellationError)
        XCTAssertEqual(events, ["logout", "remove"])
        XCTAssertFalse(coordinator.busy)
        XCTAssertThrowsError(try authorization.check(id))
        XCTAssertNoThrow(try other.check("other"))
        let beforeRebind = coordinator.generations.capture(id)
        try await coordinator.run(id: id, binding: true) {
            XCTAssertThrowsError(try beforeRebind.check(identity))
            try XCTUnwrap(SyncGenerations.current).check(identity)
        }
        coordinator.generations.invalidate(nil)
        XCTAssertThrowsError(try other.check("other"))
    }

    func testDirectTrustRefusalAndAmbiguousTLSAreDistinctFromCancellation() {
        let cancelled = URLError(.cancelled)
        let rejected = CNDirectSyncEngine.transferFailure(cancelled, trustRejected: true, sentBytes: 0)
        XCTAssertEqual(rejected.category, .tls)
        XCTAssertTrue(rejected.isConfigRefreshable)
        XCTAssertFalse(rejected.isAmbiguousLogin)
        XCTAssertTrue(CNDirectSyncEngine.transferFailure(cancelled, trustRejected: true, sentBytes: 5).isAmbiguousLogin)
        let untrusted = CNDirectSyncEngine.transferFailure(URLError(.serverCertificateUntrusted))
        XCTAssertEqual(untrusted.category, .tls)
        XCTAssertTrue(untrusted.isAmbiguousLogin)
        XCTAssertFalse(CNDirectSyncEngine.transferFailure(cancelled).isConfigRefreshable)
        XCTAssertNil(DataStore.recordSyncFailureMessage(cancelled))
    }

    func testDirectResponseAndPaginationBounds() throws {
        var body = CNDirectSyncEngine.ResponseBuffer(limit: 4)
        XCTAssertTrue(body.accept(expectedLength: -1))
        XCTAssertTrue(body.append(Data([1, 2])))
        XCTAssertTrue(body.append(Data([3, 4])))
        XCTAssertFalse(body.append(Data([5])))
        XCTAssertEqual(body.bytes.count, 4)
        XCTAssertTrue(body.exceeded)
        var tooLarge = CNDirectSyncEngine.ResponseBuffer(limit: 4)
        XCTAssertFalse(tooLarge.accept(expectedLength: 5))
        XCTAssertFalse(tooLarge.append(Data([1])))
        XCTAssertEqual(try CNDirectSyncEngine.checkedTotal(49_999, adding: 1), 50_000)
        XCTAssertThrowsError(try CNDirectSyncEngine.checkedTotal(50_000, adding: 1))
        XCTAssertThrowsError(try CNDirectSyncEngine.checkedTotal(1, adding: .max))
    }

    func testOneTimeQRAndSessionRequestsNeverReplay() async throws {
        for kind: CNDirectSyncEngine.RequestKind in [.qrLookup, .session, .read] {
            var attempts = 0
            do {
                try await CNDirectSyncEngine.retry(kind) { () throws -> Void in
                    attempts += 1
                    throw CNDirectSyncError(.transport)
                }
                XCTFail("Expected transport failure")
            } catch let error as CNDirectSyncError {
                XCTAssertEqual(error.category, .transport)
            }
            XCTAssertEqual(attempts, kind == .read ? 2 : 1)
        }
    }

    func testCatalogSanityPerSourceRefreshAndSignedAndroidRelease() throws {
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSSongListResponse.self, from: Data("{}".utf8)))
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSSongDifficulties.self, from: Data(#"{"standard":[]}"#.utf8)))
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSAPIEnvelope<[LXNSScore]>.self, from: Data(#"{"success":true,"data":[]}"#.utf8)))
        XCTAssertFalse(CatalogPolicy.accepts(0, replacing: 0))
        XCTAssertFalse(CatalogPolicy.accepts(499, replacing: 1000))
        XCTAssertTrue(CatalogPolicy.accepts(500, replacing: 1000))
        let now = Date(timeIntervalSince1970: 1000)
        XCTAssertTrue(CatalogPolicy.needsRefresh(nil, now: now, interval: 600))
        XCTAssertFalse(CatalogPolicy.needsRefresh(now.addingTimeInterval(-599), now: now, interval: 600))
        XCTAssertTrue(CatalogPolicy.needsRefresh(now.addingTimeInterval(-600), now: now, interval: 600))
        XCTAssertTrue(CatalogPolicy.needsRefresh(now.addingTimeInterval(1), now: now, interval: 600))
        var edge = EdgeReleaseInfo(version: "1.0.0", notes: "signed", androidDownloadUrl: "https://example.org/app.apk",
                                   androidSha256: String(repeating: "AB", count: 32))
        let atom = AppReleaseInfo(version: "99.0.0", notes: "unsigned", htmlURL: "https://example.org/new")
        func merged() -> AppReleaseInfo? {
            BootstrapService.mergeLatestRelease(edge: edge, github: atom, platform: "android", iosChannel: "sideload")
        }
        XCTAssertEqual(merged()?.androidSha256, String(repeating: "ab", count: 32))
        XCTAssertEqual(merged()?.version, "1.0.0")
        edge.androidSha256 = String(repeating: "z", count: 64)
        XCTAssertNil(merged())
        edge.githubReleaseUrl = "https://example.org/signed"
        XCTAssertEqual(merged()?.htmlURL, edge.githubReleaseUrl)
        XCTAssertNil(merged()?.androidSha256)
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: nil, github: atom, platform: "android", iosChannel: ""), atom)
    }

    func testFeedbackRedactsPastedErrorsAndBothAttachmentsButKeepsExplicitContact() throws {
        let diagnostic = "Authorization: Basic secret1\nuserId=4321\nCookie: session=abc; second=xyz"
        let body = try FeedbackService.buildRequestBody(category: .sync, message: "failed pwd=one two; three",
            contact: "me@example.org", appVersion: "1", osMajor: "17", diagnostics: diagnostic,
            crashSummary: "Failed to connect to secret.example.org/192.0.2.1:443\nMAIDsecret2")
        let text = String(decoding: body, as: UTF8.self)
        for secret in ["secret1", "4321", "xyz", "three", "secret.example.org", "secret2"] {
            XCTAssertFalse(text.contains(secret))
        }
        XCTAssertTrue(text.contains("me@example.org"))
    }

    func testOverseasFailureOnlyClaimsCacheForVisibleRegion() {
        func message(_ displayed: MaimaiConstants.ServerRegion?, songs: Bool, failed: Bool = true) -> String {
            CatalogPolicy.failureMessage(region: .jp, displayedRegion: displayed, hasVisibleSongs: songs,
                                         regionFetchFailed: failed, detail: "offline")
        }
        let retry = "日服曲库获取失败，请稍后重试。\noffline"
        XCTAssertEqual(message(nil, songs: false), retry)
        XCTAssertEqual(message(.jp, songs: false), retry)
        XCTAssertEqual(message(.cn, songs: true), retry)
        XCTAssertEqual(message(.intl, songs: true), retry)
        XCTAssertEqual(message(.jp, songs: true), "日服曲库获取失败，正在使用本地缓存。\noffline")
        XCTAssertFalse(message(.jp, songs: true, failed: false).contains("缓存"))
    }

    func testOfflineVersionCheckCannotClaimLatestButRetainsKnownUpdates() throws {
        for platform in ["ios", "android"] {
            let edge = EdgeReleaseInfo(version: "1.3.0", notes: "", githubReleaseUrl: "https://example.org/release", build: 10)
            let prior = AppReleaseInfo(version: "1.4.0", notes: "", htmlURL: "https://example.org/new")
            func check(_ cached: EdgeReleaseInfo?, confirmed: Bool = false, atom: AppReleaseInfo? = nil,
                       known: AppReleaseInfo? = nil, build: Int = 10) -> BootstrapService.ReleaseCheck? {
                BootstrapService.resolveReleaseCheck(edge: cached, edgeConfirmed: confirmed, github: atom,
                    platform: platform, iosChannel: "sideload", currentVersion: "1.3.0", currentBuild: build, knownUpdate: known)
            }
            XCTAssertNil(check(nil))
            XCTAssertNil(check(edge))
            XCTAssertNil(check(edge, build: 11))
            XCTAssertEqual(check(edge, confirmed: true)?.source, .edge)
            XCTAssertEqual(check(nil, atom: prior)?.source, .github)
            XCTAssertEqual(check(edge, known: prior)?.release, prior)
            XCTAssertEqual(check(nil, known: prior)?.source, .cache)
            let cached = try XCTUnwrap(check(edge, build: 9))
            XCTAssertEqual(cached.source, .cache)
            XCTAssertEqual(cached.release.build, 10)
            let bothCached = try XCTUnwrap(check(edge, known: prior, build: 9))
            XCTAssertEqual(bothCached.source, .cache)
            XCTAssertEqual(bothCached.release, platform == "android" ? cached.release : prior)
        }
    }
}
