import SwiftUI

struct MainTabView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    @State private var appIcon = AppIconChoice.current
    @State private var selectedTab: Int = 0
    @State private var updateSheetHeight: CGFloat = 320
    @State private var askingForTelemetry = false
    @State private var tabBar = AppTabBarController()

    var body: some View {
        Group {
            if store.catalogSetupPhase == .ready {
                tabs
            } else {
                CatalogSetupView(appIcon: appIcon)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { appIcon = .current }
        }
    }

    @ViewBuilder private func page(_ tab: AppRootTab) -> some View {
        switch tab {
        case .catalog: SongListView(selectedTab: $selectedTab)
        case .rating: RatingToolsView(selectedTab: $selectedTab)
        case .settings: SettingsView(appIcon: $appIcon, selectedTab: $selectedTab)
        }
    }

    @ViewBuilder private var sharedTabBar: some View {
        if #available(iOS 26.1, *), AppRootTab.usesPhoneBar {
            SharedPhoneTabBarHost(controller: tabBar, selection: $selectedTab)
        }
    }

    private var navigation: some View {
        TabView(selection: $selectedTab) {
            ForEach(AppRootTab.allCases, id: \.self) { tab in
                page(tab)
                    .toolbar(AppRootTab.usesPhoneBar ? .hidden : .automatic, for: .tabBar)
                    .tabItem { Label(tab.title, systemImage: tab.symbol) }
                    .tag(tab.rawValue)
            }
        }
        .overlay(alignment: .bottom) { sharedTabBar }
        .environment(tabBar)
        .onChange(of: selectedTab, initial: true) { _, value in
            if let tab = AppRootTab(rawValue: value) { tabBar.select(tab) }
        }
    }

    private var tabs: some View {
        navigation
            .tint(AppTheme.accent)
            .sensoryFeedback(.selection, trigger: selectedTab)
            .onAppear { askingForTelemetry = store.needsTelemetryChoice }
            .alert(TelemetryNotice.title, isPresented: $askingForTelemetry) {
                Button("不开启", role: .cancel) { store.enableAnonymousTelemetry = false }
                Button("同意并开启") { store.enableAnonymousTelemetry = true }
            } message: {
                Text(TelemetryNotice.prompt)
            }
            .sheet(
                item: Binding(
                    // The update check may finish while the artwork is still downloading.
                    get: { store.needsTelemetryChoice || askingForTelemetry ? nil : store.availableAppUpdate },
                    set: { store.availableAppUpdate = $0 }
                )
            ) { release in
                AppUpdateSheet(
                    release: release,
                    onMeasuredHeight: { height in
                        if height > 0, abs(updateSheetHeight - height) > 1 {
                            updateSheetHeight = height
                        }
                    },
                    onIgnore: {
                        store.ignoreAppUpdate(release)
                    },
                    onDismiss: {
                        store.availableAppUpdate = nil
                    }
                )
                .presentationDetents([.height(max(240, updateSheetHeight))])
                .presentationDragIndicator(.visible)
                .appSheetContainer()
            }
    }
}

@available(iOS 26.1, *)
private struct SharedPhoneTabBarHost: View {
    let controller: AppTabBarController
    @Binding var selection: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Group {
            if !controller.isHidden {
                AppPhoneBar(controller: controller, selection: $selection)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.32), value: controller.isHidden)
    }
}

private struct CatalogSetupView: View {
    let appIcon: AppIconChoice
    @Environment(DataStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let phase = store.catalogSetupPhase
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: AppTheme.Space.xl) {
                    VStack(spacing: AppTheme.Space.m) {
                        AppIconPreview(icon: appIcon, size: AppTheme.brandIconSize)
                            .accessibilityHidden(true)
                        Text("Starfold")
                            .font(AppTheme.Typography.detailHeroTitle)
                            .accessibilityAddTraits(.isHeader)
                    }
                    if let title = phase.launchTitle {
                        status(phase, title: title)
                            .id(phase)
                            .transition(.asymmetric(insertion: .opacity, removal: .identity))
                    }
                }
                .frame(maxWidth: AppTheme.setupColumnWidth)
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.xl)
                // Keep new actions below the moving title throughout the transition.
                .geometryGroup()
                .frame(maxWidth: .infinity, minHeight: proxy.size.height)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: phase)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .appPageBackground()
        .tint(AppTheme.accent)
    }

    private func status(_ phase: CatalogSetupPhase, title: String) -> some View {
        VStack(spacing: AppTheme.Space.l) {
            VStack(spacing: AppTheme.Space.s) {
                if phase == .preparing {
                    AppLoadingState(message: title, compact: true)
                } else {
                    HStack(spacing: AppTheme.Space.s) {
                        if phase == .downloading {
                            ProgressView().controlSize(.small).accessibilityHidden(true)
                        }
                        Text(title).font(AppTheme.Typography.cardTitle)
                    }
                }
                if let detail = phase.launchDetail {
                    Text(detail)
                        .font(AppTheme.Typography.body)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)

            if phase == .prompt {
                VStack(spacing: AppTheme.Space.s) {
                    AppPrimaryButton(title: "开始下载", icon: "icloud.and.arrow.down") {
                        store.chooseInitialDownload(true)
                    }
                    AppSecondaryButton(title: "稍后") { store.chooseInitialDownload(false) }
                }
            } else if phase == .downloading {
                AppSecondaryButton(title: "后台下载") { store.continueInBackground() }
            }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
    }
}

private struct SheetHeightPreferenceKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private struct NotesHeightPreferenceKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private struct AppUpdateSheet: View {
    let release: AppReleaseInfo
    let onMeasuredHeight: (CGFloat) -> Void
    let onIgnore: () -> Void
    let onDismiss: () -> Void

    @Environment(\.openURL) private var openURL
    @State private var measuredNotesHeight: CGFloat = 0

    private var screenHeight: CGFloat {
        let scene = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first
        return scene?.screen.bounds.height ?? 844
    }

    private var maxNotesHeight: CGFloat {
        min(300, screenHeight * 0.42)
    }

    private enum NoteLine: Identifiable {
        case heading(id: Int, text: String)
        case bullet(id: Int, text: String)
        case text(id: Int, text: String)

        var id: Int {
            switch self {
            case let .heading(id, _), let .bullet(id, _), let .text(id, _):
                return id
            }
        }
    }

    private var parsedNotes: [NoteLine] {
        var output: [NoteLine] = []
        let lines = release.notes.components(separatedBy: .newlines)
        for (idx, rawLine) in lines.enumerated() {
            let trimmed = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let cleaned = trimmed
                .replacingOccurrences(of: "**", with: "")
                .replacingOccurrences(of: "`", with: "")
            if cleaned.hasPrefix("#") {
                let heading = cleaned
                    .drop(while: { $0 == "#" || $0 == " " })
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !heading.isEmpty {
                    output.append(.heading(id: idx, text: heading))
                }
            } else if cleaned.hasPrefix("- ") || cleaned.hasPrefix("* ") || cleaned.hasPrefix("• ") {
                let bulletText = String(cleaned.dropFirst(2))
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !bulletText.isEmpty {
                    output.append(.bullet(id: idx, text: bulletText))
                }
            } else {
                output.append(.text(id: idx, text: cleaned))
            }
        }
        return output
    }

    var body: some View {
        let shouldScrollNotes = measuredNotesHeight > maxNotesHeight
        VStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
            HStack(spacing: AppTheme.Space.s) {
                Image(systemName: "arrow.down.circle.fill")
                    .font(AppTheme.Typography.heroTitle)
                    .foregroundStyle(AppTheme.accentText(for: .sheet))

                Text("发现新版本")
                    .font(AppTheme.Typography.cardTitle)
                    .foregroundStyle(.primary)

                AppCapsuleLabel(text: release.displayVersion, isNeutral: false, style: .count)

                Spacer(minLength: 0)
            }

            AppCard(padding: AppTheme.cardPadding) {
                Group {
                    if shouldScrollNotes {
                        ScrollView {
                            notesContent
                        }
                        .scrollIndicators(.visible)
                        .frame(height: maxNotesHeight)
                    } else {
                        notesContent
                    }
                }
            }

            VStack(spacing: AppTheme.Space.xs) {
                AppPrimaryButton(title: "前往更新") {
                    guard let url = URL(string: release.htmlURL) else { return }
                    onDismiss()
                    openURL(url)
                }

                HStack {
                    Button(action: onIgnore) {
                        Text("忽略此版本").frame(minHeight: 44).contentShape(Rectangle())
                    }
                    Spacer()
                    Button(action: onDismiss) {
                        Text("稍后提醒").frame(minHeight: 44).contentShape(Rectangle())
                    }
                }
                .font(AppTheme.Typography.rowTitle)
                .foregroundStyle(.secondary)
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, AppTheme.pagePadding)
        .padding(.top, AppTheme.Space.xl)
        .padding(.bottom, AppTheme.Space.m)
        .background {
            GeometryReader { proxy in
                Color.clear.preference(
                    key: SheetHeightPreferenceKey.self,
                    value: min(proxy.size.height, screenHeight * 0.85)
                )
            }
        }
        .onPreferenceChange(SheetHeightPreferenceKey.self) { height in
            onMeasuredHeight(height)
        }
    }

    @ViewBuilder
    private var notesContent: some View {
        Group {
            if parsedNotes.isEmpty {
                Text("已有新版本发布，建议更新以获得最新功能与体验优化。")
                    .font(AppTheme.Typography.body)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                    ForEach(Array(parsedNotes.enumerated()), id: \.element.id) { index, line in
                        switch line {
                        case let .heading(_, text):
                            Text(text)
                                .font(AppTheme.Typography.subheadlineBold)
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.top, index == 0 ? 0 : AppTheme.Space.xs)
                        case let .bullet(_, text):
                            HStack(alignment: .top, spacing: AppTheme.Space.s) {
                                Text("•")
                                    .font(AppTheme.Typography.body)
                                    .foregroundStyle(AppTheme.accentText(for: .sheet))
                                Text(text)
                                    .font(AppTheme.Typography.body)
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        case let .text(_, text):
                            Text(text)
                                .font(AppTheme.Typography.body)
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .background {
            GeometryReader { proxy in
                Color.clear.preference(
                    key: NotesHeightPreferenceKey.self,
                    value: proxy.size.height
                )
            }
        }
        .onPreferenceChange(NotesHeightPreferenceKey.self) { height in
            if abs(measuredNotesHeight - height) > 1 {
                measuredNotesHeight = height
            }
        }
    }
}
