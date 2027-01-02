import Foundation

enum RatingWidgetSection: Sendable {
    case score, recap, goals, practice, tools
}

enum RatingWidgetKind: String, Codable, CaseIterable, Identifiable, Sendable {
    case showcase, history, changes, plays, near, plate, level, practice, next, stars, shortcuts

    var id: String { rawValue }

    var title: String {
        switch self {
        case .showcase: "B50"
        case .history: "Rating 趋势"
        case .changes: "成绩变化"
        case .plays: "常玩谱面"
        case .near: "临门一脚"
        case .plate: "牌子进度"
        case .level: "等级进度"
        case .practice: "随便看看"
        case .next: "接下来…"
        case .stars: "DX 星级"
        case .shortcuts: "快捷工具"
        }
    }

    var detail: String {
        switch self {
        case .showcase: "查看 B35 和 B15 的上榜曲绘"
        case .history: "回看每次同步的 Rating 走势"
        case .changes: "找出最近提升的谱面"
        case .plays: "查看常玩的谱面和游玩次数"
        case .near: "找出接近 SSS 或 SSS+ 且达标后能加分的谱面"
        case .plate: "看目标牌子还差哪些谱面"
        case .level: "按等级查看未达成的谱面"
        case .practice: "根据目标和成绩推荐谱面"
        case .next: "查看待打谱面和目标"
        case .stars: "查看接近四星或五星的谱面"
        case .shortcuts: "把 3 个或 6 个常用工具放在一起"
        }
    }

    var canShareRow: Bool { self == .history || self == .changes || self == .plate || self == .level }

    /// In automatic order these leave the page until there is something to show.
    var showsOnlyWhenActive: Bool { self == .next || self == .plate || self == .level || self == .near }

    func isAvailable(signedIn: Bool) -> Bool {
        signedIn || self == .practice || self == .next || self == .shortcuts
    }

    /// The editor icon and the empty tile route must point to the same tool.
    var shortcut: RatingShortcut? {
        switch self {
        case .next: .plan
        case .showcase: .best
        default: RatingShortcut(rawValue: rawValue)
        }
    }

    var section: RatingWidgetSection {
        switch self {
        case .showcase: .score
        case .history, .changes, .plays: .recap
        case .plate, .level, .near, .stars: .goals
        case .practice, .next: .practice
        case .shortcuts: .tools
        }
    }
}

enum RatingShortcut: String, Codable, CaseIterable, Identifiable, Sendable {
    case best, export, calculator, course, plan, practice, plate, level, archive, profile, history, changes, plays, near, stars

    var id: String { rawValue }

    var title: String {
        switch self {
        case .best: "B50 榜单"
        case .export: "生成 B50"
        case .calculator: "Rating 计算器"
        case .course: "段位认定"
        case .plan: RatingWidgetKind.next.title
        case .practice: RatingWidgetKind.practice.title
        case .plate: RatingWidgetKind.plate.title
        case .level: RatingWidgetKind.level.title
        case .archive: "玩家详情"
        case .profile: "档案管理"
        case .history: RatingWidgetKind.history.title
        case .changes: RatingWidgetKind.changes.title
        case .plays: RatingWidgetKind.plays.title
        case .near: RatingWidgetKind.near.title
        case .stars: RatingWidgetKind.stars.title
        }
    }

    func isAvailable(signedIn: Bool) -> Bool {
        signedIn || Self.guestTools.contains(self)
    }

    static let guestTools: [Self] = [.practice, .calculator, .course, .plate, .level, .profile, .plan]
}

/// A temporary filter over the player's layout. Changing access never edits saved preferences.
struct RatingToolAccess: Equatable, Sendable {
    let signedIn: Bool
    let dxEnabled: Bool

    func allows(_ kind: RatingWidgetKind) -> Bool {
        kind.isAvailable(signedIn: signedIn) && (dxEnabled || kind != .stars)
    }

    func allows(_ tool: RatingShortcut) -> Bool {
        tool.isAvailable(signedIn: signedIn) && (dxEnabled || tool != .stars)
    }

    /// The gallery is curated separately from editable shortcuts.
    var groups: [(title: String, tools: [RatingShortcut])] {
        if signedIn {
            return [
                ("练习与推分", [.practice, .plan, .near]),
                ("进度与挑战", [.plate, .level, .course]),
                ("查分与工具", [.export, .calculator, dxEnabled ? .stars : .archive])
            ]
        }
        return [("找谱与计算", [.practice, .plan, .calculator]), ("进度与挑战", [.plate, .level, .course])]
    }

    var shortcutGroups: [(title: String, tools: [RatingShortcut])] {
        let choices: [(title: String, tools: [RatingShortcut])] = [
            ("查分与记录", [.best, .history, .changes, .plays, .archive]),
            ("练习与挑战", [.practice, .plan, .near, .stars, .course]),
            ("进度与工具", [.plate, .level, .calculator, .export, .profile])
        ]
        return choices.compactMap { group in
            let tools = group.tools.filter { allows($0) }
            return tools.isEmpty ? nil : (group.title, tools)
        }
    }

    func shortcuts(_ layout: RatingWidgetLayout) -> [RatingShortcut] {
        layout.shortcuts(access: self)
    }

    /// The picker may swap with a collapsed slot, but a temporary replacement owns no slot.
    func shortcutSwapIndex(_ tool: RatingShortcut, at index: Int, in layout: RatingWidgetLayout) -> Int? {
        layout.shortcutEdit(tool, at: index, access: self)?.swapIndex
    }
}

struct RatingWidgetMember: Identifiable, Sendable {
    let id: String
    let title: String
}

typealias RatingWidgetGroups = [RatingWidgetKind: [RatingWidgetMember]]

/// A missing second member records a deliberate full row. Pairs apply only while adjacent.
struct RatingWidgetRow: Codable, Hashable, Sendable {
    let first: RatingWidgetKind
    var second: RatingWidgetKind? = nil

    func contains(_ kind: RatingWidgetKind) -> Bool { first == kind || second == kind }

    fileprivate func overlaps(_ other: Self) -> Bool {
        contains(other.first) || (other.second.map(contains) ?? false)
    }

    fileprivate func isAllowed(by access: RatingToolAccess) -> Bool {
        access.allows(first) && (second.map { access.allows($0) } ?? true)
    }
}

/// A layout stores explicit choices only. A missing card during sync says nothing
/// about whether the player wants to see it after the next successful projection.
struct RatingWidgetLayout: Codable, Equatable, Sendable {
    private static let defaults: [RatingShortcut] = [.plate, .level, .course, .plays, .calculator, .profile]
    private static let automaticRows: [RatingWidgetKind] = [
        .history, .changes, .next, .showcase, .plate, .level, .near, .practice, .plays, .stars, .shortcuts
    ]

    static let standard = Self()

    private var hidden: Set<RatingWidgetKind> = []
    private var order: [RatingWidgetKind] = []
    private var collapsedShortcuts: Bool?
    private var slots: [RatingShortcut] = []
    private var hiddenMembers: Set<String>?
    private var showsDX: Bool?
    private var showsEmptyQueue: Bool?
    private var showsPlays: Bool?
    /// Goal and distance cards the player added, so they stay while empty.
    private var showsEmpty: Set<RatingWidgetKind>?
    private var placedRows: Set<RatingWidgetRow>?

    init() {}

    private struct SavedRow: Decodable {
        let first: String
        let second: String?

        var row: RatingWidgetRow? {
            guard let first = RatingWidgetKind(rawValue: first) else { return nil }
            guard let second else { return RatingWidgetRow(first: first) }
            return RatingWidgetKind(rawValue: second).map { RatingWidgetRow(first: first, second: $0) }
        }
    }

    /// A saved layout may name a card or tool this build no longer has. Skip it
    /// instead of rejecting the player's plans and goals along with it.
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        func kinds(_ key: CodingKeys) throws -> [RatingWidgetKind]? {
            try values.decodeIfPresent([String].self, forKey: key)?.compactMap(RatingWidgetKind.init(rawValue:))
        }
        hidden = Set(try kinds(.hidden) ?? [])
        order = try kinds(.order) ?? []
        collapsedShortcuts = try values.decodeIfPresent(Bool.self, forKey: .collapsedShortcuts)
        // "showcase" was a second route to Best 50. Keep its position.
        slots = try values.decodeIfPresent([String].self, forKey: .slots)?.compactMap {
            RatingShortcut(rawValue: $0 == "showcase" ? RatingShortcut.best.rawValue : $0)
        } ?? []
        hiddenMembers = try values.decodeIfPresent(Set<String>.self, forKey: .hiddenMembers)
        showsDX = try values.decodeIfPresent(Bool.self, forKey: .showsDX)
        showsEmptyQueue = try values.decodeIfPresent(Bool.self, forKey: .showsEmptyQueue)
        showsPlays = try values.decodeIfPresent(Bool.self, forKey: .showsPlays)
        showsEmpty = try kinds(.showsEmpty).map { Set($0) }
        placedRows = try values.decodeIfPresent([SavedRow].self, forKey: .placedRows)
            .map { Set($0.compactMap(\.row)) }
    }

    // Compare what the page shows, so writing out a default never makes the editor appear dirty.
    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.effectiveHidden == rhs.effectiveHidden && lhs.order == rhs.order &&
        (lhs.showsEmptyQueue == true) == (rhs.showsEmptyQueue == true) &&
        (lhs.placedRows ?? []) == (rhs.placedRows ?? []) &&
        (lhs.showsEmpty ?? []) == (rhs.showsEmpty ?? []) &&
        (lhs.collapsedShortcuts == true) == (rhs.collapsedShortcuts == true) &&
        lhs.normalizedSlots(signedIn: true) == rhs.normalizedSlots(signedIn: true) &&
        lhs.normalizedSlots(signedIn: false) == rhs.normalizedSlots(signedIn: false) &&
        (lhs.hiddenMembers ?? []) == (rhs.hiddenMembers ?? [])
    }

    func isHidden(_ kind: RatingWidgetKind) -> Bool {
        effectiveHidden.contains(kind)
    }

    private var effectiveHidden: Set<RatingWidgetKind> {
        var value = hidden.subtracting([.stars, .plays])
        if showsDX != true { value.insert(.stars) }
        if showsPlays != true { value.insert(.plays) }
        return value
    }

    func shows(_ id: String) -> Bool { hiddenMembers?.contains(id) != true }

    mutating func toggleMember(_ id: String) {
        var updated = hiddenMembers ?? []
        if !updated.insert(id).inserted { updated.remove(id) }
        hiddenMembers = updated.isEmpty ? nil : updated
    }

    func counts(_ groups: RatingWidgetGroups) -> [RatingWidgetKind: Int] {
        groups.mapValues { $0.filter { shows($0.id) }.count }
    }

    func visible(active: Set<RatingWidgetKind>, signedIn: Bool,
                 groups: RatingWidgetGroups = [:]) -> [RatingWidgetKind] {
        let excluded = effectiveHidden
        return ordered(active: active, signedIn: signedIn, groups: groups).filter { kind in
            let members = groups[kind] ?? []
            return !excluded.contains(kind)
                && (members.isEmpty || members.contains { shows($0.id) })
        }
    }

    /// Include hidden slots when establishing a manual order for the first time.
    fileprivate func ordered(active: Set<RatingWidgetKind>, signedIn: Bool,
                             groups: RatingWidgetGroups) -> [RatingWidgetKind] {
        // A dormant card takes no slot, so sorting other rows never pins it to the page.
        let automatic = Self.automaticRows.filter { kind in
            guard kind.showsOnlyWhenActive, !isKept(kind) else { return true }
            let members = groups[kind] ?? []
            return active.contains(kind) && (members.isEmpty || members.contains { shows($0.id) })
        }
        var seen = Set<RatingWidgetKind>()
        return (order + automatic).filter { $0.isAvailable(signedIn: signedIn) && seen.insert($0).inserted }
    }

    private func isKept(_ kind: RatingWidgetKind) -> Bool {
        kind == .next ? showsEmptyQueue == true : showsEmpty?.contains(kind) == true
    }

    func occupiesRow(_ kind: RatingWidgetKind) -> Bool {
        placedRows?.contains(RatingWidgetRow(first: kind)) == true
    }

    func pairs(_ first: RatingWidgetKind, with second: RatingWidgetKind) -> Bool {
        placedRows?.contains(RatingWidgetRow(first: first, second: second)) == true
    }

    fileprivate mutating func place(_ row: RatingWidgetRow, preserving pairs: [RatingWidgetRow],
                                   access: RatingToolAccess) {
        var choices = placedRows ?? []
        // Preserve neighbours, but don't save a temporary pairing over one hidden by the DX switch.
        let dormant = choices.filter { !$0.isAllowed(by: access) }
        let retained = pairs.filter { pair in
            pair.isAllowed(by: access) && !dormant.contains(where: { $0.overlaps(pair) })
        }
        for choice in retained + [row] {
            choices = choices.filter { !$0.overlaps(choice) }
            choices.insert(choice)
        }
        placedRows = choices
    }

    var hasCustomOrder: Bool { !order.isEmpty || placedRows?.isEmpty == false }

    func automaticOrder() -> Self {
        var result = self
        result.order = []
        result.placedRows = nil
        return result
    }

    mutating func add(_ kind: RatingWidgetKind, members: [RatingWidgetMember] = []) {
        if !members.isEmpty && !members.contains(where: { shows($0.id) }) {
            for member in members { hiddenMembers?.remove(member.id) }
            if hiddenMembers?.isEmpty == true { hiddenMembers = nil }
        }
        switch kind {
        case .stars: showsDX = true
        case .plays: showsPlays = true
        case .next: showsEmptyQueue = true
        case .plate, .level, .near: showsEmpty = (showsEmpty ?? []).union([kind])
        default: break
        }
        hidden.remove(kind)
    }

    mutating func hide(_ kind: RatingWidgetKind) {
        switch kind {
        // Opt-in cards return to their default without leaving a hidden entry behind.
        case .stars, .plays:
            if kind == .stars { showsDX = nil } else { showsPlays = nil }
            hidden.remove(kind)
            return
        case .next: showsEmptyQueue = nil
        case .plate, .level, .near:
            showsEmpty?.remove(kind)
            if showsEmpty?.isEmpty == true { showsEmpty = nil }
        default: break
        }
        hidden.insert(kind)
    }

    /// Hidden rows keep their positions while the player edits the visible rows.
    mutating func arrange(_ kinds: [RatingWidgetKind]) {
        let edited = Set(kinds)
        var pending = kinds.makeIterator()
        order = order.map { edited.contains($0) ? (pending.next() ?? $0) : $0 }
        while let kind = pending.next() { order.append(kind) }
    }

    // Keep the second row intact while collapsed. Selecting a tool already
    // present swaps its position, including a tool in the currently hidden row.
    private func normalizedSlots(signedIn: Bool) -> [RatingShortcut] {
        let saved = Array(slots.prefix(6))
        let defaults = signedIn ? Self.defaults : RatingShortcut.guestTools
        var fallback = defaults.filter { !saved.contains($0) }.makeIterator()
        var used = Set<RatingShortcut>()
        return (0..<6).compactMap { index in
            if let tool = saved[safe: index], tool.isAvailable(signedIn: signedIn),
               used.insert(tool).inserted { return tool }
            return fallback.next()
        }
    }

    fileprivate func shortcuts(access: RatingToolAccess) -> [RatingShortcut] {
        displayedSlots(normalizedSlots(signedIn: access.signedIn), access: access)
    }

    private func displayedSlots(_ saved: [RatingShortcut], access: RatingToolAccess) -> [RatingShortcut] {
        let visible = Array(saved.prefix(collapsedShortcuts == true ? 3 : 6))
        guard visible.contains(where: { !access.allows($0) }) else { return visible }
        // Reserve both rows before filling a disabled slot, even while the second row is collapsed.
        var fallback = ([RatingShortcut.archive] + Self.defaults)
            .filter { access.allows($0) && !saved.contains($0) }.makeIterator()
        return visible.compactMap { access.allows($0) ? $0 : fallback.next() }
    }

    mutating func resizeShortcuts(_ count: Int) {
        guard count == 3 || count == 6 else { return }
        collapsedShortcuts = count == 3 ? true : nil
    }

    mutating func setShortcut(_ shortcut: RatingShortcut, at index: Int, access: RatingToolAccess) {
        if let edit = shortcutEdit(shortcut, at: index, access: access) { slots = edit.slots }
    }

    fileprivate func shortcutEdit(_ shortcut: RatingShortcut, at index: Int,
                                  access: RatingToolAccess) -> (slots: [RatingShortcut], swapIndex: Int?)? {
        var updated = normalizedSlots(signedIn: access.signedIn)
        let displayed = displayedSlots(updated, access: access)
        guard access.allows(shortcut), displayed.indices.contains(index), displayed[index] != shortcut else { return nil }
        // Only a deliberate edit of the temporary slot may replace its saved binding.
        updated[index] = displayed[index]
        let previous = updated.firstIndex(of: shortcut)
        if let previous {
            updated.swapAt(previous, index)
        } else {
            updated[index] = shortcut
        }
        return (updated, previous)
    }
}

/// The editor moves one widget at a time, independent of how adjacent widgets share a row.
struct RatingLayoutContext: Sendable {
    let active: Set<RatingWidgetKind>
    let access: RatingToolAccess
    let groups: RatingWidgetGroups
    var signedIn: Bool { access.signedIn }

    init(active: Set<RatingWidgetKind>, access: RatingToolAccess, groups: RatingWidgetGroups = [:]) {
        self.active = active
        self.access = access
        self.groups = groups
    }

    func visible(_ layout: RatingWidgetLayout) -> [RatingWidgetKind] {
        layout.visible(active: active, signedIn: signedIn, groups: groups).filter { access.allows($0) }
    }

    func moved(_ layout: RatingWidgetLayout, kind: RatingWidgetKind, to: Int) -> RatingWidgetLayout {
        var rows = visible(layout)
        guard let from = rows.firstIndex(of: kind) else { return layout }
        let target = min(max(0, to), rows.count - 1)
        guard target != from else { return layout }
        rows.remove(at: from)
        rows.insert(kind, at: target)

        var result = layout
        result.arrange(layout.ordered(active: active, signedIn: signedIn, groups: groups))
        result.arrange(rows)
        return result
    }

    func placing(_ layout: RatingWidgetLayout, kind: RatingWidgetKind, at index: Int,
                 row: RatingWidgetRow, preserving pairs: [RatingWidgetRow]) -> RatingWidgetLayout {
        guard access.allows(kind), row.isAllowed(by: access) else { return layout }
        var result = moved(layout, kind: kind, to: index)
        // A gap beside the original card can change just its width.
        if !result.hasCustomOrder {
            result.arrange(layout.ordered(active: active, signedIn: signedIn, groups: groups))
        }
        result.place(row, preserving: pairs, access: access)
        return result
    }

    func hiding(_ layout: RatingWidgetLayout, kind: RatingWidgetKind) -> RatingWidgetLayout {
        guard visible(layout).contains(kind) else { return layout }
        var result = layout
        result.hide(kind)
        return result
    }

    func adding(_ layout: RatingWidgetLayout, kind: RatingWidgetKind) -> RatingWidgetLayout {
        guard access.allows(kind), !visible(layout).contains(kind) else { return layout }
        var result = layout
        result.add(kind, members: groups[kind] ?? [])
        return result
    }
}
