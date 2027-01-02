import SwiftUI

/// The card and the full list share one projection. Editing the queue must not replace
/// the practice batch above the player's finger or start a fresh B50 calculation.
private struct QueueContent<Content: View>: View {
    let scope: String
    @ViewBuilder let content: ([PlayQueueEntry]) -> Content

    @Environment(DataStore.self) private var store
    @State private var snapshot: (key: Request, rows: [PlayQueueEntry])?

    private struct Request: Equatable {
        let scope: String
        let revision: Int
        let catalog: Int
        let ready: Bool
        let hasScores: Bool
        let quick: Bool
        let goals: [ChecklistGoal]
        let waiting: PlayQueue
        let dxEnabled: Bool
    }

    var body: some View {
        let board = store.ratingBoard
        let input = store.ratingInput
        let key = Request(scope: store.ratingScope, revision: store.ratingRevision, catalog: store.catalogRevision,
                          ready: input.catalogReady, hasScores: input.hasScores, quick: input.isQuickSync,
                          goals: board.checklists, waiting: board.waiting, dxEnabled: store.dxFeaturesEnabled)
        let syncRows: [PlayQueueEntry]? = {
            if snapshot?.key == key { return snapshot?.rows }
            if key.scope == scope, store.ratingAvailable, !key.waiting.isEmpty,
               key.waiting.charts.count + key.waiting.unresolved.count <= 20 {
                return PlayQueueProjection.rows(waiting: key.waiting, input: input, goals: key.goals, dxEnabled: key.dxEnabled)
            }
            return nil
        }()
        Group {
            if key.scope != scope || !store.ratingAvailable {
                AppNoticeText("请返回 Rating 页重新打开清单")
            } else if key.waiting.isEmpty {
                content([])
            } else if let syncRows {
                content(syncRows).disabled(store.isRestoringCachedRecords)
            } else if let snapshot, snapshot.key.scope == scope, snapshot.key.revision == key.revision,
                      snapshot.key.catalog == key.catalog, snapshot.key.hasScores == key.hasScores,
                      snapshot.key.quick == key.quick, snapshot.key.ready == key.ready,
                      snapshot.key.dxEnabled == key.dxEnabled {
                content(snapshot.rows).disabled(snapshot.key != key || store.isRestoringCachedRecords)
            } else {
                AppLoadingState(message: "正在读取待打谱面…")
            }
        }
        .task(id: key) {
            guard key.scope == scope, key != snapshot?.key, !key.waiting.isEmpty else { return }
            if let syncRows {
                snapshot = (key, syncRows)
                return
            }
            let rows = await Task.detached(priority: .userInitiated) {
                PlayQueueProjection.rows(waiting: key.waiting, input: input, goals: key.goals, dxEnabled: key.dxEnabled)
            }.value
            guard !Task.isCancelled, key.scope == store.ratingScope else { return }
            snapshot = (key, rows)
        }
    }
}

struct PlayQueueTile: View {
    let scope: String
    let open: (RatingWidgetAction) -> Void
    @Environment(\.ratingCardIsEditing) private var editing
    @State private var offset = 0
    @State private var toast = ToastState()

    var body: some View {
        QueueContent(scope: scope) { rows in
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                AppSectionHeader(title: RatingShortcut.plan.title, style: .widget) {
                    if rows.isEmpty {
                        AppInlineButton(title: "去找谱") { open(.practice(nil)) }
                    } else {
                        HStack(spacing: AppTheme.Space.s) {
                            if rows.count > 3 {
                                AppInlineButton(title: "换一批", icon: "arrow.triangle.2.circlepath") {
                                    offset = (offset + 3) % rows.count
                                }
                            }
                            AppInlineButton(title: "全部 \(rows.count) 张") { open(.tool(.plan)) }
                                .accessibilityLabel("查看全部 \(rows.count) 张待打谱面")
                        }
                    }
                }
                if rows.isEmpty {
                    AppNoticeText("在曲目详情或「\(RatingShortcut.practice.title)」中点「加入待打」", style: .secondary)
                } else {
                    let batch = (0..<min(rows.count, 3)).map { rows[(offset + $0) % rows.count] }
                    VStack(spacing: AppTheme.itemSpacing) {
                        ForEach(batch) { entry in
                            if entry.id != batch.first?.id { AppInsetDivider() }
                            QueueRow(entry: entry, scope: scope, toast: toast) {
                                if let ref = entry.chart, entry.song != nil { open(.song(ref)) }
                                else { open(.tool(.plan)) }
                            }
                        }
                    }
                }
            }
            .disabled(editing)
            .onChange(of: rows.first?.id) { _, _ in offset = 0 }
        }
        // The deck's plain AppInsetGroup trims the first and last row's vertical padding.
        .padding(.vertical, AppTheme.itemSpacing)
        .onChange(of: scope) { _, _ in offset = 0 }
        .statusToast(toast)
    }
}

struct PlayQueueView: View {
    let scope: String
    let onPractice: () -> Void
    @Environment(DataStore.self) private var store
    @State private var excluded = false
    @State private var toast = ToastState()

    var body: some View {
        ScrollView {
            QueueContent(scope: scope) { rows in
                if rows.isEmpty {
                    AppEmptyState(icon: "music.note.list", title: "还没有待打谱面",
                                  description: "在曲目详情或「\(RatingShortcut.practice.title)」中点「加入待打」") {
                        AppInlineButton(title: "去找谱", action: onPractice)
                    }
                } else {
                    AppCard(padding: 0) {
                        LazyVStack(spacing: 0) {
                            ForEach(rows) { entry in
                                if entry.id != rows.first?.id { AppInsetDivider() }
                                QueueRow(entry: entry, scope: scope, toast: toast)
                                    .padding(.horizontal, AppTheme.compactCardPadding)
                                    .padding(.vertical, AppTheme.itemSpacing)
                            }
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous))
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle(RatingShortcut.plan.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if scope == store.ratingScope && !store.recommendExcludedKeys.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("排除列表") { excluded = true }
                }
            }
        }
        .sheet(isPresented: $excluded) { RecommendExcludedSheet(toast: toast) }
        .onChange(of: store.ratingScope) { _, _ in excluded = false }
        .statusToast(toast)
    }
}

private struct QueueRow: View {
    let entry: PlayQueueEntry
    let scope: String
    let toast: ToastState
    var onOpen: (() -> Void)? = nil
    @Environment(DataStore.self) private var store
    @Environment(\.ratingCardIsEditing) private var editing

    var body: some View {
        HStack(spacing: AppTheme.Space.s) {
            if let onOpen {
                Button(action: onOpen) { QueueLabel(entry: entry, preferColumn: true) }
                    .buttonStyle(.plain)
                    .accessibilityHint(entry.song == nil ? "查看所有待打谱面" : "查看曲目详情")
            } else if let song = entry.song, let difficulty = entry.rowDifficulty {
                NavigationLink(value: SongDetailRoute(song: song, initialDifficulty: difficulty)) {
                    QueueLabel(entry: entry)
                }
                .buttonStyle(.plain)
                .accessibilityHint("查看曲目详情")
            } else {
                QueueLabel(entry: entry)
            }
            QueueCompletionButton(chartName: entry.spokenChart, onComplete: complete)
        }
        .appDenseDynamicType()
    }

    private func complete() {
        guard !editing, store.ratingScope == scope, store.ratingAvailable, !store.isRestoringCachedRecords else { return }
        if let chart = entry.chart {
            guard store.isQueued(chart) else { return }
            if !store.setQueued(false, chart: chart, scope: scope) {
                toast.show("未能移出待打", isError: true)
            }
        } else if let key = entry.unresolvedKey, store.ratingBoard.waiting.unresolved.contains(key) {
            store.removeUnresolvedPin(key, scope: scope)
            if store.ratingBoard.waiting.unresolved.contains(key) {
                toast.show("未能移出待打", isError: true)
            }
        }
    }
}

private extension PlayQueueEntry {
    var rowDifficulty: DifficultyType? {
        guard let song, let chart else { return nil }
        return .from(genre: song.basicInfo.genre, index: chart.index)
    }

    var spokenChart: String {
        guard let chart else { return "《\(title)》\(badge)" }
        guard let rowDifficulty else { return chart.queueName }
        return "\(chart.queueName) \(rowDifficulty.ratingLevel(badge))"
    }
}

private struct QueueLabel: View {
    let entry: PlayQueueEntry
    var preferColumn = false
    @Environment(\.dynamicTypeSize) private var typeSize
    @ScaledMetric(relativeTo: .caption) private var scoreWidth: CGFloat = AppTheme.rowMinHeight * 2 + AppTheme.Space.m

    var body: some View {
        let label = [entry.spokenChart, entry.currentText, entry.context].compactMap { $0 }.joined(separator: "，")
        Group {
            if preferColumn, typeSize < .xxLarge, entry.song != nil, let note = entry.note {
                // Reserve the badge and full percentage, independent of how long the song title is.
                let minimum = SongCoverBadgeView.Size.compact.dimension + AppTheme.Space.s + scoreWidth
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: AppTheme.Space.s) {
                        chart(context: nil)
                            .frame(minWidth: minimum, idealWidth: minimum, maxWidth: .infinity, alignment: .leading)
                        VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
                            Text(note.title).font(AppTheme.Typography.captionMeta).foregroundStyle(.primary)
                            if let detail = note.detail {
                                Text(detail).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
                            }
                        }
                        .fixedSize()
                    }
                    chart(context: entry.context)
                }
            } else {
                chart(context: entry.context)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
    }

    private func chart(context: String?) -> some View {
        ChartListRow(song: entry.song, title: entry.title, difficulty: entry.rowDifficulty, badge: entry.badge,
                     showCover: entry.song != nil, context: context) {
            if let score = entry.currentText {
                Text(score).font(AppTheme.Typography.captionMono).foregroundStyle(.primary)
            }
        }
    }
}

/// Finishing a manual queue item never marks a game achievement.
private struct QueueCompletionButton: View {
    let chartName: String
    let onComplete: () -> Void

    var body: some View {
        AppInlineButton(title: "完成", action: onComplete)
            .fixedSize()
            .accessibilityLabel("完成待打，\(chartName)")
            .accessibilityHint("从待打谱面移出，不修改成绩")
    }
}

/// Charts the player asked not to be recommended.
private struct RecommendExcludedSheet: View {
    @Environment(DataStore.self) private var store

    let toast: ToastState

    private struct ExcludedEntry: Identifiable {
        var id: String { "\(song.numericId)_\(difficultyIndex)" }
        let song: SongData
        let difficulty: DifficultyType
        let difficultyIndex: Int
        let ds: Double
    }

    private var excludedEntries: [ExcludedEntry] {
        store.recommendExcludedKeys.compactMap { key in
            let parts = key.split(separator: "_")
            guard parts.count == 2,
                  let songId = Int(parts[0]),
                  let difficultyIndex = Int(parts[1]),
                  let song = store.song(forId: String(songId)),
                  let chart = song.resolvedCharts.first(where: { $0.index == difficultyIndex })
            else { return nil }
            return ExcludedEntry(
                song: song,
                difficulty: chart.difficulty,
                difficultyIndex: difficultyIndex,
                ds: chart.ds
            )
        }
        .sorted { $0.song.title < $1.song.title }
    }

    var body: some View {
        let entries = excludedEntries
        AppBottomSheet(title: "排除列表", toast: toast) {
            Button("全部恢复") {
                store.clearRecommendExcluded()
                toast.show("已恢复全部推荐")
            }
            .disabled(store.recommendExcludedKeys.isEmpty)
        } content: {
            VStack(spacing: AppTheme.cardSpacing) {
                if entries.isEmpty {
                    Text("暂无排除曲目")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                        .padding(.top, AppTheme.Space.xl)
                } else {
                    AppSectionCard(
                        title: "已排除曲目",
                        subtitle: "共 \(entries.count) 首"
                    ) {
                        AppInsetGroup {
                            LazyVStack(spacing: 0) {
                                ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
                                    HStack(spacing: AppTheme.Space.s) {
                                        ChartListRow(song: entry.song, index: entry.difficultyIndex, detail: nil)

                                        AppInlineButton(title: "恢复") {
                                            store.setRecommendPlanStatus(
                                                .none,
                                                songId: entry.song.numericId,
                                                difficultyIndex: entry.difficultyIndex
                                            )
                                            toast.show("已恢复推荐")
                                        }
                                        .accessibilityLabel("恢复 \(entry.song.title) 的推荐")
                                    }
                                    .padding(.vertical, AppTheme.itemSpacing)
                                    .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                                    .accessibilityElement(children: .contain)

                                    if index < entries.count - 1 {
                                        AppInsetDivider()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
