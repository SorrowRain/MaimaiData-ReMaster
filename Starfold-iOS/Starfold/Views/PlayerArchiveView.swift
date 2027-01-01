import SwiftUI

struct PlayerArchiveRoute: Hashable {
    let identityId: String
}

/// Keep the profile being viewed independent from the active player on the rating tab.
struct ArchivePage<Content: View>: View {
    let identityId: String
    let title: String
    @ViewBuilder let content: (PlayerIdentity) -> Content
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let player = store.identities.first(where: { $0.id == identityId }) {
                content(player)
                    .id(player)
                    .id(store.credentialStoreLoadFailed)
                    .id(store.archiveRevisions[identityId])
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .environment(\.catalogRegion, .cn)
        .appPageBackground()
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct ArchiveRead<Value: Sendable, Content: View>: View {
    let load: () async throws -> Value
    @ViewBuilder let content: (Value) -> Content
    @State private var value: Value?
    @State private var failed = false
    @State private var retry = 0

    var body: some View {
        Group {
            if let value {
                content(value)
            } else if failed {
                AppEmptyState(icon: "exclamationmark.circle", title: "暂时无法读取档案",
                              description: "本地成绩已保留") {
                    AppInlineButton(title: "重试") { retry += 1 }
                }
            } else {
                AppLoadingState(message: "正在读取档案")
            }
        }
        .task(id: retry) {
            guard value == nil else { return }
            failed = false
            do {
                let result = try await load()
                if !Task.isCancelled { value = result }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}

struct PlayerArchiveView: View {
    let identityId: String
    @Environment(DataStore.self) private var store
    @State private var selectedSeq: Int64?
    @State private var showFullSync = false
    @State private var toast = ToastState()

    var body: some View {
        ArchivePage(identityId: identityId, title: "玩家档案") { player in
            ArchiveRead(load: { try await store.playerArchive(for: identityId) }) { archive in
                ScrollView {
                    VStack(spacing: AppTheme.cardSpacing) {
                        header(player, archive)
                        if let latest = archive.batches.last {
                            let batch = archive.batches.first(where: { $0.seq == selectedSeq }) ?? latest
                            ArchiveRatingCard(batches: archive.batches, selectedSeq: batch.seq) { seq in
                                selectedSeq = seq == latest.seq ? nil : seq
                            }
                            if batch.isLegacy {
                                ArchiveNote("旧版记录仅保留 Rating 摘要")
                            } else {
                                ArchiveRead(load: {
                                    // Coalesce intermediate points while the user drags across the graph.
                                    try await Task.sleep(for: .milliseconds(65))
                                    return try await store.archiveReview(for: identityId, seq: batch.seq,
                                                                         earlier: archive.earlierBatches(than: batch.seq))
                                }) { review in
                                    recap(archive, batch, review)
                                }
                                .id(batch.seq)
                            }
                        } else if archive.currentCharts == 0 {
                            AppEmptyState(icon: "chart.bar", title: "还没有成绩",
                                          description: "同步成绩后，这里会显示你的游玩记录。") { EmptyView() }
                        } else {
                            ArchiveNote("下次同步后即可查看成绩变化")
                        }
                    }
                    .padding(.horizontal, AppTheme.pagePadding)
                    .padding(.vertical, AppTheme.Space.m)
                }
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink("管理", value: IdentityDetailRoute(identityId: identityId))
            }
        }
        .sheet(isPresented: $showFullSync) {
            if let player = store.identities.first(where: { $0.id == identityId }) {
                FullSyncSheet(identity: player) { toast.show($0, duration: 2.2) }
            }
        }
        .statusToast(toast)
    }

    private func header(_ player: PlayerIdentity, _ archive: PlayerArchiveSnapshot) -> some View {
        AppCard {
            VStack(spacing: AppTheme.Space.m) {
                HStack(spacing: AppTheme.Space.m) {
                    NavigationLink {
                        ArchiveProfileView(identityId: identityId)
                    } label: {
                        ArchiveNameplate(player: player, archive: archive, showsChevron: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("查看玩家资料")
                    if player.syncPlan == .cnDirectQuick {
                        AppInlineButton(
                            title: "完整同步",
                            isLoading: store.isSyncing(identityId: identityId, operation: .fullSync),
                            isDisabled: store.isSyncingRecords || store.isLoadingLocalData || !store.isCNDirectAvailable
                        ) { showFullSync = true }
                    }
                }
                if archive.batches.count <= 1 && archive.currentCharts > 0 {
                    AppMetricStrip(metrics: archive.metrics)
                }
            }
        }
    }

    @ViewBuilder private func recap(_ archive: PlayerArchiveSnapshot, _ batch: ArchiveBatch, _ review: ArchiveReview) -> some View {
        if let comparison = review.comparison {
            if comparison.changes.isEmpty {
                AppCard {
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        Text("本次成绩没有变化").font(AppTheme.Typography.cardTitle)
                        if let earlier = review.earlierChange {
                            Button("查看上次有变化的记录") { selectedSeq = earlier }
                                .font(AppTheme.Typography.rowTitle).foregroundStyle(AppTheme.accentText)
                        }
                    }
                }
            } else {
                AppSectionCard(title: "本次变化", trailing: {
                    NavigationLink {
                        ArchiveChangesView(identityId: identityId, seq: batch.seq, time: batch.observedAtMs)
                    } label: {
                        ArchiveMoreLabel(title: "全部 \(comparison.changes.count) 张")
                    }
                }) {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            ForEach(comparison.changes.prefix(2).indices, id: \.self) { index in
                                if index > 0 { AppInsetDivider() }
                                ArchiveRowLink(identityId: identityId, through: batch.seq,
                                               value: .change(comparison.changes[index]))
                            }
                        }
                    }
                }
            }
        } else if archive.batches.count > 1 {
            ArchiveNote("这是本机首次收录的成绩")
        }
        if let date = review.playsAtMs {
            let subtitle = ArchiveDisplay.time(date) + " 完整同步"
            if let first = review.preview.first {
                AppSectionCard(title: "常玩谱面", subtitle: subtitle, trailing: {
                    NavigationLink {
                        ArchivePlaysView(identityId: identityId, seq: batch.seq, time: batch.observedAtMs)
                    } label: {
                        ArchiveMoreLabel(title: "查看全部")
                    }
                }) {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            ForEach(review.preview.indices, id: \.self) { index in
                                if index > 0 { AppInsetDivider() }
                                ArchiveRowLink(identityId: identityId, through: batch.seq,
                                    value: .plays(rank: index + 1, entry: review.preview[index], peak: first.playCount))
                            }
                        }
                    }
                }
            } else {
                AppCard {
                    AppInsetGroup {
                        NavigationLink {
                            ArchivePlaysView(identityId: identityId, seq: batch.seq, time: batch.observedAtMs)
                        } label: {
                            AppInsetRow(icon: "chart.bar.fill", title: "常玩谱面", subtitle: subtitle)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }
}

struct ArchiveRowLink: View {
    let identityId: String
    let through: Int64
    let value: ArchiveChartValue
    @Environment(DataStore.self) private var store

    var body: some View {
        switch value {
        case let .change(change): row(change.songId, change.levelIndex, change.title, type: change.type)
        case let .plays(_, entry, _): row(entry.songId, entry.levelIndex, entry.title, type: nil)
        }
    }

    private func row(_ songId: Int, _ levelIndex: Int, _ title: String, type: String?) -> some View {
        NavigationLink {
            ArchiveChartView(identityId: identityId, songId: songId, levelIndex: levelIndex, through: through, type: type)
        } label: {
            ArchiveChartRow(song: store.archiveSongs[songId], title: title, index: levelIndex, value: value)
        }
        .buttonStyle(.plain)
        .accessibilityHint("查看单谱记录")
    }
}
