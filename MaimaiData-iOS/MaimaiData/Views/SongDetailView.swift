import SwiftUI
import UIKit

struct SongDetailView: View {
    private enum DetailTab: Int, CaseIterable {
        case overview = 0
        case rating = 1
        case tolerance = 2

        var title: String {
            switch self {
            case .overview: return "谱面概览"
            case .rating: return "Rating与推分"
            case .tolerance: return "容错参考"
            }
        }
    }

    @Environment(DataStore.self) private var store
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.appSurfaceLevel) private var surfaceLevel

    @State private var currentSong: SongData
    @State private var selectedChartIndex: Int
    @State private var showCoverZoom = false
    @State private var songCardPreview: SongCardPreviewModel?
    @State private var toast = ToastState()
    @State private var copyTrigger = 0
    @State private var ambientCover: (song: SongData, image: UIImage)?

    init(song: SongData, initialDifficulty: DifficultyType? = nil) {
        _currentSong = State(initialValue: song)
        let reversed = Array(song.resolvedCharts.reversed())
        if let initialDifficulty,
           let matched = reversed.firstIndex(where: { $0.difficulty == initialDifficulty }) {
            _selectedChartIndex = State(initialValue: matched)
        } else {
            _selectedChartIndex = State(initialValue: 0)
        }
    }

    private var chartsDesc: [ResolvedChart] {
        Array(currentSong.resolvedCharts.reversed())
    }

    var body: some View {
        let isFav = store.isFavorite(currentSong)

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                headerCard
                    .padding(.horizontal, AppTheme.pagePadding)

                if !chartsDesc.isEmpty {
                    difficultyPicker
                        .padding(.horizontal, AppTheme.pagePadding)

                    let currentIndex = min(selectedChartIndex, chartsDesc.count - 1)
                    let chart = chartsDesc[currentIndex]

                    if currentSong.isUtage {
                        overviewSection(chart: chart)
                            .padding(.horizontal, AppTheme.pagePadding)
                    } else {
                        AppSegmentedPager(
                            pages: DetailTab.allCases,
                            accessibilityTitle: "详情分区",
                            horizontalPadding: AppTheme.pagePadding,
                            title: \.title
                        ) { tab in
                            tabContent(tab, chart: chart)
                        }
                    }
                }
            }
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("曲目详情")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    store.toggleFavorite(currentSong)
                } label: {
                    Image(systemName: isFav ? "heart.fill" : "heart")
                        .foregroundStyle(isFav ? AppTheme.favoritePink : .primary)
                        .symbolEffect(.bounce, value: isFav)
                }
                .sensoryFeedback(.impact(weight: .light), trigger: isFav)
                .accessibilityLabel(isFav ? "取消收藏" : "收藏歌曲")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    openSongCardPreview()
                } label: {
                    Image(systemName: "square.and.arrow.up")
                }
                .accessibilityLabel("分享曲目卡片")
            }
        }
        .sensoryFeedback(.selection, trigger: selectedChartIndex)
        .sensoryFeedback(.selection, trigger: currentSong.id)
        .sensoryFeedback(.success, trigger: copyTrigger)
        .statusToast(toast)
        .fullScreenCover(isPresented: $showCoverZoom) {
            CoverZoomView(song: currentSong)
        }
        .fullScreenCover(item: $songCardPreview) { model in
            SongCardPreviewView(model: model)
        }
        .onChange(of: store.catalogRevision) { _, _ in
            if let refreshed = store.song(forId: currentSong.id) {
                currentSong = refreshed
            } else if let refreshed = store.songs.first(where: {
                $0.title == currentSong.title &&
                $0.basicInfo.genre == currentSong.basicInfo.genre &&
                $0.type == currentSong.type
            }) {
                currentSong = refreshed
            }
        }
    }

    // MARK: - Share Card Entry

    private func openSongCardPreview() {
        let song = currentSong
        var fitDiffs: [Int: Double] = [:]
        if !song.isUtage, song.numericId > 0, let entries = store.chartStats[song.numericId] {
            for (idx, entry) in entries.enumerated() {
                if let fit = entry.fitDiff {
                    fitDiffs[idx] = fit
                }
            }
        }
        let initialChartIndex = chartsDesc.isEmpty
            ? (song.resolvedCharts.last?.index ?? 0)
            : chartsDesc[min(selectedChartIndex, chartsDesc.count - 1)].index
        // Always pass the original full-resolution cached cover — never the downscaled ambient blur!
        let preloadedCover = CoverImageCache.shared.cachedMemoryImage(for: song)
        let model = SongCardPreviewModel(
            song: song,
            initialChartIndex: initialChartIndex,
            region: store.serverRegion,
            fitDiffsByIndex: fitDiffs,
            preloadedCover: preloadedCover
        )
        songCardPreview = model
    }

    private func difficultyLongName(_ difficulty: DifficultyType) -> String {
        switch difficulty {
        case .basic: return "BASIC"
        case .advanced: return "ADVANCED"
        case .expert: return "EXPERT"
        case .master: return "MASTER"
        case .remaster: return "RE:MASTER"
        case .utage: return "宴会場"
        case .utagePlayer2: return "宴会場 2P"
        case .unknown: return "?"
        }
    }

    // MARK: - Hero Header Card

    private var headerCard: some View {
        let song = currentSong
        let counterpart = store.counterpartSong(for: song)
        let genre = MaimaiConstants.genreColors(for: song.basicInfo.genre).bg
        let isDark = colorScheme == .dark
        let surface = AppTheme.cardSurfaceColor(isDark: isDark, surfaceLevel: surfaceLevel)
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)
        let bpm = song.basicInfo.bpm > 0 ? "\(song.basicInfo.bpm)" : "—"
        let category = MaimaiConstants.shortGenreDisplayName(for: song.basicInfo.genre)
        let id = song.numericId > 0 ? song.id : nil

        return VStack(alignment: .leading, spacing: AppTheme.cardPadding) {
            HStack(spacing: AppTheme.Space.m) {
                Button { showCoverZoom = true } label: {
                    SongCoverBadgeView(
                        song: song,
                        size: .hero,
                        showCornerTypeBadge: true,
                        onAmbientCover: { ambientCover = (song, $0) }
                    )
                }
                .buttonStyle(.plain)
                .accessibilityLabel("放大查看《\(song.title)》封面")

                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    if let counterpart {
                        counterpartSwitchBadge(to: counterpart)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                    }
                    Text(song.title)
                        .font(AppTheme.Typography.detailHeroTitle)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                        .modifier(CopyableContextModifier(value: song.title, label: "歌曲名", onCopy: copyText))
                    Text(song.basicInfo.artist)
                        .font(AppTheme.Typography.body)
                        .foregroundStyle(AppTheme.heroSecondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                        .modifier(CopyableContextModifier(value: song.basicInfo.artist, label: "曲师", onCopy: copyText))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            HStack(spacing: 0) {
                SongHeroMetadataColumn(title: "BPM", value: bpm)
                AppInsetColumnDivider(verticalPadding: AppTheme.Space.s)
                SongHeroMetadataColumn(title: "歌曲分类", value: category, isNumeric: false)
                AppInsetColumnDivider(verticalPadding: AppTheme.Space.s)
                SongHeroMetadataColumn(title: "歌曲 ID", value: id ?? "—")
                    .modifier(CopyableContextModifier(value: id, label: "歌曲 ID", onCopy: copyText))
            }
            .fixedSize(horizontal: false, vertical: true)
            .background(
                surface.opacity(isDark ? 0.55 : 0.58),
                in: RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous)
            )
        }
        .padding(AppTheme.cardPadding)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            ZStack {
                surface
                if let ambientCover, ambientCover.song.id == song.id,
                   ambientCover.song.remoteCoverName == song.remoteCoverName,
                   ambientCover.song.preferRemoteCover == song.preferRemoteCover {
                    GeometryReader { geometry in
                        Image(uiImage: ambientCover.image)
                            .resizable()
                            .interpolation(.high)
                            .scaledToFill()
                            .frame(width: geometry.size.width, height: geometry.size.height)
                            .clipped()
                    }
                    .opacity(0.35)
                    .accessibilityHidden(true)
                }
                LinearGradient(
                    colors: [genre.opacity(isDark ? 0.35 : 0.22), genre.opacity(0)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                LinearGradient(colors: [surface.opacity(0), surface.opacity(0.7)], startPoint: .leading, endPoint: .trailing)
            }
            .clipShape(shape)
        }
        .overlay {
            shape.strokeBorder(isDark ? AppTheme.Palette.cardBorderDark : AppTheme.Palette.cardBorderLight, lineWidth: 1)
                .allowsHitTesting(false)
        }
    }

    private func counterpartSwitchBadge(to counterpart: SongData) -> some View {
        Button {
            let activeDiff = chartsDesc[safe: min(selectedChartIndex, max(0, chartsDesc.count - 1))]?.difficulty
            let nextReversed = Array(counterpart.resolvedCharts.reversed())
            let nextIdx = activeDiff.flatMap { diff in
                nextReversed.firstIndex(where: { $0.difficulty == diff })
            } ?? 0
            withAnimation(.snappy(duration: 0.25)) {
                currentSong = counterpart
                selectedChartIndex = nextIdx
            }
        } label: {
            HStack(spacing: 3) {
                Image(systemName: "arrow.left.arrow.right")
                    .font(AppTheme.Typography.caption2)
                Text(counterpart.isDX ? "DX" : "标准")
                    .font(AppTheme.Typography.caption2Semibold)
            }
            .foregroundStyle(AppTheme.accentText)
            .padding(.horizontal, AppTheme.Space.s)
            .padding(.vertical, 3)
            .background(AppTheme.accent.opacity(0.12), in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(counterpart.isDX ? "切换至 DX 谱面" : "切换至标准谱面")
    }

    // MARK: - Difficulty Switcher

    private var difficultyPicker: some View {
        HStack(spacing: AppTheme.Space.s) {
            ForEach(Array(chartsDesc.enumerated()), id: \.element.id) { idx, chart in
                let isSelected = idx == min(selectedChartIndex, chartsDesc.count - 1)
                let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous)
                let style = DifficultyBadgeAppearance(
                    difficulty: chart.difficulty, isDark: colorScheme == .dark, isSelected: isSelected, isSwitcher: true
                )
                Button {
                    withAnimation(.snappy(duration: 0.25)) {
                        selectedChartIndex = idx
                    }
                } label: {
                    let badgeTitle = currentSong.isUtage
                        ? (chart.kanji ?? chart.difficulty.shortName)
                        : chart.difficulty.shortName
                    VStack(spacing: 2) {
                        Text(badgeTitle)
                            .font(AppTheme.Typography.captionBold)
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                        Text(chart.level)
                            .font(AppTheme.Typography.badge)
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                    }
                    .padding(.horizontal, AppTheme.Space.xs)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 9)
                    .background(style.fill, in: shape)
                    .foregroundStyle(style.foreground)
                    .overlay {
                        if let border = style.border {
                            shape.strokeBorder(border, lineWidth: 1)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(currentSong.isUtage ? (chart.kanji ?? chart.difficulty.shortName) : chart.difficulty.shortName)，等级 \(chart.level)")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .appDenseDynamicType()
    }

    // MARK: - Segmented Tab Content

    @ViewBuilder
    private func tabContent(_ tab: DetailTab, chart: ResolvedChart) -> some View {
        switch tab {
        case .overview:
            overviewSection(chart: chart)
        case .rating:
            ratingSection(chart: chart)
        case .tolerance:
            if let metrics = chart.toleranceMetrics {
                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                    ChartToleranceCard(
                        metrics: metrics,
                        finaleTheoreticalMax: chart.finaleTheoreticalMax(isDX: currentSong.isDX),
                        tintColor: MaimaiConstants.genreTextColor(for: currentSong.basicInfo.genre)
                    )

                    Text("Tap 包含 Tap 与 Touch，Hold 包含 Hold 与 Touch Hold")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, AppTheme.Space.m)
                }
            } else {
                AppSectionCard(title: "容错扣分参考") {
                    Text("当前谱面暂无物量数据")
                        .font(AppTheme.Typography.body)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }

    // MARK: - Tab 1: Overview (Chart Info + Notes + Aliases)

    private func overviewSection(chart: ResolvedChart) -> some View {
        let record = store.record(forSongId: currentSong.numericId, difficultyIndex: chart.recordLevelIndex)
        let fitDiff = (!currentSong.isUtage && currentSong.numericId > 0)
            ? store.chartStats[currentSong.numericId]?[safe: chart.index]?.fitDiff
            : nil
        let versionInfo = MaimaiConstants.activeServerVersionDisplay(
            for: currentSong.basicInfo,
            region: store.serverRegion
        )
        let dsTileTitle: String = {
            guard let old = chart.oldDs else { return "谱面定数" }
            return String(format: "定数 (旧%.1f)", old)
        }()
        let titleKey = currentSong.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let aliases = (currentSong.alias ?? [])
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && $0.lowercased() != titleKey }

        return VStack(spacing: AppTheme.cardSpacing) {
            AppSectionCard(title: "谱面信息") {
                VStack(spacing: AppTheme.itemSpacing) {
                    AppMetricStrip(metrics: [
                        AppMetric(title: dsTileTitle, highlight: true) {
                            dsText(chart: chart)
                        },
                        AppMetric(title: "水鱼拟合定数", value: fitDiff.map { String(format: "%.2f", $0) } ?? "—"),
                        AppMetric(title: "收录版本") {
                            if let asset = versionInfo.asset {
                                Image(asset)
                                    .resizable()
                                    .scaledToFit()
                                    .frame(maxWidth: 88, maxHeight: 28)
                                    .accessibilityLabel(versionInfo.fallback)
                            } else {
                                Text(versionInfo.fallback)
                                    .font(AppTheme.Typography.inlineAction)
                                    .foregroundStyle(.primary)
                                    .multilineTextAlignment(.center)
                                    .lineLimit(2)
                                    .minimumScaleFactor(0.75)
                            }
                        }
                    ], valueSlotHeight: 28)

                    let hasCharter = !chart.charter.isEmpty && chart.charter != "-"
                    if currentSong.isUtage && !hasCharter {
                        AppInsetGroup {
                            detailRow("我的成绩") {
                                recordSummary(record)
                            }
                        }
                    } else {
                        let displayCharter = hasCharter ? chart.charter : "—"
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                detailRow("谱面作者") {
                                    Text(displayCharter)
                                        .font(AppTheme.Typography.rowTitle)
                                        .multilineTextAlignment(.trailing)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                .modifier(
                                    CopyableContextModifier(
                                        value: hasCharter ? chart.charter : nil,
                                        label: "谱面作者",
                                        onCopy: copyText
                                    )
                                )

                                AppInsetDivider()

                                detailRow("我的成绩") {
                                    recordSummary(record)
                                }
                            }
                        }
                    }

                }
            }

            if currentSong.isUtage, (chart.charter.isEmpty || chart.charter == "-") {
                let desc = currentSong.comment.flatMap { $0.isEmpty ? nil : $0 }
                AppSectionCard(title: "谱面说明") {
                    Text(desc ?? "暂无说明")
                        .font(AppTheme.Typography.rowTitle)
                        .foregroundStyle(desc == nil ? .secondary : .primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .contentShape(Rectangle())
                        .modifier(CopyableContextModifier(value: desc, label: "谱面说明", onCopy: copyText))
                }
            }

            if !currentSong.isUtage {
                ChartNotesBarCard(chart: chart)
            }

            if !aliases.isEmpty {
                AppSectionCard(title: "歌曲别名") {
                    FlowLayout(spacing: 6, lineSpacing: 6) {
                        ForEach(aliases, id: \.self) { alias in
                            GenreCapsuleTag(
                                genre: currentSong.basicInfo.genre,
                                text: alias,
                                style: .regular
                            )
                            .modifier(CopyableContextModifier(value: alias, label: "别名", onCopy: copyText))
                        }
                    }
                }
            }
        }
    }

    // MARK: - Tab 2: Push Planner Card (top) + Rating Tier Table (bottom)

    @ViewBuilder
    private func ratingSection(chart: ResolvedChart) -> some View {
        if currentSong.isUtage || chart.ds <= 0 {
            AppSectionCard(title: "分段 Rating 对照") {
                Text("宴会场谱面不计入 Rating")
                    .font(AppTheme.Typography.body)
                    .foregroundStyle(.secondary)
            }
        } else {
            let eligibleCharts = ScoreRecommender.planEligibleCharts(for: currentSong)
            let record = store.record(forSongId: currentSong.numericId, difficultyIndex: chart.index)
            let showB50 = store.isLoggedIn
            let baseline = showB50 ? store.b50BaselineRating(forSong: currentSong, difficultyIndex: chart.index) : nil
            let rows = RatingCalculator.buildTierRows(
                ds: chart.ds,
                currentAchievement: record?.achievements,
                currentIsAP: record?.isAllPerfect == true,
                b50BaselineRating: baseline,
                includeAPBonusRow: store.serverRegion.usesAPBonus
            )

            VStack(spacing: AppTheme.cardSpacing) {
                if !eligibleCharts.isEmpty {
                    pushPlannerCard(eligibleCharts: eligibleCharts)
                }

                AppSectionCard(title: "分段 Rating 对照") {
                    AppCapsuleLabel(text: String(format: "定数 %.1f", chart.ds))
                } content: {
                    RatingTierTable(
                        rows: rows,
                        showB50Column: showB50,
                        region: store.serverRegion
                    )
                }
            }
        }
    }

    @ViewBuilder
    private func pushPlannerCard(eligibleCharts: [ResolvedChart]) -> some View {
        let potential: PushPotential? = store.isLoggedIn
            ? ScoreRecommender.pushPotential(for: currentSong, records: store.records, best50: store.best50Summary)
            : nil

        AppSectionCard(title: "推分规划") {
            if store.isLoadingLocalData {
                HStack(spacing: AppTheme.Space.s) {
                    ProgressView()
                        .controlSize(.small)
                    Text("读取成绩中…")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .center)
                .padding(.vertical, AppTheme.Space.s)
            } else if !store.isLoggedIn {
                let ordered = eligibleCharts.sorted { $0.index > $1.index }
                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            ForEach(Array(ordered.enumerated()), id: \.element.index) { idx, item in
                                if idx > 0 { AppInsetDivider() }
                                planHeaderRow(chart: item, isRecommended: false)
                                    .padding(.vertical, AppTheme.Space.s)
                            }
                        }
                    }
                    Text("绑定档案后显示加分空间")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            } else if let potential {
                // Fixed descending difficulty order: Re:MAS -> MAS -> EXP
                let pushableOrdered = potential.pushable.sorted { $0.chart.index > $1.chart.index }
                let markedNoGain = potential.charts
                    .filter { item in
                        !item.isPushable &&
                            store.recommendPlanStatus(songId: currentSong.numericId, difficultyIndex: item.chart.index) != .none
                    }
                    .sorted { $0.chart.index > $1.chart.index }

                VStack(alignment: .leading, spacing: AppTheme.itemSpacing) {
                    if pushableOrdered.isEmpty {
                        Text("推至 SSS+ 暂无加分")
                            .font(AppTheme.Typography.body)
                            .foregroundStyle(.secondary)
                    } else {
                        let showRecommendTag = pushableOrdered.count > 1
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                ForEach(Array(pushableOrdered.enumerated()), id: \.element.chart.index) { idx, item in
                                    if idx > 0 { AppInsetDivider() }
                                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                                        planHeaderRow(
                                            chart: item.chart,
                                            isRecommended: showRecommendTag && item.chart.index == potential.recommendedChartIndex
                                        )
                                        compactGainStrip(tiers: Array(item.tiers.prefix(3)))
                                    }
                                    .padding(.vertical, AppTheme.itemSpacing)
                                }
                            }
                        }

                        if pushableOrdered.count > 1 {
                            Text("各难度加分单独计算，不直接叠加")
                                .font(AppTheme.Typography.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    if !markedNoGain.isEmpty {
                        if !pushableOrdered.isEmpty {
                            Text("已标记")
                                .font(AppTheme.Typography.captionBold)
                                .foregroundStyle(.secondary)
                        }
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                ForEach(Array(markedNoGain.enumerated()), id: \.element.chart.index) { idx, item in
                                    if idx > 0 { AppInsetDivider() }
                                    markedNoGainInlineRow(chart: item.chart)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func planHeaderRow(
        chart: ResolvedChart,
        isRecommended: Bool
    ) -> some View {
        let status = store.recommendPlanStatus(songId: currentSong.numericId, difficultyIndex: chart.index)
        let isPinned = status == .pinned
        let isExcluded = status == .excluded
        let shortLabel = "\(chart.difficulty.shortName) \(String(format: "%.1f", chart.ds))"
        let longLabel = "\(difficultyLongName(chart.difficulty)) \(String(format: "%.1f", chart.ds))"

        return HStack(spacing: AppTheme.Space.xs) {
            DifficultyLevelBadge(difficulty: chart.difficulty, text: shortLabel)
            if isRecommended {
                AppCapsuleLabel(text: "推荐", tint: AppTheme.Palette.deltaDown, style: .compact)
            }
            Spacer(minLength: AppTheme.Space.xs)
            AppInlineButton(
                title: isPinned ? "已规划" : "加入规划",
                icon: isPinned ? "bookmark.fill" : "bookmark",
                tint: AppTheme.accent,
                isSolidActive: isPinned
            ) {
                store.toggleRecommendPinned(songId: currentSong.numericId, difficultyIndex: chart.index)
                toast.show(isPinned ? "已将 \(longLabel) 移出规划清单" : "已将 \(longLabel) 加入规划清单")
            }
            AppInlineButton(
                title: isExcluded ? "恢复" : "排除",
                icon: isExcluded ? "eye" : "eye.slash",
                tint: isExcluded ? AppTheme.accent : AppTheme.destructive
            ) {
                store.toggleRecommendExcluded(songId: currentSong.numericId, difficultyIndex: chart.index)
                toast.show(isExcluded ? "已恢复 \(longLabel) 的推荐" : "已将 \(longLabel) 移入排除列表")
            }
        }
    }

    private func compactGainStrip(tiers: [RatingGainTier]) -> some View {
        let maxVisibleGain = tiers.map(\.gain).max() ?? 0
        return AppMetricStrip(
            metrics: tiers.map { tier in
                AppMetric(
                    title: tier.label,
                    value: "+\(tier.gain)",
                    highlight: tier.gain == maxVisibleGain
                )
            }
        )
    }

    private func markedNoGainInlineRow(chart: ResolvedChart) -> some View {
        let status = store.recommendPlanStatus(songId: currentSong.numericId, difficultyIndex: chart.index)
        let shortLabel = "\(chart.difficulty.shortName) \(String(format: "%.1f", chart.ds))"
        let longLabel = "\(difficultyLongName(chart.difficulty)) \(String(format: "%.1f", chart.ds))"

        return HStack(spacing: AppTheme.Space.s) {
            DifficultyLevelBadge(difficulty: chart.difficulty, text: shortLabel)
            Spacer(minLength: 0)
            if status == .pinned {
                AppInlineButton(title: "移出规划", icon: "bookmark.slash", isNeutral: true) {
                    store.toggleRecommendPinned(songId: currentSong.numericId, difficultyIndex: chart.index)
                    toast.show("已将 \(longLabel) 移出规划清单")
                }
            } else if status == .excluded {
                AppInlineButton(title: "恢复推荐", icon: "eye", tint: AppTheme.accent) {
                    store.toggleRecommendExcluded(songId: currentSong.numericId, difficultyIndex: chart.index)
                    toast.show("已恢复 \(longLabel) 的推荐")
                }
            }
        }
        .padding(.vertical, AppTheme.Space.s)
    }

    // MARK: - Helpers

    private func detailRow<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(alignment: .center, spacing: AppTheme.Space.m) {
            Text(title)
                .font(AppTheme.Typography.inlineAction)
                .foregroundStyle(.secondary)
            Spacer(minLength: AppTheme.Space.m)
            content()
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .frame(maxWidth: .infinity, minHeight: 42)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private func recordSummary(_ record: ProberRecord?) -> some View {
        if let record {
            HStack(spacing: AppTheme.Space.s) {
                Text(String(format: "%.4f%%", record.achievements))
                    .font(AppTheme.Typography.rowMetric)
                    .contentTransition(.numericText())
                RecordStatusBadges(record: record, size: .regular, region: store.serverRegion)
            }
        } else {
            Text("暂无成绩")
                .font(AppTheme.Typography.body)
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private func dsText(chart: ResolvedChart) -> some View {
        if let old = chart.oldDs {
            let isUp = old < chart.ds
            let deltaColor: Color = isUp ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown
            Text(String(format: "%.1f", chart.ds))
                .font(AppTheme.Typography.sectionMetric)
                .foregroundStyle(deltaColor)
                .multilineTextAlignment(.center)
                .lineLimit(1)
                .contentTransition(.numericText())
                .overlay(alignment: .trailing) {
                    Text(isUp ? "↑" : "↓")
                        .font(AppTheme.Typography.captionBold)
                        .foregroundStyle(deltaColor)
                        .offset(x: 11)
                }
        } else {
            Text(String(format: "%.1f", chart.ds))
                .font(AppTheme.Typography.sectionMetric)
                .foregroundStyle(AppTheme.accentText)
                .multilineTextAlignment(.center)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .contentTransition(.numericText())
        }
    }

    private func copyText(_ value: String, label: String) {
        guard !value.isEmpty else { return }
        UIPasteboard.general.string = value
        copyTrigger += 1
        toast.show("已复制\(label)：\(value)")
    }
}

private struct SongHeroMetadataColumn: View {
    let title: String
    let value: String
    var isNumeric = true

    var body: some View {
        VStack(spacing: AppTheme.Space.xs) {
            Text(title)
                .font(AppTheme.Typography.caption2Semibold)
                .foregroundStyle(AppTheme.heroSecondaryText)
            Text(value)
                .font(isNumeric ? AppTheme.Typography.rowMetric : AppTheme.Typography.rowTitle)
                .foregroundStyle(.primary)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.75)
        .padding(.horizontal, AppTheme.Space.xs)
        .padding(.vertical, AppTheme.Space.s)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

private struct ChartNotesBarCard: View {
    let chart: ResolvedChart

    var body: some View {
        let total = chart.totalNotes
        let rows: [(label: String, value: Int, color: Color)] = [
            ("Tap", chart.tap, AppTheme.Palette.noteTap),
            ("Hold", chart.hold, AppTheme.Palette.noteHold),
            ("Slide", chart.slide, AppTheme.Palette.noteSlide),
            ("Touch", chart.touch, AppTheme.Palette.noteTouch),
            ("Break", chart.breakCount, AppTheme.Palette.noteBreak)
        ]

        AppSectionCard(
            title: "物量分布",
            subtitle: "各类型音符占本谱面总物量比例"
        ) {
            Text("共 \(chart.totalNotes) Notes")
                .font(AppTheme.Typography.captionMeta)
                .foregroundStyle(.secondary)
                .contentTransition(.numericText())
        } content: {
            VStack(spacing: AppTheme.Space.s) {
                ForEach(rows, id: \.label) { item in
                    let ratio = total > 0 ? min(max(CGFloat(item.value) / CGFloat(total), 0), 1) : 0
                    HStack(spacing: AppTheme.Space.s) {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(item.color)
                                .frame(width: 7, height: 7)
                            Text(item.label)
                                .font(AppTheme.Typography.captionMeta)
                                .foregroundStyle(.secondary)
                                .frame(width: 40, alignment: .leading)
                        }
                        .frame(width: 53, alignment: .leading)

                        GeometryReader { geo in
                            let barW = item.value == 0 ? 0 : max(6, geo.size.width * ratio)
                            ZStack(alignment: .leading) {
                                Capsule()
                                    .fill(Color.primary.opacity(0.07))
                                Capsule()
                                    .fill(item.color)
                                    .frame(width: barW)
                                    .animation(.snappy(duration: 0.28), value: barW)
                            }
                        }
                        .frame(height: 10)

                        Text("\(item.value)")
                            .font(AppTheme.Typography.captionMeta)
                            .foregroundStyle(.primary)
                            .contentTransition(.numericText())
                            .frame(width: 40, alignment: .trailing)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(item.label) \(item.value) 个")
                }
            }
        }
    }
}

private struct ChartToleranceCard: View {
    let metrics: ResolvedChart.ToleranceMetrics
    let finaleTheoreticalMax: Double?
    let tintColor: Color

    var body: some View {
        AppSectionCard(
            title: "容错扣分参考",
            subtitle: "各判定单项损失达成率"
        ) {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                AppInsetGroup(style: .filled) {
                    VStack(spacing: 0) {
                        toleranceRow("音符", values: ["Great", "Good", "Miss"], isHeader: true)
                        AppInsetDivider()
                        toleranceRow("Tap", values: [pct(metrics.tapGreat), pct(metrics.tapGood), pct(metrics.tapMiss)])
                        AppInsetDivider()
                        toleranceRow("Hold", values: [pct(metrics.holdGreat), pct(metrics.holdGood), pct(metrics.holdMiss)])
                        AppInsetDivider()
                        toleranceRow("Slide", values: [pct(metrics.slideGreat), pct(metrics.slideGood), pct(metrics.slideMiss)])
                    }
                }

                if let p50 = metrics.breakPerfect50,
                   let p100 = metrics.breakPerfect100,
                   let g4x = metrics.breakGreat4x,
                   let g3x = metrics.breakGreat3x,
                   let g25x = metrics.breakGreat25x,
                   let bGood = metrics.breakGood,
                   let bMiss = metrics.breakMiss {
                    Text("Break（绝赞）单项扣分")
                        .font(AppTheme.Typography.inlineAction)
                        .foregroundStyle(.secondary)
                        .padding(.top, 2)

                    AppInsetGroup(style: .filled) {
                        VStack(spacing: 0) {
                            breakRow {
                                breakCell(label: "Perfect", badge: "-50", value: pct(p50), tint: AppTheme.Palette.judgePerfect)
                                AppInsetColumnDivider()
                                breakCell(label: "Perfect", badge: "-100", value: pct(p100), tint: AppTheme.Palette.judgePerfect)
                            }
                            AppInsetDivider()
                            breakRow {
                                breakCell(label: "Great", badge: "4x", value: pct(g4x), tint: AppTheme.Palette.judgeGreat)
                                AppInsetColumnDivider()
                                breakCell(label: "Great", badge: "3x", value: pct(g3x), tint: AppTheme.Palette.judgeGreat)
                                AppInsetColumnDivider()
                                breakCell(label: "Great", badge: "2.5x", value: pct(g25x), tint: AppTheme.Palette.judgeGreat)
                            }
                            AppInsetDivider()
                            breakRow {
                                breakCell(label: "Good", value: pct(bGood))
                                AppInsetColumnDivider()
                                breakCell(label: "Miss", value: pct(bMiss))
                            }
                        }
                    }
                }

                if let finaleMax = finaleTheoreticalMax {
                    HStack(spacing: 6) {
                        Image(systemName: "sparkles")
                            .font(AppTheme.Typography.caption2)
                        Text(String(format: "FiNALE 旧框理论值（全 2600）：%.2f%%", finaleMax))
                            .font(AppTheme.Typography.captionMeta)
                    }
                    .foregroundStyle(tintColor)
                    .padding(.top, 2)
                }
            }
        }
    }

    private func breakRow<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 0, content: content)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func breakCell(
        label: String,
        badge: String? = nil,
        value: String,
        tint: Color = .secondary
    ) -> some View {
        VStack(spacing: AppTheme.Space.xs) {
            HStack(spacing: AppTheme.Space.xs) {
                Text(label)
                    .font(AppTheme.Typography.caption2Bold)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                if let badge {
                    AppCapsuleLabel(text: badge, tint: tint, style: .compact)
                }
            }
            Text("-\(value)")
                .font(AppTheme.Typography.captionMeta)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .contentTransition(.numericText())
        }
        .padding(.horizontal, AppTheme.Space.xs)
        .padding(.vertical, AppTheme.itemSpacing)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    private func toleranceRow(
        _ label: String,
        values: [String],
        isHeader: Bool = false
    ) -> some View {
        HStack(spacing: AppTheme.Space.s) {
            Text(label)
                .foregroundStyle(isHeader ? .secondary : .primary)
                .frame(width: 48, alignment: .center)
            ForEach(values, id: \.self) { value in
                Text(isHeader ? value : "-\(value)")
                    .foregroundStyle(isHeader ? .secondary : .primary)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .minimumScaleFactor(0.85)
                    .contentTransition(.numericText())
            }
        }
        .font(isHeader ? AppTheme.Typography.captionBold : AppTheme.Typography.captionMono)
        .padding(.horizontal, AppTheme.Space.m)
        .padding(.vertical, 9)
        .accessibilityElement(children: .combine)
    }

    private func pct(_ ratio: Double) -> String {
        String(format: "%.4f%%", ratio * 100)
    }
}

@MainActor
@Observable
private final class SongCardPreviewModel: Identifiable {
    let id = UUID()
    let song: SongData
    let region: MaimaiConstants.ServerRegion
    let fitDiffsByIndex: [Int: Double]

    var selectedChartIndex: Int
    var image: UIImage?
    var cachedCover: UIImage?
    var notice: String?
    var isRendering: Bool = true

    init(
        song: SongData,
        initialChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        fitDiffsByIndex: [Int: Double],
        preloadedCover: UIImage?
    ) {
        self.song = song
        self.selectedChartIndex = initialChartIndex
        self.region = region
        self.fitDiffsByIndex = fitDiffsByIndex
        self.cachedCover = preloadedCover
    }

    func renderCard() async {
        isRendering = true
        let result = await SongCardRenderer.render(
            song: song,
            selectedChartIndex: selectedChartIndex,
            region: region,
            fitDiffsByIndex: fitDiffsByIndex,
            preloadedCover: cachedCover
        )
        guard !Task.isCancelled else { return }
        if let cover = result.coverImage {
            cachedCover = cover
        }
        image = result.image
        if result.usedFallbackCover && notice == nil {
            notice = "封面加载超时，已使用占位图"
        }
        isRendering = false
    }
}

private struct SongCardPreviewView: View {
    @Bindable var model: SongCardPreviewModel

    private var chartsDesc: [ResolvedChart] {
        Array(model.song.resolvedCharts.reversed())
    }

    var body: some View {
        let activeChart = SongCardRenderer.resolvedSelectedChart(for: model.song, preferredIndex: model.selectedChartIndex)
        let suffix = activeChart.map { "_\($0.difficulty.shortName)" } ?? ""

        PhotoPreviewScaffold(
            title: "分享曲目卡片",
            image: model.image,
            imagePadding: AppTheme.Space.m,
            accessibilityLabel: "\(model.song.title) 曲目卡片，可双击或双指缩放",
            shareAccessibilityLabel: "分享曲目卡片",
            saveAccessibilityLabel: "保存曲目卡片到相册",
            fileNamePrefix: "ReMaiData_Song_\(model.song.id)\(suffix)",
            notice: model.notice
        ) {
            VStack(spacing: AppTheme.Space.m) {
                ProgressView()
                    .tint(.white)
                Text("正在生成曲目卡片…")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.white.opacity(0.75))
            }
        } bottomAccessory: {
            if chartsDesc.count > 1 {
                HStack(spacing: AppTheme.Space.xs) {
                    ForEach(chartsDesc, id: \.index) { chart in
                        let isSelected = chart.index == model.selectedChartIndex
                        let style = DifficultyBadgeAppearance(
                            difficulty: chart.difficulty,
                            isDark: true,
                            isSelected: isSelected,
                            isSwitcher: true
                        )
                        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous)
                        let label = model.song.isUtage
                            ? (chart.kanji ?? chart.difficulty.shortName)
                            : chart.difficulty.shortName
                        Button {
                            guard !model.isRendering, model.selectedChartIndex != chart.index else { return }
                            model.selectedChartIndex = chart.index
                        } label: {
                            VStack(spacing: 2) {
                                Text(label)
                                    .font(AppTheme.Typography.caption2Bold)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.75)
                                Text(chart.level)
                                    .font(AppTheme.Typography.caption2)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.75)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 7)
                            .padding(.horizontal, 4)
                            .background(style.fill, in: shape)
                            .foregroundStyle(style.foreground)
                            .overlay {
                                if let border = style.border {
                                    shape.strokeBorder(border, lineWidth: 1)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                        .disabled(model.isRendering)
                    }
                }
                .padding(AppTheme.Space.s)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous))
                .environment(\.colorScheme, .dark)
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.bottom, AppTheme.Space.s)
                .sensoryFeedback(.selection, trigger: model.selectedChartIndex)
            }
        }
        .task(id: model.selectedChartIndex) {
            await model.renderCard()
        }
    }
}
