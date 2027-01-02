import SwiftUI

/// A sheet's presentation background sits behind the navigation stack. Each
/// destination also needs an opaque surface while UIKit slides it in or out.
struct AppSheetScrollView<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView { content() }
            .scrollDismissesKeyboard(.interactively)
            .background(AppTheme.Palette.sheetBackground, ignoresSafeAreaEdges: .all)
    }
}

/// The shared chrome of a sheet that edits or browses one scrolling page: a navigation bar with
/// 关闭 on the leading side, an optional trailing action and the standard page padding.
struct AppBottomSheet<Content: View, Trailing: View>: View {
    let title: String
    var detents: Set<PresentationDetent> = [.large]
    var toast: ToastState? = nil
    var onClose: (() -> Void)? = nil
    @ViewBuilder let trailing: () -> Trailing
    @ViewBuilder let content: () -> Content
    @Environment(\.dismiss) private var dismiss

    init(
        title: String,
        detents: Set<PresentationDetent> = [.large],
        toast: ToastState? = nil,
        onClose: (() -> Void)? = nil,
        @ViewBuilder trailing: @escaping () -> Trailing,
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.title = title
        self.detents = detents
        self.toast = toast
        self.onClose = onClose
        self.trailing = trailing
        self.content = content
    }

    var body: some View {
        NavigationStack {
            AppSheetScrollView {
                content()
                    .padding(.horizontal, AppTheme.pagePadding)
                    .padding(.vertical, AppTheme.Space.m)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { if let onClose { onClose() } else { dismiss() } }
                }
                if Trailing.self != EmptyView.self {
                    ToolbarItem(placement: .topBarTrailing) { trailing() }
                }
            }
        }
        .modifier(SheetToastModifier(toast: toast))
        .presentationDetents(detents)
        .presentationDragIndicator(.visible)
        .appSheetContainer()
    }
}

extension AppBottomSheet where Trailing == EmptyView {
    init(
        title: String,
        detents: Set<PresentationDetent> = [.large],
        toast: ToastState? = nil,
        onClose: (() -> Void)? = nil,
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.init(title: title, detents: detents, toast: toast, onClose: onClose, trailing: { EmptyView() }, content: content)
    }
}

private struct SheetToastModifier: ViewModifier {
    let toast: ToastState?

    @ViewBuilder func body(content: Content) -> some View {
        if let toast { content.statusToast(toast) } else { content }
    }
}

struct FlowLayout: Layout {
    var spacing: CGFloat = AppTheme.Space.s
    var lineSpacing: CGFloat = AppTheme.Space.s
    var centerVertically = true

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var currentX: CGFloat = 0
        var currentY: CGFloat = 0
        var lineHeight: CGFloat = 0
        var maxLineWidth: CGFloat = 0

        for subview in subviews {
            let subProposal = maxWidth.isFinite ? ProposedViewSize(width: maxWidth, height: nil) : .unspecified
            let size = subview.sizeThatFits(subProposal)
            if currentX + size.width > maxWidth && currentX > 0 {
                maxLineWidth = max(maxLineWidth, currentX - spacing)
                currentX = 0
                currentY += lineHeight + lineSpacing
                lineHeight = 0
            }
            currentX += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        maxLineWidth = max(maxLineWidth, max(0, currentX - spacing))
        return CGSize(width: maxWidth.isFinite ? maxWidth : maxLineWidth, height: currentY + lineHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var currentX = bounds.minX
        var currentY = bounds.minY
        var lineHeight: CGFloat = 0
        var line: [(view: LayoutSubview, size: CGSize, x: CGFloat)] = []

        func placeLine() {
            for item in line {
                let y = currentY + (centerVertically ? (lineHeight - item.size.height) / 2 : 0)
                item.view.place(at: CGPoint(x: item.x, y: y), proposal: ProposedViewSize(item.size))
            }
        }

        for subview in subviews {
            let size = subview.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            if currentX + size.width > bounds.maxX && currentX > bounds.minX {
                placeLine()
                line.removeAll(keepingCapacity: true)
                currentX = bounds.minX
                currentY += lineHeight + lineSpacing
                lineHeight = 0
            }
            line.append((subview, size, currentX))
            currentX += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        placeLine()
    }
}

struct AppCard<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.appSurfaceLevel) private var surfaceLevel
    var padding: CGFloat = AppTheme.cardPadding
    var useRaisedSurface: Bool = false
    @ViewBuilder let content: () -> Content

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)
        let surface = AppTheme.cardSurfaceColor(
            isDark: colorScheme == .dark,
            surfaceLevel: surfaceLevel,
            useRaisedSurface: useRaisedSurface
        )

        VStack(alignment: .leading, spacing: 0) { content() }
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(surface, in: shape)
            .overlay {
                shape.strokeBorder(
                    colorScheme == .dark
                        ? AppTheme.Palette.cardBorderDark
                        : AppTheme.Palette.cardBorderLight,
                    lineWidth: 1
                )
            }
    }
}

enum AppSectionHeaderStyle {
    case standard, widget
}

struct AppSectionHeader<Trailing: View>: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let title: String
    var subtitle: String? = nil
    let style: AppSectionHeaderStyle
    let titleActionLabel: String?
    let titleAction: (() -> Void)?
    @ViewBuilder let trailing: () -> Trailing

    init(
        title: String,
        subtitle: String? = nil,
        style: AppSectionHeaderStyle = .standard,
        titleActionLabel: String? = nil,
        titleAction: (() -> Void)? = nil,
        @ViewBuilder trailing: @escaping () -> Trailing
    ) {
        self.title = title
        self.subtitle = subtitle
        self.style = style
        self.titleActionLabel = titleActionLabel
        self.titleAction = titleAction
        self.trailing = trailing
    }

    var body: some View {
        if dynamicTypeSize >= .xxLarge && Trailing.self != EmptyView.self {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                headerTitle()
                HStack {
                    Spacer(minLength: 0)
                    trailing()
                }
            }
        } else {
            HStack(alignment: .center, spacing: AppTheme.Space.s) {
                headerTitle()
                if titleAction == nil && style != .widget {
                    Spacer(minLength: AppTheme.Space.s)
                }
                trailing()
            }
        }
    }

    @ViewBuilder
    private func headerTitle() -> some View {
        if let titleAction {
            let defaultLabel = subtitle.flatMap { $0.isEmpty ? nil : "\(title)，\($0)" } ?? title
            Button(action: titleAction) {
                HStack(spacing: AppTheme.Space.xs) {
                    titleBlock()
                    Image(systemName: "chevron.right")
                        .font(AppTheme.Typography.cellTitle).foregroundStyle(.tertiary)
                        .accessibilityHidden(true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(titleActionLabel ?? defaultLabel)
        } else if style == .widget {
            titleBlock().frame(maxWidth: .infinity, alignment: .leading)
        } else {
            titleBlock()
        }
    }

    private func titleBlock() -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(style == .widget ? AppTheme.Typography.songTitle : AppTheme.Typography.cardTitle)
                .foregroundStyle(.primary)
            if let subtitle {
                Text(subtitle)
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

struct AppSectionCard<Trailing: View, Content: View>: View {
    let title: String
    var subtitle: String? = nil
    var padding: CGFloat = AppTheme.cardPadding
    @ViewBuilder let trailing: () -> Trailing
    @ViewBuilder let content: () -> Content

    init(
        title: String,
        subtitle: String? = nil,
        padding: CGFloat = AppTheme.cardPadding,
        @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() },
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.title = title
        self.subtitle = subtitle
        self.padding = padding
        self.trailing = trailing
        self.content = content
    }

    init(
        title: String,
        subtitle: String? = nil,
        padding: CGFloat = AppTheme.cardPadding,
        @ViewBuilder content: @escaping () -> Content
    ) where Trailing == EmptyView {
        self.init(title: title, subtitle: subtitle, padding: padding, trailing: { EmptyView() }, content: content)
    }

    var body: some View {
        AppCard(padding: padding) {
            VStack(alignment: .leading, spacing: 14) {
                AppSectionHeader(title: title, subtitle: subtitle) {
                    trailing()
                }

                content()
            }
        }
    }
}

/// Settings / form grouped section: muted outside title above an `AppCard` (Apple `.insetGrouped` pattern).
struct AppGroupedSection<Trailing: View, Content: View>: View {
    let title: String
    var subtitle: String? = nil
    var footer: String? = nil
    var padding: CGFloat = AppTheme.cardPadding
    @ViewBuilder let trailing: () -> Trailing
    @ViewBuilder let content: () -> Content

    init(
        title: String,
        subtitle: String? = nil,
        footer: String? = nil,
        padding: CGFloat = AppTheme.cardPadding,
        @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() },
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.title = title
        self.subtitle = subtitle
        self.footer = footer
        self.padding = padding
        self.trailing = trailing
        self.content = content
    }

    init(
        title: String,
        subtitle: String? = nil,
        footer: String? = nil,
        padding: CGFloat = AppTheme.cardPadding,
        @ViewBuilder content: @escaping () -> Content
    ) where Trailing == EmptyView {
        self.init(
            title: title,
            subtitle: subtitle,
            footer: footer,
            padding: padding,
            trailing: { EmptyView() },
            content: content
        )
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .center, spacing: AppTheme.Space.s) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(AppTheme.Typography.sectionHeader)
                        .foregroundStyle(.secondary)
                    if let subtitle {
                        Text(subtitle)
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: AppTheme.Space.s)
                trailing()
            }
            .padding(.horizontal, 6)

            AppCard(padding: padding) {
                content()
            }

            if let footer {
                Text(footer)
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 6)
            }
        }
        .padding(.top, AppTheme.Space.xs)
    }
}

enum AppInsetStyle {
    /// Transparent, unclipped list: rows align with the surrounding card content.
    case plain
    /// Soft inset fill + rounded clip for metric strips, segmented tracks,
    /// form input groups and tables with highlighted rows.
    case filled
}

private struct AppInsetRowPaddingKey: EnvironmentKey {
    static let defaultValue: CGFloat = AppTheme.Space.m
}

extension EnvironmentValues {
    /// Horizontal padding rows apply inside the enclosing `AppInsetGroup` (zero in `.plain` groups).
    var appInsetRowPadding: CGFloat {
        get { self[AppInsetRowPaddingKey.self] }
        set { self[AppInsetRowPaddingKey.self] = newValue }
    }
}

struct AppInsetGroup<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.appSurfaceLevel) private var surfaceLevel
    var style: AppInsetStyle = .plain
    var padding: CGFloat = 0
    @ViewBuilder let content: () -> Content

    var body: some View {
        switch style {
        case .plain:
            content()
                .padding(padding)
                .frame(maxWidth: .infinity, alignment: .leading)
                // Reclaim the rows' own top/bottom padding, only for unpadded row lists.
                .padding(.vertical, padding == 0 ? -AppTheme.itemSpacing : 0)
                .environment(\.appInsetRowPadding, 0)
        case .filled:
            let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous)
            let darkFill = surfaceLevel == .sheet
                ? AppTheme.Palette.sheetInsetDark
                : AppTheme.Palette.insetDark
            content()
                .padding(padding)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    colorScheme == .dark ? darkFill : AppTheme.Palette.insetLight,
                    in: shape
                )
                .clipShape(shape)
                .environment(\.appInsetRowPadding, AppTheme.Space.m)
        }
    }
}

/// One column of an `AppMetricStrip`.
struct AppMetric {
    let title: String
    var highlight: Bool
    let content: AnyView

    init<Content: View>(title: String, highlight: Bool = false, @ViewBuilder content: () -> Content) {
        self.title = title
        self.highlight = highlight
        self.content = AnyView(content())
    }

    init(title: String, value: String, highlight: Bool = false) {
        self.init(title: title, highlight: highlight) {
            Text(value)
                .font(AppTheme.Typography.sectionMetric)
                .foregroundStyle(highlight ? AppTheme.accentText : .primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
    }
}

/// Side-by-side metrics on one filled strip, separated by hairline vertical dividers.
struct AppMetricStrip: View {
    let metrics: [AppMetric]
    var valueSlotHeight: CGFloat? = nil

    var body: some View {
        AppInsetGroup(style: .filled) {
            HStack(spacing: 0) {
                ForEach(Array(metrics.enumerated()), id: \.offset) { index, metric in
                    if index > 0 {
                        AppInsetColumnDivider(verticalPadding: AppTheme.Space.m)
                    }
                    column(metric)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func column(_ metric: AppMetric) -> some View {
        VStack(alignment: .center, spacing: 5) {
            Text(metric.title)
                .font(AppTheme.Typography.caption2Semibold)
                .foregroundStyle(metric.highlight ? AppTheme.accentText : .secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
            if let valueSlotHeight {
                metric.content
                    .frame(maxWidth: .infinity, minHeight: valueSlotHeight, maxHeight: valueSlotHeight, alignment: .center)
            } else {
                metric.content
            }
        }
        .padding(.horizontal, AppTheme.Space.s)
        .padding(.vertical, AppTheme.Space.m)
        .frame(maxWidth: .infinity, alignment: .center)
    }
}

/// Full-width inset hairline divider with zero leading indentation so highlighted rows never leave asymmetric gaps.
struct AppInsetDivider: View {
    var body: some View {
        Divider()
            .frame(maxWidth: .infinity)
    }
}

/// Hairline separator for cells in a content-height `HStack`.
struct AppInsetColumnDivider: View {
    var verticalPadding: CGFloat = 0

    var body: some View {
        Divider().padding(.vertical, verticalPadding)
    }
}

/// Semantic tint of an `AppIconTile`; ordinary rows default to `.brand`.
enum AppIconTileRole {
    case brand
    case destructive
    case warning
    case success

    fileprivate var foreground: Color {
        switch self {
        case .brand: return Color.adaptive(light: AppTheme.accent, dark: AppTheme.accentBrightElevated)
        case .destructive: return AppTheme.destructive
        case .warning: return AppTheme.warning
        case .success: return Color.adaptive(light: AppTheme.Palette.deltaDown, dark: AppTheme.Palette.noteSlide)
        }
    }

    fileprivate var base: Color {
        self == .brand ? AppTheme.accent : foreground
    }
}

/// Soft-tinted glyph tile with a semantic role or an explicit tint.
struct AppIconTile: View {
    @Environment(\.colorScheme) private var colorScheme
    let icon: String
    var assetIcon: String? = nil
    var role: AppIconTileRole = .brand
    var tint: Color? = nil
    var size: CGFloat = AppTheme.IconTileSize.row

    init(icon: String = "", assetIcon: String? = nil, role: AppIconTileRole = .brand, tint: Color? = nil, size: CGFloat = AppTheme.IconTileSize.row) {
        self.icon = icon
        self.assetIcon = assetIcon
        self.role = role
        self.tint = tint
        self.size = size
    }

    var body: some View {
        let isDark = colorScheme == .dark
        let foreground = tint.map { isDark ? $0.brightened(toAtLeast: 0.90, maxSaturation: 0.65) : $0 } ?? role.foreground
        // Assets carry their own margin inside a 24pt canvas; SF Symbols fill the frame edge to edge.
        let glyphSize = size * (assetIcon == nil ? 0.5 : 0.625)
        Group {
            if let assetIcon {
                Image(assetIcon)
                    .renderingMode(.template)
                    .resizable()
            } else {
                Image(systemName: icon)
                    .resizable()
            }
        }
        .scaledToFit()
        .frame(width: glyphSize, height: glyphSize)
        .foregroundStyle(foreground)
        .frame(width: size, height: size)
        .background(
            (tint ?? role.base).opacity(isDark ? 0.22 : 0.14),
            in: RoundedRectangle(cornerRadius: AppTheme.Radius.tile, style: .continuous)
        )
        .accessibilityHidden(true)
    }
}

/// Standard row inside `AppInsetGroup` (leading optional icon + title/subtitle + trailing control/chevron).
struct AppInsetRow<Leading: View, Trailing: View>: View {
    let title: String
    var subtitle: String? = nil
    var monospacedSubtitle: Bool = false
    var showsChevron: Bool = false
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    init(
        title: String,
        subtitle: String? = nil,
        monospacedSubtitle: Bool = false,
        showsChevron: Bool = false,
        @ViewBuilder leading: @escaping () -> Leading,
        @ViewBuilder trailing: @escaping () -> Trailing
    ) {
        self.title = title
        self.subtitle = subtitle
        self.monospacedSubtitle = monospacedSubtitle
        self.showsChevron = showsChevron
        self.leading = leading
        self.trailing = trailing
    }

    init(
        title: String,
        subtitle: String? = nil,
        monospacedSubtitle: Bool = false,
        showsChevron: Bool = false,
        @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() }
    ) where Leading == EmptyView {
        self.init(
            title: title,
            subtitle: subtitle,
            monospacedSubtitle: monospacedSubtitle,
            showsChevron: showsChevron,
            leading: { EmptyView() },
            trailing: trailing
        )
    }

    init(
        icon: String,
        iconRole: AppIconTileRole = .brand,
        title: String,
        subtitle: String? = nil,
        showsChevron: Bool = true
    ) where Leading == AnyView, Trailing == EmptyView {
        self.init(
            title: title,
            subtitle: subtitle,
            showsChevron: showsChevron,
            leading: {
                AnyView(
                    AppIconTile(icon: icon, role: iconRole)
                )
            },
            trailing: { EmptyView() }
        )
    }

    var body: some View {
        AppInsetRowLayout(showsChevron: showsChevron, leading: leading) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(AppTheme.Typography.rowTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                if let subtitle {
                    Text(subtitle)
                        .font(monospacedSubtitle ? AppTheme.Typography.captionMono : AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
        } trailing: {
            trailing()
        }
    }
}

/// Standard inset-row layout for rows with custom leading or main content.
struct AppInsetRowLayout<Leading: View, Content: View, Trailing: View>: View {
    @Environment(\.appInsetRowPadding) private var rowPadding
    var showsChevron = false
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let content: () -> Content
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        HStack(spacing: AppTheme.Space.m) {
            leading()
            content()
            Spacer(minLength: AppTheme.Space.s)
            trailing()
            if showsChevron {
                Image(systemName: "chevron.right")
                    .font(AppTheme.Typography.captionBold)
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, rowPadding)
        .padding(.vertical, AppTheme.itemSpacing)
        .frame(minHeight: rowPadding == 0 ? 48 : AppTheme.rowMinHeight)
        .contentShape(Rectangle())
    }
}

/// Link row with an external destination instead of a navigation chevron.
struct AppExternalLinkRow: View {
    let title: String
    var subtitle: String? = nil
    var value: String? = nil
    var monospacedSubtitle = false
    let url: URL

    var body: some View {
        Link(destination: url) {
            AppInsetRow(title: title, subtitle: subtitle, monospacedSubtitle: monospacedSubtitle) {
                HStack(spacing: AppTheme.Space.s) {
                    if let value {
                        Text(value)
                            .font(AppTheme.Typography.body)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Image(systemName: "arrow.up.right.square")
                        .font(AppTheme.Typography.captionBold)
                        .foregroundStyle(AppTheme.accentText)
                        .accessibilityHidden(true)
                }
            }
        }
        .buttonStyle(.plain)
    }
}

/// Standard toggle switch row inside `AppInsetGroup`.
struct AppInsetToggleRow: View {
    @Environment(\.appInsetRowPadding) private var rowPadding
    let title: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(title, isOn: $isOn)
            .font(AppTheme.Typography.rowTitle)
            .tint(AppTheme.accent)
            .padding(.horizontal, rowPadding)
            .padding(.vertical, rowPadding == 0 ? AppTheme.itemSpacing : 0)
            .frame(minHeight: rowPadding == 0 ? 48 : AppTheme.rowMinHeight)
    }
}

/// Shared full-screen photo preview scaffold used by `CoverZoomView` and the Rating home Best 50 preview.
/// Owns the black backdrop, dark navigation bar, pinch-to-zoom scroll view, share sheet, and save toast.
struct PhotoPreviewScaffold<Placeholder: View, BottomAccessory: View>: View {
    @Environment(\.dismiss) private var dismiss

    let title: String
    let image: UIImage?
    var imagePadding: CGFloat = AppTheme.Space.m
    var accessibilityLabel: String?
    var shareAccessibilityLabel: String = "分享图片"
    var saveAccessibilityLabel: String?
    var fileNamePrefix: String = Bundle.appDisplayName

    var onRegenerate: (() -> Void)?
    var renderProgress: String?
    var onCancelRender: (() -> Void)?
    var notice: String?

    @ViewBuilder let placeholder: () -> Placeholder
    @ViewBuilder let bottomAccessory: () -> BottomAccessory

    @State private var saveToast = ToastState()
    @State private var sharePNG: TemporaryPNG?
    @State private var isPreparingShare = false
    @State private var isSaving = false
    @State private var didSaveTrigger = 0

    init(
        title: String,
        image: UIImage?,
        imagePadding: CGFloat = AppTheme.Space.m,
        accessibilityLabel: String? = nil,
        shareAccessibilityLabel: String = "分享图片",
        saveAccessibilityLabel: String? = nil,
        fileNamePrefix: String = Bundle.appDisplayName,
        onRegenerate: (() -> Void)? = nil,
        renderProgress: String? = nil,
        onCancelRender: (() -> Void)? = nil,
        notice: String? = nil,
        @ViewBuilder placeholder: @escaping () -> Placeholder,
        @ViewBuilder bottomAccessory: @escaping () -> BottomAccessory
    ) {
        self.title = title
        self.image = image
        self.imagePadding = imagePadding
        self.accessibilityLabel = accessibilityLabel
        self.shareAccessibilityLabel = shareAccessibilityLabel
        self.saveAccessibilityLabel = saveAccessibilityLabel
        self.fileNamePrefix = fileNamePrefix
        self.onRegenerate = onRegenerate
        self.renderProgress = renderProgress
        self.onCancelRender = onCancelRender
        self.notice = notice
        self.placeholder = placeholder
        self.bottomAccessory = bottomAccessory
    }

    init(
        title: String,
        image: UIImage?,
        imagePadding: CGFloat = AppTheme.Space.m,
        accessibilityLabel: String? = nil,
        shareAccessibilityLabel: String = "分享图片",
        saveAccessibilityLabel: String? = nil,
        fileNamePrefix: String = Bundle.appDisplayName,
        onRegenerate: (() -> Void)? = nil,
        renderProgress: String? = nil,
        onCancelRender: (() -> Void)? = nil,
        notice: String? = nil,
        @ViewBuilder placeholder: @escaping () -> Placeholder
    ) where BottomAccessory == EmptyView {
        self.init(
            title: title,
            image: image,
            imagePadding: imagePadding,
            accessibilityLabel: accessibilityLabel,
            shareAccessibilityLabel: shareAccessibilityLabel,
            saveAccessibilityLabel: saveAccessibilityLabel,
            fileNamePrefix: fileNamePrefix,
            onRegenerate: onRegenerate,
            renderProgress: renderProgress,
            onCancelRender: onCancelRender,
            notice: notice,
            placeholder: placeholder,
            bottomAccessory: { EmptyView() }
        )
    }

    var body: some View {
        NavigationStack {
            // Only the backdrop extends under system bars. Give UIKit a bounded viewport
            // between the navigation bar and the accessory, even for a 2800×3200 export.
            VStack(spacing: 0) {
                ZStack {
                    if let image {
                        ZoomableImageScrollView(image: image)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .clipped()
                            .accessibilityLabel(accessibilityLabel ?? title)
                    } else {
                        placeholder()
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.top, max(imagePadding, AppTheme.Space.l))
                .padding([.horizontal, .bottom], imagePadding)
                bottomAccessory()
                    .fixedSize(horizontal: false, vertical: true)
            }
            .background(Color.black.ignoresSafeArea())
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .overlay(alignment: .center) {
                if let renderProgress {
                    ProgressView(renderProgress)
                        .tint(.white)
                        .foregroundStyle(.white)
                        .font(AppTheme.Typography.captionMono)
                        .padding(AppTheme.Space.m)
                        .background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous))
                        .accessibilityLabel("正在生成图片，\(renderProgress)")
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                        .foregroundStyle(.white)
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if let onRegenerate {
                        if let renderProgress, let onCancelRender {
                            Button(action: onCancelRender) {
                                Label("取消生成 \(renderProgress)", systemImage: "xmark.circle")
                            }
                            .foregroundStyle(.white)
                        } else {
                            Button("重新生成", action: onRegenerate)
                                .foregroundStyle(.white)
                        }
                    }
                    if let image {
                        Button {
                            Task { await prepareShare(image) }
                        } label: {
                            Image(systemName: "square.and.arrow.up")
                                .foregroundStyle(.white)
                        }
                        .disabled(isPreparingShare || renderProgress != nil)
                        .accessibilityLabel(shareAccessibilityLabel)

                        Button("保存") {
                            guard !isSaving else { return }
                            Task { await saveToPhotos(image) }
                        }
                        .fontWeight(.semibold)
                        .foregroundStyle(.white)
                        .disabled(isSaving || renderProgress != nil)
                        .accessibilityLabel(saveAccessibilityLabel ?? "保存")
                    }
                }
            }
            .statusToast(saveToast)
            .sensoryFeedback(.success, trigger: didSaveTrigger)
            .onChange(of: image, initial: true) { _, _ in
                if let notice { saveToast.show(notice, duration: 2.2) }
            }
            .sheet(item: $sharePNG) { png in ShareSheet(png: png) }
        }
    }

    private func prepareShare(_ image: UIImage) async {
        guard !isPreparingShare else { return }
        isPreparingShare = true
        defer { isPreparingShare = false }
        do {
            sharePNG = try await TemporaryPNG.write(image, fileNamePrefix: fileNamePrefix)
        } catch {
            saveToast.show("分享失败：\(error.localizedDescription)", isError: true, duration: 2.5)
        }
    }

    private func saveToPhotos(_ image: UIImage) async {
        isSaving = true
        defer { isSaving = false }
        do {
            try await PhotoLibrarySaver.save(image, fileNamePrefix: fileNamePrefix)
            didSaveTrigger += 1
            saveToast.show("已保存到系统相册", duration: 2.2)
        } catch {
            saveToast.show(error.localizedDescription, isError: true, duration: 2.5)
        }
    }
}

private struct InsetRowHighlightModifier: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    let isHighlighted: Bool
    let tint: Color

    func body(content: Content) -> some View {
        content.background(
            isHighlighted
                ? tint.opacity(colorScheme == .dark ? 0.16 : 0.08)
                : Color.clear,
            in: Rectangle()
        )
    }
}

extension View {
    /// Edge-to-edge rectangular row highlight inside `AppInsetGroup`.
    /// Passing `in: Rectangle()` explicitly prevents SwiftUI on iOS 26 from inheriting the enclosing rounded container shape,
    /// while `AppInsetGroup.clipShape` cleanly rounds only the outer corners of the first/last rows.
    func appInsetRowHighlight(_ isHighlighted: Bool, tint: Color = AppTheme.accent) -> some View {
        modifier(InsetRowHighlightModifier(isHighlighted: isHighlighted, tint: tint))
    }
}

/// Page background for the three tab roots: a static, non-scrolling brand-blue wash
/// over the top 280pt that fades into the page color.
struct AppTabRootBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        ZStack(alignment: .top) {
            AppPageBackground()
            LinearGradient(
                colors: [
                    AppTheme.accent.opacity(colorScheme == .dark ? 0.10 : 0.06),
                    AppTheme.accent.opacity(0)
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: 280)
        }
        .ignoresSafeArea()
    }
}

extension View {
    func appTabRootBackground() -> some View {
        background {
            AppTabRootBackground()
        }
    }
}
