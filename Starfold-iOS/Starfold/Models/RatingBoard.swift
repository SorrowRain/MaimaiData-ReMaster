import Foundation

/// A bookmark belongs to one chart. Neither the jacket ID nor the title alone identifies it.
struct ChartRef: Codable, Hashable, Sendable {
    let songID: String
    let type: String
    let index: Int
    let title: String

    init(song: SongData, index: Int) {
        self.songID = song.id
        self.type = song.type
        self.index = index
        self.title = song.title
    }

    fileprivate var legacySlot: String? {
        Int(songID).map { ScoreRecommender.chartPlanKey(songId: $0, difficultyIndex: index) }
    }

    func resolve(in input: RatingInput) -> SongData? {
        guard input.catalogReady, (0...4).contains(index) else { return nil }
        let match = Int(songID).flatMap { input.songsById[$0] } ?? input.songs.first { $0.id == songID }
        guard let match, match.id == songID, match.type == type, match.title == title,
              match.isStandardChart(index, requiresConstant: false) else { return nil }
        return match
    }
}

/// Only the choice is durable. All thresholds, gaps and gains come from the live snapshot.
enum PlayIntent: Equatable, Sendable {
    case goal(CheckDisplayMode)
    case dx(Int)
    case grade(String)
    case pushGrade(String)
    case practice

    fileprivate var token: String {
        switch self {
        case .goal(let mode): "goal:\(mode.title)"
        case .dx(let stars): "dx:\(stars)"
        case .grade(let label): "grade:\(label)"
        case .pushGrade(let label): "pushGrade:\(label)"
        case .practice: "practice"
        }
    }

    fileprivate static let supported: [String: PlayIntent] = {
        var choices: [PlayIntent] = [.practice, .dx(4), .dx(5), .pushGrade(CheckDisplayMode.ap.title),
                                     .grade(RecommendTarget.sss.label), .grade(RecommendTarget.sssp.label)]
        choices += CheckDisplayMode.allCases.map(PlayIntent.goal)
        choices += ScoreRecommender.gainTiers.map { .pushGrade($0.label) }
        return Dictionary(uniqueKeysWithValues: choices.map { ($0.token, $0) })
    }()
}

/// A manual list keeps exact chart identities, newest first. Legacy pins have only
/// a numeric slot. Keep unresolved slots separate until a catalogue can bind them.
struct PlayQueue: Codable, Equatable, Sendable {
    private(set) var charts: [ChartRef] = []
    private(set) var unresolved: Set<String> = []
    private var intents: [ChartRef: PlayIntent] = [:]

    init(charts: [ChartRef] = [], unresolved: Set<String> = []) {
        var seen = Set<ChartRef>()
        self.charts = charts.filter { seen.insert($0).inserted }
        self.unresolved = unresolved
    }

    private enum CodingKeys: String, CodingKey { case charts, unresolved, intents }
    private struct SavedIntent: Codable {
        let chart: ChartRef
        let intent: String
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(charts: try values.decodeIfPresent([ChartRef].self, forKey: .charts) ?? [],
                  unresolved: try values.decodeIfPresent(Set<String>.self, forKey: .unresolved) ?? [])
        // Each optional annotation fails independently. Unknown targets never erase the queue.
        guard var stored = try? values.nestedUnkeyedContainer(forKey: .intents) else { return }
        let saved = Set(charts)
        while !stored.isAtEnd {
            guard let item = try? stored.superDecoder() else { break }
            guard let value = try? SavedIntent(from: item), saved.contains(value.chart),
                  intents[value.chart] == nil, let intent = PlayIntent.supported[value.intent] else { continue }
            intents[value.chart] = intent
        }
    }

    func encode(to encoder: Encoder) throws {
        var values = encoder.container(keyedBy: CodingKeys.self)
        try values.encode(charts, forKey: .charts)
        try values.encode(unresolved, forKey: .unresolved)
        if !intents.isEmpty {
            let stored = charts.compactMap { chart in
                intents[chart].map { SavedIntent(chart: chart, intent: $0.token) }
            }
            try values.encode(stored, forKey: .intents)
        }
    }

    func intent(for chart: ChartRef) -> PlayIntent? { intents[chart] }

    var isEmpty: Bool { charts.isEmpty && unresolved.isEmpty }
    var count: Int { charts.count + unresolved.count }

    mutating func set(_ selected: Bool, chart: ChartRef, intent: PlayIntent? = nil) {
        if let key = chart.legacySlot { unresolved.remove(key) }
        if selected {
            guard !charts.contains(chart) else { return }
            charts.insert(chart, at: 0)
            intents[chart] = intent.flatMap { PlayIntent.supported[$0.token] }
        } else {
            charts.removeAll { $0 == chart }
            intents.removeValue(forKey: chart)
        }
    }

    mutating func removeUnresolved(_ key: String) {
        unresolved.remove(key)
    }

    mutating func merge(_ other: PlayQueue) {
        var seen = Set(charts)
        charts.append(contentsOf: other.charts.filter { seen.insert($0).inserted })
        intents.merge(other.intents) { existing, _ in existing }
        bind(other.unresolved, songsById: [:])
    }

    mutating func bind(_ keys: Set<String>, songsById: [Int: SongData]) {
        unresolved.formUnion(keys)
        guard !unresolved.isEmpty else { return }
        // A saved chart is more precise than its old numeric pin, even while the catalog is offline.
        unresolved.subtract(charts.compactMap(\.legacySlot))
        guard !unresolved.isEmpty, !songsById.isEmpty else { return }
        var seen = Set(charts)
        // The old plan was a set; its original order cannot be reconstructed.
        for key in unresolved.sorted() {
            guard let chart = ScoreRecommender.legacyChart(key, songsById: songsById) else { continue }
            unresolved.remove(key)
            if seen.insert(chart).inserted { charts.append(chart) }
        }
    }
}

/// Only explicit choices persist. Scores, artwork and derived progress stay in the store.
struct RatingBoard: Codable, Equatable, Sendable {
    var checklists: [ChecklistGoal] = []
    var practice: PracticeQuery?
    var next: ChartRef? // decode the original single selection
    private(set) var playQueue: PlayQueue?

    var waiting: PlayQueue {
        if let playQueue { return playQueue }
        return PlayQueue(charts: next.map { [$0] } ?? [])
    }

    mutating func setWaiting(_ value: PlayQueue) {
        next = nil
        playQueue = value.isEmpty ? nil : value
    }
    // Previous demos saved one selection for the entire board.
    private(set) var selectedID: String?
    private(set) var selectedIDs: [RatingWidgetKind: String]?
    private(set) var dashboard: RatingWidgetLayout?

    var layout: RatingWidgetLayout {
        get { dashboard ?? .standard }
        set { dashboard = newValue == .standard ? nil : newValue }
    }

    // Compare what the page shows, so a default layout never blocks empty-board pruning.
    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.checklists == rhs.checklists && lhs.practice == rhs.practice &&
        lhs.next == rhs.next && lhs.playQueue == rhs.playQueue &&
        lhs.selectedID == rhs.selectedID && (lhs.selectedIDs ?? [:]) == (rhs.selectedIDs ?? [:]) &&
        lhs.layout == rhs.layout
    }


    var selections: [RatingWidgetKind: String] {
        var pages = selectedIDs ?? [:]
        if let goal = checklists.first(where: { $0.id == selectedID }), pages[goal.widget] == nil {
            pages[goal.widget] = goal.id
        }
        return pages
    }

    mutating func select(_ id: String) {
        guard let goal = checklists.first(where: { $0.id == id }) else { return }
        var pages = selections
        pages[goal.widget] = id
        selectedIDs = pages
        selectedID = nil
    }

    mutating func removeChecklist(_ goal: ChecklistGoal) {
        var pages = selections
        checklists.removeAll { $0 == goal }
        if pages[goal.widget] == goal.id { pages[goal.widget] = nil }
        selectedIDs = pages.isEmpty ? nil : pages
        selectedID = nil
    }
}

extension ChecklistGoal {
    var widget: RatingWidgetKind { isPlate ? .plate : .level }
}

/// Immutable snapshots are passed by value to the background projectors. In particular,
/// never build, re-sort or decorate a second Best50 to draw a module.
struct RatingInput: Sendable {
    var songs: [SongData] = []
    var songsById: [Int: SongData] = [:]
    var recordsByKey: [String: ProberRecord] = [:]
    var previousRecords: [String: ProberRecord]?
    var region: MaimaiConstants.ServerRegion = .cn
    var levelBuckets: [String: [LevelCheckDSBucket]] = [:]
    var scopes: [PlateCheckScope] = []
    var best50 = Best50Summary(b35: [], b15: [])
    var tags = ChartTagIndex()
    var excluded: Set<String> = []
    var hasScores = false
    var catalogReady = true
    var isQuickSync = false
    var comparisonRevision: Int?
    var queued: Set<ChartRef> = []

    func record(song: SongData, index: Int) -> ProberRecord? {
        guard hasScores, catalogReady,
              song.isStandardChart(index, requiresConstant: false),
              let record = recordsByKey["\(song.numericId)_\(index)"],
              record.songId == song.numericId, record.levelIndex == index,
              record.type == song.type else { return nil }
        return record
    }
}
