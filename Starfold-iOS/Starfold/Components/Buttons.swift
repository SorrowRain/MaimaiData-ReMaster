import SwiftUI

/// A compact, dark-only rail shared by full-screen chart previews.
struct PreviewDifficultyPicker: View {
    let charts: [ResolvedChart]
    let selectedIndex: Int
    let isEnabled: Bool
    let onSelect: (Int) -> Void

    var body: some View {
        HStack(spacing: 0) {
            ForEach(charts) { chart in
                let selected = chart.index == selectedIndex
                let label = chart.recordLevelIndex >= 10
                    ? "\(chart.kanji ?? "宴") \(chart.index + 1)P"
                    : chart.difficulty.shortName
                Button {
                    if !selected { onSelect(chart.index) }
                } label: {
                    Text(label)
                        .font(AppTheme.Typography.captionBold)
                        .lineLimit(1)
                        .minimumScaleFactor(0.72)
                        .foregroundStyle(selected ? AppTheme.Palette.pageDark : Color.white.opacity(0.78))
                        .padding(.horizontal, AppTheme.Space.xs)
                        .frame(maxWidth: .infinity, minHeight: 36)
                        .background(selected ? chart.difficulty.boardMainColor : Color.clear, in: Capsule())
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(label)，等级 \(chart.level)")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(.horizontal, AppTheme.Space.xs)
        .background(AppTheme.Palette.raisedDark.opacity(0.8), in: Capsule())
        .overlay(Capsule().strokeBorder(.white.opacity(0.12), lineWidth: 1))
        .appDenseDynamicType()
        .disabled(!isEnabled)
        .sensoryFeedback(.selection, trigger: selectedIndex)
    }
}

struct AppSegmentedTrack<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    let segmentCount: Int
    let selectedIndex: Int
    var selectionPosition: CGFloat? = nil
    let onSelect: (Int) -> Void
    @ViewBuilder let content: (Int, CGFloat) -> Content

    var body: some View {
        let position = selectionPosition ?? CGFloat(selectedIndex)

        HStack(spacing: 0) {
            ForEach(0..<segmentCount, id: \.self) { index in
                Button {
                    onSelect(index)
                } label: {
                    content(index, position)
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(index == selectedIndex ? .isSelected : [])
            }
        }
        .background {
            GeometryReader { geometry in
                let segmentWidth = geometry.size.width / CGFloat(segmentCount)
                Capsule()
                    .fill(colorScheme == .dark ? AppTheme.Palette.raisedDark : AppTheme.Palette.surfaceLight)
                    .shadow(color: .black.opacity(colorScheme == .dark ? 0.25 : 0.08), radius: 2, y: 1)
                    .frame(width: segmentWidth)
                    .offset(x: segmentWidth * position)
                    .animation(selectionPosition == nil ? .snappy(duration: 0.2) : nil, value: selectedIndex)
            }
        }
        .padding(2)
        .background(Color(.tertiarySystemFill), in: Capsule())
    }
}

struct AppSegmentedControl: View {
    let options: [String]
    let selectedIndex: Int
    var selectionPosition: CGFloat? = nil
    let onSelect: (Int) -> Void

    var body: some View {
        AppSegmentedTrack(
            segmentCount: options.count,
            selectedIndex: selectedIndex,
            selectionPosition: selectionPosition,
            onSelect: onSelect
        ) { index, position in
            Text(options[index])
                .font(AppTheme.Typography.inlineAction)
                .foregroundStyle(index == Int(position.rounded()) ? .primary : .secondary)
                .lineLimit(1)
                .frame(maxWidth: .infinity, minHeight: 36)
        }
    }
}

/// Scroll-driven pager measurements. Held by reference so a scroll frame re-evaluates only
/// `PagerTabs` and `PagerHeight`, never the page content.
@Observable
final class PagerMetrics<Page: Hashable> {
    private var interpolation: CGFloat?
    var heights: [Page: CGFloat] = [:]
    /// False until the scroll view has really reached a non-zero initial page.
    @ObservationIgnored var isPlaced: Bool
    @ObservationIgnored var didCorrectPlacement = false
    @ObservationIgnored private var transitionTarget: Int?
    @ObservationIgnored private var transitionMoved = false

    init(position: CGFloat = 0) {
        isPlaced = position == 0
    }

    /// Hold the current visual position across the frame between a tab tap and the
    /// scroll view's first animated offset report so the thumb never teleports and snaps back.
    func beginTransition(from position: CGFloat, to target: Int) {
        interpolation = position
        transitionTarget = target
        transitionMoved = false
    }

    func clearTransition() {
        transitionTarget = nil
        transitionMoved = false
        interpolation = nil
    }

    // The scroll view can re-report the previous page's origin during navigation.
    // Only fractional measurements describe a transition. On a settled page the
    // highlight, accessibility selection and height all follow the same page ID.
    func measure(_ offset: CGFloat) {
        guard offset.isFinite else {
            clearTransition()
            return
        }
        if abs(offset - offset.rounded()) > 0.001 {
            if transitionTarget != nil { transitionMoved = true }
            interpolation = offset
        } else if let target = transitionTarget {
            if transitionMoved || abs(offset - CGFloat(target)) <= 0.001 {
                clearTransition()
            }
        } else {
            interpolation = nil
        }
    }

    func position(for selectedIndex: Int) -> CGFloat {
        if let target = transitionTarget, target != selectedIndex {
            return CGFloat(selectedIndex)
        }
        return interpolation ?? CGFloat(selectedIndex)
    }
}

private struct PagerTabs<Page: Hashable>: View {
    let options: [String]
    let selectedIndex: Int
    let metrics: PagerMetrics<Page>
    let onSelect: (Int) -> Void

    var body: some View {
        AppSegmentedControl(
            options: options,
            selectedIndex: selectedIndex,
            selectionPosition: metrics.position(for: selectedIndex),
            onSelect: onSelect
        )
    }
}

private struct PagerHeight<Page: Hashable>: ViewModifier {
    let pages: [Page]
    let selectedIndex: Int
    let metrics: PagerMetrics<Page>
    /// A pager that fills its height has nothing to size and never reads the scroll position.
    let isEnabled: Bool

    func body(content: Content) -> some View {
        if isEnabled {
            content.frame(height: height, alignment: .top)
        } else {
            content
        }
    }

    private var height: CGFloat? {
        // Equal pages need no interpolation, so a swipe between them leaves the height untouched.
        if let first = pages.first.flatMap({ metrics.heights[$0] }),
           pages.allSatisfy({ page in metrics.heights[page].map { abs($0 - first) < 0.5 } == true }) {
            return first
        }
        let position = min(max(metrics.position(for: selectedIndex), 0), CGFloat(pages.count - 1))
        let lowerIndex = Int(position)
        let upperIndex = min(lowerIndex + 1, pages.count - 1)
        guard let lowerHeight = metrics.heights[pages[lowerIndex]] else { return nil }
        let upperHeight = metrics.heights[pages[upperIndex]] ?? lowerHeight
        guard abs(upperHeight - lowerHeight) >= 0.5 else { return lowerHeight }
        return lowerHeight + (upperHeight - lowerHeight) * (position - CGFloat(lowerIndex))
    }
}

struct AppSegmentedPager<Page: Hashable, Content: View>: View {
    let pages: [Page]
    let accessibilityTitle: String
    let horizontalPadding: CGFloat
    let title: (Page) -> String
    let content: (Page) -> Content
    /// External controlled selection; `nil` in the uncontrolled variant.
    private let controlledSelection: Binding<Page>?
    private var showsTabs = true
    /// Full-page lists keep their own vertical scroll position per tab.
    private let fillsHeight: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.layoutDirection) private var layoutDirection
    @State private var selectedPage: Page?
    @State private var metrics = PagerMetrics<Page>()
    /// Page index the scroll view must open on; cleared once it is there.
    @State private var placementIndex: Int?

    init(
        pages: [Page],
        accessibilityTitle: String = "",
        horizontalPadding: CGFloat = 0,
        fillsHeight: Bool = false,
        title: @escaping (Page) -> String,
        @ViewBuilder content: @escaping (Page) -> Content
    ) {
        self.pages = pages
        self.accessibilityTitle = accessibilityTitle
        self.horizontalPadding = horizontalPadding
        self.fillsHeight = fillsHeight
        self.title = title
        self.content = content
        self.controlledSelection = nil
        _selectedPage = State(initialValue: pages.first)
    }

    /// Controlled variant: `selection` is the source of truth. The internal
    /// scroll position and metrics start directly on the bound page (no
    /// flash back to page 0) and stay in sync both ways without looping:
    /// swipe/tap writes back only on a real difference, and an external
    /// change is applied only when it differs from the internal page.
    init(
        pages: [Page],
        selection: Binding<Page>,
        accessibilityTitle: String = "",
        horizontalPadding: CGFloat = 0,
        showsTabs: Bool = true,
        fillsHeight: Bool = false,
        title: @escaping (Page) -> String,
        @ViewBuilder content: @escaping (Page) -> Content
    ) {
        self.pages = pages
        self.accessibilityTitle = accessibilityTitle
        self.horizontalPadding = horizontalPadding
        self.fillsHeight = fillsHeight
        self.title = title
        self.content = content
        self.controlledSelection = selection
        self.showsTabs = showsTabs
        let initialPage = pages.contains(selection.wrappedValue) ? selection.wrappedValue : pages.first
        _selectedPage = State(initialValue: initialPage)
        let initialIndex = initialPage.flatMap { pages.firstIndex(of: $0) } ?? 0
        _metrics = State(initialValue: PagerMetrics(position: CGFloat(initialIndex)))
        _placementIndex = State(initialValue: initialIndex > 0 ? initialIndex : nil)
    }

    var body: some View {
        if let firstPage = pages.first {
            let currentPage = selectedPage ?? firstPage
            let selectedIndex = pages.firstIndex(of: currentPage) ?? 0
            let count = CGFloat(pages.count)
            let isRTL = layoutDirection == .rightToLeft

            VStack(spacing: AppTheme.cardSpacing) {
                if showsTabs {
                    PagerTabs(
                        options: pages.map(title),
                        selectedIndex: selectedIndex,
                        metrics: metrics
                    ) { index in
                        finishPlacement()
                        if !reduceMotion && index != selectedIndex {
                            metrics.beginTransition(from: metrics.position(for: selectedIndex), to: index)
                        } else {
                            metrics.clearTransition()
                        }
                        withAnimation(reduceMotion ? nil : .snappy(duration: 0.25)) {
                            selectedPage = pages[index]
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityLabel(accessibilityTitle)
                    .padding(.horizontal, horizontalPadding)
                }

                ScrollViewReader { proxy in
                    ScrollView(.horizontal) {
                        HStack(alignment: .top, spacing: 0) {
                            ForEach(pages, id: \.self) { page in
                                content(page)
                                    .padding(.horizontal, horizontalPadding)
                                    .containerRelativeFrame(.horizontal)
                                    .fixedSize(horizontal: false, vertical: !fillsHeight)
                                    .onGeometryChange(for: CGFloat.self) { fillsHeight ? 0 : $0.size.height } action: { height in
                                        if !fillsHeight { metrics.heights[page] = height }
                                    }
                                    .id(page)
                            }
                        }
                        .scrollTargetLayout()
                        .onGeometryChange(for: CGFloat?.self) { geometry in
                            let frame = geometry.frame(in: .scrollView(axis: .horizontal))
                            let width = frame.width / count
                            guard width > 0 else { return nil }
                            let offset = isRTL ? frame.maxX - width : -frame.minX
                            return min(max(offset / width, 0), count - 1)
                        } action: { position in
                            guard let position else { return }
                            updatePosition(position, proxy: proxy)
                        }
                    }
                    .scrollIndicators(.hidden)
                    .scrollTargetBehavior(.paging)
                    .defaultScrollAnchor(placementAnchor(count: count, isRTL: isRTL))
                    // A short page's center can leave the viewport as the pager
                    // resizes. Track the common top edge while staying horizontally centered.
                    .scrollPosition(id: scrolledPage, anchor: .top)
                    .modifier(PagerHeight(pages: pages, selectedIndex: selectedIndex, metrics: metrics,
                                          isEnabled: !fillsHeight))
                    .frame(maxHeight: fillsHeight ? .infinity : nil, alignment: .top)
                }
            }
            .sensoryFeedback(.selection, trigger: currentPage)
            .onChange(of: selectedPage) { _, newPage in
                // Internal swipe/tap -> external binding (difference-guarded).
                guard let newPage, let controlledSelection,
                      controlledSelection.wrappedValue != newPage else { return }
                controlledSelection.wrappedValue = newPage
            }
            .onChange(of: controlledSelection?.wrappedValue) { _, newSelection in
                // External binding -> internal scroll position (difference-guarded).
                guard let newSelection, newSelection != selectedPage,
                      pages.contains(newSelection) else { return }
                finishPlacement()
                metrics.clearTransition()
                selectedPage = newSelection
            }
            .onDisappear { metrics.clearTransition() }
        }
    }

    /// `scrollPosition` reports page 0 while the initial layout is still resolving. Until the
    /// initial page is really on screen those reports are layout noise, not a user selection.
    private var scrolledPage: Binding<Page?> {
        Binding(
            get: { selectedPage },
            set: { newPage in
                guard metrics.isPlaced, let newPage else { return }
                selectedPage = newPage
            }
        )
    }

    private func placementAnchor(count: CGFloat, isRTL: Bool) -> UnitPoint? {
        guard let placementIndex, count > 1 else { return nil }
        let fraction = CGFloat(placementIndex) / (count - 1)
        return UnitPoint(x: isRTL ? 1 - fraction : fraction, y: 0)
    }

    private func updatePosition(_ position: CGFloat, proxy: ScrollViewProxy) {
        if !metrics.isPlaced, let placementIndex {
            if abs(position - CGFloat(placementIndex)) > 0.01, !metrics.didCorrectPlacement {
                metrics.didCorrectPlacement = true
                proxy.scrollTo(pages[placementIndex], anchor: .center)
                return
            }
            finishPlacement()
        }
        metrics.measure(position)
    }

    private func finishPlacement() {
        guard !metrics.isPlaced else { return }
        metrics.isPlaced = true
        placementIndex = nil
    }
}

/// Primary action button with semantic layout presets.
struct AppPrimaryButton: View {
    enum Style {
        /// Standard full-width primary button (`minHeight = 46pt`, button radius).
        case standard
        /// Compact button placed side-by-side with `AppTextField` (`minHeight = 50pt`, input radius).
        case inputCompanion
    }

    let title: String
    var icon: String? = nil
    var tint: Color = AppTheme.accent
    var style: Style = .standard
    var isLoading = false
    var isDisabled = false
    let action: () -> Void

    var body: some View {
        let isInputCompanion = style == .inputCompanion
        let radius = isInputCompanion ? AppTheme.Radius.input : AppTheme.Radius.button
        let minHeight = isInputCompanion ? AppTheme.rowMinHeight : 46
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)

        Button(action: action) {
            HStack(spacing: AppTheme.Space.s) {
                if isLoading {
                    ProgressView()
                        .controlSize(.small)
                        .tint(.white)
                } else if let icon {
                    Image(systemName: icon)
                        .font(AppTheme.Typography.songTitle)
                }
                Text(title)
                    .font(AppTheme.Typography.songTitle)
                    .lineLimit(1)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 18)
            .frame(maxWidth: isInputCompanion ? nil : .infinity, minHeight: minHeight)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .background(tint, in: shape)
        .opacity(isLoading || isDisabled ? 0.5 : 1)
        .disabled(isLoading || isDisabled)
    }
}

/// Compact inline action button for rows and card headers (12pt, smaller than 15pt row titles).
struct AppInlineButton: View {
    @ScaledMetric(relativeTo: .caption) private var iconSlot: CGFloat = 14
    let title: String
    var icon: String? = nil
    var tint: Color = AppTheme.accent
    var isNeutral: Bool = false
    var isSolidActive: Bool = false
    var isLoading: Bool = false
    var isDisabled: Bool = false
    /// Keep related actions the same width as the longest label at the current text size.
    var widthReference: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: AppTheme.Space.xs) {
                if isLoading || icon != nil {
                    Group {
                        if isLoading {
                            ProgressView()
                                .controlSize(.mini)
                                .tint(isSolidActive ? .white : nil)
                        } else if let icon {
                            Image(systemName: icon)
                                .font(AppTheme.Typography.caption2Bold)
                        }
                    }
                    .frame(width: iconSlot, height: iconSlot)
                    .accessibilityHidden(true)
                }
                ZStack {
                    if let widthReference { Text(widthReference).hidden().accessibilityHidden(true) }
                    Text(title)
                }
                .font(AppTheme.Typography.inlineAction)
            }
            .modifier(TintedActionCapsuleChrome(tint: tint, isNeutral: isNeutral, isSolidActive: isSolidActive))
        }
        .buttonStyle(ScalePressButtonStyle())
        .opacity(isDisabled ? 0.45 : 1)
        .disabled(isLoading || isDisabled)
    }
}

struct ScalePressButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .animation(.easeOut(duration: 0.14)) { content in
                content
                    .scaleEffect(configuration.isPressed ? 0.97 : 1.0)
                    .opacity(configuration.isPressed ? 0.92 : 1.0)
            }
    }
}

/// Secondary glass button (e.g. "重置选项").
struct AppSecondaryButton: View {
    @Environment(\.colorScheme) private var colorScheme
    let title: String
    var icon: String? = nil
    var tint: Color = AppTheme.accent
    var isDisabled: Bool = false
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.button, style: .continuous)
        let fgColor = colorScheme == .dark
            ? tint.brightened(toAtLeast: 0.90, maxSaturation: 0.65)
            : tint
        Button(action: action) {
            HStack(spacing: AppTheme.Space.s) {
                if let icon { Image(systemName: icon).accessibilityHidden(true) }
                Text(title)
                    .minimumScaleFactor(0.75)
            }
                .font(AppTheme.Typography.songTitle)
                .foregroundStyle(fgColor)
                .lineLimit(1)
                .frame(maxWidth: .infinity, minHeight: 46)
                .contentShape(shape)
        }
        .buttonStyle(.plain)
        .background(tint.opacity(colorScheme == .dark ? 0.14 : 0.08), in: shape)
        .overlay(shape.strokeBorder(tint.opacity(colorScheme == .dark ? 0.32 : 0.22), lineWidth: 1))
        .opacity(isDisabled ? 0.45 : 1)
        .disabled(isDisabled)
    }
}

/// Label for a Menu rendered as a tinted capsule (sort menu, version switcher).
struct AppMenuCapsule: View {
    let title: String
    var tint: Color = AppTheme.accent
    var isDisabled: Bool = false

    var body: some View {
        HStack(spacing: AppTheme.Space.xs) {
            Text(title)
                .font(AppTheme.Typography.inlineAction)
            Image(systemName: "chevron.up.chevron.down")
                .font(AppTheme.Typography.caption2Bold)
        }
        .modifier(TintedActionCapsuleChrome(tint: tint))
        .opacity(isDisabled ? 0.45 : 1)
    }
}

/// Shared tinted capsule surface used by `AppInlineButton` and `AppMenuCapsule`.
private struct TintedActionCapsuleChrome: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    let tint: Color
    var isNeutral: Bool = false
    var isSolidActive: Bool = false

    func body(content: Content) -> some View {
        let isDark = colorScheme == .dark
        let useNeutral = !isSolidActive && (isNeutral || tint == .secondary)
        let fg: Color = if isSolidActive {
            .white
        } else if useNeutral {
            .secondary
        } else if isDark {
            tint.brightened(toAtLeast: 0.92, maxSaturation: 0.65)
        } else {
            tint
        }
        let bg: Color = if isSolidActive {
            tint
        } else if useNeutral {
            Color.primary.opacity(isDark ? 0.10 : 0.06)
        } else {
            tint.opacity(isDark ? 0.18 : 0.11)
        }
        let strokeColor: Color = if isSolidActive {
            Color.clear
        } else if useNeutral {
            Color.primary.opacity(isDark ? 0.18 : 0.12)
        } else {
            tint.opacity(isDark ? 0.35 : 0.22)
        }

        content
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .foregroundStyle(fg)
            .padding(.horizontal, 11)
            .padding(.vertical, 6)
            .background(bg, in: Capsule())
            .overlay(Capsule().strokeBorder(strokeColor, lineWidth: isSolidActive ? 0 : 0.8))
            .contentShape(Capsule())
    }
}

/// Intrinsic size always follows the longer action label, including at larger text sizes.
struct ProfileSelectionPill: View {
    let isCurrent: Bool
    var isDisabled = false
    var onSelect: (() -> Void)? = nil

    var body: some View {
        if !isCurrent, let onSelect {
            Button(action: onSelect) {
                label.frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(isDisabled)
            .opacity(isDisabled ? 0.45 : 1)
        } else {
            label
        }
    }

    private var label: some View {
        Text("设为当前")
            .hidden()
            .overlay {
                Text(isCurrent ? "当前" : "设为当前")
                    .foregroundStyle(isCurrent ? Color.white : AppTheme.accentText)
            }
            .font(AppTheme.Typography.inlineAction)
            .fixedSize()
            .padding(.horizontal, AppTheme.Space.m)
            .padding(.vertical, AppTheme.Space.s)
            .frame(minHeight: 32)
            .background(isCurrent ? AppTheme.accent : Color.clear, in: Capsule())
            .overlay(Capsule().strokeBorder(AppTheme.accentText.opacity(isCurrent ? 0 : 0.55), lineWidth: 1))
            .accessibilityLabel(isCurrent ? "当前" : "设为当前")
    }
}

/// The song row and both navigation bars use the same monochrome heart.
struct AppFavoriteIcon: View {
    let isFavorite: Bool
    var inline = false

    var body: some View {
        let side: CGFloat = inline ? 13 : 20
        Image(systemName: isFavorite ? "heart.fill" : "heart")
            .resizable()
            .symbolRenderingMode(.monochrome)
            .scaledToFit()
            .frame(width: side, height: side)
            .foregroundStyle(isFavorite ? AppTheme.favoritePink : .primary)
    }
}

/// One toolbar item owns both independent circles on iOS 26. This keeps the
/// navigation bar from interpolating two shared backgrounds during push/pop.
struct AppFavoriteToolbarContent: ToolbarContent {
    enum Action {
        case filter(isActive: Bool)
        case share
    }

    let isFavorite: Bool
    let action: Action
    let onFavorite: () -> Void
    let onAction: () -> Void

    var body: some ToolbarContent {
        if #available(iOS 26.0, *) {
            ToolbarItem(placement: .topBarTrailing) {
                AppIsolatedGlassContainer {
                    HStack(spacing: AppTheme.Space.s) {
                        favoriteButton
                        actionButton
                    }
                    .buttonStyle(GlassCircleStyle())
                    .fixedSize()
                    .accessibilityElement(children: .contain)
                }
            }
            .sharedBackgroundVisibility(.hidden)
        } else {
            ToolbarItem(placement: .topBarTrailing) { favoriteButton }
            ToolbarItem(placement: .topBarTrailing) { actionButton }
        }
    }

    private struct GlassCircleStyle: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label
                .font(AppTheme.Typography.rowTitle)
                .imageScale(.large)
                .symbolRenderingMode(.monochrome)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .appGlass(in: Circle())
        }
    }

    private var favoriteButton: some View {
        Button(action: onFavorite) {
            Image(systemName: isFavorite ? "heart.fill" : "heart")
                .foregroundStyle(isFavorite ? AppTheme.favoritePink : .primary)
                .symbolEffect(.bounce, value: isFavorite)
        }
        .sensoryFeedback(.impact(weight: .light), trigger: isFavorite)
        .accessibilityLabel(favoriteLabel)
        .accessibilityValue(favoriteValue)
    }

    private var actionButton: some View {
        Button(action: onAction) { actionIcon }
            .accessibilityLabel(actionLabel)
    }

    private var actionLabel: String {
        switch action {
        case .filter: return "筛选"
        case .share: return "分享曲目卡片"
        }
    }

    private var favoriteLabel: String {
        switch action {
        case .filter: return isFavorite ? "取消收藏筛选" : "仅显示收藏歌曲"
        case .share: return isFavorite ? "取消收藏" : "收藏歌曲"
        }
    }

    private var favoriteValue: String {
        if case .filter = action { return isFavorite ? "已开启" : "未开启" }
        return ""
    }

    @ViewBuilder private var actionIcon: some View {
        switch action {
        case .filter(let isActive):
            Image(
                systemName: isActive
                    ? "line.3.horizontal.decrease.circle.fill"
                    : "line.3.horizontal.decrease.circle"
            )
            .foregroundStyle(isActive ? AppTheme.accentText : .primary)
        case .share:
            Image(systemName: "square.and.arrow.up")
                .foregroundStyle(.primary)
        }
    }
}

/// Circular tonal icon button. An accessibility label is required.
struct AppCircleIconButton: View {
    let systemImage: String
    let accessibilityLabel: String
    var isDisabled = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(AppTheme.Typography.subheadlineBold)
                .frame(width: 34, height: 34)
                .background(Color(.secondarySystemFill), in: Circle())
                .frame(minWidth: AppTheme.controlHitSize, minHeight: AppTheme.controlHitSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(ScalePressButtonStyle())
        .disabled(isDisabled)
        .opacity(isDisabled ? 0.4 : 1)
        .accessibilityLabel(accessibilityLabel)
    }
}

struct RegionMenu: View {
    let region: MaimaiConstants.ServerRegion
    let onSelect: (MaimaiConstants.ServerRegion) -> Void

    var body: some View {
        Menu {
            Picker("游戏区服", selection: Binding(get: { region }, set: onSelect)) {
                ForEach(MaimaiConstants.ServerRegion.allCases) { option in
                    Text(option.displayName).tag(option)
                }
            }
        } label: {
            HStack(spacing: AppTheme.Space.xs) {
                Text(region.shortName)
                    .font(AppTheme.Typography.body)
                Image(systemName: "chevron.down")
                    .font(AppTheme.Typography.captionBold)
                    .accessibilityHidden(true)
            }
            .foregroundStyle(AppTheme.accentText)
            .padding(.vertical, AppTheme.Space.xs)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("游戏区服，当前为\(region.shortName)，点按切换")
    }
}
