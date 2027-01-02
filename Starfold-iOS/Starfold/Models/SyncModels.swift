import Foundation

enum SyncChannelKind: String, Codable, CaseIterable, Identifiable, Hashable {
    case selfHosted
    case lxns
    case divingFish

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .selfHosted: return "国服直连"
        case .lxns: return "落雪咖啡屋"
        case .divingFish: return "水鱼查分器"
        }
    }

    var shortName: String {
        switch self {
        case .selfHosted: return "国服"
        case .lxns: return "落雪"
        case .divingFish: return "水鱼"
        }
    }
}

enum ChannelBindingStatus: Equatable {
    case unavailable
    case unbound
    case bound
    case needsReauth
}

enum SyncOperationKind: Equatable {
    case bind
    case quickSync
    case fullSync
    case pullLXNS
    case pullDivingFish
    case pullMerged
    case writeback
}

enum SyncPlan: Equatable {
    case none
    case cnDirectQuick
    case singleProber(SyncChannelKind)
    case mergedProbers

    var actionTitle: String? {
        switch self {
        case .none: nil
        case .cnDirectQuick: "快速同步"
        case .singleProber, .mergedProbers: "同步成绩"
        }
    }
}

/// Shared pull phases, independent of finger speed and layout scale.
enum SyncPullPhase: Equatable {
    case idle, pulling, armed, refreshing

    static func resolve(fraction: Double, enabled: Bool, refreshing: Bool) -> Self {
        if refreshing { return .refreshing }
        guard enabled, fraction.isFinite, fraction > 0 else { return .idle }
        return fraction >= 1 ? .armed : .pulling
    }

    func message(action: String) -> String {
        switch self {
        case .idle: ""
        case .pulling: "继续下拉" + action
        case .armed: "松开" + action
        case .refreshing: "正在" + action
        }
    }
}

struct SyncOutcome: Equatable {
    let warningMessage: String?

    init(warningMessage: String? = nil) {
        self.warningMessage = warningMessage
    }
}

struct ActiveSyncTask: Equatable {
    let identityId: String?
    let operation: SyncOperationKind
}

enum SyncMode: String, Codable, CaseIterable, Hashable {
    case quick
    case full
    case lxns
    case divingFish

    var displayName: String {
        switch self {
        case .quick: return "快速同步"
        case .full: return "完整同步"
        case .lxns, .divingFish: return "同步成绩"
        }
    }
}

/// Player decoration (avatar / nameplate / trophy / ranks) carried per bound channel.
/// All fields are optional: a missing field means "not provided by this source",
/// so callers can retain the same account's previously known value instead of erasing it.
struct PlayerDecoration: Codable, Equatable, Hashable, Sendable {
    var iconId: Int?
    var nameplateId: Int?
    var trophyId: Int?
    var courseRank: Int?
    var classRank: Int?
    var trophyName: String?
    var trophyColor: String?
    /// Player frame (background plate) asset id. CN `GetUserDataApi.frameId`
    /// or LXNS `frame.id`; only positive values address a real asset.
    var frameId: Int?
    /// CN partner character id (`GetUserDataApi.partnerId`); LXNS has no counterpart.
    var partnerId: Int?
    /// Total awakening stars: CN `totalAwake`, LXNS `star`.
    var totalAwake: Int?

    init(
        iconId: Int? = nil,
        nameplateId: Int? = nil,
        trophyId: Int? = nil,
        courseRank: Int? = nil,
        classRank: Int? = nil,
        trophyName: String? = nil,
        trophyColor: String? = nil,
        frameId: Int? = nil,
        partnerId: Int? = nil,
        totalAwake: Int? = nil
    ) {
        self.iconId = iconId
        self.nameplateId = nameplateId
        self.trophyId = trophyId
        self.courseRank = courseRank
        self.classRank = classRank
        self.trophyName = trophyName
        self.trophyColor = trophyColor
        self.frameId = frameId
        self.partnerId = partnerId
        self.totalAwake = totalAwake
    }

    /// Only positive ids can address a decoration asset / trophy metadata record.
    var positiveIconId: Int? { iconId.flatMap { $0 > 0 ? $0 : nil } }
    var positiveNameplateId: Int? { nameplateId.flatMap { $0 > 0 ? $0 : nil } }
    var positiveTrophyId: Int? { trophyId.flatMap { $0 > 0 ? $0 : nil } }
    var positiveFrameId: Int? { frameId.flatMap { $0 > 0 ? $0 : nil } }
    var positivePartnerId: Int? { partnerId.flatMap { $0 > 0 ? $0 : nil } }

    /// LXNS spelling of `totalAwake`.
    var star: Int? { totalAwake }
}

struct SelfHostedBinding: Codable, Equatable, Hashable {
    let externalUserId: Int64
    var displayName: String
    var playerRating: Int?
    var boundAtEpochMs: Int64
    var iconId: Int? = nil
    var nameplateId: Int? = nil
    var trophyId: Int? = nil
    var courseRank: Int? = nil
    var classRank: Int? = nil
    var trophyName: String? = nil
    var trophyColor: String? = nil
    // Full CN player profile (`GetUserDataApi`), persisted when a full sync
    // provides it. All optional so legacy `player_identities_v3` JSON without
    // these keys decodes unchanged; quick sync (which omits them) retains
    // the values already stored for the same account.
    var frameId: Int? = nil
    var partnerId: Int? = nil
    var highestRating: Int? = nil
    var playCount: Int? = nil
    var totalAwake: Int? = nil
    var lastDataVersion: String? = nil
    var lastPlayDate: String? = nil

    enum CodingKeys: String, CodingKey {
        case externalUserId, displayName, playerRating, boundAtEpochMs, iconId
        case nameplateId, trophyId, courseRank, classRank, trophyName, trophyColor
        case frameId, partnerId, highestRating, playCount, totalAwake, lastDataVersion, lastPlayDate
    }

    init(
        externalUserId: Int64,
        displayName: String,
        playerRating: Int?,
        boundAtEpochMs: Int64,
        iconId: Int? = nil,
        nameplateId: Int? = nil,
        trophyId: Int? = nil,
        courseRank: Int? = nil,
        classRank: Int? = nil,
        trophyName: String? = nil,
        trophyColor: String? = nil,
        frameId: Int? = nil,
        partnerId: Int? = nil,
        highestRating: Int? = nil,
        playCount: Int? = nil,
        totalAwake: Int? = nil,
        lastDataVersion: String? = nil,
        lastPlayDate: String? = nil
    ) {
        self.externalUserId = externalUserId
        self.displayName = displayName
        self.playerRating = playerRating
        self.boundAtEpochMs = boundAtEpochMs
        self.iconId = iconId
        self.nameplateId = nameplateId
        self.trophyId = trophyId
        self.courseRank = courseRank
        self.classRank = classRank
        self.trophyName = trophyName
        self.trophyColor = trophyColor
        self.frameId = frameId
        self.partnerId = partnerId
        self.highestRating = highestRating
        self.playCount = playCount
        self.totalAwake = totalAwake
        self.lastDataVersion = lastDataVersion
        self.lastPlayDate = lastPlayDate
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.externalUserId = try c.decode(Int64.self, forKey: .externalUserId)
        self.displayName = try c.decodeIfPresent(String.self, forKey: .displayName) ?? ""
        self.playerRating = try c.decodeIfPresent(Int.self, forKey: .playerRating)
        self.boundAtEpochMs = try c.decodeIfPresent(Int64.self, forKey: .boundAtEpochMs) ?? 0
        self.iconId = try c.decodeIfPresent(Int.self, forKey: .iconId)
        self.nameplateId = try c.decodeIfPresent(Int.self, forKey: .nameplateId)
        self.trophyId = try c.decodeIfPresent(Int.self, forKey: .trophyId)
        self.courseRank = try c.decodeIfPresent(Int.self, forKey: .courseRank)
        self.classRank = try c.decodeIfPresent(Int.self, forKey: .classRank)
        self.trophyName = try c.decodeIfPresent(String.self, forKey: .trophyName)
        self.trophyColor = try c.decodeIfPresent(String.self, forKey: .trophyColor)
        self.frameId = try c.decodeIfPresent(Int.self, forKey: .frameId)
        self.partnerId = try c.decodeIfPresent(Int.self, forKey: .partnerId)
        self.highestRating = try c.decodeIfPresent(Int.self, forKey: .highestRating)
        self.playCount = try c.decodeIfPresent(Int.self, forKey: .playCount)
        self.totalAwake = try c.decodeIfPresent(Int.self, forKey: .totalAwake)
        self.lastDataVersion = try c.decodeIfPresent(String.self, forKey: .lastDataVersion)
        self.lastPlayDate = try c.decodeIfPresent(String.self, forKey: .lastPlayDate)
    }

    /// Applies a CN-direct profile onto this binding. Only positive asset ids
    /// overwrite (quick sync returns empty ids and must not erase known
    /// decoration); a changed trophy id clears stored trophy name/color so
    /// they can never describe a different trophy. Absent scalar fields
    /// (ranks, counters, version/date strings) retain the stored values.
    mutating func applyCNProfile(
        iconId: Int? = nil,
        nameplateId: Int? = nil,
        trophyId: Int? = nil,
        frameId: Int? = nil,
        partnerId: Int? = nil,
        courseRank: Int? = nil,
        classRank: Int? = nil,
        highestRating: Int? = nil,
        playCount: Int? = nil,
        totalAwake: Int? = nil,
        lastDataVersion: String? = nil,
        lastPlayDate: String? = nil
    ) {
        func positive(_ value: Int?) -> Int? { value.flatMap { $0 > 0 ? $0 : nil } }
        func cleaned(_ value: String?) -> String? {
            guard let value else { return nil }
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
        if let iconId = positive(iconId) { self.iconId = iconId }
        if let nameplateId = positive(nameplateId) { self.nameplateId = nameplateId }
        if let frameId = positive(frameId) { self.frameId = frameId }
        if let partnerId = positive(partnerId) { self.partnerId = partnerId }
        if let newTrophyId = positive(trophyId) {
            if positive(self.trophyId) != newTrophyId {
                self.trophyName = nil
                self.trophyColor = nil
            }
            self.trophyId = newTrophyId
        }
        if let courseRank { self.courseRank = courseRank }
        if let classRank { self.classRank = classRank }
        if let highestRating { self.highestRating = highestRating }
        if let playCount { self.playCount = playCount }
        if let totalAwake { self.totalAwake = totalAwake }
        if let lastDataVersion = cleaned(lastDataVersion) { self.lastDataVersion = lastDataVersion }
        if let lastPlayDate = cleaned(lastPlayDate) { self.lastPlayDate = lastPlayDate }
    }

    var decoration: PlayerDecoration {
        PlayerDecoration(
            iconId: iconId,
            nameplateId: nameplateId,
            trophyId: trophyId,
            courseRank: courseRank,
            classRank: classRank,
            trophyName: trophyName,
            trophyColor: trophyColor,
            frameId: frameId,
            partnerId: partnerId,
            totalAwake: totalAwake
        )
    }
}

struct LXNSBinding: Codable, Equatable, Hashable {
    static func personalTokenAccountKey(token: String, friendCode: Int64?) -> String {
        if let friendCode, friendCode > 0 { return "fc_\(friendCode)" }
        return "lxns_pt_\(token.sha256Hex.prefix(16))"
    }

    // Some legacy bindings carry the friend code only in the account key.
    var accountFriendCode: Int64? {
        guard accountKey.hasPrefix("fc_"), let code = Int64(accountKey.dropFirst(3)), code > 0 else { return nil }
        return code
    }

    var authMethod: ScoreAuthMethod
    var accountKey: String
    var displayName: String
    var friendCode: Int64?
    var hasWriteScope: Bool
    var boundAtEpochMs: Int64
    var iconId: Int? = nil
    var nameplateId: Int? = nil
    var trophyId: Int? = nil
    var courseRank: Int? = nil
    var classRank: Int? = nil
    var trophyName: String? = nil
    var trophyColor: String? = nil
    /// LXNS `frame.id` / `star` from the player payload; optional for legacy compatibility.
    var frameId: Int? = nil
    var star: Int? = nil

    enum CodingKeys: String, CodingKey {
        case authMethod, accountKey, displayName, friendCode, hasWriteScope, boundAtEpochMs, iconId
        case nameplateId, trophyId, courseRank, classRank, trophyName, trophyColor
        case frameId, star
    }

    init(
        authMethod: ScoreAuthMethod,
        accountKey: String,
        displayName: String,
        friendCode: Int64?,
        hasWriteScope: Bool,
        boundAtEpochMs: Int64,
        iconId: Int? = nil,
        nameplateId: Int? = nil,
        trophyId: Int? = nil,
        courseRank: Int? = nil,
        classRank: Int? = nil,
        trophyName: String? = nil,
        trophyColor: String? = nil,
        frameId: Int? = nil,
        star: Int? = nil
    ) {
        self.authMethod = authMethod
        self.accountKey = accountKey
        self.displayName = displayName
        self.friendCode = friendCode
        self.hasWriteScope = hasWriteScope
        self.boundAtEpochMs = boundAtEpochMs
        self.iconId = iconId
        self.nameplateId = nameplateId
        self.trophyId = trophyId
        self.courseRank = courseRank
        self.classRank = classRank
        self.trophyName = trophyName
        self.trophyColor = trophyColor
        self.frameId = frameId
        self.star = star
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.authMethod = try c.decodeIfPresent(ScoreAuthMethod.self, forKey: .authMethod) ?? .lxnsOAuth
        self.accountKey = try c.decodeIfPresent(String.self, forKey: .accountKey) ?? ""
        self.displayName = try c.decodeIfPresent(String.self, forKey: .displayName) ?? ""
        self.friendCode = try c.decodeIfPresent(Int64.self, forKey: .friendCode)
        self.hasWriteScope = try c.decodeIfPresent(Bool.self, forKey: .hasWriteScope) ?? false
        self.boundAtEpochMs = try c.decodeIfPresent(Int64.self, forKey: .boundAtEpochMs) ?? 0
        self.iconId = try c.decodeIfPresent(Int.self, forKey: .iconId)
        self.nameplateId = try c.decodeIfPresent(Int.self, forKey: .nameplateId)
        self.trophyId = try c.decodeIfPresent(Int.self, forKey: .trophyId)
        self.courseRank = try c.decodeIfPresent(Int.self, forKey: .courseRank)
        self.classRank = try c.decodeIfPresent(Int.self, forKey: .classRank)
        self.trophyName = try c.decodeIfPresent(String.self, forKey: .trophyName)
        self.trophyColor = try c.decodeIfPresent(String.self, forKey: .trophyColor)
        self.frameId = try c.decodeIfPresent(Int.self, forKey: .frameId)
        self.star = try c.decodeIfPresent(Int.self, forKey: .star)
    }

    /// Applies a freshly fetched LXNS decoration. Absent fields retain the
    /// current values; a new trophy id replaces the trio as a group.
    mutating func applyLXNSDecoration(_ decoration: PlayerDecoration) {
        func positive(_ value: Int?) -> Int? { value.flatMap { $0 > 0 ? $0 : nil } }
        func cleaned(_ value: String?) -> String? {
            guard let value else { return nil }
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
        if let iconId = decoration.positiveIconId { self.iconId = iconId }
        if let nameplateId = decoration.positiveNameplateId { self.nameplateId = nameplateId }
        if let frameId = decoration.positiveFrameId { self.frameId = frameId }
        if let trophyId = decoration.positiveTrophyId {
            let isSameTrophy = positive(self.trophyId) == trophyId
            self.trophyId = trophyId
            if let trophyName = cleaned(decoration.trophyName) {
                self.trophyName = trophyName
            } else if !isSameTrophy {
                self.trophyName = nil
            }
            if let trophyColor = cleaned(decoration.trophyColor) {
                self.trophyColor = trophyColor
            } else if !isSameTrophy {
                self.trophyColor = nil
            }
        }
        if let courseRank = decoration.courseRank { self.courseRank = courseRank }
        if let classRank = decoration.classRank { self.classRank = classRank }
        if let star = decoration.totalAwake { self.star = star }
    }

    var decoration: PlayerDecoration {
        PlayerDecoration(
            iconId: iconId,
            nameplateId: nameplateId,
            trophyId: trophyId,
            courseRank: courseRank,
            classRank: classRank,
            trophyName: trophyName,
            trophyColor: trophyColor,
            frameId: frameId,
            totalAwake: star
        )
    }
}

struct DivingFishBinding: Codable, Equatable, Hashable {
    var authMethod: ScoreAuthMethod
    var accountKey: String
    var username: String
    var nickname: String
    var boundAtEpochMs: Int64

    enum CodingKeys: String, CodingKey {
        case authMethod, accountKey, username, nickname, boundAtEpochMs
    }

    init(
        authMethod: ScoreAuthMethod,
        accountKey: String,
        username: String,
        nickname: String,
        boundAtEpochMs: Int64
    ) {
        self.authMethod = authMethod
        self.accountKey = accountKey
        self.username = username
        self.nickname = nickname
        self.boundAtEpochMs = boundAtEpochMs
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.authMethod = try c.decodeIfPresent(ScoreAuthMethod.self, forKey: .authMethod) ?? .divingFishPassword
        self.accountKey = try c.decodeIfPresent(String.self, forKey: .accountKey) ?? ""
        self.username = try c.decodeIfPresent(String.self, forKey: .username) ?? ""
        self.nickname = try c.decodeIfPresent(String.self, forKey: .nickname) ?? ""
        self.boundAtEpochMs = try c.decodeIfPresent(Int64.self, forKey: .boundAtEpochMs) ?? 0
    }
}

struct PlayerIdentity: Codable, Identifiable, Equatable, Hashable {
    let id: String
    var label: String
    var customNickname: String
    var hasMixedScoreSources: Bool
    var archiveLinks: [String: ArchiveLink] = [:]
    var selfHosted: SelfHostedBinding?
    var lxns: LXNSBinding?
    var divingFish: DivingFishBinding?
    var lastSyncMode: SyncMode?
    var lastSyncedAtEpochMs: Int64?
    var lastFullSyncAtEpochMs: Int64?

    enum CodingKeys: String, CodingKey {
        case id, label, customNickname, hasMixedScoreSources, archiveLinks
        case selfHosted, lxns, divingFish
        case lastSyncMode, lastSyncedAtEpochMs, lastFullSyncAtEpochMs
    }

    init(
        id: String = UUID().uuidString.lowercased(),
        label: String = "",
        customNickname: String = "",
        hasMixedScoreSources: Bool = false,
        selfHosted: SelfHostedBinding? = nil,
        lxns: LXNSBinding? = nil,
        divingFish: DivingFishBinding? = nil,
        lastSyncMode: SyncMode? = nil,
        lastSyncedAtEpochMs: Int64? = nil,
        lastFullSyncAtEpochMs: Int64? = nil
    ) {
        self.id = id.lowercased()
        self.label = label
        self.customNickname = customNickname
        self.hasMixedScoreSources = hasMixedScoreSources
        self.selfHosted = selfHosted
        self.lxns = lxns
        self.divingFish = divingFish
        self.lastSyncMode = lastSyncMode
        self.lastSyncedAtEpochMs = lastSyncedAtEpochMs
        self.lastFullSyncAtEpochMs = lastFullSyncAtEpochMs
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decode(String.self, forKey: .id).lowercased()
        self.label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        self.customNickname = try c.decodeIfPresent(String.self, forKey: .customNickname) ?? ""
        archiveLinks = try c.decodeIfPresent([String: ArchiveLink].self, forKey: .archiveLinks) ?? [:]
        self.hasMixedScoreSources = try c.decodeIfPresent(Bool.self, forKey: .hasMixedScoreSources) ?? false
        self.selfHosted = try c.decodeIfPresent(SelfHostedBinding.self, forKey: .selfHosted)
        self.lxns = try c.decodeIfPresent(LXNSBinding.self, forKey: .lxns)
        self.divingFish = try c.decodeIfPresent(DivingFishBinding.self, forKey: .divingFish)
        self.lastSyncMode = (try? c.decodeIfPresent(SyncMode.self, forKey: .lastSyncMode)) ?? nil
        self.lastSyncedAtEpochMs = try c.decodeIfPresent(Int64.self, forKey: .lastSyncedAtEpochMs)
        self.lastFullSyncAtEpochMs = try c.decodeIfPresent(Int64.self, forKey: .lastFullSyncAtEpochMs)
    }

    var hasAnyChannel: Bool {
        selfHosted != nil || lxns != nil || divingFish != nil
    }

    var boundChannelCount: Int {
        var count = 0
        if selfHosted != nil { count += 1 }
        if lxns != nil { count += 1 }
        if divingFish != nil { count += 1 }
        return count
    }

    var primaryDisplayName: String {
        let candidates = [
            selfHosted?.displayName ?? "",
            lxns?.displayName ?? "",
            divingFish?.nickname ?? "",
            divingFish?.username ?? "",
            label
        ]
        for item in candidates {
            let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty { return trimmed }
        }
        return "玩家档案"
    }

    var b50PlayerName: String {
        let trimmed = customNickname.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? primaryDisplayName : trimmed
    }

    /// Player avatar icon id: CN Direct wins over LXNS; only positive ids are usable.
    var resolvedIconId: Int? {
        if let iconId = selfHosted?.iconId, iconId > 0 { return iconId }
        if let iconId = lxns?.iconId, iconId > 0 { return iconId }
        return nil
    }

    /// Resolved decoration for this archive only (never another archive's bindings).
    ///
    /// Resolution is per-field with CN Direct taking precedence over LXNS, except
    /// that the trophy trio (`trophyId` / `trophyName` / `trophyColor`) is resolved
    /// as a group matched on the chosen trophy id: a name/color is only surfaced
    /// when it belongs to a source whose trophy id equals the resolved trophy id,
    /// so a CN trophy id can never be paired with another trophy's name/color.
    /// Asset ids (icon/nameplate/trophy) are only usable when positive; course and
    /// class ranks pass through as provided by the winning source.
    var resolvedDecoration: PlayerDecoration {
        let direct = selfHosted?.decoration ?? PlayerDecoration()
        let lxnsDecoration = lxns?.decoration ?? PlayerDecoration()

        func cleaned(_ value: String?) -> String? {
            guard let value else { return nil }
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }

        let trophyId = direct.positiveTrophyId ?? lxnsDecoration.positiveTrophyId
        let trophyName: String?
        let trophyColor: String?
        if let trophyId {
            // Prefer the winning source's own metadata; fall back to the other
            // source only when its trophy id is the very same id.
            let directMatches = direct.positiveTrophyId == trophyId
            let lxnsMatches = lxnsDecoration.positiveTrophyId == trophyId
            trophyName = cleaned(directMatches ? direct.trophyName : nil)
                ?? cleaned(lxnsMatches ? lxnsDecoration.trophyName : nil)
            trophyColor = cleaned(directMatches ? direct.trophyColor : nil)
                ?? cleaned(lxnsMatches ? lxnsDecoration.trophyColor : nil)
        } else {
            trophyName = nil
            trophyColor = nil
        }

        return PlayerDecoration(
            iconId: direct.positiveIconId ?? lxnsDecoration.positiveIconId,
            nameplateId: direct.positiveNameplateId ?? lxnsDecoration.positiveNameplateId,
            trophyId: trophyId,
            courseRank: direct.courseRank ?? lxnsDecoration.courseRank,
            classRank: direct.classRank ?? lxnsDecoration.classRank,
            trophyName: trophyName,
            trophyColor: trophyColor,
            frameId: direct.positiveFrameId ?? lxnsDecoration.positiveFrameId,
            partnerId: direct.positivePartnerId ?? lxnsDecoration.positivePartnerId,
            totalAwake: direct.totalAwake ?? lxnsDecoration.totalAwake
        )
    }

    /// Backfills trophy name/color fetched for `trophyId` (e.g. from the
    /// persistent trophy-metadata cache after a B50 render) onto whichever
    /// bound channel currently carries that exact trophy id. A binding whose
    /// trophy id differs is left untouched, so metadata can never be paired
    /// with a different trophy. Returns whether anything changed.
    mutating func applyTrophyMetadata(trophyId: Int, name: String, color: String) -> Bool {
        guard trophyId > 0 else { return false }
        let cleanedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanedName.isEmpty else { return false }
        let cleanedColor = color.trimmingCharacters(in: .whitespacesAndNewlines)
        var changed = false
        if var hosted = selfHosted, hosted.trophyId == trophyId {
            if hosted.trophyName != cleanedName { hosted.trophyName = cleanedName; changed = true }
            if hosted.trophyColor != cleanedColor { hosted.trophyColor = cleanedColor.isEmpty ? nil : cleanedColor; changed = true }
            if changed { selfHosted = hosted }
        }
        if var lxnsBinding = lxns, lxnsBinding.trophyId == trophyId {
            let before = lxnsBinding
            if lxnsBinding.trophyName != cleanedName { lxnsBinding.trophyName = cleanedName }
            if lxnsBinding.trophyColor != cleanedColor { lxnsBinding.trophyColor = cleanedColor.isEmpty ? nil : cleanedColor }
            if lxnsBinding != before { lxns = lxnsBinding; changed = true }
        }
        return changed
    }

    /// First grapheme of `primaryDisplayName` for the avatar fallback; ASCII letters are uppercased.
    var avatarInitial: String? {
        Self.avatarInitial(for: primaryDisplayName)
    }

    static func avatarInitial(for displayName: String) -> String? {
        let trimmed = displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first else { return nil }
        if let ascii = first.asciiValue, (65...90).contains(ascii) || (97...122).contains(ascii) {
            return first.uppercased()
        }
        return String(first)
    }

    var syncPlan: SyncPlan {
        if selfHosted != nil { return .cnDirectQuick }
        if lxns != nil && divingFish != nil { return .mergedProbers }
        if lxns != nil { return .singleProber(.lxns) }
        if divingFish != nil { return .singleProber(.divingFish) }
        return .none
    }

    var canUploadToProbers: Bool {
        !uploadTargets.isEmpty && (selfHosted != nil || (lxns != nil && divingFish != nil))
    }

    var boundChannelsSummary: String {
        var names: [String] = []
        if selfHosted != nil {
            names.append(SyncChannelKind.selfHosted.displayName)
        }
        if lxns != nil {
            names.append(needsLXNSReauthForWrite ? "落雪（需重新授权）" : "落雪")
        }
        if divingFish != nil {
            names.append("水鱼")
        }
        return names.isEmpty ? "未绑定" : names.joined(separator: " · ")
    }

    var needsLXNSReauthForWrite: Bool {
        guard let lxns else { return false }
        return lxns.authMethod == .lxnsOAuth && !lxns.hasWriteScope
    }

    var uploadTargets: [SyncChannelKind] {
        var targets: [SyncChannelKind] = []
        if lxns != nil && !needsLXNSReauthForWrite {
            targets.append(.lxns)
        }
        if divingFish != nil {
            targets.append(.divingFish)
        }
        return targets
    }

    func bindingStatus(for channel: SyncChannelKind, cnDirectAvailable: Bool) -> ChannelBindingStatus {
        switch channel {
        case .selfHosted:
            guard cnDirectAvailable else { return .unavailable }
            return selfHosted != nil ? .bound : .unbound
        case .lxns:
            guard lxns != nil else { return .unbound }
            return needsLXNSReauthForWrite ? .needsReauth : .bound
        case .divingFish:
            return divingFish != nil ? .bound : .unbound
        }
    }

    func lastSyncText(now: Date = Date(), calendar: Calendar = .current) -> String? {
        guard let epochMs = lastSyncedAtEpochMs, epochMs > 0 else { return nil }
        let syncedDate = Date(timeIntervalSince1970: Double(epochMs) / 1000.0)
        let timeComps = calendar.dateComponents([.hour, .minute], from: syncedDate)
        let timeText = String(format: "%02d:%02d", timeComps.hour ?? 0, timeComps.minute ?? 0)
        if calendar.isDate(syncedDate, inSameDayAs: now) {
            return "上次同步 今天 \(timeText)"
        }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now),
           calendar.isDate(syncedDate, inSameDayAs: yesterday) {
            return "上次同步 昨天 \(timeText)"
        }
        let dateComps = calendar.dateComponents([.month, .day], from: syncedDate)
        let dateText = String(format: "%02d-%02d", dateComps.month ?? 1, dateComps.day ?? 1)
        return "上次同步 \(dateText) \(timeText)"
    }
}

// MARK: - Split Keychain / Keystore Channel Secrets

struct SelfHostedEndpointConfig: Codable, Equatable {
    var serverBaseURL: String = ""
    var accessKey: String = ""

    var isConfigured: Bool {
        !serverBaseURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        !accessKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

protocol ChannelSecret: Codable {
    static var channel: SyncChannelKind { get }
    var accountKey: String? { get set }
}

extension PlayerIdentity {
    func bindingKey(for channel: SyncChannelKind) -> String? {
        switch channel {
        case .selfHosted: return selfHosted.map { String($0.externalUserId) }
        case .lxns: return lxns?.accountKey
        case .divingFish: return divingFish?.accountKey
        }
    }
}

struct SelfHostedSecret: ChannelSecret, Equatable {
    static let channel = SyncChannelKind.selfHosted
    var syncToken: String = ""
    var accountKey: String?
}

struct LXNSSecret: ChannelSecret, Equatable {
    static let channel = SyncChannelKind.lxns
    var personalToken: String = ""
    var accessToken: String = ""
    var refreshToken: String = ""
    var accessTokenExpiresAtEpochSec: Int64?
    var grantedScopes: String?
    var accountKey: String?

    func allowsWrite(fallback: Bool) -> Bool {
        grantedScopes?.split(whereSeparator: \.isWhitespace).contains("write_player") ?? fallback
    }
}

struct DivingFishSecret: ChannelSecret, Equatable {
    static let channel = SyncChannelKind.divingFish
    var username: String = ""
    var password: String = ""
    var cookie: String = ""
    var importToken: String = ""
    var accountKey: String?
}

// MARK: - Self-Hosted Proxy DTOs

struct SyncBackendBindRequest: Encodable {
    let qrContent: String
    let fullSync: Bool
}

struct SyncBackendFullRequest: Encodable {
    let qrContent: String
}

struct SyncBackendProfileDTO: Codable, Equatable {
    let userId: Int64
    let userName: String?
    let playerRating: Int?
    let iconId: Int?
    let nameplateId: Int?
    let trophyId: Int?
    // Full-profile fields (`GetUserDataApi` on the CN-direct path). The
    // explicit initializer defaults them to `nil` so older payloads/call
    // sites that omit them still decode/compile (a defaulted `let` would
    // drop out of the synthesized memberwise initializer entirely).
    let frameId: Int?
    let partnerId: Int?
    let courseRank: Int?
    let classRank: Int?
    let highestRating: Int?
    let playCount: Int?
    let totalAwake: Int?
    let lastDataVersion: String?
    let lastPlayDate: String?

    init(
        userId: Int64,
        userName: String?,
        playerRating: Int?,
        iconId: Int?,
        nameplateId: Int?,
        trophyId: Int?,
        frameId: Int? = nil,
        partnerId: Int? = nil,
        courseRank: Int? = nil,
        classRank: Int? = nil,
        highestRating: Int? = nil,
        playCount: Int? = nil,
        totalAwake: Int? = nil,
        lastDataVersion: String?,
        lastPlayDate: String?
    ) {
        self.userId = userId
        self.userName = userName
        self.playerRating = playerRating
        self.iconId = iconId
        self.nameplateId = nameplateId
        self.trophyId = trophyId
        self.frameId = frameId
        self.partnerId = partnerId
        self.courseRank = courseRank
        self.classRank = classRank
        self.highestRating = highestRating
        self.playCount = playCount
        self.totalAwake = totalAwake
        self.lastDataVersion = lastDataVersion
        self.lastPlayDate = lastPlayDate
    }
}

struct SyncBackendRecordDTO: Codable, Equatable {
    let songId: Int
    let levelIndex: Int
    let achievements: Double
    let dxScore: Int
    let fc: String?
    let fs: String?

    enum CodingKeys: String, CodingKey {
        case songId, levelIndex, achievements, dxScore, fc, fs
    }

    init(
        songId: Int,
        levelIndex: Int,
        achievements: Double,
        dxScore: Int = 0,
        fc: String? = nil,
        fs: String? = nil
    ) {
        self.songId = songId
        self.levelIndex = levelIndex
        self.achievements = achievements
        self.dxScore = dxScore
        self.fc = fc
        self.fs = fs
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.songId = try c.decode(Int.self, forKey: .songId)
        self.levelIndex = try c.decode(Int.self, forKey: .levelIndex)
        self.achievements = try c.decode(Double.self, forKey: .achievements)
        self.dxScore = try c.decodeIfPresent(Int.self, forKey: .dxScore) ?? 0
        self.fc = try c.decodeIfPresent(String.self, forKey: .fc)
        self.fs = try c.decodeIfPresent(String.self, forKey: .fs)
    }
}

struct SyncBackendResponse: Codable, Equatable {
    let syncToken: String?
    let mode: String
    let profile: SyncBackendProfileDTO
    let records: [SyncBackendRecordDTO]
    let recordCount: Int
    let syncedAtUnixMs: Int64
    let cached: Bool?
    // Sanitized observations only. Intentionally absent from CodingKeys and the upload payloads.
    var sourceSamples: [SourceSample] = []

    enum CodingKeys: String, CodingKey {
        case syncToken, mode, profile, records, recordCount, syncedAtUnixMs, cached
    }

    init(
        syncToken: String? = nil,
        mode: String,
        profile: SyncBackendProfileDTO,
        records: [SyncBackendRecordDTO] = [],
        recordCount: Int = 0,
        syncedAtUnixMs: Int64 = 0,
        cached: Bool? = nil
    ) {
        self.syncToken = syncToken
        self.mode = mode
        self.profile = profile
        self.records = records
        self.recordCount = recordCount
        self.syncedAtUnixMs = syncedAtUnixMs
        self.cached = cached
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.syncToken = try c.decodeIfPresent(String.self, forKey: .syncToken)
        self.mode = try c.decode(String.self, forKey: .mode)
        self.profile = try c.decode(SyncBackendProfileDTO.self, forKey: .profile)
        let decodedRecords = try c.decodeIfPresent([SyncBackendRecordDTO].self, forKey: .records) ?? []
        self.records = decodedRecords
        self.recordCount = try c.decodeIfPresent(Int.self, forKey: .recordCount) ?? decodedRecords.count
        self.syncedAtUnixMs = try c.decodeIfPresent(Int64.self, forKey: .syncedAtUnixMs) ?? 0
        self.cached = try c.decodeIfPresent(Bool.self, forKey: .cached)
    }
}

struct SyncBackendErrorEnvelope: Decodable {
    struct ErrorDetail: Decodable {
        let code: String
        let message: String
        let returnCode: Int?
        let retryAfterSec: Int?

        enum CodingKeys: String, CodingKey {
            case code, message, returnCode, retryAfterSec
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.code = try c.decodeIfPresent(String.self, forKey: .code) ?? ""
            self.message = try c.decodeIfPresent(String.self, forKey: .message) ?? ""
            self.returnCode = try c.decodeIfPresent(Int.self, forKey: .returnCode)
            self.retryAfterSec = try c.decodeIfPresent(Int.self, forKey: .retryAfterSec)
        }
    }
    let error: ErrorDetail
}

// MARK: - Third-Party Writeback Payloads

struct DivingFishUploadRecordDTO: Codable, Equatable {
    let achievements: Double
    let title: String
    let type: String
    let levelIndex: Int
    let fc: String
    let fs: String
    let dxScore: Int

    enum CodingKeys: String, CodingKey {
        case achievements, title, type
        case levelIndex = "level_index"
        case fc, fs, dxScore
    }
}

struct LXNSUploadScoreDTO: Codable, Equatable {
    let id: Int
    let levelIndex: Int
    let achievements: Double
    let fc: String?
    let fs: String?
    let dxScore: Int?
    let type: String

    enum CodingKeys: String, CodingKey {
        case id
        case levelIndex = "level_index"
        case achievements, fc, fs
        case dxScore = "dx_score"
        case type
    }
}

struct LXNSUploadScoresRequest: Codable, Equatable {
    let scores: [LXNSUploadScoreDTO]
}

// MARK: - Sync Result, Writeback Report & Local History Snapshot

struct WritebackChannelStatus: Equatable {
    let channel: SyncChannelKind
    let uploadedCount: Int
    let skippedCount: Int
    let errorMessage: String?

    var succeeded: Bool { errorMessage == nil }
}

struct WritebackSummary: Equatable {
    let results: [WritebackChannelStatus]

    var isAllSucceeded: Bool {
        results.allSatisfy(\.succeeded)
    }

    var hasAnySucceeded: Bool {
        results.contains(where: \.succeeded)
    }

    var summaryText: String {
        guard !results.isEmpty else { return "" }
        if isAllSucceeded {
            return "上传成功"
        }
        let succeededNames = results
            .filter(\.succeeded)
            .map(\.channel.shortName)
            .joined(separator: "、")
        let failedText = results
            .filter { !$0.succeeded }
            .map { "\($0.channel.shortName)上传失败：\($0.errorMessage ?? "请稍后重试")" }
            .joined(separator: "；")
        return succeededNames.isEmpty ? failedText : "\(succeededNames)上传成功，\(failedText)"
    }
}

struct SyncHistoryEntry: Codable, Equatable {
    let identityId: String
    let timestampEpochMs: Int64
    let syncMode: SyncMode
    let cnRating: Int
    let b35Rating: Int
    let b15Rating: Int
    let recordCount: Int
    let playedSongsCount: Int
    let isBadgeBaseline: Bool
}

/// Kept only with secure identity metadata. A removed binding must not make a
/// previously used archive look like an empty slot for an unrelated player.
struct ArchiveLink: Codable, Hashable {
    let id: String
    let version: Int64
    let accountProof: String?
    let friendProof: String?
}

extension PlayerIdentity {
    private func archiveProof(_ channel: SyncChannelKind, _ value: String?) -> String? {
        guard let value, !value.isEmpty else { return nil }
        return "\(id)|\(channel.rawValue)|\(value)".sha256Hex
    }

    func archiveLink(for channel: SyncChannelKind) -> ArchiveLink {
        if let saved = archiveLinks[channel.rawValue] { return saved }
        // Pre-upgrade identities already have a random UUID. The source name
        // is part of the database key, so old bindings need no extra keychain write.
        return ArchiveLink(id: id, version: 0, accountProof: nil, friendProof: nil)
    }

    private func friendProof(_ code: Int64?) -> String? {
        archiveProof(.lxns, code.flatMap { $0 > 0 ? "fc_\($0)" : nil })
    }

    // An OAuth subject identifies the login, not necessarily the same game player.
    private func verifiedLXNSFriendCode(_ reported: Int64?, forUpload: Bool = false) throws -> Int64? {
        let actual = reported.flatMap { $0 > 0 ? $0 : nil }
        let saved = archiveLink(for: .lxns).friendProof
        let known = [lxns?.friendCode, lxns?.accountFriendCode].compactMap { $0 }.filter { $0 > 0 }
        if actual == nil && (forUpload || saved != nil || !known.isEmpty) {
            throw MaimaiAPIError.invalidPayload("落雪未返回有效好友码，无法确认玩家身份，请稍后重试")
        }
        if known.contains(where: { $0 != actual }) || (saved != nil && saved != friendProof(actual)) {
            throw MaimaiAPIError.invalidPayload("落雪玩家与档案不一致，请通过「添加档案」绑定新玩家")
        }
        return actual
    }

    // Pin the first confirmed player before merging or uploading, without changing the binding generation.
    func confirmingLXNSPlayer(_ reported: Int64?, forUpload: Bool = false) throws -> PlayerIdentity {
        guard let lxns else { throw MaimaiAPIError.unauthorized("当前档案未绑定落雪咖啡屋") }
        guard let actual = try verifiedLXNSFriendCode(reported, forUpload: forUpload) else { return self }
        let link = archiveLink(for: .lxns)
        if lxns.friendCode == actual && link.friendProof != nil { return self }
        var updated = self
        updated.lxns?.friendCode = actual
        updated.archiveLinks[SyncChannelKind.lxns.rawValue] = ArchiveLink(
            id: link.id, version: link.version, accountProof: link.accountProof, friendProof: friendProof(actual))
        return updated
    }

    mutating func recordBindingChange(_ channel: SyncChannelKind, from previous: PlayerIdentity?) throws {
        let existing = previous?.archiveLink(for: channel)
        let oldKey = previous?.bindingKey(for: channel)
        let previousProof = archiveProof(channel, oldKey) ?? existing?.accountProof
        let oldBinding = channel == .lxns ? previous?.lxns : nil
        let newBinding = channel == .lxns ? lxns : nil
        let oldCode = oldBinding?.friendCode.flatMap { $0 > 0 ? $0 : nil } ?? oldBinding?.accountFriendCode
        let previousFriend = existing?.friendProof ?? friendProof(oldCode)
        let nextFriend = friendProof(newBinding?.friendCode)
        if let newBinding {
            _ = try previous?.verifiedLXNSFriendCode(newBinding.friendCode)
            if newBinding.accountKey.hasPrefix("fc_"),
               newBinding.accountFriendCode == nil || newBinding.accountFriendCode != newBinding.friendCode {
                throw MaimaiAPIError.invalidPayload("落雪好友码与账号不匹配，请重新绑定")
            }
        }
        let nextProof = archiveProof(channel, bindingKey(for: channel))
        if nextProof != nil, previousProof != nil, nextProof != previousProof,
           previousFriend == nil || previousFriend != nextFriend {
            throw MaimaiAPIError.unauthorized("此档案已有其他账号的成绩，请通过「添加档案」绑定新账号")
        }
        guard (0..<Int64.max).contains(existing?.version ?? 0) else {
            throw MaimaiAPIError.unauthorized("档案绑定版本异常，已保留原数据")
        }
        archiveLinks[channel.rawValue] = ArchiveLink(
            id: oldKey == nil && previous?.archiveLinks[channel.rawValue] == nil
                ? UUID().uuidString.lowercased() : (existing?.id ?? id),
            version: (existing?.version ?? 0) + 1,
            accountProof: nextProof ?? previousProof, friendProof: nextFriend ?? previousFriend)
    }
}
