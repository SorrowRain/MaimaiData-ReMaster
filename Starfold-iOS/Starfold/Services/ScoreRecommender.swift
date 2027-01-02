import Foundation

/// Which half of Best 50 a recommendation pushes against.
enum RecommendBucket: CaseIterable, Identifiable {
    case b35
    case b15

    var id: String {
        switch self {
        case .b35: return "b35"
        case .b15: return "b15"
        }
    }

    var title: String {
        switch self {
        case .b35: return "旧版本 B35"
        case .b15: return "现行版本 B15"
        }
    }

    var expectedCount: Int {
        switch self {
        case .b35: return 35
        case .b15: return 15
        }
    }

    func records(in summary: Best50Summary) -> [ProberRecord] {
        switch self {
        case .b35: return summary.b35
        case .b15: return summary.b15
        }
    }
}

/// Achievement target a recommended chart should be pushed to.
enum RecommendTarget: Double, CaseIterable, Identifiable {
    case sssp = 100.5
    case sss = 100.0
    case ssp = 99.5

    var id: Double { rawValue }

    var label: String {
        switch self {
        case .sssp: return "SSS+"
        case .sss: return "SSS"
        case .ssp: return "SS+"
        }
    }

    var percentText: String {
        String(format: "%.1f%%", rawValue)
    }

    /// Rank-bucket index in the 14-bucket Diving-Fish distribution
    /// (SS+ = 11, SSS = 12, SSS+ = 13).
    var rankBucketIndex: Int {
        switch self {
        case .ssp: return 11
        case .sss: return 12
        case .sssp: return 13
        }
    }
}

/// Play-state filter for the recommendation list.
enum RecommendPlayFilter: String, CaseIterable, Identifiable {
    case all
    case unplayed
    case played

    var id: String { rawValue }

    var title: String {
        switch self {
        case .all: return "全部"
        case .unplayed: return "未游玩"
        case .played: return "已游玩"
        }
    }
}

/// Per-chart pushing plan: pinned to the wishlist (red list), excluded
/// from recommendations (black list), or neither. Pinned and excluded
/// are mutually exclusive for a given chart.
enum RecommendPlanStatus: String, Equatable, Hashable, Sendable {
    case none
    case pinned    // 规划清单
    case excluded  // 排除列表：不再推荐

    /// An existing mark is always removable. Exclusions also apply to practice and near-miss lists.
    func canTogglePin(conflict: Bool, hasScores: Bool, pushable: Bool) -> Bool {
        self == .pinned || (!conflict && (!hasScores || pushable))
    }

    func canToggleExclusion(conflict: Bool) -> Bool {
        self == .excluded || !conflict
    }

    /// Discovery only adds exclusions. A repeated tap has no write or toast.
    var exclusionChange: Self? { self == .excluded ? nil : .excluded }
}

/// Tier band of a recommendation score, from easiest to push to most
/// challenging.
enum RecommendTier: Int, CaseIterable, Identifiable, Hashable, Sendable {
    case tier1 = 1
    case tier2 = 2
    case tier3 = 3

    var id: Int { rawValue }
    var title: String { "Tier \(rawValue)" }
    var subtitle: String {
        switch self {
        case .tier1: return "优先推荐"
        case .tier2: return "常规推荐"
        case .tier3: return "备选"
        }
    }
}

/// One scored recommendation row, driven purely by objective Diving-Fish
/// statistics (fit constant, pass-rate distribution, sample size, spread).
struct ScoreRecommendation: Identifiable, Hashable {
    var id: String { "\(song.id)_\(difficultyIndex)" }

    let song: SongData
    let difficulty: DifficultyType
    let difficultyIndex: Int
    let ds: Double
    let projectedRa: Int
    let baselineRa: Int
    let deltaRa: Int
    let record: ProberRecord?
    var currentAchievement: Double? { record?.achievements }
    // Objective Diving-Fish indicators used for ranking & unit test diagnostics.
    let fitDiff: Double?
    /// Fraction of plays on this chart reaching the current target rank.
    let targetPassRate: Double?
    /// Whole-server pass rate for this chart's big level at the target rank.
    let levelBaselinePassRate: Double?
    let sampleCount: Int?
    let stdDev: Double?
    // Scoring breakdown (total 100: 50 + 30 + 12 + 8).
    let score: Double
    let fitScore: Double
    let excessPassScore: Double
    let stabilityScore: Double
    let progressBonus: Double
    /// Pyramid tier (20% / 30% / 50%) assigned after sorting and
    /// truncation in `recommend(...)`; `var` so the ranked slices can
    /// be stamped in place before returning.
    var tier: RecommendTier
}

/// One wishlist (pinned) chart resolved against the current bucket, for
/// rendering the wishlist card. `isReachedTarget` charts sink to the end
/// and are badged 已达标 instead of showing a (meaningless) Ra gain.
struct PinnedChartEntry: Identifiable, Hashable {
    var id: String { "\(song.id)_\(difficultyIndex)" }

    let song: SongData
    let difficulty: DifficultyType
    let difficultyIndex: Int
    let ds: Double
    let record: ProberRecord?
    var currentAchievement: Double? { record?.achievements }
    let projectedRa: Int
    let baselineRa: Int
    let deltaRa: Int
    let isReachedTarget: Bool
    let isInBucket: Bool
    let hasScoreConflict: Bool
}

/// One S...SSS+ milestone that would raise the player's Best 50 total.
struct RatingGainTier: Identifiable, Hashable {
    let rate: String
    let label: String
    let achiTenThousandths: Int
    let projectedRating: Int
    let gain: Int

    var id: Int { achiTenThousandths }
}

/// Rating push potential of a single chart. `tiers` only holds positive gains, lowest tier first.
struct ChartRatingGain: Identifiable, Hashable {
    let chart: ResolvedChart
    let record: ProberRecord?
    let baselineRating: Int
    let tiers: [RatingGainTier]
    let hasScoreConflict: Bool

    var id: Int { chart.index }
    var isPushable: Bool { !tiers.isEmpty }
    var maxGain: Int { tiers.map(\.gain).max() ?? 0 }
}

/// Rating push potential of a whole song within its Best 50 bucket.
struct PushPotential: Hashable {
    let bucket: RecommendBucket
    let filledCount: Int
    /// Lowest rating in a full bucket; 0 while the bucket still has free slots.
    let floorRating: Int
    /// Every plan-eligible chart, gentlest constant first.
    let charts: [ChartRatingGain]

    var isBucketFull: Bool { filledCount >= bucket.expectedCount }
    var pushable: [ChartRatingGain] { charts.filter(\.isPushable) }
    var maxGain: Int { charts.map(\.maxGain).max() ?? 0 }
    var recommendedChartIndex: Int? { pushable.first?.chart.index }
}

/// Rows follow the difficulty selector, independent of the order used to recommend a chart.
struct SongRatingComparison {
    struct Row: Identifiable {
        let chart: ResolvedChart
        let record: ProberRecord?
        let eligible: Bool
        let conflict: Bool
        let tiers: [RatingGainTier]
        let apOnlyGain: Int?

        var id: Int { chart.index }
        var queueIntent: PlayIntent {
            if let first = tiers.first { return .pushGrade(first.label) }
            if apOnlyGain != nil { return .pushGrade(CheckDisplayMode.ap.title) }
            return .practice
        }
    }

    let rows: [Row]
    let recommendedChartIndex: Int?
    let tierRows: [RatingCalculator.TierRow]
    let showB50: Bool
}

/// Pure-function score-pushing recommender based solely on objective
/// Diving-Fish data. A full bucket is hard-locked to a steady
/// `+1 ... +5` Ra gain, so an over-level chart can never be recommended
/// just because it would add many points; an unfilled bucket instead caps
/// charts at the median constant of the player's played charts.
enum ScoreRecommender {
    /// Stable plan key for one chart (`"\(songId)_\(difficultyIndex)"`),
    /// also used as the record lookup key shape throughout the app.
    static func chartPlanKey(songId: Int, difficultyIndex: Int) -> String {
        "\(songId)_\(difficultyIndex)"
    }

    // The index key omits SD/DX. A conflicting record cannot be treated as unplayed.
    private static func mismatches(_ record: ProberRecord, song: SongData, index: Int) -> Bool {
        record.isUtage || record.songId != song.numericId || record.levelIndex != index || record.type != song.type
    }

    static func hasScoreConflict(song: SongData, index: Int, recordsByKey: [String: ProberRecord],
                                 best50: Best50Summary) -> Bool {
        guard !song.isUtage, song.numericId > 0 else { return false }
        let key = chartPlanKey(songId: song.numericId, difficultyIndex: index)
        if let raw = recordsByKey[key], mismatches(raw, song: song, index: index) { return true }
        let bucket: RecommendBucket = song.basicInfo.isNew ? .b15 : .b35
        return bucket.records(in: best50).contains {
            $0.songId == song.numericId && $0.levelIndex == index && mismatches($0, song: song, index: index)
        }
    }

    /// Individual gains may replace the same floor entry. Report progress instead of summing them.
    static func planSummary(_ entries: [PinnedChartEntry], hasScores: Bool) -> String {
        guard hasScores else { return "同步成绩后显示加分空间" }
        let reached = entries.filter(\.isReachedTarget).count
        return "共 \(entries.count) 张 · 已达标 \(reached) 张"
    }

    /// Pyramid tier for a ranked recommendation list: the top 20%
    /// form Tier 1, the next 30% Tier 2, and the remaining 50%
    /// Tier 3, guarded by low-score floors so a hard chart is never
    /// forced into Tier 1 (`score >= 60` required) or Tier 2
    /// (`score >= 45` required). With 30 high-scoring entries this
    /// yields exactly 6 Tier 1 / 9 Tier 2 / 15 Tier 3.
    static func tier(forRank index: Int, totalCount: Int, score: Double) -> RecommendTier {
        guard totalCount > 0 else { return .tier3 }
        let t1Limit = max(1, Int((Double(totalCount) * 0.20).rounded()))
        let t2Limit = max(t1Limit, Int((Double(totalCount) * 0.50).rounded()))
        if index < t1Limit, score >= 60.0 {
            return .tier1
        }
        if index < t2Limit, score >= 45.0 {
            return .tier2
        }
        return .tier3
    }

    /// Non-empty tier groups in strict Tier 1 -> Tier 2 -> Tier 3 order.
    static func groupedByTier(
        _ items: [ScoreRecommendation]
    ) -> [(tier: RecommendTier, items: [ScoreRecommendation])] {
        RecommendTier.allCases.compactMap { tier in
            let group = items.filter { $0.tier == tier }
            return group.isEmpty ? nil : (tier: tier, items: group)
        }
    }

    /// Picks a humane default target from the player's B50 average:
    /// average < 99.7% -> SS+, < 100.25% -> SSS, otherwise SSS+.
    static func defaultTarget(for summary: Best50Summary) -> RecommendTarget {
        let all = summary.b35 + summary.b15
        guard !all.isEmpty else { return .ssp }
        let average = Double(all.reduce(0.0) { $0 + $1.achievements }) / Double(all.count)
        if average < 99.7 { return .ssp }
        if average < 100.25 { return .sss }
        return .sssp
    }

    static func recommend(
        songs: [SongData],
        records: [ProberRecord],
        best50: Best50Summary,
        chartStats: [Int: [ChartStatEntry]],
        diffStats: [String: ChartDiffStat] = [:],
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget,
        minDeltaRa: Int = 1,
        maxDeltaRa: Int = 5,
        playFilter: RecommendPlayFilter = .all,
        excludedKeys: Set<String> = [],
        limit: Int = 30
    ) -> [ScoreRecommendation] {
        recommend(
            songs: songs,
            recordsByKey: indexRecordsByKey(records),
            best50: best50,
            chartStats: chartStats,
            diffStats: diffStats,
            region: region,
            bucket: bucket,
            targetAchievement: targetAchievement,
            minDeltaRa: minDeltaRa,
            maxDeltaRa: maxDeltaRa,
            playFilter: playFilter,
            excludedKeys: excludedKeys,
            limit: limit
        )
    }

    static func recommend(
        songs: [SongData],
        recordsByKey: [String: ProberRecord],
        best50: Best50Summary,
        chartStats: [Int: [ChartStatEntry]],
        diffStats: [String: ChartDiffStat] = [:],
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget,
        minDeltaRa: Int = 1,
        maxDeltaRa: Int = 5,
        playFilter: RecommendPlayFilter = .all,
        excludedKeys: Set<String> = [],
        limit: Int = 30,
        catalogIndex: [Int: SongData]? = nil
    ) -> [ScoreRecommendation] {
        guard limit > 0 else { return [] }

        let songsById = catalogIndex ?? indexSongsById(songs)
        let bucketCtx = makeBucketContext(bucket: bucket, best50: best50)
        let bucketRecords = bucketCtx.records
        let isBucketFull = bucketCtx.isFull

        func resolvedDs(for record: ProberRecord) -> Double? {
            guard !record.isUtage else { return nil }
            if let song = songsById[record.songId] {
                guard !mismatches(record, song: song, index: record.levelIndex) else { return nil }
                if let idx = song.chartArrayIndex(forRecordLevelIndex: record.levelIndex),
                   song.ds.indices.contains(idx), song.ds[idx] > 0 {
                    return song.ds[idx]
                }
            }
            return record.ds > 0 ? record.ds : nil
        }

        // Median constant: current bucket first, then the whole B50, then
        // every played chart (10.5 when nothing has been played yet).
        var medianDsList = bucketRecords.compactMap(resolvedDs)
        if medianDsList.isEmpty {
            medianDsList = (best50.b35 + best50.b15).compactMap(resolvedDs)
        }
        if medianDsList.isEmpty {
            medianDsList = recordsByKey.compactMap { key, record in
                guard key == chartPlanKey(songId: record.songId, difficultyIndex: record.levelIndex) else { return nil }
                return resolvedDs(for: record)
            }
        }
        let medianDs = medianOf(medianDsList) ?? 10.5

        let allowedDifficulties: Set<DifficultyType> = medianDs < 10.0
            ? [.advanced, .expert, .master, .remaster]
            : [.expert, .master, .remaster]

        // Unfilled buckets cannot use a `deltaRa <= 5` lock (any chart adds
        // hundreds over a zero floor), so cap by the median constant band.
        let unfilledCap = min(15.0, medianDs + 0.5)

        var results: [ScoreRecommendation] = []
        results.reserveCapacity(min(limit * 2, 256))

        for song in songs {
            guard !song.isUtage,
                  song.isDisabled != true,
                  song.numericId > 0,
                  song.basicInfo.isNew == (bucket == .b15)
            else { continue }

            for chart in song.resolvedCharts {
                guard allowedDifficulties.contains(chart.difficulty),
                      chart.ds > 0
                else { continue }

                if !isBucketFull && chart.ds > unfilledCap { continue }

                let difficultyIndex = chart.index
                let recordKey = "\(song.numericId)_\(difficultyIndex)"
                // Black-listed charts are dropped before the `limit`
                // truncation, so excluded entries are refilled by the
                // next candidates and the list never shrinks.
                if excludedKeys.contains(chartPlanKey(songId: song.numericId, difficultyIndex: difficultyIndex)) {
                    continue
                }
                let record = recordsByKey[recordKey]
                if bucketCtx.conflicts(key: recordKey, song: song, index: difficultyIndex, raw: record) { continue }

                switch playFilter {
                case .all:
                    break
                case .unplayed:
                    if record != nil { continue }
                case .played:
                    if record == nil { continue }
                }

                if let record, record.achievements >= targetAchievement.rawValue {
                    continue
                }

                let projectedRa = RatingCalculator.singleSongRating(
                    ds: chart.ds,
                    achievement: targetAchievement.rawValue,
                    isAP: false,
                    apBonusEnabled: region.usesAPBonus
                )
                let baselineRa = bucketCtx.baseline(for: recordKey)
                let deltaRa = projectedRa - baselineRa

                if isBucketFull {
                    guard deltaRa >= minDeltaRa, deltaRa <= maxDeltaRa else { continue }
                } else {
                    guard deltaRa >= max(1, minDeltaRa) else { continue }
                }

                // Objective Diving-Fish statistics for this chart.
                let stat = chartStats[song.numericId]?[safe: difficultyIndex]
                let hasEnoughSamples = stat?.cnt.map { $0 >= 100 } ?? true
                let fitDiff = stat?.fitDiff
                let targetPassRate: Double? = hasEnoughSamples
                    ? stat?.passRate(fromRankBucketIndex: targetAchievement.rankBucketIndex)
                    : nil
                let diffStatRate = diffStat(for: chart, in: diffStats)?
                    .passRate(fromRankBucketIndex: targetAchievement.rankBucketIndex)
                let baselineRate = diffStatRate ?? 0.45
                let levelBaselinePassRate: Double? = diffStatRate
                    ?? (targetPassRate != nil ? 0.45 : nil)
                let sampleCount = stat?.cnt.map { Int($0) }
                let stdDev = stat?.stdDev

                // 1. Fit advantage at the same marked constant (0...50).
                let fitScore: Double
                if let fitDiff, fitDiff > 0, hasEnoughSamples {
                    let gap = chart.ds - fitDiff
                    fitScore = min(50.0, max(0.0, 25.0 + gap * 45.0))
                } else {
                    fitScore = 20.0
                }

                // 2. Excess pass rate over the same-level server baseline
                // (0...30), so veteran absolute pass rates are levelled out.
                let excessPassScore: Double
                if let targetPassRate {
                    let excess = targetPassRate - baselineRate
                    excessPassScore = min(30.0, max(0.0, 15.0 + excess * 60.0))
                } else {
                    excessPassScore = 12.0
                }

                // 3. Stability & sample heat (0...12).
                var stabilityScore: Double
                if let stdDev, stdDev > 0 {
                    stabilityScore = min(8.0, max(0.0, (2.6 - stdDev) * 4.0))
                } else {
                    stabilityScore = 4.0
                }
                if let cnt = stat?.cnt {
                    if cnt >= 5000 {
                        stabilityScore += 4.0
                    } else if cnt >= 1000 {
                        stabilityScore += 2.0
                    } else if cnt >= 200 {
                        stabilityScore += 1.0
                    }
                }

                // 4. Gentle progress bonus (0...8) for charts already close
                // to the target, without dominating the objective scores.
                var progressBonus = 0.0
                if let record {
                    let distance = targetAchievement.rawValue - record.achievements
                    if distance <= 1.0 {
                        progressBonus = 6.0
                    } else if distance <= 2.0 {
                        progressBonus = 3.0
                    }
                }

                let score = fitScore + excessPassScore + stabilityScore + progressBonus

                results.append(
                    ScoreRecommendation(
                        song: song,
                        difficulty: chart.difficulty,
                        difficultyIndex: difficultyIndex,
                        ds: chart.ds,
                        projectedRa: projectedRa,
                        baselineRa: baselineRa,
                        deltaRa: deltaRa,
                        record: record,
                        fitDiff: fitDiff,
                        targetPassRate: targetPassRate,
                        levelBaselinePassRate: levelBaselinePassRate,
                        sampleCount: sampleCount,
                        stdDev: stdDev,
                        score: score,
                        fitScore: fitScore,
                        excessPassScore: excessPassScore,
                        stabilityScore: stabilityScore,
                        progressBonus: progressBonus,
                        // Provisional tier: the pyramid tier is stamped
                        // onto the sorted, truncated slice below.
                        tier: .tier3
                    )
                )
            }
        }

        results.sort { lhs, rhs in
            if lhs.score != rhs.score { return lhs.score > rhs.score }
            if lhs.ds != rhs.ds { return lhs.ds < rhs.ds }
            if lhs.deltaRa != rhs.deltaRa { return lhs.deltaRa > rhs.deltaRa }
            if lhs.song.numericId != rhs.song.numericId {
                return lhs.song.numericId < rhs.song.numericId
            }
            return lhs.difficultyIndex < rhs.difficultyIndex
        }
        var top = Array(results.prefix(limit))
        for index in top.indices {
            top[index].tier = tier(forRank: index, totalCount: top.count, score: top[index].score)
        }
        return top
    }

    /// A missing catalog is not evidence that every plan is unavailable.
    /// Check both buckets and include ADVANCED pins from novice recommendations.
    static func unavailableKeys(pinnedKeys: Set<String>, songsById: [Int: SongData]) -> Set<String> {
        guard !songsById.isEmpty else { return [] }
        return pinnedKeys.filter { pinnedSlot($0, songsById: songsById) == nil }
    }

    /// Upgrade a validated legacy pin without guessing the edition or substituting another difficulty.
    static func legacyChart(_ key: String, songsById: [Int: SongData]) -> ChartRef? {
        guard let slot = pinnedSlot(key, songsById: songsById),
              slot.song.isStandardChart(slot.index, requiresConstant: false) else { return nil }
        return ChartRef(song: slot.song, index: slot.index)
    }

    private static func pinnedSlot(_ key: String, songsById: [Int: SongData]) -> (song: SongData, index: Int, ds: Double)? {
        let parts = key.split(separator: "_", omittingEmptySubsequences: false)
        guard parts.count == 2,
              let songId = Int(parts[0]), songId > 0,
              let index = Int(parts[1]), (0...4).contains(index),
              key == chartPlanKey(songId: songId, difficultyIndex: index),
              let song = songsById[songId], song.numericId == songId,
              !song.isUtage, song.isDisabled != true, song.charts.indices.contains(index),
              let ds = song.ds[safe: index], ds.isFinite, ds > 0 else { return nil }
        return (song, index, ds)
    }

    /// Resolves wishlist (pinned) keys against the catalog for one bucket:
    /// only charts whose `isNew` matches the bucket are returned, charts
    /// already at the target sink to the end flagged `isReachedTarget`,
    /// the rest sort by `deltaRa` descending then constant ascending.
    static func resolvePinnedEntries(
        pinnedKeys: Set<String>,
        songs: [SongData],
        records: [ProberRecord],
        best50: Best50Summary,
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget
    ) -> [PinnedChartEntry] {
        resolvePinnedEntries(
            pinnedKeys: pinnedKeys, songsById: indexSongsById(songs), recordsByKey: indexRecordsByKey(records),
            best50: best50, region: region, bucket: bucket, targetAchievement: targetAchievement
        )
    }

    static func resolvePinnedEntries(
        pinnedKeys: Set<String>,
        songsById: [Int: SongData],
        recordsByKey: [String: ProberRecord],
        best50: Best50Summary,
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget
    ) -> [PinnedChartEntry] {
        let bucketCtx = makeBucketContext(bucket: bucket, best50: best50)

        var entries: [PinnedChartEntry] = []
        for key in pinnedKeys {
            guard let (song, difficultyIndex, ds) = pinnedSlot(key, songsById: songsById),
                  song.basicInfo.isNew == (bucket == .b15) else { continue }

            let raw = recordsByKey[key]
            let conflict = bucketCtx.conflicts(key: key, song: song, index: difficultyIndex, raw: raw)
            let record = conflict ? nil : raw
            let isReachedTarget = (record?.achievements ?? -1) >= targetAchievement.rawValue
            let projectedRa = conflict ? 0 : RatingCalculator.singleSongRating(
                ds: ds,
                achievement: targetAchievement.rawValue,
                isAP: false,
                apBonusEnabled: region.usesAPBonus
            )
            let isInBucket = !conflict && bucketCtx.projectedByKey[key] != nil
            let baselineRa = conflict ? 0 : bucketCtx.baseline(for: key)

            entries.append(PinnedChartEntry(
                song: song,
                difficulty: .from(genre: song.basicInfo.genre, index: difficultyIndex),
                difficultyIndex: difficultyIndex,
                ds: ds,
                record: record,
                projectedRa: projectedRa,
                baselineRa: baselineRa,
                deltaRa: projectedRa - baselineRa,
                isReachedTarget: isReachedTarget,
                isInBucket: isInBucket,
                hasScoreConflict: conflict
            ))
        }

        entries.sort { lhs, rhs in
            if lhs.isReachedTarget != rhs.isReachedTarget {
                return !lhs.isReachedTarget
            }
            if !lhs.isReachedTarget, lhs.deltaRa != rhs.deltaRa {
                return lhs.deltaRa > rhs.deltaRa
            }
            if lhs.ds != rhs.ds { return lhs.ds < rhs.ds }
            if lhs.song.numericId != rhs.song.numericId {
                return lhs.song.numericId < rhs.song.numericId
            }
            return lhs.difficultyIndex < rhs.difficultyIndex
        }
        return entries
    }

    /// S...SSS+ milestones evaluated by `pushPotential`, lowest first. The AP
    /// `+1` bonus is intentionally left to the Rating tab.
    static let gainTiers: [(rate: String, label: String, achiTenThousandths: Int)] = [
        ("s", "S", 970_000),
        ("sp", "S+", 980_000),
        ("ss", "SS", 990_000),
        ("ssp", "SS+", 995_000),
        ("sss", "SSS", 1_000_000),
        ("sssp", "SSS+", 1_005_000)
    ]

    /// Expert / Master / Re:MASTER charts that can hold plan marks and be
    /// evaluated for Rating gain. Empty for special charts, disabled songs and
    /// songs without a numeric ID.
    static func planEligibleCharts(for song: SongData) -> [ResolvedChart] {
        guard !song.isUtage, song.isDisabled != true, song.numericId > 0 else { return [] }
        let eligibleDifficulties: Set<DifficultyType> = [.expert, .master, .remaster]
        return song.resolvedCharts.filter {
            $0.ds.isFinite && $0.ds > 0 && eligibleDifficulties.contains($0.difficulty)
        }
    }

    /// Single-chart rating that must be exceeded to raise the Best 50 total:
    /// the chart's own bucket entry when it already counts, otherwise the
    /// bucket floor (0 while the bucket still has free slots).
    static func bucketBaselineRating(
        for song: SongData,
        difficultyIndex: Int,
        best50: Best50Summary
    ) -> Int {
        baselineRecord(for: song, index: difficultyIndex, best50: best50)?.computedRating ?? 0
    }

    private static func baselineRecord(for song: SongData, index: Int, best50: Best50Summary) -> ProberRecord? {
        let bucket: RecommendBucket = song.basicInfo.isNew ? .b15 : .b35
        let rows = bucket.records(in: best50)
        if song.numericId > 0, let own = rows.first(where: { !mismatches($0, song: song, index: index) }) {
            return own
        }
        return rows.count >= bucket.expectedCount ? rows.last : nil
    }

    /// Practice and the queue can also target lower difficulties. They use the same
    /// cached replacement cost and positive milestones as the song comparison.
    static func chartGains(for song: SongData, index: Int, achievement: Double?, best50: Best50Summary,
                           limit: Int = .max) -> [RatingGainTier] {
        guard song.isStandardChart(index) else { return [] }
        let entry = baselineRecord(for: song, index: index, best50: best50)
        if let entry, !(entry.ds > 0 && entry.ds <= 15.9 && entry.achievements > 0 && entry.achievements <= 101) {
            return []
        }
        return milestoneGains(ds: song.ds[index], achievement: achievement,
                              baseline: entry?.computedRating ?? 0, limit: limit)
    }

    /// The baseline already reflects AP. A future grade alone does not promise AP.
    private static func milestoneGains(ds: Double, achievement: Double?, baseline: Int,
                                       limit: Int = .max) -> [RatingGainTier] {
        guard ds > 0, ds <= 15.9, limit > 0 else { return [] }
        if let achievement, !(achievement >= 0 && achievement <= 101) { return [] }
        let current = Int(((achievement ?? 0) * 10_000).rounded())
        let tenths = Int((ds * 10).rounded())
        var result: [RatingGainTier] = []
        for tier in gainTiers where tier.achiTenThousandths > current {
            let projected = RatingCalculator.achievementToRating(levelTenths: tenths,
                                                                 achievementTenThousandths: tier.achiTenThousandths)
            guard projected > baseline else { continue }
            result.append(RatingGainTier(rate: tier.rate, label: tier.label, achiTenThousandths: tier.achiTenThousandths,
                                         projectedRating: projected, gain: projected - baseline))
            if result.count == limit { break }
        }
        return result
    }

    /// Rating push potential of every plan-eligible chart on a song, ordered
    /// from the gentlest constant up (Master > Re:MASTER > Expert on ties).
    /// Each chart keeps only the tiers that would raise the Best 50 total;
    /// charts without any such tier stay listed with empty `tiers`.
    /// Baselines come from `best50`, whose records are already re-projected
    /// onto the active catalog. Returns `nil` when no chart is eligible.
    static func pushPotential(
        for song: SongData,
        records: [ProberRecord],
        best50: Best50Summary
    ) -> PushPotential? {
        pushPotential(for: song, recordsByKey: indexRecordsByKey(records), best50: best50)
    }

    static func pushPotential(
        for song: SongData,
        recordsByKey: [String: ProberRecord],
        best50: Best50Summary
    ) -> PushPotential? {
        let candidates = planEligibleCharts(for: song)
        guard !candidates.isEmpty else { return nil }

        let bucket: RecommendBucket = song.basicInfo.isNew ? .b15 : .b35
        let bucketCtx = makeBucketContext(bucket: bucket, best50: best50)

        let charts = candidates.map { chart -> ChartRatingGain in
            let key = chartPlanKey(songId: song.numericId, difficultyIndex: chart.index)
            let raw = recordsByKey[key]
            if bucketCtx.conflicts(key: key, song: song, index: chart.index, raw: raw) {
                return ChartRatingGain(chart: chart, record: nil, baselineRating: 0, tiers: [], hasScoreConflict: true)
            }
            let record = raw ?? bucketCtx.projectedByKey[key]?.first
            let baseline = bucketCtx.baseline(for: key)
            let tiers = milestoneGains(ds: chart.ds, achievement: record?.achievements, baseline: baseline)
            return ChartRatingGain(chart: chart, record: record, baselineRating: baseline, tiers: tiers, hasScoreConflict: false)
        }
        .sorted { lhs, rhs in
            if lhs.chart.ds != rhs.chart.ds { return lhs.chart.ds < rhs.chart.ds }
            return difficultyTieBreakOrder(lhs.chart.difficulty) < difficultyTieBreakOrder(rhs.chart.difficulty)
        }

        return PushPotential(
            bucket: bucket,
            filledCount: min(bucketCtx.records.count, bucket.expectedCount),
            floorRating: bucketCtx.floorRa,
            charts: charts
        )
    }

    /// Evaluate the whole song even when the selected chart is ineligible or has a conflicting score.
    /// A manual bookmark and a recommendation exclusion never hide a chart's actual gains.
    static func detailComparison(
        for song: SongData, selectedIndex: Int, recordsByKey: [String: ProberRecord],
        best50: Best50Summary, hasScores: Bool, includeAPBonus: Bool,
        excludedKeys: Set<String> = [], markedIndices: Set<Int> = []
    ) -> SongRatingComparison {
        let potential = hasScores ? pushPotential(for: song, recordsByKey: recordsByKey, best50: best50) : nil
        let pushable = potential?.pushable ?? []
        let preferred = pushable.first { item in
            !excludedKeys.contains(chartPlanKey(songId: song.numericId, difficultyIndex: item.chart.index))
        }
        let unscoredCharts = hasScores ? [] : planEligibleCharts(for: song)
        var tierRows: [RatingCalculator.TierRow] = []
        var showB50 = false
        var rows: [SongRatingComparison.Row] = []
        for chart in song.resolvedCharts.reversed() {
            let index = chart.index
            let key = chartPlanKey(songId: song.numericId, difficultyIndex: index)
            let selected = index == selectedIndex
            let gain = potential?.charts.first { $0.chart.index == index }
            let eligible = gain != nil || unscoredCharts.contains { $0.index == index }
            let keep = selected || markedIndices.contains(index) || excludedKeys.contains(key)
            guard eligible || keep else { continue }
            let conflict = hasScores && (gain?.hasScoreConflict ?? hasScoreConflict(
                song: song, index: index, recordsByKey: recordsByKey, best50: best50
            ))
            let scored = hasScores && !conflict && song.numericId > 0
            let record = scored ? gain?.record ?? recordsByKey[key] : nil
            let tiers = Array((gain?.tiers ?? []).prefix(3))
            // Read the optional AP exception from the same table, without adding it to the grade ladder.
            let checkAP = includeAPBonus && scored && eligible && tiers.isEmpty
            var apOnlyGain: Int?
            if (selected || checkAP) && chart.ds.isFinite && chart.ds > 0 {
                let baseline = scored ? gain?.baselineRating ?? bucketBaselineRating(
                    for: song, difficultyIndex: index, best50: best50
                ) : nil
                let table = RatingCalculator.buildTierRows(
                    ds: chart.ds, currentAchievement: record?.achievements, currentIsAP: record?.isAllPerfect == true,
                    b50BaselineRating: baseline, includeAPBonusRow: includeAPBonus
                )
                if selected {
                    tierRows = table
                    showB50 = scored
                }
                if checkAP, let bonus = table.first(where: \.isAPRow)?.b50Gain, bonus > 0 {
                    apOnlyGain = bonus
                }
            }
            guard keep || !tiers.isEmpty || apOnlyGain != nil || !hasScores else { continue }
            rows.append(.init(chart: chart, record: record, eligible: eligible, conflict: conflict,
                              tiers: tiers, apOnlyGain: apOnlyGain))
        }
        return SongRatingComparison(rows: rows, recommendedChartIndex: pushable.count > 1 ? preferred?.chart.index : nil,
                                    tierRows: tierRows, showB50: showB50)
    }

    private static func difficultyTieBreakOrder(_ difficulty: DifficultyType) -> Int {
        switch difficulty {
        case .master: return 0
        case .remaster: return 1
        case .expert: return 2
        default: return 3
        }
    }

    /// Whole-server baseline for a chart's big level. Exact level
    /// strings win first (`"14+"` resolves `diffStats["14+"]`, never
    /// the plain `"14"` baseline, and `"14"` resolves `"14"`), then
    /// the plus variant for plus-range charts, then the level without
    /// `+` and finally the floored big level, so either upstream
    /// keying style resolves without cross-contaminating `+` charts.
    private static func diffStat(
        for chart: ResolvedChart,
        in diffStats: [String: ChartDiffStat]
    ) -> ChartDiffStat? {
        let floorKey = String(Int(chart.ds.rounded(.down)))
        let level = chart.level.trimmingCharacters(in: .whitespacesAndNewlines)
        let levelWithoutPlus = level.hasSuffix("+") ? String(level.dropLast()) : level
        var candidates: [String] = []
        func appendCandidate(_ key: String) {
            guard !key.isEmpty, key != "-", !candidates.contains(key) else { return }
            candidates.append(key)
        }
        // Exact level first: "14+" must hit diffStats["14+"] and
        // "14" must hit diffStats["14"].
        appendCandidate(level)
        // Only plus-range charts (level carries `+`, or the constant
        // itself sits in the `+` half of the big level) may fall back
        // to the `"<floor>+"` key before the plain big level.
        if level.hasSuffix("+") || chart.ds - Double(Int(chart.ds.rounded(.down))) >= 0.5 {
            appendCandidate("\(floorKey)+")
        }
        appendCandidate(levelWithoutPlus)
        appendCandidate(floorKey)
        for key in candidates {
            if let stat = diffStats[key] {
                return stat
            }
        }
        return nil
    }

    private struct BucketContext {
        let records: [ProberRecord]
        let isFull: Bool
        let floorRa: Int
        // Only the cached bucket has the active catalog constants and AP rule.
        let projectedByKey: [String: [ProberRecord]]

        func conflicts(key: String, song: SongData, index: Int, raw: ProberRecord?) -> Bool {
            if let raw, ScoreRecommender.mismatches(raw, song: song, index: index) { return true }
            return projectedByKey[key]?.contains { ScoreRecommender.mismatches($0, song: song, index: index) } == true
        }

        func baseline(for key: String) -> Int {
            projectedByKey[key]?.first?.computedRating ?? floorRa
        }
    }

    private static func makeBucketContext(
        bucket: RecommendBucket,
        best50: Best50Summary
    ) -> BucketContext {
        let bucketRecords = bucket.records(in: best50)
        let isFull = bucketRecords.count >= bucket.expectedCount
        let floorRa = isFull ? (bucketRecords.last?.computedRating ?? 0) : 0
        let projected = Dictionary(grouping: bucketRecords) { chartPlanKey(songId: $0.songId, difficultyIndex: $0.levelIndex) }
        return BucketContext(records: bucketRecords, isFull: isFull, floorRa: floorRa, projectedByKey: projected)
    }

    private static func indexSongsById(_ songs: [SongData]) -> [Int: SongData] {
        Dictionary(
            songs.filter { $0.numericId > 0 }.map { ($0.numericId, $0) },
            uniquingKeysWith: { first, _ in first }
        )
    }

    private static func indexRecordsByKey(_ records: [ProberRecord]) -> [String: ProberRecord] {
        // Keep an incorrectly typed record at an ordinary slot so it can be flagged.
        // Genuine Utage slots are already excluded from every planning surface.
        Dictionary(
            records.map { (chartPlanKey(songId: $0.songId, difficultyIndex: $0.levelIndex), $0) },
            uniquingKeysWith: { first, _ in first }
        )
    }

    private static func medianOf(_ values: [Double]) -> Double? {
        guard !values.isEmpty else { return nil }
        let sorted = values.sorted()
        let mid = sorted.count / 2
        if sorted.count.isMultiple(of: 2) {
            return (sorted[mid - 1] + sorted[mid]) / 2
        }
        return sorted[mid]
    }
}
