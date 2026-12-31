import SwiftUI

struct PlayerArchiveView: View {
    let identityId: String
    @State private var section = ArchiveSection.overview
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let player = store.identities.first(where: { $0.id == identityId }) {
                ArchiveReaderView(identity: player, section: $section)
                    .id(player)
                    .id(store.credentialStoreLoadFailed)
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .environment(\.catalogRegion, .cn)
        .appPageBackground()
        .navigationTitle("游玩档案")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct ArchiveReaderView: View {
    let identity: PlayerIdentity
    @Binding var section: ArchiveSection
    @Environment(DataStore.self) private var store
    @State private var snapshot: PlayerArchiveSnapshot?
    @State private var failed = false
    @State private var retry = 0

    var body: some View {
        Group {
            if let snapshot {
                ArchiveContent(identity: identity, archive: snapshot, songs: store.archiveSongs, section: $section)
            } else if failed {
                AppEmptyState(icon: "exclamationmark.circle", title: "暂时无法读取档案",
                              description: "本地成绩已保留") {
                    AppInlineButton(title: "重试") { retry += 1 }
                }
            } else {
                AppLoadingState(message: "正在读取档案")
            }
        }
        .task(id: [retry, store.archiveRevisions[identity.id] ?? 0]) {
            failed = false
            do {
                let result = try await store.playerArchive(for: identity.id)
                if !Task.isCancelled { snapshot = result }
            } catch {
                if !Task.isCancelled {
                    snapshot = nil
                    failed = true
                }
            }
        }
    }
}

struct ArchiveContent: View {
    let identity: PlayerIdentity
    let archive: PlayerArchiveSnapshot
    let songs: [Int: SongData]
    @Binding var section: ArchiveSection

    var body: some View {
        VStack(spacing: 0) {
            let sections = ArchiveSection.allCases
            AppSegmentedControl(options: sections.map(\.rawValue), selectedIndex: sections.firstIndex(of: section) ?? 0) {
                section = sections[$0]
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)

            ScrollView {
                LazyVStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
                    switch section {
                    case .overview: overview
                    case .plays: plays
                    case .changes: changes
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.bottom, AppTheme.Space.xl)
            }
            .id(section)
        }
    }

    private var metrics: [AppMetric] {
        var values = [
            AppMetric(title: "收录曲目", value: String(archive.currentSongs)),
            AppMetric(title: "收录谱面", value: String(archive.currentCharts))
        ]
        if let count = archive.profile?.playCount {
            values.append(AppMetric(title: "游玩次数", value: String(count)))
        }
        return values
    }

    @ViewBuilder private var overview: some View {
        AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                HStack(spacing: AppTheme.Space.m) {
                    PlayerAvatarView(identity: identity)
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        Text(identity.primaryDisplayName)
                            .font(AppTheme.Typography.cardTitle)
                            .lineLimit(1)
                        Text(identity.lastSyncText() ?? "尚未同步")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                AppMetricStrip(metrics: metrics)
            }
        }
        if archive.history.isEmpty && archive.currentCharts == 0 {
            empty("还没有成绩", "同步成绩后，这里会显示你的游玩记录。")
        } else {
            ArchiveRatingCard(history: archive.history)
        }
        if let profile = archive.profile {
            let details = profile.details
            if !details.isEmpty {
                AppSectionCard(title: "机台资料", trailing: {
                    Text(ArchiveDisplay.time(profile.observedAtMs) + " 同步")
                        .font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
                }) {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            ForEach(details.indices, id: \.self) { i in
                                if i > 0 { AppInsetDivider() }
                                AppInsetRow(title: details[i].title) {
                                    Text(details[i].value)
                                        .font(AppTheme.Typography.input)
                                        .lineLimit(2).minimumScaleFactor(0.8)
                                }
                            }
                        }
                    }
                }
            }
            if !profile.equipped.isEmpty {
                ArchiveEquipmentCard(items: profile.equipped)
            }
        }
    }

    @ViewBuilder private var plays: some View {
        if let table = archive.plays {
            if let top = table.entries.first {
                listHeader(date: table.observedAtMs, detail: "完整同步 · 按累计次数排序")
                ForEach(table.entries.indices, id: \.self) { index in
                    let entry = table.entries[index]
                    ArchiveChartRow(song: songs[entry.songId], title: entry.title, index: entry.levelIndex,
                                    value: .plays(rank: index + 1, count: entry.playCount, peak: top.playCount))
                }
            } else {
                empty("暂无游玩次数", "最近一次完整同步中没有已游玩的谱面。")
            }
        } else {
            empty("还没有谱面次数", "通过国服直连完成一次完整同步后，即可查看常玩谱面。")
        }
    }

    @ViewBuilder private var changes: some View {
        if let date = archive.comparedAtMs {
            if archive.changes.isEmpty {
                empty("暂无可展示的变化", "仅对比最近两次同步中都有的谱面。")
            } else {
                listHeader(date: date, detail: "与上次同步相比 · 按达成率变化排序")
                ForEach(archive.changes.indices, id: \.self) { index in
                    let change = archive.changes[index]
                    ArchiveChartRow(song: songs[change.songId], title: change.title,
                                    index: change.levelIndex, value: .change(change))
                }
            }
        } else {
            empty("还没有对比记录", "同步两次成绩后，即可查看已有谱面的达成率变化。")
        }
    }

    private func listHeader(date: Int64, detail: String) -> some View {
        AppSectionHeader(title: identity.primaryDisplayName,
                         subtitle: ArchiveDisplay.time(date) + "  " + detail) { EmptyView() }
    }

    private func empty(_ title: String, _ description: String) -> some View {
        AppEmptyState(icon: "chart.bar", title: title, description: description) { EmptyView() }
            .padding(.top, AppTheme.Space.xl)
    }
}
