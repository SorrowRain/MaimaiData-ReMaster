import Foundation
import Observation

/// A projection can change the visible charts without changing the saved scores.
/// Keep the pre-sync map in memory only, and revoke in-flight comparisons on scope changes.
struct RatingSyncState {
    struct Request {
        let selectionEpoch: Int
        fileprivate let generation: Int
        fileprivate let owner: String?
        fileprivate let region: MaimaiConstants.ServerRegion
        fileprivate let records: [String: ProberRecord]?
    }

    /// Only a re-read of the very same profile can reuse the on-screen data.
    static func canKeepSnapshot(owner: String?, target: String?, hasRecords: Bool, failed: Bool) -> Bool {
        guard hasRecords, !failed, let owner, !owner.isEmpty else { return false }
        return owner == target?.lowercased()
    }

    private var generation = 0
    private var awaitingSnapshot = false
    private(set) var revision = 0
    private(set) var previousRatingRecords: [String: ProberRecord]?
    private(set) var mode: SyncMode?
    var comparisonRevision: Int? { previousRatingRecords == nil ? nil : generation }

    func request(selectionEpoch: Int, owner: String?, region: MaimaiConstants.ServerRegion,
                 records: [String: ProberRecord]?) -> Request {
        Request(selectionEpoch: selectionEpoch, generation: generation, owner: owner, region: region,
                records: !awaitingSnapshot && records?.isEmpty == false ? records : nil)
    }

    mutating func reproject() {
        revision &+= 1
    }

    mutating func invalidateComparison() {
        generation &+= 1
        previousRatingRecords = nil
        reproject()
    }

    mutating func reset() {
        invalidateComparison()
        mode = nil
        awaitingSnapshot = false
    }

    /// The visible rows can stay on screen, but cannot serve as the next baseline
    /// until the durable batch has been read back or superseded by a new sync.
    mutating func markUnpublished() {
        invalidateComparison()
        awaitingSnapshot = true
    }

    mutating func restore(mode: SyncMode?, recordsChanged: Bool) {
        guard awaitingSnapshot || recordsChanged || self.mode != mode else { return }
        invalidateComparison()
        self.mode = mode
        awaitingSnapshot = false
    }

    mutating func commit(_ request: Request?, owner: String, region: MaimaiConstants.ServerRegion, mode: SyncMode) {
        let matches = request?.generation == generation && request?.owner == owner && request?.region == region
        previousRatingRecords = matches ? request?.records : nil
        awaitingSnapshot = false
        self.mode = mode
        generation &+= 1
        reproject()
    }
}

enum CatalogSetupPhase: Equatable {
    case preparing, prompt, downloading, ready
}

enum CatalogDownloadError: Error, Equatable {
    case incompleteMetadata

    var message: String { "曲库数据未全部下载，请重试。" }
}

/// Keep automatic checks silent and acknowledge a manual tap during a check.
struct CatalogSyncActivity {
    static let busyMessage = "正在检查更新，请稍后重试。"
    private(set) var busy = false
    private(set) var showsProgress = false

    mutating func begin(silent: Bool, onBusy: (String) -> Void = { _ in }) -> Bool {
        guard !busy else {
            if !silent { onBusy(Self.busyMessage) }
            return false
        }
        showsProgress = !silent
        busy = true
        return true
    }

    mutating func finish() {
        busy = false
        showsProgress = false
    }
}

/// Device-wide decision and the single download that can outlive the launch screen.
@MainActor
@Observable
final class CatalogSetup {
    private(set) var phase = CatalogSetupPhase.preparing
    private(set) var enabled = false
    private let persist: (Bool) -> Void
    private let now: () -> Date
    private(set) var retrying = false
    @ObservationIgnored private var hasFailure = false
    @ObservationIgnored private var needsCovers = true
    @ObservationIgnored private var running: Task<Void, Error>?
    @ObservationIgnored private var foregroundRoute: Int?
    @ObservationIgnored private var observedRoute = false
    @ObservationIgnored var manifestUnavailable = false
    @ObservationIgnored private var resumeWork: Task<Void, Never>?
    @ObservationIgnored private var checkedAt: Date?

    init(now: @escaping () -> Date = Date.init, persist: @escaping (Bool) -> Void) {
        self.now = now
        self.persist = persist
    }

    func restore(saved: Bool?, hasCoverPacks: Bool) {
        guard phase == .preparing else { return }
        guard saved != nil || hasCoverPacks else {
            phase = .prompt
            return
        }
        enabled = saved ?? true
        if saved == nil { persist(true) }
        phase = .ready
    }

    var hasDecision: Bool { phase == .ready || phase == .downloading }

    func allowsRefresh(manual: Bool) -> Bool {
        hasDecision && (manual || enabled)
    }

    func choose(_ download: Bool) -> Bool {
        guard phase == .prompt else { return false }
        enabled = download
        persist(download)
        phase = download ? .downloading : .ready
        return true
    }

    func continueInBackground() {
        if phase == .downloading { phase = .ready }
    }

    private func completedOrCancelled(_ download: Task<Void, Error>) async -> Bool {
        switch await download.result {
        case .success: return !manifestUnavailable
        case .failure(let error): return CatalogPolicy.isCancellation(error)
        }
    }

    /// One opportunity per foreground connection. Only the waiter follows the
    /// network and scene lifecycle. A download belongs to the store.
    @discardableResult
    func networkChanged(route: Int?, retryDate: @escaping @MainActor () -> Date?,
                        wait: @escaping @MainActor (TimeInterval) async -> Void = {
                            try? await Task.sleep(for: .seconds($0))
                        },
                        start: @escaping @MainActor () -> Task<Void, Error>?) -> Task<Void, Never>? {
        // The first path belongs to the launch (or manual opt-in) already in progress.
        // An initial nil is significant: a later non-nil path is a real recovery.
        let initial = !observedRoute
        observedRoute = true
        guard foregroundRoute != route else { return nil }
        foregroundRoute = route
        resumeWork?.cancel()
        resumeWork = nil
        guard !initial, route != nil, allowsRefresh(manual: false) else { return nil }
        let currentDownload = running
        let task = Task {
            // The path can recover while the launch request is still failing.
            if let currentDownload, await completedOrCancelled(currentDownload) { return }
            guard !Task.isCancelled else { return }
            let deadline = retryDate()
            let current = now()
            if let checkedAt, (0..<15).contains(current.timeIntervalSince(checkedAt)) {
                guard needsCovers || manifestUnavailable || deadline != nil else { return }
                await wait(checkedAt.addingTimeInterval(15).timeIntervalSince(current))
                guard !Task.isCancelled else { return }
            }
            if let deadline, deadline > now() {
                // Recover covers first. Batch the remaining dataset retries once
                // their independent cooldowns have expired, without polling.
                if needsCovers || manifestUnavailable, let download = start(),
                   await completedOrCancelled(download) { return }
                guard !Task.isCancelled else { return }
                let delay = deadline.timeIntervalSince(now())
                if delay > 0 { await wait(delay) }
                guard !Task.isCancelled, retryDate() != nil else { return }
            }
            _ = start()
        }
        resumeWork = task
        return task
    }

    @discardableResult
    func download(manual: Bool, retry: Bool = false,
                  covers: @escaping @MainActor () async throws -> Void,
                  metadata: @escaping @MainActor () async throws -> Void,
                  overseasMap: DXDataIdMap? = nil,
                  missingMetadata: @escaping @MainActor () -> Bool = { false },
                  notice: @escaping @MainActor (DataSyncNotice?) -> Void = { _ in }) -> Task<Void, Error>? {
        guard allowsRefresh(manual: manual) else { return nil }
        if let running {
            if retry && !retrying { notice(.init(kind: .resources, message: CatalogSyncActivity.busyMessage)) }
            return running
        }
        if retry && !hasFailure { return nil }
        if manual { resumeWork?.cancel() }
        checkedAt = nil
        let resuming = manual && hasFailure
        // Opt-in survives a failure. Receipts decide which datasets still need work.
        let report = phase == .downloading || manual
        let includeMetadata = !manual || missingMetadata() || CatalogSync.Overseas.needsRebuild(overseasMap)
        let includeCovers = !resuming || needsCovers || (!retry && !includeMetadata)
        if !enabled {
            enabled = true
            persist(true)
        }
        retrying = retry || (manual && includeMetadata)
        let task = Task {
            defer {
                running = nil
                retrying = false
                continueInBackground()
            }
            // Resolve both branches before reporting an error, including transport cancellation.
            async let images: Void = includeCovers ? try await covers() : ()
            var failure: Error?
            if includeMetadata {
                do { try await metadata() }
                catch { failure = error }
            }
            do {
                try await images
                needsCovers = false
            } catch {
                needsCovers = true
                if !CatalogPolicy.isCancellation(failure) { failure = error }
            }
            guard !Task.isCancelled, !CatalogPolicy.isCancellation(failure) else { throw CancellationError() }
            if let failure {
                if needsCovers || manifestUnavailable { checkedAt = now() }
                if report { reportIncomplete(notice) }
                throw failure
            }
            // A settings tap can also join a silent launch check.
            if missingMetadata() {
                if manifestUnavailable { checkedAt = now() }
                if report { reportIncomplete(notice) }
                throw CatalogDownloadError.incompleteMetadata
            }
            checkedAt = now()
            if hasFailure { notice(nil) }
            hasFailure = false
        }
        running = task
        return task
    }

    private func reportIncomplete(_ notice: @MainActor (DataSyncNotice?) -> Void) {
        hasFailure = true
        notice(.init(kind: .resources, message: "部分资源未下载，可先使用本地曲库。"))
    }
}

@MainActor
@Observable
final class DataStore {
    // MARK: - Domain Data
    private(set) var chartTags = ChartTagIndex()
    private(set) var songs: [SongData] = []
    private(set) var songsById: [Int: SongData] = [:] {
        didSet { rebuildBest50Summary() }
    }
    private(set) var levelCheckBuckets: [String: [LevelCheckDSBucket]] = [:]
    private(set) var catalogRevision = 0
    // The selected region can change before its asynchronous catalog projection finishes.
    private var catalogRegion: MaimaiConstants.ServerRegion?
    private var cnSongs: [SongData] = []
    private var cnSongsById: [Int: SongData] = [:]
    private(set) var plateCatalog: CNPlateCatalog?
    private var zetarakuCatalog: ZetarakuCatalog?
    private var dxDataIdMap: DXDataIdMap?
    private var regionEpoch = 0
    private var projectionEpoch = 0
    @ObservationIgnored private var pendingUnknownSongs = CatalogSync.PendingSongs()
    @ObservationIgnored private var pendingAliases: LXNSAliasListResponse?
    private(set) var chartStats: [Int: [ChartStatEntry]] = [:]
    private(set) var chartDiffStats: [String: ChartDiffStat] = [:]
    private(set) var records: [ProberRecord] = [] {
        didSet {
            var map: [String: ProberRecord] = [:]
            map.reserveCapacity(records.count)
            for rec in records {
                map["\(rec.songId)_\(rec.levelIndex)"] = rec
            }
            recordsByKey = map
            rebuildBest50Summary()
        }
    }
    struct B50RenderSignature: Equatable {
        let b35: [ProberRecord]
        let b15: [ProberRecord]
        let region: MaimaiConstants.ServerRegion
        let playerName: String
        let decoration: PlayerDecoration
        let identityId: String?
        let catalogRevision: Int
        let assetRevision: Int64

        // A render can itself publish the first readable asset index.
        func canDisplay(for current: B50RenderSignature) -> Bool {
            identityId == current.identityId && region == current.region && catalogRevision == current.catalogRevision
                && playerName == current.playerName && decoration == current.decoration
                && b35 == current.b35 && b15 == current.b15
        }

        func canReuse(for current: B50RenderSignature, missingCoverCount: Int) -> Bool {
            missingCoverCount == 0 && assetRevision == current.assetRevision && canDisplay(for: current)
        }
    }

    enum B50RenderOutcome {
        case ready(Best50Renderer.RenderResult)
        case stale
    }

    private(set) var isRenderingB50 = false
    private(set) var b50RenderProgress = (completed: 0, total: 0)
    /// "已完成/总数" while exporting, otherwise nil. Only export buttons should read it, so a tick redraws just them.
    var b50ExportProgress: String? {
        isRenderingB50 ? "\(b50RenderProgress.completed)/\(b50RenderProgress.total)" : nil
    }
    // Keep only the most recent ~34 MiB image. The key uses full value equality, not a randomized hash.
    @ObservationIgnored private var b50RenderCache: (key: B50RenderSignature, result: Best50Renderer.RenderResult)?
    @ObservationIgnored private var b50RenderTask: Task<B50RenderOutcome?, Never>?
    @ObservationIgnored private var b50RenderEpoch = 0

    private var b50RenderSignature: B50RenderSignature {
        B50RenderSignature(b35: best50Summary.b35, b15: best50Summary.b15, region: serverRegion,
                           playerName: activeB50PlayerName, decoration: activeIdentity?.resolvedDecoration ?? PlayerDecoration(),
                           identityId: activeIdentityId, catalogRevision: catalogRevision,
                           assetRevision: CatalogAssetChanges.shared.revision)
    }

    func renderBest50(forceRefresh: Bool) async -> B50RenderOutcome? {
        guard !isRenderingB50 else { return nil }
        let signature = b50RenderSignature
        let total = signature.b35.count + signature.b15.count
        guard total > 0 else { return nil }
        if !forceRefresh, let cached = b50RenderCache,
           cached.key.canReuse(for: signature, missingCoverCount: cached.result.missingCoverCount) {
            return .ready(cached.result)
        }
        let frozenSongs = songsById
        b50RenderEpoch += 1
        let epoch = b50RenderEpoch
        isRenderingB50 = true
        b50RenderProgress = (0, total)
        let task = Task { () -> B50RenderOutcome? in
            defer {
                if b50RenderEpoch == epoch {
                    isRenderingB50 = false
                    b50RenderTask = nil
                }
            }
            let result = await Best50Renderer.render(
                playerName: signature.playerName, songsById: frozenSongs, b35: signature.b35, b15: signature.b15,
                region: signature.region, decoration: signature.decoration
            ) { completed, total in
                reportB50Progress(completed: completed, total: total, epoch: epoch)
            }
            guard !Task.isCancelled, b50RenderEpoch == epoch, let result else { return nil }
            let current = b50RenderSignature
            guard signature.canDisplay(for: current) else {
                b50RenderCache = nil
                return .stale
            }
            if let identityId = signature.identityId, let trophyId = signature.decoration.positiveTrophyId,
               let trophy = result.trophyBackfill {
                backfillTrophyMetadata(identityId: identityId, trophyId: trophyId, name: trophy.name, color: trophy.color)
            }
            b50RenderCache = signature.canReuse(for: current, missingCoverCount: result.missingCoverCount)
                ? (signature, result) : nil
            return .ready(result)
        }
        b50RenderTask = task
        return await task.value
    }

    private func reportB50Progress(completed: Int, total: Int, epoch: Int) {
        guard b50RenderEpoch == epoch else { return }
        b50RenderProgress = (completed, total)
    }

    func cancelBest50Render() {
        b50RenderEpoch += 1
        b50RenderTask?.cancel()
        b50RenderTask = nil
        isRenderingB50 = false
        b50RenderProgress = (0, 0)
    }

    /// B35 / B15 split of `records`. Rebuilt only when the records, the catalog or the region
    /// change, so views can read it on every render.
    private(set) var best50Summary = Best50Summary(b35: [], b15: [])
    private(set) var recordsByKey: [String: ProberRecord] = [:]
    /// Includes non-B50 records and chart stats. Bookmarks and toast changes never advance it.
    private(set) var recommendationRevision = 0
    private var recordsOwnerIdentityId: String?
    /// Monotonic token distinguishing network-fetched records from a slower cache backfill.
    private var recordsEpoch = 0
    /// A failure from a previous profile selection must not repopulate the notice.
    private var identitySelectionEpoch = 0

    // MARK: - Loading & Status
    private var isFetchingCNSongs = false
    private var isFetchingZetaraku = false
    private var catalogActivity = CatalogSyncActivity()
    private var statsActivity = CatalogSyncActivity()
    var isSyncingSongs: Bool { catalogActivity.showsProgress || isFetchingCNSongs || isFetchingZetaraku }
    private(set) var activeSyncTask: ActiveSyncTask?
    var isSyncingRecords: Bool { activeSyncTask != nil }
    private(set) var lastSyncFailure: (identityId: String, message: String)?
    var isSyncingStats: Bool { statsActivity.showsProgress }
    private(set) var isLoadingLocalData = true
    private(set) var isRestoringCachedRecords = false
    var catalogSyncMessage: String?
    var catalogSyncToast: String?
    var appUpdateMessage: String?
    var appUpdateToast: String?
    var syncNotice: DataSyncNotice?
    private(set) var globalAnnouncement: AppAnnouncement?
    private(set) var syncAnnouncement: AppAnnouncement?
    private(set) var disabledEdgeFeatures: Set<String> = []
    private var telemetryChoice = PreferenceKeys.anonymousTelemetryChoice(in: .standard)
    var needsTelemetryChoice: Bool { telemetryChoice == nil }
    var enableAnonymousTelemetry: Bool {
        get { telemetryChoice == true }
        set {
            UserDefaults.standard.set(newValue, forKey: PreferenceKeys.enableAnonymousTelemetry)
            telemetryChoice = newValue
        }
    }
    @ObservationIgnored private let bootstrapService: BootstrapService
    @ObservationIgnored private lazy var directSyncConfigService = DirectSyncConfigService(directoryURL: appSupportDir)
    private let edgeDirectConfigured = EdgeServiceConfig.builtIn().isConfigured
    var availableAppUpdate: AppReleaseInfo?
    private(set) var latestKnownRelease: AppReleaseInfo?
    private var pendingAppUpdate: AppReleaseInfo?
    private var appUpdateBlockerCount: Int = 0
    private(set) var isCheckingAppUpdate = false
    @ObservationIgnored private var lastAppStoreBootstrapAttempt: Date?

    var knownAppUpdate: AppReleaseInfo? {
        guard IOSInstallChannel.current != .appStore, let release = latestKnownRelease else { return nil }
        let version = Bundle.appVersion
        let build = Bundle.appBuild
        return release.isNewer(than: version, currentBuild: build) ? release : nil
    }

    // Single-flight guard for rotating LXNS OAuth refresh tokens
    private var inFlightTokenRefreshTasks: [String: Task<String, Error>] = [:]
    private var suppressNextIdentityRestore = false
    @ObservationIgnored private let coordinator = SyncCoordinator()
    private(set) var credentialStoreLoadFailed = false {
        didSet { if credentialStoreLoadFailed { ratingSync.invalidateComparison() } }
    }
    private(set) var selfHostedConfig = SelfHostedEndpointConfig()
    var isCNDirectAvailable: Bool { edgeDirectConfigured || selfHostedConfig.isConfigured }

    func isSyncing(identityId: String, operation: SyncOperationKind) -> Bool {
        activeSyncTask?.identityId == identityId.lowercased() && activeSyncTask?.operation == operation
    }
    private let recordRepository: RecordRepository
    private var divingFishMusicTitles: [Int: String] = [:]

    private var lastUnknownSongCatalogRefreshDate: Date? {
        get {
            guard let ts = UserDefaults.standard.object(forKey: Keys.unknownSongCatalogRefresh) as? TimeInterval else { return nil }
            return Date(timeIntervalSince1970: ts)
        }
        set {
            if let newValue {
                UserDefaults.standard.set(newValue.timeIntervalSince1970, forKey: Keys.unknownSongCatalogRefresh)
            } else {
                UserDefaults.standard.removeObject(forKey: Keys.unknownSongCatalogRefresh)
            }
        }
    }

    private enum SyncPolicy {
        static let bootstrapDelaySeconds: Int = 3
        static let oauthExpiryBufferSeconds: TimeInterval = 30
    }

    // MARK: - User Preferences & Multi-Channel Player Identities
    var favoriteIds: Set<String> {
        didSet { UserDefaults.standard.set(Array(favoriteIds), forKey: Keys.favorites) }
    }
    /// Snapshot of legacy device-wide preferences read once for one-time migration into `RatingModules`.
    private let legacyDevicePins: Set<String>
    private let legacyDeviceExclusions: Set<String>
    var dxFeaturesEnabled: Bool = UserDefaults.standard.bool(forKey: Keys.dxFeaturesEnabled) {
        didSet { UserDefaults.standard.set(dxFeaturesEnabled, forKey: Keys.dxFeaturesEnabled) }
    }

    private var ratingModules: RatingModules? = RatingModules.restore(UserDefaults.standard.data(forKey: Keys.ratingModules))
    private var ratingSync = RatingSyncState()
    @ObservationIgnored private var activeRatingRequest: RatingSyncState.Request?
    var ratingRevision: Int { ratingSync.revision }
    /// Identifies a comparable commit across catalog and plate refreshes.

    var ratingScope: String { RatingModules.scope(activeIdentityId, serverRegion) }
    var ratingAccess: RatingToolAccess {
        RatingToolAccess(signedIn: activeIdentity != nil, dxEnabled: dxFeaturesEnabled)
    }
    var ratingSyncTitle: String? { activeIdentity?.syncPlan.actionTitle }
    var canSyncRating: Bool {
        ratingSyncTitle != nil && !isLoadingLocalData && !isRestoringCachedRecords &&
            !isSyncingRecords && !credentialStoreLoadFailed
    }
    private var sessionPractice: [String: PracticeQuery] = [:]
    var ratingBoard: RatingBoard {
        var value = ratingModules?.board(for: ratingScope) ?? RatingBoard()
        value.practice = sessionPractice[ratingScope]
        return value
    }
    var ratingAvailable: Bool { ratingModules != nil && !credentialStoreLoadFailed }
    var needsRatingRepair: Bool { ratingModules == nil && !credentialStoreLoadFailed }
    var ratingCatalogReady: Bool {
        !isLoadingLocalData && catalogRegion == serverRegion && !songs.isEmpty
    }
    var ratingCanSetGoals: Bool { ratingAvailable && activeIdentity != nil && ratingCatalogReady }
    private var hasRatingScores: Bool {
        ratingCanSetGoals && !isRestoringCachedRecords && !recordsByKey.isEmpty &&
            activeIdentityId?.lowercased() == recordsOwnerIdentityId
    }
    var recommendPinnedKeys: Set<String> {
        ratingModules?.plan(for: activeIdentityId).pinned ?? []
    }
    var recommendExcludedKeys: Set<String> {
        ratingModules?.plan(for: activeIdentityId).excluded ?? []
    }

    var ratingInput: RatingInput {
        guard ratingCatalogReady else { return RatingInput(region: serverRegion, catalogReady: false) }
        let scored = hasRatingScores
        return RatingInput(
            songs: songs, songsById: songsById, recordsByKey: scored ? recordsByKey : [:],
            previousRecords: scored ? ratingSync.previousRatingRecords : nil, region: serverRegion,
            levelBuckets: levelCheckBuckets, scopes: activePlateScopes,
            best50: scored ? best50Summary : Best50Summary(b35: [], b15: []),
            tags: chartTags, excluded: recommendExcludedKeys,
            hasScores: scored, isQuickSync: (ratingSync.mode ?? activeIdentity?.lastSyncMode) == .quick,
            comparisonRevision: scored ? ratingSync.comparisonRevision : nil,
            queued: Set(ratingBoard.waiting.charts)
        )
    }

    func updateRatingBoard(_ change: (inout RatingBoard) -> Void) {
        guard ratingAvailable else { return }
        let scope = ratingScope
        var next = ratingBoard
        change(&next)
        // A temporary direction must not pin the next launch to one style.
        if next.practice != sessionPractice[scope] { sessionPractice[scope] = next.practice }
        next.practice = nil
        updateModules { $0.update(scope) { $0 = next } }
    }

    func isQueued(_ ref: ChartRef) -> Bool {
        ratingBoard.waiting.charts.contains(ref)
    }

    @discardableResult
    func setQueued(_ selected: Bool, chart: ChartRef, scope: String, intent: PlayIntent? = nil) -> Bool {
        guard ratingAvailable, scope == ratingScope, !isRestoringCachedRecords else { return false }
        var list = ratingBoard.waiting
        if selected {
            let input = ratingInput
            guard let song = chart.resolve(in: input),
                  !ScoreRecommender.hasScoreConflict(song: song, index: chart.index,
                       recordsByKey: input.recordsByKey, best50: input.best50) else { return false }
        }
        list.set(selected, chart: chart, intent: intent)
        updateRatingBoard { $0.setWaiting(list) }
        return isQueued(chart) == selected
    }

    func removeUnresolvedPin(_ key: String, scope: String) {
        guard scope == ratingScope else { return }
        updateRatingBoard { board in
            var list = board.waiting
            list.removeUnresolved(key)
            board.setWaiting(list)
        }
    }

    private func updateModules(_ change: (inout RatingModules) -> Void) {
        guard var value = ratingModules else { return }
        change(&value)
        guard value != ratingModules, let data = try? JSONEncoder().encode(value) else { return }
        UserDefaults.standard.set(data, forKey: Keys.ratingModules)
        ratingModules = value
    }

    /// Repair is explicit. Preserve the unreadable bytes before writing a blank preference book.
    func resetUnreadableRatingModules() {
        let defaults = UserDefaults.standard
        guard needsRatingRepair, let data = defaults.data(forKey: Keys.ratingModules),
              RatingModules.restore(data) == nil else { return }
        var empty = RatingModules()
        empty.resetProfiles()
        guard let encoded = try? JSONEncoder().encode(empty) else { return }
        defaults.set(data, forKey: Keys.ratingModules + ".backup")
        defaults.set(encoded, forKey: Keys.ratingModules)
        ratingModules = empty
        sessionPractice = [:]
    }

    private func inheritPlanIfNeeded() {
        guard ratingAvailable else { return }
        updateModules {
            let ids = identities.map(\.id)
            $0.finishGuestQueue(profiles: ids)
            $0.inherit(profiles: ids, pinned: legacyDevicePins, excluded: legacyDeviceExclusions)
            $0.upgradeQueues(region: serverRegion, songsById: catalogRegion == serverRegion ? songsById : [:])
        }
    }

    var searchHistory: [String] {
        didSet { UserDefaults.standard.set(searchHistory, forKey: Keys.searchHistory) }
    }
    private(set) var identities: [PlayerIdentity]
    var activeIdentityId: String? {
        didSet {
            guard oldValue != activeIdentityId else { return }
            ratingSync.reset()
            identitySelectionEpoch &+= 1
            lastSyncFailure = nil
            UserDefaults.standard.set(activeIdentityId, forKey: Keys.activeIdentityId)
            if suppressNextIdentityRestore {
                suppressNextIdentityRestore = false
            } else {
                restoreCachedRecords()
            }
        }
    }
    var activeIdentity: PlayerIdentity? {
        guard let activeIdentityId else { return nil }
        return identities.first(where: { $0.id == activeIdentityId })
    }

    private func setRecordsSnapshot(_ list: [ProberRecord], ownerIdentityId: String?) {
        recordsOwnerIdentityId = ownerIdentityId?.lowercased()
        records = list
    }

    private func setCachedRecords(_ list: [ProberRecord], ownerIdentityId: String?) {
        ratingSync.reset()
        setRecordsSnapshot(list, ownerIdentityId: ownerIdentityId)
    }

    private func canActivateAfterBinding(_ id: String) -> Bool {
        activeIdentityId != id && activeRatingRequest?.selectionEpoch == identitySelectionEpoch
    }

    var serverRegion: MaimaiConstants.ServerRegion {
        didSet {
            guard oldValue != serverRegion else { return }
            ratingSync.invalidateComparison()
            UserDefaults.standard.set(serverRegion.rawValue, forKey: Keys.serverRegion)
            rebuildBest50Summary()
        }
    }
    var lastCNCatalogSync: Date? {
        didSet { UserDefaults.standard.set(lastCNCatalogSync?.timeIntervalSince1970, forKey: Keys.cnCatalogSync) }
    }
    private var lastAliasSync: Date? {
        didSet { UserDefaults.standard.set(lastAliasSync?.timeIntervalSince1970, forKey: Keys.aliasSync) }
    }
    private var lastPlateSync: Date? {
        didSet { UserDefaults.standard.set(lastPlateSync?.timeIntervalSince1970, forKey: Keys.plateSync) }
    }
    var lastZetarakuSync: Date? {
        didSet { UserDefaults.standard.set(lastZetarakuSync?.timeIntervalSince1970, forKey: Keys.zetarakuSync) }
    }
    var lastChartStatsSync: Date? {
        didSet { UserDefaults.standard.set(lastChartStatsSync?.timeIntervalSince1970, forKey: Keys.chartStatsSync) }
    }

    // Settings
    var lastVersionCheckIndex: Int {
        didSet { UserDefaults.standard.set(lastVersionCheckIndex, forKey: Keys.lastVersionCheck) }
    }
    var lastVersionCheckIntlIndex: Int {
        didSet { UserDefaults.standard.set(lastVersionCheckIntlIndex, forKey: Keys.lastVersionCheckIntl) }
    }
    var lastVersionCheckJpIndex: Int {
        didSet { UserDefaults.standard.set(lastVersionCheckJpIndex, forKey: Keys.lastVersionCheckJp) }
    }
    var lastVersionCheckScopeId: String? {
        didSet { UserDefaults.standard.set(lastVersionCheckScopeId, forKey: Keys.lastVersionCheckScopeId) }
    }
    var lastVersionCheckIntlScopeId: String? {
        didSet { UserDefaults.standard.set(lastVersionCheckIntlScopeId, forKey: Keys.lastVersionCheckIntlScopeId) }
    }
    var lastVersionCheckJpScopeId: String? {
        didSet { UserDefaults.standard.set(lastVersionCheckJpScopeId, forKey: Keys.lastVersionCheckJpScopeId) }
    }
    var lastLevelCheckIndex: Int {
        didSet { UserDefaults.standard.set(lastLevelCheckIndex, forKey: Keys.lastLevelCheck) }
    }

    // In-memory session state across navigation push/pop and tab switches
    var checklistDisplayMode: CheckDisplayMode = .sss
    var checklistOnlyUnfinished: Bool = false
    var versionCheckDifficulty: DifficultyType = .master

    var activeVersionCheckIndex: Int {
        get {
            switch serverRegion {
            case .cn: return lastVersionCheckIndex
            case .intl: return lastVersionCheckIntlIndex
            case .jp: return lastVersionCheckJpIndex
            }
        }
        set {
            switch serverRegion {
            case .cn: lastVersionCheckIndex = newValue
            case .intl: lastVersionCheckIntlIndex = newValue
            case .jp: lastVersionCheckJpIndex = newValue
            }
        }
    }

    var activeVersionCheckScopeId: String? {
        get {
            switch serverRegion {
            case .cn: return lastVersionCheckScopeId
            case .intl: return lastVersionCheckIntlScopeId
            case .jp: return lastVersionCheckJpScopeId
            }
        }
        set {
            switch serverRegion {
            case .cn: lastVersionCheckScopeId = newValue
            case .intl: lastVersionCheckIntlScopeId = newValue
            case .jp: lastVersionCheckJpScopeId = newValue
            }
        }
    }

    /// Cached official CN plate rule groups + unified plate scopes for the active server region.
    /// Rebuilt whenever songs, CN baseline, plate catalog, or server region changes.
    private(set) var cnPlateCheckGroups: [CNPlateRuleGroup] = []
    private(set) var activePlateScopes: [PlateCheckScope] = [] {
        didSet { if oldValue != activePlateScopes { ratingSync.reproject() } }
    }

    nonisolated static func migrateLegacyPlateScopeId(legacyIndex: Int, scopes: [PlateCheckScope]) -> String? {
        let legacyOrder = scopes.filter { $0.id != "覇者" }
        if legacyIndex >= 0, legacyIndex < legacyOrder.count {
            return legacyOrder[legacyIndex].id
        }
        return scopes.first?.id
    }

    nonisolated private static let knownTransitionalCNPlates: [String: (title: String, badges: [String])] = [
        "舞萌DX 2026": ("彩 · 舞萌DX 2026", ["彩極", "彩将", "彩神", "彩舞舞"]),
        "舞萌DX 2027": ("丸 / 廻 · 舞萌DX 2027", ["丸極", "丸将", "丸神", "丸舞舞", "廻極", "廻将", "廻神", "廻舞舞"])
    ]

    /// Pure transitional plate-scope builder: for every non-classic CN version
    /// present in the effective CN catalog that the official LXNS plate list
    /// does not cover yet (title/version), append an independent
    /// `current_<version>` preview group, in `cnVersionRegistry` order.
    /// Deliberately decoupled from `isNew`: since 2027 B15 spans two majors,
    /// filtering by `isNew` would merge 2026 and 2027 songs into one plate.
    nonisolated static func appendingCurrentCNPlateGroups(
        officialGroups: [CNPlateRuleGroup],
        songs: [SongData]
    ) -> [CNPlateRuleGroup] {
        var list = officialGroups
        let eligible = songs.filter { !$0.isUtage && $0.isDisabled != true && $0.numericId > 0 }
        for spec in MaimaiConstants.cnVersionRegistry where !spec.isClassicEra {
            let ids = eligible.filter { $0.basicInfo.from == spec.name }.map(\.numericId)
            guard !ids.isEmpty else { continue }
            let alreadyCovered = officialGroups.contains {
                $0.title == spec.name || $0.title.contains(spec.name) || $0.resolvedVersionAsset == spec.asset
            }
            guard !alreadyCovered else { continue }
            let plateMeta = knownTransitionalCNPlates[spec.name]
            list.append(
                CNPlateRuleGroup(
                    id: "current_\(spec.name)",
                    title: plateMeta?.title ?? spec.name,
                    versionAsset: MaimaiConstants.cnVersionAsset(for: spec.name) ?? spec.asset,
                    badges: plateMeta?.badges ?? [],
                    basicToMasterSongIds: ids,
                    remasterSongIds: []
                )
            )
        }
        return list
    }

    private func rebuildPlateScopeCache() {
        let sourceSongs = cnSongs.isEmpty ? songs : cnSongs
        let list = Self.appendingCurrentCNPlateGroups(
            officialGroups: plateCatalog?.groups ?? [],
            songs: sourceSongs
        )
        cnPlateCheckGroups = list
        activePlateScopes = LXNSCatalogConverter.buildPlateScopes(
            for: serverRegion,
            cnPlateGroups: list,
            activeSongs: songs,
            zetarakuVersions: zetarakuCatalog?.versions
        )
        if activeVersionCheckScopeId == nil, !activePlateScopes.isEmpty {
            activeVersionCheckScopeId = Self.migrateLegacyPlateScopeId(
                legacyIndex: activeVersionCheckIndex,
                scopes: activePlateScopes
            )
        }
    }

    var lastCatalogSyncText: String? {
        let latest: Date? = {
            switch (lastCNCatalogSync, lastZetarakuSync) {
            case let (cn?, z?): return max(cn, z)
            case let (cn?, nil): return cn
            case let (nil, z?): return z
            case (nil, nil): return nil
            }
        }()
        return latest?.formatted(date: .abbreviated, time: .shortened)
    }

    private typealias Keys = PreferenceKeys

    private var bootstrapPhase = AppBootstrapPhase.idle
    private let catalogSetup = CatalogSetup { UserDefaults.standard.set($0, forKey: Keys.catalogDownloadsEnabled) }
    var catalogSetupPhase: CatalogSetupPhase { catalogSetup.phase }
    var automaticCatalogEnabled: Bool { catalogSetup.enabled }

    private var appSupportDir: URL {
        Self.resolveAppSupportDir()
    }

    // Keep the pre-Starfold location so upgrades find both legacy JSON and migrated databases.
    private static func resolveAppSupportDir() -> URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("MaimaiData", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private var cachedSongsURL: URL { appSupportDir.appendingPathComponent("songdata.json") }
    private var cachedPlatesURL: URL { appSupportDir.appendingPathComponent("plate_rules.json") }
    private var cachedOverseasURL: URL { appSupportDir.appendingPathComponent("catalog_overseas.json") }
    private var cachedZetarakuURL: URL { appSupportDir.appendingPathComponent("zetaraku_data.json") }
    private var cachedDXDataIdMapURL: URL { appSupportDir.appendingPathComponent("dxdata_id_map.json") }
    private var cachedStatsURL: URL { appSupportDir.appendingPathComponent("chart_stats.json") }

    init() {
        let ud = UserDefaults.standard
        PreferenceKeys.registerDefaults(in: ud)
        PreferenceKeys.removeRetiredKeys(in: ud)
        let supportDir = Self.resolveAppSupportDir()
        SyncDiagnostics.shared.configure(directoryURL: supportDir)
        CrashReportStore.shared.configure(directoryURL: supportDir)

        self.bootstrapService = BootstrapService(directoryURL: supportDir)
        self.recordRepository = RecordRepository(directoryURL: supportDir)
        self.favoriteIds = Set(ud.stringArray(forKey: Keys.favorites) ?? [])
        // Pinned wins any corrupt overlap so the two lists stay exclusive.
        let loadedPinned = Set(ud.stringArray(forKey: Keys.recommendPinnedCharts) ?? [])
        self.legacyDevicePins = loadedPinned
        self.legacyDeviceExclusions = Set(ud.stringArray(forKey: Keys.recommendExcludedCharts) ?? []).subtracting(loadedPinned)
        self.searchHistory = ud.stringArray(forKey: Keys.searchHistory) ?? []

        let loaded = AccountCredentialStore.loadOrMigrateIdentities(
            defaults: ud,
            appSupportDir: supportDir
        )
        var initialIdentities = loaded.identities
        if !loaded.loadFailed {
            let legacyUseDF = ud.bool(forKey: Keys.useDFNickname)
            let legacyCustom = ud.string(forKey: Keys.customNickname) ?? ""
            let migrated = ScoreSyncEngine.migrateLegacyB50Nickname(
                identities: initialIdentities,
                legacyUseProberNickname: legacyUseDF,
                legacyCustomNickname: legacyCustom
            )
            var savedMigrated = true
            if migrated.didChange {
                initialIdentities = migrated.identities
                savedMigrated = AccountCredentialStore.saveIdentities(initialIdentities)
            }
            if !migrated.didChange || savedMigrated {
                ud.removeObject(forKey: Keys.useDFNickname)
                ud.removeObject(forKey: Keys.customNickname)
            }
        }
        lastAliasSync = (ud.object(forKey: Keys.aliasSync) as? Double).map(Date.init(timeIntervalSince1970:))
        lastPlateSync = (ud.object(forKey: Keys.plateSync) as? Double).map(Date.init(timeIntervalSince1970:))
        self.credentialStoreLoadFailed = loaded.loadFailed
        self.identities = initialIdentities
        self.activeIdentityId = loaded.activeIdentityId
        AccountCredentialStore.deleteSelfHostedEndpointConfig()
        self.selfHostedConfig = SyncServiceConfig.builtIn()

        self.serverRegion = ud.string(forKey: Keys.serverRegion)
            .flatMap(MaimaiConstants.ServerRegion.init(rawValue:)) ?? .cn

        if let cnTs = ud.object(forKey: Keys.cnCatalogSync) as? TimeInterval {
            self.lastCNCatalogSync = Date(timeIntervalSince1970: cnTs)
        } else {
            self.lastCNCatalogSync = nil
        }
        if let zTs = ud.object(forKey: Keys.zetarakuSync) as? TimeInterval {
            self.lastZetarakuSync = Date(timeIntervalSince1970: zTs)
        } else {
            self.lastZetarakuSync = nil
        }
        if let ts = ud.object(forKey: Keys.chartStatsSync) as? TimeInterval {
            self.lastChartStatsSync = Date(timeIntervalSince1970: ts)
        } else {
            self.lastChartStatsSync = nil
        }

        self.lastVersionCheckIndex = ud.integer(forKey: Keys.lastVersionCheck)
        self.lastVersionCheckIntlIndex = ud.integer(forKey: Keys.lastVersionCheckIntl)
        self.lastVersionCheckJpIndex = ud.integer(forKey: Keys.lastVersionCheckJp)
        self.lastVersionCheckScopeId = ud.string(forKey: Keys.lastVersionCheckScopeId)
        self.lastVersionCheckIntlScopeId = ud.string(forKey: Keys.lastVersionCheckIntlScopeId)
        self.lastVersionCheckJpScopeId = ud.string(forKey: Keys.lastVersionCheckJpScopeId)
        self.lastLevelCheckIndex = ud.integer(forKey: Keys.lastLevelCheck)
        applyBootstrapState()
        let version = Bundle.appVersion
        let os = ProcessInfo.processInfo.operatingSystemVersion.majorVersion
        let edge = EdgeServiceConfig.builtIn().isConfigured ? "on" : "off"
        let telemetry = enableAnonymousTelemetry ? "on" : "off"
        SyncDiagnostics.shared.record(operation: "app_launch", message:
            "启动应用（v\(version) / iOS\(os) / 区服:\(serverRegion.rawValue) / 档案:\(identities.count) / 当前渠道:\(channelsSummary(activeIdentity)) / Edge:\(edge) / 统计:\(telemetry)）")
    }

    // MARK: - Bootstrap & Local Caching

    private func loadLocalCaches() async {
        let songsURL = cachedSongsURL
        let platesURL = cachedPlatesURL
        let overseasURL = cachedOverseasURL
        let expectsPair = UserDefaults.standard.object(forKey: CatalogSyncTarget.overseas.versionKey) != nil
            || UserDefaults.standard.object(forKey: CatalogSyncTarget.overseas.originKey) != nil
        let zetarakuURL = cachedZetarakuURL
        let dxIdMapURL = cachedDXDataIdMapURL
        let statsURL = cachedStatsURL
        let currentIdentityId = activeIdentityId
        await recoverArchives()

        let caches = await Task.detached(priority: .userInitiated) { () -> LocalCaches in
            var cache = LocalCaches()
            if let data = try? Data(contentsOf: songsURL),
               let songs = try? JSONDecoder().decode([SongData].self, from: data), !songs.isEmpty {
                cache.songs = songs
            } else if let url = Bundle.main.url(forResource: "songdata_seed", withExtension: "json"),
                      let data = try? Data(contentsOf: url),
                      let songs = try? JSONDecoder().decode([SongData].self, from: data), !songs.isEmpty {
                cache.songs = songs
                cache.songSeed = data
            }
            if let data = try? Data(contentsOf: platesURL),
               let plates = try? JSONDecoder().decode(CNPlateCatalog.self, from: data), !plates.groups.isEmpty {
                cache.plates = plates
            } else if let url = Bundle.main.url(forResource: "plate_rules_seed", withExtension: "json"),
                      let data = try? Data(contentsOf: url),
                      let plates = try? JSONDecoder().decode(CNPlateCatalog.self, from: data), !plates.groups.isEmpty {
                cache.plates = plates
                cache.plateSeed = data
            }
            let overseas = CatalogSync.localOverseas(pair: overseasURL, legacySongs: zetarakuURL,
                                                      legacyMap: dxIdMapURL, expectsPair: expectsPair)
            cache.zetaraku = overseas.catalog
            cache.dxIdMap = overseas.idMap
            cache.overseasNeedsRefresh = overseas.needsRefresh
            if let data = try? Data(contentsOf: statsURL),
               let stats = try? JSONDecoder().decode(ChartStatsResponse.self, from: data), CatalogPolicy.usableStats(stats) > 0 {
                cache.stats = stats
            }
            return cache
        }.value

        if caches.songSeed != nil || caches.songs == nil {
            lastCNCatalogSync = nil
            lastAliasSync = nil
        }
        if caches.songs?.contains(where: { $0.alias?.isEmpty == false }) != true { lastAliasSync = nil }
        if caches.plateSeed != nil || caches.plates == nil { lastPlateSync = nil }
        if caches.overseasNeedsRefresh { lastZetarakuSync = nil }
        if caches.stats == nil { lastChartStatsSync = nil }
        plateCatalog = caches.plates
        zetarakuCatalog = caches.zetaraku
        dxDataIdMap = caches.dxIdMap
        var cnSnapshot: SongSnapshot?
        if let loadedCNSongs = caches.songs {
            cnSnapshot = await storeCNBaseline(loadedCNSongs)
        }

        let epoch = regionEpoch
        switch serverRegion {
        case .cn:
            if let cnSnapshot {
                applySnapshot(cnSnapshot, epoch: epoch)
            }
        case .intl, .jp:
            if let catalog = zetarakuCatalog {
                await applyZetarakuCatalog(catalog, for: serverRegion, epoch: epoch)
            }
        }
        rebuildPlateScopeCache()

        if let stats = caches.stats { applyChartStats(stats) }
        if cnSnapshot == nil { prepareArchives(songs: [:]) }
        if let currentIdentityId, activeIdentityId == currentIdentityId && recordsEpoch == 0 {
            await restoreArchive(currentIdentityId, epoch: 0)
        }
        // Seeds are immediately usable but never count as successful remote refreshes.
        if let seed = caches.songSeed { await Self.cacheSeed(seed, to: songsURL) }
        if let seed = caches.plateSeed { await Self.cacheSeed(seed, to: platesURL) }
        inheritPlanIfNeeded()
        isLoadingLocalData = false
    }

    nonisolated private static func cacheSeed(_ data: Data, to file: URL) async {
        do {
            try data.write(to: file, options: .atomic)
        } catch {
            SyncDiagnostics.shared.record(operation: "catalog_sync", message: "内置数据缓存写入失败，继续使用内存数据")
        }
    }

    func bootstrap() async {
        guard bootstrapPhase == .idle else { return }
        bootstrapPhase = .starting
        async let bundledTags = ChartTagIndex.loadBundled()
        await loadLocalCaches()
        chartTags = await bundledTags
        ratingSync.reproject()

        let saved = UserDefaults.standard.object(forKey: Keys.catalogDownloadsEnabled) as? Bool
        let hasPacks = saved == nil ? await CatalogAssets.shared.hasCoverPacks() : false
        catalogSetup.restore(saved: saved, hasCoverPacks: hasPacks)
        if catalogSetupPhase == .ready { startServices() }
    }

    func chooseInitialDownload(_ download: Bool) {
        guard catalogSetup.choose(download) else { return }
        startServices()
    }

    func continueInBackground() {
        catalogSetup.continueInBackground()
    }

    private func startServices() {
        startCatalogDownload(manual: false)
        Task { await checkLaunchUpdates() }
    }

    func catalogNetworkChanged(route: Int?) {
        catalogSetup.networkChanged(route: route, retryDate: {
            CatalogSyncTarget.allCases.compactMap { target in
                target.retryDate(attempted: self.catalogAttempt(target))
            }.max()
        }, start: { self.startCatalogDownload(manual: false) })
    }

    var isRetryingCatalogResources: Bool { catalogSetup.retrying }

    func retryCatalogResources() {
        guard syncNotice?.kind == .resources, !catalogSetup.retrying else { return }
        guard !catalogActivity.busy, !statsActivity.busy, !isFetchingCNSongs, !isFetchingZetaraku else {
            syncNotice = .init(kind: .resources, message: CatalogSyncActivity.busyMessage)
            return
        }
        startCatalogDownload(manual: true, retry: true)
    }

    @discardableResult
    private func startCatalogDownload(manual: Bool, retry: Bool = false) -> Task<Void, Error>? {
        catalogSetup.download(manual: manual, retry: retry, covers: {
            if manual { try await CatalogAssets.shared.updateCovers() }
            else { try await CatalogAssets.shared.prepareCoversChecked() }
        }, metadata: { try await self.refreshCatalogMetadata(manual: manual) }, overseasMap: dxDataIdMap, missingMetadata: {
            UserDefaults.standard.bool(forKey: Keys.aliasesPending) || CatalogSyncTarget.allCases.contains {
                self.catalogLastSync($0) == nil || self.catalogAttempt($0) != nil
            }
        }, notice: {
            if $0 != nil || self.syncNotice?.kind == .resources { self.syncNotice = $0 }
        })
    }

    func downloadCatalogResources() async throws {
        try await startCatalogDownload(manual: true)?.value
    }

    private func refreshCatalogMetadata(manual: Bool) async throws {
        let batch = CatalogSync(request: manual ? .retryIncomplete : .automatic)
        async let catalogs: Void = syncCatalogs(batch: batch, notifySettings: false, silent: true)
        async let stats: Void = syncStats(batch: batch, notifySettings: false, silent: true)
        _ = await (catalogs, stats)
        // A cached, still valid image index can mask an unsuccessful release probe.
        catalogSetup.manifestUnavailable = try await batch.manifestUnavailable()
    }

    private func checkLaunchUpdates() async {
        // Only the unrelated bootstrap and app-update checks are delayed.
        try? await Task.sleep(for: .seconds(SyncPolicy.bootstrapDelaySeconds))
        async let edgeBootstrapCheck: Void = refreshBootstrapIfNeeded()
        async let periodicAppUpdateCheck: Void = checkAppUpdateIfNeeded(manual: false, ignoreInterval: true)
        _ = await (periodicAppUpdateCheck, edgeBootstrapCheck)
        bootstrapPhase = .ready
    }

    func refreshBootstrapIfNeeded(force: Bool = false) async {
        guard catalogSetup.hasDecision else { return }
        _ = await bootstrapService.refreshIfNeeded(force: force)
        applyBootstrapState()
    }

    func dismissAnnouncement(_ announcement: AppAnnouncement) {
        bootstrapService.dismiss(announcement)
        applyBootstrapState()
    }

    private func applyBootstrapState() {
        globalAnnouncement = bootstrapService.announcement(placement: "global")
        syncAnnouncement = bootstrapService.announcement(placement: "sync")
        disabledEdgeFeatures = bootstrapService.disabledFeatures
    }

    // MARK: - App Version Update Check (Cold Launch + 2h Foreground Throttled for TestFlight & Sideload + Manual Check in About)

    func checkAppUpdateIfNeeded(manual: Bool, ignoreInterval: Bool = false) async {
        guard catalogSetup.hasDecision, !isCheckingAppUpdate else { return }
        if !manual && !ignoreInterval {
            let last = UserDefaults.standard.object(forKey: Keys.appUpdateCheck) as? TimeInterval
            guard bootstrapPhase.foregroundUpdateDue(lastCheck: last, now: Date().timeIntervalSince1970) else { return }
        }
        let channel = IOSInstallChannel.current
        if channel == .appStore {
            if manual { appUpdateToast = "请前往 App Store 检查更新" }
            let now = Date()
            if let lastAppStoreBootstrapAttempt {
                let elapsed = now.timeIntervalSince(lastAppStoreBootstrapAttempt)
                if elapsed >= 0 && elapsed < 60 { return }
            }
            lastAppStoreBootstrapAttempt = now
            await refreshBootstrapIfNeeded()
            return
        }
        let start = startDiagnostic("update_check", "开始检查更新（\(manual ? "手动" : "自动")）")
        isCheckingAppUpdate = true
        defer { isCheckingAppUpdate = false }

        do {
            if manual {
                appUpdateMessage = nil
                appUpdateToast = nil
            }
            let currentShort = Bundle.appVersion
            let currentBuild = Bundle.appBuild
            let check = try await bootstrapService.latestRelease(manual: manual, currentVersion: currentShort,
                                                                  currentBuild: currentBuild, knownUpdate: knownAppUpdate)
            applyBootstrapState()
            let latest = check.release
            let source = check.source.rawValue
            if check.source != .cache {
                UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: Keys.appUpdateCheck)
            }
            latestKnownRelease = latest
            let isNewer = latest.isNewer(than: currentShort, currentBuild: currentBuild)
            finishDiagnostic("update_check", isNewer ? "发现新版本（来源：\(source)）" : "当前已是最新版本", since: start)
            if isNewer {
                let ignored = UserDefaults.standard.string(forKey: Keys.ignoredAppUpdateVersion)
                if manual || ignored != latest.id {
                    if !manual && appUpdateBlockerCount > 0 {
                        pendingAppUpdate = latest
                    } else {
                        pendingAppUpdate = nil
                        availableAppUpdate = latest
                    }
                }
            } else if manual {
                let buildText = currentBuild.map { " (\($0))" } ?? ""
                appUpdateToast = "当前已是最新版本（v\(currentShort)\(buildText)）"
            }
        } catch is CancellationError {
            return
        } catch {
            recordDiagnosticFailure(operation: "update_check", error: error, since: start, message: "检查更新失败")
            if manual {
                appUpdateMessage = "检查更新失败，请检查网络连接后重试"
            }
        }
    }

    func beginAppUpdatePresentationBlock() {
        appUpdateBlockerCount += 1
    }

    func endAppUpdatePresentationBlock() {
        appUpdateBlockerCount = max(0, appUpdateBlockerCount - 1)
        if appUpdateBlockerCount == 0, let deferred = pendingAppUpdate {
            pendingAppUpdate = nil
            if availableAppUpdate == nil {
                availableAppUpdate = deferred
            }
        }
    }

    func ignoreAppUpdate(_ release: AppReleaseInfo) {
        UserDefaults.standard.set(release.id, forKey: Keys.ignoredAppUpdateVersion)
        availableAppUpdate = nil
        pendingAppUpdate = nil
    }

    nonisolated private static let cnProjection = CatalogPolicy.CNProjection {
        LXNSCatalogConverter.loadCN2027DSFallback()
    }

    @discardableResult
    private func storeCNBaseline(_ rawList: [SongData]) async -> SongSnapshot {
        let zCatalog = zetarakuCatalog
        let (rawSnapshot, displaySnapshot) = await Task.detached(priority: .userInitiated) { () -> (SongSnapshot, SongSnapshot) in
            let baseline = Self.cnProjection.baseline(rawList, overseas: zCatalog)
            let raw = Self.buildSnapshotSync(from: baseline)
            let display = Self.buildSnapshotSync(from: Self.cnProjection.display(baseline))
            return (raw, display)
        }.value
        cnSongs = rawSnapshot.songs
        cnSongsById = displaySnapshot.songsById
        prepareArchives(songs: cnSongsById)
        return displaySnapshot
    }

    private func applySnapshot(_ snapshot: SongSnapshot, epoch: Int? = nil) {
        if let epoch, regionEpoch != epoch { return }
        projectionEpoch &+= 1
        songs = snapshot.songs
        songsById = snapshot.songsById
        levelCheckBuckets = snapshot.levelCheckBuckets
        catalogRegion = serverRegion
        updateModules { $0.upgradeQueues(region: serverRegion, songsById: snapshot.songsById) }
        catalogRevision &+= 1
        ratingSync.reproject()
        rebuildPlateScopeCache()
    }

    private func applySongs(_ list: [SongData], epoch: Int? = nil) async {
        projectionEpoch &+= 1
        let projection = projectionEpoch
        let snapshot = await Task.detached(priority: .userInitiated) {
            Self.buildSnapshotSync(from: Self.cnProjection.display(list))
        }.value
        guard projection == projectionEpoch else { return }
        applySnapshot(snapshot, epoch: epoch)
    }

    @discardableResult
    private func applyZetarakuCatalog(
        _ catalog: ZetarakuCatalog,
        for region: MaimaiConstants.ServerRegion,
        epoch: Int? = nil
    ) async -> Int? {
        projectionEpoch &+= 1
        let projection = projectionEpoch
        let cnRef = cnSongs
        let idMap = dxDataIdMap
        let (snapshot, migrations) = await Task.detached(priority: .userInitiated) { () -> (SongSnapshot, [(legacyId: String, resolvedId: String)]) in
            let output = ZetarakuCatalogConverter.convertWithMigrations(
                catalog,
                region: region,
                cnReference: cnRef,
                dxIdMap: idMap
            )
            return (Self.buildSnapshotSync(from: output.songs), output.migratedIdPairs)
        }.value
        if let epoch, regionEpoch != epoch { return nil }
        guard projection == projectionEpoch else { return nil }
        migrateFavoriteIdsIfNeeded(migrations)
        applySnapshot(snapshot, epoch: epoch)
        return projectionEpoch
    }

    /// Smoothly upgrades any favorited temporary key (`zeta_dx_*`) to its official numeric ID once online `dxdata` provides it.
    private func migrateFavoriteIdsIfNeeded(_ pairs: [(legacyId: String, resolvedId: String)]) {
        guard !favoriteIds.isEmpty, !pairs.isEmpty else { return }
        var updated = favoriteIds
        var changed = false
        for pair in pairs where updated.contains(pair.legacyId) {
            updated.remove(pair.legacyId)
            updated.insert(pair.resolvedId)
            changed = true
        }
        if changed {
            favoriteIds = updated
        }
    }

    nonisolated private static func buildSnapshotSync(from list: [SongData]) -> SongSnapshot {
        let enriched = SongData.mergingCounterpartAliases(list)
        let sorted = enriched.sorted { SongData.isOrderedBeforeInDefaultSort($0, $1) }
        var seenIds = Set<String>()
        seenIds.reserveCapacity(sorted.count)
        var ordered: [SongData] = []
        ordered.reserveCapacity(sorted.count)
        var map: [Int: SongData] = [:]
        map.reserveCapacity(sorted.count)
        var byLevel: [String: [LevelCheckChartItem]] = [:]
        for song in sorted where seenIds.insert(song.id).inserted {
            ordered.append(song)
            if song.numericId > 0 {
                map[song.numericId] = song
            }
            if !song.isUtage && song.isDisabled != true {
                for chart in song.resolvedCharts {
                    byLevel[chart.level, default: []].append(LevelCheckChartItem(song: song, chart: chart))
                }
            }
        }
        var levelBuckets: [String: [LevelCheckDSBucket]] = [:]
        levelBuckets.reserveCapacity(byLevel.count)
        for (level, items) in byLevel {
            let grouped = Dictionary(grouping: items) { Int(($0.chart.ds * 10.0).rounded()) }
            levelBuckets[level] = grouped.keys.sorted(by: >).map { tenths in
                LevelCheckDSBucket(ds: Double(tenths) / 10.0, items: grouped[tenths] ?? [])
            }
        }
        return SongSnapshot(
            songs: ordered,
            songsById: map,
            levelCheckBuckets: levelBuckets
        )
    }

    private func applyChartStats(_ response: ChartStatsResponse) {
        var map: [Int: [ChartStatEntry]] = [:]
        map.reserveCapacity(response.charts.count)
        for (key, value) in response.charts {
            if let id = Int(key) {
                map[id] = value
            }
        }
        self.chartStats = map
        self.chartDiffStats = response.diffData ?? [:]
        recommendationRevision &+= 1
    }

    // MARK: - Server Region Switching & Remote Catalog Sync

    func switchServerRegion(_ newRegion: MaimaiConstants.ServerRegion) async {
        guard newRegion != serverRegion else { return }
        SyncDiagnostics.shared.record(operation: "action", message: "切换游戏区服：\(serverRegion.rawValue) -> \(newRegion.rawValue)")
        regionEpoch += 1
        let epoch = regionEpoch
        serverRegion = newRegion
        syncNotice = nil

        switch newRegion {
        case .cn:
            await applySongs(cnSongs, epoch: epoch)
        case .intl, .jp:
            if let catalog = zetarakuCatalog {
                await applyZetarakuCatalog(catalog, for: newRegion, epoch: epoch)
            } else {
                songs = []
                songsById = [:]
                levelCheckBuckets = [:]
                catalogRegion = newRegion
                catalogRevision &+= 1
                rebuildPlateScopeCache()
            }
            if regionEpoch == epoch, catalogSetup.enabled { await refreshZetarakuIfStale() }
        }
    }

    private func catalogLastSync(_ target: CatalogSyncTarget) -> Date? {
        switch target {
        case .songs: return cnSongs.isEmpty ? nil : lastCNCatalogSync
        case .aliases: return cnSongs.isEmpty ? nil : lastAliasSync
        case .plate: return plateCatalog == nil ? nil : lastPlateSync
        case .overseas: return zetarakuCatalog == nil ? nil : lastZetarakuSync
        case .stats: return chartStats.isEmpty ? nil : lastChartStatsSync
        }
    }

    private func catalogAttempt(_ target: CatalogSyncTarget) -> Date? {
        (UserDefaults.standard.object(forKey: target.retryKey) as? Double).map(Date.init(timeIntervalSince1970:))
    }

    private func catalogMode(_ target: CatalogSyncTarget, now: Date, request: CatalogRequest = .automatic,
                             backfill: Bool = false, publication: CatalogRelease? = nil,
                             reapplyAliases: Bool = false) -> CatalogSyncMode? {
        let defaults = UserDefaults.standard
        return target.mode(lastSync: catalogLastSync(target),
                           signedVersion: Int64(defaults.integer(forKey: target.versionKey)),
                           originVersion: (defaults.object(forKey: target.originKey) as? NSNumber)?.int64Value,
                           attempted: catalogAttempt(target), now: now, request: request,
                           backfill: backfill, publication: publication, reapplyAliases: reapplyAliases,
                           overseasMap: dxDataIdMap)
    }

    private func recordCatalogFailure(_ target: CatalogSyncTarget, _ error: Error) {
        guard !Task.isCancelled, !CatalogPolicy.isCancellation(error) else { return }
        UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: target.retryKey)
    }

    private func commitCatalogSync(_ target: CatalogSyncTarget, source: CatalogSyncSource) {
        let now = Date()
        let defaults = UserDefaults.standard
        let label: String
        switch source {
        case .signed(let version):
            defaults.set(version, forKey: target.versionKey)
            defaults.removeObject(forKey: target.originKey)
            label = "CDN \(version)"
        case .origin(let observed):
            defaults.set(observed, forKey: target.originKey)
            defaults.removeObject(forKey: target.versionKey)
            label = "原站"
        }
        defaults.removeObject(forKey: target.retryKey)
        switch target {
        case .songs: lastCNCatalogSync = now
        case .aliases: lastAliasSync = now
        case .plate: lastPlateSync = now
        case .overseas: lastZetarakuSync = now
        case .stats: lastChartStatsSync = now
        }
        SyncDiagnostics.shared.record(operation: "catalog_sync", message: "已保存 \(target.rawValue)（\(label)）")
    }

    func refreshCatalog(force: Bool) async {
        await syncAllCatalogsAndRules(force: force)
    }

    func syncAllCatalogsAndRules(force: Bool = false, notifySettings: Bool = false) async {
        await syncCatalogs(batch: CatalogSync(request: force ? .manual : .automatic), notifySettings: notifySettings)
    }

    private func syncCatalogs(batch: CatalogSync, notifySettings: Bool, silent: Bool = false) async {
        guard !isFetchingCNSongs, !isFetchingZetaraku, !isLoadingLocalData,
              catalogSetup.allowsRefresh(manual: batch.request.userInitiated) else {
            if notifySettings { catalogSyncToast = CatalogSyncActivity.busyMessage }
            return
        }
        guard catalogActivity.begin(silent: silent, onBusy: { if notifySettings { catalogSyncToast = $0 } }) else { return }
        await performCatalogBatch(batch, notifySettings: notifySettings)
        catalogActivity.finish()
        if !Task.isCancelled { await drainUnknownSongs() }
    }

    private func performCatalogBatch(_ batch: CatalogSync, notifySettings: Bool) async {
        let force = batch.request == .manual
        let publication = force ? nil : await batch.publishedRelease()
        let now = Date()
        let songMode = catalogMode(.songs, now: now, request: batch.request,
                                   backfill: cnSongs.allSatisfy { $0.releaseDate == nil }, publication: publication)
        let aliasMode = catalogMode(.aliases, now: now, request: batch.request, publication: publication,
                                    reapplyAliases: UserDefaults.standard.bool(forKey: Keys.aliasesPending))
        let replay = songMode != nil && aliasMode == nil
            ? catalogMode(.aliases, now: now, request: batch.request, publication: publication, reapplyAliases: true) : nil
        let plateMode = catalogMode(.plate, now: now, request: batch.request, publication: publication)
        let overseasMode = catalogMode(.overseas, now: now, request: batch.request,
                                       backfill: serverRegion != .cn && dxDataIdMap?.versionConstantsByKey == nil,
                                       publication: publication)
        guard songMode != nil || aliasMode != nil || plateMode != nil || overseasMode != nil else {
            if notifySettings { catalogSyncToast = "当前已是最新数据" }
            return
        }

        let start = startDiagnostic("catalog_sync", "开始曲库同步（\(force ? "手动" : "自动")，区服：\(serverRegion.rawValue)）")
        let previousPlate = plateCatalog
        let (cnResult, zErr, earlyProjection) = await CatalogSync.syncRegions(
            overseasMode: overseasMode,
            cn: {
                await self.performLXNSCatalogSync(batch, songs: songMode, aliases: aliasMode, plates: plateMode,
                                                  replayAliases: replay)
            },
            overseas: { await self.performZetarakuSync(batch, mode: $0) },
            publishIfEmpty: {
                guard let catalog = self.zetarakuCatalog, CatalogSync.Overseas.needsFirstProjection(
                    region: self.serverRegion, displayedRegion: self.catalogRegion, songs: self.songs
                ) else { return nil }
                return await self.applyZetarakuCatalog(catalog, for: self.serverRegion, epoch: self.regionEpoch)
            }
        )
        let cnErr = cnResult.error

        // A failed refresh must not re-apply an old snapshot over a newer projection.
        let updatedOverseas = overseasMode != nil && zErr == nil
        if cnResult.songs != nil || updatedOverseas {
            let cnSource = cnResult.songs ?? cnSongs
            let cnSnapshot: SongSnapshot? = cnSource.isEmpty ? nil : await storeCNBaseline(cnSource)
            if serverRegion == .cn, let cnSnapshot {
                applySnapshot(cnSnapshot, epoch: regionEpoch)
            } else if serverRegion != .cn, let catalog = zetarakuCatalog,
                      cnResult.songs != nil || earlyProjection != projectionEpoch {
                await applyZetarakuCatalog(catalog, for: serverRegion, epoch: regionEpoch)
            } else {
                rebuildPlateScopeCache()
            }
        } else if plateCatalog != previousPlate {
            rebuildPlateScopeCache()
        }

        // Keep any already-committed projection, but never turn cancellation
        // into a retry banner or an "up to date" notification.
        guard !Task.isCancelled, !CatalogPolicy.isCancellation(cnErr), !CatalogPolicy.isCancellation(zErr) else { return }
        if let cnErr { recordDiagnosticFailure(operation: "catalog_sync", channel: "lxns", error: cnErr, since: start, message: "曲库同步失败") }
        if let zErr { recordDiagnosticFailure(operation: "catalog_sync", error: zErr, since: start, message: "外服曲库同步失败") }
        let updated = serverRegion == .cn ? cnResult.primaryUpdated : updatedOverseas
        // A manual retry may only have refreshed a failed secondary dataset, e.g. aliases.
        if (updated || (force && cnErr == nil && zErr == nil)) && syncNotice?.kind == .songs { syncNotice = nil }
        let regionError = serverRegion == .cn
            ? (songMode?.allowOrigin == true && !cnResult.primaryUpdated ? cnErr : nil)
            : (overseasMode?.allowOrigin == true ? zErr : nil)
        if cnErr == nil && zErr == nil {
            finishDiagnostic("catalog_sync", "曲库同步完成（曲目=\(songs.count)）", since: start)
            if notifySettings { catalogSyncToast = "已更新至最新数据" }
        } else if catalogActivity.showsProgress, (force || regionError != nil), let err = regionError ?? cnErr ?? zErr {
            if notifySettings { catalogSyncMessage = "部分数据同步失败：\(err.localizedDescription)" }
            showCatalogFailure(err, regionFetchFailed: regionError != nil)
        }
    }

    private func showCatalogFailure(_ error: Error, regionFetchFailed: Bool) {
        syncNotice = DataSyncNotice(kind: .songs, message: CatalogPolicy.failureMessage(
            region: serverRegion, displayedRegion: catalogRegion,
            hasVisibleSongs: songs.contains { $0.isDisabled != true },
            regionFetchFailed: regionFetchFailed, detail: error.localizedDescription
        ))
    }

    private func refreshZetarakuIfStale() async {
        guard !isLoadingLocalData, !catalogActivity.busy, !isFetchingZetaraku, serverRegion != .cn,
              let mode = catalogMode(.overseas, now: Date(), backfill: dxDataIdMap?.versionConstantsByKey == nil) else { return }
        isFetchingZetaraku = true
        defer { isFetchingZetaraku = false }
        let batch = CatalogSync()
        if !mode.allowOrigin, let publication = await batch.publishedRelease(),
           !mode.accepts(publication, for: .zetaraku) { return }
        let start = startDiagnostic("catalog_sync", "开始外服曲库同步（自动，区服：\(serverRegion.rawValue)）")
        let err = await performZetarakuSync(batch, mode: mode)
        guard !Task.isCancelled, !CatalogPolicy.isCancellation(err) else { return }
        if err == nil, let catalog = zetarakuCatalog, serverRegion != .cn {
            await applyZetarakuCatalog(catalog, for: serverRegion, epoch: regionEpoch)
        }
        if let err {
            recordDiagnosticFailure(operation: "catalog_sync", error: err, since: start, message: "外服曲库同步失败")
        } else {
            finishDiagnostic("catalog_sync", "外服曲库同步完成（曲目=\(songs.count)）", since: start)
        }
        if serverRegion != .cn {
            if let err {
                if mode.allowOrigin { showCatalogFailure(err, regionFetchFailed: true) }
            } else if syncNotice?.kind == .songs { syncNotice = nil }
        }
    }

    private func performZetarakuSync(_ batch: CatalogSync, mode: CatalogSyncMode?) async -> Error? {
        guard let mode else { return nil }
        do {
            let download = try await batch.overseas(replacing: zetarakuCatalog, previousMap: dxDataIdMap, mode: mode)
            try await CatalogSync.persist(download.value, to: cachedOverseasURL)
            dxDataIdMap = download.value.idMap
            zetarakuCatalog = download.value.catalog
            commitCatalogSync(.overseas, source: download.source)
            return nil
        } catch {
            recordCatalogFailure(.overseas, error)
            return error
        }
    }

    private func performLXNSCatalogSync(
        _ batch: CatalogSync, songs: CatalogSyncMode?,
        aliases: CatalogSyncMode? = nil, plates: CatalogSyncMode? = nil,
        replayAliases: CatalogSyncMode? = nil, unknownSongIDs: Set<Int> = []
    ) async -> (songs: [SongData]?, error: Error?, primaryUpdated: Bool) {
        // Keep LXNS requests sequential. Aliases and songs share a file but
        // each has its own validation, completion receipt and retry clock.
        var failure: Error?
        var pending = cnSongs
        var addedSongs = false
        var receipts: [(CatalogSyncTarget, CatalogSyncSource)] = []
        var persisted: [SongData]?
        if let songs {
            do {
                let download = try await batch.songs(replacing: pending, mode: songs, unknownSongIDs: unknownSongIDs)
                pending = download.value
                addedSongs = pending.contains { cnSongsById[$0.numericId] == nil }
                receipts.append((.songs, download.source))
            } catch {
                recordCatalogFailure(.songs, error)
                failure = error
            }
        }
        var aliasResponse: LXNSAliasListResponse?
        if let mode = aliases ?? (addedSongs ? replayAliases : nil), !pending.isEmpty {
            do {
                let replay = batch.request.userInitiated && catalogAttempt(.aliases) == nil &&
                    (aliases == nil || UserDefaults.standard.bool(forKey: Keys.aliasesPending))
                let download = try await batch.aliases(for: pending, mode: mode, replay: replay ? pendingAliases : nil)
                pending = download.value
                aliasResponse = download.response
                if let source = download.source { receipts.append((.aliases, source)) }
            } catch {
                recordCatalogFailure(.aliases, error)
                failure = failure ?? error
            }
        }
        if !receipts.isEmpty || aliasResponse != nil {
            do {
                try await CatalogSync.persist(pending, to: cachedSongsURL)
                persisted = pending
                if let aliasResponse {
                    // Only the full response still contains names for songs absent from the seed.
                    let awaitingSongs = !receipts.contains { $0.0 == .songs } && catalogAttempt(.songs) != nil
                    pendingAliases = awaitingSongs ? aliasResponse : nil
                    UserDefaults.standard.removeObject(forKey: Keys.aliasesPending)
                } else if addedSongs {
                    // A failed or throttled replay must remain eligible after the songs commit.
                    UserDefaults.standard.set(true, forKey: Keys.aliasesPending)
                } else {
                    pendingAliases = nil
                }
                for (target, source) in receipts { commitCatalogSync(target, source: source) }
            } catch {
                for (target, _) in receipts { recordCatalogFailure(target, error) }
                failure = failure ?? error
            }
        }
        if let plates {
            do {
                let download = try await batch.plates(replacing: plateCatalog?.groups.count ?? 0, mode: plates)
                try await CatalogSync.persist(download.value, to: cachedPlatesURL)
                plateCatalog = download.value
                commitCatalogSync(.plate, source: download.source)
            } catch {
                recordCatalogFailure(.plate, error)
                failure = failure ?? error
            }
        }
        return (persisted, failure, persisted != nil && receipts.contains { $0.0 == .songs })
    }

    func refreshChartStatsIfStale(force: Bool = false, notifySettings: Bool = false) async {
        await syncStats(batch: CatalogSync(request: force ? .manual : .automatic), notifySettings: notifySettings)
    }

    private func syncStats(batch: CatalogSync, notifySettings: Bool, silent: Bool = false) async {
        let force = batch.request == .manual
        guard !isLoadingLocalData, catalogSetup.allowsRefresh(manual: batch.request.userInitiated),
              statsActivity.begin(silent: silent, onBusy: { if notifySettings { catalogSyncToast = $0 } }) else { return }
        defer { statsActivity.finish() }
        let publication = force ? nil : await batch.publishedRelease()
        let now = Date()
        guard let mode = catalogMode(.stats, now: now, request: batch.request, publication: publication) else {
            if notifySettings { catalogSyncToast = "当前已是最新数据" }
            return
        }
        let start = startDiagnostic("stats_sync", "开始拟合定数同步（\(force ? "手动" : "自动")，区服：\(serverRegion.rawValue)）")
        do {
            let download = try await batch.stats(replacing: CatalogPolicy.usableStats(chartStats), mode: mode)
            let url = cachedStatsURL
            try await Task.detached(priority: .utility) {
                try download.value.raw.write(to: url, options: .atomic)
            }.value
            commitCatalogSync(.stats, source: download.source)
            applyChartStats(download.value.stats)
            finishDiagnostic("stats_sync", "拟合定数同步完成（条目=\(chartStats.values.reduce(0) { $0 + $1.count })）", since: start)
            if notifySettings { catalogSyncToast = "拟合定数已刷新" }
            if syncNotice?.kind == .stats { syncNotice = nil }
        } catch {
            guard !Task.isCancelled, !CatalogPolicy.isCancellation(error) else { return }
            recordCatalogFailure(.stats, error)
            recordDiagnosticFailure(operation: "stats_sync", error: error, since: start, message: "拟合定数同步失败")
            guard statsActivity.showsProgress, mode.allowOrigin else { return }
            if notifySettings { catalogSyncMessage = "拟合定数获取失败：\(error.localizedDescription)" }
            syncNotice = DataSyncNotice(
                kind: .stats,
                message: chartStats.isEmpty ? "暂时无法获取拟合定数。" : "拟合定数更新失败，仍显示上次的数据。"
            )
        }
    }

    // MARK: - Multi-Channel Identity Connection, Sync & Writeback

    private func runRecordSync<T>(
        identityId: String?,
        operation: SyncOperationKind,
        channel: String? = nil,
        _ work: @escaping @MainActor () async throws -> T
    ) async throws -> T {
        let (name, label, defaultChannel): (String, String, String?) = switch operation {
        case .bind: ("bind", "绑定同步渠道", nil)
        case .quickSync: ("quick_sync", "快速同步", "selfHosted")
        case .fullSync: ("full_sync", "完整同步", "selfHosted")
        case .pullLXNS: ("pull_lxns", "同步落雪成绩", "lxns")
        case .pullDivingFish: ("pull_df", "同步水鱼成绩", "divingFish")
        case .pullMerged: ("pull_merged", "双查分器合并同步", nil)
        case .writeback: ("writeback", "上传成绩", nil)
        }
        let channel = channel ?? defaultChannel
        let start = startDiagnostic(name, "开始\(label)", channel: channel)
        let targetId = identityId?.lowercased()
        let selectionEpoch = identitySelectionEpoch
        try ensureCredentialStoreWritable()
        if let targetId, !identities.contains(where: { $0.id == targetId }) { throw CancellationError() }
        let comparable = targetId == recordsOwnerIdentityId && hasRatingScores
        let request = ratingSync.request(selectionEpoch: selectionEpoch, owner: targetId,
                                         region: serverRegion, records: comparable ? recordsByKey : nil)
        return try await coordinator.run(id: targetId, binding: operation == .bind) { [self] in
            lastSyncFailure = nil
            activeRatingRequest = request
            activeSyncTask = ActiveSyncTask(identityId: targetId, operation: operation)
            defer {
                activeRatingRequest = nil
                activeSyncTask = nil
            }
            do {
                let result = try await work()
                try Task.checkCancellation()
                lastSyncFailure = nil
                finishDiagnostic(name, "\(label)结束", since: start, channel: channel)
                return result
            } catch {
                if Task.isCancelled { throw CancellationError() }
                if selectionEpoch == identitySelectionEpoch, let targetId,
                   identities.contains(where: { $0.id == targetId }),
                   operation != .bind, operation != .writeback,
                   let message = Self.recordSyncFailureMessage(error) {
                    lastSyncFailure = (targetId, message)
                }
                recordDiagnosticFailure(operation: name, channel: channel, error: error, since: start, message: "\(label)失败")
                throw error
            }
        }
    }

    private func ticket(for id: String, allowNew: Bool = false) throws -> SyncGenerations.Ticket {
        try Task.checkCancellation()
        try ensureCredentialStoreWritable()
        guard let ticket = SyncGenerations.current,
              allowNew || identities.contains(where: { $0.id == id }) else { throw CancellationError() }
        try ticket.check(id)
        return ticket
    }

    private func protectCredentials<T>(_ work: () throws -> T) throws -> T {
        do { return try work() }
        catch let error as AccountCredentialStore.StorageError {
            if error == .read || error == .rollback { credentialStoreLoadFailed = true }
            throw error
        }
    }

    private func persist(_ list: [PlayerIdentity]) throws {
        try ensureCredentialStoreWritable()
        guard AccountCredentialStore.saveIdentities(list) else { throw AccountCredentialStore.StorageError.write }
        identities = list
    }

    private func updateSyncedIdentity(_ id: String, _ change: (inout PlayerIdentity) -> Void) throws {
        let current = try ticket(for: id)
        var list = identities
        guard let index = list.firstIndex(where: { $0.id == id }) else { throw CancellationError() }
        change(&list[index])
        try current.commit(for: id) { try persist(list) }
    }

    private func channelSecret<T: ChannelSecret>(_ type: T.Type, for id: String) throws -> T {
        _ = try ticket(for: id)
        guard let key = identities.first(where: { $0.id == id })?.bindingKey(for: T.channel) else {
            throw CancellationError()
        }
        let value = try protectCredentials {
            try AccountCredentialStore.checkedSecret(AccountCredentialStore.loadSecret(type, for: id), accountKey: key)
        }
        guard let value else { throw MaimaiAPIError.unauthorized("未找到已绑定的凭据，请重新绑定") }
        return value
    }

    private func saveRotatedSecret<T: ChannelSecret>(_ secret: T, for id: String) throws {
        let current = try ticket(for: id)
        guard let key = identities.first(where: { $0.id == id })?.bindingKey(for: T.channel),
              secret.accountKey == key else { throw AccountCredentialStore.StorageError.accountMismatch }
        try current.commit(for: id) {
            guard AccountCredentialStore.saveSecret(secret, for: id) ||
                    AccountCredentialStore.saveSecret(secret, for: id) else { throw AccountCredentialStore.StorageError.write }
        }
    }

    private func commitBinding<T: ChannelSecret>(_ secret: T, id: String, list: [PlayerIdentity]) throws {
        let current = try ticket(for: id, allowNew: true)
        var list = list
        guard let index = list.firstIndex(where: { $0.id == id }) else { throw CancellationError() }
        try list[index].recordBindingChange(T.channel, from: identities.first(where: { $0.id == id }))
        let firstBinding = identities.isEmpty && list.count == 1
        if firstBinding { updateModules { $0.prepareGuestQueue(for: id, region: serverRegion) } }
        try protectCredentials {
            try current.commit(for: id) { try AccountCredentialStore.commitBinding(secret, for: id, identities: list) }
        }
        if activeIdentityId == id { ratingSync.invalidateComparison() }
        if firstBinding { updateModules { $0.finishGuestQueue(profiles: list.map(\.id)) } }
        identities = list
    }

    nonisolated static func recordSyncFailureMessage(_ error: Error) -> String? {
        guard !(error is CancellationError), (error as? URLError)?.code != .cancelled else { return nil }
        if let apiError = error as? MaimaiAPIError {
            switch apiError {
            case .syncInProgress, .backendError(_, "SYNC_IN_PROGRESS", _, _): return nil
            default: break
            }
        }
        return (error as? MaimaiAPIError)?.recoveryMessage ?? error.localizedDescription
    }

    private func observations(_ id: String, _ collect: @escaping @Sendable () -> [SourceSample]) async throws -> [ArchiveObservation] {
        guard let identity = identities.first(where: { $0.id == id }) else { throw CancellationError() }
        return await Task.detached(priority: .utility) { collect().map { $0.observation(for: identity) } }.value
    }

    /// Called only after a durable binding. A failed first import can be retried without signing in again.
    private func finishBinding<T>(_ id: String, makeActive: Bool, _ work: () async throws -> T) async throws -> T {
        do { return try await work() }
        catch {
            _ = try ticket(for: id)
            if makeActive && canActivateAfterBinding(id) { activeIdentityId = id }
            throw initialRecordSyncFailure(error, for: id)
        }
    }

    private func initialRecordSyncFailure(_ error: Error, for identityId: String) -> Error {
        guard let message = Self.recordSyncFailureMessage(error) else { return error }
        let failure = MaimaiAPIError.recordSyncFailedAfterLogin(message)
        if identities.contains(where: { $0.id == identityId }) && activeIdentityId == identityId {
            lastSyncFailure = (identityId, failure.recoveryMessage)
        }
        return failure
    }

    private func recoverArchives() async {
        guard !credentialStoreLoadFailed else { return }
        let repository = recordRepository
        let players = identities
        await Task.detached(priority: .utility) {
            do {
                try repository.recoverDeletions(identities: players) { id in
                    let cleared = AccountCredentialStore.deleteAllChannelSecrets(for: id)
                    return AccountCredentialStore.deleteLegacyProfileSecret(for: id) && cleared
                }
            } catch {
                SyncDiagnostics.shared.record(operation: "archive", message: "档案清理未完成，将稍后重试")
            }
        }.value
    }

    // A committed sync, completed migration or rating backfill need not change identity metadata.
    private(set) var archiveRevisions = [String: Int]()

    private func didUpdateArchive(_ id: String) {
        guard !credentialStoreLoadFailed, identities.contains(where: { $0.id == id }) else { return }
        archiveRevisions = archiveRevisions.filter { key, _ in identities.contains { $0.id == key } }
        archiveRevisions[id, default: 0] &+= 1
    }

    private func prepareArchives(songs: [Int: SongData]) {
        guard !credentialStoreLoadFailed else { return }
        let players = identities
        let repository = recordRepository
        Task.detached(priority: .utility) { [weak self] in
            for player in players {
                do {
                    try repository.prepare(player, songs: songs)
                    await self?.didUpdateArchive(player.id)
                } catch {
                    SyncDiagnostics.shared.record(operation: "archive", message: "档案迁移或历史补算未完成，已保留原数据")
                }
            }
        }
    }

    func switchIdentity(to identityId: String) {
        let lower = identityId.lowercased()
        guard identities.contains(where: { $0.id == lower }), activeIdentityId != lower else { return }
        activeIdentityId = lower
        SyncDiagnostics.shared.record(operation: "action", message: "切换成绩档案（渠道：\(channelsSummary(activeIdentity))）")
    }

    private func channelsSummary(_ identity: PlayerIdentity?) -> String {
        let channels = [identity?.selfHosted != nil ? "cn" : nil, identity?.lxns != nil ? "lxns" : nil,
                        identity?.divingFish != nil ? "df" : nil].compactMap { $0 }
        return channels.isEmpty ? "none" : channels.joined(separator: "+")
    }

    func updateCustomNickname(_ raw: String, for identityId: String) {
        guard !credentialStoreLoadFailed else { return }
        let lower = identityId.lowercased()
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        var list = identities
        guard let idx = list.firstIndex(where: { $0.id == lower }),
              list[idx].customNickname != trimmed else {
            return
        }
        list[idx].customNickname = trimmed
        try? persist(list)
    }


    private func oldBackendToken(for id: String, removing channel: SyncChannelKind?) throws -> String? {
        guard channel == nil || channel == .selfHosted,
              let binding = identities.first(where: { $0.id == id })?.selfHosted else { return nil }
        let secret = try protectCredentials {
            try AccountCredentialStore.loadSecret(SelfHostedSecret.self, for: id).value()
        }
        guard let secret, secret.accountKey == nil || secret.accountKey == String(binding.externalUserId) else { return nil }
        return secret.syncToken
    }

    private func revokeBackendToken(_ token: String?) {
        let endpoint = selfHostedConfig
        guard endpoint.isConfigured, let token, !token.isEmpty, !token.hasPrefix("direct:") else { return }
        Task.detached(priority: .utility) { try? await MaimaiAPI.syncBackendUnbind(config: endpoint, syncToken: token) }
    }

    func removeIdentity(id: String) async throws {
        try await removeBinding(nil, id: id.lowercased())
    }

    func unbindChannel(_ channel: SyncChannelKind, from identityId: String) async throws {
        try await removeBinding(channel, id: identityId.lowercased())
    }

    private func removeBinding(_ channel: SyncChannelKind?, id: String) async throws {
        try ensureCredentialStoreWritable()
        inFlightTokenRefreshTasks[id]?.cancel()
        try await coordinator.mutate(id: id) {
            if let rotating = inFlightTokenRefreshTasks[id] { _ = await rotating.result }
            guard let idx = identities.firstIndex(where: { $0.id == id }) else { return }
            if let channel {
                guard identities[idx].bindingKey(for: channel) != nil else { return }
                try protectCredentials { try AccountCredentialStore.checkUnbind(identities[idx], channel: channel) }
            }
            let oldToken = try oldBackendToken(for: id, removing: channel)
            let repository = recordRepository
            if channel == nil {
                try await Task.detached(priority: .utility) { try repository.planDeletion(id) }.value
            }
            var updated = identities
            if let channel {
                switch channel {
                case .selfHosted: updated[idx].selfHosted = nil
                case .lxns: updated[idx].lxns = nil
                case .divingFish: updated[idx].divingFish = nil
                }
                try updated[idx].recordBindingChange(channel, from: identities[idx])
                updated[idx].hasMixedScoreSources = true
            } else {
                updated.remove(at: idx)
            }
            // Publish only after durable metadata. Never delete a still-referenced key.
            do { try persist(updated) }
            catch {
                if channel == nil { await recoverArchives() }
                throw error
            }
            if lastSyncFailure?.identityId == id { lastSyncFailure = nil }
            if activeIdentityId == id { ratingSync.invalidateComparison() }
            if channel == nil {
                updateModules { $0.forget(id) }
                sessionPractice = sessionPractice.filter { !$0.key.hasPrefix(id.lowercased() + "/") }
            }
            if channel == nil, activeIdentityId == id { activeIdentityId = updated.first?.id }
            let deleted: Bool
            if let channel {
                deleted = AccountCredentialStore.deleteSecret(channel, for: id)
            } else {
                let removed = AccountCredentialStore.deleteAllChannelSecrets(for: id)
                deleted = AccountCredentialStore.deleteLegacyProfileSecret(for: id) && removed
                if deleted {
                    try await Task.detached(priority: .utility) { try repository.delete(id) }.value
                }
            }
            revokeBackendToken(oldToken)
            guard deleted else {
                // A committed channel removal can be retried without locking the remaining bindings.
                if channel == nil { credentialStoreLoadFailed = true }
                throw AccountCredentialStore.StorageError.write
            }
            SyncDiagnostics.shared.record(operation: "action", channel: channel?.rawValue,
                                          message: channel == nil ? "移除成绩档案" : "解绑同步渠道")
        }
    }

    func retryCredentialStoreIfNeeded() {
        guard credentialStoreLoadFailed, !coordinator.busy else { return }
        let loaded = AccountCredentialStore.loadOrMigrateIdentities(appSupportDir: appSupportDir)
        guard !loaded.loadFailed, AccountCredentialStore.boundSecretsReadable(loaded.identities) else { return }
        // Recovery can suspend before it starts the cache read. A later sync owns its scores.
        recordsEpoch += 1
        let recoveryEpoch = recordsEpoch
        isRestoringCachedRecords = activeIdentityId != nil
        credentialStoreLoadFailed = false
        identities = loaded.identities
        inheritPlanIfNeeded()
        let selectionEpoch = identitySelectionEpoch
        Task {
            await recoverArchives()
            prepareArchives(songs: cnSongsById)
            guard selectionEpoch == identitySelectionEpoch, recoveryEpoch == recordsEpoch,
                  !credentialStoreLoadFailed else { return }
            if activeIdentityId == loaded.activeIdentityId { restoreCachedRecords() }
            else { activeIdentityId = loaded.activeIdentityId }
        }
    }

    func resetCredentialStoreAfterLoadFailure() async -> Bool {
        guard credentialStoreLoadFailed, !coordinator.busy else { return false }
        let repository = recordRepository
        do {
            try await coordinator.mutate(id: nil) {
                try await Task.detached(priority: .utility) {
                    try repository.reset { AccountCredentialStore.resetIdentitiesAfterLoadFailure() }
                }.value
            }
        } catch { return false }
        credentialStoreLoadFailed = false
        identities = []
        updateModules { $0.resetProfiles() }
        sessionPractice = sessionPractice.filter { $0.key.hasPrefix("guest/") }
        suppressNextIdentityRestore = true
        activeIdentityId = nil
        suppressNextIdentityRestore = false
        lastSyncFailure = nil
        recordsEpoch += 1
        isRestoringCachedRecords = false
        setCachedRecords([], ownerIdentityId: nil)
        return true
    }

    private func loadDirectSyncConfig() async throws -> LoadedDirectSyncConfig {
        _ = await bootstrapService.refreshIfNeeded(maxCacheAgeSec: 900)
        applyBootstrapState()
        guard !disabledEdgeFeatures.contains("cn_direct") else {
            throw MaimaiAPIError.unauthorized("国服直连正在维护中，请稍后再试")
        }
        return try await directSyncConfigService.loadConfig()
    }

    private func performDirectQRSync(loaded: LoadedDirectSyncConfig,
        operation: (CNDirectSyncEngine) async throws -> SyncBackendResponse) async throws -> SyncBackendResponse {
        do {
            return try await operation(CNDirectSyncEngine(config: loaded.config))
        } catch let error as CNDirectSyncError where error.isConfigRefreshable {
            SyncDiagnostics.shared.record(operation: "direct_config",
                message: "直连请求异常，尝试刷新远端配置（当前版本 \(loaded.version)）")
            if let refreshed = try? await directSyncConfigService.forceRefreshIfAllowed(), refreshed.version > loaded.version {
                throw MaimaiAPIError.unauthorized("直连协议已更新，请重新获取二维码后再试")
            }
            throw error
        }
    }

    /// 0A. CN Direct Bind (paste QR text/URL -> initial quick or full sync)
    @discardableResult
    func bindSelfHosted(
        qrContent: String,
        initialFullSync: Bool,
        targetIdentityId: String? = nil
    ) async throws -> (identity: PlayerIdentity, recordCount: Int) {
        try await runRecordSync(identityId: targetIdentityId, operation: .bind, channel: "selfHosted") { [self] in
            let endpoint = selfHostedConfig
            let resp: SyncBackendResponse
            let usedVersion: Int64?
            if edgeDirectConfigured {
                let loaded = try await loadDirectSyncConfig()
                usedVersion = loaded.version
                let uid = identities.first { $0.id == targetIdentityId?.lowercased() }?.selfHosted?.externalUserId
                resp = try await performDirectQRSync(loaded: loaded) { engine in
                    try await engine.bind(qrContent: qrContent, fullSync: initialFullSync, expectedUserID: uid)
                }
            } else {
                usedVersion = nil
                guard endpoint.isConfigured else {
                    throw MaimaiAPIError.unauthorized("当前版本暂不支持国服直连")
                }
                resp = try await MaimaiAPI.syncBackendBind(config: endpoint, qrContent: qrContent, fullSync: initialFullSync)
            }
            guard let syncToken = resp.syncToken, !syncToken.isEmpty else {
                throw MaimaiAPIError.httpError(-1, "服务端未返回同步令牌")
            }

            let explicitLower = targetIdentityId?.lowercased()
            if let explicitLower,
               let target = identities.first(where: { $0.id == explicitLower }),
               let existingUID = target.selfHosted?.externalUserId,
               existingUID != resp.profile.userId {
                if endpoint.isConfigured && !syncToken.hasPrefix("direct:") {
                    Task.detached(priority: .utility) {
                        try? await MaimaiAPI.syncBackendUnbind(config: endpoint, syncToken: syncToken)
                    }
                }
                throw MaimaiAPIError.backendError(
                    statusCode: 403,
                    code: "USER_ID_MISMATCH",
                    message: "二维码对应的玩家与该档案已绑定的国服账号不一致，请确认微信账号",
                    retryAfterSec: nil
                )
            }

            let resolvedId: String = {
                if let explicitLower,
                   identities.contains(where: { $0.id == explicitLower }) {
                    return explicitLower
                }
                if let existing = identities.first(where: { $0.selfHosted?.externalUserId == resp.profile.userId }) {
                    return existing.id
                }
                return UUID().uuidString.lowercased()
            }()

            let previousToken = try oldBackendToken(for: resolvedId, removing: .selfHosted)
            let mode: SyncMode = initialFullSync ? .full : .quick
            let nowMs = resp.syncedAtUnixMs > 0
                ? resp.syncedAtUnixMs
                : Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            let displayName = (resp.profile.userName?.isEmpty == false) ? resp.profile.userName! : "UID \(resp.profile.userId)"
            // Decoration carried over from this archive's previous CN binding is
            // only kept when it belongs to the same CN account (same user id);
            // a changed trophy id drops stored trophy name/color as a group.
            let existingSelfHosted = identities.first(where: { $0.id == resolvedId })?.selfHosted
            let isSameCNAccount = existingSelfHosted?.externalUserId == resp.profile.userId
            let bindingIconId = positiveDecorationId(resp.profile.iconId)
                ?? (isSameCNAccount ? positiveDecorationId(existingSelfHosted?.iconId) : nil)
            let bindingNameplateId = positiveDecorationId(resp.profile.nameplateId)
                ?? (isSameCNAccount ? positiveDecorationId(existingSelfHosted?.nameplateId) : nil)
            let bindingTrophyId = positiveDecorationId(resp.profile.trophyId)
                ?? (isSameCNAccount ? positiveDecorationId(existingSelfHosted?.trophyId) : nil)
            let keepExistingTrophyMetadata = isSameCNAccount
                && bindingTrophyId != nil
                && positiveDecorationId(existingSelfHosted?.trophyId) == bindingTrophyId
            // Full-profile fields: the incoming value wins when provided;
            // quick sync (which omits them) retains the same account's stored
            // values, and a different account never inherits them.
            func retainedPositive(_ incoming: Int?, _ existing: Int?) -> Int? {
                positiveDecorationId(incoming)
                    ?? (isSameCNAccount ? positiveDecorationId(existing) : nil)
            }
            func retainedValue<T>(_ incoming: T?, _ existing: T?) -> T? {
                incoming ?? (isSameCNAccount ? existing : nil)
            }
            let binding = SelfHostedBinding(
                externalUserId: resp.profile.userId,
                displayName: displayName,
                playerRating: resp.profile.playerRating,
                boundAtEpochMs: nowMs,
                iconId: bindingIconId,
                nameplateId: bindingNameplateId,
                trophyId: bindingTrophyId,
                courseRank: retainedValue(resp.profile.courseRank, existingSelfHosted?.courseRank),
                classRank: retainedValue(resp.profile.classRank, existingSelfHosted?.classRank),
                trophyName: keepExistingTrophyMetadata ? cleanedDecorationText(existingSelfHosted?.trophyName) : nil,
                trophyColor: keepExistingTrophyMetadata ? cleanedDecorationText(existingSelfHosted?.trophyColor) : nil,
                frameId: retainedPositive(resp.profile.frameId, existingSelfHosted?.frameId),
                partnerId: retainedPositive(resp.profile.partnerId, existingSelfHosted?.partnerId),
                highestRating: retainedValue(resp.profile.highestRating, existingSelfHosted?.highestRating),
                playCount: retainedValue(resp.profile.playCount, existingSelfHosted?.playCount),
                totalAwake: retainedValue(resp.profile.totalAwake, existingSelfHosted?.totalAwake),
                lastDataVersion: retainedValue(cleanedDecorationText(resp.profile.lastDataVersion), cleanedDecorationText(existingSelfHosted?.lastDataVersion)),
                lastPlayDate: retainedValue(cleanedDecorationText(resp.profile.lastPlayDate), cleanedDecorationText(existingSelfHosted?.lastPlayDate))
            )

            var list = identities
            if let idx = list.firstIndex(where: { $0.id == resolvedId }) {
                list[idx].selfHosted = binding
            } else {
                list.append(PlayerIdentity(id: resolvedId, label: displayName, selfHosted: binding))
            }
            try commitBinding(SelfHostedSecret(syncToken: syncToken), id: resolvedId, list: list)
            if previousToken != syncToken { revokeBackendToken(previousToken) }

            let shouldMakeActive = (activeIdentityId == nil) || (targetIdentityId == nil) || (activeIdentityId == resolvedId)
            return try await finishBinding(resolvedId, makeActive: shouldMakeActive) {
                let lookup = scoreImportSongLookup()
                let incoming = await Task.detached(priority: .userInitiated) {
                    ScoreSyncEngine.normalizeBackendRecords(resp.records, songsById: lookup, region: .cn)
                }.value

                let existingRecords = initialFullSync ? [] : try await loadRecordsSnapshot(for: resolvedId)
                let merged = initialFullSync
                    ? ScoreSyncEngine.applyFullSync(incoming: incoming)
                    : ScoreSyncEngine.mergeQuickSync(existing: existingRecords, incoming: incoming)

                try await installFetchedRecords(merged, for: resolvedId, syncMode: mode, makeActive: shouldMakeActive, syncedAt: nowMs,
                    observations: observations(resolvedId) { SourceSample.backend(resp, full: initialFullSync) })
                await refreshCNCatalogIfUnknownSongsFound(in: merged, for: resolvedId)
                let completionMessage = usedVersion.map { "绑定国服直连成功（客户端直连，配置版本 \($0)，共 \(merged.count) 条）" }
                    ?? "绑定国服直连成功（共 \(merged.count) 条）"
                SyncDiagnostics.shared.record(operation: "bind_cn", message: completionMessage)

                let updatedIdentity = identities.first(where: { $0.id == resolvedId }) ?? list.last!
                return (updatedIdentity, merged.count)
            }
        }
    }

    /// 0B. CN Direct Quick Sync (preserves local FC/FS badges)
    @discardableResult
    func quickSyncSelfHosted(identityId: String? = nil, writeback: Bool = false) async throws -> WritebackSummary? {
        return try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .quickSync) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  let identity = identities.first(where: { $0.id == targetId }),
                  let binding = identity.selfHosted else {
                throw MaimaiAPIError.unauthorized("当前档案未绑定国服直连")
            }
            let resp: SyncBackendResponse
            let usedVersion: Int64?
            if edgeDirectConfigured {
                let loaded = try await loadDirectSyncConfig()
                do {
                    let initial = try await CNDirectSyncEngine(config: loaded.config).quickSync(userID: binding.externalUserId)
                    resp = initial
                    usedVersion = loaded.version
                } catch let error as CNDirectSyncError where error.isConfigRefreshable {
                    SyncDiagnostics.shared.record(operation: "direct_config",
                                                  message: "直连请求异常，尝试刷新远端配置（当前版本 \(loaded.version)）")
                    guard let refreshed = try await directSyncConfigService.forceRefreshIfAllowed(), refreshed.version > loaded.version else {
                        throw error
                    }
                    resp = try await CNDirectSyncEngine(config: refreshed.config).quickSync(userID: binding.externalUserId)
                    usedVersion = refreshed.version
                }
            } else {
                usedVersion = nil
                guard selfHostedConfig.isConfigured else {
                    throw MaimaiAPIError.unauthorized("当前版本暂不支持国服直连")
                }
                let secret = try channelSecret(SelfHostedSecret.self, for: targetId)
                guard !secret.syncToken.isEmpty else {
                    throw MaimaiAPIError.unauthorized("国服直连已失效，请重新绑定")
                }

                let endpoint = selfHostedConfig
                resp = try await MaimaiAPI.syncBackendQuick(config: endpoint, syncToken: secret.syncToken)
            }

            let nowMs = resp.syncedAtUnixMs > 0
                ? resp.syncedAtUnixMs
                : Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            guard resp.profile.userId == binding.externalUserId else { throw AccountCredentialStore.StorageError.accountMismatch }
            let lookup = scoreImportSongLookup()
            let incoming = await Task.detached(priority: .userInitiated) {
                ScoreSyncEngine.normalizeBackendRecords(resp.records, songsById: lookup, region: .cn)
            }.value
            let existing = try await loadRecordsSnapshot(for: targetId)
            let merged = ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: incoming)

            try await installFetchedRecords(merged, for: targetId, syncMode: .quick, makeActive: false, syncedAt: nowMs,
                observations: observations(targetId) { SourceSample.backend(resp, full: false) }) { current in
                guard var hosted = current.selfHosted else { return }
                if let name = resp.profile.userName, !name.isEmpty { hosted.displayName = name }
                if let rating = resp.profile.playerRating { hosted.playerRating = rating }
                applyCNProfileDecoration(to: &hosted, profile: resp.profile)
                current.selfHosted = hosted
            }
            await refreshCNCatalogIfUnknownSongsFound(in: merged, for: targetId)
            let completionMessage = usedVersion.map { "快速同步完成（客户端直连，配置版本 \($0)，共 \(merged.count) 条）" }
                ?? "快速同步完成（共 \(merged.count) 条）"
            SyncDiagnostics.shared.record(operation: "quick_sync", message: completionMessage)

            if writeback {
                return try await performWriteback(for: targetId, localRecords: merged)
            }
            return nil
        }
    }

    /// 0C. CN Direct Full Sync (requires pasted QR, authoritative badge overwrite)
    @discardableResult
    func fullSyncSelfHosted(
        identityId: String? = nil,
        qrContent: String,
        writeback: Bool = false
    ) async throws -> WritebackSummary? {
        return try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .fullSync) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  let identity = identities.first(where: { $0.id == targetId }),
                  let binding = identity.selfHosted else {
                throw MaimaiAPIError.unauthorized("当前档案未绑定国服直连")
            }
            let resp: SyncBackendResponse
            let usedVersion: Int64?
            if edgeDirectConfigured {
                let loaded = try await loadDirectSyncConfig()
                usedVersion = loaded.version
                resp = try await performDirectQRSync(loaded: loaded) { engine in
                    try await engine.fullSync(expectedUserID: binding.externalUserId, qrContent: qrContent)
                }
            } else {
                usedVersion = nil
                guard selfHostedConfig.isConfigured else {
                    throw MaimaiAPIError.unauthorized("当前版本暂不支持国服直连")
                }
                let secret = try channelSecret(SelfHostedSecret.self, for: targetId)
                guard !secret.syncToken.isEmpty else {
                    throw MaimaiAPIError.unauthorized("国服直连已失效，请重新绑定")
                }

                let endpoint = selfHostedConfig
                resp = try await MaimaiAPI.syncBackendFull(config: endpoint, syncToken: secret.syncToken, qrContent: qrContent)
            }

            let nowMs = resp.syncedAtUnixMs > 0
                ? resp.syncedAtUnixMs
                : Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            guard resp.profile.userId == binding.externalUserId else { throw AccountCredentialStore.StorageError.accountMismatch }
            let lookup = scoreImportSongLookup()
            let incoming = await Task.detached(priority: .userInitiated) {
                ScoreSyncEngine.normalizeBackendRecords(resp.records, songsById: lookup, region: .cn)
            }.value
            let replaced = ScoreSyncEngine.applyFullSync(incoming: incoming)

            try await installFetchedRecords(replaced, for: targetId, syncMode: .full, makeActive: false, syncedAt: nowMs,
                observations: observations(targetId) { SourceSample.backend(resp, full: true) }) { current in
                guard var hosted = current.selfHosted else { return }
                if let name = resp.profile.userName, !name.isEmpty { hosted.displayName = name }
                if let rating = resp.profile.playerRating { hosted.playerRating = rating }
                applyCNProfileDecoration(to: &hosted, profile: resp.profile)
                current.selfHosted = hosted
            }
            await refreshCNCatalogIfUnknownSongsFound(in: replaced, for: targetId)
            let completionMessage = usedVersion.map { "完整同步完成（客户端直连，配置版本 \($0)，共 \(replaced.count) 条）" }
                ?? "完整同步完成（共 \(replaced.count) 条）"
            SyncDiagnostics.shared.record(operation: "full_sync", message: completionMessage)

            if writeback {
                return try await performWriteback(for: targetId, localRecords: replaced)
            }
            return nil
        }
    }

    /// 1. Diving-Fish Username + Password
    func connectDivingFishPassword(
        username: String,
        password: String,
        targetIdentityId: String? = nil
    ) async throws {
        try await runRecordSync(identityId: targetIdentityId, operation: .bind, channel: "divingFish") { [self] in
            let trimmedUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
            let cookie = try await MaimaiAPI.login(username: trimmedUser, password: password)

            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            let binding = DivingFishBinding(
                authMethod: .divingFishPassword,
                accountKey: trimmedUser,
                username: trimmedUser,
                nickname: "",
                boundAtEpochMs: nowMs
            )
            let targetId = try resolveOrCreateIdentity(
                secret: DivingFishSecret(username: trimmedUser, password: password, cookie: cookie),
                targetIdentityId: targetIdentityId,
                matchingDFKey: trimmedUser,
                defaultLabel: trimmedUser
            ) { identity in
                if identity.selfHosted != nil || identity.lxns != nil {
                    identity.hasMixedScoreSources = true
                }
                identity.divingFish = binding
            }
            let makeActive = (activeIdentityId == nil) || (targetIdentityId == nil) || (activeIdentityId == targetId)
            let resolvedIdentity = identities.first { $0.id == targetId }
            if resolvedIdentity?.selfHosted != nil {
                if makeActive && canActivateAfterBinding(targetId) {
                    activeIdentityId = targetId
                }
                SyncDiagnostics.shared.record(operation: "bind", channel: "divingFish", message: "绑定水鱼账号（保留国服直连成绩）")
                return
            }
            try await finishBinding(targetId, makeActive: makeActive) {
                let mergeExisting = ScoreSyncEngine.shouldMergeBindingRecords(
                    targetIdentityId: targetIdentityId,
                    resolvedIdentity: resolvedIdentity
                )
                try await performPullDivingFish(for: targetId, mergeExisting: mergeExisting, makeActive: makeActive)
            }
        }
    }

    /// 2. Diving-Fish Import-Token (`Import-Token` header)
    func connectDivingFishImportToken(
        _ rawToken: String,
        remarkName: String = "",
        targetIdentityId: String? = nil
    ) async throws {
        try await runRecordSync(identityId: targetIdentityId, operation: .bind, channel: "divingFish") { [self] in
            let token = rawToken.trimmingCharacters(in: .whitespacesAndNewlines)
            let resp = try await retryScoreRead { try await MaimaiAPI.fetchPlayerRecords(importToken: token) }

            let trimmedRemark = remarkName.trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedUsername = (resp.username?.isEmpty == false) ? resp.username! : trimmedRemark
            let accountKey = (resp.username?.isEmpty == false) ? resp.username! : "df_token_\(token.sha256Hex.prefix(16))"
            let resolvedNickname = (resp.nickname?.isEmpty == false) ? resp.nickname! : trimmedRemark
            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())

            let binding = DivingFishBinding(
                authMethod: .divingFishImportToken,
                accountKey: accountKey,
                username: resolvedUsername,
                nickname: resolvedNickname,
                boundAtEpochMs: nowMs
            )
            let targetId = try resolveOrCreateIdentity(
                secret: DivingFishSecret(username: resolvedUsername, importToken: token),
                targetIdentityId: targetIdentityId,
                matchingDFKey: accountKey,
                defaultLabel: resolvedNickname.isEmpty ? resolvedUsername : resolvedNickname
            ) { identity in
                if identity.selfHosted != nil || identity.lxns != nil {
                    identity.hasMixedScoreSources = true
                }
                identity.divingFish = binding
            }
            let makeActive = (activeIdentityId == nil) || (targetIdentityId == nil) || (activeIdentityId == targetId)
            let resolvedIdentity = identities.first { $0.id == targetId }
            if resolvedIdentity?.selfHosted != nil {
                if makeActive && canActivateAfterBinding(targetId) {
                    activeIdentityId = targetId
                }
                SyncDiagnostics.shared.record(operation: "bind", channel: "divingFish", message: "绑定水鱼导入密钥（保留国服直连成绩）")
                return
            }
            try await finishBinding(targetId, makeActive: makeActive) {
                let fetched = resp.records
                let merge = ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: targetIdentityId, resolvedIdentity: resolvedIdentity)
                let existing = merge ? try await loadRecordsSnapshot(for: targetId) : []
                let finalRecords = existing.isEmpty ? ScoreSyncEngine.applyFullSync(incoming: fetched)
                    : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: fetched)
                try await installFetchedRecords(finalRecords, for: targetId, syncMode: .divingFish, makeActive: makeActive,
                    observations: observations(targetId) { [.divingFish(resp)] }) {
                    if !existing.isEmpty { $0.hasMixedScoreSources = true }
                }
                await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: targetId)
            }
        }
    }

    /// 3. LXNS OAuth 2.0 + PKCE (`ASWebAuthenticationSession`)
    func connectLXNSOAuth(
        using webAuthRunner: WebAuthSessionRunner,
        targetIdentityId: String? = nil
    ) async throws {
        let start = DispatchTime.now().uptimeNanoseconds
        let authorization = coordinator.generations.capture(targetIdentityId)
        let code: String
        let verifier: String
        do {
            try ensureCredentialStoreWritable()
            guard !isSyncingRecords else { throw MaimaiAPIError.syncInProgress }

            verifier = try PKCEHelper.generateCodeVerifier()
            let challenge = PKCEHelper.codeChallengeS256(for: verifier)
            let state = try PKCEHelper.randomURLSafeString(byteCount: 16)
            let nonce = try PKCEHelper.randomURLSafeString(byteCount: 16)
            guard let authorizeURL = MaimaiAPI.buildLXNSAuthorizeURL(
                state: state,
                nonce: nonce,
                codeChallenge: challenge
            ) else {
                throw MaimaiAPIError.invalidURL
            }

            let callbackURL = try await webAuthRunner.authenticate(
                url: authorizeURL,
                callbackScheme: LXNSConfiguration.callbackScheme
            )
            try authorization.check(targetIdentityId)
            code = try MaimaiAPI.parseOAuthCallback(url: callbackURL, expectedState: state)
        } catch {
            recordDiagnosticFailure(operation: "bind", channel: "lxns", error: error, since: start, message: "落雪授权失败")
            throw error
        }

        try await runRecordSync(identityId: targetIdentityId, operation: .bind, channel: "lxns") { [self] in
            let tokenResp = try await MaimaiAPI.exchangeLXNSCode(code: code, codeVerifier: verifier)
            let expiresAt = Int64((Date().timeIntervalSince1970 + Double(tokenResp.expiresIn)).rounded())
            let userInfo = try? await MaimaiAPI.fetchLXNSUserInfo(accessToken: tokenResp.accessToken)

            let accountKey: String = {
                if let sub = userInfo?.sub, !sub.isEmpty { return "oidc_\(sub)" }
                return "lxns_oauth_\(UUID().uuidString.lowercased())"
            }()
            // Existing archives (including CN-only ones) must verify the player before replacing credentials.
            // A brand new archive pins its player on first pull and can retry that pull after a network error.
            let verifyBeforeCommit = targetIdentityId != nil || identities.contains { $0.lxns?.accountKey == accountKey }
            let friendCode: Int64?
            if verifyBeforeCommit {
                let player = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayer(bearerToken: tokenResp.accessToken) }
                friendCode = player.friendCode.flatMap { $0 > 0 ? $0 : nil }
            } else {
                friendCode = nil
            }
            let lxUsername = userInfo?.displayUsername ?? ""
            let grantedScopes = tokenResp.scope
            let hasWriteScope = grantedScopes?.split(whereSeparator: \.isWhitespace).contains("write_player") ?? true
            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())

            let binding = LXNSBinding(
                authMethod: .lxnsOAuth,
                accountKey: accountKey,
                displayName: lxUsername.isEmpty ? "落雪用户" : lxUsername,
                friendCode: friendCode,
                hasWriteScope: hasWriteScope,
                boundAtEpochMs: nowMs
            )
            let targetId = try resolveOrCreateIdentity(
                secret: LXNSSecret(accessToken: tokenResp.accessToken, refreshToken: tokenResp.refreshToken ?? "",
                                   accessTokenExpiresAtEpochSec: expiresAt, grantedScopes: grantedScopes),
                targetIdentityId: targetIdentityId,
                matchingLXNSKey: accountKey,
                defaultLabel: binding.displayName
            ) { identity in
                if identity.selfHosted != nil || identity.divingFish != nil {
                    identity.hasMixedScoreSources = true
                }
                // OAuth binding has no player decoration yet: carry over the
                // previous LXNS decoration only for the same LXNS account.
                // (When no CN binding exists, performPullLXNS below refills it.)
                var preservedBinding = binding
                if isSameLXNSAccount(preservedBinding, as: identity.lxns) {
                    fillMissingLXNSDecoration(from: identity.lxns, to: &preservedBinding)
                }
                identity.lxns = preservedBinding
            }

            let makeActive = (activeIdentityId == nil) || (targetIdentityId == nil) || (activeIdentityId == targetId)
            let resolvedIdentity = identities.first { $0.id == targetId }
            if resolvedIdentity?.selfHosted != nil {
                if makeActive && canActivateAfterBinding(targetId) {
                    activeIdentityId = targetId
                }
                SyncDiagnostics.shared.record(operation: "bind", channel: "lxns", message: "绑定落雪账号（保留国服直连成绩）")
                return
            }
            try await finishBinding(targetId, makeActive: makeActive) {
                let mergeExisting = ScoreSyncEngine.shouldMergeBindingRecords(
                    targetIdentityId: targetIdentityId,
                    resolvedIdentity: resolvedIdentity
                )
                try await performPullLXNS(for: targetId, mergeExisting: mergeExisting, makeActive: makeActive)
            }
        }
    }

    /// 4. LXNS Personal API Key (`X-User-Token`)
    func connectLXNSPersonalToken(
        _ rawToken: String,
        remarkName: String = "",
        targetIdentityId: String? = nil
    ) async throws {
        try await runRecordSync(identityId: targetIdentityId, operation: .bind, channel: "lxns") { [self] in
            let token = rawToken.trimmingCharacters(in: .whitespacesAndNewlines)
            let (player, lxScores) = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayerAndScores(personalToken: token) }

            let trimmedRemark = remarkName.trimmingCharacters(in: .whitespacesAndNewlines)
            let friendCode = player?.friendCode.flatMap { $0 > 0 ? $0 : nil }
            let accountKey = LXNSBinding.personalTokenAccountKey(token: token, friendCode: friendCode)
            let nickname = (player?.name.isEmpty == false) ? player!.name : (trimmedRemark.isEmpty ? "落雪用户" : trimmedRemark)
            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())

            let playerDecoration = player?.decoration ?? PlayerDecoration()
            let binding = LXNSBinding(
                authMethod: .lxnsPersonalToken,
                accountKey: accountKey,
                displayName: nickname,
                friendCode: friendCode,
                hasWriteScope: true,
                boundAtEpochMs: nowMs,
                iconId: playerDecoration.positiveIconId,
                nameplateId: playerDecoration.positiveNameplateId,
                trophyId: playerDecoration.positiveTrophyId,
                courseRank: playerDecoration.courseRank,
                classRank: playerDecoration.classRank,
                trophyName: playerDecoration.trophyName,
                trophyColor: playerDecoration.trophyColor,
                frameId: playerDecoration.positiveFrameId,
                star: playerDecoration.totalAwake
            )
            let targetId = try resolveOrCreateIdentity(
                secret: LXNSSecret(personalToken: token, grantedScopes: LXNSConfiguration.scopes),
                targetIdentityId: targetIdentityId,
                matchingLXNSKey: accountKey,
                defaultLabel: nickname
            ) { identity in
                if identity.selfHosted != nil || identity.divingFish != nil {
                    identity.hasMixedScoreSources = true
                }
                var preservedBinding = binding
                if isSameLXNSAccount(preservedBinding, as: identity.lxns) {
                    fillMissingLXNSDecoration(from: identity.lxns, to: &preservedBinding)
                }
                identity.lxns = preservedBinding
            }

            let makeActive = (activeIdentityId == nil) || (targetIdentityId == nil) || (activeIdentityId == targetId)
            let resolvedIdentity = identities.first { $0.id == targetId }
            if resolvedIdentity?.selfHosted != nil {
                if makeActive && canActivateAfterBinding(targetId) {
                    activeIdentityId = targetId
                }
                SyncDiagnostics.shared.record(operation: "bind", channel: "lxns", message: "绑定落雪个人密钥（保留国服直连成绩）")
                return
            }

            try await finishBinding(targetId, makeActive: makeActive) {
                let lookup = scoreImportSongLookup()
                let converted = await Task.detached(priority: .userInitiated) {
                    LXNSCatalogConverter.convertScores(lxScores, songsById: lookup)
                }.value
                let merge = ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: targetIdentityId, resolvedIdentity: resolvedIdentity)
                let existing = merge ? try await loadRecordsSnapshot(for: targetId) : []
                let finalRecords = existing.isEmpty ? ScoreSyncEngine.applyFullSync(incoming: converted)
                    : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: converted)
                try await installFetchedRecords(finalRecords, for: targetId, syncMode: .lxns, makeActive: makeActive,
                    observations: observations(targetId) { [.lxns(player, lxScores)] }) {
                    if !existing.isEmpty { $0.hasMixedScoreSources = true }
                }
                await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: targetId)
            }
        }
    }

    func pullFromLXNS(identityId: String? = nil) async throws {
        try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .pullLXNS) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  let identity = identities.first(where: { $0.id == targetId }),
                  identity.lxns != nil else {
                throw MaimaiAPIError.unauthorized("当前档案未绑定落雪咖啡屋")
            }
            if identity.selfHosted != nil {
                throw MaimaiAPIError.unauthorized("已绑定国服直连，请使用快速同步或完整同步")
            }
            let mergeExisting = identity.hasMixedScoreSources ||
                (identity.boundChannelCount > 1) ||
                (identity.lastSyncMode != nil && identity.lastSyncMode != .lxns)
            try await performPullLXNS(for: targetId, mergeExisting: mergeExisting, makeActive: false)
        }
    }

    func pullFromDivingFish(identityId: String? = nil) async throws {
        try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .pullDivingFish) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  let identity = identities.first(where: { $0.id == targetId }),
                  identity.divingFish != nil else {
                throw MaimaiAPIError.unauthorized("当前档案未绑定水鱼查分器")
            }
            if identity.selfHosted != nil {
                throw MaimaiAPIError.unauthorized("已绑定国服直连，请使用快速同步或完整同步")
            }
            let mergeExisting = identity.hasMixedScoreSources ||
                (identity.boundChannelCount > 1) ||
                (identity.lastSyncMode != nil && identity.lastSyncMode != .divingFish)
            try await performPullDivingFish(for: targetId, mergeExisting: mergeExisting, makeActive: false)
        }
    }

    @discardableResult
    func pullMergedProbers(identityId: String? = nil) async throws -> SyncOutcome {
        return try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .pullMerged) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  let identity = identities.first(where: { $0.id == targetId }),
                  identity.lxns != nil,
                  identity.divingFish != nil else {
                throw MaimaiAPIError.unauthorized("当前档案未同时绑定落雪咖啡屋和水鱼查分器")
            }
            if identity.selfHosted != nil {
                throw MaimaiAPIError.unauthorized("已绑定国服直连，请使用快速同步或完整同步")
            }
            let start = DispatchTime.now().uptimeNanoseconds
            async let lxnsResult: Result<(playerName: String?, decoration: PlayerDecoration, records: [ProberRecord], sample: SourceSample), Error> = {
                do {
                    return .success(try await self.fetchLXNSRecordsRaw(for: targetId))
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    return .failure(error)
                }
            }()
            async let dfResult: Result<ProberRecordsResponse, Error> = {
                do {
                    return .success(try await self.fetchDivingFishRecordsRaw(for: targetId))
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    return .failure(error)
                }
            }()

            let (lxRes, dfRes) = try await (lxnsResult, dfResult)
            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            let existing = try await loadRecordsSnapshot(for: targetId)

            switch (lxRes, dfRes) {
            case let (.success(lx), .success(df)):
                let withDF = existing.isEmpty
                    ? ScoreSyncEngine.applyFullSync(incoming: df.records)
                    : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: df.records)
                let finalRecords = ScoreSyncEngine.mergeQuickSync(existing: withDF, incoming: lx.records)
                try await installFetchedRecords(finalRecords, for: targetId, syncMode: .lxns, makeActive: false, syncedAt: nowMs,
                    observations: observations(targetId) { [lx.sample, .divingFish(df)] }) { identity in
                    if let name = lx.playerName, !name.isEmpty { identity.lxns?.displayName = name }
                    if var lxnsBinding = identity.lxns {
                        applyLXNSDecoration(lx.decoration, to: &lxnsBinding)
                        identity.lxns = lxnsBinding
                    }
                    if let uname = df.username, !uname.isEmpty { identity.divingFish?.username = uname }
                    if let nick = df.nickname, !nick.isEmpty { identity.divingFish?.nickname = nick }
                    identity.hasMixedScoreSources = true
                }
                await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: targetId)
                SyncDiagnostics.shared.record(operation: "pull_merged", message: "双查分器合并同步完成（共 \(finalRecords.count) 条）")
                return SyncOutcome()

            case let (.success(lx), .failure(dfErr)):
                let finalRecords = existing.isEmpty
                    ? ScoreSyncEngine.applyFullSync(incoming: lx.records)
                    : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: lx.records)
                try await installFetchedRecords(finalRecords, for: targetId, syncMode: .lxns, makeActive: false, syncedAt: nowMs,
                    observations: observations(targetId) { [lx.sample, SourceSample(source: "divingFish", coverage: "failed")] }) { identity in
                    if let name = lx.playerName, !name.isEmpty { identity.lxns?.displayName = name }
                    if var lxnsBinding = identity.lxns {
                        applyLXNSDecoration(lx.decoration, to: &lxnsBinding)
                        identity.lxns = lxnsBinding
                    }
                    identity.hasMixedScoreSources = true
                }
                await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: targetId)
                recordDiagnosticFailure(operation: "pull_merged", channel: "divingFish", error: dfErr, since: start, message: "双查分器合并同步失败")
                return SyncOutcome(warningMessage: "水鱼同步失败（已合并落雪与本地最佳成绩）：\(dfErr.localizedDescription)")

            case let (.failure(lxErr), .success(df)):
                let finalRecords = existing.isEmpty
                    ? ScoreSyncEngine.applyFullSync(incoming: df.records)
                    : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: df.records)
                try await installFetchedRecords(finalRecords, for: targetId, syncMode: .divingFish, makeActive: false, syncedAt: nowMs,
                    observations: observations(targetId) { [SourceSample(source: "lxns", coverage: "failed"), .divingFish(df)] }) { identity in
                    if let uname = df.username, !uname.isEmpty { identity.divingFish?.username = uname }
                    if let nick = df.nickname, !nick.isEmpty { identity.divingFish?.nickname = nick }
                    identity.hasMixedScoreSources = true
                }
                await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: targetId)
                recordDiagnosticFailure(operation: "pull_merged", channel: "lxns", error: lxErr, since: start, message: "双查分器合并同步失败")
                return SyncOutcome(warningMessage: "落雪同步失败（已合并水鱼与本地最佳成绩）：\(lxErr.localizedDescription)")

            case let (.failure(lxErr), .failure(dfErr)):
                recordDiagnosticFailure(operation: "pull_merged", channel: "lxns", error: lxErr, since: start, message: "双查分器合并同步失败")
                recordDiagnosticFailure(operation: "pull_merged", channel: "divingFish", error: dfErr, since: start, message: "双查分器合并同步失败")
                throw MaimaiAPIError.httpError(
                    -1,
                    "落雪与水鱼均同步失败：落雪（\(lxErr.localizedDescription)）；水鱼（\(dfErr.localizedDescription)）"
                )
            }
        }
    }

    func writebackToBoundProbers(identityId: String? = nil) async throws -> WritebackSummary {
        return try await runRecordSync(identityId: identityId ?? activeIdentityId, operation: .writeback) { [self, activeIdentityId] in
            guard let targetId = (identityId ?? activeIdentityId)?.lowercased(),
                  identities.contains(where: { $0.id == targetId }) else {
                throw MaimaiAPIError.unauthorized("请先选择要上传的成绩档案")
            }
            let localRecords = try await loadRecordsSnapshot(for: targetId)
            return try await performWriteback(for: targetId, localRecords: localRecords)
        }
    }

    /// Runs the identity's default sync plan (CN Direct quick sync, merged probers, or single prober pull).
    @discardableResult
    func syncActiveIdentityDefault() async throws -> SyncOutcome {
        guard let identity = activeIdentity else {
            throw MaimaiAPIError.unauthorized("请先添加成绩档案或绑定账号")
        }
        switch identity.syncPlan {
        case .cnDirectQuick:
            _ = try await quickSyncSelfHosted(identityId: identity.id, writeback: false)
            return SyncOutcome()
        case .singleProber(.lxns):
            try await pullFromLXNS(identityId: identity.id)
            return SyncOutcome()
        case .singleProber(.divingFish):
            try await pullFromDivingFish(identityId: identity.id)
            return SyncOutcome()
        case .singleProber:
            throw MaimaiAPIError.unauthorized("请先绑定账号或查分器")
        case .mergedProbers:
            return try await pullMergedProbers(identityId: identity.id)
        case .none:
            throw MaimaiAPIError.unauthorized("请先绑定账号或查分器")
        }
    }

    // MARK: - Internal Channel Sync & Writeback Helpers

    private func ensureCredentialStoreWritable() throws {
        if credentialStoreLoadFailed {
            throw MaimaiAPIError.unauthorized("本地安全存储读取异常，已暂停写入以保护档案；请重启 App 或解锁设备后重试")
        }
    }

    private func resolveOrCreateIdentity<T: ChannelSecret>(
        secret: T,
        targetIdentityId: String?,
        matchingSelfHostedId: Int64? = nil,
        matchingLXNSKey: String? = nil,
        matchingDFKey: String? = nil,
        defaultLabel: String,
        mutate: (inout PlayerIdentity) -> Void
    ) throws -> String {
        var list = identities
        if let targetIdentityId, !list.contains(where: { $0.id == targetIdentityId.lowercased() }) {
            throw CancellationError()
        }
        let targetIdx: Int? = {
            if let explicit = targetIdentityId?.lowercased(),
               let i = list.firstIndex(where: { $0.id == explicit }) {
                return i
            }
            if let uid = matchingSelfHostedId,
               let i = list.firstIndex(where: { $0.selfHosted?.externalUserId == uid }) {
                return i
            }
            if let key = matchingLXNSKey,
               let i = list.firstIndex(where: { $0.lxns?.accountKey == key }) {
                return i
            }
            if let key = matchingDFKey,
               let i = list.firstIndex(where: { $0.divingFish?.accountKey == key }) {
                return i
            }
            return nil
        }()

        let resolvedId: String
        if let idx = targetIdx {
            mutate(&list[idx])
            if list[idx].label.isEmpty && !defaultLabel.isEmpty {
                list[idx].label = defaultLabel
            }
            resolvedId = list[idx].id
        } else {
            var created = PlayerIdentity(
                id: UUID().uuidString.lowercased(),
                label: defaultLabel
            )
            mutate(&created)
            list.append(created)
            resolvedId = created.id
        }
        try commitBinding(secret, id: resolvedId, list: list)
        return resolvedId
    }

    private func isTransientSyncError(_ error: Error) -> Bool {
        if error is CancellationError { return false }
        if let urlError = error as? URLError {
            return urlError.code != .cancelled
        }
        if case let MaimaiAPIError.httpError(code, _) = error {
            return code >= 500 || code == -1
        }
        if case let MaimaiAPIError.backendError(statusCode, _, _, _) = error {
            return statusCode >= 500
        }
        return false
    }

    private func retryScoreRead<T>(_ work: () async throws -> T) async throws -> T {
        do {
            return try await work()
        } catch {
            guard isTransientSyncError(error) else { throw error }
            try await Task.sleep(nanoseconds: 600_000_000)
            return try await work()
        }
    }

    private func startDiagnostic(_ operation: String, _ message: String, channel: String? = nil) -> UInt64 {
        let start = DispatchTime.now().uptimeNanoseconds
        SyncDiagnostics.shared.record(operation: operation, channel: channel, message: message)
        return start
    }

    private func finishDiagnostic(_ operation: String, _ message: String, since start: UInt64, channel: String? = nil) {
        SyncDiagnostics.shared.record(operation: operation, channel: channel, message: message,
            durationMs: SyncDiagnostics.elapsedMs(since: start))
    }

    private func recordDiagnosticFailure(operation: String, channel: String? = nil, error: Error,
                                         since start: UInt64? = nil, message: String = "成绩同步失败") {
        let fields = SyncDiagnostics.failureFields(error)
        SyncDiagnostics.shared.record(operation: operation, channel: channel, statusCode: fields.status,
            errorCode: fields.code, message: message, durationMs: start.map { SyncDiagnostics.elapsedMs(since: $0) })
    }

    private func fetchDivingFishRecordsRaw(
        for identityId: String
    ) async throws -> ProberRecordsResponse {
        guard let identity = identities.first(where: { $0.id == identityId }),
              let df = identity.divingFish else {
            throw MaimaiAPIError.unauthorized("当前档案未绑定水鱼查分器")
        }
        var secret = try channelSecret(DivingFishSecret.self, for: identityId)

        let resp: ProberRecordsResponse
        switch df.authMethod {
        case .divingFishPassword:
            let username = df.username.isEmpty ? secret.username : df.username
            let password = secret.password
            var cookie = secret.cookie

            let (fetchedResp, usedCookie) = try await { () async throws -> (ProberRecordsResponse, String) in
                if cookie.isEmpty {
                    guard !username.isEmpty, !password.isEmpty else {
                        throw MaimaiAPIError.unauthorized("水鱼登录已过期，请解绑后重新绑定")
                    }
                    cookie = try await MaimaiAPI.login(username: username, password: password)
                }
                do {
                    let r = try await retryScoreRead { try await MaimaiAPI.fetchPlayerRecords(cookie: cookie) }
                    return (r, cookie)
                } catch where MaimaiAPI.shouldRetryLogin(after: error) {
                    guard !username.isEmpty, !password.isEmpty else { throw error }
                    let newCookie = try await MaimaiAPI.login(username: username, password: password)
                    let r = try await retryScoreRead { try await MaimaiAPI.fetchPlayerRecords(cookie: newCookie) }
                    return (r, newCookie)
                }
            }()

            if usedCookie != secret.cookie {
                secret.cookie = usedCookie
                try saveRotatedSecret(secret, for: identityId)
            }
            resp = fetchedResp

        case .divingFishImportToken:
            let token = secret.importToken
            guard !token.isEmpty else {
                throw MaimaiAPIError.unauthorized("未找到保存的水鱼导入密钥，请解绑后重新绑定")
            }
            resp = try await retryScoreRead { try await MaimaiAPI.fetchPlayerRecords(importToken: token) }

        default:
            throw MaimaiAPIError.unauthorized("水鱼认证方式不受支持")
        }

        if !df.accountKey.hasPrefix("df_token_"), let username = resp.username, !username.isEmpty, username != df.accountKey {
            throw AccountCredentialStore.StorageError.accountMismatch
        }
        return resp
    }

    // MARK: - Decoration Merge Helpers

    private nonisolated func positiveDecorationId(_ value: Int?) -> Int? {
        value.flatMap { $0 > 0 ? $0 : nil }
    }

    private nonisolated func cleanedDecorationText(_ value: String?) -> String? {
        guard let value else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// Whether two LXNS bindings demonstrably belong to the same LXNS account
    /// (same non-empty account key, or same known friend code). Decoration is
    /// only carried over from a previous binding when this holds, so rebinding
    /// a different account never inherits the previous account's decoration.
    private nonisolated func isSameLXNSAccount(_ binding: LXNSBinding, as previous: LXNSBinding?) -> Bool {
        guard let previous else { return false }
        if !binding.accountKey.isEmpty, binding.accountKey == previous.accountKey {
            return true
        }
        if let friendCode = binding.friendCode,
           let previousFriendCode = previous.friendCode,
           friendCode > 0,
           previousFriendCode > 0,
           friendCode == previousFriendCode {
            return true
        }
        return false
    }

    /// Fills fields missing on a freshly built LXNS binding from the same
    /// account's previous binding (`previous`). The trophy trio is filled as a
    /// group matched on trophy id: name/color are only carried over when the
    /// previous trophy id is the resolved trophy id.
    private nonisolated func fillMissingLXNSDecoration(from previous: LXNSBinding?, to binding: inout LXNSBinding) {
        guard let previous else { return }
        if positiveDecorationId(binding.iconId) == nil {
            binding.iconId = positiveDecorationId(previous.iconId)
        }
        if positiveDecorationId(binding.nameplateId) == nil {
            binding.nameplateId = positiveDecorationId(previous.nameplateId)
        }
        if positiveDecorationId(binding.frameId) == nil {
            binding.frameId = positiveDecorationId(previous.frameId)
        }
        if let trophyId = positiveDecorationId(binding.trophyId) {
            if positiveDecorationId(previous.trophyId) == trophyId {
                if cleanedDecorationText(binding.trophyName) == nil {
                    binding.trophyName = cleanedDecorationText(previous.trophyName)
                }
                if cleanedDecorationText(binding.trophyColor) == nil {
                    binding.trophyColor = cleanedDecorationText(previous.trophyColor)
                }
            }
        } else if let previousTrophyId = positiveDecorationId(previous.trophyId) {
            binding.trophyId = previousTrophyId
            binding.trophyName = cleanedDecorationText(previous.trophyName)
            binding.trophyColor = cleanedDecorationText(previous.trophyColor)
        }
        if binding.courseRank == nil {
            binding.courseRank = previous.courseRank
        }
        if binding.classRank == nil {
            binding.classRank = previous.classRank
        }
        if binding.star == nil {
            binding.star = previous.star
        }
    }

    /// Applies a freshly fetched LXNS decoration onto an existing binding.
    /// Absent fields retain the binding's current values (e.g. a player payload
    /// without a nameplate must not erase a previously known one). A new
    /// trophy id replaces the trio as a group: name/color come from the new
    /// trophy, or are retained only when the id is unchanged.
    private nonisolated func applyLXNSDecoration(_ decoration: PlayerDecoration, to binding: inout LXNSBinding) {
        binding.applyLXNSDecoration(decoration)
    }

    /// Applies a CN-direct profile onto an existing binding (see
    /// `SelfHostedBinding.applyCNProfile`): positive ids overwrite, absent
    /// fields retain stored values, a changed trophy id clears trophy
    /// name/color as a group.
    private nonisolated func applyCNProfileDecoration(
        to binding: inout SelfHostedBinding,
        profile: SyncBackendProfileDTO
    ) {
        binding.applyCNProfile(
            iconId: profile.iconId,
            nameplateId: profile.nameplateId,
            trophyId: profile.trophyId,
            frameId: profile.frameId,
            partnerId: profile.partnerId,
            courseRank: profile.courseRank,
            classRank: profile.classRank,
            highestRating: profile.highestRating,
            playCount: profile.playCount,
            totalAwake: profile.totalAwake,
            lastDataVersion: profile.lastDataVersion,
            lastPlayDate: profile.lastPlayDate
        )
    }

    /// Backfills trophy name/color (typically just fetched into
    /// `TrophyMetadataCache` during a B50 render) onto the bindings of one
    /// archive whose trophy id still matches. No-op when the archive or its
    /// trophy id has moved on, so stale metadata can never be reattached to
    /// a different trophy.
    func backfillTrophyMetadata(identityId: String, trophyId: Int, name: String, color: String) {
        guard trophyId > 0,
              cleanedDecorationText(name) != nil else { return }
        let lower = identityId.lowercased()
        var list = identities
        guard let idx = list.firstIndex(where: { $0.id == lower }) else { return }
        if list[idx].applyTrophyMetadata(trophyId: trophyId, name: name, color: color) {
            try? persist(list)
        }
    }

    private func confirmLXNSPlayer(_ friendCode: Int64?, for identityId: String, forUpload: Bool) throws {
        _ = try ticket(for: identityId)
        guard let current = identities.first(where: { $0.id == identityId }) else { throw CancellationError() }
        let confirmed = try current.confirmingLXNSPlayer(friendCode, forUpload: forUpload)
        if confirmed != current {
            try updateSyncedIdentity(identityId) { $0 = confirmed }
        }
    }

    private func fetchLXNSRecordsRaw(
        for identityId: String, forUpload: Bool = false
    ) async throws -> (playerName: String?, decoration: PlayerDecoration, records: [ProberRecord], sample: SourceSample) {
        guard let identity = identities.first(where: { $0.id == identityId }),
              let lxns = identity.lxns else {
            throw MaimaiAPIError.unauthorized("当前档案未绑定落雪咖啡屋")
        }
        let secret = try channelSecret(LXNSSecret.self, for: identityId)

        let player: LXNSPlayer?
        let lxScores: [LXNSScore]

        switch lxns.authMethod {
        case .lxnsOAuth:
            let initialToken = try await validLXNSAccessToken(for: identityId, forceRefresh: false)
            do {
                (player, lxScores) = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayerAndScores(bearerToken: initialToken) }
            } catch MaimaiAPIError.unauthorized {
                let refreshedToken = try await validLXNSAccessToken(
                    for: identityId,
                    forceRefresh: true,
                    failedAccessToken: initialToken
                )
                (player, lxScores) = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayerAndScores(bearerToken: refreshedToken) }
            }

        case .lxnsPersonalToken:
            let token = secret.personalToken
            guard !token.isEmpty else {
                throw MaimaiAPIError.unauthorized("未找到保存的落雪个人密钥，请解绑后重新绑定")
            }
            (player, lxScores) = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayerAndScores(personalToken: token) }

        default:
            throw MaimaiAPIError.unauthorized("落雪认证方式不受支持")
        }

        try confirmLXNSPlayer(player?.friendCode, for: identityId, forUpload: forUpload)
        let lookup = scoreImportSongLookup()
        let converted = await Task.detached(priority: .userInitiated) {
            LXNSCatalogConverter.convertScores(lxScores, songsById: lookup)
        }.value
        let decoration = player?.decoration ?? PlayerDecoration()
        let sample = await Task.detached(priority: .utility) { SourceSample.lxns(player, lxScores) }.value
        return (player?.name, decoration, converted, sample)
    }

    private func performPullDivingFish(for identityId: String, mergeExisting: Bool, makeActive: Bool) async throws {
        let fetched = try await fetchDivingFishRecordsRaw(for: identityId)

        let existing = mergeExisting ? try await loadRecordsSnapshot(for: identityId) : []
        let finalRecords = existing.isEmpty ? ScoreSyncEngine.applyFullSync(incoming: fetched.records)
            : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: fetched.records)
        try await installFetchedRecords(finalRecords, for: identityId, syncMode: .divingFish, makeActive: makeActive,
            observations: observations(identityId) { [.divingFish(fetched)] }) { identity in
            if let uname = fetched.username, !uname.isEmpty {
                identity.divingFish?.username = uname
            }
            if let nick = fetched.nickname, !nick.isEmpty {
                identity.divingFish?.nickname = nick
            }
            if mergeExisting { identity.hasMixedScoreSources = true }
        }
        await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: identityId)
        SyncDiagnostics.shared.record(operation: "pull_df", channel: "divingFish", message: "同步水鱼成绩完成（共 \(finalRecords.count) 条）")
    }

    private func performPullLXNS(for identityId: String, mergeExisting: Bool, makeActive: Bool) async throws {
        let fetched = try await fetchLXNSRecordsRaw(for: identityId)

        let existing = mergeExisting ? try await loadRecordsSnapshot(for: identityId) : []
        let finalRecords = existing.isEmpty ? ScoreSyncEngine.applyFullSync(incoming: fetched.records)
            : ScoreSyncEngine.mergeQuickSync(existing: existing, incoming: fetched.records)
        try await installFetchedRecords(finalRecords, for: identityId, syncMode: .lxns, makeActive: makeActive,
            observations: observations(identityId) { [fetched.sample] }) { identity in
            if let name = fetched.playerName, !name.isEmpty {
                identity.lxns?.displayName = name
            }
            if var lxnsBinding = identity.lxns {
                applyLXNSDecoration(fetched.decoration, to: &lxnsBinding)
                identity.lxns = lxnsBinding
            }
            if mergeExisting { identity.hasMixedScoreSources = true }
        }
        await refreshCNCatalogIfUnknownSongsFound(in: finalRecords, for: identityId)
        SyncDiagnostics.shared.record(operation: "pull_lxns", channel: "lxns", message: "同步落雪成绩完成（共 \(finalRecords.count) 条）")
    }

    private func performWriteback(for identityId: String, localRecords: [ProberRecord]) async throws -> WritebackSummary {
        guard let identity = identities.first(where: { $0.id == identityId }) else {
            return WritebackSummary(results: [])
        }
        let cnCatalog = pureCNSongsLookup()
        guard !cnCatalog.isEmpty else {
            throw MaimaiAPIError.httpError(-1, "国服曲库尚未加载完成，请稍后再试")
        }
        let titleLookup = scoreImportSongLookup()
        var results: [WritebackChannelStatus] = []

        for channel in identity.uploadTargets {
            switch channel {
            case .divingFish:
                guard let df = identity.divingFish else { continue }
                let start = startDiagnostic("writeback", "开始上传水鱼成绩", channel: "divingFish")
                do {
                    let outcome = try await writebackToDivingFish(
                        identityId: identityId,
                        binding: df,
                        localRecords: localRecords,
                        songsById: titleLookup,
                        cnSongsById: cnCatalog
                    )
                    results.append(WritebackChannelStatus(
                        channel: .divingFish,
                        uploadedCount: outcome.uploadedCount,
                        skippedCount: outcome.skippedCount,
                        errorMessage: nil
                    ))
                    SyncDiagnostics.shared.record(
                        operation: "writeback",
                        channel: "divingFish",
                        message: outcome.uploadedCount == 0 ? "水鱼无需更新" : "水鱼上传成功",
                        uploadedCount: outcome.uploadedCount,
                        skippedCount: outcome.skippedCount,
                        durationMs: SyncDiagnostics.elapsedMs(since: start)
                    )
                } catch {
                    recordDiagnosticFailure(operation: "writeback", channel: "divingFish", error: error, since: start, message: "上传水鱼成绩失败")
                    if error is CancellationError { throw error }
                    results.append(WritebackChannelStatus(
                        channel: .divingFish,
                        uploadedCount: 0,
                        skippedCount: 0,
                        errorMessage: error.localizedDescription
                    ))
                }

            case .lxns:
                guard let lxns = identity.lxns else { continue }
                let start = startDiagnostic("writeback", "开始上传落雪成绩", channel: "lxns")
                do {
                    let outcome = try await writebackToLXNS(
                        identityId: identityId,
                        binding: lxns,
                        localRecords: localRecords,
                        cnSongsById: cnCatalog
                    )
                    results.append(WritebackChannelStatus(
                        channel: .lxns,
                        uploadedCount: outcome.uploadedCount,
                        skippedCount: outcome.skippedCount,
                        errorMessage: nil
                    ))
                    SyncDiagnostics.shared.record(
                        operation: "writeback",
                        channel: "lxns",
                        message: outcome.uploadedCount == 0 ? "落雪无需更新" : "落雪上传成功",
                        uploadedCount: outcome.uploadedCount,
                        skippedCount: outcome.skippedCount,
                        durationMs: SyncDiagnostics.elapsedMs(since: start)
                    )
                } catch {
                    recordDiagnosticFailure(operation: "writeback", channel: "lxns", error: error, since: start, message: "上传落雪成绩失败")
                    if error is CancellationError { throw error }
                    results.append(WritebackChannelStatus(
                        channel: .lxns,
                        uploadedCount: 0,
                        skippedCount: 0,
                        errorMessage: error.localizedDescription
                    ))
                }

            case .selfHosted:
                continue
            }
        }

        return WritebackSummary(results: results)
    }

    private func writebackToDivingFish(
        identityId: String,
        binding: DivingFishBinding,
        localRecords: [ProberRecord],
        songsById: [Int: SongData],
        cnSongsById: [Int: SongData]
    ) async throws -> (uploadedCount: Int, skippedCount: Int, sampleSkippedIds: [Int]) {
        let cloudRecords = try await fetchDivingFishRecordsRaw(for: identityId).records
        var secret = try channelSecret(DivingFishSecret.self, for: identityId)
        let username = binding.username.isEmpty ? secret.username : binding.username
        let password = secret.password
        let needsTitleMap = ScoreSyncEngine.needsDivingFishTitleMap(
            localRecords: localRecords,
            cloudRecords: cloudRecords,
            cnSongsById: cnSongsById
        )
        if needsTitleMap && divingFishMusicTitles.isEmpty {
            let fetchedTitles: [Int: String]
            do {
                fetchedTitles = try await MaimaiAPI.fetchDivingFishMusicTitles()
            } catch {
                throw MaimaiAPIError.httpError(-1, "获取水鱼曲名列表失败，已取消本次上传以避免误匹配曲目")
            }
            guard !fetchedTitles.isEmpty else {
                throw MaimaiAPIError.httpError(-1, "获取水鱼曲名列表失败，已取消本次上传以避免误匹配曲目")
            }
            divingFishMusicTitles = fetchedTitles
        }

        let result = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords: localRecords,
            cloudRecords: cloudRecords,
            songsById: songsById,
            cnSongsById: cnSongsById,
            musicTitlesById: divingFishMusicTitles
        )
        let uploads = result.uploads
        guard !uploads.isEmpty else {
            return (0, result.skippedDeletedCount, result.sampleSkippedSongIds)
        }

        switch binding.authMethod {
        case .divingFishPassword:
            let finalCookie = try await { () async throws -> String in
                do {
                    _ = try ticket(for: identityId)
                    try await MaimaiAPI.uploadDivingFishRecords(uploads, cookie: secret.cookie)
                    return secret.cookie
                } catch where MaimaiAPI.shouldRetryUploadLogin(after: error) {
                    guard !username.isEmpty, !password.isEmpty else { throw error }
                    let freshCookie = try await MaimaiAPI.login(username: username, password: password)
                    _ = try ticket(for: identityId)
                    try await MaimaiAPI.uploadDivingFishRecords(uploads, cookie: freshCookie)
                    return freshCookie
                }
            }()
            if finalCookie != secret.cookie {
                secret.cookie = finalCookie
                try saveRotatedSecret(secret, for: identityId)
            }

        case .divingFishImportToken:
            _ = try ticket(for: identityId)
            try await MaimaiAPI.uploadDivingFishRecords(uploads, importToken: secret.importToken)

        default:
            break
        }
        return (uploads.count, result.skippedDeletedCount, result.sampleSkippedSongIds)
    }

    private func requireLXNSWrite(_ id: String) throws -> LXNSSecret {
        let secret = try channelSecret(LXNSSecret.self, for: id)
        guard identities.first(where: { $0.id == id })?.lxns?.hasWriteScope == true,
              secret.allowsWrite(fallback: true) else {
            throw MaimaiAPIError.unauthorized("落雪授权缺少写入权限，请重新授权")
        }
        return secret
    }

    private func writebackToLXNS(
        identityId: String,
        binding: LXNSBinding,
        localRecords: [ProberRecord],
        cnSongsById: [Int: SongData]
    ) async throws -> (uploadedCount: Int, skippedCount: Int, sampleSkippedIds: [Int]) {
        let cloudRecords = try await fetchLXNSRecordsRaw(for: identityId, forUpload: true).records
        let result = ScoreSyncEngine.buildLXNSWriteback(
            localRecords: localRecords,
            cloudRecords: cloudRecords,
            cnSongsById: cnSongsById
        )
        let uploads = result.uploads
        guard !uploads.isEmpty else {
            return (0, result.skippedDeletedCount, result.sampleSkippedSongIds)
        }

        do {
            switch binding.authMethod {
            case .lxnsOAuth:
                // The preceding read has already refreshed and verified this credential.
                let bearer = try requireLXNSWrite(identityId).accessToken
                do {
                    try await MaimaiAPI.uploadLXNSScores(uploads, bearerToken: bearer)
                } catch MaimaiAPIError.unauthorized {
                    let refreshed = try await validLXNSAccessToken(
                        for: identityId,
                        forceRefresh: true,
                        failedAccessToken: bearer
                    )
                    _ = try requireLXNSWrite(identityId)
                    let player = try await retryScoreRead { try await MaimaiAPI.fetchLXNSPlayer(bearerToken: refreshed) }
                    try confirmLXNSPlayer(player.friendCode, for: identityId, forUpload: true)
                    try await MaimaiAPI.uploadLXNSScores(uploads, bearerToken: refreshed)
                }

            case .lxnsPersonalToken:
                let secret = try channelSecret(LXNSSecret.self, for: identityId)
                try await MaimaiAPI.uploadLXNSScores(uploads, personalToken: secret.personalToken)

            default:
                break
            }
        } catch let error as MaimaiAPIError {
            if case .httpError(let status, _) = error, status == 403 {
                try updateSyncedIdentity(identityId) { $0.lxns?.hasWriteScope = false }
            }
            throw error
        }
        return (uploads.count, result.skippedDeletedCount, result.sampleSkippedSongIds)
    }

    /// Serializes LXNS refresh-token exchange per identity and persists rotated `refresh_token` immediately.
    private func validLXNSAccessToken(
        for identityId: String,
        forceRefresh: Bool,
        failedAccessToken: String? = nil
    ) async throws -> String {
        let lower = identityId.lowercased()
        if let existingTask = inFlightTokenRefreshTasks[lower] {
            return try await existingTask.value
        }

        let currentSecret = try channelSecret(LXNSSecret.self, for: lower)
        let alreadyRotatedSinceFailure = failedAccessToken != nil
            && !currentSecret.accessToken.isEmpty
            && currentSecret.accessToken != failedAccessToken
        if (!forceRefresh || alreadyRotatedSinceFailure),
           !currentSecret.accessToken.isEmpty,
           let expiresSec = currentSecret.accessTokenExpiresAtEpochSec,
           Date().timeIntervalSince1970 < Double(expiresSec) - SyncPolicy.oauthExpiryBufferSeconds {
            return currentSecret.accessToken
        }

        guard !currentSecret.refreshToken.isEmpty else {
            throw MaimaiAPIError.unauthorized("落雪授权已过期，请解绑后重新绑定")
        }

        let refreshTokenToUse = currentSecret.refreshToken
        let task = Task<String, Error> { @MainActor in
            defer { inFlightTokenRefreshTasks[lower] = nil }
            let refreshed = try await MaimaiAPI.refreshLXNSToken(refreshToken: refreshTokenToUse)
            _ = try ticket(for: lower)
            var updated = currentSecret
            updated.accessToken = refreshed.accessToken
            if let newRefresh = refreshed.refreshToken, !newRefresh.isEmpty {
                updated.refreshToken = newRefresh
            }
            updated.accessTokenExpiresAtEpochSec = Int64((Date().timeIntervalSince1970 + Double(refreshed.expiresIn)).rounded())
            if let newScope = refreshed.scope { updated.grantedScopes = newScope }
            try saveRotatedSecret(updated, for: lower)
            if refreshed.scope != nil {
                try updateSyncedIdentity(lower) { $0.lxns?.hasWriteScope = updated.allowsWrite(fallback: false) }
            }
            return refreshed.accessToken
        }
        inFlightTokenRefreshTasks[lower] = task
        return try await task.value
    }

    private func pureCNSongsLookup() -> [Int: SongData] {
        cnSongsById
    }

    // The profile being inspected can differ from the active one. Never use
    // the current player's in-memory scores or the selected overseas catalog.
    var archiveSongs: [Int: SongData] { cnSongsById }

    private func readArchive<Value: Sendable>(
        _ identityId: String, read: @escaping @Sendable (RecordRepository, PlayerIdentity) throws -> Value
    ) async throws -> Value {
        let id = identityId.lowercased()
        guard !credentialStoreLoadFailed, let identity = identities.first(where: { $0.id == id }) else {
            throw RecordRepository.Failure.unreadable
        }
        let permit = coordinator.generations.capture(id)
        let revision = archiveRevisions[id]
        let repository = recordRepository
        let request = Task.detached(priority: .userInitiated) {
            try Task.checkCancellation()
            try permit.check(id)
            return try read(repository, identity)
        }
        let result = try await withTaskCancellationHandler {
            try await request.value
        } onCancel: {
            request.cancel()
        }
        try Task.checkCancellation()
        try permit.check(id)
        guard !credentialStoreLoadFailed, identities.contains(identity), archiveRevisions[id] == revision else {
            throw CancellationError()
        }
        return result
    }

    func playerArchive(for id: String) async throws -> PlayerArchiveSnapshot {
        try await readArchive(id) { try $0.loadPlayerArchive($1) }
    }

    func archiveReview(for id: String, seq: Int64) async throws -> ArchiveReview {
        try await readArchive(id) { try $0.loadArchiveReview($1, seq: seq) }
    }

    func archivePlays(for id: String, through seq: Int64) async throws -> ArchivePlayTable? {
        try await readArchive(id) { try $0.loadArchivePlays($1, through: seq) }
    }

    func archiveChart(for id: String, songId: Int, levelIndex: Int, through seq: Int64?, type: String?) async throws -> ArchiveChartHistory {
        try await readArchive(id) { try $0.loadArchiveChart($1, songId: songId, levelIndex: levelIndex, through: seq, type: type) }
    }

    private func scoreImportSongLookup() -> [Int: SongData] {
        var map = songsById
        if !cnSongsById.isEmpty {
            map.merge(cnSongsById) { _, cn in cn }
        }
        return map
    }

    private func loadRecordsSnapshot(for identityId: String) async throws -> [ProberRecord] {
        let lower = identityId.lowercased()
        let current = try ticket(for: lower)
        let repository = recordRepository
        guard let player = identities.first(where: { $0.id == lower }) else { throw CancellationError() }
        let disk = try await Task.detached(priority: .utility) { try repository.load(player) }.value
        try current.check(lower)
        if disk.isEmpty, recordsOwnerIdentityId == lower, !records.isEmpty { throw RecordRepository.Failure.unreadable }
        return disk
    }

    private func installFetchedRecords(
        _ fetched: [ProberRecord],
        for identityId: String,
        syncMode: SyncMode,
        makeActive: Bool,
        syncedAt: Int64 = Int64((Date().timeIntervalSince1970 * 1000).rounded()),
        observations: [ArchiveObservation],
        update: (inout PlayerIdentity) -> Void = { _ in }
    ) async throws {
        let lower = identityId.lowercased()
        let current = try ticket(for: lower)
        let repository = recordRepository
        guard let player = identities.first(where: { $0.id == lower }) else { throw CancellationError() }
        let hasMemoryRecords = recordsOwnerIdentityId == lower && !records.isEmpty
        let catalog = cnSongsById
        let committed = try await Task.detached(priority: .userInitiated) {
            try repository.save(fetched, for: player, ticket: current, mode: syncMode, time: syncedAt,
                                observations: observations, songs: catalog, hasMemoryRecords: hasMemoryRecords)
        }.value
        var published = false
        defer {
            // A durable batch may outlive its ticket. Re-read it as cache, without a confirmation.
            if !published && activeIdentityId == lower {
                ratingSync.markUnpublished()
                restoreCachedRecords()
            }
            didUpdateArchive(lower)
            if published && catalog.isEmpty && !cnSongsById.isEmpty { prepareArchives(songs: cnSongsById) }
        }
        try updateSyncedIdentity(lower) { identity in
            update(&identity)
            identity.lastSyncMode = syncMode
            identity.lastSyncedAtEpochMs = syncedAt
            if syncMode == .full {
                identity.lastFullSyncAtEpochMs = syncedAt
                identity.hasMixedScoreSources = false
            }
        }
        _ = try ticket(for: lower)
        if makeActive && canActivateAfterBinding(lower) {
            isRestoringCachedRecords = false
            suppressNextIdentityRestore = true
            activeIdentityId = lower
        }
        if activeIdentityId == lower {
            recordsEpoch += 1
            isRestoringCachedRecords = false
            ratingSync.commit(activeRatingRequest, owner: lower, region: serverRegion, mode: syncMode)
            setRecordsSnapshot(committed, ownerIdentityId: lower)
        }
        published = true
    }

    private var unknownSongScope: CatalogSync.PendingSongs.Scope? {
        guard let activeIdentityId, recordsOwnerIdentityId == activeIdentityId else { return nil }
        return .init(identityId: activeIdentityId, identityEpoch: identitySelectionEpoch, regionEpoch: regionEpoch)
    }

    private func refreshCNCatalogIfUnknownSongsFound(in syncedRecords: [ProberRecord], for identityId: String) async {
        guard catalogSetup.enabled, !syncedRecords.isEmpty, !isLoadingLocalData, let scope = unknownSongScope,
              scope.identityId == identityId.lowercased(),
              CatalogSyncTarget.unknownSongDue(attempted: lastUnknownSongCatalogRefreshDate, now: Date()) else { return }
        pendingUnknownSongs.enqueue(syncedRecords, scope: scope, known: cnSongsById)
        await drainUnknownSongs()
    }

    private func drainUnknownSongs() async {
        let scope = unknownSongScope
        let unknownSongIDs = pendingUnknownSongs.take(
            scope: scope, records: records, known: cnSongsById, busy: catalogActivity.busy || isFetchingCNSongs
        )
        guard let scope, !unknownSongIDs.isEmpty, !Task.isCancelled else { return }
        let now = Date()
        guard CatalogSyncTarget.unknownSongDue(attempted: lastUnknownSongCatalogRefreshDate, now: now),
              let mode = catalogMode(.songs, now: now, request: .unknownSong) else { return }
        lastUnknownSongCatalogRefreshDate = now
        let start = startDiagnostic("catalog_sync", "开始国服曲库同步（自动，区服：cn）", channel: "lxns")
        isFetchingCNSongs = true
        defer { isFetchingCNSongs = false }
        let result = await performLXNSCatalogSync(CatalogSync(request: .unknownSong), songs: mode, unknownSongIDs: unknownSongIDs)
        if let error = result.error {
            guard !Task.isCancelled, !CatalogPolicy.isCancellation(error) else { return }
            recordDiagnosticFailure(operation: "catalog_sync", channel: "lxns", error: error, since: start, message: "国服曲库同步失败")
        } else {
            finishDiagnostic("catalog_sync", "国服曲库同步完成（曲目=\(result.songs?.count ?? 0)）", since: start, channel: "lxns")
        }
        guard let fetchedSongs = result.songs, !fetchedSongs.isEmpty else { return }

        let cnSnapshot = await storeCNBaseline(fetchedSongs)
        if serverRegion == .cn {
            applySnapshot(cnSnapshot, epoch: regionEpoch)
        } else if let catalog = zetarakuCatalog {
            await applyZetarakuCatalog(catalog, for: serverRegion, epoch: regionEpoch)
        }

        if scope == unknownSongScope {
            let lookup = scoreImportSongLookup()
            let reprojected = records.map { rec -> ProberRecord in
                if let song = lookup[rec.songId] {
                    return rec.projected(onto: song, region: serverRegion)
                }
                return rec
            }
            ratingSync.reproject()
            setRecordsSnapshot(reprojected, ownerIdentityId: scope.identityId)
        }
    }

    @discardableResult
    private func restoreCachedRecords() -> Task<Void, Never>? {
        let targetId = activeIdentityId
        recordsEpoch += 1
        let epoch = recordsEpoch
        let keep = RatingSyncState.canKeepSnapshot(owner: recordsOwnerIdentityId, target: targetId,
                                                   hasRecords: !records.isEmpty, failed: credentialStoreLoadFailed)
        isRestoringCachedRecords = targetId != nil && !keep
        if !keep { setCachedRecords([], ownerIdentityId: nil) }
        guard let targetId else { return nil }
        return Task(priority: .userInitiated) { await restoreArchive(targetId, epoch: epoch) }
    }

    private func restoreArchive(_ id: String, epoch: Int) async {
        guard activeIdentityId == id, recordsEpoch == epoch else { return }
        guard !credentialStoreLoadFailed, let player = identities.first(where: { $0.id == id }) else {
            isRestoringCachedRecords = false
            return
        }
        let repository = recordRepository
        let result = await Task.detached(priority: .userInitiated) { try repository.loadSnapshot(player) }.result
        guard activeIdentityId == id, recordsEpoch == epoch else { return }
        isRestoringCachedRecords = false
        guard !credentialStoreLoadFailed, let current = activeIdentity else { return }
        guard current.archiveLinks == player.archiveLinks else {
            await restoreCachedRecords()?.value
            return
        }
        switch result {
        case .success(let restored):
            if restored.records.isEmpty, recordsOwnerIdentityId == id.lowercased(), !records.isEmpty {
                lastSyncFailure = (id, RecordRepository.Failure.unreadable.localizedDescription)
                return
            }
            let changed = recordsOwnerIdentityId != id.lowercased() || records != restored.records
            ratingSync.restore(mode: restored.mode, recordsChanged: changed)
            if changed { setRecordsSnapshot(restored.records, ownerIdentityId: id) }
        case .failure(let error):
            lastSyncFailure = (id, error.localizedDescription)
        }
    }

    // MARK: - Search, Filter & Favorites

    func isFavorite(_ song: SongData) -> Bool {
        favoriteIds.contains(song.id)
    }

    func toggleFavorite(_ song: SongData) {
        if favoriteIds.contains(song.id) {
            favoriteIds.remove(song.id)
        } else {
            favoriteIds.insert(song.id)
        }
    }

    // MARK: - Recommendation Plan (red / black list)

    func recommendPlanStatus(songId: Int, difficultyIndex: Int) -> RecommendPlanStatus {
        let key = ScoreRecommender.chartPlanKey(songId: songId, difficultyIndex: difficultyIndex)
        if recommendPinnedKeys.contains(key) { return .pinned }
        if recommendExcludedKeys.contains(key) { return .excluded }
        return .none
    }

    /// Sets one chart's plan status strictly exclusively: pinning removes
    /// any exclusion and vice versa; `.none` removes it from both lists.
    func setRecommendPlanStatus(_ status: RecommendPlanStatus, songId: Int, difficultyIndex: Int) {
        let key = ScoreRecommender.chartPlanKey(songId: songId, difficultyIndex: difficultyIndex)
        guard ratingCanSetGoals, let id = activeIdentityId else { return }
        updateModules { $0.updatePlan(id) { $0.set(status, key: key) } }
    }

    func clearRecommendExcluded() {
        guard ratingCanSetGoals, let id = activeIdentityId else { return }
        updateModules { $0.updatePlan(id) { $0.excluded = [] } }
    }

    func addSearchHistory(_ term: String) {
        let trimmed = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        var list = searchHistory.filter { $0 != trimmed }
        list.insert(trimmed, at: 0)
        if list.count > 20 { list = Array(list.prefix(20)) }
        searchHistory = list
    }

    func clearSearchHistory() {
        searchHistory = []
    }

    func songFilterQuery(_ criteria: SongFilterCriteria) -> SongFilter.Query? {
        SongFilter.Query(
            revision: catalogRevision,
            criteria: criteria,
            region: serverRegion,
            favoriteIds: criteria.onlyFavorites ? favoriteIds : []
        ).matchingCatalog(catalogRegion ?? serverRegion)
    }

    // MARK: - Records & Best50 Helpers

    var isLoggedIn: Bool {
        activeIdentity != nil
    }

    func song(forId rawId: String) -> SongData? {
        if let numId = Int(rawId), let active = songsById[numId] {
            return active
        }
        return songs.first { $0.id == rawId }
    }

    /// Finds the SD <-> DX counterpart of the same song (`id ± 10000` or same title+genre in JP/INTL), if present.
    func counterpartSong(for song: SongData) -> SongData? {
        guard !song.isUtage else { return nil }
        if song.numericId > 0 {
            let targetId = song.numericId < 10_000 ? song.numericId + 10_000 : song.numericId - 10_000
            if let candidate = songsById[targetId],
               !candidate.isUtage,
               candidate.isDisabled != true,
               candidate.title == song.title,
               candidate.isDX != song.isDX {
                return candidate
            }
        }
        return songs.first { candidate in
            !candidate.isUtage &&
            candidate.isDisabled != true &&
            candidate.isDX != song.isDX &&
            candidate.title == song.title &&
            candidate.basicInfo.genre == song.basicInfo.genre
        }
    }

    /// Baseline single-song rating a chart must exceed to increase total B50 rating.
    /// Returns `nil` when no score profile is logged in.
    func b50BaselineRating(forSong song: SongData, difficultyIndex: Int) -> Int? {
        guard isLoggedIn, !song.isUtage, song.isDisabled != true else { return nil }
        return ScoreRecommender.bucketBaselineRating(
            for: song,
            difficultyIndex: difficultyIndex,
            best50: best50Summary
        )
    }

    func record(forSongId songId: Int, difficultyIndex: Int) -> ProberRecord? {
        guard songId > 0 else { return nil }
        if let exact = recordsByKey["\(songId)_\(difficultyIndex)"] {
            return exact
        }
        if difficultyIndex == 11 {
            return recordsByKey["\(songId)_10"]
        }
        return nil
    }

    private func rebuildBest50Summary() {
        recommendationRevision &+= 1
        best50Summary = ScoreSyncEngine.best50(records: records, songsById: songsById, region: serverRegion)
    }

    var displayPlayerName: String {
        activeIdentity?.primaryDisplayName ?? "Player"
    }

    var activeB50PlayerName: String {
        activeIdentity?.b50PlayerName ?? "Player"
    }
}

private struct LocalCaches {
    var overseasNeedsRefresh = false
    var songSeed: Data?
    var plateSeed: Data?
    var songs: [SongData]?
    var plates: CNPlateCatalog?
    var zetaraku: ZetarakuCatalog?
    var dxIdMap: DXDataIdMap?
    var stats: ChartStatsResponse?
}

private struct SongSnapshot {
    let songs: [SongData]
    let songsById: [Int: SongData]
    let levelCheckBuckets: [String: [LevelCheckDSBucket]]
}

struct LevelCheckChartItem: Identifiable, Equatable {
    var id: String { "\(song.id)_\(chart.index)" }
    let song: SongData
    let chart: ResolvedChart
}

struct LevelCheckDSBucket: Identifiable, Equatable {
    var id: Int { Int((ds * 10.0).rounded()) }
    let ds: Double
    let items: [LevelCheckChartItem]
}

struct Best50Summary {
    let b35: [ProberRecord]
    let b15: [ProberRecord]
    let b35Rating: Int
    let b15Rating: Int

    var totalRating: Int { b35Rating + b15Rating }

    init(b35: [ProberRecord], b15: [ProberRecord]) {
        self.b35 = b35
        self.b15 = b15
        self.b35Rating = b35.reduce(0) { $0 + $1.computedRating }
        self.b15Rating = b15.reduce(0) { $0 + $1.computedRating }
    }
}

struct DataSyncNotice: Identifiable, Equatable {
    enum Kind: Equatable {
        case songs
        case stats
        case resources
    }

    let id = UUID()
    let kind: Kind
    let message: String
}
