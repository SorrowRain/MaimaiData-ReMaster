import Foundation

/// Build the ordered set once with the deck. Moving the cursor never reprojects a goal.
struct RatingLineup: Sendable {
    struct Hand: Sendable {
        let rows: [PracticeChart]
        let next: Int
    }

    private static let pageSize = 3
    static let empty = RatingLineup(slots: [], extras: [], queued: [])
    private let slots: [[PracticeChart]]
    private let extras: [PracticeChart]
    private let hands: [Hand]
    let canReroll: Bool

    subscript(offset: Int) -> Hand {
        hands.isEmpty ? Hand(rows: [], next: 0) : hands[max(0, offset) % hands.count]
    }

    /// Apply a new queue only when moving to another hand. The visible snapshot stays unchanged.
    func skipping(_ queued: Set<ChartRef>) -> RatingLineup {
        RatingLineup(slots: slots, extras: extras, queued: queued)
    }

    /// Reuse verified checklist slots while refreshing only the practice fill and active queue.
    func filling(with practice: PracticePage?, queued: Set<ChartRef>) -> RatingLineup {
        guard !slots.isEmpty else { return .empty }
        let used = Set(slots.compactMap { $0.first.map { SongName($0.song) } })
        let extras = Self.practiceExtras(from: practice, slotsCount: slots.count, excluding: used)
        return RatingLineup(slots: slots, extras: extras, queued: queued)
    }

    private init(slots: [[PracticeChart]], extras: [PracticeChart], queued: Set<ChartRef>) {
        self.slots = slots
        self.extras = extras
        // Keep the original slot numbers. Only an exact queued chart is blocked, so a different
        // difficulty of the same song can still represent its own independent goal.
        let live = slots.enumerated().compactMap { offset, alternatives -> (Int, PracticeChart)? in
            guard let row = alternatives.first(where: { !queued.contains($0.ref) }) else { return nil }
            return (offset, row)
        }
        let size = Self.pageSize
        canReroll = live.count > size
        guard !live.isEmpty else {
            hands = []
            return
        }
        let fill = extras.filter { !queued.contains($0.ref) }.prefix(max(0, size - live.count))
        var first = 0
        hands = slots.indices.map { start in
            while first < live.count && live[first].0 < start { first += 1 }
            let picked = (0..<min(size, live.count)).map { live[(first + $0) % live.count] }
            let next = live.count > size ? (picked[size - 1].0 + 1) % slots.count : start
            return Hand(rows: picked.map { $0.1 } + fill, next: next)
        }
    }

    static func make(deck: RatingDeck, input: RatingInput) -> RatingLineup {
        guard input.catalogReady else { return .empty }
        // Card groups are arranged by kind. Cross-goal priority follows the player's saved order.
        let goals = Dictionary(deck.query.checklists.enumerated().map { ($0.element.id, $0) },
                               uniquingKeysWith: { first, _ in first })
        var exact: [ChartRef: Candidate] = [:]
        for card in deck.cards where !card.complete {
            guard let (priority, goal) = goals[card.id], goal.isPlate == (card.kind == .plate) else { continue }
            let source = Source(id: goal.id, kind: card.kind, mode: goal.mode, priority: priority)
            for (rank, ref) in card.picks.enumerated() {
                if var existing = exact[ref] {
                    if existing.sources.contains(where: { $0.id == source.id }) { continue }
                    existing.sources.append(source)
                    existing.rank = min(existing.rank, rank)
                    exact[ref] = existing
                } else if let row = verified(ref, input: input) {
                    exact[ref] = Candidate(row: row, sources: [source], rank: rank, order: exact.count)
                }
            }
        }
        // Only an identical chart may share credit. Pick a single representative for
        // each song afterwards, keeping SD/DX and different difficulties independent.
        var seen = Set<SongName>()
        let ranked = exact.values.sorted(by: stronger)
        let groups = Dictionary(grouping: ranked, by: { SongName($0.row.song) })
        let songs = ranked.filter { seen.insert(SongName($0.row.song)).inserted }
        guard !songs.isEmpty else { return .empty }
        let slots = interleave(songs).map { item -> [PracticeChart] in
            let key = SongName(item.row.song)
            return (groups[key] ?? []).map { option in
                var chart = option.row
                chart.goalMode = option.sources.min { $0.priority < $1.priority }?.mode
                return chart
            }
        }
        // Deck practice rows are already verified on the same input. Deduplicate by song name.
        let extras = practiceExtras(from: deck.practice, slotsCount: songs.count, excluding: seen)
        return RatingLineup(slots: slots, extras: extras, queued: input.queued)
    }

    private static func practiceExtras(from practice: PracticePage?, slotsCount: Int,
                                       excluding used: Set<SongName>) -> [PracticeChart] {
        guard slotsCount < pageSize, let practice else { return [] }
        var seen = used
        var extras: [PracticeChart] = []
        for row in practice.rows {
            guard seen.insert(SongName(row.song)).inserted else { continue }
            extras.append(row)
            if slotsCount + extras.count == pageSize { break }
        }
        return extras
    }

    private static func verified(_ ref: ChartRef, input: RatingInput) -> PracticeChart? {
        guard let song = ref.resolve(in: input) else { return nil }
        return PracticePicker.chart(song, ref.index, input, includeQueued: true, includeGain: false)
    }

    private struct SongName: Hashable, Sendable {
        let title: String
        let artist: String
        init(_ song: SongData) { title = song.title; artist = song.basicInfo.artist }
    }

    private struct Source {
        let id: String
        let kind: RatingCard.Kind
        let mode: CheckDisplayMode
        let priority: Int
    }

    private struct Candidate {
        let row: PracticeChart
        var sources: [Source]
        var rank: Int
        let order: Int
    }

    private static func stronger(_ lhs: Candidate, _ rhs: Candidate) -> Bool {
        if lhs.sources.count != rhs.sources.count { return lhs.sources.count > rhs.sources.count }
        if lhs.rank != rhs.rank { return lhs.rank < rhs.rank }
        return lhs.order < rhs.order
    }

    /// Compare only the queue heads. Within each hand, prefer a source kind not yet covered.
    private static func interleave(_ sorted: [Candidate]) -> [Candidate] {
        var queues = Dictionary(grouping: sorted.reversed(), by: { $0.sources[0].kind })
        var used = Set<RatingCard.Kind>()
        var result: [Candidate] = []
        while result.count < sorted.count {
            if result.count.isMultiple(of: pageSize) { used.removeAll(keepingCapacity: true) }
            let heads = queues.values.compactMap(\.last)
            let fresh = heads.filter { item in item.sources.contains { !used.contains($0.kind) } }
            guard let best = (fresh.isEmpty ? heads : fresh).min(by: stronger) else { break }
            queues[best.sources[0].kind]?.removeLast()
            used.formUnion(best.sources.map(\.kind))
            result.append(best)
        }
        return result
    }
}
