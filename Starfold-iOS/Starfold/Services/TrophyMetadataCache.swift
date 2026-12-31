import Foundation

/// Trophy `name` / `color` metadata for one trophy id.
struct TrophyMetadata: Codable, Equatable, Sendable {
    let name: String
    let color: String
}

/// Thread-safe persistent cache of LXNS trophy metadata, keyed by trophy id.
///
/// Trophy name/color are public catalog data that rarely changes, so they are
/// kept on disk (`Caches/trophy_metadata_cache.json`) instead of being
/// re-fetched (over a throwaway session) on every B50 render. Reads are
/// in-memory after launch; stores update memory and persist atomically.
final class TrophyMetadataCache: @unchecked Sendable {
    static let shared = TrophyMetadataCache()

    private let lock = NSLock()
    private var entries: [Int: TrophyMetadata] = [:]
    private let fileURL: URL

    /// - Parameter fileURL: backing JSON file; defaults to
    ///   `Caches/trophy_metadata_cache.json`. Tests pass a temporary URL.
    init(fileURL: URL? = nil) {
        if let fileURL {
            self.fileURL = fileURL
        } else {
            let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            self.fileURL = caches.appendingPathComponent("trophy_metadata_cache.json")
        }
        loadFromDisk()
    }

    /// Cached metadata for `trophyId`, or `nil` on a miss / non-positive id.
    func metadata(for trophyId: Int) -> TrophyMetadata? {
        guard trophyId > 0 else { return nil }
        lock.lock()
        defer { lock.unlock() }
        return entries[trophyId]
    }

    /// Stores `name` / `color` for `trophyId` (trimmed) and persists the cache.
    /// Blank names and non-positive ids are ignored so a failed fetch can
    /// never overwrite a known-good entry with empty metadata.
    @discardableResult
    func store(name: String, color: String, for trophyId: Int) -> Bool {
        guard trophyId > 0 else { return false }
        let cleanedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanedName.isEmpty else { return false }
        let cleanedColor = color.trimmingCharacters(in: .whitespacesAndNewlines)
        lock.lock()
        defer { lock.unlock() }
        entries[trophyId] = TrophyMetadata(name: cleanedName, color: cleanedColor)
        persistLocked()
        return true
    }

    /// Number of cached entries (diagnostics/tests).
    var count: Int {
        lock.lock()
        defer { lock.unlock() }
        return entries.count
    }

    private func loadFromDisk() {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode([String: TrophyMetadata].self, from: data) else {
            return
        }
        for (key, metadata) in decoded {
            guard let trophyId = Int(key), trophyId > 0,
                  !metadata.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            entries[trophyId] = metadata
        }
    }

    /// Caller must hold `lock`.
    private func persistLocked() {
        let snapshot = Dictionary(uniqueKeysWithValues: entries.map { (String($0.key), $0.value) })
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        try? FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(),
                                                 withIntermediateDirectories: true)
        try? data.write(to: fileURL, options: .atomic)
    }
}
