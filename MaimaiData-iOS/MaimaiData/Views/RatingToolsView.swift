import SwiftUI

private struct B50PreviewItem: Identifiable {
    let id = UUID()
    let image: UIImage
}

struct RatingToolsView: View {
    @Environment(DataStore.self) private var store

    @State private var path = NavigationPath()
    @State private var scoreRecommendSession = ScoreRecommendSessionState()
    @State private var toast = ToastState()
    @State private var syncAlertTitle = "同步失败"
    @State private var syncErrorMessage: String?
    @State private var showAddSheet = false
    @State private var isRenderingB50 = false
    @State private var b50PreviewItem: B50PreviewItem?

    private enum ToolRoute: Hashable {
        case versionCheck
        case levelCheck
        case calculator
        case courseCheck
        case scoreRecommend
        case accountManagement
    }

    var body: some View {
        let summary = store.best50Summary

        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(spacing: AppTheme.cardSpacing) {
                    if let announcement = store.syncAnnouncement {
                        AppNoticeBanner(announcement: announcement) { store.dismissAnnouncement(announcement) }
                    }
                    if let identity = store.activeIdentity {
                        ratingSummaryCard(identity: identity, summary: summary)
                    } else {
                        addProfileCard
                    }
                    toolsCard
                    if store.activeIdentity != nil {
                        if summary.b35.isEmpty && summary.b15.isEmpty {
                            ContentUnavailableView(
                                "暂无成绩数据",
                                systemImage: "tray",
                                description: Text("下拉刷新获取最新成绩")
                            )
                        } else {
                            bestSection(title: "旧版本 B35", records: summary.b35)
                            bestSection(title: "现行版本 B15", records: summary.b15)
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
            .appPageBackground()
            .navigationTitle("Rating 与查分")
            .navigationBarTitleDisplayMode(.inline)
            .statusToast(toast)
            .errorAlert(syncAlertTitle, message: $syncErrorMessage)
            .sheet(isPresented: $showAddSheet) {
                AddIdentitySheet { summaryText in
                    toast.show(summaryText, duration: 2.0)
                }
            }
            .fullScreenCover(item: $b50PreviewItem) { item in
                PhotoPreviewScaffold(
                    title: "Best 50 预览",
                    image: item.image,
                    accessibilityLabel: "Best50 成绩图，可双击或双指缩放预览",
                    shareAccessibilityLabel: "分享 Best50 图片"
                ) {
                    EmptyView()
                }
            }
            .task(id: "\(store.isLoadingLocalData)_\(store.isRestoringCachedRecords)_\(store.activeIdentityId ?? "")") {
                if !store.isLoadingLocalData &&
                    !store.isRestoringCachedRecords &&
                    store.records.isEmpty &&
                    store.activeIdentity?.hasAnyChannel == true {
                    await syncRecords(showToastOnSuccess: false)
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

    private func ratingSummaryCard(identity: PlayerIdentity, summary: Best50Summary) -> some View {
        let hasRecords = !summary.b35.isEmpty || !summary.b15.isEmpty

        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                HStack(spacing: AppTheme.Space.s) {
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        if store.identities.count == 1 {
                            NavigationLink(value: IdentityDetailRoute(identityId: identity.id)) {
                                playerNameHeaderView
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("查看 \(store.displayPlayerName) 档案详情")
                        } else {
                            NavigationLink(value: ToolRoute.accountManagement) {
                                playerNameHeaderView
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("切换或管理成绩档案")
                        }
                        Text(identity.lastSyncText() ?? "尚未同步")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: AppTheme.Space.xs)
                    if identity.hasAnyChannel {
                        AppInlineButton(
                            title: "同步成绩",
                            isLoading: store.isSyncingRecords,
                            isDisabled: store.isLoadingLocalData
                        ) {
                            Task { await syncRecords() }
                        }
                    } else {
                        AppInlineButton(title: "绑定账号") {
                            path.append(IdentityDetailRoute(identityId: identity.id))
                        }
                    }
                }
                HStack(alignment: .center, spacing: AppTheme.Space.m) {
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        if store.serverRegion != .cn {
                            AppCapsuleLabel(
                                text: "按\(store.serverRegion.shortName)规则换算",
                                tint: AppTheme.warning,
                                style: .compact
                            )
                        }
                        Text(hasRecords ? "\(summary.totalRating)" : "—")
                            .font(AppTheme.Typography.ratingDisplay)
                            .foregroundStyle(hasRecords ? AppTheme.accentText : Color(.tertiaryLabel))
                    }
                    Spacer(minLength: 0)
                    Grid(alignment: .trailing, horizontalSpacing: AppTheme.Space.m, verticalSpacing: AppTheme.Space.xs) {
                        summaryRow(title: "B35", value: hasRecords ? "\(summary.b35Rating)" : "—")
                        summaryRow(title: "B15", value: hasRecords ? "\(summary.b15Rating)" : "—")
                    }
                }
            }
        }
    }

    private var playerNameHeaderView: some View {
        HStack(spacing: AppTheme.Space.xs) {
            Text(store.displayPlayerName)
                .font(AppTheme.Typography.cardTitle)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .transaction { $0.animation = nil }
            Image(systemName: "chevron.right")
                .font(AppTheme.Typography.captionBold)
                .foregroundStyle(.tertiary)
        }
        .contentShape(Rectangle())
    }

    private func summaryRow(title: String, value: String) -> some View {
        GridRow(alignment: .firstTextBaseline) {
            Text(title)
                .font(AppTheme.Typography.captionMono)
                .foregroundStyle(.secondary)
                .gridColumnAlignment(.leading)
            Text(value)
                .font(AppTheme.Typography.rowMetric)
                .foregroundStyle(.primary)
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

    private var toolsCard: some View {
        AppCard(padding: AppTheme.Space.m) {
            Grid(horizontalSpacing: AppTheme.Space.s, verticalSpacing: AppTheme.Space.s) {
                GridRow {
                    Button {
                        Task { await generateBest50Image() }
                    } label: {
                        RatingToolTile(title: "生成 B50", assetIcon: "tool_icon_b50", tint: AppTheme.accent, isLoading: isRenderingB50)
                    }
                    .disabled(isRenderingB50)

                    NavigationLink(value: ToolRoute.calculator) {
                        RatingToolTile(title: "Ra 计算器", assetIcon: "tool_icon_calculator", tint: AppTheme.Palette.ratingBlue)
                    }

                    NavigationLink(value: ToolRoute.scoreRecommend) {
                        RatingToolTile(title: "推分规划", assetIcon: "tool_icon_plan", tint: AppTheme.Palette.noteSlide)
                    }
                }

                GridRow {
                    NavigationLink(value: ToolRoute.versionCheck) {
                        RatingToolTile(title: "牌子进度", assetIcon: "tool_icon_plate", tint: AppTheme.Palette.ratingPurple)
                    }

                    NavigationLink(value: ToolRoute.levelCheck) {
                        RatingToolTile(title: "等级进度", assetIcon: "tool_icon_level", tint: AppTheme.Palette.ratingOrange)
                    }

                    NavigationLink(value: ToolRoute.courseCheck) {
                        RatingToolTile(title: "段位认定", assetIcon: "tool_icon_course", tint: AppTheme.Palette.noteBreak)
                    }
                }
            }
            .buttonStyle(.plain)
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

    private func syncRecords(showToastOnSuccess: Bool = true) async {
        do {
            let outcome = try await store.syncActiveIdentityDefault()
            if let warning = outcome.warningMessage {
                syncAlertTitle = "部分同步成功"
                syncErrorMessage = warning
            } else if showToastOnSuccess {
                toast.show("成绩已同步", duration: 1.8)
            }
        } catch is CancellationError {
            return
        } catch let error as URLError where error.code == .cancelled {
            return
        } catch MaimaiAPIError.syncInProgress {
            return
        } catch MaimaiAPIError.backendError(_, let code, _, _) where code == "SYNC_IN_PROGRESS" {
            return
        } catch let error as MaimaiAPIError {
            syncAlertTitle = "同步失败"
            syncErrorMessage = error.recoveryMessage
        } catch {
            syncAlertTitle = "同步失败"
            syncErrorMessage = error.localizedDescription
        }
    }

    private func generateBest50Image() async {
        isRenderingB50 = true
        defer { isRenderingB50 = false }
        // Freeze every render input before the first await so a profile or
        // region switch mid-render cannot mix another archive into the image.
        let frozenSummary = store.best50Summary
        let frozenPlayerName = store.activeB50PlayerName
        let frozenSongsById = store.songsById
        let frozenRegion = store.serverRegion
        let frozenDecoration = store.activeIdentity?.resolvedDecoration ?? PlayerDecoration()
        let frozenIdentityId = store.activeIdentityId
        if let image = await Best50Renderer.render(
            playerName: frozenPlayerName,
            songsById: frozenSongsById,
            b35: frozenSummary.b35,
            b15: frozenSummary.b15,
            region: frozenRegion,
            decoration: frozenDecoration
        ) {
            // The render may have fetched trophy metadata into the persistent
            // cache; backfill it onto the frozen archive's binding (only when
            // its trophy id is unchanged) so later renders/settings reuse it.
            if let frozenIdentityId,
               let trophyId = frozenDecoration.positiveTrophyId,
               let metadata = TrophyMetadataCache.shared.metadata(for: trophyId) {
                store.backfillTrophyMetadata(identityId: frozenIdentityId,
                                             trophyId: trophyId,
                                             name: metadata.name,
                                             color: metadata.color)
            }
            b50PreviewItem = B50PreviewItem(image: image)
        } else {
            syncAlertTitle = "提示"
            syncErrorMessage = "无法生成 Best50 图片，请先拉取成绩"
        }
    }
}

private struct RatingToolTile: View {
    @Environment(\.colorScheme) private var colorScheme
    let title: String
    let assetIcon: String
    let tint: Color
    var isLoading = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous)
        VStack(spacing: 7) {
            if isLoading {
                ProgressView()
                    .frame(width: 38, height: 38)
            } else {
                AppIconTile(assetIcon: assetIcon, tint: tint, size: 38)
            }
            Text(title)
                .font(AppTheme.Typography.captionBold)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, AppTheme.Space.m)
        .padding(.horizontal, AppTheme.Space.xs)
        .background(
            colorScheme == .dark
                ? AppTheme.Palette.insetDark
                : AppTheme.Palette.hairline.opacity(0.04),
            in: shape
        )
        .contentShape(shape)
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
