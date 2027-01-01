import Foundation

enum ArchiveDisplay {
    private static let clock: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = .autoupdatingCurrent
        f.dateFormat = "yyyy-MM-dd HH:mm"
        return f
    }()

    static func time(_ milliseconds: Int64) -> String {
        clock.string(from: Date(timeIntervalSince1970: Double(milliseconds) / 1000))
    }

    // Game timestamps are local wall dates. Do not shift them to the device's time zone.
    static func gameDay(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let day = raw.prefix { $0 != " " && $0 != "T" }.replacingOccurrences(of: "/", with: "-")
        let parts = day.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.utf8.allSatisfy { (48...57).contains($0) } }),
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]), y > 2000,
              DateComponents(year: y, month: m, day: d).isValidDate(in: Calendar(identifier: .gregorian))
        else { return nil }
        return day
    }

    static func level(_ song: SongData?, index: Int) -> (difficulty: DifficultyType, text: String) {
        let difficulty = DifficultyType.from(genre: song?.basicInfo.genre ?? "", index: index)
        let level = song.flatMap { song in
            song.chartArrayIndex(forRecordLevelIndex: index).flatMap { song.level[safe: $0] }
        }
        return (difficulty, [difficulty.shortName, level].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " "))
    }

    static func achievement(_ value: Double) -> String {
        String(format: "%.4f%%", locale: Locale(identifier: "en_US_POSIX"), value)
    }

    static func delta(_ before: Double, _ after: Double) -> String {
        String(format: "%+.4f", locale: Locale(identifier: "en_US_POSIX"), after - before)
    }

    static func mode(_ mode: SyncMode) -> String {
        switch mode {
        case .lxns: return SyncChannelKind.lxns.displayName
        case .divingFish: return SyncChannelKind.divingFish.displayName
        default: return mode.displayName
        }
    }

    static func badges(_ score: ArchiveScoreValue) -> String {
        [score.fc, score.fs].filter { !$0.isEmpty }.map { code in
            switch code {
            case "fcp", "app", "fsp", "fsdp": return code.dropLast().uppercased() + "+"
            default: return code.uppercased()
            }
        }.joined(separator: " · ")
    }

    static func scoreLine(_ score: ArchiveScoreValue) -> String {
        ["DX \(score.dxScore)", badges(score)].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

extension ArchiveChangeKind {
    var heading: String {
        switch self {
        case .achievement: return "达成率提升"
        case .dx: return "DX 分提升"
        case .badge: return "FC / FS 提升"
        case .newChart: return "新收录"
        case .restored: return "重新收录"
        case .correction: return "成绩修正"
        }
    }
}

extension ArchiveChange {
    var earnedGrade: String? {
        guard kind == .achievement, let before else { return nil }
        let grade = LXNSCatalogConverter.fallbackRateString(for: after.achievements)
        return LXNSCatalogConverter.fallbackRateString(for: before.achievements) == grade ? nil : grade
    }

    var rowText: (detail: String, tag: String) {
        let current = ArchiveDisplay.achievement(after.achievements)
        guard let before else { return (current, kind.heading) }
        if before.achievements != after.achievements {
            return (ArchiveDisplay.achievement(before.achievements) + " → " + current,
                    kind == .correction ? kind.heading : ArchiveDisplay.delta(before.achievements, after.achievements))
        }
        if before.dxScore != after.dxScore {
            return ("DX \(before.dxScore) → \(after.dxScore)",
                    kind == .correction ? kind.heading : "+\(after.dxScore - before.dxScore)")
        }
        let from = ArchiveDisplay.badges(before)
        let to = ArchiveDisplay.badges(after)
        return (from.isEmpty ? to : from + " → " + (to.isEmpty ? "未记录" : to), kind.heading)
    }
}

extension PlayerArchiveSnapshot {
    func subtitle(for player: PlayerIdentity) -> String {
        if let day = ArchiveDisplay.gameDay(profile?.firstPlayDate) {
            return day.replacingOccurrences(of: "-", with: ".") + " 开始游玩"
        }
        if case .singleProber(let channel) = player.syncPlan { return channel.displayName }
        return player.lastSyncText() ?? player.boundChannelsSummary
    }

    func equipment(for player: PlayerIdentity) -> [ArchiveEquippedItem] {
        if let profile { return profile.equipped }
        let decoration = player.resolvedDecoration
        return ArchiveEquippedItem.items(icon: decoration.iconId, plate: decoration.nameplateId,
                                         frame: decoration.frameId, partner: decoration.partnerId)
    }

    // Only offer jumps to batches the user can also pick on the graph.
    func earlierBatches(than seq: Int64) -> [Int64] {
        batches.reversed().lazy.filter { $0.rating != nil }.prefix(12)
            .filter { $0.seq < seq && !$0.isLegacy }.map(\.seq)
    }
}

struct ArchiveEquippedItem: Identifiable, Equatable {
    let id: String
    let name: String
    let number: Int

    static func items(icon: Int?, plate: Int?, frame: Int?, partner: Int?) -> [Self] {
        [("icon", "头像", icon), ("plate", "姓名框", plate),
         ("frame", "底板", frame), ("partner", "搭档", partner)].compactMap { kind, name, number in
            guard let number, number >= 0 else { return nil }
            return Self(id: kind, name: name, number: number)
        }
    }
}

extension ArchiveGameProfile {
    var details: [(title: String, value: String)] {
        var result = [(String, String)]()
        if let highestRating { result.append(("历史最高 Rating", String(highestRating))) }
        if let first = ArchiveDisplay.gameDay(firstPlayDate) { result.append(("首次游玩", first)) }
        if let last = ArchiveDisplay.gameDay(lastPlayDate) { result.append(("最近游玩", last)) }
        if let version = lastDataVersion, !version.isEmpty { result.append(("数据版本", version)) }
        return result
    }

    var equipped: [ArchiveEquippedItem] {
        ArchiveEquippedItem.items(icon: iconId, plate: nameplateId, frame: frameId, partner: partnerId)
    }
}
