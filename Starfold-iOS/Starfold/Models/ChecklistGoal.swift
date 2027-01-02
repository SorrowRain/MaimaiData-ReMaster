import Foundation

enum CheckDisplayMode: Int, CaseIterable, Codable, Sendable {
    case sss = 0
    case fc = 1
    case ap = 2
    case fsd = 3
    case clear = 4

    static let standardModes: [CheckDisplayMode] = [.sss, .fc, .ap, .fsd]

    var title: String {
        switch self {
        case .sss: return "SSS"
        case .fc: return "FC"
        case .ap: return "AP"
        case .fsd: return "FSD"
        case .clear: return "CLEAR"
        }
    }

    func isCompleted(_ record: ProberRecord?) -> Bool {
        guard let record else { return false }
        switch self {
        case .sss:
            return record.achievements >= 100.0
        case .fc:
            return !record.fc.isEmpty
        case .ap:
            return record.fc == "ap" || record.fc == "app"
        case .fsd:
            return record.fs == "fsd" || record.fs == "fsdp"
        case .clear:
            return record.achievements >= 80.0
        }
    }
}

/// A projection choice, never a saved preference. Official chart requirements survive an incomplete catalog.
enum ChecklistRange: String, Sendable {
    case level = "本等级"
    case master = "紫谱"
    case masterAndRemaster = "紫白谱"
    case all = "全部难度"

    var completionText: String {
        switch self {
        case .level: return "已全部达成"
        case .master: return "紫谱已清"
        case .masterAndRemaster: return "紫白已清"
        case .all: return "全部难度已清"
        }
    }
}

/// The containing board already isolates the player and server. Never persist a slider position or difficulty.
struct ChecklistGoal: Codable, Hashable, Identifiable, Sendable {
    let isPlate: Bool
    let key: String
    let mode: CheckDisplayMode

    var id: String { "\(isPlate ? "plate" : "level"):\(key):\(mode.title)" }

    /// The slider omits ALL. Never round a saved level such as 13+ or fall back to another level.
    var levelIndex: Int? {
        guard !isPlate, mode != .clear, let index = MaimaiConstants.allLevels.firstIndex(of: key), index > 0 else {
            return nil
        }
        return index - 1
    }

    /// A missing saved goal must not use the default picker selection.
    func resolve(in scopes: [PlateCheckScope], region: MaimaiConstants.ServerRegion) -> PlateCheckScope? {
        guard isPlate, !key.isEmpty, key != PlateCheckScope.fallback.id else { return nil }
        let exact = scopes.filter { $0.id == key }
        if !exact.isEmpty { return exact.count == 1 ? exact[0] : nil }
        guard region == .cn, key.hasPrefix("current_") else { return nil }
        let version = String(key.dropFirst("current_".count))
        guard let spec = MaimaiConstants.cnVersionRegistry.first(where: { !$0.isClassicEra && $0.name == version }) else {
            return nil
        }
        let matches = scopes.filter { scope in
            guard case .explicitIds = scope.rule else { return false }
            return !scope.id.hasPrefix("current_") && scope.versionAsset == spec.asset && scope.goal == .standard
        }
        return matches.count == 1 ? matches[0] : nil
    }

    func supports(_ scope: PlateCheckScope) -> Bool {
        if scope.goal == .clear { return mode == .clear }
        return mode != .clear && (mode != .sss || scope.hasJiangBadge)
    }

    func primaryRange(hasRemaster: Bool) -> ChecklistRange {
        guard isPlate else { return .level }
        return hasRemaster ? .masterAndRemaster : .master
    }

    func title(for scope: PlateCheckScope?, range: ChecklistRange) -> String {
        let name = shortTitle(for: scope)
        return isPlate ? "\(name) · \(range.rawValue)" : name
    }

    func actionTitle(for scope: PlateCheckScope?) -> String {
        let name = shortTitle(for: scope)
        return isPlate ? name : "等级 \(name)"
    }

    func changeMessage(for scope: PlateCheckScope?, isSaved: Bool, layout: RatingWidgetLayout) -> String {
        let name = actionTitle(for: scope)
        guard isSaved else { return "已移除目标「\(name)」" }
        let hidden = layout.isHidden(widget) || !layout.shows(id)
        let hint = hidden ? "可在 Rating 页编辑布局以显示进度" : "可在 Rating 页查看进度"
        return "已将「\(name)」设为目标，\(hint)"
    }

    func shortTitle(for scope: PlateCheckScope?) -> String {
        guard isPlate else { return "\(key) · \(mode.title)" }
        let name = scope?.title.components(separatedBy: " · ").first ?? key
        if mode == .clear && scope?.goal == .clear { return name }
        guard let scope, !scope.id.hasPrefix("current_"), supports(scope), mode != .clear else {
            let label = name.hasPrefix("current_") ? String(name.dropFirst("current_".count)) : name
            let preview = scope?.id.hasPrefix("current_") == true ? "（预览）" : ""
            return "\(label)\(preview) · \(mode.title)"
        }
        let suffix: String
        switch mode {
        case .sss: suffix = "将"
        case .fc: suffix = "極"
        case .ap: suffix = "神"
        case .fsd: suffix = "舞舞"
        case .clear: suffix = ""
        }
        let names = name.components(separatedBy: " / ")
        let badges = names.map { $0.count == 1 ? $0 + suffix : "\($0) · \(mode.title)" }
        return badges.joined(separator: " / ")
    }
}

extension RatingBoard {
    /// Keep a saved preview's original ID so its deck position and open detail remain valid.
    func trackedChecklist(_ goal: ChecklistGoal, scopes: [PlateCheckScope], region: MaimaiConstants.ServerRegion) -> ChecklistGoal? {
        checklists.first { saved in
            saved == goal || (goal.isPlate && saved.mode == goal.mode &&
                saved.resolve(in: scopes, region: region)?.id == goal.key)
        }
    }

    mutating func setChecklist(_ goal: ChecklistGoal, tracked: Bool) {
        if tracked {
            if !checklists.contains(goal) { checklists.append(goal) }
            select(goal.id)
        } else {
            removeChecklist(goal)
        }
    }
}
