import Foundation

struct PlayerArchiveSnapshot: Sendable, Equatable {
    let history: [SyncHistoryEntry]
    let currentCharts: Int
    let currentSongs: Int
    let profile: ArchiveGameProfile?
    let plays: ArchivePlayTable?
    let comparedAtMs: Int64?
    let changes: [ArchiveScoreDelta]

    static let empty = Self(history: [], currentCharts: 0, currentSongs: 0, profile: nil,
                            plays: nil, comparedAtMs: nil, changes: [])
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
}

struct ArchivePlayEntry: Sendable, Equatable {
    let songId: Int
    let levelIndex: Int
    let playCount: Int64
    let title: String
}

struct ArchiveScoreDelta: Sendable, Equatable {
    let songId: Int
    let levelIndex: Int
    let title: String
    let before: Double
    let after: Double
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

        let link = identity.selfHosted == nil ? nil : identity.archiveLink(for: .selfHosted)
        let comparison = try compare(db)
        return try PlayerArchiveSnapshot(
            history: SyncHistoryStore.read(db, owner: identity.id.lowercased(), validRatingsOnly: true),
            currentCharts: charts, currentSongs: songs,
            profile: link.flatMap { try profile(db, link: $0) },
            plays: link.flatMap { try plays(db, link: $0) },
            comparedAtMs: comparison.time, changes: comparison.changes
        )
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

    private static func plays(_ db: ArchiveDatabase, link: ArchiveLink) throws -> ArchivePlayTable? {
        guard let row = try db.rows("""
            SELECT o.seq, o.observed_ms, o.binding, s.ordered_keys
            FROM observations o LEFT JOIN scopes s ON s.digest=o.scope
            WHERE o.source='cn.full' AND o.binding=? COLLATE NOCASE AND o.version=? AND o.coverage='complete'
            ORDER BY o.seq DESC LIMIT 1
            """, [link.id, link.version]).first else { return nil }
        guard let seq = row[0].flatMap(Int64.init), let time = row[1].flatMap(Int64.init),
              let binding = row[2], let raw = row[3] else { throw Failure.unreadable }
        let keys = try JSONDecoder().decode([String].self, from: Data(raw.utf8))
        var top: [(chart: PlayChart, count: Int64)] = []

        // A chart below the 50th best distinct song cannot reach the top 50,
        // even if several raw difficulties collapse onto one canonical chart.
        // Older SQLite builds without json_each can bind up to 500 keys per query.
        let useJSON = keys.count > 500 && (try? db.scalar("SELECT value FROM json_each('[1]')")) == "1"
        let chunkSize = useJSON ? keys.count : 500
        for start in stride(from: 0, to: keys.count, by: chunkSize) {
            let chunk = keys[start..<min(start + chunkSize, keys.count)]
            let scope = useJSON ? "SELECT value FROM json_each(?)"
                : "VALUES " + Array(repeating: "(?)", count: chunk.count).joined(separator: ",")
            var args: [ArchiveValue] = useJSON ? [raw] : chunk.map { $0 }
            args += [binding, link.version, seq]
            let rows = try db.rows("""
                WITH scope(chart_key) AS (\(scope)), eligible AS (
                    SELECT c.song_id,c.level_index,c.play_count
                    FROM scope s JOIN chart_versions c ON c.rowid=(
                        SELECT v.rowid FROM chart_versions v
                        WHERE v.source='cn.full' AND v.binding=? AND v.version=? AND v.chart_key=s.chart_key AND v.seq<=?
                        ORDER BY v.seq DESC LIMIT 1
                    )
                    WHERE c.play_count>0
                ), cutoff AS (
                    SELECT song_id, MAX(play_count) AS peak FROM eligible
                    GROUP BY song_id ORDER BY peak DESC, song_id LIMIT 1 OFFSET 49
                )
                SELECT e.song_id,e.level_index,e.play_count FROM eligible e LEFT JOIN cutoff b ON 1
                WHERE b.song_id IS NULL OR e.play_count>b.peak OR (e.play_count=b.peak AND e.song_id<=b.song_id)
                """, args)
            var counts = [PlayChart: Int64]()
            for item in top { counts[item.chart] = item.count }
            for result in rows {
                guard let song = result[0].flatMap(Int.init), let rawLevel = result[1].flatMap(Int.init),
                      let count = result[2].flatMap(Int64.init) else { throw Failure.unreadable }
                let chart = PlayChart(song: song, level: CNDirectSyncEngine.canonicalizeLevelIndex(song, rawLevel))
                counts[chart] = max(counts[chart] ?? 0, count)
            }
            top = counts.sorted {
                if $0.value != $1.value { return $0.value > $1.value }
                return ($0.key.song, $0.key.level) < ($1.key.song, $1.key.level)
            }.prefix(50).map { ($0.key, $0.value) }
        }

        guard !top.isEmpty else { return ArchivePlayTable(observedAtMs: time, entries: []) }
        let songs = Array(repeating: "?", count: top.count).joined(separator: ",")
        let rows = try db.rows("""
            SELECT song_id,level_index,MIN(NULLIF(title,'')) FROM display_scores
            WHERE end_seq IS NULL AND song_id IN (\(songs))
            GROUP BY song_id,level_index
            """, top.map { $0.chart.song })
        var titles = [PlayChart: String]()
        for result in rows {
            guard let song = result[0].flatMap(Int.init), let level = result[1].flatMap(Int.init)
            else { throw Failure.unreadable }
            titles[PlayChart(song: song, level: level)] = result[2]
        }
        let entries = top.map { chart, count in
            ArchivePlayEntry(songId: chart.song, levelIndex: chart.level, playCount: count,
                             title: title(titles[chart], song: chart.song))
        }
        return ArchivePlayTable(observedAtMs: time, entries: entries)
    }

    private struct PlayChart: Hashable {
        let song: Int
        let level: Int
    }

    private static func title(_ text: String?, song: Int) -> String {
        guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return "ID \(song)" }
        return text
    }

    // Match the sync merge key (song + difficulty). A source can spell "SD" as
    // "sd", or supply more than one spelling. Keep the best score in each batch.
    private static func compare(_ db: ArchiveDatabase) throws -> (time: Int64?, changes: [ArchiveScoreDelta]) {
        let batches = try db.rows("""
            SELECT seq, observed_ms FROM batches WHERE catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 2
            """)
        guard batches.count == 2 else { return (nil, []) }
        guard let latest = batches[0][0].flatMap(Int64.init), let time = batches[0][1].flatMap(Int64.init),
              let previous = batches[1][0].flatMap(Int64.init) else { throw Failure.unreadable }
        let rows = try db.rows("""
            WITH scores AS (
                SELECT song_id,level_index,
                       MIN(CASE WHEN end_seq IS NULL THEN NULLIF(title,'') END) AS title,
                       ROUND(MAX(CASE WHEN first_seq<=? THEN achievements END),4) AS old_score,
                       ROUND(MAX(CASE WHEN end_seq IS NULL THEN achievements END),4) AS new_score
                FROM display_scores
                WHERE end_seq IS NULL OR end_seq=?
                GROUP BY song_id,level_index
            )
            SELECT song_id,level_index,title,old_score,new_score FROM scores
            WHERE old_score<>new_score
            ORDER BY ROUND(new_score-old_score,4) DESC,song_id,level_index
            LIMIT 30
            """, [previous, latest])
        let changes = try rows.map { row -> ArchiveScoreDelta in
            guard let song = row[0].flatMap(Int.init), let index = row[1].flatMap(Int.init),
                  let before = row[3].flatMap(Double.init), before.isFinite,
                  let after = row[4].flatMap(Double.init), after.isFinite else { throw Failure.unreadable }
            return ArchiveScoreDelta(songId: song, levelIndex: index, title: title(row[2], song: song),
                                     before: before, after: after)
        }
        return (time, changes)
    }
}
