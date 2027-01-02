import Foundation

extension Best50Summary {
    /// The total opens a nonempty list even for players with only current-version scores.
    var initialBestPage: Int { b35.isEmpty && !b15.isEmpty ? 1 : 0 }
}

extension ProberRecord {
    var bestAchievementText: String { ArchiveDisplay.achievement(achievements) }
    var bestConstantText: String { String(format: "%.1f", ds) }

    func bestRecordLabel(rank: Int?, group: String? = nil, matched: Bool) -> String {
        let parts: [String?] = [
            group, rank.map { "第 \($0) 名" }, title, type, difficulty.shortName,
            "定数 \(bestConstantText)", "达成率 \(bestAchievementText)", "Rating \(computedRating)",
            rankAccessibilityLabel, fcAssetName == nil ? nil : fcAccessibilityLabel,
            fsAssetName == nil ? nil : fsAccessibilityLabel, matched ? nil : "谱面待核对"
        ]
        return parts.compactMap { $0 }.joined(separator: "，")
    }
}

/// Preserve the original order and rank even when a cached chart cannot be opened.
struct RatingBestList {
    struct Entry: Identifiable {
        let rank: Int
        let record: ProberRecord
        let song: SongData?

        var id: String { "\(rank)/\(record.id)" }
        var accessibilityLabel: String { record.bestRecordLabel(rank: rank, matched: song != nil) }
    }

    let entries: [Entry]

    static func bucket(for index: Int) -> RecommendBucket { index == 1 ? .b15 : .b35 }

    init(summary: Best50Summary, index: Int, songsById: [Int: SongData]) {
        self.init(summary: summary, bucket: Self.bucket(for: index), songsById: songsById)
    }

    init(summary: Best50Summary, bucket: RecommendBucket, songsById: [Int: SongData]) {
        entries = bucket.records(in: summary).enumerated().map { offset, record in
            Entry(rank: offset + 1, record: record, song: Self.matchedSong(record, in: songsById))
        }
    }

    /// Only for cached Best 50 entries. The projection has already selected
    /// the current region's title. A different title now signals a stale row,
    /// and an alias may match more than one chart.
    static func matchedSong(_ record: ProberRecord, in songsById: [Int: SongData]) -> SongData? {
        guard record.songId > 0, !record.isUtage, (0...4).contains(record.levelIndex),
              record.type == MaimaiConstants.chartTypeSD || record.type == MaimaiConstants.chartTypeDX,
              let song = songsById[record.songId], song.numericId == record.songId,
              song.type == record.type, !song.title.isEmpty, song.title == record.title,
              !song.isUtage, song.isDisabled != true, song.charts.indices.contains(record.levelIndex) else {
            return nil
        }
        return song
    }
}
