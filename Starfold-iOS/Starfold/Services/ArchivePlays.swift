import Foundation

struct ArchivePlayCount: Sendable, Equatable {
    let observedAtMs: Int64
    let playCount: Int64
}

enum ArchivePlaysReader {
    private struct Observation {
        let seq: Int64
        let time: Int64
        let binding: String
        let parser: Int
        let scope: String
    }

    // Direct song IDs already distinguish SD and DX. Keep the raw key until
    // after resolving scope membership, then collapse aliases on each side.
    private struct Chart: Hashable {
        let song: Int
        let level: Int

        init?(_ song: Int, _ raw: Int, type: String? = nil) {
            guard song > 0, raw >= 0, song >= 100_000 || raw <= 4 else { return nil }
            if song < 100_000, let type, !type.isEmpty {
                let kind = type.lowercased()
                let matches = song >= 10_000 ? kind == "dx" || kind == "deluxe" : kind == "sd" || kind == "standard"
                guard matches else { return nil }
            }
            self.song = song
            level = CNDirectSyncEngine.canonicalizeLevelIndex(song, raw)
        }
    }

    private struct Ranked {
        let chart: Chart
        let count: Int64
        let previous: Int64?
        var amount: Int64 { count - (previous ?? 0) }
    }

    static func stamp(_ db: ArchiveDatabase, link: ArchiveLink, through seq: Int64?) throws -> Int64? {
        try observations(db, link: link, through: seq, limit: 1).first?.time
    }

    static func count(_ db: ArchiveDatabase, link: ArchiveLink, songId: Int, levelIndex: Int,
                      through seq: Int64?, type: String? = nil) throws -> ArchivePlayCount? {
        guard let chart = Chart(songId, levelIndex, type: type),
              let latest = try observations(db, link: link, through: seq, limit: 1).first,
              let value = try counts(db, latest, link: link, songId: songId)[chart] else { return nil }
        return ArchivePlayCount(observedAtMs: latest.time, playCount: value)
    }

    static func read(_ db: ArchiveDatabase, link: ArchiveLink, through seq: Int64?) throws -> ArchivePlayTable? {
        let samples = try observations(db, link: link, through: seq, limit: 2)
        guard let latest = samples.first else { return nil }
        let current = try counts(db, latest, link: link)
        let earlier = samples.dropFirst().first.flatMap { $0.parser == latest.parser ? $0 : nil }
        let previous = try earlier.map { try counts(db, $0, link: link) } ?? [:]
        var comparable = false
        var totals = [Ranked]()
        var gains = [Ranked]()
        for (chart, value) in current {
            if value > 0 { totals.append(Ranked(chart: chart, count: value, previous: nil)) }
            guard let before = previous[chart], value >= before else { continue }
            comparable = true
            if value > before { gains.append(Ranked(chart: chart, count: value, previous: before)) }
        }

        let total = top(totals)
        let increased = top(gains)
        let songs = Set((total + increased).map(\.chart.song))
        let names = try titles(db, songs: songs, through: seq)
        func entry(_ item: Ranked) -> ArchivePlayEntry {
            let chart = item.chart
            return ArchivePlayEntry(songId: chart.song, levelIndex: chart.level, playCount: item.count,
                                    title: names[chart] ?? "ID \(chart.song)", previousCount: item.previous)
        }
        return ArchivePlayTable(observedAtMs: latest.time, entries: total.map(entry),
                                previousAtMs: comparable ? earlier?.time : nil, increases: increased.map(entry))
    }

    private static func top(_ values: [Ranked]) -> [Ranked] {
        Array(values.sorted {
            if $0.amount != $1.amount { return $0.amount > $1.amount }
            return ($0.chart.song, $0.chart.level) < ($1.chart.song, $1.chart.level)
        }.prefix(50))
    }

    // The home page only needs this metadata. Do not load the scope JSON there.
    private static func observations(_ db: ArchiveDatabase, link: ArchiveLink, through seq: Int64?,
                                     limit: Int) throws -> [Observation] {
        try db.rows("""
            SELECT seq,observed_ms,binding,parser,scope FROM observations
            WHERE source='cn.full' AND binding=? COLLATE NOCASE AND version=? AND coverage='complete' AND seq<=?
            ORDER BY seq DESC LIMIT ?
            """, [link.id, link.version, seq ?? Int64.max, limit]).map { row in
            guard let number = row[0].flatMap(Int64.init), let time = row[1].flatMap(Int64.init),
                  let binding = row[2], let parser = row[3].flatMap(Int.init), parser > 0, let scope = row[4]
            else { throw RecordRepository.Failure.unreadable }
            return Observation(seq: number, time: time, binding: binding, parser: parser, scope: scope)
        }
    }

    private static func counts(_ db: ArchiveDatabase, _ sample: Observation, link: ArchiveLink,
                               songId: Int? = nil) throws -> [Chart: Int64] {
        guard let raw = try db.scalar("SELECT ordered_keys FROM scopes WHERE digest=?", [sample.scope])
        else { throw RecordRepository.Failure.unreadable }
        let keys = try JSONDecoder().decode([String].self, from: Data(raw.utf8))
        var result = [Chart: Int64]()
        // Limit bound variables for older SQLite. The writer stores changes only.
        // Check validity after the latest version lookup so a null cannot revive an older count.
        for start in stride(from: 0, to: keys.count, by: 500) {
            try Task.checkCancellation()
            let chunk = keys[start..<min(start + 500, keys.count)]
            let scope = Array(repeating: "(?)", count: chunk.count).joined(separator: ",")
            var args: [ArchiveValue] = chunk.map { $0 }
            args += [sample.binding, link.version, sample.seq]
            if let songId { args.append(songId) }
            let rows = try db.rows("""
                WITH scope(chart_key) AS (VALUES \(scope))
                SELECT c.song_id,c.level_index,c.play_count,c.type
                FROM scope s JOIN chart_versions c ON c.rowid=(
                    SELECT v.rowid FROM chart_versions v
                    WHERE v.source='cn.full' AND v.binding=? AND v.version=? AND v.chart_key=s.chart_key AND v.seq<=?
                    ORDER BY v.seq DESC LIMIT 1
                )
                WHERE typeof(c.play_count)='integer' AND c.play_count>=0 \(songId == nil ? "" : "AND c.song_id=?")
                """, args)
            for row in rows {
                guard let song = row[0].flatMap(Int32.init), let raw = row[1].flatMap(Int32.init),
                      let chart = Chart(Int(song), Int(raw), type: row[3]), let count = row[2].flatMap(Int64.init) else { continue }
                result[chart] = max(result[chart] ?? 0, count)
            }
        }
        return result
    }

    private static func titles(_ db: ArchiveDatabase, songs: Set<Int>, through seq: Int64?) throws -> [Chart: String] {
        guard !songs.isEmpty else { return [:] }
        let ids = Array(repeating: "?", count: songs.count).joined(separator: ",")
        let end = seq ?? Int64.max
        var args: [ArchiveValue] = [end, end]
        args += songs.map { $0 }
        let rows = try db.rows("""
            SELECT song_id,level_index,title,type FROM display_scores
            WHERE first_seq<=? AND (end_seq IS NULL OR end_seq>?) AND song_id IN (\(ids))
            ORDER BY song_id,level_index,title DESC
            """, args)
        var titles = [Chart: String]()
        for row in rows {
            guard let song = row[0].flatMap(Int.init), let raw = row[1].flatMap(Int.init),
                  let chart = Chart(song, raw, type: row[3]), let title = row[2],
                  !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            titles[chart] = title
        }
        return titles
    }
}
