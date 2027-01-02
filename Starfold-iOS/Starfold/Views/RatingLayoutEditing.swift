import SwiftUI

extension EnvironmentValues {
    // In-flight gestures can finish after the board has entered edit mode.
    @Entry var ratingCardIsEditing = false
}

/// Interaction state shared by the inline canvas, toolbar and inspector.
@MainActor @Observable
final class RatingPageEditor {
    enum Prompt { case discard, reset }
    struct Panel: Identifiable {
        let kind: RatingWidgetKind?
        var id: String { kind?.id ?? "library" }
    }

    private(set) var dragSession = UUID()
    private(set) var draft: RatingLayoutDraft?
    private(set) var focused: RatingWidgetKind?
    private(set) var destination: RatingWidgetKind?
    private var revealAfterDismissal: RatingWidgetKind?
    private(set) var panel: Panel?
    var prompt: Prompt?
    /// Player and region with a qualifying distance chart, reported by the page that projected it.
    var nearScope: String?
    var editing: Bool { draft != nil }
    var acceptsCardGesture: Bool { panel == nil && prompt == nil }

    func start(_ value: RatingLayoutDraft, at kind: RatingWidgetKind?) {
        guard !editing else { return }
        dragSession = UUID()
        draft = value
        focused = kind
        if value.context.visible(value.layout).isEmpty { library() }
    }

    func close() {
        panel = nil
        prompt = nil
        revealAfterDismissal = nil
        destination = nil
        focused = nil
        draft = nil
    }

    func cancel() {
        if draft?.isDirty == true { prompt = .discard } else { close() }
    }

    func library() { panel = Panel(kind: nil) }

    func canConfigure(_ kind: RatingWidgetKind) -> Bool {
        guard let draft, draft.position(of: kind) != nil else { return false }
        return kind == .shortcuts || (draft.context.groups[kind]?.count ?? 0) > 1
    }

    func configure(_ kind: RatingWidgetKind) {
        guard canConfigure(kind) else { return }
        focused = kind
        panel = Panel(kind: kind)
    }

    func dismissPanel() { panel = nil }

    func panelDidDismiss() {
        // A newly added card gets its scroll anchor after the sheet has begun to close.
        guard let unit = revealAfterDismissal else { return }
        revealAfterDismissal = nil
        destination = unit
    }

    func apply(_ next: RatingWidgetLayout) {
        guard let current = draft, current.layout != next else { return }
        destination = nil
        revealAfterDismissal = nil
        draft?.apply(next)
        if let focused, draft?.position(of: focused) == nil { self.focused = nil }
    }

    func undo() {
        draft?.undo()
        focused = nil
        destination = nil
        revealAfterDismissal = nil
    }

    func hide(_ kind: RatingWidgetKind) {
        guard let draft else { return }
        apply(draft.context.hiding(draft.layout, kind: kind))
        UIAccessibility.post(notification: .announcement, argument: "已移出页面，可以撤销")
    }

    func move(_ source: RatingWidgetKind, onto target: RatingWidgetKind) {
        guard let draft else { return }
        let next = draft.moving(source, onto: target)
        guard next != draft.layout else { return }
        apply(next)
        locate(source)
    }

    func drop(_ slots: RatingDropSlots, at target: RatingDropTarget) {
        guard acceptsCardGesture, let draft else { return }
        let next = draft.dropping(slots, at: target)
        guard next != draft.layout else { return }
        apply(next)
        locate(slots.source)
    }

    func moveBy(_ kind: RatingWidgetKind, delta: Int) {
        guard let draft, let index = draft.position(of: kind) else { return }
        let updated = draft.context.moved(draft.layout, kind: kind, to: index + delta)
        guard updated != draft.layout else { return }
        apply(updated)
        locate(kind)
    }

    func locate(_ kind: RatingWidgetKind) {
        guard draft?.position(of: kind) != nil else { return }
        focused = kind
        if panel != nil {
            revealAfterDismissal = kind
            panel = nil
        } else {
            destination = kind
        }
    }

    func located() { destination = nil }
}

struct RatingEditToolbar: ToolbarContent {
    let editor: RatingPageEditor
    let save: () -> Void

    @ToolbarContentBuilder var body: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) { Button("取消", action: editor.cancel) }
        ToolbarItem(placement: .confirmationAction) { Button("完成", action: save) }
        if let draft = editor.draft {
            ToolbarItemGroup(placement: .bottomBar) {
                Button(action: editor.library) {
                    Label("添加小组件", systemImage: "plus").labelStyle(.titleAndIcon)
                }
                Spacer()
                Button("撤销", systemImage: "arrow.uturn.backward", action: editor.undo)
                    .disabled(!draft.canUndo)
                Menu {
                    Button("恢复自动排序", systemImage: "arrow.up.arrow.down") {
                        editor.apply(draft.layout.automaticOrder())
                    }
                    .disabled(!draft.layout.hasCustomOrder)
                    Button("恢复默认布局", systemImage: "arrow.counterclockwise", role: .destructive) {
                        editor.prompt = .reset
                    }
                    .disabled(draft.layout == .standard)
                } label: {
                    Label("布局选项", systemImage: "ellipsis")
                }
            }
        }
    }
}

/// Sheet changes stay in the page draft. Only the main toolbar can save it.
struct RatingEditPresentation: ViewModifier {
    let editor: RatingPageEditor
    @Environment(\.dynamicTypeSize) private var typeSize

    func body(content: Content) -> some View {
        content
            .sheet(item: Binding(get: { editor.panel }, set: { if $0 == nil { editor.dismissPanel() } }),
                   onDismiss: editor.panelDidDismiss) { panel in
                if let draft = editor.draft {
                    RatingWidgetEditor(kind: panel.kind, layout: draft.layout, context: draft.context,
                                       onApply: editor.apply, onLocate: editor.locate, onClose: editor.dismissPanel)
                        .dynamicTypeSize(typeSize)
                }
            }
            .alert("放弃本次布局修改？", isPresented: prompt(.discard)) {
                Button("继续编辑", role: .cancel) {}
                Button("放弃修改", role: .destructive) { editor.close() }
            } message: {
                Text("页面会恢复到编辑前的样子。")
            }
            .alert("恢复默认布局？", isPresented: prompt(.reset)) {
                Button("取消", role: .cancel) {}
                Button("恢复默认布局", role: .destructive) { editor.apply(.standard) }
            } message: {
                Text("恢复所有可用组件、默认顺序和快捷工具。目标和待打谱面会保留。")
            }
    }

    private func prompt(_ value: RatingPageEditor.Prompt) -> Binding<Bool> {
        Binding(get: { editor.prompt == value }, set: { if !$0, editor.prompt == value { editor.prompt = nil } })
    }
}

private struct RatingWidgetIcon: View {
    let item: RatingWidgetKind

    var body: some View {
        let side = AppTheme.IconTileSize.row
        if let tool = item.shortcut {
            ShortcutIcon(tool: tool, size: side)
        } else {
            AppIconTile(icon: "square.grid.3x2.fill", size: side)
        }
    }
}

/// A sheet edits the page's current draft. The page owns undo, saving and navigation.
private struct RatingWidgetEditor: View {
    private struct ShortcutSlot: Identifiable { let id: Int }

    let kind: RatingWidgetKind?
    let layout: RatingWidgetLayout
    let context: RatingLayoutContext
    let onApply: (RatingWidgetLayout) -> Void
    let onLocate: (RatingWidgetKind) -> Void
    let onClose: () -> Void
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var editingSlot: ShortcutSlot?
    @ScaledMetric(relativeTo: .caption) private var choiceWidth = AppTheme.rowMinHeight + AppTheme.Space.xl * 2

    var body: some View {
        let visible = context.visible(layout)
        let available = RatingWidgetKind.allCases.filter {
            context.access.allows($0) && !visible.contains($0)
        }
        let needsSpace = typeSize >= .xxLarge || (kind == nil && available.count > 4)
        AppBottomSheet(title: kind?.title ?? "添加小组件", detents: needsSpace ? [.large] : [.medium, .large],
                       onClose: onClose) {
            VStack(spacing: AppTheme.cardSpacing) {
                if let kind {
                    if kind == .shortcuts { shortcuts } else { targets(kind) }
                } else {
                    library(available)
                }
            }
        }
    }

    @ViewBuilder
    private func library(_ available: [RatingWidgetKind]) -> some View {
        if available.isEmpty {
            Text("所有可用小组件都已添加。")
                .font(AppTheme.Typography.bodySecondary)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
        } else {
            AppCard {
                AppInsetGroup {
                    VStack(spacing: 0) {
                        ForEach(available) { item in
                            if item != available.first { AppInsetDivider() }
                            addRow(item)
                        }
                    }
                }
            }
        }
    }

    private func addRow(_ item: RatingWidgetKind) -> some View {
        let title = item.title
        let detail = item.detail
        return Button {
            onApply(context.adding(layout, kind: item))
            onLocate(item)
        } label: {
            AppInsetRowLayout(leading: { RatingWidgetIcon(item: item) }) {
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    Text(title).font(AppTheme.Typography.rowTitle).foregroundStyle(.primary)
                    Text(detail).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                }
                .multilineTextAlignment(.leading)
            } trailing: {
                Image(systemName: "plus.circle.fill")
                    .font(AppTheme.Typography.heroTitle)
                    .foregroundStyle(AppTheme.accentText(for: .sheet))
                    .accessibilityHidden(true)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("添加\(title)")
        .accessibilityHint(detail)
    }

    @ViewBuilder
    private func targets(_ item: RatingWidgetKind) -> some View {
        if let members = context.groups[item], members.count > 1 {
            let count = layout.counts(context.groups)[item] ?? 0
            AppGroupedSection(title: "显示的目标 · \(count)/\(members.count)", footer: "隐藏全部目标后，可从「添加小组件」恢复。") {
                AppInsetGroup {
                    VStack(spacing: 0) {
                        ForEach(members) { member in
                            if member.id != members.first?.id { AppInsetDivider() }
                            AppInsetToggleRow(title: member.title, isOn: Binding(
                                get: { layout.shows(member.id) },
                                set: { shown in
                                    guard shown != layout.shows(member.id) else { return }
                                    var next = layout
                                    next.toggleMember(member.id)
                                    onApply(next)
                                    if !context.visible(next).contains(item) { onClose() }
                                }
                            ))
                        }
                    }
                }
            }
        }
    }

    private var shortcuts: some View {
        let tools = context.access.shortcuts(layout)
        let columns = typeSize >= .xxLarge ? 1 : 3
        return AppGroupedSection(title: "工具格数", footer: "点选要更换的格子。选中已用工具会交换位置。") {
            VStack(spacing: AppTheme.Space.m) {
                AppSegmentedControl(options: ["三格", "六格"], selectedIndex: tools.count == 3 ? 0 : 1) { choice in
                    update { $0.resizeShortcuts(choice == 0 ? 3 : 6) }
                }
                .appDenseDynamicType()
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: AppTheme.Space.s), count: columns),
                          spacing: AppTheme.Space.s) {
                    ForEach(tools.indices, id: \.self) { index in
                        shortcutSlot(tools[index], at: index)
                    }
                }
            }
        }
        .sheet(item: $editingSlot) { slot in
            shortcutPicker(at: slot.id, tools: tools)
        }
    }

    private func shortcutSlot(_ tool: RatingShortcut, at index: Int) -> some View {
        Button {
            editingSlot = ShortcutSlot(id: index)
        } label: {
            AppInsetGroup(style: .filled, padding: AppTheme.Space.xs) {
                VStack(spacing: AppTheme.Space.xs) {
                    ShortcutIcon(tool: tool, size: AppTheme.IconTileSize.row)
                    Text(tool.title)
                        .font(AppTheme.Typography.cellTitle)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(AppTheme.accentText(for: .sheet))
                }
                .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                .padding(.vertical, AppTheme.Space.xs)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("第 \(index + 1) 格，\(tool.title)")
        .accessibilityHint("更换快捷工具")
    }

    private func shortcutPicker(at index: Int, tools: [RatingShortcut]) -> some View {
        let sizing: GridItem.Size = typeSize.isAccessibilitySize ? .flexible() : .adaptive(minimum: choiceWidth)
        let column = GridItem(sizing, spacing: AppTheme.Space.xs, alignment: .top)
        return AppBottomSheet(title: "更换第 \(index + 1) 格", onClose: { editingSlot = nil }) {
            VStack(spacing: AppTheme.cardSpacing) {
                ForEach(context.access.shortcutGroups, id: \.title) { group in
                    AppGroupedSection(title: group.title, padding: AppTheme.Space.s) {
                        LazyVGrid(columns: [column], spacing: AppTheme.Space.s) {
                            ForEach(group.tools) { choice in
                                shortcutChoice(choice, at: index, tools: tools)
                            }
                        }
                    }
                }
            }
        }
    }

    private func shortcutChoice(_ choice: RatingShortcut, at index: Int, tools: [RatingShortcut]) -> some View {
        let current = tools[safe: index] == choice
        let swap = context.access.shortcutSwapIndex(choice, at: index, in: layout).map { position in
            tools.indices.contains(position) ? "第 \(position + 1) 格" : "第 \(position + 1) 格已收起"
        }
        let status = current ? "当前" : swap
        return Button {
            editingSlot = nil
            update { $0.setShortcut(choice, at: index, access: context.access) }
        } label: {
            VStack(spacing: AppTheme.Space.xs) {
                ShortcutIcon(tool: choice, size: AppTheme.IconTileSize.row)
                Text(choice.title)
                    .font(AppTheme.Typography.cellTitle)
                    .foregroundStyle(current ? AppTheme.accentText(for: .sheet) : Color.primary)
                if let status {
                    Text(status)
                        .font(AppTheme.Typography.caption2Semibold)
                        .foregroundStyle(current ? AppTheme.accentText(for: .sheet) : Color.secondary)
                }
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
            .padding(.vertical, AppTheme.Space.xs)
            .contentShape(Rectangle())
        }
        .buttonStyle(ScalePressButtonStyle())
        .disabled(current || !context.access.allows(choice))
        .accessibilityLabel(choice.title)
        .accessibilityValue(current ? "当前" : swap.map { "交换位置，" + $0 } ?? "")
        .accessibilityAddTraits(current ? .isSelected : [])
    }

    private func update(_ change: (inout RatingWidgetLayout) -> Void) {
        var next = layout
        change(&next)
        if next != layout { onApply(next) }
    }
}
