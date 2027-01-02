import Foundation

/// Only data changes restart projection. Swiping and collapsing must not rebuild the pool.
struct RatingDeckQuery: Equatable, Sendable {
    let scope: String
    let revision: Int
    let catalogRevision: Int
    let checklists: [ChecklistGoal]
    let practice: PracticeQuery?
    let excluded: Set<String>
    let hasScores: Bool
    let catalogReady: Bool
    let quickSync: Bool

    init(scope: String, revision: Int, board: RatingBoard, input: RatingInput,
         catalogRevision: Int = 0) {
        self.scope = scope
        self.revision = revision
        self.catalogRevision = catalogRevision
        checklists = board.checklists
        practice = board.practice?.isAutomatic == true ? board.practice : nil
        excluded = input.excluded
        hasScores = input.hasScores
        catalogReady = input.catalogReady
        quickSync = input.isQuickSync
    }

    /// True when only the practice cursor differs within the same score, catalog and goal snapshot.
    func matchesSnapshot(_ other: Self) -> Bool {
        scope == other.scope && revision == other.revision && catalogRevision == other.catalogRevision &&
        checklists == other.checklists && excluded == other.excluded && hasScores == other.hasScores &&
        catalogReady == other.catalogReady && quickSync == other.quickSync
    }
}

struct RatingCard: Identifiable, Sendable {
    enum Kind: String, Sendable {
        case plate = "牌子"
        case level = "等级"
    }

    struct Preview: Sendable {
        let song: SongData
        let index: Int
        let note: String?
        var distanceTarget: RatingDistances.Target?
        var currentText: String?
        var difficulty: DifficultyType { .from(genre: song.basicInfo.genre, index: index) }
        var badge: String { "\(difficulty.shortName) \(song.level[safe: index] ?? "")" }
    }

    let id: String
    let kind: Kind
    let title: String
    let detail: String
    var isCountable = false
    var complete = false
    var update: String?
    var preview: Preview?
    var check: RatingCheckTile?
    var picks: [ChartRef] = []
}

struct RatingDeck: Sendable {
    let query: RatingDeckQuery
    let cards: [RatingCard]
    let practice: PracticePage?

    /// The caller runs this away from the UI. Every preview and count belongs to one snapshot.
    static func project(_ query: RatingDeckQuery, input: RatingInput, includePractice: Bool = true,
                        draft: PracticeQuery? = nil) -> RatingDeck {
        guard input.catalogReady else { return RatingDeck(query: query, cards: [], practice: nil) }
        func preview(_ ref: ChartRef?) -> RatingCard.Preview? {
            guard let ref, let song = ref.resolve(in: input) else { return nil }
            return .init(song: song, index: ref.index, note: nil)
        }
        var items: [RatingCard] = []
        // Stable follow order per group. The selected id is independent of order.
        for plate in [true, false] {
            for goal in query.checklists where goal.isPlate == plate {
                let progress = ChecklistProgress.project(goal: goal, input: input)
                let delta = progress.newlyCompleted
                let update = delta > 0 ? "本次新达成 \(delta) 张" : nil
                items.append(RatingCard(
                    id: goal.id, kind: plate ? .plate : .level, title: progress.title,
                    detail: progress.statusText,
                    isCountable: progress.unavailable == nil && progress.total > 0,
                    complete: progress.isComplete, update: update,
                    preview: preview(progress.suggestion),
                    check: RatingCheckTile(goal: goal, progress: progress, input: input),
                    picks: includePractice ? progress.arcadePicks : []
                ))
            }
        }
        let page = includePractice ? PracticePicker.page(query: draft ?? query.practice, input: input) : nil
        return RatingDeck(query: query, cards: items, practice: page)
    }
}
