import SwiftUI

struct RatingDistancesView: View {
    let scope: String
    let dx: Bool

    @Environment(DataStore.self) private var store
    @State private var selection: RatingDistances.Target
    @State private var includeLower: Set<RatingDistances.Target> = []
    @State private var toast = ToastState()
    @State private var snapshot: (key: Request, pages: [RatingDistances.Target: RatingDistances.Page])?

    init(scope: String, target: RatingDistances.Target) {
        self.scope = scope
        dx = target.stars != nil
        _selection = State(initialValue: target)
    }

    // Selecting a tab or a pending chart must not replace the list.
    private struct Request: Hashable, Sendable {
        let scope: String
        let revision: Int
        let catalog: Int
        let excluded: Set<String>
    }

    private var request: Request? {
        guard store.ratingScope == scope,
              (!dx || store.dxFeaturesEnabled), store.ratingCanSetGoals, !store.isRestoringCachedRecords else { return nil }
        return Request(scope: scope, revision: store.ratingRevision, catalog: store.catalogRevision,
                       excluded: store.recommendExcludedKeys)
    }

    var body: some View {
        let key = request
        Group {
            if let key {
                AppSegmentedPager(
                    pages: RatingDistances.Target.options(dx: dx), selection: $selection,
                    accessibilityTitle: dx ? "DX 星级" : "目标评级",
                    horizontalPadding: AppTheme.pagePadding, fillsHeight: true, title: \.tabTitle
                ) { target in
                    if let cached = snapshot, cached.key.scope == key.scope, let page = cached.pages[target] {
                        candidates(page, target: target, key: cached.key)
                            .disabled(cached.key != key)
                    } else {
                        AppLoadingState(message: "正在读取成绩…")
                    }
                }
                .padding(.top, AppTheme.Space.m)
            } else {
                unavailable.padding(AppTheme.pagePadding)
            }
        }
        .appPageBackground()
        .navigationTitle((dx ? RatingShortcut.stars : .near).title)
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .task(id: key) {
            guard let key else { snapshot = nil; return }
            guard snapshot?.key != key else { return }
            let input = store.ratingInput
            let isDX = dx
            let pages = await Task.detached(priority: .userInitiated) {
                RatingDistances.project(input: input, dx: isDX)
            }.value
            guard !Task.isCancelled, request == key else { return }
            snapshot = (key, pages)
        }
    }

    private func candidates(_ page: RatingDistances.Page, target: RatingDistances.Target, key: Request) -> some View {
        let expanded = includeLower.contains(target)
        let rows = page.rows(includeLower: expanded)
        return ScrollView {
            LazyVStack(spacing: AppTheme.cardSpacing) {
                if rows.isEmpty && page.lowerCount == 0 {
                    AppNoticeText(page.emptyHint)
                } else if !rows.isEmpty {
                    AppCard(padding: 0) {
                        LazyVStack(spacing: 0) {
                            ForEach(rows) { row in
                                if row.id != rows.first?.id { AppInsetDivider() }
                                chartRow(row, key: key)
                            }
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous))
                }
                if page.lowerCount > 0 {
                    Button {
                        if expanded { includeLower.remove(target) } else { includeLower.insert(target) }
                    } label: {
                        Label(expanded ? "收起绿谱和黄谱" : "显示绿谱和黄谱（\(page.lowerCount)）",
                              systemImage: expanded ? "chevron.up" : "chevron.down")
                            .font(AppTheme.Typography.cellTitle)
                            .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                            .contentShape(Rectangle())
                    }
                }
            }
            .padding(.bottom, AppTheme.Space.m)
        }
    }

    private func chartRow(_ row: RatingDistances.Entry, key: Request) -> some View {
        let queued = store.isQueued(row.ref)
        return ChartActionRow { _ in
            NavigationLink(value: SongDetailRoute(song: row.song, initialDifficulty: row.difficulty)) {
                ChartListRow(song: row.song, title: row.ref.title, difficulty: row.difficulty, badge: row.badge) {
                    Text(row.currentText).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(row.accessibilityLabel)
            }
            .buttonStyle(.plain)
            .accessibilityHint("查看这张谱面的详情")
        } actions: { _ in
            VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
                Text("差 \(row.distance)")
                    .font(AppTheme.Typography.cellMetric)
                    .foregroundStyle(AppTheme.accentText)
                    .fixedSize()
                    .accessibilityHidden(true)
                QueueChartButton(chart: row.ref, isQueued: queued) { requested in
                    guard request == key, store.isQueued(row.ref) == queued else { return }
                    guard store.setQueued(requested, chart: row.ref, scope: key.scope, intent: row.target.intent) else {
                        toast.show("未能更新待打", isError: true)
                        return
                    }
                    toast.show(requested ? "已加入待打" : "已移出待打")
                }
            }
        }
        .padding(.horizontal, AppTheme.compactCardPadding)
        .padding(.vertical, AppTheme.itemSpacing)
        .appInsetRowHighlight(queued)
        .appDenseDynamicType()
    }

    @ViewBuilder private var unavailable: some View {
        if store.ratingScope != scope {
            AppNoticeText("档案或区服已切换，请返回 Rating 页重新查看")
        } else if store.isLoadingLocalData || store.isRestoringCachedRecords || (!store.ratingCatalogReady && store.isSyncingSongs) {
            AppLoadingState(message: "正在读取曲库与成绩…")
        } else if !store.ratingCatalogReady {
            AppNoticeText("当前区服曲库未就绪，请先更新曲库")
        } else if !store.ratingAvailable {
            AppNoticeText("暂时无法读取本机记录，请返回 Rating 页重试")
        } else {
            AppNoticeText("请先添加成绩档案")
        }
    }
}
