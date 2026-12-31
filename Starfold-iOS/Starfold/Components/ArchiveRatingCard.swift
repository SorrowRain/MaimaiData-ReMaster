import SwiftUI

/// Positions are relative to the visible plot. Sync sequence, not wall time, identifies a sample.
struct ArchiveRatingSeries {
    // A backfill can replace a sample without changing the window size or timestamps.
    struct Selection {
        let history: [SyncHistoryEntry]
        let index: Int

        func index(in current: [SyncHistoryEntry]) -> Int? {
            history == current ? index : nil
        }
    }

    struct Sample {
        let entry: SyncHistoryEntry
        let delta: Int?
        let x: CGFloat
        let y: CGFloat

        var change: String? {
            guard let delta else { return nil }
            if delta == 0 { return "与上次持平" }
            return "较上次 " + (delta > 0 ? "+" : "") + String(delta)
        }
    }

    let samples: [Sample]

    init(history: [SyncHistoryEntry]) {
        // Subtracting two nonnegative Ints is exact even at Int.max. Filter before
        // slicing so the first visible delta also uses a valid predecessor.
        let valid = history.filter { $0.cnRating >= 0 && $0.b35Rating >= 0 && $0.b15Rating >= 0 }
        let visible = valid.suffix(12)
        let ratings = visible.map(\.cnRating)
        let high = ratings.max() ?? 0
        let low = ratings.min() ?? 0
        samples = visible.indices.map { i in
            let entry = valid[i]
            return Sample(
                entry: entry,
                delta: i > 0 ? entry.cnRating - valid[i - 1].cnRating : nil,
                x: visible.count == 1 ? 0.5 : CGFloat(i - visible.startIndex) / CGFloat(visible.count - 1),
                y: high == low ? 0.5 : CGFloat(high - entry.cnRating) / CGFloat(high - low)
            )
        }
    }

    func index(at fraction: CGFloat) -> Int? {
        guard !samples.isEmpty else { return nil }
        return Int((min(1, max(0, fraction)) * CGFloat(samples.count - 1)).rounded())
    }
}

struct ArchiveRatingCard: View {
    let history: [SyncHistoryEntry]
    @State private var selection: ArchiveRatingSeries.Selection?

    private func select(_ index: Int) {
        selection = .init(history: history, index: index)
    }

    var body: some View {
        let series = ArchiveRatingSeries(history: history)
        AppCard {
            if series.samples.isEmpty {
                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                    title
                    Text("暂无同步记录")
                        .font(AppTheme.Typography.body)
                        .foregroundStyle(.secondary)
                }
            } else {
                let last = series.samples.count - 1
                let index = selection?.index(in: history) ?? last
                let content = summary(series, index: index)
                if last > 0 {
                    content.accessibilityAdjustableAction { direction in
                        switch direction {
                        case .increment: select(min(index + 1, last))
                        case .decrement: select(max(index - 1, 0))
                        @unknown default: break
                        }
                    }
                } else {
                    content
                }
            }
        }
        .onChange(of: history) { selection = nil }
    }

    private var title: some View {
        Text("国服 Rating").font(AppTheme.Typography.songTitle)
    }

    private func summary(_ series: ArchiveRatingSeries, index: Int) -> some View {
        let sample = series.samples[index]
        let entry = sample.entry
        let timestamp = ArchiveDisplay.time(entry.timestampEpochMs) + " 同步"
        let time = Text(timestamp).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
        let rating = Text(String(entry.cnRating)).font(AppTheme.Typography.ratingHero)
            .lineLimit(1).minimumScaleFactor(0.6)
        let value = [
            "第 \(index + 1) 条，共 \(series.samples.count) 条", timestamp, String(entry.cnRating),
            sample.change, "B35 \(entry.b35Rating)", "B15 \(entry.b15Rating)"
        ].compactMap { $0 }.joined(separator: "，")

        return VStack(alignment: .leading, spacing: AppTheme.Space.s) {
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 0) {
                        title
                        Spacer(minLength: AppTheme.Space.s)
                        time
                    }
                    VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                        title
                        time
                    }
                }
                if let change = sample.change, let delta = sample.delta {
                    let badge = AppCapsuleLabel(
                        text: change,
                        tint: delta > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown,
                        isNeutral: delta == 0
                    )
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: AppTheme.Space.m) {
                            rating
                            badge
                        }
                        VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                            rating
                            badge
                        }
                    }
                } else {
                    rating
                }
            }
            ArchiveRatingPlot(series: series, index: index, select: select)
            AppMetricStrip(metrics: [
                AppMetric(title: "B35", value: String(entry.b35Rating)),
                AppMetric(title: "B15", value: String(entry.b15Rating))
            ])
            .appDenseDynamicType()
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("国服 Rating 同步历史")
        .accessibilityValue(value)
    }
}

private struct ArchiveRatingPlot: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.appSurfaceLevel) private var surface
    let series: ArchiveRatingSeries
    let index: Int
    let select: (Int) -> Void

    var body: some View {
        let accent = AppTheme.accentText(for: surface)
        let background = AppTheme.cardSurfaceColor(isDark: scheme == .dark, surfaceLevel: surface)
        let inset = AppTheme.Space.m
        GeometryReader { proxy in
            let width = max(1, proxy.size.width - 2 * inset)
            Canvas { context, size in
                let points = series.samples.map {
                    CGPoint(x: inset + $0.x * width, y: inset + $0.y * (size.height - 2 * inset))
                }
                let selected = points[index]
                if points.count > 1 {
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
                }
                context.fill(dot(selected, radius: 10), with: .color(accent.opacity(0.16)))
                context.fill(dot(selected, radius: 6.5), with: .color(background))
                context.fill(dot(selected, radius: 4.5), with: .color(accent))
            }
            .contentShape(Rectangle())
            .onTapGesture { point in
                if let hit = series.index(at: (point.x - inset) / width) { select(hit) }
            }
            .allowsHitTesting(series.samples.count > 1)
        }
        .frame(height: 84)
    }

    private func dot(_ point: CGPoint, radius: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: 2 * radius, height: 2 * radius))
    }
}
