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

/// The fixed player card and this tab use the same confirmed archive snapshot.
struct ArchiveProfileDetails: View {
    let player: PlayerIdentity
    let archive: PlayerArchiveSnapshot
    @Environment(DataStore.self) private var store

    var body: some View {
        let equipment = archive.equipment(for: player)
        let trophy = player.resolvedDecoration.trophyName
        VStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
            if let profile = archive.profile {
                let details = profile.details
                let date = ArchiveDisplay.time(profile.observedAtMs) + " 同步"
                if details.isEmpty {
                    AppNoticeText("机台资料  " + date, style: .secondary)
                } else {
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
                }
            } else if equipment.isEmpty && trophy == nil {
                AppEmptyState(icon: "person.text.rectangle", title: "暂无机台资料",
                              description: store.isCNDirectAvailable ? "通过国服直连完整同步后查看。" : "") { EmptyView() }
                    .frame(maxWidth: .infinity)
            }
            if !equipment.isEmpty || trophy != nil {
                ArchiveEquipmentCard(items: equipment, trophy: trophy)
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
        ArchivePage(identityId: identityId, title: RatingShortcut.changes.title) { player in
            ArchiveRead(load: { try await store.archiveReview(for: identityId, seq: seq) }) { review in
                ArchiveList {
                    if let comparison = review.comparison {
                        AppSectionHeader(title: player.primaryDisplayName,
                            subtitle: ArchiveDisplay.time(comparison.previousAtMs) + " → " + ArchiveDisplay.time(time)) { EmptyView() }
                        let changes = comparison.visibleChanges(includeDX: store.dxFeaturesEnabled)
                        if changes.isEmpty {
                            AppNoticeText("本次成绩没有变化", style: .secondary)
                        }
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
                        AppNoticeText("本次没有可对比的成绩", style: .secondary)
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
        ArchivePage(identityId: identityId, title: RatingShortcut.plays.title) { _ in
            ArchiveRead(load: { try await store.archivePlays(for: identityId, through: seq) }) { table in
                if let table {
                    let comparable = table.previousAtMs != nil
                    AppSegmentedPager(
                        pages: comparable ? [false, true] : [false], selection: $showIncrease,
                        accessibilityTitle: "常玩谱面榜单", horizontalPadding: AppTheme.pagePadding,
                        showsTabs: comparable, fillsHeight: true, title: { $0 ? "区间新增" : "累计次数" }
                    ) { increases in
                        ScrollView {
                            rankings(table, increases: increases)
                                .padding(.bottom, AppTheme.Space.m)
                        }
                    }
                    .padding(.top, AppTheme.Space.m)
                } else {
                    AppNoticeText("暂无完整同步的次数记录", style: .secondary).padding(AppTheme.pagePadding)
                }
            }
        }
    }

    private func rankings(_ table: ArchivePlayTable, increases: Bool) -> some View {
        let entries = increases ? table.increases : table.entries
        let date = ArchiveDisplay.time(table.observedAtMs)
        let period = increases ? table.previousAtMs.map { ArchiveDisplay.time($0) + " → " + date } : nil
        return LazyVStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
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
                AppNoticeText(increases ? "仅比较两次完整同步都记录了次数的谱面，最多显示 50 张。"
                                      : "按累计次数排序，最多显示 50 张。", style: .secondary)
            } else {
                AppNoticeText(increases ? "这段时间内没有新增次数" : "暂无已游玩的谱面", style: .secondary)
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
                        AppNoticeText("本机还没有这张谱面的历史成绩", style: .secondary)
                    } else {
                        AppNoticeText(through == nil ? "仅列出首次记录和成绩变化的同步时间。"
                                                   : "截至所选同步，仅列出首次记录和成绩变化的同步时间。", style: .secondary)
                        ForEach(history.points.indices, id: \.self) { index in
                            AppCard {
                                AppInsetGroup {
                                    ArchiveRecordRow(point: history.points[index], previous: history.points[safe: index + 1]?.value)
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
        let badgeText = level.difficulty.isStandard ? level.difficulty.ratingLevel(level.text) : level.text
        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                HStack(spacing: AppTheme.Space.m) {
                    SongCoverBadgeView(song: song, size: .list, showCornerTypeBadge: true)
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        Text(song?.title ?? history.points.first?.title ?? "ID \(songId)")
                            .font(AppTheme.Typography.cardTitle)
                        HStack(spacing: AppTheme.Space.s) {
                            DifficultyLevelBadge(difficulty: level.difficulty, text: badgeText)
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

struct ArchiveRecordRow: View {
    let point: ArchiveChartPoint
    let previous: ArchiveScoreValue?

    var body: some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.s) {
            HStack {
                Text(ArchiveDisplay.time(point.observedAtMs))
                Spacer()
                Text(ArchiveDisplay.mode(point.mode))
            }
            .font(AppTheme.Typography.captionMeta).foregroundStyle(.secondary)
            let score = Text(ArchiveDisplay.achievement(point.value.achievements)).font(AppTheme.Typography.sectionMetric)
            let line = ArchiveDisplay.scoreLine(point.value, previous: point.isRestored ? nil : previous)
            if line.isEmpty {
                score
            } else {
                let detail = Text(line).font(AppTheme.Typography.cellMetric)
                ViewThatFits(in: .horizontal) {
                    HStack { score.fixedSize(); Spacer(); detail.fixedSize() }
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) { score; detail }
                }
            }
            if point.isRestored || previous == nil {
                Text(point.isRestored ? "重新收录" : "本机首次记录")
                    .font(AppTheme.Typography.captionMeta).foregroundStyle(AppTheme.accentText)
            }
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .accessibilityElement(children: .combine)
    }
}

struct ArchiveEquipmentCard: View {
    let items: [ArchiveEquippedItem]
    let trophy: String?

    var body: some View {
        AppSectionCard(title: "机台装扮") {
            AppInsetGroup {
                VStack(spacing: 0) {
                    if let trophy {
                        AppInsetRow(title: "称号") {
                            Text(trophy).font(AppTheme.Typography.input)
                                .foregroundStyle(AppTheme.accentText)
                                .multilineTextAlignment(.trailing)
                        }
                    }
                    ForEach(items) { item in
                        if trophy != nil || item.id != items.first?.id { AppInsetDivider() }
                        AppInsetRow(title: item.name) { ArchiveEquipmentImage(item: item) }
                    }
                }
            }
        }
    }
}

private struct ArchiveEquipmentImage: View {
    let item: ArchiveEquippedItem
    @ObservedObject private var changes = CatalogAssetChanges.shared
    @State private var loaded: (item: ArchiveEquippedItem, image: UIImage)?

    var body: some View {
        let request = CatalogImageRequest(identity: item, revision: changes.revision)
        let wide = item.id == "plate" || item.id == "frame"
        let height: CGFloat = item.id == "plate" ? 28 : item.id == "frame" ? 68 : 48
        Group {
            if let loaded, loaded.item == item {
                Image(uiImage: loaded.image).resizable().scaledToFit()
                    .clipShape(RoundedRectangle(cornerRadius: item.id == "icon" ? AppTheme.Radius.tile : 0, style: .continuous))
            } else {
                Text("ID " + String(item.number)).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: wide ? 172 : nil, minHeight: height, maxHeight: height, alignment: .trailing)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("ID " + String(item.number))
        .task(id: request) {
            let data = try? await CatalogAssets.shared.imageChecked(kind: item.id, id: String(item.number), original: false)
            guard !Task.isCancelled else { return }
            loaded = data.flatMap { UIImage(data: $0) }.map { (item, $0) }
        }
    }
}
