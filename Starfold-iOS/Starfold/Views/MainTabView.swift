import SwiftUI

struct MainTabView: View {
    @Environment(DataStore.self) private var store
    @State private var selectedTab: Int = 0
    @State private var updateSheetHeight: CGFloat = 320

    var body: some View {
        if store.catalogSetupPhase == .ready {
            tabs
        } else {
            CatalogSetupView()
        }
    }

    private var tabs: some View {
        TabView(selection: $selectedTab) {
            SongListView(selectedTab: selectedTab)
                .tabItem {
                    Label("曲库", systemImage: "music.note.list")
                }
                .tag(0)

            RatingToolsView(selectedTab: $selectedTab)
                .tabItem {
                    Label("Rating 与查分", systemImage: "chart.bar.doc.horizontal")
                }
                .tag(1)

            SettingsView()
                .tabItem {
                    Label("设置与数据", systemImage: "gearshape")
                }
                .tag(2)
        }
        .tint(AppTheme.accent)
        .sensoryFeedback(.selection, trigger: selectedTab)
        .sheet(
            item: Binding(
                get: { store.availableAppUpdate },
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

private struct CatalogSetupView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    @State private var showPrompt = false

    var body: some View {
        VStack(spacing: AppTheme.Space.xl) {
            AppIconPreview(icon: .levels, size: 72)
            if store.catalogSetupPhase == .downloading {
                AppLoadingState(message: "正在下载曲库和曲绘")
                    .multilineTextAlignment(.center)
                AppSecondaryButton(title: "后台下载") {
                    store.continueInBackground()
                }
            }
        }
        .padding(.horizontal, AppTheme.pagePadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .appTabRootBackground()
        .tint(AppTheme.accent)
        .onChange(of: store.catalogSetupPhase == .prompt && scenePhase == .active, initial: true) { _, canPresent in
            if canPresent { showPrompt = true }
        }
        .alert("下载曲库和曲绘？", isPresented: $showPrompt) {
            Button("开始下载") { store.chooseInitialDownload(true) }
            Button("稍后", role: .cancel) { store.chooseInitialDownload(false) }
        } message: {
            Text("歌曲资料、谱面数据和曲绘缩略图共约 50 MB，之后会自动更新。")
        }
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
