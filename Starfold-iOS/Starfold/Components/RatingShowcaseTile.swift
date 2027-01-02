import SwiftUI

struct RatingShowcaseTile: View {
    let showcase: RatingShowcase
    let onBrowse: () -> Void
    let onChart: (ChartRef) -> Void
    /// Read only by the export button. See `DataStore.b50ExportProgress`.
    let exportProgress: () -> String?
    let onExport: () -> Void
    @Environment(\.ratingCardIsEditing) private var isEditing

    var body: some View {
        AppCard {
            VStack(alignment: .leading, spacing: AppTheme.cardPadding) {
                AppSectionHeader(
                    title: RatingWidgetKind.showcase.title, style: .widget, titleActionLabel: "查看 B50 榜单",
                    titleAction: { if !isEditing { onBrowse() } }
                ) {
                    ShowcaseExportButton(exportProgress: exportProgress, onExport: onExport)
                }
                .appDenseDynamicType()
                if showcase.items.isEmpty {
                    Text("同步成绩后查看上榜曲绘")
                        .font(AppTheme.Typography.bodySecondary).foregroundStyle(.secondary)
                } else {
                    ShowcaseSelection(showcase: showcase, onChart: onChart)
                }
            }
        }
    }
}

private struct ShowcaseExportButton: View {
    let exportProgress: () -> String?
    let onExport: () -> Void
    @Environment(\.ratingCardIsEditing) private var isEditing
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let progress = exportProgress()
        AppInlineButton(
            title: progress.map { "取消 \($0)" } ?? "生成",
            icon: progress == nil ? "photo" : "stop.fill",
            tint: scheme == .dark ? .white : .black,
            isSolidActive: scheme == .light,
            widthReference: progress == nil ? nil : "取消 50/50"
        ) {
            if !isEditing { onExport() }
        }
        .accessibilityLabel(progress == nil ? "生成 B50 图片" : "取消生成 B50 图片")
        .accessibilityValue(progress ?? "")
    }
}

/// Owns the selection, so a scrub moves only the highlight and the selected row.
private struct ShowcaseSelection: View {
    let showcase: RatingShowcase
    let onChart: (ChartRef) -> Void
    @Environment(\.ratingCardIsEditing) private var isEditing
    @Environment(\.colorScheme) private var scheme
    @State private var pickedID: String?

    var body: some View {
        if let selected = showcase.selection(pickedID) {
            VStack(alignment: .leading, spacing: AppTheme.cardPadding) {
                jacketWall(selected)
                selectionRow(selected)
            }
        }
    }

    private func jacketWall(_ selected: RatingShowcase.Item) -> some View {
        GeometryReader { area in
            let side = area.size.width / CGFloat(showcase.columns)
            let split = showcase.panels.count > 1 ? showcase.panels[0].columns : nil
            ZStack(alignment: .topLeading) {
                JacketGrid(songs: showcase.wall.map { $0?.entry.song }, columns: showcase.columns,
                           lines: showcase.lines, split: split, side: side)
                    .equatable()
                if let position = showcase.wall.firstIndex(where: { $0?.id == selected.id }) {
                    highlight(bucket: selected.bucket)
                        .modifier(WallCell(position: position, columns: showcase.columns, lines: showcase.lines,
                                           split: split, side: side))
                        .allowsHitTesting(false)
                }
            }
            .frame(width: area.size.width, height: area.size.height, alignment: .topLeading)
            .contentShape(Rectangle())
            .onTapGesture { point in pick(at: point, in: area.size) }
            .modifier(RatingJacketGesture(onPick: { pick(at: $0, in: area.size) }))
        }
        .aspectRatio(CGFloat(showcase.columns) / CGFloat(showcase.lines), contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("上榜曲绘")
        .accessibilityValue(selected.accessibilityLabel)
        .accessibilityHint("上下轻扫切换谱面")
        .accessibilityAdjustableAction { direction in
            guard !isEditing else { return }
            let step = direction == .increment ? 1 : -1
            pickedID = showcase.selection(pickedID, step: step)?.id
        }
    }

    private func highlight(bucket: Int) -> some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.micro, style: .continuous)
        let dark = scheme == .dark
        let tint = bucket == 0 ? AppTheme.Palette.b35 : AppTheme.Palette.b15
        return ZStack {
            shape.strokeBorder(dark ? AppTheme.Palette.pageDark : AppTheme.Palette.surfaceLight,
                               lineWidth: AppTheme.Stroke.outline)
            shape.strokeBorder(dark ? tint : AppTheme.textOnTint(tint, isDark: false),
                               lineWidth: AppTheme.Stroke.focus)
        }
    }

    private func pick(at point: CGPoint, in size: CGSize) {
        guard !isEditing, size.width > 0, size.height > 0,
              let item = showcase.hit(x: point.x / size.width, y: point.y / size.height),
              item.id != pickedID else { return }
        pickedID = item.id
    }

    @ViewBuilder
    private func selectionRow(_ item: RatingShowcase.Item) -> some View {
        let entry = item.entry
        let row = BestRecordCell(record: entry.record, song: entry.song, rank: entry.rank,
                                 region: showcase.region, showcaseGroup: item.group)
        if let song = entry.song {
            Button {
                if !isEditing { onChart(ChartRef(song: song, index: entry.record.levelIndex)) }
            } label: { row }
                .buttonStyle(.plain)
                .accessibilityHint("打开曲目详情")
        } else {
            row
        }
    }
}

/// The covers never depend on the selection. Equal inputs skip all of them during a scrub.
private struct JacketGrid: View, Equatable {
    let songs: [SongData?]
    let columns: Int
    let lines: Int
    let split: Int?
    let side: CGFloat
    @Environment(\.colorScheme) private var scheme

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.side == rhs.side && lhs.columns == rhs.columns && lhs.lines == rhs.lines && lhs.split == rhs.split
            && lhs.songs == rhs.songs
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.micro, style: .continuous)
        let placeholder = scheme == .dark ? AppTheme.Palette.insetDark : AppTheme.Palette.insetLight
        ZStack(alignment: .topLeading) {
            ForEach(songs.indices, id: \.self) { position in
                shape.fill(placeholder)
                    .overlay { if let song = songs[position] { CoverImageView(song: song) } }
                    .clipShape(shape)
                    .modifier(WallCell(position: position, columns: columns, lines: lines, split: split, side: side))
            }
        }
    }
}

/// Places a cover and its highlight in the same cell. Spacing applies only between cells,
/// keeping the outside edges flush and hit areas unchanged.
private struct WallCell: ViewModifier {
    let position: Int
    let columns: Int
    let lines: Int
    let split: Int?
    let side: CGFloat

    func body(content: Content) -> some View {
        let column = position % columns
        let line = position / columns
        let inset = AppTheme.wallInset
        let leading = column == split ? inset + AppTheme.coverGutter : inset
        let trailing = column + 1 == split ? inset + AppTheme.coverGutter : inset
        content
            .padding(EdgeInsets(top: line == 0 ? 0 : inset, leading: column == 0 ? 0 : leading,
                                bottom: line + 1 == lines ? 0 : inset,
                                trailing: column + 1 == columns ? 0 : trailing))
            .frame(width: side, height: side)
            .offset(x: CGFloat(column) * side, y: CGFloat(line) * side)
    }
}

/// Keep the direction decided by the first displacement, including when a page scroll
/// curves sideways. A cancelled drag never commits a selection.
struct RatingJacketGesture: ViewModifier {
    var onPick: ((CGPoint) -> Void)?
    var onSwipe: ((CGFloat) -> Void)?
    @Environment(\.ratingCardIsEditing) private var isEditing
    @GestureState private var dragging = false
    @State private var horizontal: Bool?

    func body(content: Content) -> some View {
        content
            .simultaneousGesture(DragGesture(minimumDistance: RatingCardHold.movement)
                .updating($dragging) { _, active, _ in active = true }
                .onChanged { value in
                    guard !isEditing else { return }
                    if horizontal == nil {
                        horizontal = RatingShowcase.isSweep(dx: value.translation.width, dy: value.translation.height)
                    }
                    if horizontal == true { onPick?(value.location) }
                }
                .onEnded { value in
                    defer { horizontal = nil }
                    let delta = value.translation
                    guard !isEditing, horizontal == true, abs(delta.width) > AppTheme.Space.xl,
                          RatingShowcase.isSweep(dx: delta.width, dy: delta.height) else { return }
                    onSwipe?(delta.width)
                })
            .onChange(of: dragging) { _, active in
                if !active { horizontal = nil }
            }
    }
}
