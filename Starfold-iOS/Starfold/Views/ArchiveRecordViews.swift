import SwiftUI

private struct ArchiveList<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: AppTheme.cardSpacing) { content() }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
        }
    }
}

struct ArchiveProfileView: View {
    let identityId: String
    @Environment(DataStore.self) private var store

    var body: some View {
        ArchivePage(identityId: identityId, title: "玩家资料") { player in
            ArchiveRead(load: { try await store.playerArchive(for: identityId) }) { archive in
                ArchiveList {
                    AppCard {
                        VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                            ArchiveNameplate(player: player, archive: archive)
                            if let trophy = player.resolvedDecoration.trophyName {
                                AppCapsuleLabel(text: trophy, tint: AppTheme.accentText)
                            }
                            AppMetricStrip(metrics: archive.metrics)
                        }
                    }
                    if let profile = archive.profile {
                        let details = profile.details
                        let date = ArchiveDisplay.time(profile.observedAtMs) + " 同步"
                        if !details.isEmpty {
                            AppSectionCard(title: "机台资料", subtitle: date) {
                                AppInsetGroup {
                                    VStack(spacing: 0) {
                                        ForEach(details.indices, id: \.self) { index in
                                            if index > 0 { AppInsetDivider() }
                                            AppInsetRow(title: details[index].title) {
                                                Text(details[index].value).font(AppTheme.Typography.input)
                                                    .lineLimit(2).minimumScaleFactor(0.8)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            ArchiveNote("机台资料 · " + date)
                        }
                    }
                    let equipment = archive.equipment(for: player)
                    if !equipment.isEmpty { ArchiveEquipmentCard(items: equipment) }
                }
            }
        }
    }
}

struct ArchiveChangesView: View {
    let identityId: String
    let seq: Int64
    let time: Int64
    @Environment(DataStore.self) private var store

    var body: some View {
        ArchivePage(identityId: identityId, title: "同步变化") { player in
            ArchiveRead(load: { try await store.archiveReview(for: identityId, seq: seq, earlier: []) }) { review in
                ArchiveList {
                    if let comparison = review.comparison {
                        AppSectionHeader(title: player.primaryDisplayName,
                            subtitle: ArchiveDisplay.time(comparison.previousAtMs) + " → " + ArchiveDisplay.time(time)) { EmptyView() }
                        let changes = comparison.changes
                        ForEach(changes.indices, id: \.self) { index in
                            let change = changes[index]
                            if index == 0 || changes[index - 1].kind != change.kind {
                                Text(change.kind.heading).font(AppTheme.Typography.sectionHeader).foregroundStyle(.secondary)
                            }
                            AppCard {
                                AppInsetGroup {
                                    ArchiveRowLink(identityId: identityId, through: seq, value: .change(change))
                                }
                            }
                        }
                    } else {
                        ArchiveNote("本次没有可对比的成绩")
                    }
                }
            }
        }
    }
}

struct ArchivePlaysView: View {
    let identityId: String
    let seq: Int64
    let time: Int64
    @Environment(DataStore.self) private var store
    @State private var showIncrease = false

    var body: some View {
        ArchivePage(identityId: identityId, title: "常玩谱面") { _ in
            ArchiveRead(load: { try await store.archivePlays(for: identityId, through: seq) }) { table in
                if let table {
                    VStack(spacing: 0) {
                        if table.previousAtMs != nil {
                            AppSegmentedControl(options: ["累计次数", "区间新增"], selectedIndex: showIncrease ? 1 : 0) {
                                showIncrease = $0 == 1
                            }
                            .padding(.horizontal, AppTheme.pagePadding)
                            .padding(.top, AppTheme.Space.m)
                        }
                        rankings(table, increases: showIncrease && table.previousAtMs != nil)
                            .id(showIncrease)
                    }
                } else {
                    ArchiveNote("暂无完整同步的次数记录").padding(AppTheme.pagePadding)
                }
            }
        }
    }

    private func rankings(_ table: ArchivePlayTable, increases: Bool) -> some View {
        let entries = increases ? table.increases : table.entries
        let date = ArchiveDisplay.time(table.observedAtMs)
        let period = increases ? table.previousAtMs.map { ArchiveDisplay.time($0) + " → " + date } : nil
        return ArchiveList {
            AppSectionHeader(title: period == nil ? "累计次数" : "区间新增",
                             subtitle: (period ?? "次数截至 " + date) + "\n成绩截至 " + ArchiveDisplay.time(time)) { EmptyView() }
            if let first = entries.first {
                ForEach(entries.indices, id: \.self) { index in
                    AppCard {
                        AppInsetGroup {
                            ArchiveRowLink(identityId: identityId, through: seq,
                                value: .plays(rank: index + 1, entry: entries[index], peak: first.increase ?? first.playCount))
                        }
                    }
                }
                ArchiveNote(increases ? "仅比较两次完整同步都记录了次数的谱面，最多显示 50 张。"
                                      : "按累计次数排序，最多显示 50 张。")
            } else {
                ArchiveNote(increases ? "这段时间内没有新增次数" : "暂无已游玩的谱面")
            }
        }
    }
}

struct ArchiveChartView: View {
    let identityId: String
    let songId: Int
    let levelIndex: Int
    let through: Int64?
    let type: String?
    @Environment(DataStore.self) private var store

    var body: some View {
        ArchivePage(identityId: identityId, title: "单谱记录") { player in
            ArchiveRead(load: {
                try await store.archiveChart(for: identityId, songId: songId, levelIndex: levelIndex, through: through, type: type)
            }) { history in
                ArchiveList {
                    header(player, history)
                    if history.points.isEmpty {
                        ArchiveNote("本机还没有这张谱面的历史成绩")
                    } else {
                        ArchiveNote(through == nil ? "仅列出首次记录和成绩变化的同步时间。"
                                                   : "截至所选同步，仅列出首次记录和成绩变化的同步时间。")
                        ForEach(history.points, id: \.seq) { point in
                            AppCard {
                                AppInsetGroup {
                                    ArchiveRecordRow(point: point, first: point.seq == history.points.last?.seq)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func header(_ player: PlayerIdentity, _ history: ArchiveChartHistory) -> some View {
        let song = store.archiveSongs[songId]
        let level = ArchiveDisplay.level(song, index: levelIndex)
        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                HStack(spacing: AppTheme.Space.m) {
                    SongCoverBadgeView(song: song, size: .list, showCornerTypeBadge: true)
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        Text(song?.title ?? history.points.first?.title ?? "ID \(songId)")
                            .font(AppTheme.Typography.cardTitle)
                        HStack(spacing: AppTheme.Space.s) {
                            DifficultyLevelBadge(difficulty: level.difficulty, text: level.text)
                            Text(player.primaryDisplayName).font(AppTheme.Typography.caption)
                                .lineLimit(1).foregroundStyle(.secondary)
                        }
                    }
                }
                if let count = history.count {
                    AppInsetDivider()
                    AppInsetGroup {
                        AppInsetRow(title: "累计游玩", subtitle: ArchiveDisplay.time(count.observedAtMs) + " 完整同步") {
                            Text(String(count.playCount) + " 次").font(AppTheme.Typography.rowMetric)
                        }
                    }
                }
            }
        }
    }
}
