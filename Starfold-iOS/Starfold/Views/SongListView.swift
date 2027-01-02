import SwiftUI

struct SongListView: View {
    @Binding var selectedTab: Int
    @Environment(DataStore.self) private var store
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var criteria = SongFilterCriteria()
    @State private var displayed: SongFilter.Snapshot?
    @State private var showFilterSheet = false
    @State private var presentingSearch = false
    @State private var path = NavigationPath()
    @State private var searchBarHeight: CGFloat = 54
    @FocusState private var isSearchFocused: Bool

    private var syncProgressMessage: String {
        if store.isLoadingLocalData { return "正在读取本地曲库…" }
        if store.isRetryingCatalogResources { return "正在补齐曲库和曲绘…" }
        return store.isSyncingSongs ? "正在同步曲库与规则…" : "正在同步拟合定数…"
    }

    @ViewBuilder
    private var syncBanner: some View {
        let retryingStats = store.syncNotice?.kind == .stats && store.isSyncingStats
        let isLoading = store.isLoadingLocalData || store.isSyncingSongs || retryingStats || store.isRetryingCatalogResources
        if isLoading {
            SyncStatusBanner(message: syncProgressMessage, isLoading: true)
        } else if let notice = store.syncNotice {
            SyncStatusBanner(
                message: notice.message,
                isLoading: false,
                onRetry: {
                    switch notice.kind {
                    case .songs:
                        Task { await store.syncAllCatalogsAndRules(force: true) }
                    case .stats:
                        Task { await store.refreshChartStatsIfStale(force: true) }
                    case .resources:
                        store.retryCatalogResources()
                    }
                },
                onDismiss: { store.syncNotice = nil }
            )
        }
    }

    private var usesBottomSearch: Bool { AppRootTab.usesPhoneBar }
    private var searchMotion: Animation? { reduceMotion ? nil : .snappy(duration: 0.3) }

    var body: some View {
        let query = store.songFilterQuery(criteria)
        let songs = store.songs
        let displayedSongs = displayed?.songs ?? []
        let currentCount = displayed?.currentCount(for: query)
        let shouldShowSearchHistory = isSearchFocused
            && criteria.keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !store.searchHistory.isEmpty

        NavigationStack(path: $path) {
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 0) {
                        Color.clear
                            .frame(height: AppTheme.itemSpacing)
                            .id("song_list_top")

                        LazyVStack(spacing: AppTheme.itemSpacing) {
                            if let announcement = store.globalAnnouncement {
                                AppNoticeBanner(announcement: announcement) { store.dismissAnnouncement(announcement) }
                            }
                            syncBanner

                            if criteria.isActive || (!usesBottomSearch && !criteria.keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                                activeFilterSummaryCard(count: currentCount)
                            }

                            if store.isLoadingLocalData && store.songs.isEmpty {
                                AppLoadingState(message: "正在读取曲库…", topPadding: 56)
                            } else if store.songs.isEmpty {
                                AppEmptyState(icon: "arrow.triangle.2.circlepath", title: "暂无曲库数据",
                                              description: "同步曲库后即可浏览与搜索曲目") {
                                    AppPrimaryButton(title: "立即拉取曲库", isLoading: store.isSyncingSongs) {
                                        Task { await store.refreshCatalog(force: true) }
                                    }
                                }
                            } else if currentCount == nil && displayedSongs.isEmpty {
                                AppLoadingState(message: "正在筛选曲目…")
                            } else if displayedSongs.isEmpty {
                                let emptyFavorites = criteria.onlyFavorites && store.favoriteIds.isEmpty
                                AppEmptyState(
                                    icon: emptyFavorites ? "heart" : "magnifyingglass",
                                    title: emptyFavorites ? "还没有收藏歌曲" : "未找到匹配曲目",
                                    description: emptyFavorites ? "在曲目详情页点击右上角心形按钮即可收藏" : "试试修改关键词或重置筛选条件"
                                ) {
                                    AppPrimaryButton(title: "清空搜索与筛选") {
                                        criteria = SongFilterCriteria()
                                        isSearchFocused = false
                                    }
                                }
                            } else {
                                ForEach(displayedSongs) { song in
                                    NavigationLink(value: song) {
                                        SongRowView(song: song, isFavorite: store.isFavorite(song))
                                    }
                                    .buttonStyle(.plain)
                                    .disabled(currentCount == nil)
                                    .allowsHitTesting(currentCount != nil)
                                }
                            }
                        }
                        .padding(.horizontal, AppTheme.pagePadding)
                        .padding(.bottom, AppTheme.itemSpacing)
                    }
                }
                .scrollDismissesKeyboard(usesBottomSearch ? .never : .immediately)
                .appTabBar(.catalog,
                           action: .search(keyword: criteria.keyword, count: criteria.isActive ? nil : currentCount,
                                           edit: { withAnimation(searchMotion) { presentingSearch = true } },
                                           clear: { criteria.keyword = "" }),
                           hidden: presentingSearch || !path.isEmpty, onDrag: { if presentingSearch { closeSearch() } })
                .safeAreaInset(edge: .top, spacing: 0) {
                    if !usesBottomSearch {
                        searchInputBar
                            .padding(.horizontal, AppTheme.pagePadding)
                            .padding(.top, AppTheme.itemSpacing)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                                if height > 0 { searchBarHeight = height }
                            }
                    }
                }
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    if presentingSearch {
                        VStack(spacing: AppTheme.Space.s) {
                            if shouldShowSearchHistory { searchHistoryCard }
                            HStack(spacing: AppTheme.Space.s) {
                                searchInputBar
                                AppCircleIconButton(systemImage: "xmark", accessibilityLabel: "收起搜索", action: closeSearch)
                            }
                        }
                        .padding(.horizontal, AppTheme.pagePadding)
                        .padding(.vertical, AppTheme.Space.s)
                        .appPageBackground()
                        .transition(.opacity.combined(with: .move(edge: .bottom)))
                        .onAppear { isSearchFocused = true }
                    }
                }
                .overlay(alignment: .top) {
                    if !usesBottomSearch && shouldShowSearchHistory {
                        searchHistoryCard
                            .padding(.horizontal, AppTheme.pagePadding)
                            .padding(.top, searchBarHeight + AppTheme.Space.s)
                            .shadow(
                                color: .black.opacity(colorScheme == .dark ? 0.35 : 0.10),
                                radius: 12,
                                y: 6
                            )
                            .transition(.opacity.combined(with: .offset(y: -6)))
                    }
                }
                .animation(.easeOut(duration: 0.18), value: shouldShowSearchHistory && !usesBottomSearch)
                .onChange(of: criteria) { _, _ in
                    proxy.scrollTo("song_list_top", anchor: .top)
                }
                .onChange(of: store.serverRegion) { _, newRegion in
                    let pruned = SongFilter.prunedCriteria(criteria, for: newRegion)
                    if pruned != criteria {
                        criteria = pruned
                    } else {
                        proxy.scrollTo("song_list_top", anchor: .top)
                    }
                }
            }
            .appTabRootBackground()
            .background {
                if !AppRootTab.usesPhoneBar {
                    TabCrossfadeBridge(selectedTab: selectedTab)
                        .frame(width: 0, height: 0)
                }
            }
            .navigationTitle("\(store.serverRegion.shortName)曲库")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Menu {
                        Picker("游戏区服", selection: Binding(
                            get: { store.serverRegion },
                            set: { region in
                                Task { await store.switchServerRegion(region) }
                            }
                        )) {
                            ForEach(MaimaiConstants.ServerRegion.allCases) { region in
                                Text(region.displayName).tag(region)
                            }
                        }
                    } label: {
                        HStack(spacing: AppTheme.Space.xs) {
                            Text("\(store.serverRegion.shortName)曲库")
                                .font(AppTheme.Typography.songTitle)
                                .lineLimit(1)
                                .minimumScaleFactor(0.85)
                            Image(systemName: "chevron.down")
                                .font(AppTheme.Typography.caption2Bold)
                                .foregroundStyle(.secondary)
                        }
                        .foregroundStyle(.primary)
                        .padding(.horizontal, AppTheme.Space.s)
                        .padding(.vertical, AppTheme.Space.xs)
                        .contentShape(Rectangle())
                        .fixedSize(horizontal: true, vertical: false)
                    }
                    .buttonStyle(.plain)
                    .tint(.primary)
                    .accessibilityLabel("游戏区服，当前为\(store.serverRegion.shortName)，点按切换")
                }

                AppFavoriteToolbarContent(
                    isFavorite: criteria.onlyFavorites,
                    action: .filter(isActive: criteria.isActive),
                    onFavorite: {
                        isSearchFocused = false
                        withAnimation(.snappy(duration: 0.22)) {
                            criteria.onlyFavorites.toggle()
                        }
                    },
                    onAction: {
                        isSearchFocused = false
                        showFilterSheet = true
                    }
                )
            }
            .sheet(isPresented: $showFilterSheet) {
                SearchFilterSheet(criteria: $criteria)
            }
            .navigationDestination(for: SongData.self) { song in
                let index = displayed?.preferredChartIndex(for: song)
                SongDetailView(
                    song: song,
                    initialDifficulty: index.map { DifficultyType.from(genre: song.basicInfo.genre, index: $0) }
                )
            }
            .task(id: query) {
                guard let query, query != displayed?.query else { return }
                let matches = await query.results(in: songs)
                guard !Task.isCancelled, query == store.songFilterQuery(criteria) else { return }
                displayed = SongFilter.Snapshot(query: query, songs: matches)
            }
            .onDisappear {
                if !criteria.keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    store.addSearchHistory(criteria.keyword)
                }
                // 若键盘弹起时直接点进歌曲详情页，无动画收起焦点与最近搜索，避免返回时页面跳动
                if isSearchFocused || presentingSearch {
                    var transaction = Transaction()
                    transaction.disablesAnimations = true
                    withTransaction(transaction) {
                        isSearchFocused = false
                        presentingSearch = false
                    }
                }
            }
            .onChange(of: isSearchFocused) { _, focused in
                if !focused && presentingSearch { withAnimation(searchMotion) { presentingSearch = false } }
            }
        }
    }

    private func closeSearch() {
        if isSearchFocused { KeyboardDismiss.hide() }
        isSearchFocused = false
        withAnimation(searchMotion) { presentingSearch = false }
    }

    private var searchInputBar: some View {
        HStack(spacing: AppTheme.Space.s) {
            Image(systemName: "magnifyingglass")
                .font(AppTheme.Typography.rowTitle)
                .foregroundStyle(.secondary)

            TextField("搜索曲名、别名、谱师或 ID", text: $criteria.keyword)
                .textFieldStyle(.plain)
                .font(AppTheme.Typography.body)
                .focused($isSearchFocused)
                .submitLabel(.search)
                .onSubmit {
                    store.addSearchHistory(criteria.keyword)
                    closeSearch()
                }

            if !criteria.keyword.isEmpty {
                Button {
                    criteria.keyword = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(AppTheme.Typography.body)
                        .foregroundStyle(.secondary)
                        .frame(width: AppTheme.controlHitSize, height: AppTheme.controlHitSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("清除搜索词")
            }
        }
        .padding(.leading, AppTheme.Space.l)
        .padding(.trailing, criteria.keyword.isEmpty ? AppTheme.Space.l : AppTheme.Space.xs)
        .frame(minHeight: AppTheme.controlHitSize)
        .contentShape(Capsule())
        .onTapGesture {
            isSearchFocused = true
        }
        .appGlassCapsule()
    }

    private var searchHistoryCard: some View {
        AppCard(padding: AppTheme.compactCardPadding, useRaisedSurface: true) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack {
                    Text("最近搜索")
                        .font(AppTheme.Typography.inlineAction)
                        .foregroundStyle(.secondary)
                    Spacer()
                    AppInlineButton(title: "清空", tint: .secondary) {
                        withAnimation(.snappy(duration: 0.22)) {
                            store.clearSearchHistory()
                        }
                    }
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(store.searchHistory.prefix(12), id: \.self) { term in
                            FilterCapsuleChip(title: term, isSelected: false) {
                                criteria.keyword = term
                                store.addSearchHistory(term)
                                closeSearch()
                            }
                            .accessibilityLabel("搜索历史：\(term)")
                        }
                    }
                }
            }
        }
    }

    private func activeFilterSummaryCard(count: Int?) -> some View {
        AppCard(padding: AppTheme.compactCardPadding) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack {
                    Text(count.map { "共 \($0) 首曲目" } ?? "筛选中…")
                        .font(AppTheme.Typography.inlineAction)
                        .foregroundStyle(.secondary)
                    Spacer()
                    if criteria.isActive {
                        AppInlineButton(title: "清空筛选", icon: "arrow.counterclockwise") {
                            withAnimation(.snappy(duration: 0.22)) {
                                criteria = criteria.resettingFilters()
                            }
                        }
                    }
                }

                if criteria.isActive {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            if criteria.onlyFavorites {
                                filterBadge("仅看收藏", tint: AppTheme.favoritePink) {
                                    criteria.onlyFavorites = false
                                }
                            }
                            ForEach(ConstantChangeFilter.allCases) { filter in
                                if criteria.constantChangeFilters.contains(filter) {
                                    filterBadge("定数调整 · \(filter.title)", tint: filter.difficulty.color) {
                                        criteria.constantChangeFilters.remove(filter)
                                    }
                                }
                            }
                            if criteria.sortOption != .defaultDesc {
                                filterBadge(criteria.sortOption.rawValue) {
                                    criteria.sortOption = .defaultDesc
                                }
                            }
                            if criteria.useExactDS {
                                filterBadge(String(format: "定数 %.1f", criteria.exactDS)) {
                                    criteria.useExactDS = false
                                    criteria.selectedLevel = "ALL"
                                }
                            } else if criteria.selectedLevel != "ALL" {
                                filterBadge("等级 \(criteria.selectedLevel)") {
                                    criteria.selectedLevel = "ALL"
                                }
                            }
                            ForEach(Array(criteria.selectedGenres).sorted(), id: \.self) { genre in
                                filterBadge(genre, tint: MaimaiConstants.genreColors(for: genre).bg) {
                                    criteria.selectedGenres.remove(genre)
                                }
                            }
                            ForEach(Array(criteria.selectedVersions).sorted(), id: \.self) { ver in
                                filterBadge(ver) {
                                    criteria.selectedVersions.remove(ver)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func filterBadge(
        _ text: String,
        tint: Color = AppTheme.accent,
        onRemove: @escaping () -> Void
    ) -> some View {
        AppCapsuleLabel(text: text, tint: tint, style: .filter) {
            withAnimation(.snappy(duration: 0.22)) {
                onRemove()
            }
        }
    }
}

private struct SongRowView: View {
    let song: SongData
    let isFavorite: Bool

    var body: some View {
        AppCard(padding: AppTheme.compactCardPadding) {
            HStack(alignment: .center, spacing: AppTheme.Space.m) {
                SongCoverBadgeView(
                    song: song,
                    size: .list
                )

                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .top, spacing: 6) {
                        Text(song.title)
                            .font(AppTheme.Typography.songRowTitle)
                            .foregroundStyle(.primary)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)

                        if isFavorite {
                            AppFavoriteIcon(isFavorite: true, inline: true)
                                .padding(.top, 3)
                                .accessibilityLabel("已收藏")
                        }

                        Spacer(minLength: 4)

                        ChartTypeBadge(isDX: song.isDX)
                            .padding(.top, 2)
                    }
                    .padding(.bottom, 5)

                    GenreCapsuleTag(genre: song.basicInfo.genre)
                        .padding(.bottom, 7)

                    FlowLayout(spacing: 5, lineSpacing: 4) {
                        ForEach(song.resolvedCharts) { chart in
                            DifficultyLevelBadge(
                                difficulty: chart.difficulty,
                                text: song.isUtage ? chart.level : String(format: "%.1f", chart.ds)
                            )
                        }
                    }
                }
            }
        }
    }
}
