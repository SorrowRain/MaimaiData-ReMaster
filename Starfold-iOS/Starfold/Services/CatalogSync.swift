import Foundation

/// The intent belongs to this batch, even while an unrelated resource retry is running.
enum CatalogRequest: Sendable {
    case automatic, unknownSong, manual, retryIncomplete

    var userInitiated: Bool { self == .manual || self == .retryIncomplete }
}

/// An origin download may already contain changes missing from a signed
/// publication. Only a newer release may supersede it, even on manual refresh.
struct CatalogSyncMode: Equatable, Sendable {
    let allowOrigin: Bool
    let signedVersion: Int64
    let originThrough: Int64?

    static let refresh = Self(allowOrigin: true, signedVersion: 0, originThrough: nil)
    static let signedOnly = Self(allowOrigin: false, signedVersion: 0, originThrough: nil)

    func accepts(_ release: CatalogRelease, for key: CatalogSync.Key) -> Bool {
        let version = release.configVersion
        guard version > 0, version >= signedVersion else { return false }
        // A newer manifest can reuse a stale object when its source was unavailable.
        guard let originThrough else { return true }
        guard let verifiedAt = key.verifiedAt(in: release) else { return false }
        return version > originThrough && verifiedAt > originThrough
    }
}

enum CatalogSyncSource: Equatable, Sendable {
    case signed(Int64)
    case origin(observedVersion: Int64)
}

enum CatalogSyncTarget: String, CaseIterable, Sendable {
    case songs, aliases, plate, overseas, stats

    var retryKey: String { "catalog_retry_\(rawValue)" }
    var versionKey: String { "catalog_signed_version_\(rawValue)" }
    var originKey: String { "catalog_origin_version_\(rawValue)" }
    private var cooldown: TimeInterval { self == .stats ? 5 * 60 : 10 * 60 }
    private var interval: TimeInterval { (self == .stats ? 5 : 7) * 24 * 3600 }

    func retryDate(attempted: Date?, now: Date = Date()) -> Date? {
        guard let attempted, attempted <= now else { return nil }
        return attempted.addingTimeInterval(cooldown)
    }

    private var sourceKey: CatalogSync.Key {
        switch self {
        case .songs: .songs
        case .aliases: .aliases
        case .plate: .plate
        case .overseas: .zetaraku  // Both overseas keys check the earlier verification.
        case .stats: .stats
        }
    }

    static func unknownSongDue(attempted: Date?, now: Date) -> Bool {
        CatalogPolicy.needsRefresh(attempted, now: now, interval: 12 * 3600)
    }

    func mode(lastSync: Date?, signedVersion: Int64 = 0, originVersion: Int64? = nil, attempted: Date?,
              now: Date, request: CatalogRequest = .automatic, backfill: Bool = false,
              publication: CatalogRelease? = nil, reapplyAliases: Bool = false,
              overseasMap: DXDataIdMap? = nil) -> CatalogSyncMode? {
        let force = request == .manual
        let retryIncomplete = request == .retryIncomplete
        // A valid old pair stays usable and keeps its origin timestamp. An empty index is already rebuilt.
        let rebuild = self == .overseas && CatalogSync.Overseas.needsRebuild(overseasMap)
        // A manual repair skips completed datasets. Unknown-song refreshes are still automatic.
        if retryIncomplete, lastSync != nil, attempted == nil, !reapplyAliases, !rebuild { return nil }
        // Successful aliases may only cover the seed. Applying them to new songs is unfinished work.
        let manualReplay = self == .aliases && reapplyAliases && request.userInitiated
        let retryFailure = attempted != nil && request.userInitiated
        if !retryFailure && !manualReplay {
            guard CatalogPolicy.needsRefresh(attempted, now: now, interval: cooldown) else { return nil }
            if originVersion != nil && !CatalogPolicy.needsRefresh(lastSync, now: now, interval: cooldown) { return nil }
        }
        let refresh = request == .unknownSong || retryFailure || manualReplay || CatalogPolicy.needsRefresh(
            lastSync, now: now, interval: force || backfill ? cooldown : interval
        )
        let publishedVersion = publication?.configVersion
        // A new publication can be applied before the origin refresh interval.
        // A matching version is sufficient only if the local payload survived.
        if !force || manualReplay, lastSync != nil, signedVersion > 0, let publishedVersion, publishedVersion <= signedVersion {
            // Aliases may have been applied to the seed while the songs request failed.
            let replay = rebuild || (self == .aliases && reapplyAliases) || (retryIncomplete && attempted != nil)
            guard replay, originVersion == nil, publishedVersion == signedVersion else { return nil }
            return CatalogSyncMode(allowOrigin: false, signedVersion: signedVersion, originThrough: nil)
        }
        // A manual or region-switch request may have no probe. Rebuilding alone never enables origin.
        guard refresh || rebuild || (!force && (signedVersion == 0 || originVersion != nil || publishedVersion != nil)) else {
            return nil
        }

        // Only downloads made by this code have an origin marker. In particular
        // a pre-upgrade seed timestamp must not impose a publication-version floor.
        var through = originVersion
        if let originVersion, let lastSync, lastSync <= now, lastSync.timeIntervalSince1970 > 0 {
            through = max(originVersion, Int64(lastSync.timeIntervalSince1970))
        }
        let mode = CatalogSyncMode(allowOrigin: refresh, signedVersion: signedVersion, originThrough: through)
        // Skip a known stale signed-only probe before starting a download or recording a failure.
        if !force, lastSync != nil, !mode.allowOrigin, let publication, !mode.accepts(publication, for: sourceKey) {
            return nil
        }
        return mode
    }
}

/// One operation uses one release, including a failed result.
actor CatalogReleasePin {
    private var request: Task<CatalogRelease, Error>?
    private(set) var wasCancelled = false

    func recordCancellation() { wasCancelled = true }

    var unavailable: Bool {
        get async {
            guard let request, case .failure = await request.result else { return false }
            return true
        }
    }

    func resolve(_ fetch: @escaping @Sendable () async throws -> CatalogRelease) async throws -> CatalogRelease {
        if let request { return try await request.value }
        let task = Task { try await fetch() }
        request = task
        return try await task.value
    }
}

/// One instance per refresh. Every consumer, including concurrent stats and
/// overseas requests, observes the same signed manifest or the same failure.
struct CatalogSync: Sendable {
    enum Key: String, Sendable {
        case songs, aliases, plate, zetaraku, dxrating, stats, music

        func verifiedAt(in release: CatalogRelease) -> Int64? {
            switch self {
            case .zetaraku, .dxrating:
                guard let songs = release.verifiedAt[Key.zetaraku.rawValue],
                      let mapping = release.verifiedAt[Key.dxrating.rawValue] else { return nil }
                return min(songs, mapping)
            default:
                return release.verifiedAt[rawValue]
            }
        }
    }

    struct Download<Value: Sendable>: Sendable {
        let value: Value
        let source: CatalogSyncSource
        var version: Int64? {
            if case .signed(let version) = source { return version }
            return nil
        }
    }

    /// The joined lookup and the songs must survive a restart as one unit.
    struct Overseas: Codable, Sendable {
        let catalog: ZetarakuCatalog
        let idMap: DXDataIdMap

        static func needsRebuild(_ map: DXDataIdMap?) -> Bool {
            map != nil && map?.utageByTitle == nil
        }

        static func needsFirstProjection(region: MaimaiConstants.ServerRegion,
                                         displayedRegion: MaimaiConstants.ServerRegion?, songs: [SongData]) -> Bool {
            region != .cn && (region != displayedRegion || !songs.contains { $0.isDisabled != true })
        }
    }

    /// The CN branch may still be waiting for aliases or plates when the overseas pair is ready.
    @MainActor
    static func syncRegions<CN: Sendable>(
        overseasMode: CatalogSyncMode?,
        cn: @MainActor @Sendable () async -> CN,
        overseas: @MainActor (CatalogSyncMode) async -> Error?,
        publishIfEmpty: @MainActor () async -> Int?
    ) async -> (CN, Error?, Int?) {
        async let result = cn()
        guard let overseasMode else { return (await result, nil, nil) }
        let error = await overseas(overseasMode)
        let projection = error == nil ? await publishIfEmpty() : nil
        return (await result, error, projection)
    }

    /// Keep only candidate IDs. A later full sync can remove scores while a catalog batch runs.
    struct PendingSongs {
        struct Scope: Equatable {
            let identityId: String
            let identityEpoch: Int
            let regionEpoch: Int
        }

        private var owner: Scope?
        private var ids = Set<Int>()

        mutating func enqueue(_ records: [ProberRecord], scope: Scope, known: [Int: SongData]) {
            if owner != scope { ids.removeAll() }
            owner = scope
            for record in records where record.songId > 0 && known[record.songId] == nil {
                ids.insert(record.songId)
            }
        }

        mutating func take(scope: Scope?, records: [ProberRecord], known: [Int: SongData], busy: Bool = false) -> Set<Int> {
            guard !busy else { return [] }
            defer { self = Self() }
            guard let scope, scope == owner, !ids.isEmpty else { return [] }
            return Set(records.lazy.map(\.songId).filter { [ids] in ids.contains($0) && known[$0] == nil })
        }
    }

    typealias Reader = @Sendable (Key) async throws -> Data
    let request: CatalogRequest
    private let pin = CatalogReleasePin()
    private let release: @Sendable () async throws -> CatalogRelease
    private let dataset: @Sendable (String, CatalogRelease) async throws -> Data
    private let direct: Reader

    init(request: CatalogRequest = .automatic,
         release: @escaping @Sendable (CatalogRequest) async throws -> CatalogRelease = {
             let value = try await CatalogCDN.shared.release(request: $0)
             await CatalogAssets.shared.observe(value)
             return value
         },
         dataset: @escaping @Sendable (String, CatalogRelease) async throws -> Data = { try await CatalogCDN.shared.dataset($0, in: $1) },
         direct: @escaping Reader = { try await MaimaiAPI.fetchPublicData($0) }) {
        self.request = request
        self.release = { try await release(request) }
        self.dataset = dataset
        self.direct = direct
    }

    /// The probe and all subsequent dataset reads share the same result, including a failed check.
    func publishedRelease() async -> CatalogRelease? {
        try? await observingCancellation { try await pin.resolve(release) }
    }

    // Individual datasets handle their own errors so other branches can finish.
    // Remember a transport cancellation even when those handlers return normally.
    func manifestUnavailable() async throws -> Bool {
        try Task.checkCancellation()
        if await pin.wasCancelled { throw CancellationError() }
        return await pin.unavailable
    }

    private func observingCancellation<T>(_ operation: () async throws -> T) async throws -> T {
        do { return try await operation() }
        catch {
            if CatalogPolicy.isCancellation(error) {
                await pin.recordCancellation()
                throw CancellationError()
            }
            throw error
        }
    }

    private func load<T: Sendable>(_ mode: CatalogSyncMode, _ read: @Sendable (@escaping Reader) async throws -> T)
        async throws -> Download<T> {
        try await observingCancellation { try await fetch(mode, read) }
    }

    /// Fall back on transport, decoding or semantic rejection. Persistence
    /// happens outside this scope, so a disk failure never starts more downloads.
    private func fetch<T: Sendable>(_ mode: CatalogSyncMode, _ read: @Sendable (@escaping Reader) async throws -> T)
        async throws -> Download<T> {
        try Task.checkCancellation()
        var observed = max(mode.signedVersion, mode.originThrough ?? 0)
        do {
            let snapshot = try await pin.resolve(release)
            try Task.checkCancellation()
            observed = max(observed, snapshot.configVersion)
            let value = try await read { key in
                guard mode.accepts(snapshot, for: key) else {
                    throw MaimaiAPIError.invalidPayload("镜像尚未核验更新的数据，已保留本地数据")
                }
                return try await dataset(key.rawValue, snapshot)
            }
            return Download(value: value, source: .signed(snapshot.configVersion))
        } catch {
            try Task.checkCancellation()
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            guard mode.allowOrigin else { throw error }
            return Download(value: try await read(direct), source: .origin(observedVersion: observed))
        }
    }

    func songs(replacing baseline: [SongData], mode: CatalogSyncMode = .refresh,
               unknownSongIDs: Set<Int> = []) async throws -> Download<[SongData]> {
        let decode: @Sendable (@escaping Reader) async throws -> [SongData] = { read in
            let response = try JSONDecoder().decode(LXNSSongListResponse.self, from: try await read(.songs))
            let converted = LXNSCatalogConverter.convertCatalog(
                songResponse: response, aliasResponse: nil, existingBaseline: baseline
            )
            let previous = baseline.compactMap { Int($0.basicInfo.version) }.max() ?? 0
            let newest = converted.songs.compactMap { Int($0.basicInfo.version) }.max() ?? 0
            guard !response.versions.isEmpty,
                  CatalogPolicy.accepts(converted.songs.count, replacing: baseline.count),
                  CatalogPolicy.cnMajor(newest) == CatalogPolicy.cnMajor(converted.latestMajorVersion),
                  CatalogPolicy.acceptsVersion(newest, replacing: previous),
                  CatalogPolicy.acceptsVersion(converted.latestMajorVersion, replacing: previous) else {
                throw MaimaiAPIError.invalidPayload("国服曲库为空、版本回退或异常缩减，已保留原有曲库")
            }
            guard unknownSongIDs.isEmpty || converted.songs.contains(where: { unknownSongIDs.contains($0.numericId) }) else {
                throw MaimaiAPIError.invalidPayload("曲库尚未收录待确认曲目，已保留原有曲库")
            }
            return converted.songs
        }
        let candidate = try await load(mode, decode)
        guard !unknownSongIDs.isEmpty, mode.allowOrigin, let version = candidate.version else { return candidate }
        let missing = unknownSongIDs.subtracting(candidate.value.lazy.map(\.numericId))
        guard !missing.isEmpty else { return candidate }

        // A partly useful mirror can still be better than the origin. Never
        // discard a resolved ID, or issue a second origin request after fallback.
        do {
            try Task.checkCancellation()
            let replacement = try await decode(direct)
            let remaining = unknownSongIDs.subtracting(replacement.lazy.map(\.numericId))
            guard remaining.isStrictSubset(of: missing) else { return candidate }
            return Download(value: replacement, source: .origin(observedVersion: version))
        } catch {
            try Task.checkCancellation()
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            return candidate
        }
    }

    struct AliasUpdate: Sendable {
        let value: [SongData]
        let response: LXNSAliasListResponse
        // A local replay does not advance a download receipt.
        let source: CatalogSyncSource?
    }

    func aliases(for songs: [SongData], mode: CatalogSyncMode = .refresh,
                 replay: LXNSAliasListResponse? = nil) async throws -> AliasUpdate {
        try Task.checkCancellation()
        if let replay, let value = try? CatalogPolicy.applying(replay, to: songs) {
            return AliasUpdate(value: value, response: replay, source: nil)
        }
        let download = try await load(mode) { read in
            let response = try JSONDecoder().decode(LXNSAliasListResponse.self, from: try await read(.aliases))
            return try (CatalogPolicy.applying(response, to: songs), response)
        }
        return AliasUpdate(value: download.value.0, response: download.value.1, source: download.source)
    }

    func plates(replacing count: Int, mode: CatalogSyncMode = .refresh) async throws -> Download<CNPlateCatalog> {
        try await load(mode) { read in
            let response = try JSONDecoder().decode(LXNSPlateListResponse.self, from: try await read(.plate))
            let catalog = LXNSCatalogConverter.extractPlateCatalog(from: response)
            guard CatalogPolicy.accepts(catalog.groups.count, replacing: count) else {
                throw MaimaiAPIError.invalidPayload("牌子规则为空或异常缩减，已保留原有规则")
            }
            return catalog
        }
    }

    func stats(replacing count: Int, mode: CatalogSyncMode = .refresh)
        async throws -> Download<(raw: Data, stats: ChartStatsResponse)> {
        try await load(mode) { read in
            let raw = try await read(.stats)
            let stats = try JSONDecoder().decode(ChartStatsResponse.self, from: raw)
            guard CatalogPolicy.accepts(CatalogPolicy.usableStats(stats), replacing: count) else {
                throw MaimaiAPIError.invalidPayload("拟合数据为空或异常缩减，已保留原有数据")
            }
            return (raw, stats)
        }
    }

    func overseas(replacing previous: ZetarakuCatalog?, previousMap: DXDataIdMap?,
                  mode: CatalogSyncMode = .refresh) async throws -> Download<Overseas> {
        try await load(mode) { read in
            // A failure on either side retries BOTH against the original sources.
            async let songs = read(.zetaraku)
            async let mapping = read(.dxrating)
            let catalog = try JSONDecoder().decode(ZetarakuCatalog.self, from: try await songs)
            let dx = try JSONDecoder().decode(DXDataRawCatalog.self, from: try await mapping)
            let idMap = DXDataIdMap.extract(from: dx)
            let previousHistory = previousMap?.versionConstantsByKey?.count ?? 0
            guard CatalogPolicy.acceptsZetaraku(catalog, replacing: previous),
                  CatalogPolicy.accepts(idMap.idsByKey.count, replacing: previousMap?.idsByKey.count ?? 0),
                  previousHistory == 0 || CatalogPolicy.accepts(idMap.versionConstantsByKey?.count ?? 0, replacing: previousHistory) else {
                throw MaimaiAPIError.invalidPayload("外服曲库或曲目 ID 映射为空或异常缩减")
            }
            return Overseas(catalog: catalog, idMap: idMap)
        }
    }

    func musicTitles() async throws -> Download<[Int: String]> {
        try await load(.refresh) { read in
            let titles = try MaimaiAPI.decodeDivingFishMusicTitles(try await read(.music))
            guard !titles.isEmpty else { throw MaimaiAPIError.invalidPayload("水鱼曲名列表为空") }
            return titles
        }
    }

    static func trophy(_ id: Int, in data: Data) throws -> TrophyMetadata? {
        struct Response: Decodable { let trophies: [LXNSTrophy] }
        guard id > 0,
              let item = try JSONDecoder().decode(Response.self, from: data).trophies.first(where: { $0.id == id }),
              let name = item.name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return TrophyMetadata(name: name, color: item.color?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "")
    }

    static func persist<T: Encodable & Sendable>(_ value: T, to url: URL) async throws {
        try await Task.detached(priority: .utility) {
            try JSONEncoder().encode(value).write(to: url, options: .atomic)
        }.value
    }

    /// Keep the separate legacy files read-only. An interrupted or invalid
    /// replacement cannot combine one new half with a stale half.
    static func localOverseas(pair: URL, legacySongs: URL, legacyMap: URL, expectsPair: Bool = false)
        -> (catalog: ZetarakuCatalog?, idMap: DXDataIdMap?, needsRefresh: Bool) {
        let decoder = JSONDecoder()
        if let data = try? Data(contentsOf: pair),
           let cached = try? decoder.decode(Overseas.self, from: data),
           CatalogPolicy.acceptsZetaraku(cached.catalog, replacing: nil), !cached.idMap.idsByKey.isEmpty {
            return (cached.catalog, cached.idMap, false)
        }
        guard let raw = try? Data(contentsOf: legacySongs),
              let songs = try? decoder.decode(ZetarakuCatalog.self, from: raw),
              CatalogPolicy.acceptsZetaraku(songs, replacing: nil) else { return (nil, nil, true) }
        let map = (try? Data(contentsOf: legacyMap)).flatMap { try? decoder.decode(DXDataIdMap.self, from: $0) }
        let ids = map.flatMap { $0.idsByKey.isEmpty ? nil : $0 }
        return (songs, ids, expectsPair || ids == nil || FileManager.default.fileExists(atPath: pair.path))
    }
}

extension CatalogSetupPhase {
    var launchTitle: String? {
        switch self {
        case .preparing: "正在读取本地曲库"
        case .prompt: "下载曲库和曲绘？"
        case .downloading: "正在下载曲库和曲绘"
        case .ready: nil
        }
    }

    var launchDetail: String? {
        switch self {
        case .prompt: "约 35 MB，下载后会自动更新。\n暂不下载也能使用内置曲库。"
        case .downloading: "可以先用本地曲库。\n下载中断后可在曲库页重试。"
        case .preparing, .ready: nil
        }
    }
}
