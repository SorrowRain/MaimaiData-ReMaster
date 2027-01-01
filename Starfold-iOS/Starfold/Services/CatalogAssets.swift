import Combine
import Foundation
import os

/// A same-version repair also changes what can be displayed. The signed version
/// returned by CatalogAssets.revision() remains independent of this process-local signal.
@MainActor
final class CatalogAssetChanges: ObservableObject {
    static let shared = CatalogAssetChanges()
    @Published private(set) var revision: Int64 = 0
    @Published private(set) var coverRevision: Int64 = 0
    @Published private(set) var iconRevision: Int64 = 0
    private var pending = Set<String>()
    private var scheduled = false

    func advance(_ kinds: Set<String>) {
        guard !kinds.isEmpty else { return }
        pending.subtract(kinds)
        if kinds.contains("jacket") || kinds.contains("overseas") {
            pending.subtract(["jacket", "overseas"])
            coverRevision &+= 1
        }
        if kinds.contains("icon") { iconRevision &+= 1 }
        revision &+= 1
    }

    // A pack publication supersedes only replacements from its own group.
    func queueReplacement(_ kind: String) {
        pending.insert(kind)
        guard !scheduled else { return }
        scheduled = true
        Task {
            try? await Task.sleep(for: .milliseconds(250))
            scheduled = false
            advance(pending)
        }
    }
}

/// One tap may render many images. Retry failures from *before* that tap,
/// but share one manifest and respect new failures across the entire render.
struct CatalogAssetRetry: Sendable {
    fileprivate let started = ContinuousClock.now
    fileprivate let pin = CatalogReleasePin()
    fileprivate let selection = OSAllocatedUnfairLock<CatalogAssetSelection?>(initialState: nil)
}

/// Freeze local fallbacks before the first read, even when it needs no network.
/// A cold export can add its one signed manifest without adopting later publications.
private struct CatalogAssetSelection: Sendable {
    let local: CatalogAssetState
    let initial: [String: CatalogObject]
    let route: CatalogCoverBinding?
    var release: CatalogRelease?

    // A later manifest can authorize an existing selection, never redefine it.
    func target(_ kind: String) -> CatalogObject? {
        if let route {
            if kind == "jacket" { return route.jacket }
            if kind == "overseas" { return route.overseas }
        }
        return initial[kind] ?? local.current(kind)?.index ?? release?.resources[kind]
    }

    var binding: CatalogCoverBinding? {
        if let route { return route }
        guard let release, let pair = CatalogCoverBinding(release),
              pair.jacket == target("jacket"), pair.overseas == target("overseas") else { return nil }
        return pair
    }

    func candidates(_ kind: String) -> [CatalogObject] {
        let refs = local.candidates(kind)
        guard let ref = target(kind) else { return refs }
        return [ref] + refs.filter { $0 != ref }
    }
}

struct CatalogAssetStatus: Sendable {
    let thumbnailBytes: Int64
    let originalBytes: Int64
    let ready: Int
    let total: Int
    let busy: Bool
}

/// Only small publication records are mutated here. Pack work, including verification,
/// runs off the actor so a visible row can always request its own object.
actor CatalogAssets {
    static let shared = CatalogAssets()

    typealias Release = @Sendable (Bool) async throws -> CatalogRelease
    typealias Fetch = @Sendable (CatalogObject, Bool, Date) async throws -> Data
    typealias ThumbnailWriter = @Sendable (CatalogAssetFiles, CatalogObject, Data) async throws -> Void

    private enum Job: Equatable {
        case prepare, update, repair
    }

    private static let coverKinds = ["jacket", "overseas"]
    private let files: CatalogAssetFiles
    private let originalLimit: Int64
    private let release: Release
    private let now: @Sendable () -> Date
    private let fetch: Fetch
    private let writeThumbnail: ThumbnailWriter
    private let onRangeFailure: @Sendable () async -> Void
    private lazy var state = files.loadState()
    private var latest: CatalogRelease?
    private var indexes = [CatalogObject: CatalogAssetIndex]()
    private var reading = [CatalogObject: Task<CatalogAssetIndex?, Never>]()
    private var loading = [CatalogObject: Task<CatalogAssetIndex, Error>]()
    private enum WriteOutcome: Sendable {
        case uncached(Data)
        case failed
    }
    private var writing = [URL: [UUID: AsyncStream<WriteOutcome>.Continuation]]()
    private var running: (job: Job, task: Task<Void, Error>)?
    private var failures = [String: ContinuousClock.Instant]()
    private var originalEpoch = 0
    private var originalSize: Int64?
    private var readers = 0
    private var needsCleanup = false
    private var verifiedForCleanup = [String: CatalogAssetPin]()

    init(root: URL? = nil, originalLimit: Int64 = 192 * 1_048_576,
         now: @escaping @Sendable () -> Date = { Date() },
         observeVerification: @escaping @Sendable () -> Void = {},
         onRangeFailure: @escaping @Sendable () async -> Void = {},
         writeThumbnail: @escaping ThumbnailWriter = { files, ref, bytes in
             try files.write(bytes, to: files.url(ref))
         },
         release: @escaping Release = { try await CatalogCDN.shared.assetRelease(force: $0) },
         fetch: @escaping Fetch = { try await CatalogCDN.shared.data(for: $0, cache: $1, expires: $2) }) {
        files = CatalogAssetFiles(
            directory: (root ?? URL.applicationSupportDirectory).appending(path: "CatalogAssets-v1"),
            originals: (root ?? URL.cachesDirectory).appending(path: "CatalogOriginals-v1"),
            observeVerification: observeVerification
        )
        self.originalLimit = originalLimit
        self.writeThumbnail = writeThumbnail
        self.onRangeFailure = onRangeFailure
        self.release = release
        self.now = now
        self.fetch = fetch
    }

    func revision() async -> Int64 { state.version }

    // A manual metadata refresh can advance the manifest without opting in to any packs.
    func observe(_ release: CatalogRelease) async {
        guard release.configVersion > (latest?.configVersion ?? 0),
              release.configVersion >= max(state.version, state.singleBinding?.version ?? 0),
              (release.expiresAt ?? .distantFuture) > now() else { return }
        latest = release
    }

    // A signed index can identify local bytes indefinitely. Only a live release
    // authorizes network access. Never let an unverified replacement hide a cached row.
    private func selection(_ retry: CatalogAssetRetry?) -> CatalogAssetSelection? {
        guard let retry else { return nil }
        if let selected = retry.selection.withLock({ $0 }) { return selected }
        let value = latest.flatMap { ($0.expiresAt ?? .distantFuture) > now() ? $0 : nil }
        let current = CatalogAssetSelection(local: state, initial: value?.resources ?? [:],
                                            route: localBinding(state), release: value)
        return retry.selection.withLock { selected in
            if let selected { return selected }
            selected = current
            return current
        }
    }

    private func localBinding(_ snapshot: CatalogAssetState, retry: CatalogAssetRetry? = nil) -> CatalogCoverBinding? {
        if let selected = selection(retry) { return selected.binding }
        if let latest, let route = CatalogCoverBinding(latest), indexes[route.overseas]?.kind == "overseas" {
            return route
        }
        return snapshot.coverBinding()
    }

    private var refreshingRoute = false

    private func refreshRoute() {
        guard !refreshingRoute else { return }
        refreshingRoute = true
        Task(priority: .utility) {
            defer { refreshingRoute = false }
            _ = try? await resolveRoute()
        }
    }

    private func resolveRoute(retry: CatalogAssetRetry? = nil) async throws -> CatalogCoverBinding {
        let value = try await imageRelease(retry)
        guard let binding = CatalogCoverBinding(value),
              retry == nil || binding.sameIndexes(as: selection(retry)?.binding) else { throw URLError(.resourceUnavailable) }
        _ = try await resolve(binding.overseas, kind: "overseas", release: value,
                              recheck: retrying(binding.overseas, in: retry))
        return binding
    }

    func needsOverseasCoverChecked(_ filename: String, jacketID: String, retry: CatalogAssetRetry? = nil,
                                   localOnly: Bool = false) async throws -> Bool {
        try Task.checkCancellation()
        let selected = selection(retry)
        let snapshot = selected?.local ?? state
        if let binding = localBinding(snapshot, retry: retry),
           let index = await localIndex(binding.overseas, kind: "overseas"),
           binding.sameIndexes(as: localBinding(state, retry: retry)) {
            if !localOnly, retry == nil, let latest, let desired = latest.resources["overseas"], desired != binding.overseas { refreshRoute() }
            if !localOnly, retry == nil, let latest, latest.resources["overseas"] == binding.overseas, snapshot.singleBinding != binding {
                try? await rememberRoute(binding.overseas, kind: "overseas", release: latest)
            }
            guard index.shares(filename, with: jacketID, in: binding) else { return true }
            if snapshot.installed["overseas"]?.supplement == true,
               snapshot.current("jacket")?.index != binding.jacket || snapshot.current("overseas")?.index != binding.overseas {
                let item = await installedSharedItem(filename, snapshot: snapshot, binding: binding)
                return item == nil || !binding.sameIndexes(as: localBinding(state, retry: retry))
            }
            return false
        }
        // Old single pins predate pair metadata. They prove only the foreign filename.
        for ref in selected?.candidates("overseas") ?? snapshot.candidates("overseas") {
            guard let item = await localIndex(ref, kind: "overseas")?.items[filename] else { continue }
            let pin = snapshot.installed["overseas"]
            let base = pin?.physical(await localIndex(pin?.base, kind: "overseas"))
            if files.present(item.thumb, damaged: []) || base?.offsets[item.thumb.sha256] != nil ||
                FileManager.default.fileExists(atPath: files.url(item.original, original: true).path) {
                if !localOnly, retry == nil { refreshRoute() }
                return true
            }
        }
        guard !localOnly else { return true }
        do {
            let binding = try await resolveRoute(retry: retry)
            guard binding.sameIndexes(as: localBinding(state, retry: retry)), let index = indexes[binding.overseas] else { return true }
            return !index.shares(filename, with: jacketID, in: binding)
        } catch {
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            return true
        }
    }

    // Only complete installations have pins here. Loose images never opt a user in.
    func hasCoverPacks() -> Bool {
        Self.coverKinds.allSatisfy { state.installed[$0] != nil }
    }

    func prepareCoversChecked() async throws {
        try Task.checkCancellation()
        do {
            try await run(.prepare)
        } catch {
            try Task.checkCancellation()
            let fields = SyncDiagnostics.failureFields(error)
            guard fields.code != "cancelled" else { throw error }
            SyncDiagnostics.shared.record(operation: "catalog_assets", statusCode: fields.status,
                                          errorCode: fields.code, message: "曲绘包未全部更新，保留可用资源")
            throw error
        }
        try Task.checkCancellation()
    }

    func updateCovers() async throws { try await run(.update) }
    func repair() async throws { try await run(.repair) }

    func clearOriginals() async {
        originalEpoch &+= 1
        try? FileManager.default.removeItem(at: files.originals)
        originalSize = nil
    }

    private func run(_ job: Job) async throws {
        while let current = running {
            if current.job == job { return try await current.task.value }
            _ = await current.task.result
            try Task.checkCancellation()
        }
        let task = Task<Void, Error>(priority: .utility) {
            defer {
                running = nil
                if readers == 0, needsCleanup {
                    Task { if running == nil { await cleanup() } }
                }
            }
            try await refresh(job)
        }
        running = (job, task)
        try await task.value
    }

    private func manifest(force: Bool) async throws -> CatalogRelease {
        let value = try await release(force)
        try Task.checkCancellation()
        try checkCurrent(value)
        latest = value
        return value
    }

    private func imageRelease(_ retry: CatalogAssetRetry?) async throws -> CatalogRelease {
        try Task.checkCancellation()
        if let value = selection(retry)?.release {
            try checkCurrent(value)
            return value
        }
        let current = latest.flatMap { ($0.expiresAt ?? .distantFuture) > now() ? $0 : nil }
        guard let retry else {
            if let current { return current }
            return try await manifest(force: false)
        }
        let value = try await retry.pin.resolve { [release] in
            if let current { return current }
            return try await release(true)
        }
        try Task.checkCancellation()
        try checkCurrent(value)
        retry.selection.withLock { $0?.release = value }
        latest = value
        return value
    }

    private func checkCurrent(_ value: CatalogRelease) throws {
        guard value.configVersion >= max(state.version, latest?.configVersion ?? 0, state.singleBinding?.version ?? 0),
              latest?.configVersion != value.configVersion || latest?.resources == value.resources,
              (value.expiresAt ?? .distantFuture) > now() else { throw URLError(.resourceUnavailable) }
    }

    // The CDN stops sharing as soon as the response arrives. Serialize through
    // the atomic write, then let the next caller recheck the content-addressed file.
    @discardableResult
    private func beginWrite(_ file: URL, acceptUncached: Bool = false) async throws -> Data? {
        while writing[file] != nil {
            let id = UUID()
            let (stream, waiter) = AsyncStream<WriteOutcome>.makeStream()
            writing[file]?[id] = waiter
            var iterator = stream.makeAsyncIterator()
            let outcome = await iterator.next() // Cancellation only releases this waiter.
            writing[file]?[id] = nil
            try Task.checkCancellation()
            if acceptUncached, let outcome {
                switch outcome {
                case .uncached(let bytes): return bytes
                case .failed: throw URLError(.resourceUnavailable)
                }
            }
        }
        try Task.checkCancellation()
        writing[file] = [:]
        return nil
    }

    private func endWrite(_ file: URL, outcome: WriteOutcome? = nil) {
        guard let waiters = writing.removeValue(forKey: file) else { return }
        for waiter in waiters.values {
            if let outcome { waiter.yield(outcome) }
            waiter.finish()
        }
    }

    private func refresh(_ job: Job) async throws {
        let auto = job == .prepare
        let kinds = Self.coverKinds.filter { job != .repair || state.installed[$0] != nil }
        guard !kinds.isEmpty || !state.singles.isEmpty else {
            try await verifyLegacyPacks()
            await cleanup()
            return
        }
        let value = try await manifest(force: !auto)

        // A previous supplement depends on its exact jacket. Keep that pair live
        // until both replacements (including any sparse overlays) are ready.
        let paired = state.installed["overseas"]?.supplement == true
        if paired {
            if auto, await currentPair(value) { return }
            needsCleanup = true // A failed pair can leave staged ZIPs and loose overlays.
        }
        for (kind, pin) in state.installed where !Self.coverKinds.contains(kind) {
            for ref in Set([pin.index, pin.base].compactMap({ $0 })) where !files.present(ref, damaged: []) {
                _ = files.legacyFiles(ref)
            }
        }
        let standalone = job == .repair && !paired && kinds == ["overseas"] ? state.installed["overseas"] : nil
        var staged = [Installation]()
        var failure: Error?
        for kind in kinds {
            do {
                if paired && failure != nil { break }
                guard let ref = value.resources[kind] else { throw URLError(.resourceUnavailable) }
                if let pack = try await install(kind, ref: standalone?.index ?? ref, release: value, auto: auto,
                                                jacketReady: failure == nil && kinds.contains("jacket"),
                                                standaloneVersion: standalone?.version) {
                    staged.append(pack)
                }
                if !paired || kind == "overseas" {
                    try await publish(staged, release: value)
                    staged.removeAll()
                }
            } catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                staged.removeAll()
                failure = failure ?? error // Legacy full packs can still install independently.
            }
        }
        if job == .repair {
            do { try await verifyLegacyPacks(in: value) }
            catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                failure = failure ?? error
            }
            do { try await repairSingles(in: value) }
            catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                failure = failure ?? error
            }
        }
        await cleanup()
        if let failure { throw failure }
    }

    private func currentPair(_ release: CatalogRelease) async -> Bool {
        let snapshot = state
        guard let jacket = snapshot.installed["jacket"], let overseas = snapshot.installed["overseas"],
              jacket.version == release.configVersion, overseas.version == release.configVersion,
              jacket.index == release.resources["jacket"], overseas.index == release.resources["overseas"],
              jacket.supplement != true, jacket.baseSupplement != true,
              overseas.bindingExpiresAt == release.expiresAt,
              let domestic = await localIndex(jacket.index, kind: "jacket", recheck: true),
              let foreign = await localIndex(overseas.index, kind: "overseas", recheck: true),
              let extra = foreign.supplement, extra.matches(jacket.index, jacket: domestic) else { return false }
        let domesticBase = jacket.base == jacket.index ? domestic : await localIndex(jacket.base, kind: "jacket", recheck: true)
        let foreignBase = overseas.base == overseas.index ? foreign : await localIndex(overseas.base, kind: "overseas", recheck: true)
        guard let domesticBase, let physical = overseas.physical(foreignBase) else { return false }
        let available = await Task.detached(priority: .utility) { [files] in
            files.available(domestic, base: domesticBase, damaged: snapshot.damagedPacks)
                && files.available(extra.subset, base: physical, damaged: snapshot.damagedPacks)
        }.value
        return available && state == snapshot
    }

    // Only explicit repair can restore a missing installed index. Never advance
    // collectible pins to the current release or redownload a collectible ZIP.
    private func verifyLegacyPacks(in release: CatalogRelease? = nil) async throws {
        var authority = release
        func pinnedIndex(_ ref: CatalogObject, kind: String) async throws -> CatalogAssetIndex {
            if let index = await localIndex(ref, kind: kind, recheck: true) { return index }
            if authority == nil { authority = try await manifest(force: true) }
            guard let authority else { throw URLError(.resourceUnavailable) }
            let index = try await resolve(ref, kind: kind, release: authority, recheck: true)
            needsCleanup = true
            await CatalogAssetChanges.shared.advance([kind])
            return index
        }
        func verify(_ pin: CatalogAssetPin, kind: String) async throws {
            guard let ref = pin.base else { throw URLError(.cannotDecodeContentData) }
            let index = try await pinnedIndex(pin.index, kind: kind)
            let base = ref == pin.index ? index : try await pinnedIndex(ref, kind: kind)
            let valid = await Task.detached(priority: .utility) { [files] in
                files.verifiedPack(base)
            }.value
            if !valid {
                markDamaged(base.pack)
                throw URLError(.cannotDecodeContentData)
            }
            if pin.base != pin.index {
                let complete = await Task.detached(priority: .utility) { [files] in
                    files.patchThumbnails(index, base: base).allSatisfy { files.looseImage($0, original: false) != nil }
                }.value
                guard complete else { throw URLError(.cannotDecodeContentData) }
            }
        }
        var failure: Error?
        for (kind, pin) in state.installed where !Self.coverKinds.contains(kind) {
            do { try await verify(pin, kind: kind) }
            catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                failure = failure ?? error
            }
        }
        if let failure { throw failure }
    }

    private func repairSingles(in release: CatalogRelease) async throws {
        let epoch = originalEpoch
        var partial = [CatalogAssetIndex]()
        var failure: Error?
        var repairedKinds = Set<String>()
        var repairedImages = Set<CatalogObject>()
        // Recheck the exact indexes still pinned after pack repair. Never install a
        // new group or fetch IDs that were only listed in the index.
        for (kind, pin) in state.singles {
            guard release.resources[kind] != nil else {
                failure = failure ?? URLError(.resourceUnavailable)
                continue
            }
            for ref in [pin.index, pin.previous].compactMap({ $0 }) {
                do {
                    if let index = await localIndex(ref, kind: kind, recheck: true) {
                        partial.append(index)
                    } else {
                        // A missing collectible index may only be fetched on demand.
                        guard Self.coverKinds.contains(kind) else { throw URLError(.resourceUnavailable) }
                        partial.append(try await resolve(ref, kind: kind, release: release, recheck: true))
                        repairedKinds.insert(kind)
                    }
                } catch {
                    if CatalogPolicy.isCancellation(error) { throw error }
                    failure = failure ?? error
                }
            }
        }
        // Sparse installs may still use an old ZIP. Only the current index owns originals.
        var installed = [CatalogAssetIndex]()
        for (kind, pin) in state.installed where release.resources[kind] == pin.index || verifiedForCleanup[kind] == pin {
            if let index = await localIndex(pin.index, kind: kind) {
                // Shared overseas thumbnails may have been fetched individually.
                if pin.supplement == true { partial.append(index) }
                else { installed.append(index) }
            }
        }
        var covered = [String: CatalogAssetIndex]()
        for (kind, pin) in verifiedForCleanup where state.installed[kind] == pin {
            if let base = pin.physical(pin.base.flatMap({ indexes[$0] })),
               !state.damagedPacks.contains(base.pack.sha256) { covered[kind] = base }
        }
        let damaged = await Task.detached(priority: .utility) { [files, partial, installed, covered] in
            files.damagedSingles(in: partial, installed: installed, covered: covered)
        }.value
        for (ref, original) in damaged {
            do {
                let file = files.url(ref, original: original)
                try await beginWrite(file)
                defer { endWrite(file) }
                if original && epoch != originalEpoch { continue }
                let stillDamaged = await Task.detached(priority: .utility) { [files] in
                    FileManager.default.fileExists(atPath: file.path) && files.looseImage(ref, original: original) == nil
                }.value
                guard stillDamaged else { continue }
                if original && ref.bytes > originalLimit { throw URLError(.dataLengthExceedsMaximum) }
                try checkCurrent(release)
                let data = try await download(ref, release: release, automatic: false)
                try checkCurrent(release)
                if try await cacheSingle(data, ref: ref, original: original, epoch: epoch, repairing: true) {
                    repairedImages.insert(ref)
                }
            } catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                failure = failure ?? error
                break // A failed transfer must not fan out into a full catalog retry.
            }
        }
        if !repairedImages.isEmpty {
            for index in partial + installed where index.items.values.contains(where: {
                repairedImages.contains($0.thumb) || repairedImages.contains($0.original)
            }) { repairedKinds.insert(index.kind) }
        }
        if !repairedKinds.isEmpty { await CatalogAssetChanges.shared.advance(repairedKinds) }
        if let failure { throw failure }
    }

    private struct Installation {
        let pin: CatalogAssetPin
        let pack: CatalogObject
        let kind: String
        let repaired: Bool
        let count: Int
    }

    private func install(_ kind: String, ref: CatalogObject, release: CatalogRelease, auto: Bool,
                         jacketReady: Bool, standaloneVersion: Int64?) async throws -> Installation? {
        try checkIndex(ref, kind: kind, release: release)
        let installed = state.installed[kind]
        let oldRef = installed?.base
        let local = await localIndex(ref, kind: kind, recheck: true)
        let full: CatalogAssetIndex
        if let local {
            full = local
            try await rememberRoute(ref, kind: kind, release: release)
        }
        else { full = try await resolve(ref, kind: kind, release: release, recheck: !auto) }
        // Only the physical ZIP uses subset offsets. Keep the full signed index
        // for individual requests, including shared artwork and originals.
        var subset: CatalogAssetIndex?
        // A standalone legacy repair must stay on the full overseas view.
        if standaloneVersion == nil, let extra = full.supplement {
            guard jacketReady, let jacket = release.resources["jacket"], let domestic = indexes[jacket] else {
                throw URLError(.resourceUnavailable)
            }
            if extra.matches(jacket, jacket: domestic) {
                subset = extra.subset
                if state.installed[kind] == nil {
                    try checkCurrent(release)
                    var next = state
                    next.supplementTarget = ref
                    next.singleBinding = CatalogCoverBinding(release)
                    next.counts[kind] = extra.subset.items.count
                    if next != state {
                        try files.save(next)
                        state = next
                    }
                }
            }
        }
        let index = subset ?? full
        let previous = oldRef == ref ? full : await localIndex(oldRef, kind: kind, recheck: true)
        let old = installed?.physical(previous)
        if auto, local != nil, installed?.index == ref, installed?.version == release.configVersion,
           state.installed["overseas"]?.index == release.resources["overseas"],
           state.installed["overseas"]?.supplement != true, subset == nil,
           let old {
            let damaged = state.damagedPacks
            let available = await Task.detached(priority: .utility) { [files] in
                files.available(index, base: old, damaged: damaged)
            }.value
            if available && !state.damagedPacks.contains(old.pack.sha256) { return nil }
        }
        let useSubset = subset != nil
        let plan = await Task.detached(priority: .utility) { [files] in
            // A pre-upgrade client may already have downloaded the entire ZIP.
            if useSubset && files.verifiedPack(full) { return CatalogAssetFiles.Plan.useFull }
            return files.plan(index, base: old)
        }.value
        let version = standaloneVersion ?? release.configVersion
        var pin = CatalogAssetPin(version: version, index: ref, base: ref, previous: nil,
                                  baseSupplement: useSubset ? true : nil, supplement: useSubset ? true : nil)
        var pack = index.pack
        var repaired = local == nil && installed?.index == ref
        switch plan {
        case .useFull:
            pin.baseSupplement = nil
            pack = full.pack
        case .usePack: break
        case .patch(let missing):
            guard let oldRef, let old else { throw URLError(.cannotDecodeContentData) }
            repaired = repaired || !missing.isEmpty
            var patched = true
            for thumb in missing {
                if try await fillPatch(thumb, release: release, automatic: auto) { continue }
                try await downloadPack(index, release: release, automatic: false)
                patched = false
                break
            }
            if patched {
                pin = CatalogAssetPin(version: version, index: ref, base: oldRef, previous: nil,
                                      baseSupplement: installed?.baseSupplement, supplement: pin.supplement)
                pack = old.pack
            }
        case .downloadPack(let damaged):
            if damaged, let old { markDamaged(old.pack) }
            try await downloadPack(index, release: release, automatic: auto)
            repaired = true
        }
        if useSubset { pin.bindingExpiresAt = release.expiresAt }
        return Installation(pin: pin, pack: pack, kind: kind, repaired: repaired, count: index.items.count)
    }

    private func fillPatch(_ thumb: CatalogObject, release: CatalogRelease, automatic: Bool) async throws -> Bool {
        let file = files.url(thumb)
        try await beginWrite(file)
        defer { endWrite(file) }
        if await read(thumb, original: false, base: nil) != nil { return true }
        let bytes: Data
        do { bytes = try await download(thumb, release: release, automatic: automatic) }
        catch {
            guard !automatic, !CatalogPolicy.isCancellation(error) else { throw error }
            return false
        }
        return try await cacheSingle(bytes, ref: thumb, original: false, epoch: originalEpoch)
    }

    private func downloadPack(_ index: CatalogAssetIndex, release: CatalogRelease, automatic: Bool) async throws {
        let data = try await download(index.pack, release: release, automatic: automatic)
        do {
            try await Task.detached(priority: .utility) { [files] in
                files.observeVerification()
                try index.verify(data)
                try await self.checkCurrent(release)
                try files.write(data, to: files.url(index.pack))
            }.value
        } catch {
            try checkCurrent(release)
            recordFailure(index.pack)
            throw error
        }
    }

    private func publish(_ packs: [Installation], release: CatalogRelease) async throws {
        guard !packs.isEmpty else { return }
        try checkCurrent(release)
        var next = state
        next.counts = release.resources.compactMapValues(\.count)
        next.supplementTarget = state.pendingSupplement(in: release)
        if next.supplementTarget != nil { next.counts["overseas"] = state.counts["overseas"] }
        var changed = Set<String>()
        for entry in packs {
            let kind = entry.kind
            let current = state.current(kind)
            let pin = entry.pin
            next.installed[kind] = pin
            if (next.singles[kind]?.version ?? 0) <= pin.version { next.singles[kind] = nil }
            next.counts[kind] = entry.count
            if kind == "overseas" { next.supplementTarget = nil }
            next.damagedPacks.remove(entry.pack.sha256)
            if entry.repaired || current?.index != pin.index || current?.base != pin.base ||
                current?.baseSupplement != pin.baseSupplement || current?.supplement != pin.supplement ||
                current?.bindingExpiresAt != pin.bindingExpiresAt ||
                state.damagedPacks.contains(entry.pack.sha256) { changed.insert(kind) }
        }
        if packs.contains(where: { $0.kind == "overseas" && $0.pin.index == release.resources["overseas"] }),
           next.supplementTarget == nil && next.singles["overseas"] == nil && next.singles["jacket"] == nil {
            next.singleBinding = nil
        }
        if next != state {
            try files.save(next)
            state = next
        }
        needsCleanup = true
        for entry in packs { verifiedForCleanup[entry.kind] = entry.pin }
        if !changed.isEmpty { await CatalogAssetChanges.shared.advance(changed) }
    }

    private func publishSingle(_ kind: String, release: CatalogRelease, ref: CatalogObject,
                               replaced: Bool) async throws {
        try checkCurrent(release)
        if state.current(kind)?.index == ref {
            if replaced { await CatalogAssetChanges.shared.queueReplacement(kind) }
            return
        }
        let prior = state.singles[kind]
        let previous = prior.flatMap { indexes[$0.index] == nil ? $0.previous : $0.index }
        let pin = CatalogAssetPin(version: release.configVersion, index: ref, base: nil,
                                  previous: previous == ref ? nil : previous)
        var next = state
        next.singles[kind] = pin
        next.supplementTarget = state.pendingSupplement(in: release)
        if state.installed["overseas"]?.supplement != true && next.supplementTarget == nil {
            next.counts = release.resources.compactMapValues(\.count)
        }
        try files.save(next)
        state = next
        if prior != nil { needsCleanup = true }
        await CatalogAssetChanges.shared.advance([kind])
    }

    private func markDamaged(_ pack: CatalogObject) {
        guard state.damagedPacks.insert(pack.sha256).inserted else { return }
        try? files.save(state)
    }

    private func localIndex(_ ref: CatalogObject?, kind: String, recheck: Bool = false) async -> CatalogAssetIndex? {
        guard let ref else { return nil }
        if !recheck, let index = indexes[ref], index.kind == kind { return index }
        let task = reading[ref] ?? Task.detached(priority: .utility) { [files] in files.localIndex(ref, kind: kind) }
        reading[ref] = task
        let index = await task.value.flatMap { $0.kind == kind ? $0 : nil }
        if reading[ref] == task { reading[ref] = nil }
        if index != nil || recheck { indexes[ref] = index }
        return index
    }

    /// Share the short JSON request with row loads, never the long-running pack transfer.
    private func resolve(_ ref: CatalogObject, kind: String, release: CatalogRelease,
                         recheck: Bool = false) async throws -> CatalogAssetIndex {
        try checkIndex(ref, kind: kind, release: release)
        let index = try await resolveIndex(ref, kind: kind, release: release, recheck: recheck)
        try await rememberRoute(ref, kind: kind, release: release)
        // An overseas single can advance the route without a pack update. Cache the
        // matching jacket index so a cold reader can compare both sides of the old pair.
        if kind == "overseas", ref == release.resources[kind], let installed = state.sharedJacket(),
           let jacket = release.resources["jacket"], jacket != installed.index,
           index.supplement?.jacketSha256 == jacket.sha256, indexes[jacket] == nil {
            try Task.checkCancellation()
            do {
                _ = try await resolveIndex(jacket, kind: "jacket", release: release, recheck: false)
            } catch {
                if CatalogPolicy.isCancellation(error) { throw error }
                // The requested foreign image is still independently verifiable.
            }
            try Task.checkCancellation()
            try checkIndex(ref, kind: kind, release: release)
        }
        return index
    }

    private func checkIndex(_ ref: CatalogObject, kind: String, release: CatalogRelease) throws {
        try checkCurrent(release)
        guard let current = release.resources[kind],
              ref == current || state.candidates(kind).contains(ref) || state.installed[kind]?.base == ref
        else { throw URLError(.resourceUnavailable) }
    }

    // A verified routing decision survives a failed image transfer without advancing any pack or single pin.
    private func rememberRoute(_ ref: CatalogObject, kind: String, release: CatalogRelease) async throws {
        try Task.checkCancellation()
        try checkIndex(ref, kind: kind, release: release)
        guard kind == "overseas", let binding = CatalogCoverBinding(release), binding.overseas == ref,
              state.singleBinding != binding else { return }
        if state.singleBinding == nil, state.installed["overseas"]?.version == release.configVersion,
           state.installed["jacket"]?.index == binding.jacket, state.installed["overseas"]?.index == ref { return }
        let previous = state.coverBinding()
        var next = state
        next.singleBinding = binding
        try files.save(next)
        state = next
        // The mapping is already visible even if the original or ZIP never arrives.
        if let previous, !binding.sameIndexes(as: previous) {
            await CatalogAssetChanges.shared.queueReplacement("overseas")
        }
    }

    private func resolveIndex(_ ref: CatalogObject, kind: String, release: CatalogRelease,
                              recheck: Bool) async throws -> CatalogAssetIndex {
        try Task.checkCancellation()
        guard ref.isValid, ref.ext == "json" else { throw URLError(.badServerResponse) }
        if !recheck, let index = indexes[ref], index.kind == kind { return index }
        if let task = loading[ref] {
            let index = try await task.value
            guard index.kind == kind else { throw URLError(.cannotParseResponse) }
            indexes[ref] = index
            return index
        }
        try checkCooldown(ref, automatic: !recheck)
        let task = Task.detached(priority: .utility) { [files, fetch] in
            if let local = files.localIndex(ref, kind: kind) { return local }
            try await self.checkIndex(ref, kind: kind, release: release)
            let data = try await fetch(ref, true, release.expiresAt ?? .distantFuture)
            try await self.checkIndex(ref, kind: kind, release: release)
            let index = try CatalogAssetIndex(data, ref: ref, kind: kind)
            try files.write(data, to: files.url(ref))
            return index
        }
        loading[ref] = task
        defer { loading[ref] = nil }
        do {
            let index = try await task.value
            indexes[ref] = index
            failures[ref.sha256] = nil
            return index
        } catch {
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            try checkCurrent(release)
            recordFailure(ref)
            throw error
        }
    }

    private func retrying(_ ref: CatalogObject, in retry: CatalogAssetRetry?) -> Bool {
        guard let retry, let failure = failures[ref.sha256] else { return false }
        return failure < retry.started
    }

    private func checkCooldown(_ ref: CatalogObject, automatic: Bool) throws {
        if automatic, let stamp = failures[ref.sha256], stamp.duration(to: .now) < .seconds(15) {
            throw URLError(.resourceUnavailable)
        }
    }

    private func recordFailure(_ ref: CatalogObject) {
        if failures.count >= 256 { failures.removeAll(keepingCapacity: true) }
        failures[ref.sha256] = .now
    }

    private func download(_ ref: CatalogObject, release: CatalogRelease, automatic: Bool,
                          onFailure: () -> Void = {}) async throws -> Data {
        try checkCooldown(ref, automatic: automatic)
        do {
            try checkCurrent(release)
            let data = try await fetch(ref, false, release.expiresAt ?? .distantFuture)
            try checkCurrent(release)
            // A pack is checked together with its members on a worker in install().
            if ref.ext != "zip" {
                let valid = await Task.detached(priority: .utility) { ref.matches(data) }.value
                guard valid else { throw URLError(.badServerResponse) }
            }
            failures[ref.sha256] = nil
            return data
        } catch {
            // Cancellation must not start a fallback or throttle another subscriber.
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            try Task.checkCancellation()
            try checkCurrent(release)
            recordFailure(ref)
            onFailure()
            throw error
        }
    }

    /// Zoom is bound to one verified original. A local pin can serve its exact digest
    /// offline, but it cannot authorize a download or a fallback to an older index.
    func originalCover(jacketID: String?, overseasFilename: String?, userInitiated: Bool) async -> Data? {
        guard !Task.isCancelled, jacketID != nil || overseasFilename != nil else { return nil }
        let epoch = originalEpoch
        let retry = userInitiated ? CatalogAssetRetry() : nil
        return await withReader {
            // On a cold launch even an expired pair can identify an already verified file.
            let snapshot = state
            let known = latest
            if let target = try? await originalTarget(jacketID, overseasFilename, release: nil),
               let data = await read(target.object, original: true, base: nil),
               known?.configVersion == latest?.configVersion, snapshot == state { return data }

            do {
                try Task.checkCancellation()
                let current = latest.flatMap { ($0.expiresAt ?? .distantFuture) > now() ? $0 : nil }
                var value: CatalogRelease
                if let current { value = current }
                else { value = try await manifest(force: userInitiated) }
                // Resolve the route again under this release. Failure to check a mapping
                // is not evidence that the song uses a distinct overseas cover.
                var target = try await originalTarget(jacketID, overseasFilename, release: value, retry: retry,
                                                       checkFailedIndexes: current != nil)
                let failed = target.map {
                    retrying($0.object, in: retry) && writing[files.url($0.object, original: true)] == nil
                } ?? false
                // A missing row or a previous transfer failure can signal a new
                // mapping or host. Check once per tap, even if the version is unchanged.
                if let retry, current != nil, target == nil || failed {
                    try Task.checkCancellation()
                    value = try await manifest(force: true)
                    target = try await originalTarget(jacketID, overseasFilename, release: value, retry: retry)
                }
                guard let target else { return nil }
                return try await transfer(target.object, kind: target.kind, ref: target.index, release: value,
                                          original: true, epoch: epoch, base: nil, replacing: nil,
                                          automatic: !userInitiated)
            } catch { return nil }
        }
    }

    private func originalTarget(_ jacketID: String?, _ overseasFilename: String?,
                                release: CatalogRelease?, retry: CatalogAssetRetry? = nil,
                                checkFailedIndexes: Bool = false) async throws
        -> (kind: String, index: CatalogObject, object: CatalogObject)? {
        let known = release ?? latest
        let snapshot = state
        let binding = known.flatMap(CatalogCoverBinding.init) ?? (known == nil ? snapshot.coverBinding() : nil)
        func reference(_ kind: String) -> CatalogObject? {
            if let known { return known.resources[kind] }
            let pin = snapshot.current(kind)
            if let binding, (binding.version ?? 0) >= (pin?.version ?? 0) {
                return kind == "jacket" ? binding.jacket : binding.overseas
            }
            return pin?.index
        }
        func index(_ ref: CatalogObject, _ kind: String) async throws -> CatalogAssetIndex? {
            try Task.checkCancellation()
            guard let release else { return await localIndex(ref, kind: kind) }
            try checkIndex(ref, kind: kind, release: release)
            if checkFailedIndexes, indexes[ref] == nil, loading[ref] == nil, retrying(ref, in: retry) { return nil }
            let resolved = try await resolveIndex(ref, kind: kind, release: release,
                                                  recheck: retry != nil && indexes[ref] == nil)
            try Task.checkCancellation()
            try await rememberRoute(ref, kind: kind, release: release)
            return resolved
        }

        if let overseasFilename {
            guard let ref = reference("overseas") else { return nil }
            if jacketID != nil, let binding,
               binding.overseas != ref || binding.jacket != reference("jacket") { return nil }
            guard let foreign = try await index(ref, "overseas") else { return nil }
            if let jacketID, let binding, foreign.shares(overseasFilename, with: jacketID, in: binding) {
                guard let object = try await index(binding.jacket, "jacket")?.items[jacketID]?.original else { return nil }
                return ("jacket", binding.jacket, object)
            }
            guard let object = foreign.items[overseasFilename]?.original else { return nil }
            return ("overseas", ref, object)
        }
        guard let jacketID, let ref = reference("jacket"),
              let object = try await index(ref, "jacket")?.items[jacketID]?.original else { return nil }
        return ("jacket", ref, object)
    }

    /// Missing artwork permits the caller's fallback. A cancelled request does not.
    func imageChecked(kind: String, id: String, original: Bool, mappedFrom: String? = nil,
                      retry: CatalogAssetRetry? = nil, localOnly: Bool = false) async throws -> Data? {
        try Task.checkCancellation()
        guard !kind.isEmpty, !id.isEmpty else { return nil }
        let snapshot = selection(retry)?.local ?? state
        let binding = mappedFrom == nil ? nil : localBinding(snapshot, retry: retry)
        if let mappedFrom {
            guard kind == "jacket", let binding,
                  await localIndex(binding.overseas, kind: "overseas")?.shares(mappedFrom, with: id, in: binding) == true
            else { return nil }
            if (binding.expiresAt ?? .distantFuture) <= now(), !original,
               let foreign = state.installed["overseas"], foreign.supplement == true {
                let snapshot = state
                guard let base = foreign.physical(await localIndex(foreign.base, kind: "overseas")),
                      binding.sameIndexes(as: localBinding(state, retry: retry)) else { return nil }
                return await sharedThumbnail(mappedFrom, snapshot: snapshot, overseasBase: base, retry: retry)
            }
        }
        let result = try await request(kind: kind, id: id, original: original, epoch: originalEpoch,
                                       replacing: nil, binding: binding, retry: retry, localOnly: localOnly)
        if let binding, !binding.sameIndexes(as: localBinding(state, retry: retry)) { return nil }
        return result
    }

    private func request(kind: String, id: String, original: Bool, epoch: Int, replacing: String?,
                         binding: CatalogCoverBinding? = nil, retry: CatalogAssetRetry? = nil,
                         localOnly: Bool = false) async throws -> Data? {
        if replacing != nil, running != nil || (original && epoch != originalEpoch) { return nil }
        return try await withReader {
            try await loadImage(kind: kind, id: id, original: original, epoch: epoch, replacing: replacing,
                                binding: binding, retry: retry, localOnly: localOnly)
        }
    }

    private func withReader(_ operation: () async throws -> Data?) async rethrows -> Data? {
        readers += 1
        let result: Data?
        do { result = try await operation() }
        catch {
            await finishReading()
            throw error
        }
        await finishReading()
        return Task.isCancelled ? nil : result
    }

    private func finishReading() async {
        readers -= 1
        if readers == 0, needsCleanup, running == nil { await cleanup() }
    }

    private func loadImage(kind: String, id: String, original: Bool, epoch: Int, replacing: String?,
                           binding: CatalogCoverBinding?, retry: CatalogAssetRetry?, localOnly: Bool) async throws -> Data? {
        let snapshot = state
        let installed = snapshot.installed[kind]
        let base = original ? nil : installed?.physical(await localIndex(installed?.base, kind: kind))
        if replacing == nil {
            // A mapped jacket can reuse bytes from an old ZIP only by current content digest.
            let candidates = selection(retry)?.candidates(kind) ?? snapshot.candidates(kind)
            for ref in binding.map({ [$0.jacket] }) ?? candidates {
                guard let item = await localIndex(ref, kind: kind)?.items[id] else { continue }
                let displayed = original ? item.original : item.thumb
                guard let data = await read(displayed, original: original, base: base) else { continue }
                if !localOnly, retry == nil, binding == nil, !Task.isCancelled, running == nil, let latest, let desired = latest.resources[kind],
                   desired != ref, (latest.expiresAt ?? .distantFuture) > now(),
                   indexes[desired] == nil || indexes[desired]?.items[id] != nil {
                    Task(priority: .utility) {
                        _ = try? await request(kind: kind, id: id, original: original, epoch: epoch, replacing: displayed.sha256)
                    }
                }
                return data
            }
            if kind == "overseas", !original, let base,
               let data = await sharedThumbnail(id, snapshot: snapshot, overseasBase: base, retry: retry) { return data }
        }
        guard !localOnly else { return nil }
        let target = binding?.jacket ?? selection(retry)?.target(kind)
        if retry != nil, let target, let index = indexes[target], index.items[id] == nil { return nil }
        if retry == nil, let binding, (binding.expiresAt ?? .distantFuture) <= now() { return nil }
        do {
            try Task.checkCancellation()
            let value = try await imageRelease(retry)
            if let binding, binding.overseas != value.resources["overseas"] || binding.jacket != value.resources["jacket"] {
                return nil
            }
            guard let ref = value.resources[kind], target == nil || target == ref else { return nil }
            if kind == "overseas", let selected = selection(retry),
               let jacket = selected.target("jacket"), jacket != value.resources["jacket"] { return nil }
            let index = try await resolve(ref, kind: kind, release: value, recheck: retrying(ref, in: retry))
            guard let item = index.items[id] else { return nil }
            let object = original ? item.original : item.thumb
            return try await transfer(object, kind: kind, ref: ref, release: value, original: original, epoch: epoch,
                                      base: base, replacing: replacing, automatic: !retrying(object, in: retry))
        } catch {
            if CatalogPolicy.isCancellation(error) { throw CancellationError() }
            return nil
        }
    }

    private func transfer(_ object: CatalogObject, kind: String, ref: CatalogObject, release value: CatalogRelease,
                          original: Bool, epoch: Int, base: CatalogAssetIndex?, replacing: String?,
                          automatic: Bool) async throws -> Data? {
        let file = files.url(object, original: original)
        if let bytes = try await beginWrite(file, acceptUncached: true) {
            try checkCurrent(value)
            return bytes
        }
        let local: Data?
        do {
            try checkCurrent(value)
            local = await read(object, original: original, base: base)
            try Task.checkCancellation()
        } catch {
            endWrite(file)
            throw error
        }
        if original || local != nil {
            return try await finishTransfer(object, kind: kind, ref: ref, release: value, original: original,
                                            epoch: epoch, local: local, replacing: replacing, automatic: automatic)
        }
        // Only the owner of a confirmed thumbnail miss outlives the row. Keep
        // the file reserved through verification, atomic storage and publication.
        let (stream, waiter) = AsyncThrowingStream<Data, Error>.makeStream()
        Task(priority: .utility) {
            do {
                let result = try await withReader {
                    try await finishTransfer(object, kind: kind, ref: ref, release: value, original: false,
                                             epoch: epoch, local: nil, replacing: replacing, automatic: automatic)
                }
                if let result { waiter.yield(result) }
                waiter.finish()
            } catch {
                waiter.finish(throwing: error)
            }
        }
        var iterator = stream.makeAsyncIterator()
        return try await iterator.next()
    }

    private func finishTransfer(_ object: CatalogObject, kind: String, ref: CatalogObject, release value: CatalogRelease,
                                original: Bool, epoch: Int, local: Data?, replacing: String?,
                                automatic: Bool) async throws -> Data? {
        let file = files.url(object, original: original)
        var outcome: WriteOutcome?
        defer { endWrite(file, outcome: outcome) }
        try checkCurrent(value)
        let data: Data
        if let local {
            data = local
        } else {
            try Task.checkCancellation()
            // Share a real transfer failure with existing waiters. Cancellation and
            // a rejected automatic attempt leave a fresh tap free to take over.
            data = try await download(object, release: value, automatic: automatic) { outcome = .failed }
            try Task.checkCancellation()
            try checkCurrent(value)
            do {
                guard try await cacheSingle(data, ref: object, original: original, epoch: epoch) else {
                    outcome = .uncached(data)
                    return data
                }
            } catch {
                try Task.checkCancellation()
                try checkCurrent(value)
                outcome = .uncached(data)
                return data // Share the verified response without rotating the offline pins.
            }
        }
        // A slow transfer cannot publish an old index after the complete pack changed.
        try checkCurrent(value)
        if original, epoch != originalEpoch { return data }
        try? await publishSingle(kind, release: value, ref: ref,
                                 replaced: replacing != nil && replacing != object.sha256)
        return data
    }

    // A single from another release only permits the old pair for unchanged
    // artwork on both sides of this mapping. ZIP offsets may have moved.
    private func installedSharedItem(_ id: String, snapshot: CatalogAssetState,
                                     binding: CatalogCoverBinding) async -> CatalogAssetIndex.Item? {
        guard !Task.isCancelled, let jacket = snapshot.sharedJacket(),
              let foreign = snapshot.installed["overseas"],
              let installed = await localIndex(foreign.index, kind: "overseas"),
              let extra = installed.supplement,
              extra.jacketSha256 == jacket.index.sha256, let mapped = extra.shared[id],
              let current = await localIndex(binding.overseas, kind: "overseas"),
              current.shares(id, with: mapped, in: binding),
              current.items[id]?.sameArt(as: installed.items[id]) == true,
              let item = await localIndex(jacket.index, kind: "jacket")?.items[mapped],
              let domestic = await localIndex(binding.jacket, kind: "jacket"),
              item.sameArt(as: domestic.items[mapped]) else { return nil }
        return item
    }

    // A stale song catalog may still ask for the overseas-only source. Resolve
    // the pinned domestic thumbnail locally, without publishing it as overseas.
    private func sharedThumbnail(_ id: String, snapshot: CatalogAssetState,
                                 overseasBase: CatalogAssetIndex, retry: CatalogAssetRetry?) async -> Data? {
        guard let jacket = snapshot.sharedJacket(), let binding = localBinding(snapshot, retry: retry),
              let item = await installedSharedItem(id, snapshot: snapshot, binding: binding),
              let base = await localIndex(jacket.base, kind: "jacket"),
              files.present(overseasBase.pack, damaged: snapshot.damagedPacks),
              files.present(base.pack, damaged: snapshot.damagedPacks),
              let data = await read(item.thumb, original: false, base: base),
              state == snapshot, state.sharedJacket() == jacket,
              binding.sameIndexes(as: localBinding(state, retry: retry)) else { return nil }
        return data
    }

    private func read(_ ref: CatalogObject, original: Bool, base: CatalogAssetIndex?) async -> Data? {
        if !original, let base, let offset = base.offsets[ref.sha256] {
            let data = await Task.detached(priority: .utility) { [files] in
                files.packedImage(ref, pack: base.pack, offset: offset)
            }.value
            if let data { return data }
            await onRangeFailure()
            // A repair may have atomically replaced the file behind the old handle.
            // Reopen under the publication lock before persisting a failure.
            if let current = files.packedImage(ref, pack: base.pack, offset: offset) { return current }
            markDamaged(base.pack)
        }
        return await Task.detached(priority: .utility) { [files] in files.looseImage(ref, original: original) }.value
    }

    private func cacheSingle(_ data: Data, ref: CatalogObject, original: Bool, epoch: Int,
                             repairing: Bool = false) async throws -> Bool {
        if !original {
            try await Task.detached(priority: .utility) { [files, writeThumbnail] in
                try await writeThumbnail(files, ref, data)
            }.value
            return true
        }
        guard epoch == originalEpoch, data.count <= originalLimit else { return false }
        let file = files.url(ref, original: true)
        if repairing && !FileManager.default.fileExists(atPath: file.path) { return false }
        try FileManager.default.createDirectory(at: files.originals, withIntermediateDirectories: true)
        try data.write(to: file, options: .atomic)
        let estimated = (originalSize ?? originalLimit) + Int64(data.count)
        originalSize = estimated > originalLimit ? files.trimOriginals(limit: originalLimit, keeping: file) : estimated
        return true
    }

    func status() async -> CatalogAssetStatus {
        let snapshot = state
        // A newer single must not change the size of a previously installed pair.
        let paired = snapshot.installed["overseas"]?.supplement == true
        let targetRef = snapshot.pendingSupplement(in: latest)
        let known = paired || targetRef != nil ? snapshot.counts : (latest?.resources.compactMapValues(\.count) ?? snapshot.counts)
        let inventory = await Task.detached(priority: .utility) { [files] in
            files.inventory(verifyLoose: true)
        }.value
        var ready = 0
        var total = 0
        for kind in Self.coverKinds {
            var candidates = [CatalogAssetIndex]()
            for ref in snapshot.candidates(kind) {
                if let index = await localIndex(ref, kind: kind) { candidates.append(index) }
            }
            let installed = snapshot.installed[kind]
            var subset: CatalogAssetIndex?
            if kind == "overseas", let targetRef {
                subset = await localIndex(targetRef, kind: kind)?.supplement?.subset
            } else if let installed, installed.supplement == true {
                subset = indexes[installed.index]?.supplement?.subset
            }
            let count = subset?.items.count ?? known[kind] ?? candidates.first?.items.count ?? 0
            total = min(Int(Int32.max), total + count)
            let target = paired ? installed.flatMap { indexes[$0.index] } : nil
            guard let index = subset ?? target ?? candidates.first else { continue }
            let base = installed?.physical(await localIndex(installed?.base, kind: kind))
            let packed = base.map {
                !snapshot.damagedPacks.contains($0.pack.sha256) && inventory.files[files.url($0.pack)] == $0.pack.bytes
            } ?? false
            // Count each current ID once, including a usable offline fallback for that ID.
            var available = 0
            for id in index.items.keys {
                if candidates.contains(where: { candidate in
                    guard let thumb = candidate.items[id]?.thumb else { return false }
                    return (packed && base?.offsets[thumb.sha256] != nil)
                        || inventory.files[files.url(thumb)] == thumb.bytes
                }) { available += 1 }
            }
            ready += min(available, count)
        }
        return CatalogAssetStatus(thumbnailBytes: inventory.thumbnailBytes, originalBytes: inventory.originalBytes,
                                  ready: min(ready, total), total: total, busy: running != nil)
    }

    private func cleanup() async {
        guard needsCleanup, readers == 0, writing.isEmpty else { return }
        let verified = verifiedForCleanup
        let operation = running?.task
        let snapshot = state
        let targets = latest?.resources ?? [:]
        var live = Set(targets.values)
        if let target = snapshot.supplementTarget { live.insert(target) }
        if let binding = snapshot.singleBinding { live.formUnion([binding.jacket, binding.overseas]) }
        live.formUnion(loading.keys)
        for (kind, pin) in Array(snapshot.installed) + Array(snapshot.singles) {
            for ref in [pin.index, pin.previous, pin.base].compactMap({ $0 }) {
                live.insert(ref)
                _ = await localIndex(ref, kind: kind)
            }
        }
        let obsolete = await Task.detached(priority: .utility) { [files, indexes, live] in
            files.obsolete(snapshot, indexes: indexes, active: live, verified: verified, targets: targets)
        }.value
        guard readers == 0, writing.isEmpty, snapshot == state, running?.task == operation,
              targets == (latest?.resources ?? [:]) else { return }
        for file in obsolete { try? FileManager.default.removeItem(at: file) }
        indexes = indexes.filter { live.contains($0.key) }
        verifiedForCleanup.removeAll()
        needsCleanup = false
    }
}
