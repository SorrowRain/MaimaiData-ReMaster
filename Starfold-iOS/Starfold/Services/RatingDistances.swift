import Foundation

/// Both tabs are derived from one immutable score snapshot.
enum RatingDistances {
    enum Target: Hashable, Sendable {
        case sss, sssp, four, five

        static func options(dx: Bool) -> [Self] { dx ? [.four, .five] : [.sss, .sssp] }

        var label: String {
            switch self {
            case .sss: RecommendTarget.sss.label
            case .sssp: RecommendTarget.sssp.label
            case .four: "四星"
            case .five: "五星"
            }
        }

        var stars: Int? {
            switch self {
            case .four: 4
            case .five: 5
            default: nil
            }
        }

        var line: Int? {
            switch self {
            case .sss: Int(RecommendTarget.sss.rawValue * 10_000)
            case .sssp: Int(RecommendTarget.sssp.rawValue * 10_000)
            default: nil
            }
        }

        var intent: PlayIntent { stars.map(PlayIntent.dx) ?? .grade(label) }
        var tabTitle: String { stars == nil ? "距 \(label)" : "距\(label)" }
        var title: String { stars == nil ? "接近 \(label) 的谱面" : "接近\(label)的谱面" }
        var isHigher: Bool { self == .sssp || self == .five }
    }

    struct Entry: Identifiable, Sendable {
        let ref: ChartRef
        let song: SongData
        let target: Target
        let gap: Int
        let currentText: String

        var id: ChartRef { ref }
        var difficulty: DifficultyType { DifficultyType(rawValue: ref.index) ?? .unknown }
        var badge: String { PracticePicker.badge(for: song, index: ref.index) }
        var distance: String { target.stars == nil ? percent(gap) : "\(gap) 分" }
        var note: String { target.stars == nil ? "距 \(target.label) 还差 \(distance)" : "距\(target.label)还差 \(distance)" }
        var accessibilityLabel: String {
            [ref.title, ref.type, badge, "当前 \(currentText)", note].joined(separator: "，")
        }
    }

    struct Page: Sendable {
        let matches: [Entry]
        let expertMatches: [Entry]
        let emptyHint: String
        var lowerCount: Int { matches.count - expertMatches.count }
        func rows(includeLower: Bool) -> [Entry] { includeLower ? matches : expertMatches }
    }

    static func closest(input: RatingInput, dx: Bool) -> RatingCard.Preview? {
        var first: Entry?
        candidates(input: input, dx: dx, includeLower: false) { row in
            if first.map({ precedes(row, $0) }) ?? true { first = row }
        }
        guard let first else { return nil }
        return .init(song: first.song, index: first.ref.index, note: first.note,
                     distanceTarget: first.target, currentText: first.currentText)
    }

    static func project(input: RatingInput, dx: Bool) -> [Target: Page] {
        var rows: [Target: [Entry]] = [:]
        candidates(input: input, dx: dx, includeLower: true) { row in
            rows[row.target, default: []].append(row)
        }
        return Dictionary(uniqueKeysWithValues: Target.options(dx: dx).map { target in
            let all = (rows[target] ?? []).sorted(by: precedes)
            let main = all.filter { $0.ref.index >= 2 }
            let hint: String
            if !input.catalogReady { hint = "当前区服曲库未就绪" }
            else if !input.hasScores || input.recordsByKey.isEmpty { hint = "请先同步成绩，再查看\(target.title)" }
            else if !all.isEmpty && main.isEmpty { hint = "还有 \(all.count) 张绿谱或黄谱" }
            else if !dx { hint = "暂无接近 \(target.label) 且达标后能加分的谱面" }
            else { hint = "暂无\(target.title)" }
            return (target, Page(matches: all, expertMatches: main, emptyHint: hint))
        })
    }

    // Each score can approach only one of the two adjacent thresholds.
    private static func candidates(input: RatingInput, dx: Bool, includeLower: Bool, visit: (Entry) -> Void) {
        guard input.catalogReady, input.hasScores, !input.recordsByKey.isEmpty else { return }
        let catalog = input.songsById.isEmpty
            ? Dictionary(input.songs.map { ($0.numericId, $0) }, uniquingKeysWith: { first, _ in first })
            : input.songsById
        for (key, record) in input.recordsByKey {
            let index = record.levelIndex
            guard (dx ? (3...4).contains(index) : includeLower || index >= 2), !input.excluded.contains(key),
                  let song = catalog[record.songId], song.numericId == record.songId,
                  key == ScoreRecommender.chartPlanKey(songId: song.numericId, difficultyIndex: index),
                  !record.isUtage, record.type == song.type else { continue }
            if dx {
                guard record.dxScore > 0, let level = song.level[safe: index],
                      MaimaiConstants.allLevels.contains(level), level != "ALL",
                      let progress = DXProgress.project(song: song, index: index, input: input),
                      progress.gap > 0, progress.gap <= progress.maximum / 50 else { continue }
                visit(Entry(ref: ChartRef(song: song, index: index), song: song,
                            target: progress.stars == 5 ? .five : .four, gap: progress.gap,
                            currentText: "\(progress.current) / \(progress.maximum)"))
            } else {
                guard record.achievements > 0, record.achievements <= 101, song.isStandardChart(index) else { continue }
                let current = Int((record.achievements * 10_000).rounded())
                let target: Target = current >= 1_000_000 ? .sssp : .sss
                guard let line = target.line, (1...1_500).contains(line - current),
                      !ScoreRecommender.hasScoreConflict(song: song, index: index,
                          recordsByKey: input.recordsByKey, best50: input.best50),
                      gainsAtTarget(line, record: record, song: song, input: input) else { continue }
                visit(Entry(ref: ChartRef(song: song, index: index), song: song,
                            target: target, gap: line - current, currentText: percent(current)))
            }
        }
    }

    private static func gainsAtTarget(_ line: Int, record: ProberRecord, song: SongData, input: RatingInput) -> Bool {
        let index = record.levelIndex
        // The raw constant may predate a catalog update. The cached contribution must be from this snapshot.
        for bucket in RecommendBucket.allCases {
            for cached in bucket.records(in: input.best50) where cached.songId == record.songId && cached.levelIndex == index {
                guard (bucket == .b15) == song.basicInfo.isNew, cached.ds == song.ds[index],
                      cached.achievements == record.achievements, cached.isAllPerfect == record.isAllPerfect else { return false }
            }
        }
        // The displayed grade itself must raise Rating. A later milestone cannot qualify it.
        let first = ScoreRecommender.chartGains(for: song, index: index, achievement: record.achievements,
                                                best50: input.best50, limit: 1).first
        return first?.achiTenThousandths == line
    }

    private static func precedes(_ lhs: Entry, _ rhs: Entry) -> Bool {
        if lhs.gap != rhs.gap { return lhs.gap < rhs.gap }
        if lhs.target != rhs.target { return lhs.target.isHigher }
        if lhs.song.numericId != rhs.song.numericId { return lhs.song.numericId < rhs.song.numericId }
        return lhs.ref.index < rhs.ref.index
    }

    private static func percent(_ scaled: Int) -> String {
        ArchiveDisplay.achievement(Double(scaled) / 10_000)
    }
}
