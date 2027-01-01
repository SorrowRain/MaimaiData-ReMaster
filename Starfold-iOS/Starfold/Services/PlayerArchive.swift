import Foundation

struct PlayerArchiveSnapshot: Sendable, Equatable {
    let batches: [ArchiveBatch]
    let currentCharts: Int
    let currentSongs: Int
    let profile: ArchiveGameProfile?

    static let empty = Self(batches: [], currentCharts: 0, currentSongs: 0, profile: nil)
}

struct ArchiveReview: Sendable, Equatable {
    let seq: Int64
    let comparison: ArchiveComparison?
    let playsAtMs: Int64?
    let preview: [ArchivePlayEntry]
    let earlierChange: Int64?
}

struct ArchiveChartHistory: Sendable, Equatable {
    let points: [ArchiveChartPoint]
    let count: ArchivePlayCount?
}

struct ArchiveGameProfile: Sendable, Equatable {
    let source: String
    let observedAtMs: Int64
    let playCount: Int64?
    let highestRating: Int?
    let firstPlayDate: String?
    let lastPlayDate: String?
    let lastDataVersion: String?
    let iconId: Int?
    let nameplateId: Int?
    let frameId: Int?
    let partnerId: Int?
    let trophyId: Int?
}

struct ArchivePlayTable: Sendable, Equatable {
    let observedAtMs: Int64
    let entries: [ArchivePlayEntry]
    var previousAtMs: Int64?
    var increases: [ArchivePlayEntry] = []
}

struct ArchivePlayEntry: Sendable, Equatable {
    let songId: Int
    let levelIndex: Int
    let playCount: Int64
    let title: String
    var previousCount: Int64?

    var increase: Int64? { previousCount.map { playCount - $0 } }
}

/// Called under RecordRepository's lock after the normal ownership and binding checks.
enum PlayerArchiveReader {
    private typealias Failure = RecordRepository.Failure

    static func read(_ db: ArchiveDatabase, identity: PlayerIdentity) throws -> PlayerArchiveSnapshot {
        let counts = try db.rows("""
            SELECT COUNT(*), COUNT(DISTINCT song_id), COALESCE(SUM(copies),0), (SELECT current_count FROM archive)
            FROM (
                SELECT song_id,level_index,COUNT(*) AS copies FROM display_scores
                WHERE end_seq IS NULL GROUP BY song_id,level_index
            )
            """)
        guard let row = counts.first, let charts = row[0].flatMap(Int.init),
              let songs = row[1].flatMap(Int.init), row[2] == row[3] else { throw Failure.unreadable }

        let profile: ArchiveGameProfile?
        if identity.selfHosted != nil {
            profile = try self.profile(db, link: identity.archiveLink(for: .selfHosted))
        } else {
            profile = nil
        }
        return try PlayerArchiveSnapshot(
            batches: ArchiveTimelineReader.batches(db, owner: identity.id.lowercased()),
            currentCharts: charts, currentSongs: songs, profile: profile
        )
    }

    static func review(_ db: ArchiveDatabase, identity: PlayerIdentity, seq: Int64,
                       earlier: [Int64]) throws -> ArchiveReview {
        let comparison = try ArchiveTimelineReader.compare(db, through: seq)
        let link = identity.selfHosted == nil ? nil : identity.archiveLink(for: .selfHosted)
        let time = try link.flatMap { try ArchivePlaysReader.stamp(db, link: $0, through: seq) }
        var preview: [ArchivePlayEntry] = []
        if comparison == nil, time != nil, let link {
            let table = try ArchivePlaysReader.read(db, link: link, through: seq)
            preview = Array((table?.entries ?? []).prefix(3))
        }
        var previous: Int64?
        if comparison?.changes.isEmpty == true {
            for candidate in earlier where candidate < seq {
                try Task.checkCancellation()
                if try ArchiveTimelineReader.compare(db, through: candidate)?.changes.isEmpty == false {
                    previous = candidate
                    break
                }
            }
        }
        return ArchiveReview(seq: seq, comparison: comparison, playsAtMs: time,
                             preview: preview, earlierChange: previous)
    }

    static func chart(_ db: ArchiveDatabase, identity: PlayerIdentity, songId: Int,
                      levelIndex: Int, through seq: Int64?, type: String?) throws -> ArchiveChartHistory {
        let link = identity.selfHosted == nil ? nil : identity.archiveLink(for: .selfHosted)
        let points = try ArchiveTimelineReader.history(db, songId: songId, levelIndex: levelIndex,
                                                       through: seq, type: type, link: link)
        let count = try link.flatMap {
            try ArchivePlaysReader.count(db, link: $0, songId: songId, levelIndex: levelIndex, through: seq, type: type)
        }
        return ArchiveChartHistory(points: points, count: count)
    }

    // An unchanged observation has no new profile row. Resolve its entire field set
    // at that sequence, keeping the observation's own timestamp even for an empty set.
    private static func profile(_ db: ArchiveDatabase, link: ArchiveLink) throws -> ArchiveGameProfile? {
        guard let row = try db.rows("""
            SELECT o.source, o.observed_ms, (
                SELECT p.id FROM profile_versions p
                WHERE p.source=o.source AND p.binding=o.binding AND p.version=o.version AND p.seq<=o.seq
                ORDER BY p.seq DESC LIMIT 1
            )
            FROM observations o
            WHERE o.source IN ('cn.profile','backend.full','backend.quick')
              AND o.binding=? COLLATE NOCASE AND o.version=? AND o.coverage IN ('complete','partial')
            ORDER BY o.seq DESC, o.ordinal DESC LIMIT 1
            """, [link.id, link.version]).first else { return nil }
        guard let source = row[0], let time = row[1].flatMap(Int64.init), let id = row[2].flatMap(Int64.init)
        else { throw Failure.unreadable }
        let fields = try db.rows("""
            SELECT name,kind,value FROM profile_fields
            WHERE profile=? AND name IN ('playCount','highestRating','firstPlayDate','lastPlayDate',
                'lastDataVersion','iconId','plateId','nameplateId','frameId','partnerId','titleId','trophyId')
            """, [id])
        var numbers = [String: Int64]()
        var strings = [String: String]()
        for field in fields {
            guard let name = field[0], let value = field[2] else { continue }
            if field[1] == "int" { numbers[name] = Int64(value) }
            if field[1] == "text", !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                strings[name] = value
            }
        }
        func integer(_ name: String) -> Int? { numbers[name].flatMap { Int32(exactly: $0).map(Int.init) } }
        func decoration(_ direct: String, _ backend: String) -> Int? {
            source == "cn.profile" ? (integer(direct) ?? integer(backend)) : (integer(backend) ?? integer(direct))
        }
        return ArchiveGameProfile(
            source: source, observedAtMs: time, playCount: numbers["playCount"], highestRating: integer("highestRating"),
            firstPlayDate: strings["firstPlayDate"], lastPlayDate: strings["lastPlayDate"],
            lastDataVersion: strings["lastDataVersion"], iconId: integer("iconId"), nameplateId: decoration("plateId", "nameplateId"),
            frameId: integer("frameId"), partnerId: integer("partnerId"), trophyId: decoration("titleId", "trophyId")
        )
    }
}
