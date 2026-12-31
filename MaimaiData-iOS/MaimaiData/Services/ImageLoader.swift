import ImageIO
import SwiftUI
import UIKit

final class CoverImageCache: @unchecked Sendable {
    static let shared = CoverImageCache()

    private static let maxMemoryCostBytes = 80 * 1024 * 1024
    private static let maxDiskCacheBytes: Int64 = 256 * 1024 * 1024

    private let memory = NSCache<NSString, UIImage>()
    private let ambientMemory = NSCache<NSString, UIImage>()
    private let diskDir: URL
    private let session: URLSession
    private let coordinator = InFlightCoordinator()
    private let diskMaintenance = DiskCacheMaintenance()

    private init() {
        memory.countLimit = 400
        ambientMemory.countLimit = 256
        memory.totalCostLimit = Self.maxMemoryCostBytes
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        diskDir = caches.appendingPathComponent("MaimaiCovers", isDirectory: true)
        try? FileManager.default.createDirectory(at: diskDir, withIntermediateDirectories: true)

        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 30
        config.httpMaximumConnectionsPerHost = 8
        session = URLSession(configuration: config)
    }

    func clearCache() {
        memory.removeAllObjects()
        ambientMemory.removeAllObjects()
        try? FileManager.default.removeItem(at: diskDir)
        try? FileManager.default.createDirectory(at: diskDir, withIntermediateDirectories: true)
    }

    func cacheSizeBytes() -> Int64 {
        guard let files = try? FileManager.default.contentsOfDirectory(at: diskDir, includingPropertiesForKeys: [.fileSizeKey]) else {
            return 0
        }
        return files.reduce(0) { sum, url in
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            return sum + Int64(size)
        }
    }

    private func cacheKey(for song: SongData) -> String {
        if song.numericId > 0, song.preferRemoteCover != true {
            return "jacket_\(song.baseJacketId)"
        }
        if let remote = song.remoteCoverName, !remote.isEmpty {
            let sanitized = remote.replacingOccurrences(of: "/", with: "_")
            let stem = (sanitized as NSString).deletingPathExtension
            return "jacket_remote_\(stem.isEmpty ? sanitized : stem)"
        }
        if song.numericId > 0 {
            return "jacket_\(song.baseJacketId)"
        }
        return "jacket_\(song.id)"
    }

    /// Keep the original on disk. A decoded list thumbnail must never supply a zoom or export.
    static func memoryKey(_ diskKey: String, maxPixelSize: Int?) -> String {
        guard let maxPixelSize else { return diskKey }
        return "thumb:\(maxPixelSize):\(diskKey)"
    }

    func cachedMemoryImage(for song: SongData, maxPixelSize: Int? = nil) -> UIImage? {
        let key = Self.memoryKey(cacheKey(for: song), maxPixelSize: maxPixelSize)
        return memory.object(forKey: key as NSString)
    }

    /// A memory-only miniature of the displayed jacket, keyed by song and source identity.
    @MainActor
    func ambientCover(for song: SongData, from original: UIImage) -> UIImage {
        let key = "\(song.id)|\(cacheKey(for: song))" as NSString
        if let cached = ambientMemory.object(forKey: key) { return cached }

        let size = CGSize(width: 24, height: 24)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image { context in
            context.cgContext.interpolationQuality = .high
            let scale = max(size.width / original.size.width, size.height / original.size.height)
            let width = original.size.width * scale
            let height = original.size.height * scale
            original.draw(in: CGRect(x: (size.width - width) / 2, y: (size.height - height) / 2, width: width, height: height))
        }
        ambientMemory.setObject(image, forKey: key)
        return image
    }

    func loadCover(song: SongData, coalescing: Bool = true, maxPixelSize: Int? = nil) async -> UIImage? {
        await loadCachedImage(keyString: cacheKey(for: song), urls: song.coverCandidateURLs,
                              coalescing: coalescing, maxPixelSize: maxPixelSize)
    }

    // MARK: - Player Decoration Images (share the memory + disk cache with song covers)
    //
    // Avatar icons, nameplates and frames all persist through this cache
    // (memory + `MaimaiCovers` disk files, isolated by key prefix) instead of
    // being re-fetched over a throwaway session on every B50 render. Candidate
    // URLs are `[URL]` lists so a future Cloudflare R2 mirror can be prepended
    // without changing callers.

    static func playerIconCacheKey(for iconId: Int) -> String {
        "player_icon_\(iconId)"
    }

    static func playerIconURL(for iconId: Int) -> URL? {
        URL(string: "https://assets2.lxns.net/maimai/icon/\(iconId).png")
    }

    static func playerIconURLs(for iconId: Int) -> [URL] {
        [playerIconURL(for: iconId)].compactMap { $0 }
    }

    static func playerPlateCacheKey(for plateId: Int) -> String {
        "player_plate_\(plateId)"
    }

    static func playerPlateURLs(for plateId: Int) -> [URL] {
        [URL(string: "https://assets2.lxns.net/maimai/plate/\(plateId).png")].compactMap { $0 }
    }

    static func playerFrameCacheKey(for frameId: Int) -> String {
        "player_frame_\(frameId)"
    }

    static func playerFrameURLs(for frameId: Int) -> [URL] {
        [URL(string: "https://assets2.lxns.net/maimai/frame/\(frameId).png")].compactMap { $0 }
    }

    func cachedMemoryPlayerIcon(for iconId: Int) -> UIImage? {
        memory.object(forKey: Self.playerIconCacheKey(for: iconId) as NSString)
    }

    func loadPlayerIcon(iconId: Int, coalescing: Bool = true) async -> UIImage? {
        guard iconId > 0 else { return nil }
        return await loadCachedImage(keyString: Self.playerIconCacheKey(for: iconId),
                                  urls: Self.playerIconURLs(for: iconId), coalescing: coalescing)
    }

    func loadPlayerPlate(plateId: Int, coalescing: Bool = true) async -> UIImage? {
        guard plateId > 0 else { return nil }
        return await loadCachedImage(keyString: Self.playerPlateCacheKey(for: plateId),
                                  urls: Self.playerPlateURLs(for: plateId), coalescing: coalescing)
    }

    func loadPlayerFrame(frameId: Int) async -> UIImage? {
        guard frameId > 0 else { return nil }
        return await loadCachedImage(keyString: Self.playerFrameCacheKey(for: frameId),
                                  urls: Self.playerFrameURLs(for: frameId))
    }

    private func loadCachedImage(
        keyString: String, urls: [URL], coalescing: Bool = true, maxPixelSize: Int? = nil
    ) async -> UIImage? {
        guard !urls.isEmpty else { return nil }
        let memoryKey = Self.memoryKey(keyString, maxPixelSize: maxPixelSize)
        let key = memoryKey as NSString
        if let cached = memory.object(forKey: key) {
            return cached
        }
        let diskFile = diskDir.appendingPathComponent("\(keyString).png")
        let operation: @Sendable () async -> UIImage? = { [session, diskDir, diskMaintenance] in
            await Self.fetchFromDiskOrNetwork(
                diskFile: diskFile,
                diskDir: diskDir,
                urls: urls,
                session: session,
                diskMaintenance: diskMaintenance,
                maxPixelSize: maxPixelSize
            )
        }
        let loaded = if coalescing {
            await coordinator.coalesce(key: memoryKey, operation: operation)
        } else {
            await operation()
        }
        if let loaded {
            memory.setObject(loaded, forKey: key, cost: Self.imageMemoryCost(loaded))
        }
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

    private static func fetchFromDiskOrNetwork(
        diskFile: URL,
        diskDir: URL,
        urls: [URL],
        session: URLSession,
        diskMaintenance: DiskCacheMaintenance,
        maxPixelSize: Int?
    ) async -> UIImage? {
        if let diskImage = await Task.detached(priority: .utility, operation: { () -> UIImage? in
            guard let data = try? Data(contentsOf: diskFile) else { return nil }
            try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: diskFile.path)
            return decodeImage(data, maxPixelSize: maxPixelSize)
        }).value {
            if maxPixelSize != nil { return diskImage }
            return await diskImage.byPreparingForDisplay() ?? diskImage
        }

        for url in urls {
            guard !Task.isCancelled else { return nil }
            if let data = await downloadImageData(url: url, session: session),
               let rawImg = decodeImage(data, maxPixelSize: maxPixelSize) {
                try? data.write(to: diskFile, options: .atomic)
                Task.detached(priority: .background) {
                    await diskMaintenance.recordWriteAndTrimIfNeeded(
                        diskDir: diskDir,
                        maxBytes: CoverImageCache.maxDiskCacheBytes
                    )
                }
                if maxPixelSize != nil { return rawImg }
                return await rawImg.byPreparingForDisplay() ?? rawImg
            }
        }
        return nil
    }

    private static func downloadImageData(url: URL, session: URLSession) async -> Data? {
        do {
            var req = URLRequest(url: url)
            req.setValue("MaimaiData-iOS/1.0", forHTTPHeaderField: "User-Agent")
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

private actor DiskCacheMaintenance {
    private var writesSinceTrim = 0

    func recordWriteAndTrimIfNeeded(diskDir: URL, maxBytes: Int64) {
        writesSinceTrim += 1
        guard writesSinceTrim >= 25 else { return }
        writesSinceTrim = 0

        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: diskDir,
            includingPropertiesForKeys: Array(keys)
        ) else { return }

        var entries: [(url: URL, size: Int64, mtime: Date)] = []
        var totalSize: Int64 = 0
        for url in urls {
            guard let values = try? url.resourceValues(forKeys: keys),
                  let size = values.fileSize else { continue }
            let mtime = values.contentModificationDate ?? .distantPast
            entries.append((url, Int64(size), mtime))
            totalSize += Int64(size)
        }
        guard totalSize > maxBytes else { return }

        let targetSize = (maxBytes * 8) / 10
        entries.sort { $0.mtime < $1.mtime }
        for entry in entries {
            guard totalSize > targetSize else { break }
            try? FileManager.default.removeItem(at: entry.url)
            totalSize -= entry.size
        }
    }
}

struct CoverImageView: View {
    @Environment(\.displayScale) private var displayScale
    let song: SongData?
    var displaySize: CGFloat = 72
    var onAmbientCover: ((UIImage) -> Void)? = nil

    @State private var loaded: (key: String, image: UIImage)?

    // Share one thumbnail tier between 48–72pt tiles. Heroes have their own resolution.
    private var maxPixelSize: Int { Int(ceil(max(72, displaySize) * displayScale)) }

    private var taskKey: String {
        guard let song else { return "" }
        return "\(song.id)|\(song.remoteCoverName ?? "")|\(song.preferRemoteCover ?? false)|\(maxPixelSize)"
    }

    var body: some View {
        let key = taskKey
        let displayed = if let loaded, loaded.key == key {
            loaded.image
        } else {
            song.flatMap { CoverImageCache.shared.cachedMemoryImage(for: $0, maxPixelSize: maxPixelSize) }
        }
        Group {
            if let displayed {
                Image(uiImage: displayed)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            } else {
                Image("mmd_song_jacket_placeholder")
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            }
        }
        .task(id: key) { @MainActor in
            guard let song else {
                loaded = nil
                return
            }
            let cache = CoverImageCache.shared
            let original: UIImage?
            if let cached = cache.cachedMemoryImage(for: song, maxPixelSize: maxPixelSize) {
                original = cached
            } else {
                original = await cache.loadCover(song: song, maxPixelSize: maxPixelSize)
            }
            guard !Task.isCancelled, let original else { return }
            withAnimation(.easeOut(duration: 0.18)) {
                loaded = (key, original)
                if let onAmbientCover {
                    onAmbientCover(cache.ambientCover(for: song, from: original))
                }
            }
        }
    }
}
