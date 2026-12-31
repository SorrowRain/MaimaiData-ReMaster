import SwiftUI

enum ArchiveChartValue {
    case plays(rank: Int, count: Int64, peak: Int64)
    case change(ArchiveScoreDelta)
}

struct ArchiveChartRow: View {
    let song: SongData?
    let title: String
    let index: Int
    let value: ArchiveChartValue

    var body: some View {
        let level = ArchiveDisplay.level(song, index: index)
        AppCard(padding: AppTheme.Space.m) {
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
                            .font(AppTheme.Typography.songTitle)
                            .lineLimit(2)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        switch value {
                        case let .plays(_, count, _):
                            Text(String(count) + " 次").font(AppTheme.Typography.rowMetric).fixedSize()
                        case .change:
                            DifficultyLevelBadge(difficulty: level.difficulty, text: level.text).fixedSize()
                        }
                    }
                    switch value {
                    case let .plays(_, count, peak):
                        HStack(spacing: AppTheme.Space.s) {
                            DifficultyLevelBadge(difficulty: level.difficulty, text: level.text)
                            let ratio = min(1, max(0, CGFloat(count) / CGFloat(max(peak, 1))))
                            GeometryReader { size in
                                Capsule().fill(AppTheme.accent.opacity(0.12))
                                    .overlay(alignment: .leading) {
                                        Capsule().fill(AppTheme.accent).frame(width: size.size.width * ratio)
                                    }
                            }
                            .frame(height: 5)
                            .accessibilityHidden(true)
                        }
                    case let .change(change):
                        let values = Text(ArchiveDisplay.achievement(change.before) + " → " + ArchiveDisplay.achievement(change.after))
                            .font(AppTheme.Typography.captionMeta).foregroundStyle(.secondary)
                        let delta = AppCapsuleLabel(text: ArchiveDisplay.delta(change),
                            tint: change.after > change.before ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown,
                            style: .compact)
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: AppTheme.Space.s) {
                                values.fixedSize()
                                Spacer(minLength: 0)
                                delta.fixedSize()
                            }
                            VStack(alignment: .leading, spacing: AppTheme.Space.xs) { values; delta }
                        }
                    }
                }
            }
            .accessibilityElement(children: .combine)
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
            let data = await CatalogAssets.shared.image(kind: item.id, id: String(item.number), original: false)
            guard !Task.isCancelled else { return }
            loaded = data.flatMap { UIImage(data: $0) }.map { (item, $0) }
        }
    }
}
