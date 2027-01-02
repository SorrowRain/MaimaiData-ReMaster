import SwiftUI

/// Browsing and editing share the same cards, order and column layout.
struct RatingModuleDeck: View {
    let kinds: [RatingWidgetKind]
    let layout: RatingWidgetLayout
    let access: RatingToolAccess
    let editor: RatingPageEditor
    let onBeginEdit: (RatingWidgetKind) -> Void
    let data: RatingTileData
    let recap: RatingRecap?
    let archivePending: Bool
    let archiveSongs: [Int: SongData]
    let queued: Set<ChartRef>
    let onQueue: ((PracticeChart, Bool) -> Void)?
    let practice: PracticePage?
    let rolling: Bool
    let exportProgress: () -> String?
    let selections: [RatingWidgetKind: String]
    let select: (String) -> Void
    let shuffle: () -> Void
    let open: (RatingWidgetAction) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var lineupPage = 0
    @State private var rerolled: RatingLineup?

    @State private var drag = CardDrag()
    @Namespace private var coordinateSpace
    @Environment(\.layoutDirection) private var layoutDirection
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var motion: Animation? { reduceMotion ? nil : .snappy(duration: 0.24) }

    var body: some View {
        let preview = dragPreview
        let rows = RatingTileRow.make(kinds: preview?.order ?? kinds, cards: data.deck.cards,
                                      singleColumn: typeSize >= .xxLarge, layout: preview?.layout ?? layout)
        let tiles = rows.flatMap { [$0.first] + ($0.second.map { [$0] } ?? []) }
        let paired = Set(rows.filter { $0.second != nil }.flatMap { [$0.first.kind, $0.second?.kind].compactMap { $0 } })
        let held = drag.slots
        let heldIndex = held.flatMap { slots in tiles.firstIndex { $0.kind == slots.source } }
        RatingRows(counts: rows.map { $0.second == nil ? 1 : 2 }, heldIndex: heldIndex, origin: held?.origin) {
            ForEach(tiles) { item in
                let kind = item.kind
                let wide = held?.source == kind ? drag.wasWide : !paired.contains(kind)
                RatingEditableCell(kind: kind, editor: editor, drag: drag, onBegin: onBeginEdit) {
                    if kind.section == .score || kind.section == .tools {
                        tile(item, wide: wide)
                    } else {
                        // Keep the whole width responsive to a swipe, including a card's margins.
                        AppCard(padding: item.pagesGoals ? 0 : AppTheme.cardPadding) {
                            AppInsetGroup { tile(item, wide: wide) }
                                .padding(.vertical, item.pagesGoals ? AppTheme.cardPadding : 0)
                                .frame(maxHeight: .infinity, alignment: .topLeading)
                        }
                    }
                }
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(coordinateSpace)) } action: { frame in
                    drag.frames[kind] = frame
                    if kind == .practice { drag.surface?.rowMoved(to: frame.minY) }
                }
                .zIndex(held?.source == kind ? 1 : 0)
                .id(kind)
            }
            if preview != nil {
                let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)
                shape.fill(AppTheme.accent.opacity(0.08))
                    .overlay(shape.strokeBorder(AppTheme.accentText, lineWidth: AppTheme.Stroke.focus))
                    .zIndex(2)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
        .environment(\.ratingCardIsEditing, editor.editing)
        .coordinateSpace(name: coordinateSpace)
        .background {
            CardReorderGesture(editing: editor.editing, edge: AppTheme.rowMinHeight,
                onInstall: { drag.surface = $0 },
                canLift: { source(at: $0, tiles: tiles) != nil },
                lift: { point in
                    guard let kind = source(at: point, tiles: tiles), let origin = drag.frames[kind] else { return false }
                    if !editor.editing { onBeginEdit(kind) }
                    guard let draft = editor.draft, draft.position(of: kind) != nil else { return false }
                    let frames = drag.frames.filter { kinds.contains($0.key) }
                    let pairable: Set<RatingWidgetKind> = typeSize < .xxLarge ? Set(tiles.map(\.kind)) : []
                    drag.wasWide = !paired.contains(kind)
                    drag.session = editor.dragSession
                    drag.pickup = draft
                    drag.bottomProbe = nil
                    drag.target = .original
                    drag.translation = .zero
                    drag.slots = RatingDropSlots(source: kind, origin: origin, anchor: point, frames: frames,
                                                 pairable: pairable, rightToLeft: layoutDirection == .rightToLeft)
                    return true
                }, move: updateDrag, finish: endDrag)
        }
        .animation(motion, value: editor.editing)
        .animation(editor.editing ? motion : nil, value: kinds)
        .onChange(of: data.request.base) { _, _ in
            drag.surface?.releaseRow()
            rerolled = nil
            lineupPage = 0
        }
        .onChange(of: editor.editing) { _, editing in if !editing { endDrag(false) } }
        .onDisappear {
            drag.surface?.releaseRow()
            endDrag(false)
        }
    }

    private var dragPreview: (order: [RatingWidgetKind], layout: RatingWidgetLayout)? {
        guard let slots = drag.slots, drag.target != .original, let draft = drag.pickup,
              draft.layout == editor.draft?.layout, editor.dragSession == drag.session else { return nil }
        let result = draft.dropping(slots, at: drag.target)
        guard result != draft.layout else { return nil }
        return (draft.context.visible(result), result)
    }

    private func source(at point: CGPoint, tiles: [RatingTile]) -> RatingWidgetKind? {
        guard editor.acceptsCardGesture,
              let item = tiles.first(where: { drag.frames[$0.kind]?.contains(point) == true }) else { return nil }
        let overSwitcher = item.pagesGoals && drag.controls[item.kind]?.contains(point) == true
        return RatingCardHold.accepts(editing: editor.editing, overSwitcher: overSwitcher, travel: 0) ? item.kind : nil
    }

    private func updateDrag(_ point: CGPoint, _ translation: CGSize, _ bottom: Bool) {
        guard let slots = drag.slots else { return }
        let offset = CGSize(width: point.x - slots.anchor.x, height: point.y - slots.anchor.y)
        if drag.translation != offset { drag.translation = offset }
        let probe = CGPoint(x: slots.anchor.x + translation.width, y: slots.anchor.y + translation.height)
        // A new full row can grow the scrollable content while the finger is still at the bottom.
        if bottom { drag.bottomProbe = probe.y }
        else if let last = drag.bottomProbe, probe.y < last - AppTheme.Space.m { drag.bottomProbe = nil }
        let target = slots.landing(at: probe, keeping: drag.target, atBottom: drag.bottomProbe != nil,
                                   tolerance: AppTheme.Space.s)
        if target != drag.target { withAnimation(motion) { drag.target = target } }
    }

    private func endDrag(_ commit: Bool) {
        guard let slots = drag.slots else { return }
        withAnimation(motion) {
            if commit, editor.dragSession == drag.session, editor.editing, drag.pickup?.layout == editor.draft?.layout {
                editor.drop(slots, at: drag.target)
            }
            drag.translation = .zero
            drag.slots = nil
            drag.pickup = nil
            drag.target = .original
        }
    }

    @ViewBuilder private func tile(_ tile: RatingTile, wide: Bool) -> some View {
        Group {
            switch tile.kind {
            case .showcase:
                if let showcase = data.showcase {
                    RatingShowcaseTile(showcase: showcase, onBrowse: { open(.best(0)) },
                                       onChart: { open(.song($0)) }, exportProgress: exportProgress,
                                       onExport: { open(.tool(.export)) })
                }
            case .shortcuts:
                AppCard(padding: AppTheme.Space.s) {
                    RatingShortcutGrid(slots: access.shortcuts(layout), columns: 3, exportAvailable: data.request.base.hasScores,
                                       exportProgress: exportProgress) { open(.tool($0)) }
                }
            case .next:
                PlayQueueTile(scope: data.request.base.scope, open: open)
            case .practice:
                let lineup = rerolled ?? data.lineup
                RatingPracticeTile(page: practice, busy: rolling, shuffle: shuffle, open: open,
                                   lineup: lineup[lineupPage].rows,
                                   onReroll: {
                                       lineupPage = lineup[lineupPage].next
                                       let next = data.lineup.skipping(queued)
                                       rerolled = next
                                       if next[0].rows.isEmpty { shuffle() }
                                   },
                                   canReroll: lineup.canReroll, queued: queued, onQueue: onQueue.map { change in
                                       { chart, selected in
                                           if let y = drag.frames[.practice]?.minY { drag.surface?.preserveRow(at: y) }
                                           change(chart, selected)
                                       }
                                   })
            case .history, .changes, .plays:
                if let tool = tile.kind.shortcut {
                    RatingArchiveTile(tool: tool, recap: recap, pending: archivePending, wide: wide,
                                      songs: archiveSongs, open: open)
                }
            case .plate, .level, .near, .stars:
                if let tool = tile.kind.shortcut {
                    if tile.pagesGoals {
                        RatingGoalPager(tile: tile, tool: tool, wide: wide, selectedID: selections[tile.kind],
                                        select: select, open: open, coordinateSpace: coordinateSpace,
                                        measureSwitcher: { drag.controls[tile.kind] = $0 })
                    } else {
                        RatingGoalTile(tool: tool, card: tile.cards.first, suggested: tool == .near ? data.near : data.dx,
                                       wide: wide, open: open)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity)
    }
}

/// The card's actual view stays mounted. Only the lifted card's offset reads the
/// frame-by-frame translation; the deck changes when a slot is crossed.
@MainActor @Observable
private final class CardDrag {
    @ObservationIgnored weak var surface: CardReorderGesture.Probe?
    @ObservationIgnored var frames: [RatingWidgetKind: CGRect] = [:]
    @ObservationIgnored var controls: [RatingWidgetKind: CGRect] = [:]
    @ObservationIgnored var session: UUID?
    @ObservationIgnored var wasWide = false
    @ObservationIgnored var pickup: RatingLayoutDraft?
    @ObservationIgnored var bottomProbe: CGFloat?
    var slots: RatingDropSlots?
    var target = RatingDropTarget.original
    var translation: CGSize = .zero
}

/// Place the existing cards in one stable ForEach so moving between rows
/// doesn't rebuild a pager or reset the selected song.
private struct RatingRows: Layout {
    let counts: [Int]
    let heldIndex: Int?
    let origin: CGRect?

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(proposal.replacingUnspecifiedDimensions().width, subviews, at: nil)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        _ = arrange(bounds.width, subviews, at: bounds.origin)
    }

    private func arrange(_ width: CGFloat, _ views: Subviews, at base: CGPoint?) -> CGSize {
        let gap = AppTheme.cardSpacing
        let marker = counts.reduce(0, +)
        var y: CGFloat = 0
        var start = 0
        for count in counts {
            let side = count == 1 ? width : max(0, (width - gap) / 2)
            let range = start..<(start + count)
            guard range.upperBound <= views.count else { break }
            let proposed = ProposedViewSize(width: side, height: nil)
            let height = range.map { index in
                if index == heldIndex, let origin { return origin.height }
                return views[index].sizeThatFits(proposed).height
            }.max() ?? 0
            if let base {
                for index in range {
                    let frame = CGRect(x: CGFloat(index - start) * (side + gap), y: y, width: side, height: height)
                    if index == heldIndex && marker < views.count {
                        views[marker].place(at: CGPoint(x: base.x + frame.minX, y: base.y + frame.minY),
                                            proposal: ProposedViewSize(frame.size))
                    }
                    let rect = index == heldIndex ? origin ?? frame : frame
                    views[index].place(at: CGPoint(x: base.x + rect.minX, y: base.y + rect.minY),
                                       proposal: ProposedViewSize(rect.size))
                }
            }
            start += count
            y += height + gap
        }
        return CGSize(width: width, height: max(0, y - gap))
    }
}

/// The only reader of the per-frame translation. Moving the lifted card re-runs this modifier
/// and leaves the card's already built content alone.
private struct CardDragOffset: ViewModifier {
    let drag: CardDrag
    let held: Bool

    func body(content: Content) -> some View {
        content.offset(held ? drag.translation : .zero)
    }
}

private struct RatingEditableCell<Content: View>: View {
    let kind: RatingWidgetKind
    let editor: RatingPageEditor
    let drag: CardDrag
    let onBegin: (RatingWidgetKind) -> Void
    @ViewBuilder let content: () -> Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let held = drag.slots?.source == kind
        let editing = editor.editing
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)
        content()
            .contentShape(Rectangle())
            .allowsHitTesting(!editing)
            .accessibilityHidden(editing)
            .accessibilityAction(named: "编辑布局") { onBegin(kind) }
            .overlay {
                if editing {
                    let settings = editor.canConfigure(kind)
                    ZStack(alignment: .topLeading) {
                        Group {
                            if settings {
                                Button { if drag.slots == nil { editor.configure(kind) } } label: {
                                    Color.clear.contentShape(Rectangle())
                                }
                                .accessibilityHint("调整内容")
                            } else {
                                Color.clear.contentShape(Rectangle()).accessibilityElement(children: .ignore)
                            }
                        }
                        .accessibilityLabel(kind.title)
                        .accessibilityActions {
                            if let draft = editor.draft, let index = draft.position(of: kind) {
                                if index > 0 { Button("上移") { editor.moveBy(kind, delta: -1) } }
                                if index + 1 < draft.context.visible(draft.layout).count {
                                    Button("下移") { editor.moveBy(kind, delta: 1) }
                                }
                            }
                        }
                        .overlay {
                            if editor.focused == kind && drag.slots == nil {
                                shape.strokeBorder(AppTheme.accentText, lineWidth: AppTheme.Stroke.focus)
                                    .allowsHitTesting(false)
                            }
                        }
                        .overlay(alignment: .topTrailing) {
                            if settings {
                                badge("pencil.circle.fill")
                                    .offset(x: AppTheme.Space.l, y: -AppTheme.Space.l)
                                    .accessibilityHidden(true)
                                    .allowsHitTesting(false)
                            }
                        }
                        Button { if drag.slots == nil { editor.hide(kind) } } label: { badge("minus.circle.fill") }
                            .buttonStyle(.plain)
                            .offset(x: -AppTheme.Space.l, y: -AppTheme.Space.l)
                            .accessibilityLabel("移出" + kind.title)
                            .accessibilityHint("只从页面移出，保留目标和待打谱面")
                    }
                    .allowsHitTesting(drag.slots == nil)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.96)))
                }
            }
            .scaleEffect(held && !reduceMotion ? 1.025 : 1)
            .shadow(color: .black.opacity(held ? 0.18 : 0), radius: held ? AppTheme.Space.l : 0, y: AppTheme.Space.s)
            .animation(reduceMotion ? nil : .snappy(duration: 0.2), value: held)
            .modifier(CardDragOffset(drag: drag, held: held))
    }

    private func badge(_ name: String) -> some View {
        Image(systemName: name).symbolRenderingMode(.palette)
            .foregroundStyle(.white, Color.secondary)
            .font(AppTheme.Typography.heroTitle)
            .background(.background, in: Circle())
            .frame(width: AppTheme.rowMinHeight, height: AppTheme.rowMinHeight)
            .contentShape(Rectangle())
    }
}
