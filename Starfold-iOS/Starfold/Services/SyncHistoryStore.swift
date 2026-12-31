import Foundation

/// All history writes use the caller's transaction. Only the display query has a limit.
/// Historical score versions are valid on [first_seq, end_seq), including while a rating is pending.
enum SyncHistoryStore {
    static let limit = 100
    private static let rules = "cn-b50-2027-ap1-v1"

    static func read(_ db: ArchiveDatabase, owner: String, validRatingsOnly: Bool = false) throws -> [SyncHistoryEntry] {
        let condition = validRatingsOnly ? "cn>=0 AND b35>=0 AND b15>=0" : "cn IS NOT NULL"
        let rows = try db.rows("""
            SELECT observed_ms,mode,cn,b35,b15,record_count,played_songs,baseline FROM batches
            WHERE \(condition) ORDER BY seq DESC LIMIT ?
            """, [limit])
        return try rows.reversed().map { row in
            guard let time = Int64(row[0] ?? ""), let mode = SyncMode(rawValue: row[1] ?? ""),
                  let cn = Int(row[2] ?? ""), let old = Int(row[3] ?? ""), let new = Int(row[4] ?? ""),
                  let count = Int(row[5] ?? ""), let played = Int(row[6] ?? "") else {
                throw RecordRepository.Failure.unreadable
            }
            return SyncHistoryEntry(identityId: owner, timestampEpochMs: time, syncMode: mode, cnRating: cn,
                                    b35Rating: old, b15Rating: new, recordCount: count, playedSongsCount: played,
                                    isBadgeBaseline: row[7] == "1")
        }
    }

    static func insert(_ db: ArchiveDatabase, batch: String, mode: SyncMode, time: Int64,
                       records: [ProberRecord]) throws -> Int64 {
        try db.run("""
            INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline)
            VALUES(?,?,?,?,?,? AND NOT EXISTS(SELECT 1 FROM batches WHERE baseline=1))
            """, [batch, time, mode.rawValue, records.count, Set(records.map(\.songId)).count, mode == .full ? 1 : 0])
        guard let seq = Int64(try db.scalar("SELECT last_insert_rowid()") ?? "") else {
            throw RecordRepository.Failure.unreadable
        }
        return seq
    }

    /// Fingerprint the effective CN inputs after catalog overrides, independent of device region.
    static func revision(_ songs: [Int: SongData]) -> String {
        songs.keys.sorted().compactMap { id -> String? in
            guard let song = songs[id] else { return nil }
            let ds = song.ds.map { String(Int64(bitPattern: $0.bitPattern)) }.joined(separator: ",")
            let flags = [song.basicInfo.isNew, song.isDisabled == true, song.isUtage].map { $0 ? "1" : "0" }.joined()
            return "\(id):\(flags):\(song.level.count):\(song.charts.count):\(ds)"
        }.joined(separator: "\n").sha256Hex
    }

    static func complete(_ db: ArchiveDatabase, seq: Int64, records: [ProberRecord],
                         songs: [Int: SongData], revision: String) throws {
        let result = ScoreSyncEngine.computeCNRatingSnapshot(records: records, songsById: songs)
        try db.run("UPDATE batches SET cn=?, b35=?, b15=?, catalog=?, rules=? WHERE seq=? AND cn IS NULL",
                   [result.cnRating, result.b35Rating, result.b15Rating, revision, rules, seq])
    }

    /// Decode complete legacy lines from the beginning, counting bad bytes and retaining byte offsets.
    /// A valid row belonging to another owner is a routing error, never just a malformed line.
    static func importLegacy(_ url: URL, db: ArchiveDatabase, owner: String) throws {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let length = try file.seekToEnd()
        try file.seek(toOffset: 0)
        let decoder = JSONDecoder()
        var bytes = Data()
        var offset = 0, start = 0, valid = 0, damaged = 0, baselines = 0
        var oversized = false
        func consume() throws {
            defer { bytes.removeAll(keepingCapacity: true); oversized = false }
            guard !bytes.isEmpty || oversized else { return }
            guard !oversized, String(data: bytes, encoding: .utf8) != nil,
                  let entry = try? decoder.decode(SyncHistoryEntry.self, from: bytes) else {
                damaged += 1
                return
            }
            guard entry.identityId.lowercased() == owner else { throw RecordRepository.Failure.foreignHistory }
            try db.run("""
                INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline,cn,b35,b15,catalog,rules)
                VALUES(?,?,?,?,?,?,?,?,?,'legacy','legacy')
                """, ["legacy:\(url.lastPathComponent):\(start)", entry.timestampEpochMs, entry.syncMode.rawValue,
                      entry.recordCount, entry.playedSongsCount, entry.isBadgeBaseline ? 1 : 0,
                      entry.cnRating, entry.b35Rating, entry.b15Rating])
            valid += 1
            if entry.isBadgeBaseline { baselines += 1 }
        }

        while let block = try file.read(upToCount: 16 * 1024), !block.isEmpty {
            for byte in block {
                offset += 1
                if byte == 10 {
                    try consume()
                    start = offset
                } else if bytes.count < 64 * 1024 { bytes.append(byte) }
                else { oversized = true }
            }
        }
        guard UInt64(offset) == length else { throw RecordRepository.Failure.unreadable }
        try consume()
        try db.run("INSERT INTO legacy_files VALUES(?,?,?,?)", [url.lastPathComponent, valid, damaged, baselines])
    }
}
