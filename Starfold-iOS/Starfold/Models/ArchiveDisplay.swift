import Foundation

enum ArchiveSection: String, CaseIterable {
    case overview = "总览"
    case plays = "常玩谱面"
    case changes = "成绩变化"
}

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

    static func delta(_ change: ArchiveScoreDelta) -> String {
        String(format: "%+.4f", locale: Locale(identifier: "en_US_POSIX"), change.after - change.before)
    }
}

struct ArchiveEquippedItem: Identifiable, Equatable {
    let id: String
    let name: String
    let number: Int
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
        [("icon", "头像", iconId), ("plate", "姓名框", nameplateId),
         ("frame", "底板", frameId), ("partner", "搭档", partnerId)].compactMap { kind, name, number in
            guard let number, number >= 0 else { return nil }
            return ArchiveEquippedItem(id: kind, name: name, number: number)
        }
    }
}
