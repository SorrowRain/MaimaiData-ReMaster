import Foundation

/// The provider's facts before best-score merging or catalog projection.
/// Source-specific fields never participate in an upload.
struct SourceSample: Sendable, Equatable {
    let source: String
    var coverage = "complete"
    var charts: [ArchiveChart] = []
    var fields: [String: String] = [:]

    func observation(for identity: PlayerIdentity) -> ArchiveObservation {
        let channel: SyncChannelKind = source == "lxns" ? .lxns : source == "divingFish" ? .divingFish : .selfHosted
        let link = identity.archiveLink(for: channel)
        return ArchiveObservation(source: source, bindingId: link.id, bindingVersion: link.version,
                                  coverage: coverage, charts: charts, fields: fields)
    }

    static func lxns(_ player: LXNSPlayer?, _ scores: [LXNSScore]) -> Self {
        var fields: [String: String] = [:]
        if let p = player {
            fields = scalarFields(["name": p.name, "rating": p.rating, "courseRank": p.courseRank,
                                  "classRank": p.classRank, "star": p.star, "uploadTime": p.uploadTime,
                                  "iconId": p.icon?.id, "namePlateId": p.namePlate?.id, "frameId": p.frame?.id,
                                  "trophyId": p.trophy?.id, "trophyName": p.trophy?.name, "trophyColor": p.trophy?.color])
        }
        return Self(source: "lxns", coverage: player == nil ? "partial" : "complete", charts: scores.map { s in
            ArchiveChart(key: "\(s.type):\(s.id):\(s.levelIndex)", songId: s.id, levelIndex: s.levelIndex,
                         type: s.type, achievements: String(s.achievements), dxScore: s.dxScore, rate: s.rate,
                         fc: s.fc, fs: s.fs, fields: scalarFields(["level": s.level, "dxRating": s.dxRating, "songName": s.songName]))
        }, fields: fields)
    }

    static func divingFish(_ response: ProberRecordsResponse) -> Self {
        Self(source: "divingFish", charts: response.scores.map { r in
            ArchiveChart(key: "\(r.type):\(r.songId):\(r.levelIndex)", songId: r.songId, levelIndex: r.levelIndex,
                         type: r.type, achievements: String(r.achievements), dxScore: r.reportedDX, rate: r.rate,
                         fc: r.fc, fs: r.fs, fields: scalarFields(["ds": r.ds, "ra": r.ra, "level": r.level, "title": r.title]))
        }, fields: scalarFields(["nickname": response.nickname]))
    }

    static func backend(_ response: SyncBackendResponse, full: Bool) -> [Self] {
        if !response.sourceSamples.isEmpty { return response.sourceSamples }
        let p = response.profile
        let fields = scalarFields(["userName": p.userName, "playerRating": p.playerRating,
            "iconId": p.iconId, "nameplateId": p.nameplateId, "trophyId": p.trophyId, "frameId": p.frameId,
            "partnerId": p.partnerId, "courseRank": p.courseRank, "classRank": p.classRank,
            "highestRating": p.highestRating, "playCount": p.playCount, "totalAwake": p.totalAwake,
            "lastDataVersion": p.lastDataVersion, "lastPlayDate": p.lastPlayDate])
        return [Self(source: full ? "backend.full" : "backend.quick", charts: response.records.map { r in
            ArchiveChart(key: "\(r.songId):\(r.levelIndex)", songId: r.songId, levelIndex: r.levelIndex,
                         achievements: String(r.achievements), dxScore: r.dxScore, fc: r.fc, fs: r.fs)
        }, fields: fields)]
    }

    static func scalarFields(_ values: [String: Any?]) -> [String: String] {
        values.compactMapValues { value in
            guard let value else { return nil }
            if let n = value as? Int { return String(n) }
            if let n = value as? Double, n.isFinite { return String(n) }
            if let s = value as? String, s.utf8.count <= 2048, let data = try? JSONEncoder().encode(s) {
                return String(decoding: data, as: UTF8.self)
            }
            return nil
        }
    }
}
