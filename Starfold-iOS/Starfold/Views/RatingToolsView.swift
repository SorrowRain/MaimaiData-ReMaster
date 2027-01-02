import SwiftUI

/// The avatar switches profiles. The name opens the current player's details.
private struct RatingProfileButton: View {
    let current: PlayerIdentity
    let multiple: Bool
    let show: () -> Void

    var body: some View {
        Button(action: show) {
            PlayerAvatarView(identity: current)
                .overlay(alignment: .bottomTrailing) {
                    if multiple {
                        Image(systemName: "arrow.left.arrow.right")
                            .font(AppTheme.Typography.caption2Bold)
                            .foregroundStyle(.white)
                            .padding(AppTheme.Space.xs)
                            .background(AppTheme.accent, in: Circle())
                            .overlay(Circle().stroke(.background, lineWidth: AppTheme.Stroke.hairline))
                            .offset(x: AppTheme.Space.xxs, y: AppTheme.Space.xxs)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(multiple ? "切换档案" : RatingShortcut.archive.title)
        .accessibilityValue(current.primaryDisplayName)
    }
}

struct RatingToolsView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase

    @Binding var selectedTab: Int

    @State private var path = NavigationPath()
    @State private var toast = ToastState()
    @State private var syncAlertTitle = "同步失败"
    @State private var syncErrorMessage: String?
    @State private var showAddSheet = false
    @State private var editor = RatingPageEditor()
    @State private var showingTools = false
    @State private var showingProfiles = false
    @State private var b50Preview: B50PreviewModel?
    @State private var b50PresentationRequest: UUID?

    /// Handed down unread: the export buttons read it, so this screen doesn't rebuild on each tick.
    private var exportProgress: () -> String? {
        let store = store
        return { store.b50ExportProgress }
    }

    private enum ToolRoute: Hashable {
        case versionCheck
        case levelCheck
        case calculator
        case courseCheck
        case playQueue(scope: String)
        case practice(scope: String, initial: PracticeQuery?)
        case checklistGoal(id: String, scope: String)
        case best(scope: String, bucket: Int)
        case distances(scope: String, target: RatingDistances.Target)
        case history(identity: String)
        case latest(identity: String, plays: Bool)
        case accountManagement
    }

    var body: some View {
        let input = store.ratingInput
        let summary = input.best50
        let hasRecords = input.hasScores

        let editing = editor.editing
        let owner = store.ratingScope
        NavigationStack(path: $path) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: AppTheme.cardSpacing) {
                        Group {
                            if let announcement = store.syncAnnouncement {
                                AppNoticeBanner(announcement: announcement) { store.dismissAnnouncement(announcement) }
                            }
                            if let identity = store.activeIdentity {
                                ratingSummaryCard(identity: identity, summary: summary)
                            } else if store.credentialStoreLoadFailed {
                                AppCard {
                                    syncHealthLine(identity: nil)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            } else if !store.isLoadingLocalData {
                                addProfileCard
                            }
                        }
                        .allowsHitTesting(!editing)
                        .accessibilityHidden(editing)
                        .opacity(editing ? 0.5 : 1)
                        if !editing && !store.needsRatingRepair &&
                            store.activeIdentity != nil && !hasRecords {
                            if store.isLoadingLocalData || store.isRestoringCachedRecords {
                                AppLoadingState(message: "正在读取成绩…")
                            } else if let identity = store.activeIdentity {
                                emptyRecordsState(identity: identity)
                            }
                        } else {
                            RatingModulesView(
                                exportProgress: exportProgress,
                                editor: editor, onBeginEdit: beginEditing,
                                onReveal: { kind in
                                    withAnimation(.snappy) { proxy.scrollTo(kind) }
                                }, open: openWidget
                            )
                        }
                    }
                    .padding(.horizontal, AppTheme.pagePadding)
                    .padding(.top, AppTheme.Space.m)
                    .padding(.bottom, AppTheme.Space.m)
                    .modifier(AppPullSync(action: store.ratingSyncTitle, enabled: !editing && store.canSyncRating) {
                        await syncManually(owner: owner)
                    })
                }
                .id(owner)
                .scrollBounceBehavior(.always, axes: .vertical)
                .ratingScrollEdge()
                .appTabBar(.rating,
                           action: .tools(open: { showingTools = true }),
                           hidden: editing || !path.isEmpty)
            }
            .appTabRootBackground()
            .sensoryFeedback(.impact(weight: .light), trigger: editor.dragSession)
            .navigationTitle(editing ? "编辑布局" : "Rating 与查分")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(editing || AppRootTab.usesPhoneBar ? .hidden : .automatic, for: .tabBar)
            .toolbar {
                if editing {
                    RatingEditToolbar(editor: editor, save: saveEditing)
                } else if !AppRootTab.usesPhoneBar {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showingTools = true } label: { Label("全部工具", systemImage: "square.grid.2x2") }
                    }
                }
            }
            .modifier(RatingEditPresentation(editor: editor))
            .sheet(isPresented: $showingProfiles) { profileSheet }
            .sheet(isPresented: $showingTools) {
                RatingToolGallery(access: store.ratingAccess, exportProgress: exportProgress,
                                  exportAvailable: hasRecords,
                                  onSelect: { tool in
                    showingTools = false
                    openWidget(.tool(tool))
                }, onClose: { showingTools = false })
            }
            .statusToast(toast, aboveTabBar: !editing)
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
            .onChange(of: store.ratingScope) { _, _ in
                b50PresentationRequest = nil
                b50Preview = nil
                editor.close()
                showingTools = false
                showingProfiles = false
            }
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
                case let .playQueue(scope):
                    PlayQueueView(scope: scope) { path.append(ToolRoute.practice(scope: scope, initial: nil)) }
                case let .practice(scope, initial):
                    PracticeView(scope: scope, initial: initial)
                case let .checklistGoal(id, scope):
                    ChecklistGoalView(goalID: id, scope: scope)
                case let .best(scope, bucket):
                    RatingBestView(scope: scope, initialBucket: bucket)
                case let .distances(scope, target):
                    RatingDistancesView(scope: scope, target: target)
                case let .history(identity):
                    RatingHistoryView(identityId: identity)
                case let .latest(identity, plays):
                    RatingLatestView(identity: identity, plays: plays)
                case .accountManagement:
                    AccountManagementView()
                }
            }
            .navigationDestination(for: IdentityDetailRoute.self) { route in
                IdentityDetailView(identityId: route.identityId, opensSync: route.opensSync)
            }
            .navigationDestination(for: SongDetailRoute.self) { route in
                SongDetailView(song: route.song, initialDifficulty: route.initialDifficulty)
            }
            .navigationDestination(for: SongData.self) { song in
                SongDetailView(song: song)
            }
        }
    }

    private func beginEditing(_ kind: RatingWidgetKind?) {
        guard store.ratingAvailable, !store.needsRatingRepair,
              !editor.editing, path.isEmpty else { return }
        b50PresentationRequest = nil
        let board = store.ratingBoard
        let context = RatingLayoutContext(active: board.activeWidgets(hasNear: editor.nearScope == store.ratingScope),
                                          access: store.ratingAccess,
                                          groups: board.widgetGroups(input: store.ratingInput))
        editor.start(RatingLayoutDraft(scope: store.ratingScope, context: context, layout: board.layout), at: kind)
    }

    private func saveEditing() {
        if store.ratingAvailable, !store.needsRatingRepair,
           let layout = editor.draft?.commit(for: store.ratingScope) {
            store.updateRatingBoard { $0.layout = layout }
        }
        editor.close()
    }

    private func openWidget(_ action: RatingWidgetAction) {
        guard !editor.editing else { return }
        let scope = store.ratingScope
        switch action {
        case let .song(chart):
            guard let song = chart.resolve(in: store.ratingInput) else { return }
            path.append(SongDetailRoute(song: song, initialDifficulty: .from(genre: song.basicInfo.genre, index: chart.index)))
        case let .checklist(id): path.append(ToolRoute.checklistGoal(id: id, scope: scope))
        case let .best(bucket): path.append(ToolRoute.best(scope: scope, bucket: bucket))
        case let .distance(target):
            guard target.stars == nil || store.ratingAccess.allows(RatingShortcut.stars) else { return }
            path.append(ToolRoute.distances(scope: scope, target: target))
        case let .practice(query): path.append(ToolRoute.practice(scope: scope, initial: query))
        case let .tool(tool):
            guard store.ratingAccess.allows(tool) else {
                if store.activeIdentity == nil { path.append(ToolRoute.accountManagement) }
                return
            }
            switch tool {
            case .best: path.append(ToolRoute.best(scope: scope, bucket: store.best50Summary.initialBestPage))
            case .export:
                if store.isRenderingB50 { cancelBest50Render() }
                else if !store.ratingInput.hasScores { toast.show("同步成绩后可生成 Best 50 图片") }
                else { Task { await generateBest50Image(forceRefresh: false) } }
            case .profile: path.append(ToolRoute.accountManagement)
            case .archive:
                if let id = store.activeIdentity?.id { path.append(IdentityDetailRoute(identityId: id)) }
            case .history:
                if let id = store.activeIdentity?.id { path.append(ToolRoute.history(identity: id)) }
            case .changes, .plays:
                if let id = store.activeIdentity?.id { path.append(ToolRoute.latest(identity: id, plays: tool == .plays)) }
            case .near, .stars: path.append(ToolRoute.distances(scope: scope, target: tool == .stars ? .four : .sss))
            case .plan: path.append(ToolRoute.playQueue(scope: scope))
            case .plate: path.append(ToolRoute.versionCheck)
            case .level: path.append(ToolRoute.levelCheck)
            case .calculator: path.append(ToolRoute.calculator)
            case .course: path.append(ToolRoute.courseCheck)
            case .practice: path.append(ToolRoute.practice(scope: scope, initial: nil))
            }
        }
    }

    // MARK: - Profile

    @ViewBuilder
    private var profileSheet: some View {
        if let identity = store.activeIdentity {
            RatingProfileSheet(
                current: identity, players: store.identities,
                canSwitch: !store.isSyncingRecords && !store.credentialStoreLoadFailed,
                onClose: { showingProfiles = false },
                onManage: {
                    showingProfiles = false
                    if !editor.editing { path.append(ToolRoute.accountManagement) }
                },
                onSwitch: { player in
                    showingProfiles = false
                    guard !editor.editing, store.activeIdentityId == identity.id, !store.isSyncingRecords,
                          !store.credentialStoreLoadFailed else { return }
                    store.switchIdentity(to: player.id)
                    if store.activeIdentityId == player.id {
                        toast.show("已切换至 \(player.primaryDisplayName)", duration: 1.6)
                    }
                }
            )
        }
    }

    private func profileLine(_ identity: PlayerIdentity) -> some View {
        ViewThatFits(in: .horizontal) {
            profileDetails(identity, actionBesideName: false)
            profileDetails(identity, actionBesideName: true)
        }
    }

    // Let a long status use the entire line without giving the button its own row.
    private func profileDetails(_ identity: PlayerIdentity, actionBesideName: Bool) -> some View {
        HStack(spacing: AppTheme.Space.m) {
            let multiple = store.identities.count > 1
            RatingProfileButton(current: identity, multiple: multiple) {
                guard !editor.editing else { return }
                if multiple { showingProfiles = true }
                else { path.append(IdentityDetailRoute(identityId: identity.id)) }
            }
            .fixedSize()
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                HStack(spacing: AppTheme.Space.s) {
                    profileButton(identity: identity)
                    if actionBesideName {
                        Spacer(minLength: 0)
                        profileAction(identity).fixedSize()
                    }
                }
                FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.xs) {
                    syncHealthLine(identity: identity)
                    if store.serverRegion != .cn {
                        Text("按\(store.serverRegion.shortName)规则换算")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !actionBesideName { profileAction(identity).fixedSize() }
        }
    }

    @ViewBuilder
    private func profileAction(_ identity: PlayerIdentity) -> some View {
        let owner = store.ratingScope
        if let title = store.ratingSyncTitle {
            AppInlineButton(
                title: title,
                icon: "arrow.triangle.2.circlepath",
                isLoading: store.isSyncingRecords,
                isDisabled: !store.canSyncRating,
                widthReference: title
            ) {
                Task { await syncManually(owner: owner) }
            }
            .accessibilityValue(store.isSyncingRecords ? "正在同步" : "")
        } else {
            AppInlineButton(title: "绑定账号", icon: "link") {
                if !editor.editing { path.append(IdentityDetailRoute(identityId: identity.id, opensSync: true)) }
            }
        }
    }

    private func ratingSummaryCard(identity: PlayerIdentity, summary: Best50Summary) -> some View {
        let hasBest = !summary.b35.isEmpty || !summary.b15.isEmpty
        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                profileLine(identity)
                RatingScoreSummary(
                    summary: summary,
                    onTotal: hasBest ? { openWidget(.best(summary.initialBestPage)) } : nil,
                    onB35: hasBest ? { openWidget(.best(0)) } : nil,
                    onB15: hasBest ? { openWidget(.best(1)) } : nil
                )
            }
        }
    }

    /// The name always opens the active archive, even when the avatar can switch profiles.
    private func profileButton(identity: PlayerIdentity) -> some View {
        Button {
            if !editor.editing { path.append(IdentityDetailRoute(identityId: identity.id)) }
        } label: {
            HStack(spacing: AppTheme.Space.xs) {
                Text(identity.primaryDisplayName)
                    .font(AppTheme.Typography.cardTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Image(systemName: "chevron.right")
                    .font(AppTheme.Typography.captionBold)
                    .foregroundStyle(.tertiary)
                    .fixedSize()
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("查看 \(identity.primaryDisplayName) 的玩家详情")
    }

    private func syncHealthLine(identity: PlayerIdentity?) -> some View {
        let owner = store.ratingScope
        let hasFailure = store.lastSyncFailure.map { $0.identityId == identity?.id } ?? false
        return SyncHealthLine(
            identity: identity,
            credentialLoadFailed: store.credentialStoreLoadFailed,
            isSyncing: store.isSyncingRecords,
            hasSyncFailure: hasFailure,
            onOpenIdentity: identity.map { profile in { path.append(IdentityDetailRoute(identityId: profile.id, opensSync: true)) } },
            onOpenAccounts: { path.append(ToolRoute.accountManagement) },
            onRetry: hasFailure && identity?.hasAnyChannel == true ? { Task { await syncManually(owner: owner) } } : nil,
            showsProgress: false
        )
    }

    private func emptyRecordsState(identity: PlayerIdentity) -> some View {
        AppEmptyState(icon: "tray", title: "暂无成绩数据",
                      description: identity.hasAnyChannel ? "同步数据源以获取最新成绩" : "绑定数据源后即可查看成绩") {
            if identity.hasAnyChannel {
                AppPrimaryButton(title: "立即同步", isLoading: store.isSyncingRecords) {
                    Task { [owner = store.ratingScope] in await syncManually(owner: owner) }
                }
            } else {
                AppPrimaryButton(title: "绑定账号") {
                    path.append(IdentityDetailRoute(identityId: identity.id, opensSync: true))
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

    // MARK: - Sync & Image Generation

    private func syncManually(owner: String) async {
        guard !editor.editing, store.ratingScope == owner, store.canSyncRating else { return }
        await syncRecords()
    }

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
              !showAddSheet, !showingProfiles, store.availableAppUpdate == nil, !forceRefresh || b50Preview != nil else { return }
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
        let progress = store.b50ExportProgress
        let missing = model.result.missingCoverCount
        let rendering = store.isRenderingB50
        PhotoPreviewScaffold(
            title: "Best 50 预览",
            image: model.result.image,
            accessibilityLabel: "Best50 成绩图，可双击或双指缩放预览",
            shareAccessibilityLabel: "分享 Best50 图片",
            fileNamePrefix: "\(Bundle.appDisplayName)_B50",
            onRegenerate: missing > 0 ? nil : onRegenerate,
            renderProgress: progress,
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

private extension View {
    @ViewBuilder
    func ratingScrollEdge() -> some View {
        if #available(iOS 26.0, *) {
            scrollEdgeEffectHidden(for: .bottom)
        } else {
            self
        }
    }
}

/// The summary reads the cached lists. Each destination owns one full-height tap target.
struct RatingScoreSummary: View {
    let summary: Best50Summary
    var onTotal: (() -> Void)?
    var onB35: (() -> Void)?
    var onB15: (() -> Void)?

    private var scored: Bool { !summary.b35.isEmpty || !summary.b15.isEmpty }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) {
                total.fixedSize()
                Spacer(minLength: AppTheme.Space.m)
                groups.fixedSize()
            }
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                total
                groups.frame(maxWidth: .infinity, alignment: .trailing)
            }
        }
    }

    private var total: some View {
        let value = scored ? String(summary.totalRating) : "—"
        return cell(onTotal) {
            Text(value)
                .font(AppTheme.Typography.ratingHero)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.65)
        }
        .accessibilityLabel(scored ? "总 Rating \(value)" : "总 Rating 待同步")
        .accessibilityHint(onTotal == nil ? "" : "查看 B50 榜单")
    }

    private var groups: some View {
        HStack(spacing: AppTheme.Space.l) {
            group("B35", subtotal: summary.b35Rating, action: onB35)
            group("B15", subtotal: summary.b15Rating, action: onB15)
        }
        .appDenseDynamicType()
    }

    private func group(_ title: String, subtotal: Int, action: (() -> Void)?) -> some View {
        let value = scored ? String(subtotal) : "—"
        return cell(action) {
            RatingColumn(title: title, value: value)
        }
        .accessibilityLabel(scored ? "\(title)，\(value) 分" : "\(title)，待同步")
        .accessibilityHint(action == nil ? "" : "查看 \(title) 成绩")
    }

    @ViewBuilder
    private func cell<Content: View>(_ action: (() -> Void)?, @ViewBuilder content: () -> Content) -> some View {
        let label = content().frame(minHeight: AppTheme.rowMinHeight - AppTheme.Space.xs).contentShape(Rectangle())
        if let action {
            Button(action: action) { label }.buttonStyle(.plain)
        } else {
            label.accessibilityElement(children: .combine)
        }
    }
}

struct RatingProfileSheet: View {
    let current: PlayerIdentity
    let players: [PlayerIdentity]
    let canSwitch: Bool
    let onClose: () -> Void
    let onManage: () -> Void
    let onSwitch: (PlayerIdentity) -> Void
    @State private var listHeight: CGFloat?

    var body: some View {
        let estimate = CGFloat(players.count) * (AppTheme.rowMinHeight + 2 * AppTheme.itemSpacing)
            + 2 * AppTheme.cardPadding
        let height = (listHeight ?? estimate) + 2 * AppTheme.Space.m + AppTheme.rowMinHeight + AppTheme.Space.l
        AppBottomSheet(title: "切换档案", detents: [.height(height), .large], onClose: onClose) {
            Button(RatingShortcut.profile.title, action: onManage)
        } content: {
            AppCard {
                AppInsetGroup {
                    VStack(spacing: 0) {
                        ForEach(Array(players.enumerated()), id: \.element.id) { index, player in
                            if index > 0 { AppInsetDivider() }
                            profileRow(player)
                        }
                    }
                }
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { listHeight = $0 }
        }
    }

    private func profileRow(_ player: PlayerIdentity) -> some View {
        let active = current.id == player.id
        return Button {
            if active { onClose() }
            else if canSwitch { onSwitch(player) }
        } label: {
            AppInsetRow(title: player.primaryDisplayName) {
                PlayerAvatarView(identity: player)
            } trailing: {
                if active {
                    Image(systemName: "checkmark")
                        .font(AppTheme.Typography.rowTitle)
                        .foregroundStyle(AppTheme.accentText)
                        .accessibilityHidden(true)
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(!active && !canSwitch)
        .accessibilityLabel(player.primaryDisplayName)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}
