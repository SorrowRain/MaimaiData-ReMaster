import Foundation

/// The batch is a cursor into a deterministic order, never a copy of a player's scores.
struct PracticeQuery: Codable, Hashable, Sendable {
    /// Marks a board that follows the automatic grade. It carries no filters of its own.
    struct AutomaticOptions: Codable, Hashable, Sendable {}

    let level: String
    let index: Int
    var tag: String? = nil
    var batch: Int = 0
    var tryMaster = false
    // Previous boards have no trial cursor. Red batches must never skip a first purple suggestion.
    var trialOffset: Int? = nil
    // Missing in previous boards. Keep explicit manual queries readable without
    // turning the inferred colour or grade into a permanent filter.
    var automaticOptions: AutomaticOptions? = nil

    static func automatic() -> Self {
        Self(level: "7", index: 1, automaticOptions: .init())
    }

    var isAutomatic: Bool { automaticOptions != nil }

    static let difficultyNames = ["绿谱", "黄谱", "红谱", "紫谱", "白谱"]
    static let trialLevels: Set<String> = ["12", "12+", "13"]

    /// The filters are independent of both paging cursors.
    var filterKey: Self {
        if isAutomatic { return .automatic() }
        var key = self
        key.batch = 0
        key.trialOffset = nil
        return key
    }

    func matchesFilters(_ other: Self?) -> Bool { filterKey == other?.filterKey }

    func nextBatch(stride: Int = 3, advanceTrial: Bool = true) -> Self {
        guard stride > 0 else { return self }
        var copy = self
        copy.batch = batch >= 0 && batch <= Int.max - stride ? batch + stride : 0
        if tryMaster && advanceTrial {
            let offset = trialOffset ?? 0
            copy.trialOffset = offset >= 0 && offset < Int.max ? offset + 1 : 0
        }
        return copy
    }
}

struct PracticePreview: Sendable {
    let hint: String
    let suggestion: ChartRef?
}

extension RatingBoard {
    mutating func setPractice(_ value: PracticeQuery?) {
        practice = value
    }
}
