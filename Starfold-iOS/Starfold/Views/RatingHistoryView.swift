import SwiftUI

struct RatingHistoryView: View {
    let identityId: String
    @Environment(DataStore.self) private var store
    @State private var selectedSeq: Int64?

    var body: some View {
        ArchivePage(identityId: identityId, title: RatingShortcut.history.title) { _ in
            ArchiveRead(load: {
                let archive = try await store.playerArchive(for: identityId)
                return ArchiveRatingSeries(batches: archive.batches)
            }) { series in
                if let latest = series.batches.last {
                    RatingHistoryList(identityId: identityId, series: series, latest: latest, selectedSeq: $selectedSeq)
                } else {
                    AppEmptyState(icon: "chart.xyaxis.line", title: "暂无 Rating 记录",
                                  description: "同步后可查看本机保存的国服 Rating。") { EmptyView() }
                }
            }
        }
    }
}

private struct RatingHistoryList: View {
    let identityId: String
    let series: ArchiveRatingSeries
    let latest: ArchiveBatch
    @Binding var selectedSeq: Int64?
    @Environment(DataStore.self) private var store
    @State private var summaries: [Int64: RatingHistoryStatus] = [:]
    @State private var retry = 0
    @State private var outgoingTitle: String?

    private struct Request: Hashable {
        let seq: Int64
        let retry: Int
    }

    private var request: Request { Request(seq: selectedSeq ?? latest.seq, retry: retry) }

    var body: some View {
        let active = request
        let selected = series.selection(for: active.seq)?.batch ?? latest
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                ArchiveRatingCard(series: series, selectedSeq: selected.seq, bottom: {
                    Group {
                        if let status = selected.isLegacy ? RatingHistoryStatus.legacy : summaries[selected.seq] {
                            changeAction(selected, status: status.visible(includeDX: store.dxFeaturesEnabled))
                        } else {
                            PendingHistoryLabel(outgoingTitle: outgoingTitle)
                        }
                    }
                    .id(active)
                }, onSelect: select)
                AppSectionCard(title: "同步记录") {
                    AppInsetGroup(style: .filled) {
                        LazyVStack(spacing: 0) {
                            ForEach(series.batches.reversed(), id: \.seq) { batch in
                                if batch.seq != latest.seq { AppInsetDivider() }
                                if let entry = series.selection(for: batch.seq) {
                                    RatingHistoryRow(entry: entry, latestSeq: latest.seq,
                                                     selected: batch.seq == selected.seq, select: select)
                                        .equatable()
                                }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .task(id: active) {
            guard !selected.isLegacy, summaries[selected.seq] == nil else { return }
            do {
                // Let a horizontal drag settle before reading any per-chart changes.
                try await Task.sleep(for: .milliseconds(65))
                guard request == active else { return }
                let review = try await store.archiveReview(for: identityId, seq: selected.seq)
                guard !Task.isCancelled, request == active, review.seq == selected.seq else { return }
                summaries[selected.seq] = .summary(review)
            } catch {
                guard !Task.isCancelled, request == active else { return }
                summaries[selected.seq] = .failed
            }
        }
    }

    private func select(_ seq: Int64) {
        guard request.seq != seq else { return }
        let status = summaries[request.seq]?.visible(includeDX: store.dxFeaturesEnabled)
        outgoingTitle = status?.action == .open ? status?.title : nil
        selectedSeq = seq == latest.seq ? nil : seq
    }

    @ViewBuilder private func changeAction(_ batch: ArchiveBatch, status: RatingHistoryStatus) -> some View {
        let title = status.title
        switch status.action {
        case .open:
            NavigationLink {
                ArchiveChangesView(identityId: identityId, seq: batch.seq, time: batch.observedAtMs)
            } label: {
                ArchiveHistoryLabel(title: title)
            }
            .buttonStyle(.plain)
        case .retry:
            Button {
                outgoingTitle = nil
                summaries[batch.seq] = nil
                retry += 1
            } label: {
                ArchiveHistoryLabel(title: title)
            }
            .buttonStyle(.plain)
        case nil:
            ArchiveHistoryLabel(title: title, actionable: false)
        }
    }
}

/// Scrubbing the plot changes the selection many times. Only the rows entering or leaving it redraw.
private struct RatingHistoryRow: View, Equatable {
    let entry: ArchiveRatingSeries.Selection
    let latestSeq: Int64
    let selected: Bool
    let select: (Int64) -> Void
    @Environment(\.colorScheme) private var scheme

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.selected == rhs.selected && lhs.latestSeq == rhs.latestSeq && lhs.entry == rhs.entry
    }

    var body: some View {
        let batch = entry.batch
        let change = entry.delta?.total
        let tint = (change ?? 0) > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown
        Button { select(batch.seq) } label: {
            AppInsetRowLayout(leading: { EmptyView() }) {
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    Text(ArchiveDisplay.time(batch.observedAtMs)).font(AppTheme.Typography.rowTitle)
                    Text(ArchiveDisplay.source(batch)).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                }
                .lineLimit(1).minimumScaleFactor(0.7)
            } trailing: {
                VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
                    Text(batch.rating.map { String($0.cnRating) } ?? "待计算")
                        .font(AppTheme.Typography.sectionMetric)
                        .foregroundStyle(batch.rating == nil ? Color.secondary : Color.primary)
                    Text(change.map(ArchiveRatingSeries.Delta.label) ?? "—")
                        .font(AppTheme.Typography.captionMetaBold)
                        .foregroundStyle((change ?? 0) == 0 ? Color.secondary : AppTheme.textOnTint(tint, isDark: scheme == .dark))
                }
                .lineLimit(1).minimumScaleFactor(0.7)
                .frame(width: AppTheme.Space.xl * 3, alignment: .trailing)
            }
            .appDenseDynamicType()
            .appInsetRowHighlight(selected)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(entry.value)
        .accessibilityHint("查看这次同步")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

// Keep the outgoing label only as a visual transition. It must never open the preceding batch.
private struct PendingHistoryLabel: View {
    let outgoingTitle: String?
    @State private var showHint = false

    var body: some View {
        ArchiveHistoryLabel(title: showHint ? RatingHistoryStatus.loading.title : (outgoingTitle ?? ""),
                            actionable: !showHint && outgoingTitle != nil)
            .allowsHitTesting(false)
            .accessibilityHidden(!showHint)
            .task {
                do { try await Task.sleep(for: .milliseconds(250)) } catch { return }
                showHint = true
            }
    }
}

struct ArchiveRatingCard<Bottom: View>: View {
    let series: ArchiveRatingSeries
    let selectedSeq: Int64
    @ViewBuilder let bottom: () -> Bottom
    let onSelect: (Int64) -> Void
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var motion: Animation? { reduceMotion ? nil : .snappy(duration: 0.22) }

    var body: some View {
        AppCard(padding: 0) {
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
                    VStack(spacing: AppTheme.Space.xs) {
                        if let note = selection.note {
                            Text(note).font(AppTheme.Typography.captionMono).foregroundStyle(.secondary)
                                .lineLimit(1).minimumScaleFactor(0.75).accessibilityHidden(true)
                        }
                        footer(series, selection)
                    }
                    .frame(maxWidth: .infinity, minHeight: series.batches.count > 1 ? AppTheme.rowMinHeight : nil)
                    .appDenseDynamicType()
                } else {
                    title
                    Text("暂无同步记录").font(AppTheme.Typography.body).foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, AppTheme.cardPadding)
            .padding(.top, AppTheme.cardPadding)
            .padding(.bottom, AppTheme.Space.xs)
            AppInsetDivider()
            bottom()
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
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("国服 Rating 同步历史")
        .accessibilityValue("第 \(selection.index + 1) 条，共 \(series.batches.count) 条，\(selection.value)")
    }

    private func ratings(_ entry: SyncHistoryEntry, _ delta: ArchiveRatingSeries.Delta?) -> some View {
        let total = HStack(spacing: AppTheme.Space.s) {
            Text(String(entry.cnRating)).font(AppTheme.Typography.ratingHero)
                .lineLimit(1).minimumScaleFactor(0.6)
                .contentTransition(.numericText(value: Double(entry.cnRating)))
                .animation(motion, value: entry.cnRating)
            // Keep the same wrapping threshold when the predecessor is missing.
            ZStack {
                if let change = delta?.total {
                    AppCapsuleLabel(text: ArchiveRatingSeries.Delta.label(change),
                                    tint: change > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown,
                                    isNeutral: change == 0)
                        .animation(motion, value: change)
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
                .contentTransition(.numericText(value: Double(value)))
                .animation(motion, value: value)
            let tint = (change ?? 0) > 0 ? AppTheme.Palette.deltaUp : AppTheme.Palette.deltaDown
            Text(change.map(ArchiveRatingSeries.Delta.label) ?? " ").font(AppTheme.Typography.captionMeta)
                .foregroundStyle(change == 0 ? Color.secondary : AppTheme.textOnTint(tint, isDark: scheme == .dark))
                .contentTransition(.numericText(value: Double(change ?? 0)))
                .animation(motion, value: change)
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

struct ArchiveHistoryLabel: View {
    let title: String
    var actionable = true

    var body: some View {
        Text(title)
            .font(AppTheme.Typography.rowTitle)
            .foregroundStyle(actionable ? AppTheme.accentText : Color.secondary)
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, AppTheme.cardPadding)
            .padding(.vertical, AppTheme.Space.s)
            .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
            .contentShape(Rectangle())
    }
}

/// A preview shares the history plot but leaves all gestures to its enclosing card.
