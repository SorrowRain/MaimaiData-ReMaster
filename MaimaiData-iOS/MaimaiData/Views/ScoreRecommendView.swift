import Observation
import SwiftUI

/// Shared value route from Level 1 (规划清单) into Level 2 (系统推荐).
/// Registered on the root `RatingToolsView` navigation stack so pushes and
/// pops stay pure value navigation instead of mixing closure links with
/// `NavigationStack(path:)`.
struct ScoreRecommendDiscoveryRoute: Hashable {}

/// Shared bucket/target session between Level 1 (规划清单) and Level 2
/// (系统推荐) so switching screens (and pushing a song detail on top)
/// never resets the player's selection. Hoisted in `RatingToolsView`.
@Observable
final class ScoreRecommendSessionState {
    var bucket: RecommendBucket = .b35
    var target: RecommendTarget = .sss
    var didResolveDefaultTarget = false
}

/// Level 1 of the score-pushing workbench: the player's own plan list
/// (规划清单), paired with a top entry card into Level 2 (系统推荐).
struct ScoreRecommendView: View {
    @Environment(DataStore.self) private var store

    @Bindable var session: ScoreRecommendSessionState

    @State private var showExcludedSheet = false
    @State private var toast = ToastState()

    private func pinnedEntries(for pageBucket: RecommendBucket) -> [PinnedChartEntry] {
        ScoreRecommender.resolvePinnedEntries(
            pinnedKeys: store.recommendPinnedKeys,
            songsById: store.songsById,
            recordsByKey: store.recordsByKey,
            best50: store.best50Summary,
            region: store.serverRegion,
            bucket: pageBucket,
            targetAchievement: session.target
        )
    }

    private func pinnedSubtitle(for pageBucket: RecommendBucket, entries: [PinnedChartEntry]) -> String {
        if entries.isEmpty {
            return recommendBucketSummary(bucket: pageBucket, best50: store.best50Summary)
        }
        let unreached = entries.filter { !$0.isReachedTarget }
        guard !unreached.isEmpty else {
            return "共 \(entries.count) 首 · 均已达标"
        }
        let totalGain = unreached.reduce(0) { $0 + max(0, $1.deltaRa) }
        return "共 \(entries.count) 首 · 预计 +\(totalGain) 分"
    }

    var body: some View {
        Group {
            if store.activeIdentity == nil || store.records.isEmpty {
                ContentUnavailableView(
                    "暂无成绩数据",
                    systemImage: "sparkles",
                    description: Text("绑定并同步成绩档案后即可使用推分规划")
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    AppSegmentedPager(
                        pages: RecommendBucket.allCases,
                        selection: $session.bucket,
                        accessibilityTitle: "版本分区",
                        horizontalPadding: AppTheme.pagePadding,
                        title: \.title
                    ) { pageBucket in
                        VStack(spacing: AppTheme.cardSpacing) {
                            browseRecommendationsCard
                            wishlistCard(pageBucket: pageBucket)
                        }
                    }
                    .padding(.vertical, AppTheme.Space.m)
                }
            }
        }
        .appPageBackground()
        .navigationTitle("推分规划")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .sensoryFeedback(.selection, trigger: session.target.rawValue)
        .toolbar {
            if !store.recommendExcludedKeys.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        showExcludedSheet = true
                    } label: {
                        Image(systemName: "eye.slash")
                    }
                    .accessibilityLabel("打开排除列表，共 \(store.recommendExcludedKeys.count) 首")
                }
            }
        }
        .sheet(isPresented: $showExcludedSheet) {
            ScoreRecommendExcludedSheet(toast: toast)
        }
        .onAppear {
            guard !session.didResolveDefaultTarget else { return }
            session.target = ScoreRecommender.defaultTarget(for: store.best50Summary)
            session.didResolveDefaultTarget = true
        }
    }

    private var browseRecommendationsCard: some View {
        AppCard(padding: 0) {
            NavigationLink(value: ScoreRecommendDiscoveryRoute()) {
                HStack(spacing: AppTheme.Space.m) {
                    Image(systemName: "sparkles")
                        .font(AppTheme.Typography.rowTitle)
                        .foregroundStyle(AppTheme.accentText)
                    Text("浏览系统推荐")
                        .font(AppTheme.Typography.rowTitle)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Spacer(minLength: AppTheme.Space.s)
                    Image(systemName: "chevron.right")
                        .font(AppTheme.Typography.captionBold)
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, AppTheme.cardPadding)
                .padding(.vertical, AppTheme.Space.m)
                .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("浏览系统推荐")
        }
    }

    private func wishlistCard(pageBucket: RecommendBucket) -> some View {
        let entries = pinnedEntries(for: pageBucket)
        return AppSectionCard(
            title: "规划清单",
            subtitle: pinnedSubtitle(for: pageBucket, entries: entries)
        ) {
            RecommendTargetMenu(target: $session.target)
        } content: {
            if entries.isEmpty {
                AppInsetGroup {
                    Text("暂无规划曲目")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, AppTheme.Space.m)
                }
            } else {
                AppInsetGroup {
                    LazyVStack(spacing: 0) {
                        ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
                            HStack(spacing: AppTheme.Space.s) {
                                NavigationLink(value: SongDetailRoute(song: entry.song, initialDifficulty: entry.difficulty)) {
                                    RecommendChartRow(
                                        song: entry.song,
                                        difficulty: entry.difficulty,
                                        ds: entry.ds,
                                        record: entry.record,
                                        region: store.serverRegion,
                                        trailing: entry.isReachedTarget ? .reached : .gain(entry.deltaRa),
                                        isPinnedForVoiceOver: true
                                    )
                                }
                                .buttonStyle(.plain)

                                Button {
                                    store.toggleRecommendPinned(
                                        songId: entry.song.numericId,
                                        difficultyIndex: entry.difficultyIndex
                                    )
                                    toast.show("已移出规划清单")
                                } label: {
                                    Image(systemName: "bookmark.slash")
                                        .font(AppTheme.Typography.rowTitle)
                                        .foregroundStyle(.secondary)
                                        .frame(width: 44, height: 44)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("移出规划清单")
                            }
                            .padding(.trailing, AppTheme.Space.xs)

                            if index < entries.count - 1 {
                                AppInsetDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Level 2: system recommendations (discovery)

/// Level 2 of the score-pushing workbench: Tier 1 / 2 / 3 system
/// recommendations, fully expanded, with sibling bookmark / exclude
/// action buttons so row taps never conflict with action buttons.
struct ScoreRecommendDiscoveryView: View {
    @Environment(DataStore.self) private var store

    @Bindable var session: ScoreRecommendSessionState

    @State private var playFilter: RecommendPlayFilter = .all
    @State private var showExcludedSheet = false
    @State private var toast = ToastState()

    /// Only inputs to the scorer participate in invalidation. A pin changes the row's
    /// bookmark, and navigating between buckets reuses the other half of the same result.
    private struct Query: Equatable {
        let revision: Int
        let identityId: String?
        let target: RecommendTarget
        let filter: RecommendPlayFilter
        let exclusions: Set<String>
    }

    private typealias TierGroup = (tier: RecommendTier, items: [ScoreRecommendation])
    @State private var cache: (query: Query, groups: [RecommendBucket: [TierGroup]])?

    private var query: Query {
        Query(revision: store.recommendationRevision, identityId: store.activeIdentityId,
              target: session.target, filter: playFilter, exclusions: store.recommendExcludedKeys)
    }

    @MainActor
    private func refresh(_ input: Query) async {
        guard cache?.query != input, !Task.isCancelled else { return }
        let songs = store.songs
        let catalog = store.songsById
        let records = store.recordsByKey
        let best50 = store.best50Summary
        let stats = store.chartStats
        let diffStats = store.chartDiffStats
        let region = store.serverRegion
        let worker = Task.detached(priority: .userInitiated) {
            var groups: [RecommendBucket: [TierGroup]] = [:]
            for bucket in RecommendBucket.allCases {
                guard !Task.isCancelled else { break }
                let items = ScoreRecommender.recommend(
                    songs: songs, recordsByKey: records, best50: best50,
                    chartStats: stats, diffStats: diffStats, region: region,
                    bucket: bucket, targetAchievement: input.target, playFilter: input.filter,
                    excludedKeys: input.exclusions, catalogIndex: catalog
                )
                groups[bucket] = ScoreRecommender.groupedByTier(items)
            }
            return groups
        }
        let groups = await withTaskCancellationHandler {
            await worker.value
        } onCancel: {
            worker.cancel()
        }
        guard !Task.isCancelled, query == input else { return }
        cache = (input, groups)
    }

    var body: some View {
        let input = query
        ScrollView {
            AppSegmentedPager(
                pages: RecommendBucket.allCases,
                selection: $session.bucket,
                accessibilityTitle: "版本分区",
                horizontalPadding: AppTheme.pagePadding,
                title: \.title
            ) { pageBucket in
                VStack(spacing: AppTheme.cardSpacing) {
                    filterCard(pageBucket: pageBucket)

                    if let cache, cache.query.identityId == input.identityId,
                       cache.query.revision == input.revision,
                       cache.query.target == input.target, cache.query.filter == input.filter,
                       let groups = cache.groups[pageBucket] {
                        if groups.isEmpty {
                            AppSectionCard(title: "暂无推荐") {
                                AppInsetGroup {
                                    Text("切换游玩状态或目标达成率试试")
                                        .font(AppTheme.Typography.caption)
                                        .foregroundStyle(.secondary)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, AppTheme.Space.m)
                                }
                            }
                        } else {
                            ForEach(groups, id: \.tier) { group in
                                tierCard(tier: group.tier, items: group.items)
                            }
                        }
                    } else {
                        ProgressView("正在生成推荐…")
                            .font(AppTheme.Typography.caption)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, AppTheme.Space.m)
                    }
                }
            }
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("系统推荐")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .sensoryFeedback(.selection, trigger: session.target.rawValue)
        .sensoryFeedback(.selection, trigger: playFilter.rawValue)
        .task(id: input) { await refresh(input) }
        .sheet(isPresented: $showExcludedSheet) {
            ScoreRecommendExcludedSheet(toast: toast)
        }
    }

    private func filterCard(pageBucket: RecommendBucket) -> some View {
        AppSectionCard(
            title: "筛选条件",
            subtitle: recommendBucketSummary(bucket: pageBucket, best50: store.best50Summary)
        ) {
            RecommendTargetMenu(target: $session.target)
        } content: {
            VStack(alignment: .trailing, spacing: AppTheme.Space.s) {
                AppSegmentedControl(
                    options: RecommendPlayFilter.allCases.map(\.title),
                    selectedIndex: RecommendPlayFilter.allCases.firstIndex(of: playFilter) ?? 0
                ) { index in
                    playFilter = RecommendPlayFilter.allCases[index]
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel("游玩状态筛选")

                if !store.recommendExcludedKeys.isEmpty {
                    HStack(spacing: AppTheme.Space.s) {
                        Text("已排除 \(store.recommendExcludedKeys.count) 首")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                        AppInlineButton(title: "排除列表") {
                            showExcludedSheet = true
                        }
                        .accessibilityLabel("打开排除列表，共 \(store.recommendExcludedKeys.count) 首")
                    }
                }
            }
        }
    }

    private func tierCard(tier: RecommendTier, items: [ScoreRecommendation]) -> some View {
        AppSectionCard(
            title: tier.title,
            subtitle: "\(tier.subtitle) 共 \(items.count) 首"
        ) {
            AppInsetGroup {
                LazyVStack(spacing: 0) {
                    ForEach(items) { item in
                        RecommendationRow(item: item, toast: toast, showDivider: item.id != items.last?.id)
                    }
                }
            }
        }
    }
}

/// Keep observation of pin state inside the lazy rows, outside the pager and scoring work.
private struct RecommendationRow: View {
    @Environment(DataStore.self) private var store
    let item: ScoreRecommendation
    let toast: ToastState
    let showDivider: Bool

    var body: some View {
        let status = store.recommendPlanStatus(
            songId: item.song.numericId, difficultyIndex: item.difficultyIndex
        )
        let isPinned = status == .pinned
        VStack(spacing: 0) {
            HStack(spacing: AppTheme.Space.s) {
                NavigationLink(value: SongDetailRoute(song: item.song, initialDifficulty: item.difficulty)) {
                    RecommendChartRow(
                        song: item.song, difficulty: item.difficulty, ds: item.ds,
                        record: item.record, region: store.serverRegion, trailing: .gain(item.deltaRa),
                        isPinnedForVoiceOver: isPinned
                    )
                }
                .buttonStyle(.plain)

                bookmarkButton(for: item, isPinned: isPinned)
                excludeButton(for: item, enabled: status.exclusionChange != nil)
            }
            if showDivider { AppInsetDivider() }
        }
    }

    private func bookmarkButton(for item: ScoreRecommendation, isPinned: Bool) -> some View {
        Button {
            store.toggleRecommendPinned(
                songId: item.song.numericId,
                difficultyIndex: item.difficultyIndex
            )
            toast.show(isPinned ? "已移出规划清单" : "已加入规划清单")
        } label: {
            Image(systemName: isPinned ? "bookmark.fill" : "bookmark")
                .font(AppTheme.Typography.rowTitle)
                .foregroundStyle(isPinned ? AppTheme.accentText : .secondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(isPinned ? "移出规划清单" : "加入规划清单")
        .sensoryFeedback(.impact(weight: .light), trigger: isPinned)
    }

    private func excludeButton(for item: ScoreRecommendation, enabled: Bool) -> some View {
        Button {
            let id = item.song.numericId
            let index = item.difficultyIndex
            guard let change = store.recommendPlanStatus(songId: id, difficultyIndex: index).exclusionChange else { return }
            store.setRecommendPlanStatus(change, songId: id, difficultyIndex: index)
            toast.show("已移入排除列表")
        } label: {
            Image(systemName: "eye.slash")
                .font(AppTheme.Typography.rowTitle)
                .foregroundStyle(.secondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .accessibilityLabel(enabled ? "不再推荐" : "已排除")
    }
}

// MARK: - Excluded-list sheet (shared by both levels)

private struct ScoreRecommendExcludedSheet: View {
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let toast: ToastState

    private struct ExcludedEntry: Identifiable {
        var id: String { "\(song.numericId)_\(difficultyIndex)" }
        let song: SongData
        let difficulty: DifficultyType
        let difficultyIndex: Int
        let ds: Double
    }

    private var excludedEntries: [ExcludedEntry] {
        store.recommendExcludedKeys.compactMap { key in
            let parts = key.split(separator: "_")
            guard parts.count == 2,
                  let songId = Int(parts[0]),
                  let difficultyIndex = Int(parts[1]),
                  let song = store.song(forId: String(songId)),
                  let chart = song.resolvedCharts.first(where: { $0.index == difficultyIndex })
            else { return nil }
            return ExcludedEntry(
                song: song,
                difficulty: chart.difficulty,
                difficultyIndex: difficultyIndex,
                ds: chart.ds
            )
        }
        .sorted { $0.song.title < $1.song.title }
    }

    var body: some View {
        let entries = excludedEntries
        NavigationStack {
            ScrollView {
                VStack(spacing: AppTheme.cardSpacing) {
                    if entries.isEmpty {
                        Text("暂无排除曲目")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity)
                            .padding(.top, AppTheme.Space.xl)
                    } else {
                        AppSectionCard(
                            title: "已排除曲目",
                            subtitle: "共 \(entries.count) 首"
                        ) {
                            AppInsetGroup {
                                LazyVStack(spacing: 0) {
                                    ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
                                        HStack(spacing: AppTheme.Space.s) {
                                            RecommendChartCover(song: entry.song)

                                            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                                                Text(entry.song.title)
                                                    .font(AppTheme.Typography.rowTitle)
                                                    .foregroundStyle(.primary)
                                                    .lineLimit(1)
                                                DifficultyLevelBadge(
                                                    difficulty: entry.difficulty,
                                                    text: String(format: "%.1f", entry.ds)
                                                )
                                            }
                                            .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)

                                            AppInlineButton(title: "恢复") {
                                                store.setRecommendPlanStatus(
                                                    .none,
                                                    songId: entry.song.numericId,
                                                    difficultyIndex: entry.difficultyIndex
                                                )
                                                toast.show("已恢复推荐")
                                            }
                                            .accessibilityLabel("恢复 \(entry.song.title) 的推荐")
                                        }
                                        .padding(.vertical, AppTheme.itemSpacing)
                                        .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                                        .accessibilityElement(children: .contain)

                                        if index < entries.count - 1 {
                                            AppInsetDivider()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .navigationTitle("排除列表")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        dismiss()
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("全部恢复") {
                        store.clearRecommendExcluded()
                        toast.show("已恢复全部推荐")
                    }
                    .disabled(store.recommendExcludedKeys.isEmpty)
                }
            }
        }
        .statusToast(toast)
        .appSheetContainer()
    }
}

// MARK: - Shared subviews & helpers

private func recommendBucketSummary(
    bucket: RecommendBucket,
    best50: Best50Summary
) -> String {
    let bucketRecords = bucket.records(in: best50)
    if bucketRecords.count >= bucket.expectedCount {
        let floorRa = bucketRecords.last?.computedRating ?? 0
        return "地板 \(floorRa)"
    }
    return "当前 \(bucketRecords.count)/\(bucket.expectedCount) 首"
}

private struct RecommendTargetMenu: View {
    @Binding var target: RecommendTarget

    var body: some View {
        Menu {
            Picker("目标达成率", selection: $target) {
                ForEach(RecommendTarget.allCases) { option in
                    Text("\(option.label) \(option.percentText)")
                        .tag(option)
                }
            }
        } label: {
            AppMenuCapsule(title: "目标 \(target.label)")
        }
        .accessibilityLabel("切换目标达成率，当前为 \(target.label) \(target.percentText)")
    }
}

/// 48x48 cover with the SD/DX badge tucked into its bottom-trailing corner.
private struct RecommendChartCover: View {
    let song: SongData

    var body: some View {
        CoverImageView(song: song)
            .frame(width: 48, height: 48)
            .clipShape(RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous))
            .overlay(alignment: .bottomTrailing) {
                ChartTypeBadge(isDX: song.isDX, compact: true)
                    .padding(2)
            }
    }
}

/// Unified score-card style row shared by the wishlist and discovery lists:
/// cover on the leading side, title + difficulty constant + player's own
/// achievement & rank badge in the middle, and projected Ra gain (or 已达标)
/// on the trailing side.
private struct RecommendChartRow: View {
    enum TrailingDisplay {
        case gain(Int)
        case reached
    }

    let song: SongData
    let difficulty: DifficultyType
    let ds: Double
    let record: ProberRecord?
    let region: MaimaiConstants.ServerRegion
    let trailing: TrailingDisplay
    let isPinnedForVoiceOver: Bool

    var body: some View {
        HStack(spacing: AppTheme.Space.s) {
            RecommendChartCover(song: song)

            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                Text(song.title)
                    .font(AppTheme.Typography.rowTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                FlowLayout(spacing: AppTheme.Space.xs, lineSpacing: AppTheme.Space.xs) {
                    DifficultyLevelBadge(
                        difficulty: difficulty,
                        text: String(format: "%.1f", ds)
                    )
                    if let record {
                        Text(String(format: "%.4f%%", record.achievements))
                            .font(AppTheme.Typography.cellMetric)
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                        Image(record.rankAssetName(for: region))
                            .resizable()
                            .scaledToFit()
                            .frame(height: 13)
                    } else {
                        Text("未游玩")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }
            .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)

            trailingView
                .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityLabel)
    }

    @ViewBuilder
    private var trailingView: some View {
        switch trailing {
        case .reached:
            AppCapsuleLabel(
                text: "已达标",
                tint: AppTheme.Palette.statFC,
                style: .compact
            )
        case .gain(let delta):
            if delta > 0 {
                Text("+\(delta)")
                    .font(AppTheme.Typography.rowMetric)
                    .foregroundStyle(AppTheme.accentText)
            } else {
                Text("不加分")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var accessibilityLabel: String {
        var parts = [song.title, difficulty.shortName, String(format: "定数 %.1f", ds)]
        if isPinnedForVoiceOver {
            parts.append("已在规划清单")
        }
        if let record {
            parts.append(String(format: "当前达成率 %.4f%%", record.achievements))
            parts.append(record.rankAccessibilityLabel)
        } else {
            parts.append("未游玩")
        }
        switch trailing {
        case .reached:
            parts.append("已达标")
        case .gain(let delta):
            parts.append(delta > 0 ? "预计 +\(delta) Rating" : "不加分")
        }
        return parts.joined(separator: "，")
    }
}
