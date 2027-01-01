import Foundation

/// Use converted row counts, since one source song can yield multiple charts.
enum CatalogPolicy {
    // Transport cancellation can arrive before the parent task is marked cancelled.
    static func isCancellation(_ error: Error?) -> Bool {
        error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    // A CN major spans 500 version codes. Patch numbers can vary across mirrors.
    static func cnMajor(_ version: Int) -> Int { version / 500 * 500 }

    static func cnB15Minimum(_ version: Int) -> Int {
        let major = cnMajor(version)
        return major >= 26_000 ? major - 500 : major
    }

    /// Load the immutable table once on the snapshot worker. Keep the corrected
    /// display constants out of the baseline used for the next oldDs migration.
    struct CNProjection: Sendable {
        private let fallback: CN2027DSFallback?

        init(loadFallback: () -> CN2027DSFallback?) {
            fallback = loadFallback()
        }

        func baseline(_ songs: [SongData], overseas: ZetarakuCatalog?) -> [SongData] {
            let normalized = LXNSCatalogConverter.normalizedCNB15Flags(songs)
            return ZetarakuCatalogConverter.enrichCNSongsWithUtageMetadata(normalized, from: overseas)
        }

        func display(_ baseline: [SongData]) -> [SongData] {
            LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(to: baseline, fallback: fallback)
        }
    }

    static func acceptsVersion(_ next: Int, replacing previous: Int) -> Bool {
        next > 0 && cnMajor(next) >= cnMajor(previous)
    }

    static func accepts(_ count: Int, replacing previous: Int) -> Bool {
        count > 0 && (previous < 100 || count >= (previous + 1) / 2)
    }

    // One file serves both regions. A healthy projection in one must not hide loss in the other.
    static func acceptsZetaraku(_ next: ZetarakuCatalog, replacing previous: ZetarakuCatalog?) -> Bool {
        [MaimaiConstants.ServerRegion.jp, .intl].allSatisfy { region in
            let count = ZetarakuCatalogConverter.convertedSongCount(next, in: region)
            let prior = previous.map { ZetarakuCatalogConverter.convertedSongCount($0, in: region) } ?? 0
            return accepts(count, replacing: prior)
        }
    }

    static func needsRefresh(_ last: Date?, now: Date, interval: TimeInterval) -> Bool {
        guard let last else { return true }
        return !(0..<interval).contains(now.timeIntervalSince(last))
    }

    // An overseas source file can contain songs for just one region. Only a
    // nonempty projection for the visible region is a usable fallback.
    static func failureMessage(region: MaimaiConstants.ServerRegion, displayedRegion: MaimaiConstants.ServerRegion?,
                               hasVisibleSongs: Bool, regionFetchFailed: Bool, detail: String) -> String {
        guard regionFetchFailed else { return "部分曲库或规则未能更新，请稍后重试。\n\(detail)" }
        let hint = displayedRegion == region && hasVisibleSongs ? "正在使用本地缓存" : "请稍后重试"
        return "\(region.shortName)曲库获取失败，\(hint)。\n\(detail)"
    }

    /// Keep placeholder difficulties in their original slots, but only count
    /// song rows with an actual finite, positive measurement toward the guard.
    static func usableStats(_ charts: [Int: [ChartStatEntry]]) -> Int {
        charts.lazy.filter { $0.key > 0 && hasFit($0.value) }.count
    }

    static func usableStats(_ response: ChartStatsResponse) -> Int {
        Set(response.charts.compactMap { key, entries -> Int? in
            guard let id = Int(key), id > 0, hasFit(entries) else { return nil }
            return id
        }).count
    }

    private static func hasFit(_ entries: [ChartStatEntry]) -> Bool {
        entries.contains { entry in
            guard let fit = entry.fitDiff else { return false }
            return fit.isFinite && fit > 0
        }
    }

    /// Aliases share the song file but can be retried without requesting songs again.
    static func applying(_ response: LXNSAliasListResponse, to songs: [SongData]) throws -> [SongData] {
        var byId: [Int: [String]] = [:]
        for entry in response.aliases where !entry.aliases.isEmpty { byId[entry.songId] = entry.aliases }
        var matches = 0
        var result = songs
        for i in result.indices {
            let song = result[i]
            if let aliases = byId[song.numericId] ?? byId[song.baseJacketId] {
                result[i].alias = aliases
                matches += 1
            }
        }
        guard accepts(matches, replacing: songs.lazy.filter({ $0.alias?.isEmpty == false }).count) else {
            throw MaimaiAPIError.invalidPayload("别名数据为空或异常缩减，已保留原有别名")
        }
        return result
    }
}
