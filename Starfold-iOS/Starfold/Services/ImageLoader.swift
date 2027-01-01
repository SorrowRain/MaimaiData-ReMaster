import CryptoKit
import ImageIO
import SwiftUI
import UIKit

/// Changes on a same-manifest repair, even when model identity and signed version are unchanged.
struct CatalogImageRequest<Identity: Equatable>: Equatable {
    let identity: Identity
    let revision: Int64
}

struct CatalogImageSource: Hashable, Sendable {
    let kind: String
    let id: String

    static func covers(for song: SongData) -> [Self] {
        let jacket = song.domesticJacketId.map { Self(kind: "jacket", id: String($0)) }
        let overseas = song.coverFileName.map { Self(kind: "overseas", id: $0) }
        return [jacket, overseas].compactMap { $0 }
    }

    /// Use the same regional artwork for the list, zoom, exports and legacy URLs.
    /// Only the request copy changes. The song and its score identity stay intact.
    static func artwork(for song: SongData, preferOverseas: (String, String) async -> Bool = {
        await CatalogAssets.shared.needsOverseasCover($0, jacketID: $1)
    }) async -> SongData {
        guard let id = song.domesticJacketId, let file = song.coverFileName,
              await preferOverseas(file, String(id)) else { return song }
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
        deadlineBound: Bool, read: @escaping @Sendable () async -> Value?
    ) async -> Value? {
        guard deadlineBound else { return await read() }
        let (stream, continuation) = AsyncStream<Value>.makeStream()
        let reader = Task {
            defer { continuation.finish() }
            guard !Task.isCancelled, let value = await read() else { return }
            continuation.yield(value)
        }
        defer { reader.cancel() }
        var iterator = stream.makeAsyncIterator()
        return await iterator.next()
    }

    static func requestedArtwork(for song: SongData, deadlineBound: Bool) async -> SongData? {
        guard song.domesticJacketId != nil, song.coverFileName != nil else { return song }
        return await waitForImage(deadlineBound: deadlineBound) { await artwork(for: song) }
    }

    func data(original: Bool, deadlineBound: Bool, mappedFrom: String? = nil) async -> Data? {
        await Self.waitForImage(deadlineBound: deadlineBound) {
            await CatalogAssets.shared.image(kind: kind, id: id, original: original, mappedFrom: mappedFrom)
        }
    }

    /// Prefer the chosen artwork's thumbnail over another region's original when offline.
    static func resolve<Image>(
        _ sources: [Self], original: Bool,
        preview: ((Image) async -> Void)? = nil,
        fetch: (Self, Bool) async -> Image?,
        legacy: () async -> Image?
    ) async -> Image? {
        for source in sources {
            guard !Task.isCancelled else { return nil }
            var thumbnail: Image?
            if original, let preview {
                thumbnail = await fetch(source, false)
                guard !Task.isCancelled else { return nil }
                if let thumbnail { await preview(thumbnail) }
            }
            guard !Task.isCancelled else { return nil }
            let result = await fetch(source, original)
            guard !Task.isCancelled else { return nil }
            if let image = result ?? thumbnail { return image }
            if original, preview == nil, let fallback = await fetch(source, false) {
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
        decode: (Data) -> Image?, download: (URL) async -> Data?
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
            guard let data = await download(url), !Task.isCancelled, let image = decode(data) else { continue }
            let file = storage.directory.appendingPathComponent(diskKey(for: url) + ".png")
            return storage.store(data, at: file, generation: generation) ? image : nil
        }
        return nil
    }
}

final class CoverImageCache: @unchecked Sendable {
    static let shared = CoverImageCache()

    private static let maxMemoryCostBytes = 80 * 1024 * 1024

    private let memory = NSCache<NSString, UIImage>()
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
        legacy.clear { memory.removeAllObjects() }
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

    func loadCover(
        song: SongData, coalescing: Bool = true, maxPixelSize: Int? = nil,
        preview: (@MainActor @Sendable (UIImage) -> Void)? = nil
    ) async -> UIImage? {
        guard let selected = await CatalogImageSource.requestedArtwork(for: song, deadlineBound: !coalescing) else { return nil }
        return await loadImage(
            sources: CatalogImageSource.covers(for: selected), original: maxPixelSize == nil,
            coalescing: coalescing, maxPixelSize: maxPixelSize, preview: preview,
            legacyURLs: { selected.coverCandidateURLs }
        )
    }

    /// The last slice of an export budget may still recover a local thumbnail. Never retry legacy hosts here.
    func catalogThumbnail(for song: SongData) async -> UIImage? {
        guard let selected = await CatalogImageSource.requestedArtwork(for: song, deadlineBound: true) else { return nil }
        return await loadImage(
            sources: CatalogImageSource.covers(for: selected), original: false,
            coalescing: false, legacyURLs: { [] }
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

    func loadPlayerIcon(iconId: Int, coalescing: Bool = true) async -> UIImage? {
        guard iconId > 0 else { return nil }
        return await loadImage(
            sources: [.init(kind: "icon", id: String(iconId))], original: false,
            coalescing: coalescing, legacyURLs: { Self.playerIconURLs(for: iconId) }
        )
    }

    func loadPlayerPlate(plateId: Int, coalescing: Bool = true) async -> UIImage? {
        guard plateId > 0 else { return nil }
        return await loadImage(
            sources: [.init(kind: "plate", id: String(plateId))], original: false,
            coalescing: coalescing, legacyURLs: { Self.playerPlateURLs(for: plateId) }
        )
    }

    private func loadImage(
        sources: [CatalogImageSource], original: Bool, coalescing: Bool, maxPixelSize: Int? = nil,
        preview: (@MainActor @Sendable (UIImage) -> Void)? = nil,
        legacyURLs: () -> [URL]
    ) async -> UIImage? {
        guard !Task.isCancelled, !sources.isEmpty else { return nil }
        let generation = legacy.generation
        let revision = await CatalogAssets.shared.revision()
        return await CatalogImageSource.resolve(
            sources, original: original, preview: preview,
            fetch: { source, full in
                let mappedFrom = source.kind == "jacket" ? sources.first(where: { $0.kind == "overseas" })?.id : nil
                guard legacy.generation == generation,
                      let data = await source.data(original: full, deadlineBound: !coalescing, mappedFrom: mappedFrom),
                      !Task.isCancelled else { return nil }
                let key = source.memoryKey(revision: revision, original: full, data: data) as NSString
                if let cached = memory.object(forKey: key) { return cached }
                guard let raw = Self.decodeImage(data, maxPixelSize: nil) else { return nil }
                let image = await raw.byPreparingForDisplay() ?? raw
                guard !Task.isCancelled else { return nil }
                guard legacy.ifCurrent(generation, perform: {
                    memory.setObject(image, forKey: key, cost: Self.imageMemoryCost(image))
                }) else { return nil }
                return image
            },
            legacy: {
                // Never let an old disk entry or a failed candidate shadow a catalog hit.
                guard legacy.generation == generation else { return nil }
                let urls = legacyURLs()
                guard !urls.isEmpty else { return nil }
                return await loadLegacyImage(
                    plan: LegacyImagePlan(source: sources[0], urls: urls), revision: revision,
                    generation: generation, coalescing: coalescing, maxPixelSize: maxPixelSize
                )
            }
        )
    }

    private func loadLegacyImage(
        plan: LegacyImagePlan, revision: Int64, generation: UInt64, coalescing: Bool, maxPixelSize: Int?
    ) async -> UIImage? {
        guard !Task.isCancelled else { return nil }
        let memoryKey = plan.memoryKey(revision: revision, maxPixelSize: maxPixelSize)
        let key = memoryKey as NSString
        if let cached = memory.object(forKey: key) { return cached }
        let operation: @Sendable () async -> UIImage? = { [session, legacy] in
            guard let image = await plan.resolve(
                storage: legacy, generation: generation,
                decode: { Self.decodeImage($0, maxPixelSize: maxPixelSize) },
                download: { await Self.downloadImageData(url: $0, session: session) }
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

    private static func downloadImageData(url: URL, session: URLSession) async -> Data? {
        do {
            var req = URLRequest(url: url)
            req.setValue(MaimaiAPI.appUserAgent, forHTTPHeaderField: "User-Agent")
            let (data, resp) = try await session.data(for: req)
            guard let http = resp as? HTTPURLResponse,
                  (200...299).contains(http.statusCode),
                  !data.isEmpty else {
                return nil
            }
            return data
        } catch {
            return nil
        }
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
    var onAmbientCover: ((UIImage) -> Void)? = nil

    @ObservedObject var assetChanges = CatalogAssetChanges.shared

    private struct Identity: Equatable {
        let id: String?
        let fileName: String?
        let preferRemote: Bool
        let original: Bool
    }

    @State private var loaded: (key: CatalogImageRequest<Identity>, image: UIImage)?

    var body: some View {
        let identity = Identity(id: song?.id, fileName: song?.remoteCoverName,
                                preferRemote: song?.preferRemoteCover == true, original: upgradeToOriginal)
        let key = CatalogImageRequest(identity: identity, revision: assetChanges.coverRevision)
        Group {
            if let loaded, loaded.key == key {
                Image(uiImage: loaded.image)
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
                loaded = nil
                return
            }
            let cache = CoverImageCache.shared
            let fetched: UIImage?
            if upgradeToOriginal {
                fetched = await cache.loadCover(song: song) { preview in
                    guard !Task.isCancelled else { return }
                    loaded = (key, preview)
                    onAmbientCover?(cache.ambientCover(from: preview))
                }
            } else {
                fetched = await cache.loadCover(song: song, maxPixelSize: 200)
            }
            guard !Task.isCancelled, let fetched else { return }
            if loaded?.key != key {
                onAmbientCover?(cache.ambientCover(from: fetched))
            }
            withAnimation(.easeOut(duration: 0.18)) {
                loaded = (key, fetched)
            }
        }
    }
}
