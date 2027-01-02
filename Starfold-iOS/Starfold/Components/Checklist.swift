import SwiftUI

struct ChecklistEmptyCatalog: View {
    let region: String
    let onRetry: () -> Void

    var body: some View {
        AppEmptyState(
            icon: "arrow.triangle.2.circlepath",
            title: "暂无\(region)曲库数据",
            description: "也可前往「设置与数据 → 曲库与数据」更新。"
        ) {
            AppPrimaryButton(title: "重新加载曲库", action: onRetry)
        }
        .padding(.top, AppTheme.Space.xl)
    }
}

private let checklistCoverSize: CGFloat = 72
private let checklistGridColumns = [
    GridItem(.adaptive(minimum: checklistCoverSize), spacing: AppTheme.itemSpacing, alignment: .top)
]

struct ChecklistGoalButton: View {
    let title: String
    let isSaved: Bool
    var isDisabled = false
    let action: () -> Void

    var body: some View {
        AppInlineButton(
            title: isSaved ? "已设目标" : "设为目标",
            isSolidActive: isSaved,
            isDisabled: isDisabled,
            action: action
        )
        .accessibilityLabel(isSaved ? "\(title)，已设目标" : "将「\(title)」设为目标")
        .accessibilityHint(isSaved ? "移除目标" : "")
        .accessibilityAddTraits(isSaved ? .isSelected : [])
        .appDenseDynamicType()
    }
}

struct ChecklistCompletionHero: View {
    let label: String
    let count: Int
    let total: Int
    var showsLabel = true

    var body: some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
            if showsLabel {
                Text(label)
                    .font(AppTheme.Typography.caption2Semibold)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            Text("\(count)/\(total)")
                .font(AppTheme.Typography.metricHero)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .contentTransition(.numericText())
                .accessibilityHidden(true)
            ProgressView(value: Double(count), total: Double(max(1, total)))
                .tint(AppTheme.accent)
                .accessibilityLabel("\(label) 进度")
                .accessibilityValue("\(count) / \(total)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct ChecklistStatsHeader<ExtraTrailing: View>: View {
    @Environment(\.colorScheme) private var colorScheme

    let stats: ChecklistStats
    @Binding var displayMode: CheckDisplayMode
    @Binding var filter: ChecklistProgress.Filter
    let recentCount: Int
    let canFilter: Bool
    var isClearGoal: Bool = false
    var showsProgressBar: Bool = false
    var footnote: String? = nil
    let goalButton: ChecklistGoalButton?
    @ViewBuilder let extraTrailing: () -> ExtraTrailing

    init(
        stats: ChecklistStats,
        displayMode: Binding<CheckDisplayMode>,
        filter: Binding<ChecklistProgress.Filter>,
        recentCount: Int,
        canFilter: Bool,
        isClearGoal: Bool = false,
        showsProgressBar: Bool = false,
        footnote: String? = nil,
        goalButton: ChecklistGoalButton? = nil,
        @ViewBuilder extraTrailing: @escaping () -> ExtraTrailing = { EmptyView() }
    ) {
        self.stats = stats
        self._displayMode = displayMode
        self._filter = filter
        self.recentCount = recentCount
        self.canFilter = canFilter
        self.isClearGoal = isClearGoal
        self.showsProgressBar = showsProgressBar
        self.footnote = footnote
        self.goalButton = goalButton
        self.extraTrailing = extraTrailing
    }

    var body: some View {
        AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: AppTheme.Space.s) {
                        filters
                        Spacer(minLength: 0)
                        goalButton
                    }
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        filters
                        goalButton.frame(maxWidth: .infinity, alignment: .trailing)
                    }
                }
                if isClearGoal {
                    ChecklistCompletionHero(label: "CLEAR (≥80%)", count: stats.clearCount, total: stats.totalCount)
                } else {
                    AppSegmentedTrack(
                        segmentCount: CheckDisplayMode.standardModes.count,
                        selectedIndex: CheckDisplayMode.standardModes.firstIndex(of: displayMode) ?? 0
                    ) { index in
                        withAnimation(.snappy(duration: 0.2)) {
                            displayMode = CheckDisplayMode.standardModes[index]
                        }
                    } content: { index, _ in
                        modeSegment(for: CheckDisplayMode.standardModes[index])
                    }
                    .appDenseDynamicType()
                    if showsProgressBar && stats.totalCount > 0 {
                        ChecklistCompletionHero(label: displayMode.title, count: stats.count(for: displayMode),
                                                total: stats.totalCount, showsLabel: false)
                    }
                }

                if let footnote, !footnote.isEmpty {
                    Text(footnote)
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .sensoryFeedback(.selection, trigger: displayMode)
        .sensoryFeedback(.selection, trigger: filter)
    }

    private func filterTitle(_ value: ChecklistProgress.Filter) -> String {
        switch value {
        case .remaining: "仅看未达成"
        case .all: "全部"
        case .recent: "新达成 \(recentCount)"
        }
    }

    private var filters: some View {
        HStack(spacing: AppTheme.Space.s) {
            extraTrailing()
            if recentCount > 0 || filter == .recent {
                Menu {
                    Picker("筛选谱面", selection: $filter) {
                        ForEach(ChecklistProgress.Filter.allCases, id: \.self) { option in
                            Text(filterTitle(option)).tag(option)
                        }
                    }
                } label: {
                    AppMenuCapsule(title: filterTitle(filter))
                }
                .disabled(!canFilter)
            } else {
                let remaining = filter == .remaining
                AppInlineButton(
                    title: "仅看未达成",
                    icon: remaining ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease.circle",
                    isNeutral: !remaining,
                    isSolidActive: remaining,
                    isDisabled: !canFilter
                ) {
                    withAnimation(.snappy(duration: 0.22)) { filter = remaining ? .all : .remaining }
                }
                .accessibilityAddTraits(remaining ? .isSelected : [])
            }
        }
        .appDenseDynamicType()
    }

    private func tint(for mode: CheckDisplayMode) -> Color {
        switch mode {
        case .sss: AppTheme.Palette.statSSS
        case .fc: AppTheme.Palette.statFC
        case .ap: AppTheme.Palette.statAP
        case .fsd: AppTheme.Palette.statFSD
        case .clear: AppTheme.accent
        }
    }

    private func modeSegment(for mode: CheckDisplayMode) -> some View {
        let count = stats.count(for: mode)
        let tint = tint(for: mode)
        let selected = displayMode == mode
        let isDark = colorScheme == .dark
        return VStack(spacing: 2) {
            Text(mode.title)
                .font(AppTheme.Typography.caption2Bold)
                .foregroundStyle(AppTheme.textOnTint(tint, isDark: isDark))
            Text("\(count)/\(stats.totalCount)")
                .font(AppTheme.Typography.captionMetaBold)
                .foregroundStyle(selected ? .primary : .secondary)
                .contentTransition(.numericText())
        }
        .lineLimit(1)
        .minimumScaleFactor(0.75)
        .frame(maxWidth: .infinity, minHeight: 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(mode.title) 进度 \(count) / \(stats.totalCount)")
    }
}

struct ChecklistSongGrid<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        LazyVGrid(columns: checklistGridColumns, spacing: AppTheme.itemSpacing) {
            content()
        }
    }
}

struct ChecklistSongTile: View {
    @Environment(\.colorScheme) private var colorScheme

    let song: SongData
    let record: ProberRecord?
    let difficulty: DifficultyType
    let displayMode: CheckDisplayMode
    var showTypeBadge: Bool = false
    var region: MaimaiConstants.ServerRegion = .cn
    var isUnknown = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.tile, style: .continuous)
        let isRemaster = difficulty == .remaster
        let isDark = colorScheme == .dark
        let isCompleted = !isUnknown && displayMode.isCompleted(record)
        let scrimOpacity: Double = (isUnknown || record == nil) ? 0 : (isCompleted ? 0.60 : 0.34)

        ZStack(alignment: .topTrailing) {
            CoverImageView(song: song)
                .frame(width: checklistCoverSize, height: checklistCoverSize)
                .clipped()
                .overlay {
                    if scrimOpacity > 0 {
                        Color.black.opacity(scrimOpacity)
                    }
                }
                .overlay {
                    if isUnknown {
                        Text("待确认")
                            .font(AppTheme.Typography.captionBold)
                            .foregroundStyle(.white)
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                            .padding(AppTheme.Space.xs)
                            .background(.black.opacity(0.72), in: Capsule())
                            .appDenseDynamicType()
                    } else if let record {
                        overlayMark(for: record, isCompleted: isCompleted)
                    }
                }
                .clipShape(shape)
                .overlay {
                    if isRemaster {
                        let outerColor = isDark ? AppTheme.Palette.diffRemaster : AppTheme.Palette.chartRemaster
                        let innerShape = RoundedRectangle(cornerRadius: max(0, AppTheme.Radius.tile - 1), style: .continuous)
                        ZStack {
                            shape.strokeBorder(outerColor, lineWidth: 1)
                            innerShape
                                .strokeBorder(AppTheme.Palette.boardMainRemaster, lineWidth: 2)
                                .padding(1)
                        }
                    } else {
                        shape.strokeBorder(difficulty.color, lineWidth: 1)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if isCompleted {
                        Image(systemName: "checkmark")
                            .font(AppTheme.Typography.caption2Bold)
                            .imageScale(.small)
                            .foregroundStyle(.white)
                            .frame(width: 16, height: 16)
                            .background(AppTheme.Palette.statFC, in: Circle())
                            .overlay(
                                Circle().strokeBorder(Color.white.opacity(0.90), lineWidth: 1)
                            )
                            .padding(4)
                    }
                }

            if showTypeBadge {
                ChartTypeBadge(isDX: song.isDX, compact: true)
                    .padding(3)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(tileAccessibilityLabel(isCompleted: isCompleted))
    }

    private func tileAccessibilityLabel(isCompleted: Bool) -> String {
        if isUnknown { return "\(song.title)，待确认" }
        guard let record else { return "\(song.title)，未游玩" }
        let completionText = isCompleted ? "已达成 \(displayMode.title)" : "未达成 \(displayMode.title)"
        switch displayMode {
        case .sss, .clear:
            return "\(song.title)，\(completionText)，\(record.rankAccessibilityLabel)"
        case .fc, .ap:
            if isCompleted, record.fcAssetName != nil {
                return "\(song.title)，\(completionText)，\(record.fcAccessibilityLabel)"
            }
            return "\(song.title)，\(completionText)"
        case .fsd:
            if isCompleted, record.fsAssetName != nil {
                return "\(song.title)，\(completionText)，\(record.fsAccessibilityLabel)"
            }
            return "\(song.title)，\(completionText)"
        }
    }

    @ViewBuilder
    private func overlayMark(for record: ProberRecord, isCompleted: Bool) -> some View {
        switch displayMode {
        case .sss, .clear:
            Image(record.rankAssetName(for: region))
                .resizable()
                .scaledToFit()
                .frame(width: 52, height: 24)
        case .fc, .ap:
            if isCompleted, let badgeAsset = record.fcAssetName {
                Image(badgeAsset)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 32, height: 32)
            }
        case .fsd:
            if isCompleted, let badgeAsset = record.fsAssetName {
                Image(badgeAsset)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 32, height: 32)
            }
        }
    }
}
