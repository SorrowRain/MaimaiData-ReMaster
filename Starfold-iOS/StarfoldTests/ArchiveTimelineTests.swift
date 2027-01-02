import XCTest
@testable import Starfold

final class ArchiveTimelineTests: XCTestCase {
    private let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private var db: ArchiveDatabase!

    override func setUpWithError() throws {
        try super.setUpWithError()
        db = try ArchiveDatabase(file, create: true)
        for statement in ArchiveSQL.schema { try db.run(statement) }
    }

    override func tearDownWithError() throws {
        db = nil
        try FileManager.default.removeItem(at: file)
        try super.tearDownWithError()
    }

    private func batch(_ seq: Int64, _ mode: SyncMode = .full) throws {
        try db.run("""
            INSERT INTO batches(seq,id,observed_ms,mode,record_count,played_songs,baseline)
            VALUES(?,?,?,?,1,1,0)
            """, [seq, "batch-\(seq)", 1000 - seq, mode.rawValue])
    }

    private func score(_ song: Int, _ seq: Int64, to end: Int64? = nil, level: Int = 3, type: String = "SD",
                       achievement: Double = 99, dx: Int = 1, fc: String = "", fs: String = "",
                       ds: Double = 12, title: String = "Track") throws {
        let record = ProberRecord(achievements: achievement, ds: ds, fc: fc, fs: fs, levelIndex: level,
                                  songId: song, title: title, type: type, dxScore: dx)
        try RecordRepository.insertScore(record, seq: seq, db: db)
        if let end {
            try db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND first_seq=?", [end, record.id, seq])
        }
    }

    private func history(_ song: Int, level: Int = 3, through seq: Int64? = nil) throws -> [ArchiveChartPoint] {
        try ArchiveTimelineReader.history(db, songId: song, levelIndex: level, through: seq)
    }

    func testTrendFiltersBeforeLimitAndOnlyAppendsLatestPendingSave() throws {
        try db.transaction(owner: "local") { db in
            for n in 1...104 {
                try db.run("""
                    INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline,cn,b35,b15,catalog,rules)
                    VALUES(?,?,'quick',2,1,0,?,?,?,'legacy','legacy')
                    """, ["legacy:\(n)", n, n == 102 ? -1 : n, n == 103 ? -1 : n, n == 104 ? -1 : 0])
            }
        }
        try batch(105, .lxns)
        try batch(107, .divingFish)
        try db.run("PRAGMA query_only=ON")
        let result = try ArchiveTimelineReader.batches(db, owner: "local")
        XCTAssertEqual(result.map(\.seq), Array(Int64(2)...101) + [107])
        XCTAssertTrue(result.dropLast().allSatisfy(\.isLegacy))
        XCTAssertEqual(result.first?.rating?.identityId, "local")
        XCTAssertEqual(result.last?.mode, .divingFish)
        XCTAssertNil(result.last?.rating)
        XCTAssertNil(try ArchiveTimelineReader.compare(db, through: 101))
        XCTAssertNil(try ArchiveTimelineReader.compare(db, through: 105))
        XCTAssertNil(try ArchiveTimelineReader.compare(db, through: 108))
        XCTAssertEqual(try ArchiveTimelineReader.compare(db, through: 107),
                       ArchiveComparison(previousAtMs: 895, changes: []))
    }

    func testSettledSelectionUsesPendingPredecessorAndAliasEndingWithoutReplacement() throws {
        try batch(1)
        try batch(2, .quick)
        try batch(3)
        try db.run("UPDATE batches SET cn=10,b35=7,b15=3,catalog='v1',rules='r1' WHERE seq=3")
        try score(1, 1)
        try score(1, 2, to: 3, type: "sd", achievement: 100)
        let batches = try ArchiveTimelineReader.batches(db, owner: "local")
        XCTAssertEqual(batches.map(\.seq), [3])
        XCTAssertEqual(batches.first?.catalog, "v1")
        XCTAssertEqual(batches.first?.rules, "r1")
        XCTAssertEqual(batches.first?.rating?.b15Rating, 3)
        let comparison = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 3))
        XCTAssertEqual(comparison.previousAtMs, 998)
        XCTAssertEqual(comparison.changes.first?.kind, .correction)
        XCTAssertEqual(comparison.changes.first?.before?.achievements, 100)
        XCTAssertEqual(try history(1).map(\.value.achievements), [99, 100, 99])
    }

    func testQuickBadgesAndMetadataDoNotCreateSpuriousChanges() throws {
        try batch(1)
        try batch(2, .quick)
        try batch(3, .quick)
        try batch(4, .lxns)
        try score(1, 1, to: 2, achievement: 99.000049, fc: "FC", fs: "FS")
        try score(1, 2, to: 3, ds: 13, title: "Renamed")
        try score(1, 3, to: 4, achievement: 99.000051, fc: "fcp")
        try score(1, 4, achievement: 99.000051, dx: 3, fc: "fcp")
        XCTAssertEqual(try ArchiveTimelineReader.compare(db, through: 2)?.changes, [])
        let change = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 3)?.changes.first)
        XCTAssertEqual(change.kind, .achievement)
        XCTAssertEqual(change.before, ArchiveScoreValue(achievements: 99, dxScore: 1, fc: "fc", fs: "fs"))
        XCTAssertEqual(change.after, ArchiveScoreValue(achievements: 99.0001, dxScore: 1, fc: "fcp", fs: "fs"))
        XCTAssertEqual(try ArchiveTimelineReader.compare(db, through: 4)?.changes.first?.kind, .correction)
        XCTAssertEqual(try history(1, through: 3).map(\.seq), [3, 1])
        XCTAssertEqual(try history(1).map(\.seq), [4, 3, 1])
        XCTAssertEqual(try history(1).dropFirst().first?.value, change.after)
    }

    func testAllGroupsAndRestorationIncludingAnUndatedBaseline() throws {
        try batch(1)
        try batch(2)
        try batch(3)
        try score(1, 0, to: 3)
        try score(1, 3, achievement: 100)
        try score(2, 1, to: 3)
        try score(2, 3, dx: 2)
        try score(3, 2, to: 3, fs: "fs")
        try score(3, 3, fs: "fsp")
        try score(4, 3)
        try score(5, 1, to: 2)
        try score(5, 3)
        try score(6, 2, to: 3)
        try score(6, 3, achievement: 98)
        try db.run(ArchiveSQL.indexScoreEnds)
        let changes = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 3)?.changes)
        XCTAssertEqual(changes.map(\.kind), [.achievement, .dx, .badge, .newChart, .restored, .correction])
        XCTAssertEqual(changes.map(\.songId), Array(1...6))
        XCTAssertNil(changes.first { $0.kind == .restored }?.before)
        XCTAssertTrue(try history(1, through: 2).isEmpty)
        XCTAssertEqual(try history(1).map(\.seq), [3])
        XCTAssertEqual(try history(5).map(\.isRestored), [true, false])
        XCTAssertEqual(try history(5, through: 2).map(\.seq), [1])
    }

    func testTypeAliasesCombineBestFieldsWithoutMixingTypesLevelsOrUtageSides() throws {
        try batch(1, .divingFish)
        try batch(2, .lxns)
        try score(1, 1, to: 2, type: "sd", achievement: 98, dx: 9, fc: "fc")
        try score(1, 1, achievement: 99, fs: "FS")
        try score(1, 2, type: "sd", achievement: 100, dx: 9, fc: "fc")
        try score(1, 1, type: "DX", achievement: 101)
        try score(1, 1, level: 2)
        try score(100_001, 1, level: 10, type: "utage")
        try score(100_001, 1, to: 2, level: 11, type: "utage")
        try score(100_001, 2, level: 11, type: "UTAGE", dx: 2)
        let changes = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 2)?.changes)
        XCTAssertEqual(changes.map(\.levelIndex), [3, 11])
        XCTAssertEqual(changes.first?.before, ArchiveScoreValue(achievements: 99, dxScore: 9, fc: "fc", fs: "fs"))
        XCTAssertEqual(try history(1).map(\.value.achievements), [100, 99])
        let dx = try ArchiveTimelineReader.history(db, songId: 1, levelIndex: 3, through: nil, type: "dx")
        XCTAssertEqual(dx.map(\.value.achievements), [101])
        XCTAssertEqual(try history(100_001, level: 10).map(\.seq), [1])
        XCTAssertEqual(try history(100_001, level: 11).map(\.seq), [2, 1])
    }

    func testHidingDXOnlyChangesKeepsSimultaneousBadgeGains() throws {
        try batch(1)
        try batch(2)
        for id in 1...4 { try score(id, 1, to: 2, fc: "fc", fs: "fs") }
        try score(1, 2, dx: 2, fc: "fcp", fs: "fs")
        try score(2, 2, dx: 2, fc: "fc", fs: "fsp")
        try score(3, 2, dx: 2, fc: "fc", fs: "fs")
        try score(4, 2, achievement: 100, dx: 2, fc: "ap", fs: "fsp")
        let comparison = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 2))
        XCTAssertEqual(comparison.defaultChanges.map(\.songId), [4, 1, 2])
        XCTAssertEqual(comparison.defaultChanges.map(\.kind), [.achievement, .badge, .badge])
        XCTAssertEqual(comparison.changes.filter { $0.kind == .dx }.map(\.songId), [3])
    }

    func testEqualGainsUseTypeAsTheFinalOrderingKeyAndKeepRawDXChanges() throws {
        try batch(1)
        try batch(2)
        for type in ["SD", "DX"] {
            try score(1, 1, to: 2, type: type)
            try score(1, 2, type: type, achievement: 100, dx: 2)
        }
        try score(2, 1, to: 2)
        try score(2, 2, dx: 3)
        try score(3, 1, to: 2, dx: 4)
        try score(3, 2, dx: 3)
        let comparison = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 2))
        XCTAssertEqual(comparison.changes.map(\.kind), [.achievement, .achievement, .dx, .correction])
        XCTAssertEqual(comparison.defaultChanges.map(\.type), ["DX", "SD", "SD"])
        XCTAssertEqual(comparison.defaultChanges.map(\.kind), [.achievement, .achievement, .correction])
        XCTAssertTrue(comparison.hasDXChanges)
        XCTAssertEqual(try history(2).map(\.value.dxScore), [3, 1])
    }

    func testCompleteObservationDatesUnchangedMigrationWithoutInventingGains() throws {
        let link = ArchiveLink(id: "binding", version: 2, accountProof: nil, friendProof: nil)
        try batch(1, .quick)
        try batch(2)
        try batch(3, .quick)
        try score(1, 0, to: 3)
        try score(1, 3, achievement: 100)
        try score(2, 0, to: 2)
        try score(2, 2, ds: 13) // Only the catalog changed.
        try score(100_001, 0, level: 11, type: "utage")
        try score(100_001, 0, level: 10, type: "utage")
        try db.run("INSERT INTO scopes VALUES('keys',?)", [#"["1:3","2:3","100001:1"]"#])
        try db.run("INSERT INTO observations VALUES(2,0,'cn.full','binding',2,900,'complete',1,'keys')")
        for (song, level) in [(1, 3), (2, 3), (100_001, 1)] {
            try db.run("""
                INSERT INTO chart_versions(source,binding,version,chart_key,seq,song_id,level_index,achievements,dx_score,play_count,fields)
                VALUES('cn.full','binding',2,?,2,?,?,'99',1,5,'{}')
                """, ["\(song):\(level)", song, level])
        }
        func points(_ song: Int, _ level: Int, _ through: Int64? = nil) throws -> [ArchiveChartPoint] {
            try ArchiveTimelineReader.history(db, songId: song, levelIndex: level, through: through, link: link)
        }
        XCTAssertTrue(try points(1, 3, 1).isEmpty)
        XCTAssertEqual(try points(1, 3).map(\.seq), [3, 2])
        XCTAssertEqual(try points(1, 3, 2).first?.observedAtMs, 998)
        XCTAssertEqual(try points(2, 3).map(\.seq), [2])
        XCTAssertEqual(try points(100_001, 11).map(\.seq), [2])
        XCTAssertTrue(try points(100_001, 10).isEmpty)
        XCTAssertEqual(try ArchiveTimelineReader.compare(db, through: 2)?.changes, [])
        try db.run("UPDATE observations SET coverage='partial'")
        XCTAssertTrue(try points(1, 3, 2).isEmpty)
        try db.run("UPDATE observations SET coverage='complete',version=3")
        try db.run("UPDATE chart_versions SET version=3")
        XCTAssertTrue(try points(2, 3).isEmpty)
    }

    func testLargeBatchRanksRoundedGainsWithoutTruncation() throws {
        try batch(1)
        try batch(2)
        for song in (1...61).reversed() {
            try score(song, 1, to: 2, achievement: song == 1 ? 99.123351 : 99.000049)
            try score(song, 2, achievement: song == 1 ? 99.123549 : (song == 61 ? 100 : 99.000051))
        }
        let changes = try XCTUnwrap(ArchiveTimelineReader.compare(db, through: 2)?.changes)
        XCTAssertEqual(changes.map(\.songId), [61] + Array(1...60))
    }
}
