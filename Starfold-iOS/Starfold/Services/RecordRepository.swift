import Foundation

/// Authoritative score and history storage. Use the same serial path for cold start, sync,
/// writeback and account changes. Database and backup failures cannot look like a new player.
final class RecordRepository: @unchecked Sendable {
    enum Failure: LocalizedError {
        case emptyResponse, corrupt, unreadable, foreignHistory, invalidBatch, bindingMismatch

        var errorDescription: String? {
            switch self {
            case .emptyResponse: return "服务器返回空成绩，已保留本地成绩，请稍后重试"
            case .corrupt: return "旧成绩损坏，原文件已保留，请通过完整同步恢复"
            case .unreadable: return "本地成绩库不可用，已停止覆盖，请检查存储空间、应用版本或解锁设备后重试"
            case .foreignHistory: return "旧历史与当前档案不匹配，已暂停迁移并保留原文件"
            case .bindingMismatch: return "档案绑定与本地成绩库不一致，已暂停访问，请检查账号"
            case .invalidBatch: return "同步数据不完整或重复，已保留原有成绩"
            }
        }
    }

    private static let lock = NSLock()
    private let storage: ArchiveMigration

    init(directoryURL: URL) {
        storage = ArchiveMigration(directory: directoryURL)
    }

    private func serialized<T>(_ body: () throws -> T) throws -> T {
        do { return try Self.lock.withLock(body) }
        catch let failure as Failure { throw failure }
        catch is CancellationError { throw CancellationError() }
        catch { throw Failure.unreadable }
    }

    static func encoded<T: Encodable>(_ value: T) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return String(decoding: try encoder.encode(value), as: UTF8.self)
    }

    static func insertScore(_ record: ProberRecord, seq: Int64, db: ArchiveDatabase) throws {
        try db.run(ArchiveSQL.insertScore, [record.id, seq, record.songId, record.levelIndex, record.type,
            record.achievements, record.dxScore, record.fc, record.fs, record.rate, record.ds, record.level, record.ra, record.title])
    }

    /// Legacy display scores have sequence zero. They never become a source observation.
    static func readScores(_ db: ArchiveDatabase, seq: Int64? = nil, count: Int? = nil) throws -> [ProberRecord] {
        let rows: [[String?]]
        let expected: Int
        if let seq, let count {
            rows = try db.rows(ArchiveSQL.selectScores + " WHERE first_seq<=? AND (end_seq IS NULL OR end_seq>?)",
                               [seq, seq])
            expected = count
        } else {
            rows = try db.rows(ArchiveSQL.selectScores + " WHERE end_seq IS NULL")
            guard let size = Int(try db.scalar("SELECT current_count FROM archive") ?? "") else { throw Failure.unreadable }
            expected = size
        }
        guard rows.count == expected else { throw Failure.unreadable }
        var keys = Set<String>()
        let records = try rows.map { row -> ProberRecord in
            guard let songId = row[1].flatMap(Int.init), let index = row[2].flatMap(Int.init), let type = row[3],
                  let achievement = row[4].flatMap(Double.init), achievement.isFinite, let dx = row[5].flatMap(Int.init),
                  let fc = row[6], let fs = row[7], let rate = row[8], let ds = row[9].flatMap(Double.init), ds.isFinite,
                  let level = row[10], let ra = row[11].flatMap(Int.init), let title = row[12] else { throw Failure.unreadable }
            let record = ProberRecord(achievements: achievement, ds: ds, fc: fc, fs: fs, level: level, levelIndex: index,
                                      ra: ra, rate: rate, songId: songId, title: title, type: type, dxScore: dx)
            guard record.id == row[0], keys.insert(record.id).inserted else { throw Failure.unreadable }
            return record
        }
        return records.sorted { ($0.songId, $0.levelIndex, $0.type) < ($1.songId, $1.levelIndex, $1.type) }
    }

    /// An older keychain snapshot must never claim data written under a newer or different
    /// binding. Unbinding or renewing the same account advances its version and retains history.
    private func validate(_ db: ArchiveDatabase, identity: PlayerIdentity, observations: [ArchiveObservation] = []) throws {
        func link(_ source: String) throws -> ArchiveLink {
            switch source {
            case "lxns": return identity.archiveLink(for: .lxns)
            case "divingFish": return identity.archiveLink(for: .divingFish)
            case "cn.full", "cn.quick", "cn.profile", "cn.preview", "cn.rival", "backend.full", "backend.quick":
                return identity.archiveLink(for: .selfHosted)
            default: throw Failure.bindingMismatch
            }
        }
        for row in try db.rows("SELECT source,binding,MAX(version) FROM observations GROUP BY source,binding") {
            let expected = try link(row[0] ?? "")
            guard let version = Int64(row[2] ?? ""), version >= 0, version <= expected.version,
                  row[1]?.lowercased() == expected.id.lowercased() else { throw Failure.bindingMismatch }
        }
        for item in observations {
            let expected = try link(item.source)
            guard expected.id.lowercased() == item.bindingId.lowercased(),
                  expected.version == item.bindingVersion else { throw Failure.bindingMismatch }
        }
    }

    func load(_ identity: PlayerIdentity) throws -> [ProberRecord] {
        try serialized {
            guard let db = try storage.open(identity.id) else { return [] }
            try validate(db, identity: identity)
            return try Self.readScores(db)
        }
    }

    struct Snapshot: Sendable {
        let records: [ProberRecord]
        let mode: SyncMode?
    }

    /// Read the score batch under the same lock as its rows. Pending ratings count,
    /// but imported history summaries never owned the display scores.
    func loadSnapshot(_ identity: PlayerIdentity) throws -> Snapshot {
        try serialized {
            guard let db = try storage.open(identity.id) else { return Snapshot(records: [], mode: nil) }
            try validate(db, identity: identity)
            let records = try Self.readScores(db)
            guard let row = try db.rows("""
                SELECT mode,record_count FROM batches WHERE catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 1
                """).first else { return Snapshot(records: records, mode: nil) }
            guard let mode = row[0].flatMap(SyncMode.init(rawValue:)), row[1].flatMap(Int.init) == records.count
            else { throw Failure.unreadable }
            return Snapshot(records: records, mode: mode)
        }
    }

    func loadHistory(for identity: PlayerIdentity) throws -> [SyncHistoryEntry] {
        try serialized {
            guard let db = try storage.open(identity.id) else { return [] }
            try validate(db, identity: identity)
            return try SyncHistoryStore.read(db, owner: identity.id.lowercased())
        }
    }

    /// A display request must never trigger migration, cleanup or writes to this archive.
    private func readArchive<Value>(_ identity: PlayerIdentity, empty: Value,
                                    _ body: (ArchiveDatabase) throws -> Value) throws -> Value {
        try serialized {
            try Task.checkCancellation()
            guard let db = try storage.openPublished(identity.id) else { return empty }
            try validate(db, identity: identity)
            return try body(db)
        }
    }

    func loadPlayerArchive(_ identity: PlayerIdentity) throws -> PlayerArchiveSnapshot {
        try readArchive(identity, empty: .empty) { try PlayerArchiveReader.read($0, identity: identity) }
    }

    func loadArchiveReview(_ identity: PlayerIdentity, seq: Int64) throws -> ArchiveReview {
        let empty = ArchiveReview(seq: seq, comparison: nil, playsAtMs: nil, preview: [])
        return try readArchive(identity, empty: empty) {
            try PlayerArchiveReader.review($0, identity: identity, seq: seq)
        }
    }

    func loadArchivePlays(_ identity: PlayerIdentity, through seq: Int64? = nil) throws -> ArchivePlayTable? {
        try readArchive(identity, empty: nil) { db in
            guard identity.selfHosted != nil else { return nil }
            return try ArchivePlaysReader.read(db, link: identity.archiveLink(for: .selfHosted), through: seq)
        }
    }

    func loadArchiveChart(_ identity: PlayerIdentity, songId: Int, levelIndex: Int,
                          through seq: Int64? = nil, type: String? = nil) throws -> ArchiveChartHistory {
        try readArchive(identity, empty: ArchiveChartHistory(points: [], count: nil)) {
            try PlayerArchiveReader.chart($0, identity: identity, songId: songId, levelIndex: levelIndex, through: seq, type: type)
        }
    }

    func prepare(_ identity: PlayerIdentity, songs: [Int: SongData]) throws {
        try serialized {
            guard let db = try storage.open(identity.id), !songs.isEmpty else { return }
            try validate(db, identity: identity)
            let pending = try db.rows("SELECT seq,record_count FROM batches WHERE cn IS NULL ORDER BY seq")
            guard !pending.isEmpty else { return }
            let revision = SyncHistoryStore.revision(songs)
            for row in pending {
                guard let seq = Int64(row[0] ?? ""), let count = Int(row[1] ?? "") else { throw Failure.unreadable }
                let records = try Self.readScores(db, seq: seq, count: count)
                try db.transaction(owner: identity.id) { db in
                    try SyncHistoryStore.complete(db, seq: seq, records: records, songs: songs, revision: revision)
                }
            }
        }
    }

    /// Return the committed projection, including when an already committed operation is retried.
    @discardableResult
    func save(_ records: [ProberRecord], for identity: PlayerIdentity, ticket: SyncGenerations.Ticket, mode: SyncMode,
              time: Int64, observations: [ArchiveObservation], songs: [Int: SongData],
              hasMemoryRecords: Bool = false) throws -> [ProberRecord] {
        let owner = identity.id.lowercased()
        return try serialized {
            try ticket.check(owner)
            guard !observations.isEmpty, observations.contains(where: { $0.coverage != "failed" }) else {
                throw Failure.invalidBatch
            }
            guard let db = try storage.open(owner, create: true, recover: mode == .full && !records.isEmpty) else {
                throw Failure.unreadable
            }
            try validate(db, identity: identity, observations: observations)
            let recovering = try db.scalar("SELECT current_count FROM archive") == "-1"
            let previous = recovering ? [] : try Self.readScores(db)
            if try db.scalar("SELECT 1 FROM batches WHERE id=?", [ticket.batchId]) != nil { return previous }
            if records.isEmpty && (hasMemoryRecords || !previous.isEmpty) { throw Failure.emptyResponse }
            let revision = songs.isEmpty ? nil : SyncHistoryStore.revision(songs)
            try db.transaction(ticket: ticket, owner: owner) { db in
                let seq = try SyncHistoryStore.insert(db, batch: ticket.batchId, mode: mode, time: time, records: records)
                try capture(observations, db: db, seq: seq)
                var old = Dictionary(uniqueKeysWithValues: previous.map { ($0.id, $0) })
                var keys = Set<String>()
                for record in records {
                    guard keys.insert(record.id).inserted else { throw Failure.invalidBatch }
                    if let prior = old.removeValue(forKey: record.id) {
                        var persisted = record
                        persisted.apBonusEnabled = false // A live catalog flag, not a stored score change.
                        if prior == persisted { continue }
                        try db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND end_seq IS NULL", [seq, record.id])
                    }
                    try Self.insertScore(record, seq: seq, db: db)
                }
                for key in old.keys {
                    try db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND end_seq IS NULL", [seq, key])
                }
                try db.run("UPDATE archive SET current_count=?", [records.count])
                if let revision {
                    try SyncHistoryStore.complete(db, seq: seq, records: records, songs: songs, revision: revision)
                }
            }
            if recovering { storage.cleanup(db, owner: owner) }
            // Index creation is a separate SQLite transaction. A full disk may prevent
            // this optimization, but must never roll back or mask the score commit.
            try? db.run(ArchiveSQL.indexScoreEnds)
            return records
        }
    }

    /// A scope preserves each observation's order and membership even if no value changed.
    /// Never synthesize missing play counts, badges or profile fields from the display projection.
    private func capture(_ observations: [ArchiveObservation], db: ArchiveDatabase, seq: Int64) throws {
        for (index, item) in observations.enumerated() {
            let keys = item.charts.map(\.key)
            guard ["complete", "partial", "failed"].contains(item.coverage), item.parserVersion > 0,
                  UUID(uuidString: item.bindingId) != nil, item.bindingVersion >= 0, Set(keys).count == keys.count,
                  item.coverage != "failed" || (keys.isEmpty && item.fields.isEmpty) else { throw Failure.invalidBatch }
            let order = try Self.encoded(keys)
            let digest = order.sha256Hex
            try db.run("INSERT OR IGNORE INTO scopes VALUES(?,?)", [digest, order])
            let link: [ArchiveValue] = [item.source, item.bindingId, item.bindingVersion]
            try db.run("INSERT INTO observations VALUES(?,?,?,?,?,?,?,?,?)",
                       [seq, index] + link + [item.observedAt, item.coverage, item.parserVersion, digest])
            if item.coverage == "failed" { continue }
            try captureProfile(item.fields, db: db, link: link, seq: seq)
            for chart in item.charts {
                let values: [ArchiveValue] = [chart.key, seq, chart.songId, chart.levelIndex, chart.type, chart.achievements,
                                      chart.dxScore, chart.playCount, chart.rate, chart.fc, chart.fs,
                                      try Self.encoded(chart.fields)]
                try db.run(ArchiveSQL.insertChart, link + values)
            }
        }
    }

    /// Only changed sets get rows. Missing keys have no row. Empty lists have a length
    /// row, and each returned slot (including explicit null) is independently queryable.
    private func captureProfile(_ fields: [String: String], db: ArchiveDatabase, link: [ArchiveValue], seq: Int64) throws {
        try db.run(ArchiveSQL.insertProfile, link + [seq, try Self.encoded(fields).sha256Hex])
        guard try db.scalar("SELECT changes()") == "1", !fields.isEmpty else { return }
        guard let profile = Int64(try db.scalar("SELECT last_insert_rowid()") ?? "") else { throw Failure.unreadable }
        func write(_ name: String, _ kind: String, _ value: ArchiveValue) throws {
            try db.run("INSERT INTO profile_fields VALUES(?,?,?,?)", [profile, name, kind, value])
        }
        let decoder = JSONDecoder()
        for (name, raw) in fields {
            switch raw {
            case "null": try write(name, "null", nil)
            case "true", "false": try write(name, "bool", raw == "true" ? 1 : 0)
            default:
                if let number = Int64(raw) { try write(name, "int", number) }
                else if let number = Double(raw), number.isFinite { try write(name, "real", number) }
                else if raw.hasPrefix("[") {
                    let slots = try decoder.decode([Int64?].self, from: Data(raw.utf8))
                    try write(name, "ints", slots.count)
                    for (index, value) in slots.enumerated() {
                        try write("\(name)[\(index)]", value == nil ? "null" : "int", value)
                    }
                } else {
                    try write(name, "text", decoder.decode(String.self, from: Data(raw.utf8)))
                }
            }
        }
    }

    func planDeletion(_ identityId: String) throws { try serialized { try storage.planDeletion(identityId) } }
    func delete(_ identityId: String) throws { try serialized { try storage.delete(identityId) } }

    func recoverDeletions(identities: [PlayerIdentity], deleteSecrets: (String) -> Bool) throws {
        try serialized {
            var complete = try storage.recoverDeletions(activeIds: Set(identities.map(\.id)), deleteSecrets: deleteSecrets)
            let accounts = Dictionary(grouping: identities) { $0.divingFish?.username ?? "" }
            for (name, players) in accounts where !name.isEmpty && players.count == 1 {
                do { try storage.linkLegacyAccount(name, to: players[0].id, requireCopy: true) }
                catch { complete = false }
            }
            guard complete else { throw Failure.unreadable }
        }
    }

    func reset(clearCredentials: () -> Bool) throws {
        try serialized { try storage.reset(clearCredentials: clearCredentials) }
    }
}

// A field is a whitelisted path and its typed JSON value. A missing path is
// not an explicit null. Array indices are part of the path.
struct ArchiveObservation: Sendable, Equatable {
    let source: String
    let bindingId: String
    let bindingVersion: Int64
    let coverage: String
    var observedAt: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    var parserVersion: Int = 1
    var charts: [ArchiveChart] = []
    var fields: [String: String] = [:]
}

struct ArchiveChart: Sendable, Equatable {
    let key: String
    let songId: Int
    let levelIndex: Int
    var type: String?
    var achievements: String?
    var dxScore: Int?
    var playCount: Int?
    var rate: String?
    var fc: String?
    var fs: String?
    var fields: [String: String] = [:]
}
