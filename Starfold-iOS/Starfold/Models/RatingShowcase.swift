import Foundation

/// The wall and the ranked list share the same two cached groups.
struct RatingShowcase: Sendable {
    struct Item: Identifiable, Sendable {
        let bucket: Int
        let entry: RatingBestList.Entry
        var id: String { "\(bucket)/\(entry.record.id)" }
        var group: String { bucket == 0 ? "B35" : "B15" }
        var accessibilityLabel: String { "\(group)，\(entry.accessibilityLabel)" }
    }

    struct Panel: Sendable {
        let bucket: Int
        let columns: Int
        let count: Int
        var title: String { bucket == 0 ? "B35" : "B15" }
    }

    let region: MaimaiConstants.ServerRegion
    let items: [Item]
    let panels: [Panel]
    let columns: Int
    let lines: Int
    let wall: [Item?]

    init(input: RatingInput) {
        func items(for bucket: Int) -> [Item] {
            guard input.hasScores, input.catalogReady else { return [] }
            let ranking = RatingBestList(summary: input.best50, index: bucket, songsById: input.songsById)
            return ranking.entries.map { Item(bucket: bucket, entry: $0) }
        }

        let old = items(for: 0)
        let current = items(for: 1)
        region = input.region
        self.items = old + current
        let split = !old.isEmpty && !current.isEmpty
        let oldWidth = old.isEmpty ? 0 : (split || old.count > 10 ? 7 : 5)
        let currentWidth = current.isEmpty ? 0 : (split ? 3 : 5)
        let sections = [
            Panel(bucket: 0, columns: oldWidth, count: old.count),
            Panel(bucket: 1, columns: currentWidth, count: current.count)
        ].filter { $0.count > 0 }
        let height = sections.map { ($0.count + $0.columns - 1) / $0.columns }.max() ?? 0
        var cells: [Item?] = []
        for line in 0..<height {
            for column in 0..<oldWidth { cells.append(old[safe: line * oldWidth + column]) }
            for column in 0..<currentWidth { cells.append(current[safe: line * currentWidth + column]) }
        }
        panels = sections
        columns = oldWidth + currentWidth
        lines = height
        wall = cells
    }

    /// Diagonal movement should keep scrolling the enclosing page.
    static func isSweep(dx: Double, dy: Double) -> Bool { abs(dx) > abs(dy) * 1.35 }

    func hit(x: Double, y: Double) -> Item? {
        guard x >= 0, y >= 0, x < 1, y < 1, !wall.isEmpty else { return nil }
        let offset = Int(y * Double(lines)) * columns + Int(x * Double(columns))
        return wall[offset]
    }

    func selection(_ id: String?, step: Int = 0) -> Item? {
        guard !items.isEmpty else { return nil }
        let current = items.firstIndex { $0.id == id } ?? 0
        return items[(current + step % items.count + items.count) % items.count]
    }
}
