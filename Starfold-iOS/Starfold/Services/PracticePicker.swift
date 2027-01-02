import Foundation

struct PracticeChart: Sendable {
    let song: SongData
    let index: Int
    let level: String
    let ds: Double
    let labels: [String]
    let achievement: Double?
    let redLevel: String?
    let hasScoreConflict: Bool
    let canConfirmUnplayed: Bool
    var trialCue: String? = nil
    var goalMode: CheckDisplayMode? = nil
    var style: ChartStyle? = nil
    var gainTier: RatingGainTier? = nil

    var queueIntent: PlayIntent {
        if let goalMode { return .goal(goalMode) }
        if let gainTier { return .pushGrade(gainTier.label) }
        return .practice
    }
    var gainText: String? { gainTier.map { "到 \($0.label) 可加 \($0.gain) 分" } }
    var goalCue: String? { goalMode.map { "目标 \($0.title)" } }

    var ref: ChartRef { ChartRef(song: song, index: index) }
    var difficulty: DifficultyType { .from(genre: song.basicInfo.genre, index: index) }
    var badge: String { PracticePicker.badge(for: song, index: index) }
    var scoreText: String {
        if hasScoreConflict { return "成绩待核对" }
        return achievement.map(ArchiveDisplay.achievement) ?? (canConfirmUnplayed ? "未游玩" : "暂无成绩")
    }
    var accessibilityLabel: String {
        let gain = gainTier.map { "达到 \($0.label) 可加 \($0.gain) 分" }
        return [song.title, song.type, badge, style?.title, scoreText, goalCue ?? detail, gain]
            .compactMap { $0 }.joined(separator: "，")
    }
    var detail: String? {
        if let trialCue {
            return redLevel.map { "同曲红谱 \($0) 有成绩 · \(trialCue)" } ?? trialCue
        }
        guard !hasScoreConflict, achievement == nil, let redLevel else { return nil }
        return "同曲红谱 \(redLevel) 有成绩"
    }
}

/// Practice is already ordered by the player's range and style. Reuse the recommendation
/// bands without inventing server statistics or applying the old +1…+5 recommendation filter.
struct PracticeGroup: Identifiable, Sendable {
    static let limit = 30
    let title: String
    let rows: [PracticeChart]
    var id: String { title }

    static func partition(_ candidates: [PracticeChart]) -> [Self] {
        let count = min(candidates.count, limit)
        guard count > 0 else { return [] }
        // Match the rounded 20% and 50% cutoffs in ScoreRecommender.tier.
        let priority = max(1, (count + 2) / 5)
        let standard = (count + 1) / 2
        let ranges = [0..<priority, priority..<standard, standard..<count]
        return zip(RecommendTier.allCases, ranges).compactMap { tier, range in
            range.isEmpty ? nil : Self(title: tier.subtitle, rows: Array(candidates[range]))
        }
    }
}

struct PracticePage: Sendable {
    let query: PracticeQuery
    let rows: [PracticeChart]
    let canRefresh: Bool
    let nextBatch: PracticeQuery
    let preview: PracticePreview
    let groups: [PracticeGroup]
    let nextList: PracticeQuery?

    /// Changing filters focuses the first suggestion. Advancing either cursor keeps the selected slot.
    var tileFilters: PracticeQuery { query.filterKey }

    /// The Rating preview leads with the suggested trial. The practice page still lists it third.
    var tileRows: [PracticeChart] {
        guard let trial = rows.last, trial.trialCue != nil, trial.ref == preview.suggestion else { return rows }
        return [trial] + Array(rows.dropLast())
    }
}

/// Automatic suggestions infer a fresh range from the current snapshot.
enum PracticePicker {
    struct Trial {
        let row: PracticeChart
        let insertionRate: Double
        let peak: Int
    }

    // Labels can veto a conflicting match, never admit an unmeasured chart.
    private static let trialConflicts: Set<String> = [
        "错位", "星星", "穿心", "一笔画", "发牌", "如龙", "初见杀", "双押接三角"
    ]

    /// A held chart may outlive its constant. Keep the catalog grade as the fallback.
    static func badge(for song: SongData, index: Int) -> String {
        guard let ds = song.ds[safe: index], ds.isFinite, ds > 0 else {
            return ArchiveDisplay.level(song, index: index).text
        }
        let difficulty = DifficultyType.from(genre: song.basicInfo.genre, index: index)
        return String(format: "%@ %.1f", difficulty.shortName, ds)
    }

    static func page(query: PracticeQuery?, input: RatingInput) -> PracticePage {
        var seen = Set<Int>()
        let available = input.catalogReady ? input.songs.filter { $0.isStandardSong && seen.insert($0.numericId).inserted } : []
        let current = query?.isAutomatic == true ? query! : .automatic()
        return AutomaticPractice.page(query: current, input: input, available: available)
    }

    // Require independently measured, low-pressure MASTER charts.
    // Song 11135 ("全力ハッピーライフ") is explicitly excluded as an unsuitable beginner MASTER trial.
    static func trial(_ song: SongData, _ input: RatingInput, includeQueued: Bool = false) -> Trial? {
        guard let evidence = input.tags.trial(song: song),
              song.numericId != 11135, song.title != "全力ハッピーライフ",
              var row = chart(song, 3, input, includeQueued: includeQueued),
              row.achievement == nil, trialConflicts.isDisjoint(with: row.labels),
              (11..<12.6).contains(row.ds), song.maximumDXScore(3) != nil else { return nil }
        row.trialCue = evidence.inserted == 0 ? "起滑前未见插键" : "起滑前插键较少"
        return Trial(row: row, insertionRate: Double(evidence.inserted) / Double(evidence.heads), peak: evidence.peak)
    }

    static func trialOrder(_ lhs: Trial, _ rhs: Trial) -> Bool {
        if (lhs.row.redLevel != nil) != (rhs.row.redLevel != nil) { return lhs.row.redLevel != nil }
        if lhs.insertionRate != rhs.insertionRate { return lhs.insertionRate < rhs.insertionRate }
        if lhs.peak != rhs.peak { return lhs.peak < rhs.peak }
        if lhs.row.ds != rhs.row.ds { return lhs.row.ds < rhs.row.ds }
        return ordered(lhs.row, rhs.row)
    }

    static func record(_ song: SongData, _ index: Int, _ input: RatingInput) -> ProberRecord? {
        guard input.hasScores, let record = input.record(song: song, index: index),
              !record.isUtage, record.achievements > 0, record.achievements <= 101 else { return nil }
        return record
    }

    static func chart(_ song: SongData, _ index: Int, _ input: RatingInput,
                      includeQueued: Bool = false, includeGain: Bool = true) -> PracticeChart? {
        let key = ScoreRecommender.chartPlanKey(songId: song.numericId, difficultyIndex: index)
        guard song.isStandardChart(index),
              !input.excluded.contains(key),
              includeQueued || !input.queued.contains(ChartRef(song: song, index: index)) else { return nil }
        // The filtered score lookup drops a mismatched edition. Check the original slot first.
        let raw = input.recordsByKey[key]
        let bucket: RecommendBucket = song.basicInfo.isNew ? .b15 : .b35
        let cached = bucket.records(in: input.best50)
        let projected = cached.first { $0.songId == song.numericId && $0.levelIndex == index }
        let invalid = input.hasScores && [raw, projected].compactMap { $0 }.contains {
            !($0.achievements > 0 && $0.achievements <= 101)
        }
        let conflict = input.hasScores && (invalid || ScoreRecommender.hasScoreConflict(
            song: song, index: index, recordsByKey: input.recordsByKey, best50: input.best50
        ))
        guard !conflict else { return nil }
        let match = index >= 2 ? input.tags.lookup(song: song, index: index, rawRecord: raw, conflict: conflict) : nil
        let labels = (match?.labels ?? []).map { $0 == "轴三角" ? "轴交互" : $0 }
        let knownRed = index == 3 && song.isStandardChart(2) && record(song, 2, input) != nil &&
            !ScoreRecommender.hasScoreConflict(song: song, index: 2, recordsByKey: input.recordsByKey, best50: input.best50)
        let achievement = input.hasScores ? (raw ?? projected)?.achievements : nil
        let gain = includeGain && input.hasScores
            ? ScoreRecommender.chartGains(for: song, index: index, achievement: achievement, best50: input.best50, limit: 1).first : nil
        return PracticeChart(song: song, index: index, level: song.level[safe: index] ?? "", ds: song.ds[safe: index] ?? 0,
                             labels: labels, achievement: achievement, redLevel: knownRed ? song.level[2] : nil,
                             hasScoreConflict: false,
                             canConfirmUnplayed: input.hasScores && !input.isQuickSync && !input.recordsByKey.isEmpty,
                             style: match?.style, gainTier: gain)
    }

    private static func ordered(_ lhs: PracticeChart, _ rhs: PracticeChart) -> Bool {
        if (lhs.achievement == nil) != (rhs.achievement == nil) { return lhs.achievement == nil }
        return lhs.song.numericId > rhs.song.numericId
    }

    struct SongName: Hashable {
        let title: String
        let artist: String
        init(_ song: SongData) {
            title = song.title
            artist = song.basicInfo.artist
        }
    }
}
