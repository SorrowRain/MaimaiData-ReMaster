import CryptoKit
import ImageIO
import SwiftUI
import UIKit

/// Original bundled assets shared by in-app rows and the image exporter.
enum B50Assets {
    /// URL of a bundled CiRCLE sprite, shipped as a standalone WebP file
    /// under `B50Assets/` (a folder reference, so `actool` never compiles
    /// it into `Assets.car`). Falls back to a bundle-root lookup in case
    /// the folder reference is ever flattened.
    static func webPBundleURL(for spriteName: String) -> URL? {
        Bundle.main.url(forResource: spriteName, withExtension: "webp", subdirectory: "B50Assets")
            ?? Bundle.main.url(forResource: spriteName, withExtension: "webp")
    }

    /// Loads a `b50_*` sprite from its bundled WebP file; non-CiRCLE names
    /// (retained asset-catalog digits/placeholders) return `nil` here and
    /// are served by `UIImage(named:)` at the call site.
    static func loadB50Sprite(named spriteName: String) -> UIImage? {
        guard spriteName.hasPrefix("b50_"),
              let url = webPBundleURL(for: spriteName) else { return nil }
        return UIImage(contentsOfFile: url.path)
    }

    static func dxStarSprite(_ stars: Int) -> String { "b50_ui_gam_gauge_dxscoreicon_0\(stars)" }
}

/// Changes on a same-manifest repair, even when model identity and signed version are unchanged.
struct CatalogImageRequest<Identity: Equatable>: Equatable {
    let identity: Identity
    let revision: Int64
}

struct CoverDisplayIdentity: Equatable {
    let artwork: OriginalCoverRequest?
    let region: MaimaiConstants.ServerRegion
    let original: Bool
}

/// Revisions trigger a fetch, but only a change of artwork can clear a visible cover.
struct CoverDisplayState<Image> {
    private(set) var identity: CoverDisplayIdentity?
    private(set) var image: Image?
    private var sources: [CatalogImageSource] = []
    private var showingOriginal = false

    mutating func select(_ identity: CoverDisplayIdentity, sources: [CatalogImageSource],
                         clear: () -> Void) -> CatalogImageSource.Quality {
        if self.identity != identity || self.sources != sources {
            if image != nil { clear() }
            self.identity = identity
            self.sources = sources
            image = nil
            showingOriginal = false
        }
        if !identity.original { return .thumbnail }
        return showingOriginal ? .refreshOriginal : .preferOriginal
    }

    mutating func show(_ value: Image?, original: Bool, updateBackground: (Image) -> Void) {
        guard let value, original || !showingOriginal else { return }
        image = value
        showingOriginal = original
        updateBackground(value)
    }
}

/// All catalog attempts in an export share the same cutoff, including queued images.
struct CatalogImageBudget: Sendable {
    let deadline: ContinuousClock.Instant

    func read<Value: Sendable>(_ operation: @escaping @Sendable () async -> Value?) async -> Value? {
        try? await resolve(catalog: operation, fallback: { nil })
    }

    func resolve<Value: Sendable>(
        catalog: @escaping @Sendable () async throws -> Value?, fallback: () async throws -> Value?
    ) async throws -> Value? {
        try Task.checkCancellation()
        if ContinuousClock.now < deadline {
            // A deadline permits local reads. A cancelled transport must stop this image.
            let image = try await withThrowingTaskGroup(of: Value?.self) { group in
                defer { group.cancelAll() }
                group.addTask { try await catalog() }
                group.addTask {
                    try await Task.sleep(until: deadline, clock: .continuous)
                    return nil
                }
                return try await group.next() ?? nil
            }
            try Task.checkCancellation()
            if let image { return image }
        }
        return try await fallback()
    }
}

/// A zoom presentation follows this song's mapping, independent of other covers being published.
struct OriginalCoverRequest: Hashable, Sendable {
    let songID: String
    let sources: [CatalogImageSource]

    init(song: SongData) {
        songID = song.id
        sources = CatalogImageSource.covers(for: song)
    }

    func read(userInitiated: Bool, fetch: (String?, String?, Bool) async -> Data? = {
        await CatalogAssets.shared.originalCover(jacketID: $0, overseasFilename: $1, userInitiated: $2)
    }) async -> (source: CatalogImageSource, data: Data)? {
        guard !Task.isCancelled, let source = sources.first else { return nil }
        let jacketID = sources.first { $0.kind == "jacket" }?.id
        let filename = sources.first { $0.kind == "overseas" }?.id
        guard let data = await fetch(jacketID, filename, userInitiated), !Task.isCancelled else { return nil }
        // The source names the request for caching. CatalogAssets alone selects the bytes.
        return (source, data)
    }
}

struct CatalogImageSource: Hashable, Sendable {
    let kind: String
    let id: String

    static func covers(for song: SongData) -> [Self] {
        let jacket = song.domesticJacketId.map { Self(kind: "jacket", id: String($0)) }
        let overseas = song.coverFileName.map { Self(kind: "overseas", id: $0) }
        return [jacket, overseas].compactMap { $0 }
    }

    /// Use the same regional artwork for the list, exports and legacy URLs.
    /// Only the request copy changes. The song and its score identity stay intact.
    static func artwork(for song: SongData, preferOverseas: (String, String) async throws -> Bool) async rethrows -> SongData {
        guard let id = song.domesticJacketId, let file = song.coverFileName,
              try await preferOverseas(file, String(id)) else { return song }
        var selected = song
        selected.preferRemoteCover = true
        return selected
    }

    /// During a partial rollout the same release may yield a previous known-good image.
    func memoryKey(revision: Int64, original: Bool, data: Data) -> String {
        let digest = Data(SHA256.hash(data: data)).base64EncodedString()
        return "catalog:\(revision):\(original ? "original" : "thumb"):\(kind):\(digest):\(id)"
    }

    /// The index lookup and image can each share a transfer with a visible row.
    /// An export deadline must cancel the waiter without cancelling that transfer.
    private static func waitForImage<Value: Sendable>(
        deadlineBound: Bool, read: @escaping @Sendable () async throws -> Value?
    ) async throws -> Value? {
        try Task.checkCancellation()
        guard deadlineBound else { return try await read() }
        let (stream, continuation) = AsyncThrowingStream<Value, Error>.makeStream()
        let reader = Task {
            do {
                try Task.checkCancellation()
                if let value = try await read() { continuation.yield(value) }
                continuation.finish()
            } catch {
                continuation.finish(throwing: error)
            }
        }
        defer { reader.cancel() }
        var iterator = stream.makeAsyncIterator()
        return try await iterator.next()
    }

    static func requestedArtwork(
        for song: SongData, deadlineBound: Bool, retry: CatalogAssetRetry? = nil,
        preferOverseas: @escaping @Sendable (String, String, CatalogAssetRetry?) async throws -> Bool
    ) async throws -> SongData? {
        guard song.domesticJacketId != nil, song.coverFileName != nil else { return song }
        return try await waitForImage(deadlineBound: deadlineBound) {
            try await artwork(for: song) { try await preferOverseas($0, $1, retry) }
        }
    }

    func data(original: Bool, deadlineBound: Bool, mappedFrom: String?, retry: CatalogAssetRetry?,
              localOnly: Bool) async throws -> Data? {
        try await Self.waitForImage(deadlineBound: deadlineBound) {
            try await CatalogAssets.shared.imageChecked(kind: kind, id: id, original: original, mappedFrom: mappedFrom,
                                                        retry: retry, localOnly: localOnly)
        }
    }

    enum Quality: Sendable {
        case thumbnail, preferOriginal, refreshOriginal
    }

    /// Prefer the chosen artwork's thumbnail over another region's original when offline.
    /// With a preview callback the thumbnail is delivered there only. A nil result keeps it visible.
    static func resolve<Image>(
        _ sources: [Self], quality: Quality,
        preview: ((Image) async -> Void)? = nil,
        fetch: (Self, Bool) async throws -> Image?,
        legacy: () async -> Image?
    ) async rethrows -> Image? {
        if quality == .refreshOriginal {
            // An unrelated revision must not replace a visible original with a fallback.
            guard !Task.isCancelled, let source = sources.first else { return nil }
            let replacement = try await fetch(source, true)
            return Task.isCancelled ? nil : replacement
        }
        let original = quality == .preferOriginal
        for source in sources {
            guard !Task.isCancelled else { return nil }
            var thumbnail: Image?
            if original, let preview {
                thumbnail = try await fetch(source, false)
                guard !Task.isCancelled else { return nil }
                if let thumbnail { await preview(thumbnail) }
            }
            guard !Task.isCancelled else { return nil }
            let result = try await fetch(source, original)
            guard !Task.isCancelled else { return nil }
            if result != nil || thumbnail != nil { return result }
            if original, preview == nil, let fallback = try await fetch(source, false) {
                return Task.isCancelled ? nil : fallback
            }
        }
        guard !Task.isCancelled else { return nil }
        let result = await legacy()
        return Task.isCancelled ? nil : result
    }
}

/// Only consulted after the signed catalog misses. Each stored file belongs to one exact URL.
struct LegacyImagePlan: Sendable {
    let source: CatalogImageSource
    let urls: [URL]

    private func digest(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    func diskKey(for url: URL) -> String {
        "origin_" + digest([source.kind, source.id, url.absoluteString].joined(separator: "\n"))
    }

    // The previous catalog build hashed all URLs together. Only accept an exact ordered match.
    var listDigest: String { digest(urls.map(\.absoluteString).joined(separator: "\n")) }

    func memoryKey(revision: Int64, maxPixelSize: Int?) -> String {
        let identity = "origin:\(revision):\(source.kind):\(source.id):\(listDigest)"
        return CoverImageCache.memoryKey(identity, maxPixelSize: maxPixelSize)
    }

    var previousKey: String? {
        switch source.kind {
        case "jacket": return "jacket_\(source.id)"
        case "icon", "plate": return "player_\(source.kind)_\(source.id)"
        default: return nil // A pre-catalog filename stem cannot prove the overseas image's identity.
        }
    }

    func resolve<Image>(
        storage: LegacyImageStorage, generation: UInt64,
        decode: (Data) -> Image?, download: (URL) async throws -> Data?
    ) async -> Image? {
        func read(_ key: String) -> Image? {
            guard !Task.isCancelled, storage.generation == generation else { return nil }
            let file = storage.directory.appendingPathComponent(key + ".png")
            guard let data = try? Data(contentsOf: file), let image = decode(data),
                  storage.ifCurrent(generation, perform: {
                      try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
                  }) else { return nil }
            return image
        }
        // Exhaust local alternatives before trying even the first origin.
        for url in urls {
            if let image = read(diskKey(for: url)) { return image }
        }
        for key in storage.versionedKeys(matching: listDigest) {
            if let image = read(key) { return image }
        }
        if let previousKey, let image = read(previousKey) { return image }
        for url in urls {
            guard !Task.isCancelled, storage.generation == generation else { return nil }
            do {
                guard let data = try await download(url), !Task.isCancelled, let image = decode(data) else { continue }
                let file = storage.directory.appendingPathComponent(diskKey(for: url) + ".png")
                return storage.store(data, at: file, generation: generation) ? image : nil
            } catch {
                if CatalogPolicy.isCancellation(error) { return nil }
            }
        }
        return nil
    }
}

/// What a visible cover asks for: the artwork it may come from, under one cover revision.
struct VerifiedCoverKey: Hashable, Sendable {
    let revision: Int64
    let region: MaimaiConstants.ServerRegion
    let sources: [CatalogImageSource]
    let original: Bool
}

/// Remembers which decoded image already passed catalog verification for a request, so a remounted
/// cover can draw on its first frame. It holds memory keys only; the image cache still owns eviction.
/// A newer cover revision drops every older entry.
final class VerifiedCoverIndex: @unchecked Sendable {
    struct Entry: Equatable {
        let memoryKey: String
        /// The sources chosen after the regional artwork preference.
        let sources: [CatalogImageSource]
    }

    private let lock = NSLock()
    private var revision: Int64 = 0
    private var entries: [VerifiedCoverKey: Entry] = [:]

    func record(_ entry: Entry, for key: VerifiedCoverKey) {
        lock.withLock {
            guard key.revision >= revision else { return }
            if key.revision > revision {
                revision = key.revision
                entries = [:]
            }
            entries[key] = entry
        }
    }

    func entry(for key: VerifiedCoverKey) -> Entry? { lock.withLock { entries[key] } }

    func clear() { lock.withLock { entries = [:] } }
}

final class CoverImageCache: @unchecked Sendable {
    static let shared = CoverImageCache()

    private static let maxMemoryCostBytes = 80 * 1024 * 1024

    private let memory = NSCache<NSString, UIImage>()
    private let verified = VerifiedCoverIndex()
    private let legacy: LegacyImageStorage
    private let session: URLSession
    private let coordinator = InFlightCoordinator()

    private init() {
        memory.countLimit = 400
        memory.totalCostLimit = Self.maxMemoryCostBytes
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        legacy = LegacyImageStorage(directory: caches.appendingPathComponent("MaimaiCovers", isDirectory: true))

        let config = MaimaiAPI.privateSessionConfiguration()
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 30
        config.httpMaximumConnectionsPerHost = 8
        session = URLSession(configuration: config, delegate: RejectRedirectsDelegate(), delegateQueue: nil)
    }

    func clearCache() {
        legacy.clear {
            memory.removeAllObjects()
            verified.clear()
        }
    }

    /// A cover this request already verified and still holds in memory. No disk read and no hashing.
    func verifiedCover(_ key: VerifiedCoverKey) -> (image: UIImage, sources: [CatalogImageSource])? {
        guard let entry = verified.entry(for: key),
              let image = memory.object(forKey: entry.memoryKey as NSString) else { return nil }
        return (image, entry.sources)
    }

    func cacheSizeBytes() -> Int64 { legacy.size() }

    /// Legacy downloads share original disk bytes across decoded sizes.
    static func memoryKey(_ diskKey: String, maxPixelSize: Int?) -> String {
        guard let maxPixelSize else { return diskKey }
        return "thumb:\(maxPixelSize):\(diskKey)"
    }

    /// The header owns this miniature for the lifetime of the displayed cover.
    @MainActor
    func ambientCover(from original: UIImage) -> UIImage {
        let size = CGSize(width: 24, height: 24)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            context.cgContext.interpolationQuality = .high
            let scale = max(size.width / original.size.width, size.height / original.size.height)
            let width = original.size.width * scale
            let height = original.size.height * scale
            original.draw(in: CGRect(x: (size.width - width) / 2, y: (size.height - height) / 2, width: width, height: height))
        }
    }

    func loadOriginalCover(_ request: OriginalCoverRequest, userInitiated: Bool) async -> UIImage? {
        let generation = legacy.generation
        let revision = await CatalogAssets.shared.revision()
        guard let result = await request.read(userInitiated: userInitiated) else { return nil }
        return await decodeCatalogImage(result.data, source: result.source, original: true,
                                        revision: revision, generation: generation)
    }

    func loadCover(
        song: SongData, coalescing: Bool = true, maxPixelSize: Int? = nil,
        retry: CatalogAssetRetry? = nil, cdnBudget: CatalogImageBudget? = nil, memo: VerifiedCoverKey? = nil,
        selectQuality: (@MainActor @Sendable ([CatalogImageSource]) -> CatalogImageSource.Quality)? = nil,
        preview: (@MainActor @Sendable (UIImage) -> Void)? = nil
    ) async -> UIImage? {
        try? await loadCoverChecked(song: song, coalescing: coalescing, maxPixelSize: maxPixelSize,
                                    retry: retry, cdnBudget: cdnBudget, allowLegacyNetwork: true,
                                    memo: memo, selectQuality: selectQuality, preview: preview)
    }

    /// The first B50 pass must distinguish a missing image from a cancelled request.
    func loadCoverChecked(
        song: SongData, coalescing: Bool, maxPixelSize: Int?,
        retry: CatalogAssetRetry?, cdnBudget: CatalogImageBudget?, allowLegacyNetwork: Bool,
        memo: VerifiedCoverKey? = nil,
        selectQuality: (@MainActor @Sendable ([CatalogImageSource]) -> CatalogImageSource.Quality)? = nil,
        preview: (@MainActor @Sendable (UIImage) -> Void)? = nil
    ) async throws -> UIImage? {
        let readArtwork: @Sendable (Bool) async throws -> SongData? = { localOnly in
            try await CatalogImageSource.requestedArtwork(for: song, deadlineBound: !coalescing, retry: retry) {
                try await CatalogAssets.shared.needsOverseasCoverChecked($0, jacketID: $1, retry: $2, localOnly: localOnly)
            }
        }
        let selected: SongData? = if let cdnBudget {
            try await cdnBudget.resolve(catalog: { try await readArtwork(false) }, fallback: { try await readArtwork(true) })
        } else {
            try await readArtwork(false)
        }
        guard !Task.isCancelled, let selected else { return nil }
        let sources = CatalogImageSource.covers(for: selected)
        let quality = await selectQuality?(sources) ?? (maxPixelSize == nil ? .preferOriginal : .thumbnail)
        return try await loadImage(
            sources: sources, quality: quality,
            coalescing: coalescing, maxPixelSize: maxPixelSize, retry: retry, cdnBudget: cdnBudget,
            allowLegacyNetwork: allowLegacyNetwork, memo: memo, preview: preview,
            legacyURLs: { selected.coverCandidateURLs }
        )
    }

    // MARK: - Player decorations

    static func playerIconURL(for iconId: Int) -> URL? {
        URL(string: "https://assets2.lxns.net/maimai/icon/\(iconId).png")
    }

    static func playerIconURLs(for iconId: Int) -> [URL] {
        [playerIconURL(for: iconId)].compactMap { $0 }
    }

    static func playerPlateURLs(for plateId: Int) -> [URL] {
        [URL(string: "https://assets2.lxns.net/maimai/plate/\(plateId).png")].compactMap { $0 }
    }

    func loadPlayerIcon(iconId: Int, coalescing: Bool = true, retry: CatalogAssetRetry? = nil,
                        cdnBudget: CatalogImageBudget? = nil) async -> UIImage? {
        guard iconId > 0 else { return nil }
        return try? await loadImage(
            sources: [.init(kind: "icon", id: String(iconId))], quality: .thumbnail,
            coalescing: coalescing, retry: retry, cdnBudget: cdnBudget, legacyURLs: { Self.playerIconURLs(for: iconId) }
        )
    }

    func loadPlayerPlate(plateId: Int, coalescing: Bool = true, retry: CatalogAssetRetry? = nil,
                         cdnBudget: CatalogImageBudget? = nil) async -> UIImage? {
        guard plateId > 0 else { return nil }
        return try? await loadImage(
            sources: [.init(kind: "plate", id: String(plateId))], quality: .thumbnail,
            coalescing: coalescing, retry: retry, cdnBudget: cdnBudget, legacyURLs: { Self.playerPlateURLs(for: plateId) }
        )
    }

    private func loadImage(
        sources: [CatalogImageSource], quality: CatalogImageSource.Quality, coalescing: Bool,
        maxPixelSize: Int? = nil, retry: CatalogAssetRetry? = nil, cdnBudget: CatalogImageBudget? = nil,
        allowLegacyNetwork: Bool = true, memo: VerifiedCoverKey? = nil,
        preview: (@MainActor @Sendable (UIImage) -> Void)? = nil,
        legacyURLs: () -> [URL]
    ) async throws -> UIImage? {
        guard !Task.isCancelled, !sources.isEmpty else { return nil }
        let generation = legacy.generation
        let revision = await CatalogAssets.shared.revision()
        let fetch: @Sendable (CatalogImageSource, Bool, Bool) async throws -> UIImage? = { [self] source, full, localOnly in
            let mappedFrom = source.kind == "jacket" ? sources.first(where: { $0.kind == "overseas" })?.id : nil
            guard legacy.generation == generation,
                  let data = try await source.data(original: full, deadlineBound: !coalescing,
                                                   mappedFrom: mappedFrom, retry: retry, localOnly: localOnly)
            else { return nil }
            // Only the preferred source at the requested quality may answer later mounts without a load.
            let verifiedAs = memo.flatMap { $0.original == full && source == sources.first ? $0 : nil }
            return await decodeCatalogImage(data, source: source, original: full, revision: revision,
                                            generation: generation, memo: verifiedAs.map { ($0, sources) })
        }
        func fallback() async -> UIImage? {
            guard legacy.generation == generation else { return nil }
            let urls = legacyURLs()
            guard !urls.isEmpty else { return nil }
            return await loadLegacyImage(
                plan: LegacyImagePlan(source: sources[0], urls: urls), revision: revision,
                generation: generation, coalescing: coalescing, maxPixelSize: maxPixelSize,
                allowNetwork: allowLegacyNetwork
            )
        }
        if let cdnBudget {
            return try await cdnBudget.resolve(catalog: {
                try await CatalogImageSource.resolve(sources, quality: quality,
                                                     fetch: { try await fetch($0, $1, false) }, legacy: { nil })
            }, fallback: {
                try await CatalogImageSource.resolve(sources, quality: quality,
                                                     fetch: { try await fetch($0, $1, true) }, legacy: fallback)
            })
        }
        return try await CatalogImageSource.resolve(sources, quality: quality, preview: preview,
                                                    fetch: { try await fetch($0, $1, false) }, legacy: fallback)
    }

    private func decodeCatalogImage(
        _ data: Data, source: CatalogImageSource, original: Bool, revision: Int64, generation: UInt64,
        memo: (key: VerifiedCoverKey, sources: [CatalogImageSource])? = nil
    ) async -> UIImage? {
        guard !Task.isCancelled, legacy.generation == generation else { return nil }
        let key = source.memoryKey(revision: revision, original: original, data: data) as NSString
        func remember() {
            guard let memo else { return }
            verified.record(.init(memoryKey: key as String, sources: memo.sources), for: memo.key)
        }
        if let cached = memory.object(forKey: key) {
            _ = legacy.ifCurrent(generation, perform: remember)
            return cached
        }
        guard let raw = Self.decodeImage(data, maxPixelSize: nil) else { return nil }
        let image = await raw.byPreparingForDisplay() ?? raw
        guard !Task.isCancelled, legacy.ifCurrent(generation, perform: {
            memory.setObject(image, forKey: key, cost: Self.imageMemoryCost(image))
            remember()
        }) else { return nil }
        return image
    }

    private func loadLegacyImage(
        plan: LegacyImagePlan, revision: Int64, generation: UInt64, coalescing: Bool, maxPixelSize: Int?, allowNetwork: Bool
    ) async -> UIImage? {
        guard !Task.isCancelled else { return nil }
        let memoryKey = plan.memoryKey(revision: revision, maxPixelSize: maxPixelSize)
        let key = memoryKey as NSString
        if let cached = memory.object(forKey: key) { return cached }
        let operation: @Sendable () async -> UIImage? = { [session, legacy] in
            guard let image = await plan.resolve(
                storage: legacy, generation: generation,
                decode: { Self.decodeImage($0, maxPixelSize: maxPixelSize) },
                download: { allowNetwork ? try await Self.downloadImageData(url: $0, session: session) : nil }
            ) else { return nil }
            if maxPixelSize != nil { return image }
            return await image.byPreparingForDisplay() ?? image
        }
        let loaded = if coalescing {
            await coordinator.coalesce(key: "\(generation):\(memoryKey)", operation: operation)
        } else {
            await operation()
        }
        guard !Task.isCancelled, let loaded, legacy.ifCurrent(generation, perform: {
            memory.setObject(loaded, forKey: key, cost: Self.imageMemoryCost(loaded))
        }) else { return nil }
        return loaded
    }

    private static func imageMemoryCost(_ image: UIImage) -> Int {
        let pixelsW = Int(image.size.width * image.scale)
        let pixelsH = Int(image.size.height * image.scale)
        return max(1, pixelsW * pixelsH * 4)
    }

    static func decodeImage(_ data: Data, maxPixelSize: Int?) -> UIImage? {
        guard let maxPixelSize else { return UIImage(data: data) }
        guard maxPixelSize > 0,
              let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }

    private static func downloadImageData(url: URL, session: URLSession) async throws -> Data? {
        var req = URLRequest(url: url)
        req.setValue(MaimaiAPI.appUserAgent, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode), !data.isEmpty else { return nil }
        return data
    }
}

private actor InFlightCoordinator {
    private var tasks: [String: Task<UIImage?, Never>] = [:]

    func coalesce(key: String, operation: @escaping @Sendable () async -> UIImage?) async -> UIImage? {
        if let existing = tasks[key] {
            return await existing.value
        }
        let task = Task {
            await operation()
        }
        tasks[key] = task
        let result = await task.value
        tasks[key] = nil
        return result
    }
}

/// Disk commits and invalidation share a lock. A delayed response can never recreate a cleared file.
final class LegacyImageStorage: @unchecked Sendable {
    static let budget: Int64 = 64 * 1024 * 1024
    let directory: URL
    private let limit: Int64
    private let lock = NSLock()
    private var epoch: UInt64 = 0
    private var estimatedBytes: Int64?
    private var versioned: [String: [String]]?

    init(directory: URL, limit: Int64 = LegacyImageStorage.budget) {
        self.directory = directory
        self.limit = limit
    }

    var generation: UInt64 { lock.withLock { epoch } }

    func clear(_ clearMemory: () -> Void) {
        lock.withLock {
            epoch &+= 1
            clearMemory()
            try? FileManager.default.removeItem(at: directory)
            estimatedBytes = nil
            versioned = [:]
        }
    }

    /// These files are read-only compatibility entries. Index once instead of scanning for every missing row.
    func versionedKeys(matching digest: String) -> [String] {
        lock.withLock {
            if versioned == nil {
                let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
                var records: [String: [(Int64, String)]] = [:]
                for name in names where name.hasPrefix("legacy_") && name.hasSuffix(".png") {
                    let key = String(name.dropLast(4))
                    let parts = key.split(separator: "_", omittingEmptySubsequences: false)
                    guard parts.count == 3, let revision = Int64(parts[1]) else { continue }
                    records[String(parts[2]), default: []].append((revision, key))
                }
                versioned = records.mapValues { $0.sorted { $0.0 > $1.0 }.map { $0.1 } }
            }
            return versioned?[digest] ?? []
        }
    }

    func ifCurrent(_ generation: UInt64, perform: () -> Void) -> Bool {
        lock.withLock {
            guard generation == epoch else { return false }
            perform()
            return true
        }
    }

    func store(_ data: Data, at file: URL, generation: UInt64) -> Bool {
        ifCurrent(generation) {
            guard Int64(data.count) <= limit else { return }
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try data.write(to: file, options: .atomic)
                // Replacements only overestimate usage. Rescan once at startup and as the limit is approached.
                let estimate = (estimatedBytes ?? limit) + Int64(data.count)
                estimatedBytes = estimate > limit ? trim() : estimate
            } catch {
                // Still display a decoded response if persistence is unavailable.
            }
        }
    }

    func size() -> Int64 {
        lock.withLock {
            let bytes = trim()
            estimatedBytes = bytes
            return bytes
        }
    }

    private func trim() -> Int64 {
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: Array(keys)
        ) else { return 0 }

        var entries: [(url: URL, size: Int64, mtime: Date)] = []
        var totalSize: Int64 = 0
        for url in urls {
            guard let values = try? url.resourceValues(forKeys: keys),
                  let size = values.fileSize else { continue }
            let mtime = values.contentModificationDate ?? .distantPast
            entries.append((url, Int64(size), mtime))
            totalSize += Int64(size)
        }
        guard totalSize > limit else { return totalSize }

        let targetSize = (limit * 8) / 10
        entries.sort { $0.mtime < $1.mtime }
        for entry in entries {
            guard totalSize > targetSize else { break }
            do {
                try FileManager.default.removeItem(at: entry.url)
                totalSize -= entry.size
            } catch { continue }
        }
        return totalSize
    }
}

struct CoverImageView: View {
    let song: SongData?
    var upgradeToOriginal = false
    var onAmbientCover: ((UIImage?) -> Void)? = nil

    @ObservedObject var assetChanges = CatalogAssetChanges.shared
    @Environment(\.catalogRegion) private var region

    @State private var display = CoverDisplayState<UIImage>()

    var body: some View {
        let identity = CoverDisplayIdentity(artwork: song.map { OriginalCoverRequest(song: $0) },
                                            region: region, original: upgradeToOriginal)
        let revision = assetChanges.coverRevision
        let key = CatalogImageRequest(identity: identity, revision: revision)
        let memo = identity.artwork.map {
            VerifiedCoverKey(revision: revision, region: region, sources: $0.sources, original: upgradeToOriginal)
        }
        let loaded = display.identity == identity ? display.image : nil
        Group {
            // A verified cover still in memory draws on the first frame, before the task runs.
            if let image = loaded ?? memo.flatMap({ CoverImageCache.shared.verifiedCover($0)?.image }) {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            } else {
                Image("song_jacket_placeholder")
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            }
        }
        .task(id: key) { @MainActor in
            guard !Task.isCancelled else { return }
            guard let song else {
                display = CoverDisplayState()
                onAmbientCover?(nil)
                return
            }
            let cache = CoverImageCache.shared
            let select: @MainActor @Sendable ([CatalogImageSource]) -> CatalogImageSource.Quality = { sources in
                guard !Task.isCancelled else { return .thumbnail }
                return display.select(identity, sources: sources) { onAmbientCover?(nil) }
            }
            let updateBackground: @MainActor @Sendable (UIImage) -> Void = { image in
                onAmbientCover?(cache.ambientCover(from: image))
            }
            if let memo, let hit = cache.verifiedCover(memo) {
                _ = select(hit.sources)
                guard display.image !== hit.image else { return }
                display.show(hit.image, original: upgradeToOriginal, updateBackground: updateBackground)
                return
            }
            let fetched: UIImage?
            if upgradeToOriginal {
                fetched = await cache.loadCover(song: song, memo: memo, selectQuality: select) { preview in
                    guard !Task.isCancelled else { return }
                    display.show(preview, original: false, updateBackground: updateBackground)
                }
            } else {
                fetched = await cache.loadCover(song: song, maxPixelSize: 200, memo: memo, selectQuality: select)
            }
            guard !Task.isCancelled, let fetched, display.image !== fetched else { return }
            withAnimation(.easeOut(duration: 0.18)) {
                display.show(fetched, original: upgradeToOriginal, updateBackground: updateBackground)
            }
        }
    }
}
