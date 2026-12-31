import Foundation
import GRDB

typealias ArchiveValue = (any DatabaseValueConvertible)?

/// GRDB owns connections, argument binding, statement caching and row lifetimes.
/// The only application-specific transaction rule is the generation check at commit.
struct ArchiveDatabase {
    private let queue: DatabaseQueue
    private let transactionDB: Database?

    init(_ url: URL, create: Bool, readOnly: Bool = false) throws {
        guard create || FileManager.default.fileExists(atPath: url.path) else {
            throw RecordRepository.Failure.unreadable
        }
        var config = Configuration()
        config.readonly = readOnly
        config.busyMode = .timeout(2.5)
        config.foreignKeysEnabled = true
        if !readOnly {
            config.prepareDatabase { db in try db.execute(sql: "PRAGMA synchronous=FULL") }
        }
        queue = try DatabaseQueue(path: url.path, configuration: config)
        transactionDB = nil
    }

    private init(_ queue: DatabaseQueue, _ db: Database) {
        self.queue = queue
        self.transactionDB = db
    }

    private func access<T>(_ body: (Database) throws -> T) rethrows -> T {
        if let transactionDB { return try body(transactionDB) }
        return try queue.writeWithoutTransaction(body)
    }

    func run(_ sql: String, _ args: [ArchiveValue] = []) throws {
        try access { try $0.cachedStatement(sql: sql).execute(arguments: StatementArguments(args)) }
    }

    func rows(_ sql: String, _ args: [ArchiveValue] = []) throws -> [[String?]] {
        try access { db in
            let rows = try Row.fetchAll(db, sql: sql, arguments: StatementArguments(args))
            return try rows.map { row in
                try row.map { _, value in
                    switch value.storage {
                    case .null: return nil
                    case .int64(let n): return String(n)
                    case .double(let n): return String(n)
                    case .string(let s): return s
                    case .blob: throw RecordRepository.Failure.unreadable
                    }
                }
            }
        }
    }

    func scalar(_ sql: String, _ args: [ArchiveValue] = []) throws -> String? {
        try rows(sql, args).first?[0]
    }

    func transaction(ticket: SyncGenerations.Ticket? = nil, owner: String,
                     _ body: (ArchiveDatabase) throws -> Void) throws {
        try queue.writeWithoutTransaction { db in
            let session = ArchiveDatabase(queue, db)
            guard let ticket else {
                try db.inTransaction(.immediate) { try body(session); return .commit }
                return
            }
            // Mutations must be able to cancel a long batch until its commit starts.
            try db.beginTransaction(.immediate)
            do {
                try body(session)
                try ticket.commit(for: owner) { try db.commit() }
            } catch {
                try? db.rollback()
                throw error
            }
        }
    }
}

enum ArchiveSQL {
    // Existing v1 archives acquire this optional index only after a successful score commit.
    static let indexScoreEnds = "CREATE INDEX IF NOT EXISTS score_end_sequence ON display_scores(end_seq)"

    static let schema = [
        "CREATE TABLE archive(owner TEXT PRIMARY KEY, generation TEXT NOT NULL, current_count INTEGER NOT NULL, cleanup_pending INTEGER NOT NULL)",
        "CREATE TABLE legacy_files(name TEXT PRIMARY KEY, valid INTEGER NOT NULL, damaged INTEGER NOT NULL, baselines INTEGER NOT NULL)",
        "CREATE TABLE legacy_variants(name TEXT NOT NULL, position INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(name,position))",
        "CREATE TABLE batches(seq INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, observed_ms INTEGER NOT NULL, mode TEXT NOT NULL, record_count INTEGER NOT NULL, played_songs INTEGER NOT NULL, baseline INTEGER NOT NULL, cn INTEGER, b35 INTEGER, b15 INTEGER, catalog TEXT, rules TEXT)",
        "CREATE INDEX pending_rating ON batches(seq) WHERE cn IS NULL",
        "CREATE TABLE display_scores(chart_key TEXT NOT NULL, first_seq INTEGER NOT NULL, end_seq INTEGER, song_id INTEGER NOT NULL, level_index INTEGER NOT NULL, type TEXT NOT NULL, achievements REAL NOT NULL, dx_score INTEGER NOT NULL, fc TEXT NOT NULL, fs TEXT NOT NULL, rate TEXT NOT NULL, ds REAL NOT NULL, level TEXT NOT NULL, ra INTEGER NOT NULL, title TEXT NOT NULL, PRIMARY KEY(chart_key,first_seq))",
        "CREATE UNIQUE INDEX current_scores ON display_scores(chart_key) WHERE end_seq IS NULL",
        "CREATE TABLE scopes(digest TEXT PRIMARY KEY, ordered_keys TEXT NOT NULL)",
        "CREATE TABLE observations(seq INTEGER REFERENCES batches, ordinal INTEGER NOT NULL, source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, observed_ms INTEGER NOT NULL, coverage TEXT NOT NULL, parser INTEGER NOT NULL, scope TEXT REFERENCES scopes, PRIMARY KEY(seq,ordinal), UNIQUE(seq,source,binding,version))",
        "CREATE TABLE chart_versions(source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, chart_key TEXT NOT NULL, seq INTEGER REFERENCES batches, song_id INTEGER NOT NULL, level_index INTEGER NOT NULL, type TEXT, achievements TEXT, dx_score INTEGER, play_count INTEGER, rate TEXT, fc TEXT, fs TEXT, fields TEXT NOT NULL, PRIMARY KEY(source,binding,version,chart_key,seq))",
        "CREATE TABLE profile_versions(id INTEGER PRIMARY KEY, source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, seq INTEGER NOT NULL REFERENCES batches, digest TEXT NOT NULL, UNIQUE(source,binding,version,seq))",
        "CREATE TABLE profile_fields(profile INTEGER NOT NULL REFERENCES profile_versions, name TEXT NOT NULL, kind TEXT NOT NULL, value, PRIMARY KEY(profile,name))",
        "CREATE INDEX field_history ON profile_fields(name,profile)",
        "PRAGMA user_version=1"
    ]

    static let selectScores = "SELECT chart_key,song_id,level_index,type,achievements,dx_score,fc,fs,rate,ds,level,ra,title FROM display_scores"
    static let insertScore = "INSERT INTO display_scores(chart_key,first_seq,song_id,level_index,type,achievements,dx_score,fc,fs,rate,ds,level,ra,title) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)"

    static let insertChart = """
    INSERT INTO chart_versions SELECT ?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15
    WHERE NOT EXISTS (
        SELECT 1 FROM (SELECT * FROM chart_versions
            WHERE source=?1 AND binding=?2 AND version=?3 AND chart_key=?4 ORDER BY seq DESC LIMIT 1)
        WHERE song_id=?6 AND level_index=?7 AND type IS ?8 AND achievements IS ?9 AND dx_score IS ?10
          AND play_count IS ?11 AND rate IS ?12 AND fc IS ?13 AND fs IS ?14 AND fields=?15
    )
    """

    static let insertProfile = """
    INSERT INTO profile_versions(source,binding,version,seq,digest) SELECT ?1,?2,?3,?4,?5
    WHERE (SELECT digest FROM profile_versions WHERE source=?1 AND binding=?2 AND version=?3 ORDER BY seq DESC LIMIT 1) IS NOT ?5
    """
}
