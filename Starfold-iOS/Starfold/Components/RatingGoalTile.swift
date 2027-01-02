import SwiftUI

/// Rows own their inset spacing. The containing group owns the surface and dividers.
struct RatingSummaryRow<Content: View>: View {
    let title: String?
    var trailing: String?
    var wide = true
    let hint: String
    let action: () -> Void
    @ViewBuilder let content: () -> Content
    @Environment(\.appInsetRowPadding) private var inset

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                if let title {
                    HStack(spacing: AppTheme.Space.s) {
                        Text(title).font(AppTheme.Typography.songTitle)
                            .lineLimit(wide ? nil : 2).minimumScaleFactor(0.85)
                        Spacer(minLength: 0)
                        if let trailing {
                            Text(trailing).font(AppTheme.Typography.cellTitle).foregroundStyle(.secondary)
                        }
                        Image(systemName: "chevron.right")
                            .font(AppTheme.Typography.cellTitle).foregroundStyle(.tertiary).accessibilityHidden(true)
                    }
                }
                VStack(alignment: .leading, spacing: wide ? AppTheme.Space.s : AppTheme.Space.xs) {
                    content()
                }
                .frame(maxWidth: .infinity, minHeight: wide ? nil : AppTheme.rowMinHeight * 2,
                       maxHeight: wide ? nil : .infinity, alignment: .leading)
            }
            .multilineTextAlignment(.leading)
            .padding(.horizontal, inset)
            .padding(.top, title == nil ? 0 : AppTheme.itemSpacing)
            .padding(.bottom, AppTheme.itemSpacing)
            .frame(maxHeight: wide ? nil : .infinity, alignment: .topLeading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityHint(hint)
    }
}

/// The empty side of a pair retains the same tap area as a populated tile.
struct RatingTileStatus: View {
    let tool: RatingShortcut
    let message: String
    let wide: Bool
    let action: () -> Void

    var body: some View {
        if wide && tool != .plate && tool != .level {
            RatingToolEntry(tool: tool, subtitle: message, action: action)
        } else {
            RatingSummaryRow(title: tool.title, wide: wide, hint: "打开\(tool.title)", action: action) {
                VStack(spacing: AppTheme.Space.s) {
                    ShortcutIcon(tool: tool, size: AppTheme.rowMinHeight)
                    Text(message).font(AppTheme.Typography.cellTitle).foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
            }
        }
    }
}

/// Keep the goal names stationary as the detail pages slide under them.
struct RatingGoalPager: View {
    let tile: RatingTile
    let tool: RatingShortcut
    let wide: Bool
    let selectedID: String?
    let select: (String) -> Void
    let open: (RatingWidgetAction) -> Void
    let coordinateSpace: Namespace.ID
    let measureSwitcher: (CGRect) -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let ids = tile.cards.map(\.id)
        let index = ids.firstIndex(of: selectedID ?? "") ?? 0
        let header = tile.goalHeader
        let titles = header.titles
        // The compact arrow includes the trailing card inset in its hit target.
        let arrowWidth = wide ? AppTheme.rowMinHeight : AppTheme.rowMinHeight - AppTheme.Space.xs
        VStack(spacing: 0) {
            HStack(spacing: wide ? AppTheme.Space.s : 0) {
                RatingGoalPicker(header: header, wide: wide, index: index, select: choose)
                    .layoutPriority(wide ? 1 : 0)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(coordinateSpace)) } action: { measureSwitcher($0) }
                Button {
                    open(.checklist(ids[index]))
                } label: {
                    Image(systemName: "chevron.right")
                        .font(AppTheme.Typography.cellTitle).foregroundStyle(.tertiary)
                        .padding(.trailing, wide ? 0 : AppTheme.cardPadding)
                        .frame(minWidth: arrowWidth, maxWidth: wide ? .infinity : arrowWidth,
                               minHeight: AppTheme.controlHitSize, alignment: .trailing)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("查看\(titles[index])进度")
            }
            // Borrow the existing card inset for touch targets without moving the title or the page.
            .padding(.vertical, -AppTheme.Space.xs)
            .padding(.leading, AppTheme.cardPadding)
            .padding(.trailing, wide ? AppTheme.cardPadding : 0)

            AppSegmentedPager(pages: Array(ids.indices), selection: Binding(get: { index }, set: choose),
                              accessibilityTitle: tool.title, horizontalPadding: AppTheme.cardPadding,
                              showsTabs: false, title: { titles[$0] }) { i in
                RatingGoalTile(tool: tool, card: tile.cards[i], suggested: nil, wide: wide, open: open,
                               header: header)
                    .accessibilityHidden(i != index)
            }
        }
        .id(ids)
    }

    private func choose(_ index: Int) {
        guard let card = tile.cards[safe: index], card.id != selectedID else { return }
        withAnimation(reduceMotion ? nil : .snappy(duration: 0.25)) { select(card.id) }
    }
}

private struct RatingGoalPicker: View {
    let header: RatingTile.GoalHeader
    let wide: Bool
    let index: Int
    let select: (Int) -> Void
    @State private var showing = false
    private var titles: [String] { header.titles }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            if header.allowsTabs(wide: wide) {
                HStack(spacing: 0) {
                    ForEach(titles.indices, id: \.self) { i in
                        if i > 0 { AppInsetColumnDivider(verticalPadding: AppTheme.Space.l) }
                        Button {
                            if i != index { select(i) }
                        } label: {
                            Text(titles[i]).font(AppTheme.Typography.songTitle)
                                .foregroundStyle(i == index ? Color.primary : Color.secondary)
                                .padding(i == 0 ? .trailing : .leading, AppTheme.Space.l)
                                .frame(minWidth: AppTheme.rowMinHeight, alignment: .leading)
                                .padding(.top, AppTheme.itemSpacing + AppTheme.Space.xs).padding(.bottom, AppTheme.Space.m)
                                .contentShape(Rectangle())
                        }
                        .accessibilityAddTraits(i == index ? .isSelected : [])
                    }
                }
                .fixedSize()
            }
            Button {
                showing = true
            } label: {
                HStack(spacing: AppTheme.Space.xs) {
                    ViewThatFits(in: .horizontal) {
                        Text(titles[index]).fixedSize()
                        Text(header.wrappedTitle(at: index)).fixedSize(horizontal: false, vertical: true)
                    }
                    .font(AppTheme.Typography.songTitle)
                    .lineLimit(nil)
                    .multilineTextAlignment(.leading)
                    Image(systemName: "chevron.down").font(AppTheme.Typography.captionBold)
                        .foregroundStyle(.secondary).fixedSize()
                }
                .frame(maxWidth: wide ? nil : .infinity, alignment: .leading)
                .padding(.top, AppTheme.itemSpacing + AppTheme.Space.xs).padding(.bottom, AppTheme.Space.m)
                .contentShape(Rectangle())
            }
            .accessibilityLabel("切换目标，\(titles[index])")
            .popover(isPresented: $showing, arrowEdge: .top) {
                menu.presentationCompactAdaptation(.popover)
            }
        }
        .buttonStyle(.plain)
        .accessibilityHint("也可以左右滑动切换目标")
    }

    private var menu: some View {
        // Fit short menus to their actual row heights, including larger accessibility text.
        let limit = AppTheme.rowMinHeight * 6
        return ViewThatFits(in: .vertical) {
            menuRows.fixedSize(horizontal: false, vertical: true)
            ScrollViewReader { proxy in
                ScrollView { menuRows }
                    .frame(idealHeight: limit)
                    .onAppear { proxy.scrollTo(index, anchor: .center) }
            }
        }
        .fixedSize(horizontal: true, vertical: false)
        .frame(maxHeight: limit)
    }

    private var menuRows: some View {
        VStack(spacing: 0) {
            ForEach(titles.indices, id: \.self) { i in
                if i > 0 { AppInsetDivider() }
                Button {
                    showing = false
                    if i != index { select(i) }
                } label: {
                    AppInsetRowLayout(leading: { EmptyView() }) {
                        Text(titles[i])
                            .font(AppTheme.Typography.rowTitle)
                            .foregroundStyle(.primary)
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                    } trailing: {
                        Image(systemName: "checkmark").font(AppTheme.Typography.rowMetric)
                            .foregroundStyle(AppTheme.accentText)
                            .opacity(i == index ? 1 : 0)
                            .accessibilityHidden(true)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(i == index ? .isSelected : [])
                .id(i)
            }
        }
        .padding(.horizontal, AppTheme.Space.l)
        .frame(minWidth: AppTheme.rowMinHeight * 3, maxWidth: AppTheme.rowMinHeight * 5)
    }
}

struct RatingGoalTile: View {
    let tool: RatingShortcut
    let card: RatingCard?
    let suggested: RatingCard.Preview?
    let wide: Bool
    let open: (RatingWidgetAction) -> Void
    var header: RatingTile.GoalHeader?
    @Environment(\.dynamicTypeSize) private var typeSize

    private var sideBySide: Bool { wide && typeSize < .xxLarge }

    var body: some View {
        if let card, let tile = card.check {
            RatingSummaryRow(title: header == nil ? tile.headline : nil, wide: wide, hint: "查看\(tile.headline)明细",
                             action: { open(.checklist(card.id)) }) {
                checklist(tile, card)
            }
        } else if tool == .plate || tool == .level {
            RatingTileStatus(tool: tool, message: "选择目标", wide: wide) { open(.tool(tool)) }
        } else if let row = suggested, let target = row.distanceTarget {
            RatingSummaryRow(title: tool.title, wide: wide, hint: "打开\(tool.title)",
                             action: { open(.distance(target)) }) {
                distance(row)
            }
        } else {
            RatingTileStatus(tool: tool, message: tool == .near ? "暂无可加分推荐" : "暂无推荐", wide: wide) { open(.tool(tool)) }
        }
    }

    @ViewBuilder private func checklist(_ tile: RatingCheckTile, _ card: RatingCard) -> some View {
        if sideBySide {
            HStack(spacing: AppTheme.Space.l) {
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    if header?.includesMode != true { goalLabel(tile) }
                    progress(tile, card)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if let row = card.preview { suggestion(row) }
            }
        } else {
            if header?.includesMode != true { goalLabel(tile) }
            progress(tile, card)
            if wide, let row = card.preview { suggestion(row) }
        }
    }

    private func goalLabel(_ tile: RatingCheckTile) -> some View {
        HStack(spacing: AppTheme.Space.xs) {
            if let asset = tile.asset, let logo = UIImage(named: asset) {
                Image(uiImage: logo).resizable().scaledToFit()
                    .frame(width: AppTheme.Space.xl * 2, height: AppTheme.Space.xl)
                    .accessibilityHidden(true)
            } else {
                ShortcutIcon(tool: tool, size: AppTheme.IconTileSize.compact)
            }
            Text(tile.subtitle ?? tool.title)
                .font(AppTheme.Typography.cellTitle).foregroundStyle(.secondary)
                .minimumScaleFactor(0.85)
        }
    }

    private func progress(_ tile: RatingCheckTile, _ card: RatingCard) -> some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
            if card.isCountable {
                // The checklist already includes unavailable charts in its denominator.
                ChecklistCompletionHero(label: card.detail, count: tile.completed, total: tile.total)
                    .modifier(GoalCompletion(result: tile.completion))
                    .id(card.id)
            } else {
                Text(card.detail).font(AppTheme.Typography.bodySecondary).foregroundStyle(.secondary)
            }
            if let update = card.update {
                Text(update).font(AppTheme.Typography.cellTitle).foregroundStyle(AppTheme.Palette.goalComplete)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func suggestion(_ row: RatingCard.Preview) -> some View {
        ChartListRow(song: row.song, title: row.song.title, difficulty: row.difficulty,
                     badge: row.badge, singleLineTitle: true) { EmptyView() }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(row.song.title)，\(row.song.type)，\(row.badge)")
    }

    @ViewBuilder private func distance(_ row: RatingCard.Preview) -> some View {
        let chart = ChartListRow(song: row.song, index: row.index, detail: nil, singleLineTitle: true)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(row.song.title)，\(row.song.type)，\(PracticePicker.badge(for: row.song, index: row.index))")
        let scores = VStack(alignment: sideBySide ? .trailing : .leading, spacing: AppTheme.Space.xs) {
            if let current = row.currentText {
                Text("当前 \(current)")
                    .font(AppTheme.Typography.rowMetric)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            if let note = row.note {
                Text(note)
                    .font(wide ? AppTheme.Typography.cellMetric : AppTheme.Typography.captionMono)
                    .foregroundStyle(AppTheme.accentText)
                    .lineLimit(wide ? 2 : 1)
                    .minimumScaleFactor(0.75)
            }
        }
        if sideBySide {
            HStack(spacing: AppTheme.Space.m) {
                chart
                scores
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .multilineTextAlignment(.trailing)
            }
        } else {
            chart
            scores
        }
    }
}

/// Play once for a visible goal when a sync finishes it.
private struct GoalCompletion: ViewModifier {
    let result: RatingCheckTile.Completion
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = 0

    func body(content: Content) -> some View {
        let active = !reduceMotion && result.complete && result.hasNewResults
        return content
            .keyframeAnimator(initialValue: CGFloat.zero, trigger: pulse) { view, offset in
                let amount = active ? offset : 0
                view.opacity(1 - 0.32 * amount).offset(y: amount * AppTheme.Space.xs)
            } keyframes: { _ in
                MoveKeyframe(1)
                CubicKeyframe(0, duration: 0.36)
            }
            .onChange(of: result) { previous, current in
                if !reduceMotion, current.justCompleted(after: previous) { pulse &+= 1 }
            }
    }
}
