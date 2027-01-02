import SwiftUI
import UIKit

struct SongDetailView: View {
    @Environment(DataStore.self) private var store
    @State private var selection: SongChartSelection

    init(song: SongData, initialDifficulty: DifficultyType? = nil) {
        _selection = State(initialValue: SongChartSelection(song: song, requestedIndex: initialDifficulty?.recordLevelIndex))
    }

    var body: some View {
        Group {
            if let song = store.song(forId: selection.songID), selection.matches(song) {
                SongDetailContent(currentSong: song, selection: $selection)
            } else if store.isLoadingLocalData || store.isSyncingSongs {
                AppLoadingState(message: "正在读取曲库…")
            } else {
                AppEmptyState(icon: "magnifyingglass", title: "当前曲库没有原谱种",
                              description: "请返回曲库重新选择曲目") { EmptyView() }
            }
        }
        .appPageBackground()
        .navigationTitle("曲目详情")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct SongDetailContent: View {
    let currentSong: SongData
    @Binding var selection: SongChartSelection

    private enum DetailTab: Int, CaseIterable {
        case overview = 0
        case rating = 1
        case tolerance = 2

        var title: String {
            switch self {
            case .overview: return "谱面概览"
            case .rating: return "Rating 与推分"
            case .tolerance: return "容错参考"
            }
        }
    }

    @Environment(DataStore.self) private var store
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.appSurfaceLevel) private var surfaceLevel

    @State private var showCoverZoom = false
    @State private var songCardPreview: SongCardPreviewModel?
    @State private var toast = ToastState()
    @State private var copyTrigger = 0
    @Environment(\.catalogRegion) private var region
    @State private var ambientCover: (identity: CoverDisplayIdentity, image: UIImage)?

    private var chartsDesc: [ResolvedChart] {
        Array(currentSong.resolvedCharts.reversed())
    }

    var body: some View {
        let isFav = store.isFavorite(currentSong)
        let active = selection.chart(in: currentSong)

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                headerCard
                    .padding(.horizontal, AppTheme.pagePadding)

                if let chart = active {
                    difficultyPicker(active: chart)
                        .padding(.horizontal, AppTheme.pagePadding)

                    if !currentSong.isUtage {
                        AppSegmentedPager(
                            pages: DetailTab.allCases,
                            accessibilityTitle: "详情分区",
                            horizontalPadding: AppTheme.pagePadding,
                            title: \.title
                        ) { tab in
                            tabContent(tab, chart: chart)
                        }
                    } else {
                        overviewSection(chart: chart)
                            .padding(.horizontal, AppTheme.pagePadding)
                    }
                } else {
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        if !chartsDesc.isEmpty { difficultyPicker(active: nil) }
                        Text(chartsDesc.isEmpty ? "当前谱种暂无可用谱面" : "该难度暂不可用，请重新选择难度")
                            .font(AppTheme.Typography.body)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.horizontal, AppTheme.pagePadding)
                }
            }
            .padding(.vertical, AppTheme.Space.m)
        }
        .toolbar {
            AppFavoriteToolbarContent(
                isFavorite: isFav,
                action: .share,
                onFavorite: {
                    guard let live = store.song(forId: currentSong.id), selection.matches(live) else { return }
                    store.toggleFavorite(live)
                },
                onAction: { openSongCardPreview() }
            )
        }
        .sensoryFeedback(.selection, trigger: selection.index)
        .sensoryFeedback(.selection, trigger: currentSong.id)
        .sensoryFeedback(.success, trigger: copyTrigger)
        .statusToast(toast)
        .fullScreenCover(isPresented: $showCoverZoom) {
            CoverZoomView(song: currentSong)
        }
        .fullScreenCover(item: $songCardPreview) { model in
            SongCardPreviewView(model: model)
        }
        .onChange(of: active?.index) { _, index in
            if index == nil { songCardPreview = nil }
        }
    }

    // MARK: - Share Card Entry

    private func openSongCardPreview() {
        guard let song = store.song(forId: currentSong.id), let chart = selection.chart(in: song) else {
            toast.show("请选择可用的难度", isError: true)
            return
        }
        var fitDiffs: [Int: Double] = [:]
        if !song.isUtage, song.numericId > 0, let entries = store.chartStats[song.numericId] {
            for (idx, entry) in entries.enumerated() {
                if let fit = entry.fitDiff {
                    fitDiffs[idx] = fit
                }
            }
        }
        let model = SongCardPreviewModel(
            song: song,
            initialChartIndex: chart.index,
            region: store.serverRegion,
            fitDiffsByIndex: fitDiffs
        )
        songCardPreview = model
    }

    // MARK: - Hero Header Card

    private var headerCard: some View {
        let song = currentSong
        let identity = CoverDisplayIdentity(artwork: OriginalCoverRequest(song: song), region: region, original: true)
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
                        onAmbientCover: { image in ambientCover = image.map { (identity, $0) } }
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
                if let ambientCover, ambientCover.identity == identity {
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
                LinearGradient(colors: [surface.opacity(0.22), surface.opacity(0.7)], startPoint: .leading, endPoint: .trailing)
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
            guard selection.matches(currentSong), let next = selection.switching(to: counterpart) else { return }
            withAnimation(.snappy(duration: 0.25)) { selection = next }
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

    private func selectDifficulty(_ index: Int) {
        guard let next = selection.selecting(index, in: currentSong) else { return }
        withAnimation(.snappy(duration: 0.25)) { selection = next }
    }

    private func difficultyPicker(active: ResolvedChart?) -> some View {
        HStack(spacing: AppTheme.Space.s) {
            ForEach(chartsDesc) { chart in
                let isSelected = chart.index == active?.index
                let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous)
                let style = DifficultyBadgeAppearance(
                    difficulty: chart.difficulty, isDark: colorScheme == .dark, isSelected: isSelected, isSwitcher: true
                )
                Button {
                    selectDifficulty(chart.index)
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
                .appDenseDynamicType()
            }
        }
        .fixedSize(horizontal: false, vertical: true)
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

    // MARK: - Tab 1: Overview (Chart Info + Tags + Notes + Aliases)

    private func overviewSection(chart: ResolvedChart) -> some View {
        let rawRecord = store.record(forSongId: currentSong.numericId, difficultyIndex: chart.recordLevelIndex)
        let conflict = ScoreRecommender.hasScoreConflict(
            song: currentSong, index: chart.index, recordsByKey: store.recordsByKey, best50: store.best50Summary
        )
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
                            recordRow(rawRecord)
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

                                if conflict {
                                    detailRow("我的成绩") {
                                        Text("成绩待核对").font(AppTheme.Typography.body).foregroundStyle(.secondary)
                                    }
                                } else {
                                    recordRow(rawRecord)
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
                if let detail = store.chartTags.detail(
                    song: currentSong, index: chart.index, rawRecord: rawRecord, conflict: conflict
                ) {
                    ChartTagLine(detail: detail).id(detail)
                }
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

    // MARK: - Tab 2: Compare the song's charts, then inspect the selected chart's table

    private struct DetailPlan {
        let comparison: SongRatingComparison
        let scope: String
        let ready: Bool
        let hasScores: Bool
        let canEdit: Bool
        let available: Set<Int>
        let isCurrent: () -> Bool
    }

    private func detailPlan(for chart: ResolvedChart) -> DetailPlan {
        let song = currentSong
        let original = selection
        let scope = store.ratingScope
        let revision = store.ratingRevision
        let catalog = store.catalogRevision
        let input = store.ratingInput
        let ready = store.ratingCatalogReady && !store.isRestoringCachedRecords
        let hasScores = ready && input.hasScores
        let available = Set(song.charts.indices.filter { ChartRef(song: song, index: $0).resolve(in: input) != nil })
        let marked = Set(song.charts.indices.filter { store.isQueued(ChartRef(song: song, index: $0)) })
        let comparison = ScoreRecommender.detailComparison(
            for: song, selectedIndex: chart.index, recordsByKey: store.recordsByKey, best50: store.best50Summary,
            hasScores: hasScores, includeAPBonus: store.serverRegion.usesAPBonus,
            excludedKeys: store.recommendExcludedKeys, markedIndices: marked
        )
        return DetailPlan(comparison: comparison, scope: scope, ready: ready, hasScores: hasScores,
                          canEdit: ready && store.ratingCanSetGoals, available: available) {
            selection == original && original.matches(song) && store.ratingScope == scope &&
                store.ratingRevision == revision && store.catalogRevision == catalog
        }
    }

    private func ratingSection(chart: ResolvedChart) -> some View {
        let plan = detailPlan(for: chart)
        let comparison = plan.comparison
        return VStack(spacing: AppTheme.cardSpacing) {
            AppSectionCard(title: "推分空间") {
                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                    AppInsetGroup(style: .filled) {
                        VStack(spacing: 0) {
                            ForEach(Array(comparison.rows.enumerated()), id: \.element.id) { position, row in
                                if position > 0 { AppInsetDivider() }
                                comparisonRow(row, active: chart.index == row.id, plan: plan)
                            }
                        }
                    }
                    .appDenseDynamicType()
                    if !plan.hasScores {
                        if store.isLoadingLocalData || store.isRestoringCachedRecords {
                            ProgressView("读取成绩中…").controlSize(.small)
                        } else {
                            Text(!plan.ready ? "当前区服曲库未就绪" :
                                    store.isLoggedIn ? "同步成绩后显示加分空间" : "绑定档案后显示加分空间")
                                .font(AppTheme.Typography.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            if !comparison.tierRows.isEmpty {
                AppSectionCard(title: "分段 Rating 对照") {
                    constantBadge(chart)
                } content: {
                    RatingTierTable(rows: comparison.tierRows, showB50Column: comparison.showB50, region: store.serverRegion)
                        .appDenseDynamicType()
                }
            }
        }
    }

    private func constantBadge(_ chart: ResolvedChart) -> some View {
        let value = chart.ds.isFinite && chart.ds > 0 ? String(format: "%.1f", chart.ds) : "—"
        return DifficultyLevelBadge(difficulty: chart.difficulty, text: value)
            .accessibilityLabel(PracticePicker.badge(for: currentSong, index: chart.index))
    }

    private func comparisonRow(_ row: SongRatingComparison.Row, active: Bool, plan: DetailPlan) -> some View {
        let chart = row.chart
        let status = store.recommendPlanStatus(songId: currentSong.numericId, difficultyIndex: chart.index)
        let recommended = plan.comparison.recommendedChartIndex == chart.index
        let label = PracticePicker.badge(for: currentSong, index: chart.index)
        let score = row.conflict ? "成绩待核对" : row.record.map { ArchiveDisplay.achievement($0.achievements) }
            ?? (plan.hasScores ? "未游玩" : "暂无成绩")
        let select = {
            if plan.isCurrent() { selectDifficulty(chart.index) }
        }
        return VStack(alignment: .leading, spacing: AppTheme.Space.s) {
            HStack(spacing: AppTheme.Space.s) {
                Button(action: select) {
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.xs) {
                            constantBadge(chart)
                            Text(score).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
                            if recommended {
                                AppCapsuleLabel(text: "推荐", tint: AppTheme.Palette.deltaDown, style: .compact)
                            } else if status == .excluded {
                                AppCapsuleLabel(text: "已排除", isNeutral: true, style: .compact)
                            }
                        }
                        if row.tiers.isEmpty, let message = comparisonNote(row, hasScores: plan.hasScores) {
                            Text(message).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                        }
                    }
                    .padding(.leading, AppTheme.Space.s)
                    .frame(maxWidth: .infinity, minHeight: AppTheme.Space.xl + AppTheme.Space.xs, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                .accessibilityHint("查看这张谱面的分段 Rating 对照")
                comparisonActions(row, status: status, plan: plan)
            }
            if !row.tiers.isEmpty {
                Button(action: select) {
                    HStack(spacing: 0) {
                        ForEach(Array(row.tiers.enumerated()), id: \.element.id) { column, tier in
                            if column > 0 { AppInsetColumnDivider(verticalPadding: AppTheme.Space.xs) }
                            HStack(alignment: .firstTextBaseline, spacing: AppTheme.Space.xs) {
                                Text(tier.label).font(AppTheme.Typography.captionBold).foregroundStyle(.secondary)
                                Text("+\(tier.gain)").font(AppTheme.Typography.rowMetric)
                                    .foregroundStyle(column == 0 ? AppTheme.accentText : Color.primary)
                            }
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                            .frame(maxWidth: .infinity)
                        }
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.vertical, AppTheme.Space.xs)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(([label] + row.tiers.map { "达到 \($0.label) 可加 \($0.gain) 分" }).joined(separator: "，"))
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(AppTheme.Space.s)
    }

    private func comparisonNote(_ row: SongRatingComparison.Row, hasScores: Bool) -> String? {
        if row.conflict { return nil }
        if !row.chart.ds.isFinite || row.chart.ds <= 0 { return "当前谱面暂无定数" }
        if let gain = row.apOnlyGain { return "仅 AP 可加 \(gain) 分" }
        return hasScores && row.eligible ? "暂无加分" : nil
    }

    @ViewBuilder
    private func comparisonActions(_ row: SongRatingComparison.Row, status: RecommendPlanStatus, plan: DetailPlan) -> some View {
        let chart = row.chart
        let ref = ChartRef(song: currentSong, index: chart.index)
        let available = plan.available.contains(chart.index)
        let canEdit = plan.canEdit && available
        let label = PracticePicker.badge(for: currentSong, index: chart.index)
        let queued = store.isQueued(ref)
        let canAdd = plan.ready && store.ratingAvailable && !row.conflict && available
        if queued || canAdd {
            QueueChartButton(chart: ref, isQueued: queued) { requested in
                guard plan.isCurrent(), store.isQueued(ref) == queued, !requested || canAdd else { return }
                if store.setQueued(requested, chart: ref, scope: plan.scope, intent: row.queueIntent) {
                    toast.show(requested ? "已加入待打" : "已移出待打")
                } else {
                    toast.show("未能更新待打", isError: true)
                }
            }
        }
        if canEdit && status.canToggleExclusion(conflict: row.conflict) {
            let excluded = status == .excluded
            Menu {
                Section(label) {
                    Button(excluded ? "恢复推荐" : "排除推荐", systemImage: excluded ? "eye" : "eye.slash") {
                        updatePlan(plan, chart: chart, from: status, to: excluded ? .none : .excluded)
                    }
                }
            } label: {
                Image(systemName: "ellipsis").font(AppTheme.Typography.cellTitle)
                    .foregroundStyle(.secondary)
                    .frame(minWidth: AppTheme.controlHitSize, minHeight: AppTheme.controlHitSize)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("\(label)，更多操作")
        }
    }

    private func updatePlan(_ plan: DetailPlan, chart: ResolvedChart, from status: RecommendPlanStatus, to target: RecommendPlanStatus) {
        let id = currentSong.numericId
        guard plan.isCurrent(), plan.canEdit, store.ratingCatalogReady, !store.isRestoringCachedRecords,
              store.ratingCanSetGoals, ChartRef(song: currentSong, index: chart.index).resolve(in: store.ratingInput) != nil,
              store.recommendPlanStatus(songId: id, difficultyIndex: chart.index) == status else { return }
        store.setRecommendPlanStatus(target, songId: id, difficultyIndex: chart.index)
        guard store.recommendPlanStatus(songId: id, difficultyIndex: chart.index) == target else {
            toast.show("未能更新推荐设置", isError: true)
            return
        }
        let label = PracticePicker.badge(for: currentSong, index: chart.index)
        toast.show(target == .excluded ? "已将 \(label) 移入排除列表" : "已恢复 \(label) 的推荐")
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
    private func recordRow(_ record: ProberRecord?) -> some View {
        if let record, let id = store.activeIdentity?.id {
            NavigationLink {
                ArchiveChartView(identityId: id, songId: record.songId, levelIndex: record.levelIndex, through: nil, type: record.type)
            } label: {
                detailRow("我的成绩") {
                    recordSummary(record)
                    Image(systemName: "chevron.right").font(AppTheme.Typography.captionBold)
                        .foregroundStyle(.secondary).accessibilityHidden(true)
                }
            }
            .buttonStyle(.plain)
            .accessibilityHint("查看单谱记录")
        } else {
            detailRow("我的成绩") { recordSummary(record) }
        }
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

private struct ChartTagLine: View {
    let detail: ChartTagIndex.Detail
    @State private var showFeedback = false

    var body: some View {
        AppSectionCard(title: "谱面标签") {
            AppInlineButton(title: "反馈") { showFeedback = true }
                .accessibilityLabel("反馈谱面标签")
        } content: {
            Group {
                if detail.displayTags.isEmpty {
                    Text(detail.tagText).font(AppTheme.Typography.bodySecondary).foregroundStyle(.secondary)
                } else {
                    FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.s) {
                        ForEach(detail.displayTags, id: \.self) { label in
                            AppCapsuleLabel(text: label, isNeutral: label != detail.style?.title, style: .filter)
                        }
                    }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(detail.accessibilityLabel)
        }
        .sheet(isPresented: $showFeedback) {
            FeedbackSheet(chart: detail)
                .presentationDetents([.fraction(0.64), .large])
                .presentationDragIndicator(.visible)
        }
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

// Key retries by the last miss so incoming revisions never interrupt a render in progress.
struct SongCardPreviewRequest: Equatable {
    let index: Int
    let retryAfter: Int64?

    init?(selectedIndex: Int, renderedIndex: Int?, missingRevision: Int64?, coverRevision: Int64) {
        index = selectedIndex
        if renderedIndex == selectedIndex {
            guard let missingRevision, missingRevision != coverRevision else { return nil }
            retryAfter = missingRevision
        } else {
            retryAfter = nil
        }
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
    private(set) var renderedCard: SongCardRenderer.RenderResult?
    private(set) var missingRevision: Int64?

    init(
        song: SongData,
        initialChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        fitDiffsByIndex: [Int: Double]
    ) {
        self.song = song
        self.selectedChartIndex = initialChartIndex
        self.region = region
        self.fitDiffsByIndex = fitDiffsByIndex
    }

    func renderCard(_ request: SongCardPreviewRequest, revision: Int64) async {
        let requestedIndex = request.index
        guard !Task.isCancelled, selectedChartIndex == requestedIndex else { return }
        let result = await SongCardRenderer.render(
            song: song,
            selectedChartIndex: requestedIndex,
            region: region,
            fitDiffsByIndex: fitDiffsByIndex,
            userInitiated: request.retryAfter == nil
        )
        guard !Task.isCancelled, selectedChartIndex == requestedIndex else { return }
        missingRevision = result.usedFallbackCover ? revision : nil
        if request.retryAfter != nil && result.usedFallbackCover { return }
        renderedCard = result
    }
}

private struct SongCardPreviewView: View {
    @Bindable var model: SongCardPreviewModel
    @ObservedObject var assetChanges = CatalogAssetChanges.shared

    private var chartsDesc: [ResolvedChart] {
        Array(model.song.resolvedCharts.reversed())
    }

    var body: some View {
        let card = model.renderedCard
        let revision = assetChanges.coverRevision
        let request = SongCardPreviewRequest(
            selectedIndex: model.selectedChartIndex, renderedIndex: card?.renderedChartIndex,
            missingRevision: model.missingRevision, coverRevision: revision
        )
        let prefix = SongCardRenderer.exportFilePrefix(
            for: model.song, selectedChartIndex: model.selectedChartIndex,
            renderedChartIndex: card?.renderedChartIndex
        )

        PhotoPreviewScaffold(
            title: "分享曲目卡片",
            image: card?.image,
            imagePadding: AppTheme.Space.m,
            accessibilityLabel: "\(model.song.title) 曲目卡片，可双击或双指缩放",
            shareAccessibilityLabel: "分享曲目卡片",
            saveAccessibilityLabel: "保存曲目卡片到相册",
            fileNamePrefix: prefix ?? Bundle.appDisplayName,
            renderProgress: prefix == nil && card != nil ? "切换难度…" : nil,
            notice: card?.usedFallbackCover == true ? "封面加载超时，已使用占位图" : nil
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
                PreviewDifficultyPicker(
                    charts: chartsDesc,
                    selectedIndex: model.selectedChartIndex,
                    isEnabled: prefix != nil
                ) { index in
                    model.selectedChartIndex = index
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.bottom, AppTheme.Space.s)
            }
        }
        .task(id: request) {
            if let request { await model.renderCard(request, revision: revision) }
        }
    }
}
