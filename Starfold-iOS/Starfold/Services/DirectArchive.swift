import Foundation

/// A fresh instance belongs to one direct operation. No session, account IDs,
/// or unfiltered payloads cross the API boundary.
final class DirectArchive: @unchecked Sendable {
    typealias Policy = [String: [String: String]]
    static let policy: Policy = {
        guard let url = Bundle.main.url(forResource: "player_fields_v1", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let rules = try? JSONDecoder().decode(Policy.self, from: data) else { return [:] }
        return rules
    }()
    static func profileSource(_ api: String) -> String? {
        switch api {
        case "GetUserDataApi": return "cn.profile"
        case "GetUserPreviewApi": return "cn.preview"
        case "GetUserRivalDataApi": return "cn.rival"
        default: return nil
        }
    }
    private let lock = NSLock()
    private var profiles = [String: SourceSample]()
    private var music = [ArchiveChart]()

    func profile(_ source: String, data: Data, expected: Int64) throws {
        let parsed = try Self.parseProfile(source, data: data, expected: expected)
        lock.withLock { profiles[source] = parsed }
    }

    static func parseProfile(_ source: String, data: Data, expected: Int64) throws -> SourceSample {
        guard let rules = policy[source],
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw CNDirectSyncError(.badPayload)
        }
        let body: [String: Any]?
        switch source {
        case "cn.profile": body = root["userData"] as? [String: Any]
        case "cn.rival": body = root["userRivalData"] as? [String: Any]
        default: body = root
        }
        guard let body else { return SourceSample(source: source, coverage: "failed") }
        for row in [root, body] {
            for name in ["userId", "rivalId"] where row[name] != nil {
                guard let id = row[name] as? NSNumber, CFGetTypeID(id) != CFBooleanGetTypeID(),
                      id.stringValue == String(expected) else {
                    throw CNDirectSyncError(.badPayload)
                }
            }
        }
        func integer(_ value: Any) -> String? {
            guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                  Int64(n.stringValue) != nil else { return nil }
            return n.stringValue
        }
        var sample = SourceSample(source: source)
        for (key, kind) in rules {
            guard let raw = body[key] else { continue }
            if raw is NSNull { sample.fields[key] = "null"; continue }
            switch kind {
            case "int": sample.fields[key] = integer(raw)
            case "bool":
                if let v = raw as? NSNumber, CFGetTypeID(v) == CFBooleanGetTypeID() {
                    sample.fields[key] = v.boolValue ? "true" : "false"
                }
            case "text": sample.fields[key] = SourceSample.scalarFields([key: raw as? String])[key]
            case "ints":
                if let values = raw as? [Any], values.count <= 256 {
                    let slots = values.compactMap { $0 is NSNull ? "null" : integer($0) }
                    if slots.count == values.count { sample.fields[key] = "[" + slots.joined(separator: ",") + "]" }
                }
            default: break
            }
            if sample.fields[key] == nil { sample.coverage = "partial" }
        }
        return sample
    }

    func append(_ charts: [ArchiveChart]) { lock.withLock { music.append(contentsOf: charts) } }

    func finish(full: Bool) -> [SourceSample] {
        lock.withLock {
            defer { profiles.removeAll(); music.removeAll() }
            let required = full ? "cn.profile" : "cn.rival"
            if profiles[required] == nil { profiles[required] = SourceSample(source: required, coverage: "failed") }
            return profiles.values.sorted { $0.source < $1.source }
                + [SourceSample(source: full ? "cn.full" : "cn.quick", charts: music)]
        }
    }
}

extension CNDirectSyncEngine.MusicPage {
    /// The response's own identity and declared lengths must agree. A normal
    /// empty final page is allowed, a page promising further results is not.
    func validatedSongs(full: Bool, expected: Int64) throws -> [Song] {
        guard userId == nil || userId == expected, rivalId == nil || rivalId == expected,
              let songs = full ? userMusicList : userRivalMusicList,
              !songs.isEmpty || (nextIndex ?? 0) <= 0,
              length == nil || length == songs.count else { throw CNDirectSyncError(.badPayload) }
        for song in songs {
            guard let details = full ? song.userMusicDetailList : song.userRivalMusicDetailList,
                  song.length == nil || song.length == details.count else { throw CNDirectSyncError(.badPayload) }
        }
        return songs
    }
}

extension CNDirectSyncEngine.MusicPage.Detail {
    func archived(songId: Int, full: Bool) throws -> ArchiveChart {
        guard songId > 0, let level, level >= 0,
              !full || (playCount ?? -1) >= 0,
              (full && playCount == 0) || (achievement != nil && deluxscoreMax != nil) else {
            throw CNDirectSyncError(.badPayload)
        }
        let extras = SourceSample.scalarFields(["scoreRank": scoreRank, "extNum1": extNum1, "extNum2": extNum2,
                                                "comboStatus": comboStatus, "syncStatus": syncStatus, "achievement": achievement])
        return ArchiveChart(key: "\(songId):\(level)", songId: songId, levelIndex: level,
            achievements: achievement.map { String(CNDirectSyncEngine.scaleAchievement($0)) },
            dxScore: deluxscoreMax, playCount: playCount, rate: scoreRank.map { String($0) },
            fc: comboStatus.map(CNDirectSyncEngine.mapComboStatus), fs: syncStatus.map(CNDirectSyncEngine.mapSyncStatus),
            fields: extras)
    }
}
