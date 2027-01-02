import SwiftUI

struct PracticeView: View {
    let scope: String
    @Environment(DataStore.self) private var store
    @State private var cursor: PracticeQuery?
    @State private var snapshot: (key: Request, page: PracticePage, hasScores: Bool)?
    @State private var toast = ToastState()

    init(scope: String, initial: PracticeQuery? = nil) {
        self.scope = scope
        _cursor = State(initialValue: initial?.isAutomatic == true ? initial : nil)
    }

    // Queue changes update the visible buttons only. Read the queue with ratingInput once per projection.
    private struct Request: Hashable {
        let scope: String
        let revision: Int
        let catalogRevision: Int
        let ready: Bool
        let query: PracticeQuery
        let excluded: Set<String>
    }

    private var request: Request {
        let saved = store.ratingBoard.practice
        let query = saved?.isAutomatic == true ? saved : cursor
        return Request(scope: store.ratingScope, revision: store.ratingRevision, catalogRevision: store.catalogRevision,
                       ready: store.ratingAvailable && store.ratingCatalogReady && !store.isRestoringCachedRecords,
                       query: query ?? .automatic(), excluded: store.recommendExcludedKeys)
    }

    var body: some View {
        let key = request
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                if scope != key.scope || !store.ratingAvailable {
                    AppNoticeText("请返回 Rating 页重新找谱")
                } else if !key.ready {
                    if store.isLoadingLocalData || store.isRestoringCachedRecords || store.isSyncingSongs {
                        AppLoadingState(message: "正在读取曲库与成绩…")
                    } else {
                        AppNoticeText("当前区服曲库未就绪，请先更新曲库")
                    }
                } else if let snapshot, snapshot.key.scope == scope, snapshot.key.revision == key.revision,
                          snapshot.key.catalogRevision == key.catalogRevision {
                    content(snapshot.page, hasScores: snapshot.hasScores, key: snapshot.key)
                        .disabled(snapshot.key != key)
                        .accessibilityHidden(snapshot.key != key)
                } else {
                    AppLoadingState(message: "正在挑选谱面…")
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle(RatingShortcut.practice.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                let next = snapshot?.key == key ? snapshot?.page.nextList : nil
                Button("换一批", systemImage: "arrow.triangle.2.circlepath") {
                    if let next { remember(next, key: key) }
                }
                .disabled(next == nil)
            }
        }
        .statusToast(toast)
        .task(id: key) {
            guard key.scope == scope, key.ready, snapshot?.key != key else { return }
            let input = store.ratingInput
            let page = await Task.detached(priority: .userInitiated) {
                PracticePicker.page(query: key.query, input: input)
            }.value
            guard !Task.isCancelled, request == key else { return }
            snapshot = (key, page, input.hasScores)
        }
    }

    private func remember(_ value: PracticeQuery, key: Request) {
        guard key.scope == scope, key.ready, request == key else { return }
        store.updateRatingBoard { $0.setPractice(value) }
        cursor = nil
    }

    @ViewBuilder
    private func content(_ page: PracticePage, hasScores: Bool, key: Request) -> some View {
        if page.groups.isEmpty {
            AppNoticeText(page.preview.hint.isEmpty ? "暂无匹配谱面" : page.preview.hint)
        }
        ForEach(page.groups) { group in
            // Full-bleed rows: the queued highlight reaches the card edge, so it needs no corner of its own.
            AppCard(padding: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    AppSectionHeader(title: group.title) {
                        Text("\(group.rows.count) 首").font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                    }
                    .padding(AppTheme.cardPadding)
                    LazyVStack(spacing: 0) {
                        ForEach(group.rows, id: \.ref) { item in
                            VStack(spacing: 0) {
                                if item.ref != group.rows.first?.ref { AppInsetDivider() }
                                row(item, hasScores: hasScores, key: key)
                            }
                        }
                    }
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous))
        }
    }

    private func row(_ item: PracticeChart, hasScores: Bool, key: Request) -> some View {
        let queued = store.isQueued(item.ref)
        let score = hasScores ? (item.achievement == nil ? item.scoreText : "当前 \(item.scoreText)") : "暂无成绩"
        let colour = PracticeQuery.difficultyNames[safe: item.index] ?? "谱面"
        let level = item.difficulty.ratingLevel(item.badge)
        let label = [item.song.title, item.song.type, "\(colour) \(level)", score, item.style?.title, item.gainText]
            .compactMap { $0 }.joined(separator: "，")
        let chart = NavigationLink(value: SongDetailRoute(song: item.song, initialDifficulty: item.difficulty)) {
            ChartListRow(song: item.song, index: item.index, detail: hasScores ? item.scoreText : score,
                         singleLineTitle: true, chartStyle: item.style)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .multilineTextAlignment(.leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityHint("查看曲目详情")
        let actions = VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
            if let tier = item.gainTier {
                HStack(alignment: .firstTextBaseline, spacing: AppTheme.Space.xs) {
                    Text("到 \(tier.label) 可加")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                    Text("\(tier.gain) 分")
                        .font(AppTheme.Typography.captionMetaBold)
                        .foregroundStyle(.primary)
                        .fixedSize()
                }
                .accessibilityHidden(true)
            }
            QueueChartButton(chart: item.ref, isQueued: queued) { value in
                guard key.scope == scope, key.ready, request == key, store.isQueued(item.ref) == queued else { return }
                if !store.setQueued(value, chart: item.ref, scope: key.scope, intent: item.queueIntent) {
                    toast.show("未能更新待打", isError: true)
                }
            }
        }
        return ChartActionRow { _ in chart } actions: { _ in actions }
        .padding(.horizontal, AppTheme.compactCardPadding)
        .padding(.vertical, AppTheme.itemSpacing)
        .appInsetRowHighlight(queued)
        .appDenseDynamicType()
    }

}
