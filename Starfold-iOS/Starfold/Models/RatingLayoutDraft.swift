import Foundation

/// Edits belong to the account and region that started them. New score data can
/// refresh the previews, but it must not reorder a page under the player's finger.
struct RatingLayoutDraft {
    let scope: String
    let context: RatingLayoutContext
    let original: RatingWidgetLayout
    private var changes: [RatingWidgetLayout] = []

    init(scope: String, context: RatingLayoutContext, layout: RatingWidgetLayout) {
        self.scope = scope
        self.context = context
        self.original = layout
    }

    var layout: RatingWidgetLayout { changes.last ?? original }
    var canUndo: Bool { !changes.isEmpty }
    var isDirty: Bool { layout != original }

    func commit(for currentScope: String) -> RatingWidgetLayout? {
        scope == currentScope && isDirty ? layout : nil
    }

    mutating func apply(_ next: RatingWidgetLayout) {
        guard layout != next else { return }
        changes.append(next)
    }

    mutating func undo() { _ = changes.popLast() }

    func position(of kind: RatingWidgetKind) -> Int? {
        context.visible(layout).firstIndex(of: kind)
    }

    func moving(_ kind: RatingWidgetKind, onto target: RatingWidgetKind) -> RatingWidgetLayout {
        guard let index = position(of: target) else { return layout }
        return context.moved(layout, kind: kind, to: index)
    }

    /// Resolve against the frozen layout for both preview and commit. A gap is identified by
    /// the first card after it, so moving down and moving up have the same insertion semantics.
    func dropping(_ slots: RatingDropSlots, at target: RatingDropTarget) -> RatingWidgetLayout {
        let source = slots.source
        let visible = context.visible(layout)
        guard visible.contains(source) else { return layout }
        let others = visible.filter { $0 != source }
        let index: Int
        let row: RatingWidgetRow
        switch target {
        case .original: return layout
        case .card(let kind): return moving(source, onto: kind)
        case .row(let before):
            guard slots.pairable.contains(source) else { return layout }
            if let before {
                guard let offset = others.firstIndex(of: before) else { return layout }
                index = offset
            } else {
                index = others.count
            }
            row = RatingWidgetRow(first: source)
        case let .half(partner, leading):
            guard slots.pairable.contains(source), slots.pairable.contains(partner),
                  let offset = others.firstIndex(of: partner) else { return layout }
            index = leading ? offset : offset + 1
            row = leading ? RatingWidgetRow(first: source, second: partner) : RatingWidgetRow(first: partner, second: source)
        }
        return context.placing(layout, kind: source, at: index, row: row, preserving: slots.pairs)
    }
}

enum RatingDropTarget: Equatable {
    case original
    case card(RatingWidgetKind)
    case row(before: RatingWidgetKind?)
    case half(partner: RatingWidgetKind, leading: Bool)
}

/// Every part of a widget accepts a stationary hold, including the jacket wall.
/// Leave the goal switcher to its menu until the page is already in edit mode.
enum RatingCardHold {
    static let movement: CGFloat = 16
    static let editDelay: TimeInterval = 0.26
    static let browseDelay: TimeInterval = 0.48

    static func accepts(editing: Bool, overSwitcher: Bool, travel: CGFloat) -> Bool {
        (editing || !overSwitcher) && travel < movement
    }
}

/// A gesture uses the slots at pickup. The neighbours can then animate into
/// the new order without moving the thresholds under a stationary finger.
struct RatingDropSlots {
    let source: RatingWidgetKind
    let origin: CGRect
    let anchor: CGPoint
    let frames: [RatingWidgetKind: CGRect]

    let pairable: Set<RatingWidgetKind>
    let pairs: [RatingWidgetRow]
    private struct Band {
        let start: Int
        var frame: CGRect
        var row: RatingWidgetRow
        var end: Int { start + (row.second == nil ? 1 : 2) }
    }
    private let bands: [Band]
    private let order: [RatingWidgetKind]
    private let rightToLeft: Bool

    init(source: RatingWidgetKind, origin: CGRect, anchor: CGPoint, frames: [RatingWidgetKind: CGRect],
         pairable: Set<RatingWidgetKind> = [], rightToLeft: Bool = false) {
        self.source = source
        self.origin = origin
        self.anchor = anchor
        self.frames = frames
        self.pairable = pairable.filter(\.canShareRow)
        self.rightToLeft = rightToLeft
        let ordered = frames.sorted { left, right in
            if left.value.minY != right.value.minY { return left.value.minY < right.value.minY }
            return rightToLeft ? left.value.minX > right.value.minX : left.value.minX < right.value.minX
        }
        order = ordered.map(\.key)
        var rows: [Band] = []
        for (offset, entry) in ordered.enumerated() {
            if let last = rows.last, last.row.second == nil, abs(entry.value.midY - last.frame.midY) < 1 {
                rows[rows.count - 1].row.second = entry.key
                rows[rows.count - 1].frame = last.frame.union(entry.value)
            } else {
                rows.append(Band(start: offset, frame: entry.value, row: RatingWidgetRow(first: entry.key)))
            }
        }
        bands = rows
        pairs = rows.compactMap { $0.row.second == nil ? nil : $0.row }
    }

    private func gap(_ offset: Int) -> RatingDropTarget {
        .row(before: order.dropFirst(offset).first { $0 != source })
    }

    /// A compact card follows the finger into a row gap or a half. Keep a wider exit
    /// threshold after entering a gap so tiny motion cannot flip the preview back.
    func landing(at point: CGPoint, keeping active: RatingDropTarget, atBottom: Bool, tolerance: CGFloat) -> RatingDropTarget {
        guard frames[source] != nil else { return .original }
        guard pairable.contains(source) else {
            let previous = if case .card(let kind) = active { kind } else { source }
            let nearest = target(at: point, keeping: previous, atBottom: atBottom, tolerance: tolerance)
            return nearest == source ? .original : .card(nearest)
        }
        let dx = point.x - anchor.x
        let dy = point.y - anchor.y
        if hypot(dx, dy) <= tolerance { return .original }
        if atBottom { return .row(before: nil) }
        func extra(_ target: RatingDropTarget) -> CGFloat { target == active ? tolerance * 0.75 : 0 }
        for band in bands {
            let rect = band.frame
            let across = band.row.contains(source) && abs(dy) <= tolerance
            let edge = min(rect.height / 5, tolerance * 1.5)
            let before = gap(band.start)
            let after = gap(band.end)
            if !across && point.y <= rect.minY + edge + extra(before) { return before }
            if !across && point.y >= rect.maxY - edge - extra(after) { continue }
            let x = (point.x - rect.midX) * (rightToLeft ? -1 : 1)
            if let second = band.row.second {
                let between = gap(band.start + 1)
                if abs(x) <= tolerance * 1.5 + extra(between) { return between }
                let partner = x < 0 ? band.row.first : second
                if partner == source { return .original }
                return .half(partner: partner, leading: x < 0)
            }
            let partner = band.row.first
            if partner == source { return .original }
            if pairable.contains(partner) {
                if abs(x) < tolerance, case .half(let last, _) = active, last == partner { return active }
                return .half(partner: partner, leading: x < 0)
            }
            if abs(point.y - rect.midY) < tolerance && (active == before || active == after) { return active }
            return point.y < rect.midY ? before : after
        }
        return .row(before: nil)
    }

    /// Taller widgets and a single-column accessibility layout keep their moving-edge gesture.
    func target(at point: CGPoint, keeping target: RatingWidgetKind, atBottom: Bool, tolerance: CGFloat) -> RatingWidgetKind {
        let dx = point.x - anchor.x
        let dy = point.y - anchor.y
        guard frames[source] != nil, let current = frames[target] else { return target }
        if hypot(dx, dy) <= tolerance { return source }
        let inset = min(origin.height / 3, tolerance * 3)
        let y = if atBottom { frames.values.map(\.maxY).max() ?? origin.midY }
            else if dy > tolerance { origin.maxY - inset + dy }
            else if dy < -tolerance { origin.minY + inset + dy }
            else { origin.midY }
        let wide = origin.width > (frames.values.map(\.maxX).max() ?? 0) / 2
        let x = wide ? point.x : origin.midX + dx
        func distance(_ rect: CGRect) -> CGFloat {
            hypot(max(0, rect.minX - x, x - rect.maxX), max(0, rect.minY - y, y - rect.maxY))
        }
        // At the exact seam between two columns, prefer the left one deterministically.
        let next = frames.min { a, b in
            let left = distance(a.value)
            let right = distance(b.value)
            if left != right { return left < right }
            if a.value.minY != b.value.minY { return a.value.minY < b.value.minY }
            return a.value.minX < b.value.minX
        }
        guard let next,
              distance(next.value) + tolerance < distance(current) else { return target }
        return next.key
    }
}
