import SwiftUI

struct ArchiveRatingCard: View {
    let batches: [ArchiveBatch]
    let selectedSeq: Int64
    let onSelect: (Int64) -> Void
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let series = ArchiveRatingSeries(batches: batches)
        AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                if let selection = series.selection(for: selectedSeq) {
                    let content = summary(series, selection)
                    if series.batches.count > 1 {
                        content.accessibilityAdjustableAction { direction in
                            let index = selection.index
                            switch direction {
                            case .increment where index + 1 < series.batches.count:
                                onSelect(series.batches[index + 1].seq)
                            case .decrement where index > 0:
                                onSelect(series.batches[index - 1].seq)
                            default: break
                            }
                        }
                    } else {
                        content
                    }
                    footer(series, selection)
                } else {
                    title
                    Text("暂无同步记录").font(AppTheme.Typography.body).foregroundStyle(.secondary)
                }
            }
        }
    }

    private var title: some View {
        Text("国服 Rating").font(AppTheme.Typography.songTitle)
    }

    private func summary(_ series: ArchiveRatingSeries, _ selection: ArchiveRatingSeries.Selection) -> some View {
        let stamp = Text(selection.shortTimestamp).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
        return VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 0) {
                    title
                    Spacer(minLength: AppTheme.Space.s)
                    stamp
                }
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    title
                    stamp
                }
            }
            if let entry = selection.batch.rating {
                ratings(entry, selection.delta)
            } else {
                Text("Rating 待计算").font(AppTheme.Typography.heroTitle)
                    .frame(minHeight: AppTheme.rowMinHeight)
            }
            if series.samples.count > 1 {
                ArchiveRatingPlot(series: series, selectedSeq: selection.batch.seq, onSelect: onSelect)
            }
            if let note = selection.note {
                Text(note).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("国服 Rating 同步历史")
        .accessibilityValue("第 \(selection.index + 1) 条，共 \(series.batches.count) 条，\(selection.value)")
    }

    private func ratings(_ entry: SyncHistoryEntry, _ delta: ArchiveRatingSeries.Delta?) -> some View {
        let total = HStack(spacing: AppTheme.Space.s) {
            Text(String(entry.cnRating)).font(AppTheme.Typography.ratingHero)
                .lineLimit(1).minimumScaleFactor(0.6)
            // Keep the same wrapping threshold when the predecessor is missing.
            ZStack {
                if let change = delta?.total {
                    AppCapsuleLabel(text: ArchiveRatingSeries.Delta.label(change),
                                    tint: change > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown,
                                    isNeutral: change == 0)
                }
            }
            .frame(minWidth: AppTheme.Space.xl * 2, alignment: .leading)
        }
        let breakdown = HStack(spacing: AppTheme.Space.m) {
            metric("B35", entry.b35Rating, delta?.b35)
            metric("B15", entry.b15Rating, delta?.b15)
        }
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) {
                total
                Spacer(minLength: AppTheme.Space.s)
                breakdown
            }
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                total
                breakdown
            }
        }
    }

    private func metric(_ name: String, _ value: Int, _ change: Int?) -> some View {
        VStack(spacing: 0) {
            Text(name).font(AppTheme.Typography.caption2Semibold).foregroundStyle(.secondary)
            Text(String(value)).font(AppTheme.Typography.sectionMetric).lineLimit(1).minimumScaleFactor(0.7)
            let tint = (change ?? 0) > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown
            Text(change.map(ArchiveRatingSeries.Delta.label) ?? " ").font(AppTheme.Typography.captionMeta)
                .foregroundStyle(change == 0 ? Color.secondary : AppTheme.textOnTint(tint, isDark: scheme == .dark))
        }
    }

    // Navigation and comparison notes stay below the plot so a drag keeps its vertical position.
    @ViewBuilder private func footer(_ series: ArchiveRatingSeries, _ selection: ArchiveRatingSeries.Selection) -> some View {
        if let latest = series.batches.last, let last = series.samples.last, series.batches.count > 1 {
            let showDates = series.samples.count > 1
            HStack(spacing: AppTheme.Space.xs) {
                if showDates, let first = series.samples.first { Text(first.day) }
                Spacer(minLength: 0)
                if selection.batch.seq != latest.seq {
                    AppInlineButton(title: "回到最新") { onSelect(latest.seq) }
                } else if latest.rating == nil {
                    AppInlineButton(title: "查看最近结算") { onSelect(last.seq) }
                } else {
                    Text("最近 \(series.samples.count) 次结算").padding(.vertical, AppTheme.Space.m / 2)
                }
                if showDates {
                    Spacer(minLength: 0)
                    Text(last.day)
                }
            }
            .font(AppTheme.Typography.captionMono)
            .foregroundStyle(.secondary)
            .appDenseDynamicType()
        }
    }
}

private struct ArchiveRatingPlot: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.appSurfaceLevel) private var surface
    let series: ArchiveRatingSeries
    let selectedSeq: Int64
    let onSelect: (Int64) -> Void

    var body: some View {
        let accent = AppTheme.accentText(for: surface)
        let background = AppTheme.cardSurfaceColor(isDark: scheme == .dark, surfaceLevel: surface)
        let inset = AppTheme.Space.m
        GeometryReader { proxy in
            let width = max(1, proxy.size.width - 2 * inset)
            let select: (CGFloat) -> Void = { x in
                if let seq = series.seq(at: (x - inset) / width), seq != selectedSeq { onSelect(seq) }
            }
            Canvas { context, size in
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
                guard let index = series.samples.firstIndex(where: { $0.seq == selectedSeq }) else { return }
                let selected = points[index]
                context.fill(dot(selected, radius: 10), with: .color(accent.opacity(0.16)))
                context.fill(dot(selected, radius: 6.5), with: .color(background))
                context.fill(dot(selected, radius: 4.5), with: .color(accent))
            }
            .contentShape(Rectangle())
            .onTapGesture { select($0.x) }
            .simultaneousGesture(DragGesture(minimumDistance: AppTheme.Space.m).onChanged { drag in
                guard abs(drag.translation.width) > abs(drag.translation.height) else { return }
                select(drag.location.x)
            })
        }
        .frame(height: 72)
    }

    private func dot(_ point: CGPoint, radius: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: 2 * radius, height: 2 * radius))
    }
}
