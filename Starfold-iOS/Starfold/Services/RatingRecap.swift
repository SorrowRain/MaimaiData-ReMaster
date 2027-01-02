import Foundation

/// One local save supplies the score changes, settlement and cutoff for play counts.
struct RatingRecap: Sendable {
    let archive: PlayerArchiveSnapshot
    let review: ArchiveReview?
    let series: ArchiveRatingSeries
    let popular: [ArchivePlayEntry]
    let latest: ArchiveRatingSeries.Selection?
    var delta: Int? { latest?.delta?.total }
    let changeCount: Int?
    let leadingChange: Highlight?
    private let includeDXChanges: Bool

    /// The first entry follows the archive's order. Format its value once for the dashboard.
    struct Highlight: Sendable {
        let row: ArchiveChange
        let label: String
        init(_ row: ArchiveChange) {
            self.row = row
            label = row.kind == .achievement && row.before != nil ? "达成率 \(row.rowText.tag)%" : row.kind.heading
        }
    }

    init(archive: PlayerArchiveSnapshot, review: ArchiveReview? = nil,
         includePlays: Bool = false, plays: ArchivePlayTable? = nil, includeDXChanges: Bool = false) {
        self.archive = archive
        self.includeDXChanges = includeDXChanges
        let series = ArchiveRatingSeries(batches: archive.batches)
        self.series = series
        // Keep showing the latest trend node when the newest save was completely unchanged and folded out,
        // while still rejecting corrupt negative settlements.
        let rawLast = archive.batches.last
        let rawLastValid = rawLast.map { batch in
            guard let rating = batch.rating else { return true }
            return rating.cnRating >= 0 && rating.b35Rating >= 0 && rating.b15Rating >= 0
        } ?? false
        let latest = rawLastValid ? series.batches.last : nil
        self.latest = latest.flatMap { series.selection(for: $0.seq) }
        let current = rawLastValid && rawLast?.isLegacy == false && review?.seq == rawLast?.seq ? review : nil
        self.review = current
        let changes = current?.comparison?.visibleChanges(includeDX: includeDXChanges)
        changeCount = changes?.count
        leadingChange = changes?.first.map(Highlight.init)

        // Both sources are already ranked by cumulative count, then song ID and difficulty.
        guard includePlays, let current, let stamp = current.playsAtMs else { popular = []; return }
        if current.comparison == nil {
            popular = Array(current.preview.prefix(3))
        } else if let plays, plays.observedAtMs == stamp {
            popular = Array(plays.entries.prefix(3))
        } else {
            popular = []
        }
    }

    var historyStatus: String {
        guard let latest else {
            if let peak = archive.profile?.highestRating, peak >= 0 { return "机台历史最高 \(peak)" }
            return "同步后查看国服走势"
        }
        if let delta { return ArchiveRatingSeries.Delta.label(delta) }
        if latest.batch.rating == nil { return "Rating 待计算" }
        if latest.batch.isLegacy { return RatingHistoryStatus.legacy.title }
        return latest.note ?? "首次结算"
    }

    var changeStatus: String {
        if let review { return RatingHistoryStatus.summary(review).visible(includeDX: includeDXChanges).title }
        return latest?.batch.isLegacy == true ? RatingHistoryStatus.legacy.title : "同步后可对比成绩"
    }

    var playTimestamp: String? {
        review?.playsAtMs.map { ArchiveDisplay.time($0) + " 完整同步" }
    }

    var emptyPlayStatus: String {
        if let count = archive.profile?.playCount, count >= 0 { return "机台累计 \(count) 次" }
        return review?.playsAtMs == nil ? "等待完整同步" : "暂无常玩谱面"
    }

    @MainActor
    static func load(store: DataStore, id: String, includePlays: Bool) async throws -> RatingRecap {
        let owner = id.lowercased()
        let revision = store.archiveRevisions[owner]
        guard let player = store.identities.first(where: { $0.id == owner }) else {
            throw RecordRepository.Failure.unreadable
        }
        // DataStore validates each read. Keep the same identity and commit across the whole sequence.
        func checkSnapshot() throws {
            try Task.checkCancellation()
            guard !store.credentialStoreLoadFailed, store.identities.contains(player),
                  store.archiveRevisions[owner] == revision else { throw CancellationError() }
        }
        let archive = try await store.playerArchive(for: owner)
        try checkSnapshot()
        guard let latest = archive.batches.last, !latest.isLegacy else { return RatingRecap(archive: archive) }
        let review = try await store.archiveReview(for: owner, seq: latest.seq)
        try checkSnapshot()
        guard review.seq == latest.seq else { throw CancellationError() }
        var plays: ArchivePlayTable?
        // With no baseline, archiveReview has already read the top three, even for an empty ranking.
        if includePlays, review.playsAtMs != nil, review.comparison != nil {
            plays = try await store.archivePlays(for: owner, through: latest.seq)
            try checkSnapshot()
        }
        return RatingRecap(archive: archive, review: review, includePlays: includePlays, plays: plays,
                           includeDXChanges: store.dxFeaturesEnabled)
    }
}

extension ArchiveChange {
    func matchedSong(in songs: [Int: SongData]) -> SongData? {
        archiveSong(songs[songId], id: songId, index: levelIndex, title: title, type: type)
    }
}

extension ArchivePlayEntry {
    func matchedSong(in songs: [Int: SongData]) -> SongData? {
        // Direct counts use the domestic ID for SD/DX and the two distinct banquet indices.
        let type = songId >= 100_000 ? "UTAGE" : songId >= 10_000 ? "DX" : "SD"
        return archiveSong(songs[songId], id: songId, index: levelIndex, title: title, type: type)
    }
}

private func archiveSong(_ song: SongData?, id: Int, index: Int, title: String, type: String) -> SongData? {
    guard let song, song.numericId == id, song.domesticJacketId != nil,
          song.type.uppercased() == type.uppercased(), song.title == title,
          let slot = song.chartArrayIndex(forRecordLevelIndex: index),
          song.charts.indices.contains(slot), index != 11 || slot == 1 else { return nil }
    return song
}

/// Cache the two counts with the action so preference changes never require another archive read.
struct RatingHistoryStatus: Sendable {
    enum Action { case open, retry }
    let title: String
    var action: Action?
    var countIncludingDX: Int?

    func visible(includeDX: Bool) -> Self {
        guard includeDX, let countIncludingDX else { return self }
        return Self(title: Self.changeTitle(countIncludingDX), action: .open)
    }

    private static func changeTitle(_ count: Int) -> String {
        count == 0 ? "成绩未变" : "查看 \(count) 张谱面变化"
    }

    static let legacy = Self(title: "旧版摘要")
    static let loading = Self(title: "正在读取变化…")
    static let failed = Self(title: "读取失败，点按重试", action: .retry)

    static func summary(_ review: ArchiveReview) -> Self {
        guard let comparison = review.comparison else { return Self(title: "本机首次收录") }
        let count = comparison.defaultChanges.count
        return Self(title: changeTitle(count), action: count == 0 ? nil : .open,
                    countIncludingDX: comparison.hasDXChanges ? comparison.changes.count : nil)
    }
}
