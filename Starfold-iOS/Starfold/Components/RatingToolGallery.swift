import SwiftUI

struct RatingToolGallery: View {
    let access: RatingToolAccess
    let exportProgress: () -> String?
    var exportAvailable = true
    let onSelect: (RatingShortcut) -> Void
    let onClose: () -> Void
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        AppBottomSheet(title: "全部工具", detents: access.signedIn || typeSize >= .xxLarge ? [.large] : [.medium, .large],
                       onClose: onClose) {
            VStack(spacing: AppTheme.cardSpacing) {
                if !access.signedIn {
                    AppCard {
                        AppInsetGroup {
                            RatingToolEntry(tool: .profile, subtitle: "添加或绑定成绩档案") { onSelect(.profile) }
                        }
                    }
                }
                ForEach(access.groups, id: \.title) { group in
                    AppGroupedSection(title: group.title, padding: AppTheme.Space.s) {
                        RatingShortcutGrid(slots: group.tools, columns: 3, exportAvailable: exportAvailable,
                                           exportProgress: exportProgress, onSelect: onSelect)
                    }
                }
            }
        }
    }
}

struct RatingToolEntry: View {
    let tool: RatingShortcut
    var subtitle: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            AppInsetRowLayout(showsChevron: true) {
                ShortcutIcon(tool: tool, size: AppTheme.IconTileSize.row)
            } content: {
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    Text(tool.title).font(AppTheme.Typography.rowTitle)
                    if let subtitle {
                        Text(subtitle).font(AppTheme.Typography.cellTitle).foregroundStyle(.secondary)
                    }
                }
                .multilineTextAlignment(.leading)
            } trailing: { EmptyView() }
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }
}

struct RatingShortcutGrid: View {
    let slots: [RatingShortcut]
    let columns: Int
    var exportAvailable = true
    let exportProgress: () -> String?
    let onSelect: (RatingShortcut) -> Void

    var body: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: AppTheme.Space.xs, alignment: .top),
                                 count: columns), spacing: AppTheme.Space.s) {
            ForEach(slots) { tool in
                RatingShortcutSlot(tool: tool, exportAvailable: exportAvailable,
                                   exportProgress: exportProgress, onSelect: onSelect)
            }
        }
        .appDenseDynamicType()
    }
}

private struct RatingShortcutSlot: View {
    let tool: RatingShortcut
    let exportAvailable: Bool
    let exportProgress: () -> String?
    let onSelect: (RatingShortcut) -> Void
    private let side = AppTheme.IconTileSize.grid

    var body: some View {
        // Only the export slot reads the progress, so a render tick redraws just this button.
        let progress = tool == .export ? exportProgress() : nil
        let exporting = progress != nil
        let title = tool.title
        let disabled = tool == .export && !exporting && !exportAvailable
        Button { onSelect(tool) } label: {
            VStack(spacing: AppTheme.Space.s) {
                if exporting {
                    AppIconTile(icon: "stop.fill", tint: AppTheme.Palette.noteBreak, size: side)
                } else {
                    ShortcutIcon(tool: tool, size: side)
                }
                Text(progress.map { "取消 B50 \($0)" } ?? title)
                    .font(AppTheme.Typography.cellTitle)
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                    .contentTransition(.numericText())
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, AppTheme.Space.xs)
            .contentShape(Rectangle())
        }
        .buttonStyle(ScalePressButtonStyle())
        .disabled(disabled)
        .opacity(disabled ? 0.45 : 1)
        .accessibilityHint(disabled ? "同步成绩后可生成 Best 50 图片" : "")
        .accessibilityLabel(progress.map { "取消生成 B50，进度 \($0)" } ?? title)
    }
}

struct ShortcutIcon: View {
    let tool: RatingShortcut
    let size: CGFloat

    var body: some View {
        switch tool {
        case .best: AppIconTile(icon: "rectangle.stack.fill", tint: AppTheme.Palette.ratingPurple, size: size)
        case .export: AppIconTile(assetIcon: "tool_icon_b50", size: size)
        case .calculator: AppIconTile(assetIcon: "tool_icon_calculator", tint: AppTheme.Palette.statAP, size: size)
        case .course: AppIconTile(assetIcon: "tool_icon_course", tint: AppTheme.Palette.deltaDown, size: size)
        case .plan: AppIconTile(icon: "checklist", tint: AppTheme.Palette.noteBreak, size: size)
        case .practice: AppIconTile(icon: "headphones", tint: AppTheme.Palette.statFSD, size: size)
        case .plate: AppIconTile(assetIcon: "tool_icon_plate", tint: AppTheme.Palette.statSSS, size: size)
        case .level: AppIconTile(assetIcon: "tool_icon_level", tint: AppTheme.Palette.ratingPurple, size: size)
        case .archive: AppIconTile(icon: "person.text.rectangle", size: size)
        case .profile: AppIconTile(icon: "person.2.fill", tint: AppTheme.Palette.ratingPurple, size: size)
        case .history: AppIconTile(icon: "chart.xyaxis.line", tint: AppTheme.Palette.statFSD, size: size)
        case .changes: AppIconTile(icon: "arrow.triangle.2.circlepath", tint: AppTheme.Palette.deltaDown, size: size)
        case .plays: AppIconTile(icon: "music.note.list", tint: AppTheme.Palette.noteBreak, size: size)
        case .near: AppIconTile(icon: "percent", tint: AppTheme.Palette.deltaDown, size: size)
        case .stars: AppIconTile(icon: "sparkles", tint: AppTheme.Palette.statAP, size: size)
        }
    }
}
