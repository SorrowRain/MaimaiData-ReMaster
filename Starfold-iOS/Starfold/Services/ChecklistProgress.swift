import SwiftUI

/// One immutable projection drives the Rating card, its suggested chart and every detail filter.
struct ChecklistProgress: Sendable {
    struct PlateBucket: Identifiable, Sendable {
        let id: String
        let level: String
        let songs: [SongData]
    }

    /// The saved goal always opens on its primary range. Other ranges are local to this visit.
    enum PlateSelection: Hashable, Sendable {
        case primary, all, single(DifficultyType)

        var difficulty: DifficultyType? {
            if case let .single(value) = self { return value }
            return nil
        }

        var title: String {
            switch self {
            case .primary: "紫白谱"
            case .all: "全部难度"
            case .single(let value): value.shortName
            }
        }
    }

    /// The tool and the goal use the same groups. Collect all requested difficulties in
    /// one catalog pass, then sort only within each level for display.
    struct PlateCharts: Sendable {
        let difficulties: [DifficultyType]
        let buckets: [DifficultyType: [PlateBucket]]
        private let regularCount: Int
        private let whiteCount: Int
        let includesRemaster: Bool
        var hasPrimaryCharts: Bool { buckets[.master]?.isEmpty == false || includesRemaster }

        func requiredCount(for selection: PlateSelection) -> Int {
            switch selection {
            case .primary: regularCount + whiteCount
            case .all: regularCount * 4 + whiteCount
            case .single(let difficulty): difficulty == .remaster ? whiteCount : regularCount
            }
        }

        func selectedDifficulties(_ selection: PlateSelection) -> [DifficultyType] {
            switch selection {
            case .primary: difficulties.filter { $0 == .master || $0 == .remaster }
            case .all: difficulties
            case .single(let difficulty): [difficulty]
            }
        }

        init(scope: PlateCheckScope, songs: [SongData], allDifficulties: Bool) {
            var requested: [DifficultyType] = scope.supportsRemaster ? [.remaster, .master] : [.master]
            if allDifficulties { requested += [.expert, .advanced, .basic] }
            difficulties = requested

            var retired = Set<Int>()
            var levels: [DifficultyType: [String: [SongData]]] = [:]
            for song in songs {
                if song.isDisabled == true || song.isUtage {
                    retired.insert(song.numericId)
                    continue
                }
                for difficulty in requested where scope.contains(song, difficulty: difficulty) {
                    let level = song.level[safe: difficulty.rawValue] ?? "?"
                    levels[difficulty, default: [:]][level, default: []].append(song)
                }
            }

            var grouped: [DifficultyType: [PlateBucket]] = [:]
            for difficulty in requested {
                let index = difficulty.rawValue
                let byLevel = levels[difficulty] ?? [:]
                let ordered = byLevel.keys.sorted { MaimaiConstants.levelSortOrder($0) > MaimaiConstants.levelSortOrder($1) }
                grouped[difficulty] = ordered.map { level in
                    let charts = (byLevel[level] ?? []).sorted { ($0.ds[safe: index] ?? 0) > ($1.ds[safe: index] ?? 0) }
                    return PlateBucket(id: "\(scope.id)_\(index)_\(level)", level: level, songs: charts)
                }
            }
            buckets = grouped
            // A missing official requirement stays unknown. Version rules only count matched charts.
            if case let .explicitIds(base, white) = scope.rule {
                regularCount = base.count - retired.lazy.filter(base.contains).count
                whiteCount = white.count - retired.lazy.filter(white.contains).count
                includesRemaster = whiteCount > 0
            } else {
                regularCount = 0
                whiteCount = 0
                includesRemaster = grouped[.remaster]?.isEmpty == false
            }
        }
    }

    struct Item: Identifiable, Sendable {
        let song: SongData
        let index: Int
        let record: ProberRecord?
        let isUnknown: Bool
        let isNew: Bool
        var id: String { "\(song.id)_\(index)" }
    }

    struct Group: Identifiable, Sendable {
        let id: String
        let title: String
        let items: [Item]
    }

    let title: String
    let range: ChecklistRange
    var rangeLabel: String { range.rawValue }
    var completionText: String { range.completionText }
    let completed: Int
    /// Includes unknowns, even official requirements for which no jacket can be displayed.
    let total: Int
    let unknown: Int
    let missingCharts: Int
    let newlyCompleted: Int
    let needsBadgeSync: Bool
    let unavailable: String?
    // The cover needs only the best row. Sort the complete pool once when building a practice deck.
    // RatingLineup applies the current queue on a batch change and can restore a removed bookmark.
    private let candidates: [Candidate]
    var arcadePicks: [ChartRef] { candidates.sorted { $0.precedes($1) }.map(\.chart) }
    let suggestion: ChartRef?
    let groups: [Group]
    let remainingGroups: [Group]
    let recentGroups: [Group]
    /// All four cells use the unfiltered chart set, including missing requirements in the denominator.
    var stats: ChecklistStats {
        let records = groups.lazy.flatMap(\.items).compactMap { $0.isUnknown ? nil : $0.record }
        return ChecklistStats(records: records, totalCount: total)
    }

    var canFilter: Bool { unavailable == nil && !groups.isEmpty }
    var remaining: Int { total - completed - unknown }
    var isComplete: Bool { unavailable == nil && total > 0 && completed == total && unknown == 0 }

    enum Filter: String, CaseIterable {
        case remaining = "只看剩余"
        case all = "全部"
        case recent = "新达成"
    }

    func groups(for filter: Filter) -> [Group] {
        switch filter {
        case .remaining: remainingGroups
        case .all: groups
        case .recent: recentGroups
        }
    }

    var tableNote: String? {
        if let unavailable, total > 0 { return unavailable }
        return note
    }

    func tableFilter(_ selected: Filter) -> Filter {
        guard canFilter else { return .all }
        return selected == .recent && newlyCompleted == 0 ? .remaining : selected
    }

    var statusText: String {
        if let unavailable { return unavailable }
        if isComplete { return completionText }
        if unknown > 0 && remaining == 0 { return "待确认 \(unknown) 张" }
        if unknown > 0 { return "剩余 \(remaining) 张 · 待确认 \(unknown) 张" }
        return "剩余 \(remaining) 张"
    }

    var note: String? {
        var lines: [String] = []
        if missingCharts > 0 { lines.append("曲库缺少 \(missingCharts) 张要求谱面，已计入待确认。") }
        if unavailable == nil && unknown > missingCharts { lines.append("部分谱面无法匹配成绩，已计入待确认。") }
        if needsBadgeSync { lines.append("快速同步沿用本地徽章。请完整同步以确认新徽章。") }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    /// Keep only the chart identity and ranking values, not a second copy of every song and score.
    private struct Candidate: Sendable {
        let chart: ChartRef
        let songID: Int
        let progress: Double
        let ds: Double

        init?(_ row: Item, key: String, mode: CheckDisplayMode, input: RatingInput) {
            let song = row.song
            guard !input.excluded.contains(key), song.isStandardChart(row.index) else { return nil }
            chart = ChartRef(song: song, index: row.index)
            songID = song.numericId
            ds = song.ds[row.index]
            if let record = row.record {
                switch mode {
                case .sss, .clear: progress = record.achievements.isFinite ? record.achievements : -1
                case .fc: progress = 0
                case .ap: progress = Double(ScoreSyncEngine.fcRank(record.fc))
                case .fsd: progress = Double(ScoreSyncEngine.fsRank(record.fs))
                }
            } else {
                progress = -1
            }
        }

        func precedes(_ other: Self) -> Bool {
            if progress != other.progress { return progress > other.progress }
            if ds != other.ds { return ds < other.ds }
            if songID != other.songID { return songID < other.songID }
            return chart.index < other.chart.index
        }
    }

    static func project(goal: ChecklistGoal, input: RatingInput, allDifficulties: Bool = false) -> ChecklistProgress {
        let scope = goal.resolve(in: input.scopes, region: input.region)
        let plate = scope.flatMap { scope -> PlateCharts? in
            guard input.catalogReady, goal.supports(scope) else { return nil }
            return PlateCharts(scope: scope, songs: input.songs, allDifficulties: allDifficulties)
        }
        return build(goal: goal, input: input, scope: scope, plate: plate, selection: allDifficulties ? .all : .primary,
                     tool: false, recommend: true)
    }

    /// Reuse the full plate cache while browsing. The regular tool keeps its original local record lookup.
    static func table(goal: ChecklistGoal, input: RatingInput, plate: PlateCharts? = nil,
                      selection: PlateSelection = .primary, tool: Bool = false) -> ChecklistProgress {
        let scope = goal.resolve(in: input.scopes, region: input.region)
        return build(goal: goal, input: input, scope: scope, plate: plate, selection: selection, tool: tool, recommend: false)
    }

    private static func build(goal: ChecklistGoal, input: RatingInput, scope: PlateCheckScope?,
                              plate: PlateCharts?, selection: PlateSelection, tool: Bool, recommend: Bool) -> ChecklistProgress {
        let primary = goal.primaryRange(hasRemaster: plate?.includesRemaster == true)
        let range: ChecklistRange = goal.isPlate && selection == .all ? .all : primary
        let title = goal.title(for: scope, range: range)
        func unavailable(_ reason: String) -> ChecklistProgress {
            ChecklistProgress(title: title, range: range, completed: 0, total: 0, unknown: 0, missingCharts: 0,
                              newlyCompleted: 0, needsBadgeSync: false, unavailable: reason, candidates: [],
                              suggestion: nil,
                              groups: [], remainingGroups: [], recentGroups: [])
        }
        guard input.catalogReady else { return unavailable("当前区服曲库未就绪") }

        let mode = goal.mode
        let needsBadgeSync = input.hasScores && input.isQuickSync && mode != .sss && mode != .clear
        var groups: [Group] = []
        var remaining: [Group] = []
        var recent: [Group] = []
        var candidates: [Candidate] = []
        var bestCandidate: Candidate?
        var visible = 0
        var completed = 0
        var unknown = 0
        var newlyCompleted = 0

        // Resolve each chart once. Unknown charts belong only to the full list and the denominator.
        func appendGroup<T>(id: String, title: String, charts: [T], chart: (T) -> (SongData, Int)) {
            guard !charts.isEmpty else { return }
            var items: [Item] = []
            items.reserveCapacity(charts.count)
            var pending: [Item] = []
            var gained: [Item] = []
            for source in charts {
                let (song, index) = chart(source)
                let key = ScoreRecommender.chartPlanKey(songId: song.numericId, difficultyIndex: index)
                let record = tool ? (song.numericId > 0 ? input.recordsByKey[key] : nil) : input.record(song: song, index: index)
                let isUnknown = !tool && (!input.hasScores || (record == nil &&
                    (input.recordsByKey[key] != nil || !song.isStandardChart(index, requiresConstant: false))))
                let done = !isUnknown && mode.isCompleted(record)
                let isNew: Bool
                if done, !needsBadgeSync, let previous = input.previousRecords {
                    let old = previous[key]
                    let matches = old.map {
                        $0.songId == song.numericId && $0.levelIndex == index && $0.type == song.type
                    } ?? true
                    isNew = matches && !mode.isCompleted(old)
                } else {
                    isNew = false
                }
                let row = Item(song: song, index: index, record: record, isUnknown: isUnknown, isNew: isNew)
                items.append(row)
                if isUnknown {
                    unknown += 1
                } else if done {
                    completed += 1
                    if isNew { gained.append(row) }
                } else {
                    pending.append(row)
                    if recommend, let candidate = Candidate(row, key: key, mode: mode, input: input) {
                        candidates.append(candidate)
                        if bestCandidate.map({ candidate.precedes($0) }) ?? true {
                            bestCandidate = candidate
                        }
                    }
                }
            }
            visible += items.count
            groups.append(Group(id: id, title: title, items: items))
            if !pending.isEmpty { remaining.append(Group(id: id, title: title, items: pending)) }
            if !gained.isEmpty {
                newlyCompleted += gained.count
                recent.append(Group(id: id, title: title, items: gained))
            }
        }

        if goal.isPlate {
            guard scope != nil else { return unavailable("当前曲库未找到此牌子") }
            guard let plate else { return unavailable("此牌子没有对应的达成条件") }
            let selected = plate.selectedDifficulties(selection)
            for difficulty in selected {
                for bucket in plate.buckets[difficulty] ?? [] {
                    let label = !recommend && selected.count == 1 ? "Level \(bucket.level)" : "\(difficulty.shortName) · \(bucket.level)"
                    appendGroup(id: bucket.id, title: label, charts: bucket.songs) {
                        ($0, difficulty.rawValue)
                    }
                }
            }
        } else {
            guard mode != .clear else { return unavailable("此等级没有对应的达成条件") }
            for bucket in input.levelBuckets[goal.key] ?? [] {
                appendGroup(id: String(bucket.id), title: String(format: "定数 %.1f", bucket.ds), charts: bucket.items) {
                    ($0.song, $0.chart.index)
                }
            }
        }

        let missing = tool ? 0 : max(0, (plate?.requiredCount(for: selection) ?? 0) - visible)
        guard visible + missing > 0 else { return unavailable("当前曲库没有匹配谱面") }
        return ChecklistProgress(
            title: title, range: range, completed: completed, total: visible + missing,
            unknown: unknown + missing, missingCharts: missing, newlyCompleted: newlyCompleted, needsBadgeSync: needsBadgeSync,
            unavailable: tool || input.hasScores ? nil : "同步成绩后可确认进度",
            candidates: candidates, suggestion: bestCandidate?.chart,
            groups: groups, remainingGroups: remaining, recentGroups: recent
        )
    }
}

extension DataStore {
    func checklistFilter(tool: Bool, local: Binding<ChecklistProgress.Filter>,
                         progress: ChecklistProgress) -> Binding<ChecklistProgress.Filter> {
        Binding(
            get: {
                let selected = tool ? (self.checklistOnlyUnfinished ? .remaining : .all) : local.wrappedValue
                return progress.tableFilter(selected)
            },
            set: { next in
                if tool { self.checklistOnlyUnfinished = next == .remaining }
                else { local.wrappedValue = next }
            }
        )
    }

    /// The regular tool is available to guests and uses its existing records independently of Rating.
    func checklistInput(tool: Bool) -> RatingInput {
        if !tool { return ratingInput }
        return RatingInput(recordsByKey: recordsByKey, region: serverRegion,
                           levelBuckets: levelCheckBuckets, scopes: activePlateScopes)
    }
}
