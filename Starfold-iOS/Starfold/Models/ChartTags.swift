import Foundation

enum ChartStyle: String, CaseIterable, Hashable, Codable, Sendable {
    case stars, keyboard, stamina, mixed

    var title: String {
        switch self {
        case .stars: "星星谱"
        case .keyboard: "键盘谱"
        case .stamina: "底力谱"
        case .mixed: "综合谱"
        }
    }
}

/// Local, read-only hints. A record slot is the original chart index, even when
/// a picker displays the difficulties in reverse order.
struct ChartTagIndex: Sendable {
    /// A snapshot of the public chart information shown when feedback is opened.
    struct Detail: Hashable, Sendable {
        let title: String
        let identity: String
        let style: ChartStyle?
        let displayTags: [String]
        let accessibilityLabel: String

        var tagText: String { displayTags.isEmpty ? "暂无标签" : displayTags.joined(separator: "、") }
        var summary: String { "《\(title)》\n\(identity)\n\(tagText)" }
    }

    struct Match: Sendable {
        let labels: [String]
        let difficultyLabel: String
        let sourceLabel: String
        let style: ChartStyle?
        let configurations: [String]

        var hasVisibleTags: Bool { style != nil || !configurations.isEmpty }

        /// Keep the badge order and the spoken order identical, without exposing raw calibration labels.
        var displayTags: [String] {
            var seen = Set<String>()
            return ([style?.title].compactMap { $0 } + configurations).filter { seen.insert($0).inserted }
        }

        var accessibilityLabel: String {
            guard hasVisibleTags else { return "" }
            return "\(difficultyLabel) 谱面标签，\(displayTags.joined(separator: "、"))"
        }
    }

    private struct Key: Hashable, Sendable {
        let id: Int
        let index: Int
    }

    private struct Pack: Decodable {
        let version: Int
        let terms: [String: String]
        let charts: [Entry]
        let trials: [TrialEvidence]?
    }

    /// A separately measured MASTER sample. A missing public tag is never evidence of ease.
    struct TrialEvidence: Decodable, Sendable {
        fileprivate let id: Int
        fileprivate let type: String
        fileprivate let title: String
        fileprivate let level: String
        fileprivate let notes: [Int]
        let heads: Int
        let inserted: Int
        let peak: Int

        fileprivate var isValid: Bool {
            id > 0 && ["11", "11+", "12"].contains(level) &&
                ((type == MaimaiConstants.chartTypeSD && notes.count == 4) ||
                 (type == MaimaiConstants.chartTypeDX && notes.count == 5)) &&
                heads >= 8 && inserted >= 0 && Double(inserted) * 100 <= Double(heads) * 8 &&
                (1...18).contains(peak)
        }
    }

    private struct Entry: Decodable, Sendable {
        let id: Int
        let type: String
        let index: Int
        let title: String
        let level: String
        let notes: [Int]
        let tags: [String]
        let reference: Bool?
    }

    private struct Item: Sendable {
        let entry: Entry
        let match: Match
    }

    // v1 stores a level, not an exact constant. Check the corresponding catalog band.
    private static let levels = [
        "11": 11.0..<11.6, "11+": 11.6..<12.0, "12": 12.0..<12.6, "12+": 12.6..<13.0,
        "13": 13.0..<13.6, "13+": 13.6..<14.0, "14": 14.0..<14.6
    ]
    private static let difficulties = [2: "红", 3: "紫", 4: "白"]
    private var items: [Key: Item] = [:]
    private var trials: [Int: TrialEvidence] = [:]

    init() {}

    init(data: Data) throws {
        let pack = try JSONDecoder().decode(Pack.self, from: data)
        guard pack.version == 1 else { return }
        var trialIDs = Set<Int>()
        for trial in pack.trials ?? [] {
            if !trialIDs.insert(trial.id).inserted { trials[trial.id] = nil }
            else if trial.isValid { trials[trial.id] = trial }
        }
        var seen = Set<Key>()
        for entry in pack.charts {
            let key = Key(id: entry.id, index: entry.index)
            // Ambiguous slots are hidden regardless of row order.
            guard seen.insert(key).inserted else {
                items[key] = nil
                if key.index == 3 { trials[key.id] = nil }
                continue
            }
            guard entry.id > 0, let difficulty = Self.difficulties[entry.index],
                  Self.levels[entry.level] != nil,
                  (entry.type == MaimaiConstants.chartTypeSD && entry.notes.count == 4) ||
                  (entry.type == MaimaiConstants.chartTypeDX && entry.notes.count == 5),
                  (1...3).contains(entry.tags.count) else { continue }
            let total = entry.notes.reduce(0.0) { $0 + Double($1) }
            guard entry.notes.allSatisfy({ $0 >= 0 }), total > 0, total <= Double(Int32.max / 3) else { continue }
            let labels = entry.tags.compactMap { pack.terms[$0] }
            let uniqueLabels = Set(labels)
            guard uniqueLabels.count == entry.tags.count,
                  labels.allSatisfy({ !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) else { continue }
            items[key] = Item(entry: entry, match: Match(
                labels: labels,
                difficultyLabel: "\(difficulty) \(entry.level)",
                sourceLabel: entry.reference == true ? "参考谱例" : "自动识别",
                style: Self.classify(entry, labels: uniqueLabels, total: Int(total)),
                configurations: labels.filter(Self.publicConfigurations.contains)
            ))
        }
    }

    private static let hits: Set<String> = [
        "交互", "长交互", "轴交互", "三角交互", "纵连", "子弹", "散点", "连续双押", "单双押"
    ]
    private static let sweeps: Set<String> = ["扫键", "转圈", "单侧扫", "往返扫", "双押接扫", "如龙"]
    private static let slides: Set<String> = ["错位", "穿心", "一笔画"]
    private static let touches: Set<String> = ["触屏扫", "触屏散点", "发牌"]
    // Keep unreviewed terms and broad tendencies in labels only.
    private static let publicConfigurations = hits.union(sweeps).union(slides).union(touches).union([
        "定拍", "跳拍", "大位移", "爆发", "绝赞段"
    ])

    // Configuration tags and separately measured trial charts have a wider scope than styles.
    private static let styleLevels: Set<String> = ["11+", "12", "12+", "13", "13+"]

    private static func classify(_ entry: Entry, labels: Set<String>, total: Int) -> ChartStyle? {
        guard entry.index == DifficultyType.master.rawValue, styleLevels.contains(entry.level) else { return nil }
        let tap = entry.notes[0], slide = entry.notes[2]
        let touch = entry.notes.count == 5 ? entry.notes[3] : 0
        let key = labels.contains("键盘"), star = labels.contains("星星")
        guard !(star && (key || slide == 0)) else { return nil }

        let hitCount = labels.intersection(hits).count
        let sweep = !labels.isDisjoint(with: sweeps)
        let hasKeys = key || hitCount > 0 || sweep
        let tapHeavy = tap * 5 >= total * 3
        // The v1 keyboard 90th percentile and star 10th percentile are both near 10% slides.
        // A few isolated slides cannot establish a sustained focus, even at a high percentage.
        let slideFocus = slide >= 8 && !labels.isDisjoint(with: slides) && (entry.reference == true || slide * 10 >= total)
        let touchFocus = touch * 10 >= total && !labels.isDisjoint(with: touches)
        if hasKeys && tapHeavy && (touchFocus || slideFocus || (star && hitCount > 0 && sweep)) {
            return .mixed
        }
        if star || slideFocus { return .stars }

        // Reviewed stamina charts can be demanding even with many slides.
        if entry.reference == true && labels.contains("底力") && (hitCount > 0 || sweep) { return .stamina }
        guard hasKeys, slide * 10 <= total, tapHeavy else { return nil }
        let load = !labels.isDisjoint(with: ["底力", "体力"])
        let strain = !labels.isDisjoint(with: ["长交互", "大位移", "爆发"])
        // Without an explicit load tag, require an upper-decile tap count as well as a taxing pattern.
        if (load && (tap >= 600 || strain)) || (strain && tap >= 700) { return .stamina }
        if key || hitCount > 1 || (hitCount > 0 && (sweep || load || strain)) { return .keyboard }
        return nil
    }

    func trial(song: SongData) -> TrialEvidence? {
        guard !song.isUtage, song.isDisabled != true, let trial = trials[song.numericId],
              trial.type == song.type, trial.title == song.title, song.level[safe: 3] == trial.level,
              song.charts[safe: 3]?.notes == trial.notes else { return nil }
        return trial
    }

    /// Check the unfiltered score before a mismatched edition can be mistaken for an empty slot.
    func lookup(song: SongData, index: Int, rawRecord: ProberRecord?, conflict: Bool) -> Match? {
        guard !conflict else { return nil }
        return lookup(song: song, index: index, expectedType: rawRecord?.type)
    }

    /// Feedback is available on valid charts outside the tag pack's coverage, too.
    func detail(song: SongData, index: Int, rawRecord: ProberRecord?, conflict: Bool) -> Detail? {
        guard !conflict, song.isStandardChart(index, requiresConstant: false),
              let level = song.level[safe: index], level != "ALL", MaimaiConstants.allLevels.contains(level) else { return nil }
        if let rawRecord, rawRecord.isUtage || rawRecord.songId != song.numericId ||
            rawRecord.levelIndex != index || rawRecord.type != song.type {
            return nil
        }
        let match = lookup(song: song, index: index, expectedType: rawRecord?.type)
        let difficulty = DifficultyType.from(genre: song.basicInfo.genre, index: index).shortName
        let chart = "\(difficulty) \(level)"
        let spoken = match?.accessibilityLabel ?? ""
        return Detail(title: song.title, identity: "\(song.type) \(chart)（ID \(song.numericId)）",
                      style: match?.style, displayTags: match?.displayTags ?? [],
                      accessibilityLabel: spoken.isEmpty ? "\(chart) 谱面标签，暂无标签" : spoken)
    }

    func lookup(song: SongData?, index: Int, expectedType: String? = nil) -> Match? {
        guard !items.isEmpty, let song, song.isStandardChart(index),
              let item = items[Key(id: song.numericId, index: index)],
              Self.levels[item.entry.level]?.contains(song.ds[index]) == true,
              expectedType == nil || expectedType == song.type,
              item.entry.type == song.type, item.entry.title == song.title,
              song.level[safe: index] == item.entry.level,
              song.charts[safe: index]?.notes == item.entry.notes else { return nil }
        return item.match
    }

    static func loadBundled() async -> ChartTagIndex {
        guard let url = Bundle.main.url(forResource: "chart_tags_v1", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let index = try? ChartTagIndex(data: data) else { return ChartTagIndex() }
        return index
    }
}
