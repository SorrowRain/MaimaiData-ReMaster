import Combine
import Foundation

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
        if kinds.contains("jacket") || kinds.contains("overseas") { coverRevision &+= 1 }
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
    typealias Fetch = @Sendable (CatalogObject, Bool) async throws -> Data
    typealias ThumbnailWriter = @Sendable (CatalogAssetFiles, CatalogObject, Data) async throws -> Void

    private enum Job: Equatable {
        case prepare, update, repair
    }

    private static let coverKinds = ["jacket", "overseas"]
    private let files: CatalogAssetFiles
    private let originalLimit: Int64
    private let release: Release
    private let fetch: Fetch
    private let writeThumbnail: ThumbnailWriter
    private lazy var state = files.loadState()
    private var latest: CatalogRelease?
    private var indexes = [CatalogObject: CatalogAssetIndex]()
    private var reading = [CatalogObject: Task<CatalogAssetIndex?, Never>]()
    private var loading = [CatalogObject: Task<CatalogAssetIndex, Error>]()
    private var writing = [URL: [UUID: AsyncStream<Void>.Continuation]]()
    private var running: (job: Job, task: Task<Void, Error>)?
    private var failures = [String: Date]()
    private var originalEpoch = 0
    private var originalSize: Int64?
    private var readers = 0
    private var pendingCleanup = [String: CatalogAssetPin]()

    init(root: URL? = nil, originalLimit: Int64 = 192 * 1_048_576,
         writeThumbnail: @escaping ThumbnailWriter = { files, ref, bytes in
             try files.write(bytes, to: files.url(ref))
         },
         release: @escaping Release = { try await CatalogCDN.shared.release(force: $0) },
         fetch: @escaping Fetch = { try await CatalogCDN.shared.data(for: $0, cache: $1) }) {
        files = CatalogAssetFiles(
            directory: (root ?? URL.applicationSupportDirectory).appending(path: "CatalogAssets-v1"),
            originals: (root ?? URL.cachesDirectory).appending(path: "CatalogOriginals-v1")
        )
        self.originalLimit = originalLimit
        self.writeThumbnail = writeThumbnail
        self.release = release
        self.fetch = fetch
    }

    func revision() async -> Int64 { state.version }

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
                if readers == 0, !pendingCleanup.isEmpty {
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
        try checkCurrent(value)
        latest = value
        return value
    }

    private func checkCurrent(_ value: CatalogRelease) throws {
        guard value.configVersion >= max(state.version, latest?.configVersion ?? 0),
              (value.expiresAt ?? .distantFuture) > Date() else { throw URLError(.resourceUnavailable) }
    }

    // The CDN stops sharing as soon as the response arrives. Serialize through
    // the atomic write, then let the next caller recheck the content-addressed file.
    private func beginWrite(_ file: URL) async throws {
        while writing[file] != nil {
            let id = UUID()
            let (stream, waiter) = AsyncStream<Void>.makeStream()
            writing[file]?[id] = waiter
            var iterator = stream.makeAsyncIterator()
            _ = await iterator.next() // Cancellation only releases this waiter.
            writing[file]?[id] = nil
            try Task.checkCancellation()
        }
        try Task.checkCancellation()
        writing[file] = [:]
    }

    private func endWrite(_ file: URL) {
        guard let waiters = writing.removeValue(forKey: file) else { return }
        for waiter in waiters.values { waiter.finish() }
    }

    private func refresh(_ job: Job) async throws {
        let auto = job == .prepare
        let kinds = Self.coverKinds.filter { job != .repair || state.installed[$0] != nil }
        guard !kinds.isEmpty || !state.singles.isEmpty else { return try await verifyLegacyPacks() }
        let value = try await manifest(force: !auto)

        var failure: Error?
        for kind in kinds {
            do {
                guard let ref = value.resources[kind] else { throw URLError(.resourceUnavailable) }
                try await install(kind, ref: ref, release: value, auto: auto)
            } catch {
                if error is CancellationError || (error as? URLError)?.code == .cancelled { throw error }
                failure = failure ?? error // A broken group must not prevent another region from installing.
            }
        }
        if job == .repair {
            do { try await repairSingles(in: value) }
            catch { failure = failure ?? error }
        }
        await cleanup()
        if let failure { throw failure }
        if job == .repair { try await verifyLegacyPacks() }
    }

    // Legacy collectibles are read-only here. Keep their pins and any usable ranges
    // so a damaged member can fall back to a verified single on demand.
    private func verifyLegacyPacks() async throws {
        for (kind, pin) in state.installed where !Self.coverKinds.contains(kind) {
            guard let index = await localIndex(pin.index, kind: kind, recheck: true),
                  let base = await localIndex(pin.base, kind: kind, recheck: pin.base != pin.index) else {
                throw URLError(.cannotDecodeContentData)
            }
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
                        partial.append(try await resolve(ref, kind: kind, recheck: true))
                        repairedKinds.insert(kind)
                    }
                } catch { failure = failure ?? error }
            }
        }
        // Sparse installs may still use an old ZIP. Only the current index owns originals.
        var installed = [CatalogAssetIndex]()
        for (kind, pin) in state.installed where release.resources[kind] == pin.index {
            if let index = await localIndex(pin.index, kind: kind) { installed.append(index) }
        }
        let damaged = await Task.detached(priority: .utility) { [files, partial, installed] in
            files.damagedSingles(in: partial, installed: installed)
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
                let data = try await download(ref, automatic: false)
                try checkCurrent(release)
                if try await cacheSingle(data, ref: ref, original: original, epoch: epoch, repairing: true) {
                    repairedImages.insert(ref)
                }
            } catch {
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

    private func install(_ kind: String, ref: CatalogObject, release: CatalogRelease, auto: Bool) async throws {
        // A sparse install needs both files on disk. The base only supplies offsets,
        // never the current ID mapping, even when the newer index is unreadable.
        let installed = state.installed[kind]
        let oldRef = installed?.base
        let local = await localIndex(ref, kind: kind, recheck: true)
        let index: CatalogAssetIndex
        if let local { index = local }
        else { index = try await resolve(ref, kind: kind, recheck: !auto) }
        let old = oldRef == ref ? index : await localIndex(oldRef, kind: kind, recheck: true)
        if auto, local != nil, installed?.index == ref, installed?.version == release.configVersion,
           let pack = old?.pack, !state.damagedPacks.contains(pack.sha256),
           (try? files.url(pack).resourceValues(forKeys: [.fileSizeKey]).fileSize) == pack.bytes {
            return
        }
        let plan = await Task.detached(priority: .utility) { [files] in files.plan(index, base: old) }.value
        var base = ref
        var repaired = local == nil && installed?.index == ref
        switch plan {
        case .usePack: break
        case .patch(let missing):
            guard let oldRef else { throw URLError(.cannotDecodeContentData) }
            base = oldRef
            repaired = repaired || !missing.isEmpty
            for thumb in missing {
                if try await fillPatch(thumb, automatic: auto) { continue }
                // Release the single-file reservation before falling back to a full pack.
                try await downloadPack(index, automatic: false)
                base = ref
                break
            }
        case .downloadPack(let damaged):
            if damaged, let old { markDamaged(old.pack) }
            try await downloadPack(index, automatic: auto)
            repaired = true
        }
        try await publish(kind, release: release, ref: ref, base: base, repaired: repaired)
    }

    private func fillPatch(_ thumb: CatalogObject, automatic: Bool) async throws -> Bool {
        let file = files.url(thumb)
        try await beginWrite(file)
        defer { endWrite(file) }
        if await read(thumb, original: false, base: nil) != nil { return true }
        let bytes: Data
        do { bytes = try await download(thumb, automatic: automatic) }
        catch {
            guard !automatic, !(error is CancellationError) else { throw error }
            return false
        }
        return try await cacheSingle(bytes, ref: thumb, original: false, epoch: originalEpoch)
    }

    private func downloadPack(_ index: CatalogAssetIndex, automatic: Bool) async throws {
        let data = try await download(index.pack, automatic: automatic)
        do {
            try await Task.detached(priority: .utility) { [files] in
                try index.verify(data)
                try files.write(data, to: files.url(index.pack))
            }.value
        } catch {
            recordFailure(index.pack)
            throw error
        }
    }

    private func publish(_ kind: String, release: CatalogRelease, ref: CatalogObject,
                         base: CatalogObject?, repaired: Bool = false, replaced: Bool = false) async throws {
        try checkCurrent(release)
        let current = state.current(kind)
        if base == nil, current?.index == ref {
            if replaced { await CatalogAssetChanges.shared.queueReplacement(kind) }
            return
        }
        let prior = base == nil ? state.singles[kind] : nil
        // If the last index could not be read, keep its usable fallback instead.
        let previous = prior.flatMap { indexes[$0.index] == nil ? $0.previous : $0.index }
        let pin = CatalogAssetPin(version: release.configVersion, index: ref, base: base,
                                  previous: previous == ref ? nil : previous)
        var next = state
        if let base {
            next.installed[kind] = pin
            next.singles[kind] = nil
            if let pack = indexes[base]?.pack { next.damagedPacks.remove(pack.sha256) }
        } else {
            next.singles[kind] = pin
        }
        next.counts = release.resources.compactMapValues(\.count)
        // A manifest-only version bump still updates the pin on disk.
        let changed = current?.index != ref || current?.base != base || next.damagedPacks != state.damagedPacks
        if next != state {
            try files.save(next)
            state = next
        }
        // A rotation retires older singles even for groups that never install a pack.
        // Do not displace an outstanding verification of the installed ZIP.
        if base != nil || (prior != nil && pendingCleanup[kind] == nil) { pendingCleanup[kind] = pin }
        if changed || repaired { await CatalogAssetChanges.shared.advance([kind]) }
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
    private func resolve(_ ref: CatalogObject, kind: String, recheck: Bool = false) async throws -> CatalogAssetIndex {
        guard ref.isValid, ref.ext == "json" else { throw URLError(.badServerResponse) }
        if !recheck, let index = indexes[ref], index.kind == kind { return index }
        if let task = loading[ref] {
            let index = try await task.value
            guard index.kind == kind else { throw URLError(.cannotParseResponse) }
            return index
        }
        try checkCooldown(ref, automatic: !recheck)
        let task = Task.detached(priority: .utility) { [files, fetch] in
            if let local = files.localIndex(ref, kind: kind) { return local }
            let data = try await fetch(ref, true)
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
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            recordFailure(ref)
            throw error
        }
    }

    private func checkCooldown(_ ref: CatalogObject, automatic: Bool) throws {
        if automatic, let stamp = failures[ref.sha256], (0..<15).contains(Date().timeIntervalSince(stamp)) {
            throw URLError(.resourceUnavailable)
        }
    }

    private func recordFailure(_ ref: CatalogObject) {
        if failures.count >= 256 { failures.removeAll(keepingCapacity: true) }
        failures[ref.sha256] = Date()
    }

    private func download(_ ref: CatalogObject, automatic: Bool) async throws -> Data {
        try checkCooldown(ref, automatic: automatic)
        do {
            let data = try await fetch(ref, false)
            // A pack is checked together with its members on a worker in install().
            if ref.ext != "zip" {
                let valid = await Task.detached(priority: .utility) { ref.matches(data) }.value
                guard valid else { throw URLError(.badServerResponse) }
            }
            failures[ref.sha256] = nil
            return data
        } catch is CancellationError {
            // Cancelling a subscriber says nothing about the shared transfer.
            throw CancellationError()
        } catch {
            recordFailure(ref)
            throw error
        }
    }

    func image(kind: String, id: String, original: Bool) async -> Data? {
        guard !Task.isCancelled, !kind.isEmpty, !id.isEmpty else { return nil }
        return await request(kind: kind, id: id, original: original, epoch: originalEpoch, replacing: nil)
    }

    private func request(kind: String, id: String, original: Bool, epoch: Int, replacing: String?) async -> Data? {
        if replacing != nil, running != nil || (original && epoch != originalEpoch) { return nil }
        readers += 1
        let result = await loadImage(kind: kind, id: id, original: original, epoch: epoch, replacing: replacing)
        readers -= 1
        if readers == 0, !pendingCleanup.isEmpty, running == nil { await cleanup() }
        return Task.isCancelled ? nil : result
    }

    private func loadImage(kind: String, id: String, original: Bool, epoch: Int, replacing: String?) async -> Data? {
        let snapshot = state
        let base = original ? nil : await localIndex(snapshot.installed[kind]?.base, kind: kind)
        if replacing == nil {
            // A partial index cannot hide the previous installation or delay a verified hit.
            for ref in snapshot.candidates(kind) {
                guard let item = await localIndex(ref, kind: kind)?.items[id] else { continue }
                let displayed = original ? item.original : item.thumb
                guard let data = await read(displayed, original: original, base: base) else { continue }
                if !Task.isCancelled, running == nil, let latest, let desired = latest.resources[kind],
                   desired != ref, (latest.expiresAt ?? .distantFuture) > Date(),
                   indexes[desired] == nil || indexes[desired]?.items[id] != nil {
                    Task(priority: .utility) {
                        _ = await request(kind: kind, id: id, original: original, epoch: epoch, replacing: displayed.sha256)
                    }
                }
                return data
            }
        }
        do {
            try Task.checkCancellation()
            let value: CatalogRelease
            if let latest, (latest.expiresAt ?? .distantFuture) > Date() { value = latest }
            else { value = try await manifest(force: false) }
            guard let ref = value.resources[kind] else { return nil }
            let index = try await resolve(ref, kind: kind)
            guard let item = index.items[id] else { return nil }
            let object = original ? item.original : item.thumb
            let file = files.url(object, original: original)
            try await beginWrite(file)
            defer { endWrite(file) }
            let data: Data
            if let local = await read(object, original: original, base: base) {
                data = local
            } else {
                try Task.checkCancellation()
                data = try await download(object, automatic: true)
                try Task.checkCancellation()
                guard latest?.resources[kind] == ref else { return nil }
                guard (value.expiresAt ?? .distantFuture) > Date() else { return nil }
                do {
                    guard try await cacheSingle(data, ref: object, original: original, epoch: epoch) else { return data }
                } catch {
                    return data // Display the verified response without rotating the offline pins.
                }
            }
            // A slow transfer cannot publish an old index after the complete pack changed.
            guard latest?.resources[kind] == ref else { return nil }
            if original, epoch != originalEpoch { return data }
            try? await publish(kind, release: value, ref: ref, base: nil,
                               replaced: replacing != nil && replacing != object.sha256)
            return data
        } catch {
            return nil
        }
    }

    private func read(_ ref: CatalogObject, original: Bool, base: CatalogAssetIndex?) async -> Data? {
        if !original, let base, let offset = base.offsets[ref.sha256] {
            let data = await Task.detached(priority: .utility) { [files] in
                files.packedImage(ref, pack: base.pack, offset: offset)
            }.value
            if let data { return data }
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
        let known = latest?.resources.compactMapValues(\.count) ?? snapshot.counts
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
            let count = known[kind] ?? candidates.first?.items.count ?? 0
            total = min(Int(Int32.max), total + count)
            guard let index = candidates.first else { continue }
            let base = await localIndex(snapshot.installed[kind]?.base, kind: kind)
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
        guard !pendingCleanup.isEmpty, readers == 0 else { return }
        let verified = pendingCleanup
        let operation = running?.task
        let snapshot = state
        var live = Set((latest?.resources ?? [:]).values)
        for (kind, pin) in Array(snapshot.installed) + Array(snapshot.singles) {
            for ref in [pin.index, pin.previous, pin.base].compactMap({ $0 }) {
                live.insert(ref)
                _ = await localIndex(ref, kind: kind)
            }
        }
        let obsolete = await Task.detached(priority: .utility) { [files, indexes, live] in
            files.obsolete(snapshot, indexes: indexes, active: live, verified: verified)
        }.value
        guard readers == 0, snapshot == state, running?.task == operation else { return }
        for file in obsolete { try? FileManager.default.removeItem(at: file) }
        indexes = indexes.filter { live.contains($0.key) }
        pendingCleanup.removeAll()
    }
}
