import SwiftUI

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
        let badgeText = level.difficulty.isStandard ? level.difficulty.ratingLevel(level.text) : level.text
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
                        DifficultyLevelBadge(difficulty: level.difficulty, text: badgeText).fixedSize()
                    }
                }
                switch value {
                case let .plays(_, entry, peak):
                    HStack(spacing: AppTheme.Space.s) {
                        DifficultyLevelBadge(difficulty: level.difficulty, text: badgeText)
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

struct ArchiveRatingPlot: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.appSurfaceLevel) private var surface
    let series: ArchiveRatingSeries
    let selectedSeq: Int64
    var onSelect: ((Int64) -> Void)? = nil

    var body: some View {
        let accent = AppTheme.accentText(for: surface)
        let background = AppTheme.cardSurfaceColor(isDark: scheme == .dark, surfaceLevel: surface)
        let inset = onSelect == nil ? AppTheme.Space.xs : AppTheme.Space.m
        GeometryReader { proxy in
            let width = max(1, proxy.size.width - 2 * inset)
            let plot = Canvas { context, size in
                let points = series.samples.map {
                    CGPoint(x: inset + $0.x * width, y: inset + $0.y * (size.height - 2 * inset))
                }
                var guides = Path()
                for y in [inset, size.height - inset] {
                    guides.move(to: CGPoint(x: inset, y: y))
                    guides.addLine(to: CGPoint(x: size.width - inset, y: y))
                }
                context.stroke(guides, with: .color(.primary.opacity(0.1)),
                               style: StrokeStyle(lineWidth: 1, dash: [3, 4]))
                var line = Path()
                line.addLines(points)
                var fill = line
                fill.addLine(to: CGPoint(x: size.width - inset, y: size.height))
                fill.addLine(to: CGPoint(x: inset, y: size.height))
                fill.closeSubpath()
                context.fill(fill, with: .linearGradient(
                    Gradient(colors: [accent.opacity(0.2), accent.opacity(0)]),
                    startPoint: CGPoint(x: 0, y: inset), endPoint: CGPoint(x: 0, y: size.height)
                ))
                context.stroke(line, with: .color(accent),
                               style: StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round))
                for point in points {
                    context.fill(dot(point, radius: 2.5), with: .color(accent))
                }
                guard onSelect != nil, let index = series.samples.firstIndex(where: { $0.seq == selectedSeq }) else { return }
                let selected = points[index]
                context.fill(dot(selected, radius: 10), with: .color(accent.opacity(0.16)))
                context.fill(dot(selected, radius: 6.5), with: .color(background))
                context.fill(dot(selected, radius: 4.5), with: .color(accent))
            }
            if let onSelect {
                let select: (CGFloat) -> Void = { x in
                    if let seq = series.seq(at: (x - inset) / width), seq != selectedSeq { onSelect(seq) }
                }
                plot.contentShape(Rectangle())
                    .onTapGesture { select($0.x) }
                    .simultaneousGesture(DragGesture(minimumDistance: AppTheme.Space.m).onChanged { drag in
                        guard abs(drag.translation.width) > abs(drag.translation.height) else { return }
                        select(drag.location.x)
                    })
            } else {
                plot.allowsHitTesting(false).accessibilityHidden(true)
            }
        }
        .frame(height: onSelect == nil ? AppTheme.rowMinHeight : AppTheme.Space.xl * 3)
    }

    private func dot(_ point: CGPoint, radius: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: 2 * radius, height: 2 * radius))
    }
}
