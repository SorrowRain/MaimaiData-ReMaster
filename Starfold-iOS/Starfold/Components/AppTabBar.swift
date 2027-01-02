import SwiftUI

/// The system TabView owns the three navigation stacks. On iPhone the
/// destinations and the current page's action share one bar owned by `MainTabView`.
enum AppRootTab: Int, CaseIterable {
    case catalog, rating, settings

    var title: String {
        switch self {
        case .catalog: "曲库"
        case .rating: "Rating 与查分"
        case .settings: "设置与数据"
        }
    }

    var symbol: String {
        switch self {
        case .catalog: "music.note.list"
        case .rating: "chart.bar.doc.horizontal"
        case .settings: "gearshape"
        }
    }

    @MainActor static var usesPhoneBar: Bool {
        if #available(iOS 26.1, *) { return UIDevice.current.userInterfaceIdiom == .phone }
        return false
    }
}

/// Only a real vertical pan may cross the threshold. New search results, a
/// keyboard resize, navigation and a horizontal pager must not reset the bar.
struct AppTabBarState: Equatable {
    private(set) var compact = false
    private var start: Int?

    mutating func setCompact(_ value: Bool) {
        start = nil
        compact = value
    }

    mutating func beginDrag(at offset: Int) { start = max(0, offset) }
    mutating func endDrag() { start = nil }

    mutating func scroll(to offset: Int, hasQuery: Bool) {
        guard let start, !hasQuery else { return }
        let distance = offset - start
        if !compact, distance >= 2 { setCompact(true) }
        else if compact, distance <= -2 || offset == 0 { setCompact(false) }
    }
}

enum AppTabAction {
    case search(keyword: String, count: Int?, edit: () -> Void, clear: () -> Void)
    case tools(open: () -> Void)

    var keyword: String {
        guard case .search(let value, _, _, _) = self else { return "" }
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var isSearch: Bool {
        if case .search = self { return true }
        return false
    }

    /// Closures are not comparable, so pages republish only when this changes.
    var signature: Signature {
        switch self {
        case .search(_, let count, _, _): Signature(isSearch: true, keyword: keyword, count: count)
        case .tools: Signature(isSearch: false, keyword: "", count: nil)
        }
    }

    struct Signature: Equatable {
        let isSearch: Bool
        let keyword: String
        let count: Int?
    }
}

/// One shared bar is owned by `MainTabView`. Each root page publishes its
/// action and hidden state here, so switching tabs animates the same view
/// instead of swapping one bar for another.
@MainActor @Observable
final class AppTabBarController {
    private(set) var selected: AppRootTab = .catalog
    private(set) var actions: [AppRootTab: AppTabAction] = [:]
    private(set) var hiddenTabs: Set<AppRootTab> = []
    private(set) var compact = false
    @ObservationIgnored private var scrollState = AppTabBarState()

    var action: AppTabAction? { actions[selected] }
    var isHidden: Bool { hiddenTabs.contains(selected) }
    var hasQuery: Bool { action?.keyword.isEmpty == false }

    private func syncCompact() {
        if compact != scrollState.compact { compact = scrollState.compact }
    }

    func select(_ tab: AppRootTab) {
        guard tab != selected else { return }
        selected = tab
        scrollState.setCompact(hasQuery)
        syncCompact()
    }

    func publish(_ action: AppTabAction?, for tab: AppRootTab) {
        let queryBefore = tab == selected && hasQuery
        actions[tab] = action
        if tab == selected, hasQuery != queryBefore {
            scrollState.setCompact(hasQuery)
            syncCompact()
        }
    }

    func setHidden(_ hidden: Bool, for tab: AppRootTab) {
        guard hiddenTabs.contains(tab) != hidden else { return }
        if hidden { hiddenTabs.insert(tab) } else { hiddenTabs.remove(tab) }
        guard tab == selected else { return }
        if hidden {
            scrollState.endDrag()
        } else {
            scrollState.setCompact(hasQuery)
            syncCompact()
        }
    }

    func setCompact(_ value: Bool) {
        scrollState.setCompact(value)
        syncCompact()
    }

    func beginDrag(from tab: AppRootTab, at offset: Int) {
        guard tab == selected, !isHidden, action != nil, !hasQuery else { return }
        scrollState.beginDrag(at: offset)
    }

    func endDrag() { scrollState.endDrag() }

    func scroll(from tab: AppRootTab, to offset: Int) {
        guard tab == selected else { return }
        scrollState.scroll(to: offset, hasQuery: hasQuery)
        syncCompact()
    }
}

@available(iOS 26.1, *)
struct AppPhoneBar: View {
    private static let selectedPillOpacity = 0.17

    let controller: AppTabBarController
    @Binding var selection: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl
    @Namespace private var tabNamespace

    private var tab: AppRootTab { controller.selected }
    private var action: AppTabAction? { controller.action }
    private var compact: Bool { controller.compact && !voiceOver && !switchControl }
    private var hasQuery: Bool { controller.hasQuery }
    private var motion: Animation? { reduceMotion ? nil : .snappy(duration: 0.32) }
    private var diameter: CGFloat {
        if compact { return AppTheme.rowMinHeight }
        return hasQuery ? AppTheme.rowMinHeight + AppTheme.Space.xs : AppTheme.tabBarHeight
    }

    private struct Layout: Equatable {
        let tab: AppRootTab
        let action: AppTabAction.Signature?
        let compact: Bool
    }

    var body: some View {
        GeometryReader { bounds in
            let room = bounds.size.width
            let wideAction = action?.isSearch == true && (compact || hasQuery)
            let gap = AppTheme.Space.s
            let fullWidth = action == nil ? min(room, AppTheme.tabGroupWidth) : max(0, room - gap - diameter)
            let width = compact ? diameter : (hasQuery ? min(fullWidth, diameter * 3) : fullWidth)
            HStack(spacing: 0) {
                destinations(width: width)
                if let action {
                    Spacer(minLength: gap)
                    actionButton(action, wide: wideAction)
                        .frame(width: wideAction ? max(0, room - width - gap) : diameter, height: diameter)
                        .appGlass(in: Capsule())
                        .transition(.opacity.combined(with: .scale(scale: 0.8, anchor: .trailing)))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        }
        // Constant reservation prevents the scroll view from chasing a moving safe area.
        .frame(height: AppTheme.tabBarHeight)
        .padding(.horizontal, AppTheme.tabBarInset)
        .appDenseDynamicType()
        .animation(motion, value: Layout(tab: tab, action: action?.signature, compact: compact))
    }

    private func destinations(width: CGFloat) -> some View {
        let inset = compact ? 0 : AppTheme.Space.xs
        let slot = max(0, (width - 2 * inset) / CGFloat(AppRootTab.allCases.count))
        return HStack(spacing: 0) {
            ForEach(AppRootTab.allCases, id: \.self) { item in
                let current = item == tab
                if current || !compact {
                    Button {
                        if compact {
                            controller.setCompact(false)
                        } else {
                            withAnimation(motion) {
                                controller.select(item)
                                selection = item.rawValue
                            }
                        }
                    } label: {
                        VStack(spacing: AppTheme.Space.xxs) {
                            Image(systemName: item.symbol)
                                .symbolVariant(current ? .fill : .none)
                                .font(AppTheme.Typography.tabSymbol)
                                .fixedSize()
                            if !compact && !hasQuery {
                                Text(item.title).font(AppTheme.Typography.caption2Semibold)
                                    .lineLimit(1).minimumScaleFactor(0.8)
                                    .transition(.opacity)
                            }
                        }
                        .foregroundStyle(current ? AppTheme.accentText : Color.primary)
                        .frame(width: compact ? diameter : slot, height: diameter - 2 * inset)
                        .background {
                            if current && !compact {
                                Capsule()
                                    .fill(.secondary.opacity(Self.selectedPillOpacity))
                                    .matchedGeometryEffect(id: "selectedTab", in: tabNamespace)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(item.title)
                    .accessibilityHint(compact ? "展开底部导航" : "")
                    .accessibilityAddTraits(current ? .isSelected : [])
                    .transition(.opacity.combined(with: .scale(scale: 0.8)))
                }
            }
        }
        .padding(inset)
        .frame(width: width, height: diameter)
        .clipShape(Capsule())
        .appGlass(in: Capsule(), interactive: false)
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isTabBar)
    }

    @ViewBuilder private func actionButton(_ action: AppTabAction, wide: Bool) -> some View {
        switch action {
        case .tools(let open):
            Button(action: open) {
                Image(systemName: "square.grid.2x2").font(AppTheme.Typography.tabSymbol)
                    .frame(maxWidth: .infinity, maxHeight: .infinity).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("全部工具")
        case .search(_, let count, let edit, let clear):
            HStack(spacing: 0) {
                Button(action: edit) {
                    HStack(spacing: AppTheme.Space.s) {
                        Image(systemName: "magnifyingglass")
                            .font(wide ? AppTheme.Typography.songTitle : AppTheme.Typography.tabSymbol)
                        if wide {
                            let layout = compact
                                ? AnyLayout(HStackLayout(spacing: AppTheme.Space.s))
                                : AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
                            layout {
                                Text(hasQuery ? action.keyword : "搜索曲库")
                                    .font(AppTheme.Typography.rowTitle)
                                    .lineLimit(1).truncationMode(.middle)
                                if hasQuery, let count {
                                    if compact { Spacer(minLength: 0) }
                                    Text("\(count) 首").font(AppTheme.Typography.tag)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1).minimumScaleFactor(0.8)
                                        .layoutPriority(1)
                                }
                            }
                            .transition(.opacity)
                        }
                    }
                    .padding(.leading, hasQuery ? AppTheme.Space.l : 0)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: hasQuery ? .leading : .center)
                    .contentShape(Rectangle())
                }
                .accessibilityLabel("搜索曲库")
                .accessibilityValue(hasQuery ? action.keyword + (count.map { "，共 \($0) 首" } ?? "") : "")
                if hasQuery {
                    Button(action: clear) {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                            .frame(width: AppTheme.rowMinHeight, height: diameter)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("清除搜索词，\(action.keyword)")
                }
            }
            .buttonStyle(.plain)
            .clipShape(Capsule())
        }
    }
}

private struct AppTabBarModifier: ViewModifier {
    let tab: AppRootTab
    let action: AppTabAction?
    let hidden: Bool
    let onDrag: () -> Void
    @Environment(AppTabBarController.self) private var controller: AppTabBarController?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl

    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 26.1, *), AppRootTab.usesPhoneBar {
            let reserved = hidden ? 0 : AppTheme.tabBarHeight
            content
                .contentMargins(.bottom, reserved, for: .scrollContent)
                .contentMargins(.bottom, reserved, for: .scrollIndicators)
                .animation(reduceMotion ? nil : .snappy(duration: 0.32), value: hidden)
                .onScrollGeometryChange(for: Int.self) { geometry in
                    Self.offset(geometry)
                } action: { _, new in
                    controller?.scroll(from: tab, to: new)
                }
                .onScrollPhaseChange { _, phase, context in
                    if phase == .interacting {
                        onDrag()
                        if !voiceOver && !switchControl {
                            controller?.beginDrag(from: tab, at: Self.offset(context.geometry))
                        }
                    } else {
                        controller?.endDrag()
                    }
                }
                .onChange(of: action?.signature, initial: true) { _, _ in controller?.publish(action, for: tab) }
                .onChange(of: reduceMotion) { _, _ in controller?.publish(action, for: tab) }
                .onChange(of: hidden, initial: true) { _, value in controller?.setHidden(value, for: tab) }
        } else {
            content
        }
    }

    @available(iOS 26.1, *)
    private static func offset(_ geometry: ScrollGeometry) -> Int {
        Int(max(0, geometry.contentOffset.y + geometry.contentInsets.top) / AppTheme.Space.m)
    }
}

extension View {
    /// Publishes this root page's action and hidden state to the shared bar.
    /// `hidden` must also be true while the page is covered by a pushed route.
    func appTabBar(_ tab: AppRootTab, action: AppTabAction? = nil,
                   hidden: Bool = false, onDrag: @escaping () -> Void = {}) -> some View {
        modifier(AppTabBarModifier(tab: tab, action: action, hidden: hidden, onDrag: onDrag))
    }
}
