import Foundation

struct ArchiveBatch: Sendable, Equatable {
    let seq: Int64
    let observedAtMs: Int64
    let mode: SyncMode
    let rating: SyncHistoryEntry?
    let catalog: String?
    let rules: String?
    let isLegacy: Bool
    let hasScoreChange: Bool

    init(seq: Int64, observedAtMs: Int64, mode: SyncMode, rating: SyncHistoryEntry?,
         catalog: String?, rules: String?, isLegacy: Bool, hasScoreChange: Bool = true) {
        self.seq = seq
        self.observedAtMs = observedAtMs
        self.mode = mode
        self.rating = rating
        self.catalog = catalog
        self.rules = rules
        self.isLegacy = isLegacy
        self.hasScoreChange = hasScoreChange
    }
}

struct ArchiveComparison: Sendable, Equatable {
    let previousAtMs: Int64
    let changes: [ArchiveChange]
    let defaultChanges: [ArchiveChange]
    var hasDXChanges: Bool { defaultChanges.count != changes.count }

    func visibleChanges(includeDX: Bool) -> [ArchiveChange] {
        includeDX ? changes : defaultChanges
    }

    init(previousAtMs: Int64, changes: [ArchiveChange]) {
        self.previousAtMs = previousAtMs
        self.changes = changes
        // Keep raw classifications and ordering intact for both display preferences.
        defaultChanges = changes.contains { $0.kind == .dx } ? changes.filter { $0.kind != .dx } : changes
    }
}

struct ArchiveChange: Sendable, Equatable {
    let songId: Int
    let levelIndex: Int
    let title: String
    let before: ArchiveScoreValue?
    let after: ArchiveScoreValue
    let kind: ArchiveChangeKind
    let type: String
}

struct ArchiveScoreValue: Sendable, Equatable {
    let achievements: Double
    let dxScore: Int
    let fc: String
    let fs: String
}

enum ArchiveChangeKind: Int, Sendable, Equatable, CaseIterable {
    case achievement, dx, badge, newChart, restored, correction
}

struct ArchiveChartPoint: Sendable, Equatable {
    let seq: Int64
    let observedAtMs: Int64
    let mode: SyncMode
    let title: String
    let value: ArchiveScoreValue
    let isRestored: Bool
}

enum ArchiveTimelineReader {
    private typealias Failure = RecordRepository.Failure

    static func batches(_ db: ArchiveDatabase, owner: String) throws -> [ArchiveBatch] {
        let rows = try db.rows("""
            WITH recent AS (
                SELECT seq FROM batches WHERE cn>=0 AND b35>=0 AND b15>=0 ORDER BY seq DESC LIMIT ?
            ), latest AS (
                SELECT MAX(seq) AS seq FROM batches WHERE catalog IS NOT 'legacy'
            )
            SELECT seq,observed_ms,mode,cn,b35,b15,record_count,played_songs,baseline,catalog,rules,
                   CASE
                       WHEN catalog='legacy'
                         OR seq=(SELECT MIN(seq) FROM batches WHERE catalog IS NOT 'legacy')
                         OR EXISTS (SELECT 1 FROM display_scores WHERE first_seq=batches.seq OR end_seq=batches.seq)
                       THEN 1 ELSE 0
                   END
            FROM batches WHERE seq IN (SELECT seq FROM recent)
                OR (cn IS NULL AND seq=(SELECT seq FROM latest))
            ORDER BY seq
            """, [SyncHistoryStore.limit])
        return try rows.map { row in
            guard let seq = row[0].flatMap(Int64.init), let time = row[1].flatMap(Int64.init),
                  let mode = row[2].flatMap(SyncMode.init(rawValue:)) else { throw Failure.unreadable }
            var rating: SyncHistoryEntry?
            if let raw = row[3] {
                guard let cn = Int(raw), let old = row[4].flatMap(Int.init), let new = row[5].flatMap(Int.init),
                      let count = row[6].flatMap(Int.init), let played = row[7].flatMap(Int.init)
                else { throw Failure.unreadable }
                rating = SyncHistoryEntry(identityId: owner, timestampEpochMs: time, syncMode: mode, cnRating: cn,
                                          b35Rating: old, b15Rating: new, recordCount: count, playedSongsCount: played,
                                          isBadgeBaseline: row[8] == "1")
            }
            return ArchiveBatch(seq: seq, observedAtMs: time, mode: mode, rating: rating,
                                catalog: row[9], rules: row[10], isLegacy: row[9] == "legacy",
                                hasScoreChange: row[11] != "0")
        }
    }

    static func compare(_ db: ArchiveDatabase, through seq: Int64) throws -> ArchiveComparison? {
        let pair = try db.rows("""
            SELECT seq,observed_ms FROM batches
            WHERE seq<=? AND catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 2
            """, [seq])
        guard pair.count == 2, pair[0][0] == String(seq) else { return nil }
        guard let time = pair[1][1].flatMap(Int64.init)
        else { throw Failure.unreadable }

        // Only charts with a version boundary at this save can have changed. Include
        // other spellings of the same type, even if that particular row stayed open.
        // An earlier replacement with known badges cuts off the preceding version.
        // Keep gaps (restorations) and quick saves that might inherit either badge.
        var changes = [ArchiveChange]()
        try visit(db, through: seq, filter: """
            (song_id,level_index,lower(type)) IN (
                SELECT song_id,level_index,lower(type) FROM display_scores WHERE first_seq=? OR end_seq=?
            )
            AND (end_seq IS NULL OR end_seq>=? OR NOT EXISTS (
                SELECT 1 FROM display_scores replacement JOIN batches b ON b.seq=replacement.first_seq
                WHERE replacement.chart_key=display_scores.chart_key AND replacement.first_seq=display_scores.end_seq
                  AND (b.mode<>'quick' OR (replacement.fc<>'' AND replacement.fs<>''))
            ))
            """, arguments: [seq, seq, seq]) { point, change in
            if point.seq == seq { changes.append(change) }
        }
        changes.sort {
            let lhs = order($0), rhs = order($1)
            return lhs == rhs ? $0.type < $1.type : lhs < rhs
        }
        return ArchiveComparison(previousAtMs: time, changes: changes)
    }

    static func history(_ db: ArchiveDatabase, songId: Int, levelIndex: Int,
                        through seq: Int64?, type: String? = nil, link: ArchiveLink? = nil) throws -> [ArchiveChartPoint] {
        var points = [ArchiveChartPoint]()
        // A direct count has no separate type, while a saved change can identify one explicitly.
        let kind = type ?? (songId < 100_000 ? (songId >= 10_000 ? "DX" : "SD") : nil)
        let filter = "song_id=? AND level_index=?" + (kind == nil ? "" : " AND type=? COLLATE NOCASE")
        var arguments: [ArchiveValue] = [songId, levelIndex]
        if let kind { arguments.append(kind) }
        try visit(db, through: seq ?? .max, filter: filter, arguments: arguments) { point, _ in points.append(point) }
        if let link, let point = try confirmedBaseline(db, link: link, songId: songId, levelIndex: levelIndex,
                                                         type: kind ?? "utage", through: seq ?? .max),
           points.allSatisfy({ $0.seq > point.seq }) {
            points.append(point)
        }
        return points.sorted { $0.seq > $1.seq }
    }

    // An unchanged migrated score still starts at zero. Its first complete direct
    // observation supplies a real timestamp without turning migration into a gain.
    private static func confirmedBaseline(_ db: ArchiveDatabase, link: ArchiveLink, songId: Int,
                                          levelIndex: Int, type: String, through seq: Int64) throws -> ArchiveChartPoint? {
        let rawLevel = songId >= 100_000 ? levelIndex - 10 : levelIndex
        let row = try db.rows("""
            SELECT c.seq,b.observed_ms,d.title,d.achievements,d.dx_score,d.fc,d.fs
            FROM observations o
            CROSS JOIN chart_versions c ON o.seq=c.seq AND o.source=c.source AND o.binding=c.binding AND o.version=c.version
            JOIN batches b ON b.seq=c.seq
            JOIN display_scores d ON d.song_id=c.song_id AND d.first_seq<=c.seq AND (d.end_seq IS NULL OR d.end_seq>c.seq)
            JOIN display_scores origin ON origin.chart_key=d.chart_key AND origin.first_seq=0
            JOIN scopes s ON s.digest=o.scope AND instr(s.ordered_keys,'"' || c.chart_key || '"')>0
            WHERE o.source='cn.full' AND o.binding=? COLLATE NOCASE AND o.version=? AND o.seq<=?
              AND c.chart_key IN (?,?) AND c.song_id=? AND d.level_index=? AND d.type=? COLLATE NOCASE
              AND o.coverage='complete' AND o.parser>0 AND b.mode='full' AND b.catalog IS NOT 'legacy'
              AND c.play_count>0 AND c.dx_score=d.dx_score AND ROUND(c.achievements,4)=ROUND(d.achievements,4)
            ORDER BY o.seq LIMIT 1
            """, [link.id, link.version, seq, "\(songId):\(levelIndex)", "\(songId):\(rawLevel)",
                  songId, levelIndex, type]).first
        guard let row else { return nil }
        guard let number = row[0].flatMap(Int64.init), let time = row[1].flatMap(Int64.init)
        else { throw Failure.unreadable }
        let current = try score(row, offset: 2)
        return ArchiveChartPoint(seq: number, observedAtMs: time, mode: .full,
                                 title: current.title.isEmpty ? "ID \(songId)" : current.title,
                                 value: current.value, isRestored: false)
    }

    private struct Score {
        let title: String
        let value: ArchiveScoreValue
    }

    // The saved projection already combines sources. Replay only its [first_seq,end_seq)
    // boundaries, closing old versions before opening replacements in the same batch.
    // Row IDs identify simultaneous aliases without parsing or constructing chart keys.
    private static func visit(_ db: ArchiveDatabase, through seq: Int64, filter: String,
                              arguments: [ArchiveValue], emit: (ArchiveChartPoint, ArchiveChange) -> Void) throws {
        let rows = try db.rows("""
            WITH versions AS (
                SELECT rowid AS id,first_seq,end_seq FROM display_scores WHERE first_seq<=? AND \(filter)
            ), events AS (
                SELECT id,first_seq AS seq,1 AS added FROM versions
                UNION ALL SELECT id,end_seq,0 FROM versions WHERE end_seq<=?
            )
            SELECT d.song_id,d.level_index,lower(d.type),e.seq,b.observed_ms,b.mode,e.id,e.added,
                   d.title,d.achievements,d.dx_score,d.fc,d.fs
            FROM events e JOIN display_scores d ON d.rowid=e.id LEFT JOIN batches b ON b.seq=e.seq
            ORDER BY d.song_id,d.level_index,lower(d.type),e.seq,e.added,d.chart_key
            """, [seq] + arguments + [seq])
        var start = 0
        while start < rows.count {
            let chart = rows[start]
            guard let song = chart[0].flatMap(Int.init), let level = chart[1].flatMap(Int.init), let type = chart[2]
            else { throw Failure.unreadable }
            var active = [Int64: Score]()
            var previous: ArchiveScoreValue?
            var seen = false
            while start < rows.count, rows[start][0...2] == chart[0...2] {
                let row = rows[start]
                guard let batch = row[3].flatMap(Int64.init) else { throw Failure.unreadable }
                repeat {
                    let event = rows[start]
                    guard let id = event[6].flatMap(Int64.init) else { throw Failure.unreadable }
                    active[id] = event[7] == "1" ? try score(event) : nil
                    start += 1
                } while start < rows.count && rows[start][0...3] == row[0...3]

                guard let current = merged(active.values, previous: previous, quick: row[5] == SyncMode.quick.rawValue)
                else { previous = nil; continue }
                let before = previous
                let restored = seen && before == nil
                previous = current.value
                seen = true
                // Sequence zero is a migration baseline with no observation time.
                guard batch != 0, before != current.value else { continue }
                guard let time = row[4].flatMap(Int64.init), let mode = row[5].flatMap(SyncMode.init(rawValue:))
                else { throw Failure.unreadable }
                let title = current.title.isEmpty ? "ID \(song)" : current.title
                let kind = before.map { classify($0, current.value) } ?? (restored ? .restored : .newChart)
                emit(ArchiveChartPoint(seq: batch, observedAtMs: time, mode: mode, title: title,
                                       value: current.value, isRestored: restored),
                     ArchiveChange(songId: song, levelIndex: level, title: title,
                                   before: before, after: current.value, kind: kind, type: type.uppercased()))
            }
        }
    }

    private static func score(_ row: [String?], offset: Int = 8) throws -> Score {
        guard let title = row[offset], let raw = row[offset + 1].flatMap(Double.init), raw.isFinite,
              let dx = row[offset + 2].flatMap(Int32.init), let fc = row[offset + 3], let fs = row[offset + 4]
        else { throw Failure.unreadable }
        return Score(title: title, value: ArchiveScoreValue(achievements: (raw * 10_000).rounded() / 10_000,
                                                           dxScore: Int(dx), fc: fc.lowercased(), fs: fs.lowercased()))
    }

    private static func merged(_ active: Dictionary<Int64, Score>.Values, previous: ArchiveScoreValue?,
                               quick: Bool) -> Score? {
        guard let first = active.first else { return nil }
        var value = first.value
        var title = first.title
        for other in active.dropFirst() {
            if title.isEmpty || (!other.title.isEmpty && other.title < title) { title = other.title }
            value = ArchiveScoreValue(achievements: max(value.achievements, other.value.achievements),
                                      dxScore: max(value.dxScore, other.value.dxScore),
                                      fc: ScoreSyncEngine.maxFC(value.fc, other.value.fc),
                                      fs: ScoreSyncEngine.maxFS(value.fs, other.value.fs))
        }
        if quick, let previous {
            value = ArchiveScoreValue(achievements: value.achievements, dxScore: value.dxScore,
                                      fc: value.fc.isEmpty ? previous.fc : value.fc,
                                      fs: value.fs.isEmpty ? previous.fs : value.fs)
        }
        return Score(title: title, value: value)
    }

    private static func classify(_ before: ArchiveScoreValue, _ after: ArchiveScoreValue) -> ArchiveChangeKind {
        if after.achievements < before.achievements || after.dxScore < before.dxScore ||
            ScoreSyncEngine.fcRank(after.fc) < ScoreSyncEngine.fcRank(before.fc) ||
            ScoreSyncEngine.fsRank(after.fs) < ScoreSyncEngine.fsRank(before.fs) { return .correction }
        if after.achievements > before.achievements { return .achievement }
        // Only a score-only DX gain can be hidden by the default filter.
        if after.dxScore > before.dxScore, after.fc == before.fc, after.fs == before.fs { return .dx }
        return .badge
    }

    private static func order(_ change: ArchiveChange) -> (Int, Double, Int64, Int, Int, Int) {
        let after = change.after, before = change.before
        let gain = ((after.achievements - (before?.achievements ?? 0)) * 10_000).rounded()
        let dx = Int64(after.dxScore) - Int64(before?.dxScore ?? 0)
        let badges = ScoreSyncEngine.fcRank(after.fc) - ScoreSyncEngine.fcRank(before?.fc ?? "")
            + ScoreSyncEngine.fsRank(after.fs) - ScoreSyncEngine.fsRank(before?.fs ?? "")
        return (change.kind.rawValue, -gain, -dx, -badges, change.songId, change.levelIndex)
    }
}
