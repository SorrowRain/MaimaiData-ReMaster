import Foundation

enum RatingWidgetAction {
    case tool(RatingShortcut)
    case distance(RatingDistances.Target)
    case best(Int)
    case practice(PracticeQuery?)
    case checklist(String)
    case song(ChartRef)
}

@MainActor
extension DataStore {
    func ratingQuery(input: RatingInput) -> RatingDeckQuery {
        RatingDeckQuery(scope: ratingScope, revision: ratingRevision, board: ratingBoard, input: input,
                        catalogRevision: catalogRevision)
    }
}

extension RatingBoard {
    func activeWidgets(hasNear: Bool = false) -> Set<RatingWidgetKind> {
        var result = Set<RatingWidgetKind>()
        if !waiting.isEmpty { result.insert(.next) }
        for goal in checklists { result.insert(goal.isPlate ? .plate : .level) }
        if hasNear { result.insert(.near) }
        return result
    }

    /// The editor must be able to restore a hidden goal even when its progress is unavailable.
    func widgetGroups(input: RatingInput) -> RatingWidgetGroups {
        var groups: RatingWidgetGroups = [:]
        for goal in checklists {
            let plate = goal.resolve(in: input.scopes, region: input.region)
            let title = goal.shortTitle(for: plate)
            groups[goal.isPlate ? .plate : .level, default: []].append(.init(id: goal.id, title: title))
        }
        return groups
    }
}

/// Visuals and labels share the same source of truth as the full checklist, including missing charts.
struct RatingCheckTile: Sendable {
    /// A catalog refresh may correct the remaining count without a new score submission.
    struct Completion: Equatable, Sendable {
        let complete: Bool
        let comparison: Int?
        let hasNewResults: Bool

        func justCompleted(after previous: Self) -> Bool {
            !previous.complete && complete && hasNewResults && comparison != nil && comparison != previous.comparison
        }
    }

    let completion: Completion
    let headline: String
    let subtitle: String?
    let asset: String?
    let completed: Int
    let total: Int

    init(goal: ChecklistGoal, progress: ChecklistProgress, input: RatingInput) {
        let plate = goal.resolve(in: input.scopes, region: input.region)
        asset = plate?.versionAsset
        headline = goal.isPlate ? goal.shortTitle(for: plate) : "LV \(goal.key)"
        let suffix = " · " + goal.mode.title
        let qualifier = headline.hasSuffix(suffix) ? "" : "  \(goal.mode.title)"
        subtitle = goal.isPlate ? progress.rangeLabel + qualifier : goal.mode.title
        completion = Completion(complete: progress.isComplete, comparison: input.comparisonRevision,
                                hasNewResults: progress.newlyCompleted > 0)
        completed = progress.completed
        total = progress.total
    }
}

extension RatingCard.Kind {
    var widget: RatingWidgetKind {
        switch self {
        case .plate: .plate
        case .level: .level
        }
    }
}

struct RatingTile: Identifiable, Sendable {
    let kind: RatingWidgetKind
    let cards: [RatingCard]
    var id: String { kind.rawValue }
    var pagesGoals: Bool { kind.section == .goals && cards.count > 1 }

    struct GoalHeader: Sendable {
        let titles: [String]
        let includesMode: Bool

        /// A full-width card can show two titles side by side when both fit.
        func allowsTabs(wide: Bool) -> Bool { wide && titles.count == 2 }

        /// Keep each badge intact when a compound name needs a second line.
        func wrappedTitle(at index: Int) -> String {
            titles[index].replacingOccurrences(of: " / ", with: "\n")
        }
    }

    /// If a level has several conditions, move the mode into every title in this
    /// group. All pages then have the same number of lines as the player swipes.
    var goalHeader: GoalHeader {
        let names = cards.map { $0.check?.headline ?? $0.title }
        guard kind == .level, Set(names).count != names.count else {
            return GoalHeader(titles: names, includesMode: false)
        }
        let titles = zip(cards, names).map { card, name in
            card.check?.subtitle.map { "\(name) \($0)" } ?? name
        }
        return GoalHeader(titles: titles, includesMode: true)
    }
}

struct RatingTileRow: Identifiable, Sendable {
    let first: RatingTile
    var second: RatingTile?
    var id: String { first.id + "#" + (second?.id ?? "") }

    /// Pack adjacent widgets without changing their order or splitting a group of goals.
    static func make(kinds: [RatingWidgetKind], cards: [RatingCard], singleColumn: Bool,
                     layout: RatingWidgetLayout = .standard) -> [Self] {
        let groups = Dictionary(grouping: cards.filter { layout.shows($0.id) }, by: { $0.kind.widget })
        func compact(_ tile: RatingTile) -> Bool {
            tile.kind.canShareRow && !layout.occupiesRow(tile.kind)
        }
        var rows: [Self] = []
        var seen = Set<RatingWidgetKind>()
        let tiles = kinds.compactMap { kind -> RatingTile? in
            guard seen.insert(kind).inserted else { return nil }
            return RatingTile(kind: kind, cards: groups[kind] ?? [])
        }
        for (index, tile) in tiles.enumerated() {
            // Automatic order keeps trends with changes and plates with levels. A sorted page may mix them.
            if !singleColumn, let last = rows.last, last.second == nil, compact(last.first), compact(tile),
               layout.hasCustomOrder || last.first.kind.section == tile.kind.section {
                // An adjacent manual pair takes precedence over the previous single.
                let next = tiles[safe: index + 1]
                if let next, compact(next), layout.pairs(tile.kind, with: next.kind) {
                    rows.append(Self(first: tile))
                } else {
                    rows[rows.count - 1].second = tile
                }
                continue
            }
            rows.append(Self(first: tile))
        }
        return rows
    }
}

struct RatingTileRequest: Equatable, Sendable {
    let base: RatingDeckQuery
    let practice: Bool
    let near: Bool
    let dx: Bool
    let showcase: Bool

    // Reuse prepared sections across layout edits only within a single score and goal snapshot.
    // The distance card appears only once a chart qualifies, so it is prepared before it is visible.
    init(base: RatingDeckQuery, kinds: [RatingWidgetKind], includesNear: Bool = false, reusing prior: Self? = nil) {
        self.base = base
        let previous = prior?.base.matchesSnapshot(base) == true ? prior : nil
        practice = kinds.contains(.practice) || previous?.practice == true
        showcase = kinds.contains(.showcase) || previous?.showcase == true
        near = includesNear || kinds.contains(.near) || previous?.near == true
        // This feature is opt-in. Do not retain a preview after the player disables it.
        dx = kinds.contains(.stars)
    }
}

struct RatingTileData: Sendable {
    let request: RatingTileRequest
    let deck: RatingDeck
    let practiceQuery: PracticeQuery?
    let near: RatingCard.Preview?
    let dx: RatingCard.Preview?
    let lineup: RatingLineup
    let showcase: RatingShowcase?

    static func project(_ request: RatingTileRequest, input: RatingInput, draft: PracticeQuery? = nil,
                        reusing prior: Self? = nil) -> Self {
        let previous = prior?.request.base.matchesSnapshot(request.base) == true ? prior : nil
        let practiceQuery = draft ?? request.base.practice
        let deck: RatingDeck
        let lineup: RatingLineup
        if let previous, !request.practice {
            deck = RatingDeck(query: request.base, cards: previous.deck.cards, practice: nil)
            lineup = .empty
        } else if let previous, previous.request.practice {
            if previous.practiceQuery == practiceQuery {
                deck = previous.deck.query == request.base
                    ? previous.deck
                    : RatingDeck(query: request.base, cards: previous.deck.cards, practice: previous.deck.practice)
                lineup = previous.lineup
            } else {
                // Shuffling practice changes only the batch cursor; reuse checklist cards and goal slots.
                let page = input.catalogReady ? PracticePicker.page(query: practiceQuery, input: input) : nil
                deck = RatingDeck(query: request.base, cards: previous.deck.cards, practice: page)
                lineup = previous.lineup.filling(with: page, queued: input.queued)
            }
        } else {
            deck = RatingDeck.project(request.base, input: input, includePractice: request.practice, draft: draft)
            lineup = request.practice ? .make(deck: deck, input: input) : .empty
        }
        func preview(_ enabled: Bool, dx: Bool) -> RatingCard.Preview? {
            guard enabled else { return nil }
            if let previous, dx ? previous.request.dx : previous.request.near {
                return dx ? previous.dx : previous.near
            }
            return RatingDistances.closest(input: input, dx: dx)
        }
        return Self(request: request, deck: deck, practiceQuery: practiceQuery,
                    near: preview(request.near, dx: false), dx: preview(request.dx, dx: true), lineup: lineup,
                    showcase: request.showcase ? (previous?.showcase ?? RatingShowcase(input: input)) : nil)
    }
}
