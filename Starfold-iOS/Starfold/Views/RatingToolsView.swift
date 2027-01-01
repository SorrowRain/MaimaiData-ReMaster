import SwiftUI

struct RatingToolsView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase

    @Binding var selectedTab: Int

    @State private var path = NavigationPath()
    @State private var scoreRecommendSession = ScoreRecommendSessionState()
    @State private var toast = ToastState()
    @State private var syncAlertTitle = "同步失败"
    @State private var syncErrorMessage: String?
    @State private var showAddSheet = false
    @State private var b50Preview: B50PreviewModel?
    @State private var b50PresentationRequest: UUID?

    private var b50ProgressText: String {
        let progress = store.b50RenderProgress
        return "\(progress.completed)/\(progress.total)"
    }

    private enum ToolRoute: Hashable {
        case versionCheck
        case levelCheck
        case calculator
        case courseCheck
        case scoreRecommend
        case accountManagement
    }

    private enum BestSection: Hashable {
        case b35, b15
    }

    var body: some View {
        let summary = store.best50Summary
        let hasRecords = !summary.b35.isEmpty || !summary.b15.isEmpty

        NavigationStack(path: $path) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: AppTheme.cardSpacing) {
                        if let announcement = store.syncAnnouncement {
                            AppNoticeBanner(announcement: announcement) { store.dismissAnnouncement(announcement) }
                        }
                        if let identity = store.activeIdentity {
                            ratingSummaryCard(identity: identity, summary: summary) { section in
                                withAnimation(.smooth) { proxy.scrollTo(section, anchor: .top) }
                            }
                        } else if store.credentialStoreLoadFailed {
                            AppCard {
                                syncHealthLine(identity: nil)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        } else if !store.isLoadingLocalData {
                            addProfileCard
                        }
                        toolsCard(hasRecords: hasRecords)
                        if !hasRecords && (store.isLoadingLocalData || store.isRestoringCachedRecords) {
                            AppLoadingState(message: "正在读取成绩…")
                        } else if let identity = store.activeIdentity {
                            if !hasRecords {
                                emptyRecordsState(identity: identity)
                            } else {
                                if !summary.b35.isEmpty {
                                    bestSection(title: "旧版本 B35", records: summary.b35).id(BestSection.b35)
                                }
                                if !summary.b15.isEmpty {
                                    bestSection(title: "现行版本 B15", records: summary.b15).id(BestSection.b15)
                                }
                            }
                        }
                    }
                    .padding(.horizontal, AppTheme.pagePadding)
                    .padding(.vertical, AppTheme.Space.m)
                }
                .refreshable {
                    guard store.activeIdentity != nil else { return }
                    await syncRecords()
                }
            }
            .appTabRootBackground()
            .navigationTitle("Rating 与查分")
            .navigationBarTitleDisplayMode(.inline)
            .statusToast(toast)
            .errorAlert(syncAlertTitle, message: $syncErrorMessage)
            .sheet(isPresented: $showAddSheet) {
                AddIdentitySheet { summaryText in
                    toast.show(summaryText, duration: 2.0)
                }
            }
            .fullScreenCover(item: $b50Preview, onDismiss: { b50PresentationRequest = nil }) { model in
                B50PreviewCover(
                    model: model,
                    onRegenerate: { Task { await generateBest50Image(forceRefresh: true) } },
                    onCancelRender: cancelBest50Render
                )
            }
            .onChange(of: selectedTab) { _, _ in b50PresentationRequest = nil }
            .onChange(of: path) { _, _ in b50PresentationRequest = nil }
            .onChange(of: showAddSheet) { _, showing in
                if showing { b50PresentationRequest = nil }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { b50PresentationRequest = nil }
            }
            .task(id: "\(store.isLoadingLocalData)_\(store.isRestoringCachedRecords)_\(store.activeIdentityId ?? "")") {
                if !store.isLoadingLocalData &&
                    !store.isRestoringCachedRecords &&
                    store.records.isEmpty &&
                    store.activeIdentity?.hasAnyChannel == true,
                    store.lastSyncFailure?.identityId != store.activeIdentityId {
                    await syncRecords(isAutomatic: true)
                }
            }
            .navigationDestination(for: ToolRoute.self) { route in
                switch route {
                case .versionCheck:
                    VersionCheckView()
                case .levelCheck:
                    LevelCheckView()
                case .calculator:
                    RatingCalculatorView()
                case .courseCheck:
                    CourseCheckView()
                case .scoreRecommend:
                    ScoreRecommendView(session: scoreRecommendSession)
                case .accountManagement:
                    AccountManagementView()
                }
            }
            .navigationDestination(for: ScoreRecommendDiscoveryRoute.self) { _ in
                ScoreRecommendDiscoveryView(session: scoreRecommendSession)
            }
            .navigationDestination(for: PlayerArchiveRoute.self) { route in
                PlayerArchiveView(identityId: route.identityId)
            }
            .navigationDestination(for: IdentityDetailRoute.self) { route in
                IdentityDetailView(identityId: route.identityId)
            }
            .navigationDestination(for: SongDetailRoute.self) { route in
                SongDetailView(song: route.song, initialDifficulty: route.initialDifficulty)
            }
            .navigationDestination(for: SongData.self) { song in
                SongDetailView(song: song)
            }
        }
    }

    // MARK: - Profile

    private func ratingSummaryCard(
        identity: PlayerIdentity,
        summary: Best50Summary,
        onScroll: @escaping (BestSection) -> Void
    ) -> some View {
        let hasRecords = !summary.b35.isEmpty || !summary.b15.isEmpty

        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                HStack(alignment: .center, spacing: 0) {
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        profileButton(identity: identity)
                        HStack(spacing: AppTheme.Space.s) {
                            syncHealthLine(identity: identity)
                            if store.serverRegion != .cn {
                                Text("按\(store.serverRegion.shortName)规则换算")
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .fixedSize()
                            }
                        }
                    }
                    Spacer(minLength: AppTheme.Space.s)
                    if identity.hasAnyChannel {
                        AppInlineButton(
                            title: "同步成绩",
                            isLoading: store.isSyncingRecords,
                            isDisabled: store.isLoadingLocalData || store.isRestoringCachedRecords
                        ) {
                            Task { await syncRecords() }
                        }
                    } else {
                        AppInlineButton(title: "绑定账号") {
                            path.append(IdentityDetailRoute(identityId: identity.id))
                        }
                    }
                }
                HStack(alignment: .center, spacing: 0) {
                    Text(hasRecords ? "\(summary.totalRating)" : "—")
                        .font(AppTheme.Typography.ratingHero)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Spacer(minLength: AppTheme.Space.m)
                    Grid(horizontalSpacing: 0, verticalSpacing: 0) {
                        summaryRow(title: "B35", value: hasRecords ? "\(summary.b35Rating)" : "—",
                                   onTap: summary.b35.isEmpty ? nil : { onScroll(.b35) })
                        summaryRow(title: "B15", value: hasRecords ? "\(summary.b15Rating)" : "—",
                                   onTap: summary.b15.isEmpty ? nil : { onScroll(.b15) })
                    }
                    .fixedSize()
                }
            }
        }
    }

    /// Always opens the active profile; switching and managing profiles live in Settings.
    private func profileButton(identity: PlayerIdentity) -> some View {
        Button {
            path.append(PlayerArchiveRoute(identityId: identity.id))
        } label: {
            HStack(spacing: AppTheme.Space.xs) {
                Text(identity.primaryDisplayName)
                    .font(AppTheme.Typography.cardTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Image(systemName: "chevron.right")
                    .font(AppTheme.Typography.captionBold)
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("查看 \(identity.primaryDisplayName) 玩家档案")
    }

    private func syncHealthLine(identity: PlayerIdentity?) -> some View {
        let hasFailure = store.lastSyncFailure.map { $0.identityId == identity?.id } ?? false
        return SyncHealthLine(
            identity: identity,
            credentialLoadFailed: store.credentialStoreLoadFailed,
            isSyncing: store.isSyncingRecords,
            hasSyncFailure: hasFailure,
            onOpenIdentity: identity.map { profile in { path.append(IdentityDetailRoute(identityId: profile.id)) } },
            onOpenAccounts: { path.append(ToolRoute.accountManagement) },
            onRetry: hasFailure && identity?.hasAnyChannel == true ? { Task { await syncRecords() } } : nil,
            showsProgress: false
        )
    }

    // Returns a bare GridRow: wrapping the row in a Button would stop it being a grid row, so each cell is tappable.
    private func summaryRow(title: String, value: String, onTap: (() -> Void)?) -> some View {
        GridRow(alignment: .firstTextBaseline) {
            summaryCell(onTap: onTap) {
                Text(title)
                    .font(AppTheme.Typography.captionMono)
                    .foregroundStyle(onTap == nil ? Color.secondary : AppTheme.accentText)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
            }
            .accessibilityHidden(true)
            .gridColumnAlignment(.leading)

            summaryCell(onTap: onTap) {
                Text(value)
                    .font(AppTheme.Typography.rowMetric)
                    .foregroundStyle(.primary)
                    .padding(.leading, AppTheme.Space.m)
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel(onTap == nil ? "\(title) \(value)" : "查看 \(title) 成绩，\(value) 分")
            .gridColumnAlignment(.trailing)
        }
    }

    @ViewBuilder
    private func summaryCell<Cell: View>(onTap: (() -> Void)?, @ViewBuilder label: () -> Cell) -> some View {
        if let onTap {
            Button(action: onTap, label: label)
                .buttonStyle(.plain)
        } else {
            label()
        }
    }

    private func emptyRecordsState(identity: PlayerIdentity) -> some View {
        AppEmptyState(icon: "tray", title: "暂无成绩数据",
                      description: identity.hasAnyChannel ? "同步数据源以获取最新成绩" : "绑定数据源后即可查看成绩") {
            if identity.hasAnyChannel {
                AppPrimaryButton(title: "立即同步", isLoading: store.isSyncingRecords) {
                    Task { await syncRecords() }
                }
            } else {
                AppPrimaryButton(title: "绑定账号") {
                    path.append(IdentityDetailRoute(identityId: identity.id))
                }
            }
        }
    }

    private var addProfileCard: some View {
        AppCard {
            VStack(spacing: AppTheme.Space.m) {
                Image(systemName: "person.crop.circle.badge.plus")
                    .font(AppTheme.Typography.heroTitle)
                    .foregroundStyle(AppTheme.accentText)
                    .frame(width: 52, height: 52)
                    .background(AppTheme.accent.opacity(0.12), in: Circle())
                Text("添加成绩档案")
                    .font(AppTheme.Typography.cardTitle)
                Text("绑定成绩档案后即可查看 Rating 与 Best 50")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                AppPrimaryButton(title: "添加档案") {
                    showAddSheet = true
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, AppTheme.Space.s)
        }
    }

    // MARK: - Tools & Best Records

    private func toolsCard(hasRecords: Bool) -> some View {
        AppCard(padding: AppTheme.Space.l) {
            Grid(horizontalSpacing: AppTheme.Space.s, verticalSpacing: AppTheme.Space.l) {
                GridRow {
                    Button {
                        if store.isRenderingB50 {
                            cancelBest50Render()
                        } else {
                            Task { await generateBest50Image(forceRefresh: false) }
                        }
                    } label: {
                        RatingToolTile(title: store.isRenderingB50 ? "取消 \(b50ProgressText)" : "生成 B50",
                                       assetIcon: "tool_icon_b50", isLoading: store.isRenderingB50)
                    }
                    .disabled(!hasRecords && !store.isRenderingB50)
                    .opacity(hasRecords || store.isRenderingB50 ? 1 : 0.45)
                    .accessibilityHint(hasRecords || store.isRenderingB50 ? "" : "同步成绩后可生成 Best 50 图片")

                    NavigationLink(value: ToolRoute.calculator) {
                        RatingToolTile(title: "Ra 计算器", assetIcon: "tool_icon_calculator")
                    }

                    NavigationLink(value: ToolRoute.scoreRecommend) {
                        RatingToolTile(title: "推分规划", assetIcon: "tool_icon_plan")
                    }
                }

                GridRow {
                    NavigationLink(value: ToolRoute.versionCheck) {
                        RatingToolTile(title: "牌子进度", assetIcon: "tool_icon_plate")
                    }

                    NavigationLink(value: ToolRoute.levelCheck) {
                        RatingToolTile(title: "等级进度", assetIcon: "tool_icon_level")
                    }

                    NavigationLink(value: ToolRoute.courseCheck) {
                        RatingToolTile(title: "段位认定", assetIcon: "tool_icon_course")
                    }
                }
            }
            .buttonStyle(RatingToolButtonStyle())
        }
    }

    @ViewBuilder
    private func bestSection(title: String, records: [ProberRecord]) -> some View {
        if let statistics = bestRatingStatistics(records) {
            AppSectionCard(
                title: title,
                subtitle: String(format: "最低 %d · 平均 %.1f", statistics.minimum, statistics.average),
                padding: AppTheme.compactCardPadding
            ) {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: AppTheme.Space.l), GridItem(.flexible())], spacing: AppTheme.Space.xl) {
                    ForEach(records) { record in
                        let song = store.songsById[record.songId]
                        if let song {
                            NavigationLink(value: SongDetailRoute(song: song, initialDifficulty: record.difficulty)) {
                                BestRecordCell(record: record, song: song)
                            }
                            .buttonStyle(.plain)
                        } else {
                            BestRecordCell(record: record, song: nil)
                        }
                    }
                }
                .appDenseDynamicType()
            }
        }
    }

    // MARK: - Sync & Image Generation

    private func syncRecords(isAutomatic: Bool = false) async {
        let identityId = store.activeIdentityId
        do {
            let outcome = try await store.syncActiveIdentityDefault()
            guard !isAutomatic, !Task.isCancelled, store.activeIdentityId == identityId else { return }
            if let warning = outcome.warningMessage {
                syncAlertTitle = "部分同步成功"
                syncErrorMessage = warning
            } else {
                toast.show("成绩已同步", duration: 1.8)
            }
        } catch {
            guard !isAutomatic, !Task.isCancelled, store.activeIdentityId == identityId,
                  let message = DataStore.recordSyncFailureMessage(error) else { return }
            syncAlertTitle = "同步失败"
            syncErrorMessage = message
        }
    }

    private func generateBest50Image(forceRefresh: Bool) async {
        guard !store.isRenderingB50 else { return }
        let request = UUID()
        b50PresentationRequest = request
        let outcome = await store.renderBest50(forceRefresh: forceRefresh)
        // Only background drops the result: Control Center leaves the scene inactive but still on screen.
        guard let outcome, b50PresentationRequest == request, selectedTab == 1, path.isEmpty, scenePhase != .background,
              !showAddSheet, store.availableAppUpdate == nil, !forceRefresh || b50Preview != nil else { return }
        switch outcome {
        case let .ready(result):
            if let preview = b50Preview {
                // Keep the presented cover stable and update the image and its missing count together.
                preview.result = result
            } else {
                b50Preview = B50PreviewModel(result: result)
            }
        case .stale:
            let message = "生成期间成绩已变更，请重新生成"
            if let preview = b50Preview {
                preview.errorMessage = message
            } else {
                syncAlertTitle = "提示"
                syncErrorMessage = message
            }
        }
    }

    private func cancelBest50Render() {
        b50PresentationRequest = nil
        store.cancelBest50Render()
    }

}

@MainActor
@Observable
private final class B50PreviewModel: Identifiable {
    var result: Best50Renderer.RenderResult
    var errorMessage: String?

    init(result: Best50Renderer.RenderResult) {
        self.result = result
    }
}

private struct B50PreviewCover: View {
    @Environment(DataStore.self) private var store
    @Bindable var model: B50PreviewModel
    let onRegenerate: () -> Void
    let onCancelRender: () -> Void

    var body: some View {
        let progress = store.b50RenderProgress
        let missing = model.result.missingCoverCount
        let rendering = store.isRenderingB50
        PhotoPreviewScaffold(
            title: "Best 50 预览",
            image: model.result.image,
            accessibilityLabel: "Best50 成绩图，可双击或双指缩放预览",
            shareAccessibilityLabel: "分享 Best50 图片",
            fileNamePrefix: "\(Bundle.appDisplayName)_B50",
            onRegenerate: missing > 0 ? nil : onRegenerate,
            renderProgress: rendering ? "\(progress.completed)/\(progress.total)" : nil,
            onCancelRender: onCancelRender
        ) {
            ProgressView().tint(.white)
        } bottomAccessory: {
            if missing > 0 {
                HStack(spacing: AppTheme.Space.m) {
                    Text("有 \(missing) 处曲绘未加载")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.white)
                    AppInlineButton(title: rendering ? "取消补图" : "重试补图", tint: .white,
                                    action: rendering ? onCancelRender : onRegenerate)
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.bottom, AppTheme.Space.m)
            }
        }
        .errorAlert("提示", message: $model.errorMessage)
    }
}

private struct RatingToolButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.95 : 1)
            .opacity(configuration.isPressed ? 0.72 : 1)
            .animation(.snappy(duration: 0.16), value: configuration.isPressed)
    }
}

private struct RatingToolTile: View {
    let title: String
    let assetIcon: String
    var isLoading = false

    var body: some View {
        VStack(spacing: 6) {
            if isLoading {
                ProgressView()
                    .frame(width: 42, height: 42)
            } else {
                AppIconTile(assetIcon: assetIcon, role: .brand, size: 42)
            }
            Text(title)
                .font(AppTheme.Typography.captionBold)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, AppTheme.Space.xs)
        .padding(.horizontal, AppTheme.Space.xs)
        .contentShape(RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous))
    }
}

private struct BestRecordCell: View {
    let record: ProberRecord
    let song: SongData?

    var body: some View {
        HStack(spacing: AppTheme.Space.s) {
            SongCoverBadgeView(song: song, size: .compact, borderColor: record.difficulty.boardDarkColor)
            VStack(alignment: .leading, spacing: 0) {
                Text(record.title)
                    .font(AppTheme.Typography.cellTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                // Optical spacing agreed for the compact three-line record cell.
                Text(String(format: "%.4f%%", record.achievements))
                    .font(AppTheme.Typography.cellMetric)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .padding(.top, 3)
                HStack(spacing: AppTheme.Space.xs) {
                    DifficultyLevelBadge(difficulty: record.difficulty, text: String(format: "%.1f", record.ds))
                    Image(systemName: "arrow.right")
                        .font(AppTheme.Typography.caption2Bold)
                        .foregroundStyle(.tertiary)
                    Text("\(record.computedRating)")
                        .font(AppTheme.Typography.captionMetaBold)
                        .foregroundStyle(AppTheme.accentText)
                }
                .padding(.top, 5)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(record.title)，\(record.difficulty.shortName)，定数 \(String(format: "%.1f", record.ds))，达成率 \(String(format: "%.4f%%", record.achievements))，Rating \(record.computedRating)")
    }
}
