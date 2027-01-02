import SwiftUI

private extension PracticeChart {
    var practiceSummaryLabel: String {
        [song.title, song.type, badge, scoreText, style?.title].compactMap { $0 }.joined(separator: "，")
    }
}

/// Reserves the tallest of both modes' rows. Selecting or queueing leaves these hidden copies alone.
private struct PracticeRowReservation: View, Equatable {
    struct Row: Equatable {
        let song: SongData
        let index: Int
        let detail: String
        let style: ChartStyle?

        init(_ chart: PracticeChart) {
            song = chart.song
            index = chart.index
            detail = chart.scoreText
            style = chart.style
        }
    }

    let rows: [Row]

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool { lhs.rows == rhs.rows }

    var body: some View {
        ZStack(alignment: .leading) {
            ForEach(rows.indices, id: \.self) { index in
                let row = rows[index]
                ChartListRow(song: row.song, index: row.index, detail: row.detail, showCover: false,
                             chartStyle: row.style)
            }
        }
        .hidden()
        .accessibilityHidden(true)
    }
}

struct RatingPracticeTile: View {
    let page: PracticePage?
    let busy: Bool
    let shuffle: () -> Void
    let open: (RatingWidgetAction) -> Void
    var lineup: [PracticeChart] = []
    var onReroll: () -> Void = {}
    var canReroll = true
    let queued: Set<ChartRef>
    let onQueue: ((PracticeChart, Bool) -> Void)?

    @State private var freePractice = false
    @State private var goalSlot = 0
    @State private var freeSlot = 0
    @Environment(\.isEnabled) private var enabled
    @Environment(\.layoutDirection) private var direction
    @Environment(\.ratingCardIsEditing) private var isEditing

    private var interactive: Bool { enabled && !busy && !isEditing }

    var body: some View {
        let goal = !lineup.isEmpty && !freePractice
        let freeRows = page?.tileRows ?? []
        let rows = goal ? lineup : freeRows
        let slot = goal ? $goalSlot : $freeSlot
        let selected = min(slot.wrappedValue, rows.count - 1)
        let active = rows[safe: selected]
        let canShuffle = goal ? canReroll : page?.canRefresh == true
        VStack(alignment: .leading, spacing: AppTheme.Space.m) {
            AppSectionHeader(title: RatingWidgetKind.practice.title, style: .widget) {
                AppInlineButton(title: "换一批", icon: "arrow.triangle.2.circlepath",
                                isLoading: busy, isDisabled: !canShuffle) {
                    guard interactive, canShuffle else { return }
                    if goal { onReroll() } else { shuffle() }
                }
                .appDenseDynamicType()
                .accessibilityLabel(busy ? "正在换一批" : "换一批")
            }
            if !lineup.isEmpty {
                AppSegmentedControl(options: ["目标曲目", "推荐曲目"], selectedIndex: goal ? 0 : 1) { index in
                    guard interactive else { return }
                    freePractice = index == 1
                }
                .appDenseDynamicType()
                .accessibilityElement(children: .contain)
                .accessibilityLabel("选曲方式")
            }
            HStack(spacing: AppTheme.Space.xs) {
                ForEach(0..<3, id: \.self) { index in
                    Color.clear.aspectRatio(1, contentMode: .fit)
                        .overlay {
                            if let row = rows[safe: index] {
                                jacket(row, selected: index == selected) { slot.wrappedValue = index }
                            }
                        }
                }
            }
            .contentShape(Rectangle())
            .modifier(RatingJacketGesture(onSwipe: { distance in
                guard interactive, rows.count > 1 else { return }
                let forward = (distance < 0) == (direction == .leftToRight)
                slot.wrappedValue = (selected + (forward ? 1 : -1) + rows.count) % rows.count
            }))
            .overlay {
                if rows.isEmpty {
                    Text(busy ? "正在找谱…" : "暂无候选谱面")
                        .font(AppTheme.Typography.body).foregroundStyle(.secondary)
                }
            }
            summary(active, measuring: lineup + freeRows)
            footer(active, goal: goal)
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .disabled(busy)
        .onChange(of: page?.tileFilters) { _, _ in freeSlot = 0 }
    }

    private func jacket(_ row: PracticeChart, selected: Bool, select: @escaping () -> Void) -> some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous)
        let activate = {
            guard interactive else { return }
            if selected { open(.song(row.ref)) } else { select() }
        }
        return Color.clear
            .overlay { CoverImageView(song: row.song) }
            .overlay(alignment: .bottomTrailing) {
                ChartTypeBadge(isDX: row.song.isDX, compact: true).padding(AppTheme.Space.xs)
            }
            .clipShape(shape)
            .overlay {
                if selected { shape.strokeBorder(AppTheme.accentText, lineWidth: AppTheme.Stroke.focus) }
            }
            .contentShape(Rectangle())
            .onTapGesture(perform: activate)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(row.song.title)，\(row.song.type) \(row.badge)")
            .accessibilityHint(selected ? "查看这张谱面的详情" : "选择这首歌")
            .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
            .accessibilityAction { activate() }
    }

    // Measure both modes with the same button width so a wrapped score never shifts the footer.
    private func summary(_ active: PracticeChart?, measuring rows: [PracticeChart]) -> some View {
        HStack(spacing: AppTheme.Space.s) {
            if let item = active ?? rows.first {
                Button { if interactive { open(.song(item.ref)) } } label: {
                    ZStack(alignment: .leading) {
                        PracticeRowReservation(rows: rows.map(PracticeRowReservation.Row.init))
                            .equatable()
                        ChartListRow(song: item.song, index: item.index, detail: item.scoreText, showCover: false,
                                     chartStyle: item.style)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .multilineTextAlignment(.leading)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(item.practiceSummaryLabel)
                .accessibilityHint("查看曲目详情")
                if let onQueue {
                    QueueChartButton(chart: item.ref, isQueued: queued.contains(item.ref)) { value in
                        if interactive, active != nil { onQueue(item, value) }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
        .appDenseDynamicType()
        .opacity(active == nil ? 0 : 1)
        .allowsHitTesting(active != nil)
        .accessibilityHidden(active == nil)
    }

    private func footer(_ active: PracticeChart?, goal: Bool) -> some View {
        HStack(spacing: AppTheme.Space.s) {
            if let text = active?.goalCue ?? active?.gainText {
                Text(text).foregroundStyle(.primary)
                    .lineLimit(1).minimumScaleFactor(0.8)
            }
            Spacer(minLength: 0)
            if !goal {
                Button { if interactive { open(.practice(page?.query)) } } label: {
                    HStack(spacing: AppTheme.Space.xs) {
                        Text("查看全部")
                        Image(systemName: "chevron.right").font(AppTheme.Typography.caption2Bold)
                    }
                    .foregroundStyle(AppTheme.accentText)
                    .frame(minHeight: AppTheme.controlHitSize)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .fixedSize()
                .accessibilityHint("查看所有推荐曲目")
            }
        }
        .font(AppTheme.Typography.bodySecondary)
        .appDenseDynamicType()
        .frame(minHeight: AppTheme.controlHitSize)
    }
}
