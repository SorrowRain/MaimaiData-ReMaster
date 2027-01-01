import SwiftUI

extension PlayerArchiveSnapshot {
    var metrics: [AppMetric] {
        var result = [
            AppMetric(title: "收录曲目", value: String(currentSongs)),
            AppMetric(title: "收录谱面", value: String(currentCharts))
        ]
        if let count = profile?.playCount {
            result.append(AppMetric(title: "游玩次数", value: String(count)))
        }
        return result
    }
}

struct ArchiveNameplate: View {
    let player: PlayerIdentity
    let archive: PlayerArchiveSnapshot
    var showsChevron = false

    var body: some View {
        HStack(spacing: AppTheme.Space.m) {
            PlayerAvatarView(identity: player)
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                HStack(spacing: AppTheme.Space.xs) {
                    Text(player.primaryDisplayName).font(AppTheme.Typography.cardTitle).lineLimit(1)
                    if showsChevron {
                        Image(systemName: "chevron.right").font(AppTheme.Typography.captionBold)
                            .foregroundStyle(.secondary).accessibilityHidden(true)
                    }
                }
                Text(archive.subtitle(for: player)).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

struct ArchiveMoreLabel: View {
    let title: String

    var body: some View {
        HStack(spacing: AppTheme.Space.xs) {
            Text(title)
            Image(systemName: "chevron.right").accessibilityHidden(true)
        }
        .font(AppTheme.Typography.inlineAction)
        .foregroundStyle(AppTheme.accentText)
        .padding(.vertical, AppTheme.Space.s)
        .contentShape(Rectangle())
    }
}

struct ArchiveNote: View {
    let message: String
    init(_ message: String) { self.message = message }

    var body: some View {
        Text(message)
            .font(AppTheme.Typography.bodySecondary)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct ArchiveRecordRow: View {
    let point: ArchiveChartPoint
    let first: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.s) {
            HStack {
                Text(ArchiveDisplay.time(point.observedAtMs))
                Spacer()
                Text(ArchiveDisplay.mode(point.mode))
            }
            .font(AppTheme.Typography.captionMeta).foregroundStyle(.secondary)
            let score = Text(ArchiveDisplay.achievement(point.value.achievements)).font(AppTheme.Typography.sectionMetric)
            let detail = Text(ArchiveDisplay.scoreLine(point.value)).font(AppTheme.Typography.cellMetric)
            ViewThatFits(in: .horizontal) {
                HStack { score.fixedSize(); Spacer(); detail.fixedSize() }
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) { score; detail }
            }
            if point.isRestored || first {
                Text(point.isRestored ? "重新收录" : "本机首次记录")
                    .font(AppTheme.Typography.captionMeta).foregroundStyle(AppTheme.accentText)
            }
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .accessibilityElement(children: .combine)
    }
}

enum ArchiveChartValue {
    case plays(rank: Int, entry: ArchivePlayEntry, peak: Int64)
    case change(ArchiveChange)
}

struct ArchiveChartRow: View {
    let song: SongData?
    let title: String
    let index: Int
    let value: ArchiveChartValue

    var body: some View {
        let level = ArchiveDisplay.level(song, index: index)
        HStack(spacing: AppTheme.Space.m) {
            if case let .plays(rank, _, _) = value {
                Text(String(format: "%02d", rank))
                    .font(AppTheme.Typography.captionMetaBold)
                    .foregroundStyle(rank <= 3 ? AppTheme.accentText : Color.secondary)
                    .fixedSize()
            }
            SongCoverBadgeView(song: song, size: .compact, showCornerTypeBadge: true)
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack(spacing: AppTheme.Space.s) {
                    Text(song?.title ?? title)
                        .font(AppTheme.Typography.songTitle).lineLimit(2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    switch value {
                    case let .plays(_, entry, _):
                        Text((entry.increase.map { "+\($0)" } ?? String(entry.playCount)) + " 次")
                            .font(AppTheme.Typography.rowMetric)
                            .foregroundStyle(entry.increase == nil ? Color.primary : AppTheme.accentText)
                    case .change:
                        DifficultyLevelBadge(difficulty: level.difficulty, text: level.text).fixedSize()
                    }
                }
                switch value {
                case let .plays(_, entry, peak):
                    HStack(spacing: AppTheme.Space.s) {
                        DifficultyLevelBadge(difficulty: level.difficulty, text: level.text)
                        ProgressView(value: Double(entry.increase ?? entry.playCount), total: Double(max(1, peak)))
                            .tint(AppTheme.accent).accessibilityHidden(true)
                        if let previous = entry.previousCount {
                            Text("\(String(previous)) → \(String(entry.playCount))")
                                .font(AppTheme.Typography.captionMeta).foregroundStyle(.secondary).fixedSize()
                        }
                    }
                case let .change(change):
                    changeLine(change)
                }
            }
        }
        .padding(.vertical, AppTheme.itemSpacing)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private func changeLine(_ change: ArchiveChange) -> some View {
        let row = change.rowText
        let detail = Text(row.detail).font(AppTheme.Typography.captionMeta).foregroundStyle(.secondary)
        let label = Group {
            if let grade = change.earnedGrade {
                Image(MaimaiConstants.rankAssetName(for: grade, region: .cn))
                    .resizable().scaledToFit().frame(width: 44, height: 18)
                    .accessibilityLabel("升至" + grade.uppercased().replacingOccurrences(of: "P", with: "+"))
            } else {
                AppCapsuleLabel(text: row.tag,
                                tint: change.kind == .correction ? .secondary : AppTheme.accentText,
                                style: .compact)
            }
        }
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: AppTheme.Space.s) {
                detail.fixedSize()
                Spacer(minLength: 0)
                label.fixedSize()
            }
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) { detail; label }
        }
    }
}

struct ArchiveEquipmentCard: View {
    let items: [ArchiveEquippedItem]

    var body: some View {
        AppSectionCard(title: "机台装扮") {
            AppInsetGroup {
                VStack(spacing: 0) {
                    ForEach(items) { item in
                        if item.id != items.first?.id { AppInsetDivider() }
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
                    .clipShape(RoundedRectangle(cornerRadius: item.id == "icon" ? AppTheme.Radius.tile : 0))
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
