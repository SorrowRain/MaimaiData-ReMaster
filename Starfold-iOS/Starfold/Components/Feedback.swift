import Observation
import SwiftUI

/// Adjacent glass controls keep independent outlines even during navigation transitions.
@available(iOS 26.0, *)
struct AppIsolatedGlassContainer<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        GlassEffectContainer(spacing: 0) { content() }
    }
}

extension View {
    /// The single adaptive glass helper: Liquid Glass on iOS 26+, material (plus tint) before that.
    /// This is the only place in the app that calls `glassEffect`.
    @ViewBuilder
    func appGlass<S: Shape>(in shape: S, tint: Color? = nil, interactive: Bool = true) -> some View {
        if #available(iOS 26.0, *) {
            let base: Glass = interactive ? .regular.interactive() : .regular
            glassEffect(tint.map { interactive ? Glass.regular.tint($0).interactive() : Glass.regular.tint($0) } ?? base, in: shape)
        } else {
            // Layer order matters: backgrounds applied later sit further behind. The tint must be
            // closest to the content so the material does not wash out the brand color.
            background {
                if let tint { shape.fill(tint.opacity(0.85)) }
            }
            .background(.ultraThinMaterial, in: shape)
            .overlay {
                // Untinted fallback (secondary/circle buttons) needs a hairline edge on light pages.
                if tint == nil {
                    shape.stroke(Color.primary.opacity(0.08), lineWidth: 1)
                }
            }
        }
    }

    /// Glass capsule container (search bar).
    func appGlassCapsule() -> some View {
        appGlass(in: Capsule())
    }

    /// Tap on empty area dismisses the keyboard.
    func dismissKeyboardOnTap() -> some View {
        contentShape(Rectangle())
            .onTapGesture { KeyboardDismiss.hide() }
    }

    /// Error alert driven by an optional message; clears the message on dismiss.
    func errorAlert(_ title: String, message: Binding<String?>) -> some View {
        alert(
            title,
            isPresented: Binding(
                get: { message.wrappedValue != nil },
                set: { if !$0 { message.wrappedValue = nil } }
            )
        ) {
            Button("确定") { message.wrappedValue = nil }
        } message: {
            Text(message.wrappedValue ?? "")
        }
    }

    /// Bottom glass toast overlay bound to a race-free `ToastState`.
    func statusToast(_ toast: ToastState, aboveTabBar: Bool = false) -> some View {
        overlay(alignment: .bottom) {
            StatusToastHost(toast: toast)
                .padding(.bottom, aboveTabBar && AppRootTab.usesPhoneBar ? AppTheme.tabBarHeight : 0)
                .allowsHitTesting(false)
        }
    }
}

/// Keep Observation reads local so showing and dismissing a toast never rebuilds the page.
private struct StatusToastHost: View {
    let toast: ToastState

    var body: some View {
        if let message = toast.text {
            StatusToast(text: message, isError: toast.isError)
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }
}

/// Race-free toast state controller: showing a new toast immediately cancels any prior dismiss timer
/// so rapid consecutive actions never cut short the latest toast.
@MainActor
@Observable
final class ToastState {
    private(set) var text: String?
    private(set) var isError: Bool = false
    @ObservationIgnored private var dismissTask: Task<Void, Never>?

    func show(_ message: String, isError: Bool = false, duration: Double = 1.8) {
        dismissTask?.cancel()
        withAnimation(.snappy(duration: 0.22)) {
            self.isError = isError
            self.text = message
        }
        dismissTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(duration))
            guard !Task.isCancelled else { return }
            withAnimation(.snappy(duration: 0.22)) {
                self?.text = nil
            }
        }
    }
}

struct StatusToast: View {
    let text: String
    var isError: Bool = false

    var body: some View {
        HStack(spacing: AppTheme.Space.s) {
            Image(systemName: isError ? "exclamationmark.circle.fill" : "checkmark.circle.fill")
                .foregroundStyle(isError ? AppTheme.warningText : AppTheme.accentText)
            Text(text)
                .font(AppTheme.Typography.inlineAction)
                .multilineTextAlignment(.center)
                .transaction { $0.animation = nil }
        }
        .padding(.horizontal, AppTheme.Space.l)
        .padding(.vertical, AppTheme.itemSpacing)
        .appGlass(in: Capsule(), interactive: false)
        .padding(.bottom, AppTheme.Space.xl)
        .accessibilityAddTraits(.isStaticText)
    }
}

struct SyncStatusBanner: View {
    let message: String
    var isLoading: Bool = false
    var onRetry: (() -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        AppCard(padding: AppTheme.compactCardPadding) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack(alignment: .center, spacing: AppTheme.itemSpacing) {
                    if isLoading {
                        ProgressView().controlSize(.small)
                        Text(message)
                            .font(AppTheme.Typography.tag)
                            .foregroundStyle(.secondary)
                    } else {
                        Image(systemName: "wifi.exclamationmark")
                            .foregroundStyle(AppTheme.warningText)
                            .accessibilityHidden(true)
                        Text(message)
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                if !isLoading, onRetry != nil || onDismiss != nil {
                    HStack(spacing: AppTheme.itemSpacing) {
                        if let onRetry {
                            AppInlineButton(title: "重试", icon: "arrow.clockwise", action: onRetry)
                        }
                        if let onDismiss {
                            AppInlineButton(title: "关闭", tint: .secondary, action: onDismiss)
                        }
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
    }
}

/// Mount on the content of a vertical ScrollView. The hint is revealed above the
/// first row, in the space already opened by the pull.
struct AppPullSync: ViewModifier {
    let action: String?
    let enabled: Bool
    let sync: @MainActor () async -> Void
    @State private var drag = SyncPullPhase.idle
    @State private var refreshing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        let phase: SyncPullPhase = refreshing ? .refreshing : enabled ? drag : .idle
        let height = AppTheme.rowMinHeight
        content
            .overlay(alignment: .top) {
                if let action, phase != .idle {
                    HStack(spacing: AppTheme.Space.s) {
                        if refreshing {
                            ProgressView().controlSize(.small)
                        } else {
                            Image(systemName: "arrow.down")
                                .accessibilityHidden(true)
                                .rotationEffect(.degrees(phase == .armed ? 180 : 0))
                                .animation(reduceMotion ? nil : .snappy(duration: 0.16), value: phase)
                        }
                        Text(phase.message(action: action))
                    }
                    .font(AppTheme.Typography.bodySecondary)
                    .foregroundStyle(.secondary)
                    .frame(height: height)
                    // The list keeps its own momentum on release. Only the hint
                    // tracks the rubber band, even during an in-flight sync.
                    .visualEffect { effect, geometry in
                        let gap = max(0, geometry.frame(in: .scrollView(axis: .vertical)).minY)
                        return effect
                            .offset(y: -(gap + height) / 2)
                            .opacity(min(1, gap / (height / 2)))
                    }
                    .allowsHitTesting(false)
                    .accessibilityElement(children: .combine)
                }
            }
            .background {
                ScrollPullObserver(threshold: height + AppTheme.Space.l, enabled: enabled && action != nil && !refreshing,
                    change: { drag = $0 }, trigger: {
                        guard !refreshing, enabled, action != nil else { return }
                        refreshing = true
                        Task { @MainActor in
                            await sync()
                            refreshing = false
                        }
                    })
            }
            .onChange(of: enabled) { _, active in if !active { drag = .idle } }
            .onChange(of: action == nil) { _, missing in if missing { drag = .idle } }
            .onDisappear { drag = .idle }
            .sensoryFeedback(.selection, trigger: phase) { old, new in old != .armed && new == .armed }
    }
}

/// Centered loading indicator paired with a secondary caption (mirrors Android `AppLoadingState`).
struct AppLoadingState: View {
    let message: String
    var topPadding: CGFloat = AppTheme.Space.xl
    var compact = false

    var body: some View {
        if compact {
            HStack(spacing: AppTheme.Space.s) {
                ProgressView().controlSize(.small).tint(.secondary).accessibilityHidden(true)
                Text(message)
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
        } else {
            ProgressView(message)
                .font(AppTheme.Typography.caption)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.top, topPadding)
        }
    }
}

struct AppNoticeBanner: View {
    let announcement: AppAnnouncement
    let onDismiss: () -> Void
    @Environment(\.openURL) private var openURL

    private var tint: Color {
        switch announcement.level {
        case "critical": AppTheme.destructive
        case "warning": AppTheme.warningText
        default: AppTheme.accentText
        }
    }

    var body: some View {
        AppCard(padding: AppTheme.compactCardPadding) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack(alignment: .top, spacing: AppTheme.itemSpacing) {
                    Image(systemName: announcement.level == "info" ? "info.circle.fill" : "exclamationmark.triangle.fill")
                        .foregroundStyle(tint)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        Text(announcement.title).font(AppTheme.Typography.captionBold)
                        Text(announcement.body)
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if announcement.dismissible {
                        Button(action: onDismiss) {
                            Image(systemName: "xmark")
                                .font(AppTheme.Typography.caption2Bold)
                                .foregroundStyle(.secondary)
                                .frame(width: 28, height: 28)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .frame(width: 44, height: 44, alignment: .topTrailing)
                        .contentShape(Rectangle())
                        .accessibilityLabel("关闭公告")
                    }
                }
                if let action = announcement.actionUrl, let url = URL(string: action) {
                    AppInlineButton(title: "查看详情") { openURL(url) }
                }
            }
        }
    }
}

/// Standard empty state with a primary recovery action.
struct AppEmptyState<Action: View>: View {
    let icon: String
    let title: String
    let description: String
    @ViewBuilder let action: () -> Action

    var body: some View {
        ContentUnavailableView {
            Label(title, systemImage: icon)
        } description: {
            Text(description)
                .font(AppTheme.Typography.caption)
        } actions: {
            action()
        }
    }
}

/// Compact status for the current score profile. The parent owns navigation and sync.
struct SyncHealthLine: View {
    let identity: PlayerIdentity?
    let credentialLoadFailed: Bool
    let isSyncing: Bool
    let hasSyncFailure: Bool
    var onOpenIdentity: (() -> Void)? = nil
    var onOpenAccounts: (() -> Void)? = nil
    var onRetry: (() -> Void)? = nil
    var showsProgress = true

    private var status: (text: String, tint: Color, isLoading: Bool, action: (() -> Void)?) {
        if credentialLoadFailed { return ("档案存储异常", AppTheme.destructive, false, onOpenAccounts) }
        if isSyncing {
            if showsProgress { return ("正在同步…", .secondary, true, nil) }
            return (identity?.lastSyncText() ?? "尚未同步", .secondary, false, nil)
        }
        if hasSyncFailure, let identity {
            let text: String
            if let epoch = identity.lastSyncedAtEpochMs, epoch > 0 {
                let day = Date(timeIntervalSince1970: Double(epoch) / 1000)
                let parts = Calendar.current.dateComponents([.month, .day], from: day)
                let shortDate = String(format: "%02d-%02d", parts.month ?? 1, parts.day ?? 1)
                text = "同步失败 · 显示 \(shortDate) 成绩"
            } else {
                text = "同步失败 · 点击重试"
            }
            return (text, AppTheme.destructive, false, onRetry ?? onOpenIdentity)
        }
        guard let identity else { return ("尚未同步", .secondary, false, nil) }
        if !identity.hasAnyChannel { return ("未绑定数据源", AppTheme.warningText, false, onOpenIdentity) }
        let lastSync = identity.lastSyncText() ?? "尚未同步"
        if identity.needsLXNSReauthForWrite {
            return ("\(lastSync) · 上传需重新登录", AppTheme.warningText, false, onOpenIdentity)
        }
        return (lastSync, .secondary, false, nil)
    }

    var body: some View {
        let status = status
        let label = HStack(spacing: AppTheme.Space.xs) {
            if status.isLoading {
                ProgressView()
                    .controlSize(.mini)
                    .accessibilityHidden(true)
            } else if status.tint != .secondary {
                Circle()
                    .fill(status.tint)
                    .frame(width: AppTheme.Space.xs, height: AppTheme.Space.xs)
                    .accessibilityHidden(true)
            }
            Text(status.text)
                .font(AppTheme.Typography.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)

        if let action = status.action {
            Button(action: action) { label }
                .buttonStyle(.plain)
        } else {
            label
        }
    }
}

/// Copy-only interaction: no tap action and no contextual menu.
struct CopyableContextModifier: ViewModifier {
    let value: String?
    let label: String
    let onCopy: (String, String) -> Void

    func body(content: Content) -> some View {
        if let value, !value.isEmpty {
            content
                .contentShape(Rectangle())
                .onLongPressGesture { onCopy(value, label) }
                .accessibilityAction(named: Text("复制\(label)")) { onCopy(value, label) }
        } else {
            content
        }
    }
}

/// Empty, unavailable and explanatory copy shown in place of content.
struct AppNoticeText: View {
    enum Style { case body, secondary }

    let text: String
    var style: Style = .body

    init(_ text: String, style: Style = .body) {
        self.text = text
        self.style = style
    }

    var body: some View {
        Text(text)
            .font(style == .body ? AppTheme.Typography.body : AppTheme.Typography.bodySecondary)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}
