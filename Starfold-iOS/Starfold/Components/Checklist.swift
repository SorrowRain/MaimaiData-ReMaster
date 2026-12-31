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

enum CheckDisplayMode: Int, CaseIterable {
    case sss = 0
    case fc = 1
    case ap = 2
    case fsd = 3
    case clear = 4

    static let standardModes: [CheckDisplayMode] = [.sss, .fc, .ap, .fsd]

    var title: String {
        switch self {
        case .sss: return "SSS"
        case .fc: return "FC"
        case .ap: return "AP"
        case .fsd: return "FSD"
        case .clear: return "CLEAR"
        }
    }

    func isCompleted(_ record: ProberRecord?) -> Bool {
        guard let record else { return false }
        switch self {
        case .sss:
            return record.achievements >= 100.0
        case .fc:
            return !record.fc.isEmpty
        case .ap:
            return record.fc == "ap" || record.fc == "app"
        case .fsd:
            return record.fs == "fsd" || record.fs == "fsdp"
        case .clear:
            return record.achievements >= 80.0
        }
    }
}

private let checklistGridColumns = [GridItem(.adaptive(minimum: 72), spacing: AppTheme.itemSpacing)]

struct ChecklistStatsHeader<ExtraTrailing: View>: View {
    @Environment(\.colorScheme) private var colorScheme

    let stats: ChecklistStats
    @Binding var displayMode: CheckDisplayMode
    @Binding var onlyUnfinished: Bool
    var isClearGoal: Bool = false
    var showsHeroProgress: Bool = false
    var footnote: String? = nil
    @ViewBuilder let extraTrailing: () -> ExtraTrailing

    init(
        stats: ChecklistStats,
        displayMode: Binding<CheckDisplayMode>,
        onlyUnfinished: Binding<Bool>,
        isClearGoal: Bool = false,
        showsHeroProgress: Bool = false,
        footnote: String? = nil,
        @ViewBuilder extraTrailing: @escaping () -> ExtraTrailing = { EmptyView() }
    ) {
        self.stats = stats
        self._displayMode = displayMode
        self._onlyUnfinished = onlyUnfinished
        self.isClearGoal = isClearGoal
        self.showsHeroProgress = showsHeroProgress
        self.footnote = footnote
        self.extraTrailing = extraTrailing
    }

    var body: some View {
        AppSectionCard(title: "完成度统计") {
            HStack(spacing: AppTheme.Space.s) {
                extraTrailing()

                AppInlineButton(
                    title: "仅看未达成",
                    icon: onlyUnfinished ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease.circle",
                    tint: AppTheme.accent,
                    isNeutral: !onlyUnfinished,
                    isSolidActive: onlyUnfinished
                ) {
                    withAnimation(.snappy(duration: 0.22)) {
                        onlyUnfinished.toggle()
                    }
                }
            }
        } content: {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                if showsHeroProgress || isClearGoal {
                    let mode: CheckDisplayMode = isClearGoal ? .clear : displayMode
                    completionHero(for: mode)
                }
                if !isClearGoal {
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
        .sensoryFeedback(.selection, trigger: onlyUnfinished)
    }

    private func completionHero(for mode: CheckDisplayMode) -> some View {
        let count = appearance(for: mode).count
        let label = mode == .clear ? "CLEAR (≥80%)" : mode.title
        let total = stats.totalCount
        return VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
            Text(label)
                .font(AppTheme.Typography.caption2Semibold)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text("\(count)/\(total)")
                .font(AppTheme.Typography.metricHero)
                .foregroundStyle(.primary)
                .contentTransition(.numericText())
                .accessibilityHidden(true)
            ProgressView(value: Double(count), total: Double(max(1, total)))
                .tint(AppTheme.accent)
                .accessibilityLabel("\(label) 进度")
                .accessibilityValue("\(count) / \(total)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func appearance(for mode: CheckDisplayMode) -> (count: Int, tint: Color) {
        switch mode {
        case .sss:
            return (stats.sssCount, AppTheme.Palette.statSSS)
        case .fc:
            return (stats.fcCount, AppTheme.Palette.statFC)
        case .ap:
            return (stats.apCount, AppTheme.Palette.statAP)
        case .fsd:
            return (stats.fsdCount, AppTheme.Palette.statFSD)
        case .clear:
            return (stats.clearCount, AppTheme.accent)
        }
    }

    private func modeSegment(for mode: CheckDisplayMode) -> some View {
        let (count, tint) = appearance(for: mode)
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

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.tile, style: .continuous)
        let isRemaster = difficulty == .remaster
        let isDark = colorScheme == .dark
        let isCompleted = record.map { displayMode.isCompleted($0) } ?? false
        let scrimOpacity: Double = record == nil ? 0 : (isCompleted ? 0.60 : 0.34)

        ZStack(alignment: .topTrailing) {
            CoverImageView(song: song)
                .frame(width: 72, height: 72)
                .clipped()
                .overlay {
                    if scrimOpacity > 0 {
                        Color.black.opacity(scrimOpacity)
                    }
                }
                .overlay {
                    if let record {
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
