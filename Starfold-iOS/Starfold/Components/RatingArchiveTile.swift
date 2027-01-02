import SwiftUI

struct RatingArchiveTile: View {
    let tool: RatingShortcut
    let recap: RatingRecap?
    let pending: Bool
    let wide: Bool
    let songs: [Int: SongData]
    let open: (RatingWidgetAction) -> Void

    private func visit() { open(.tool(tool)) }

    var body: some View {
        Group {
            if pending {
                status("正在读取…")
            } else if let recap {
                switch tool {
                case .history: history(recap)
                case .changes: changes(recap)
                default: plays(recap)
                }
            } else {
                status("读取失败")
            }
        }
        .environment(\.catalogRegion, .cn)
    }

    private func status(_ message: String) -> some View {
        RatingTileStatus(tool: tool, message: message, wide: wide, action: visit)
    }

    @ViewBuilder private func history(_ recap: RatingRecap) -> some View {
        if let latest = recap.latest, wide || recap.delta != nil || recap.series.samples.count > 1 {
            RatingSummaryRow(title: tool.title, wide: wide, hint: "查看同步记录", action: visit) {
                VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                    if recap.delta != nil {
                        HStack(alignment: .firstTextBaseline, spacing: AppTheme.Space.s) {
                            Text(recap.historyStatus).font(AppTheme.Typography.heroTitle)
                                .foregroundStyle(AppTheme.accentText)
                            Text("较上次").font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                        }
                    } else {
                        Text(recap.historyStatus).font(AppTheme.Typography.rowTitle)
                    }
                    if recap.series.samples.count > 1 {
                        ArchiveRatingPlot(series: recap.series, selectedSeq: latest.batch.seq)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(recap.delta == nil ? recap.historyStatus : "较上次\(recap.historyStatus)")
                .accessibilityValue(latest.batch.rating.map {
                    "总分 \($0.cnRating)，B35 \($0.b35Rating)，B15 \($0.b15Rating)"
                } ?? "")
            }
        } else {
            status(recap.historyStatus)
        }
    }

    @ViewBuilder private func changes(_ recap: RatingRecap) -> some View {
        if let change = recap.leadingChange, let count = recap.changeCount {
            let song = change.row.matchedSong(in: songs)
            let countLabel = "\(count) 张"
            if wide {
                VStack(spacing: 0) {
                    Button(action: visit) {
                        AppInsetRow(title: tool.title, showsChevron: true) {
                            AppCapsuleLabel(text: countLabel)
                        }
                    }
                    AppInsetDivider()
                    Button(action: visit) {
                        ArchiveChartRow(song: song, title: change.row.title, index: change.row.levelIndex,
                                        value: .change(change.row))
                    }
                }
                .buttonStyle(.plain)
            } else {
                RatingSummaryRow(title: tool.title, wide: false, hint: "查看成绩变化", action: visit) {
                    FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.xs) {
                        SongCoverBadgeView(song: song, size: .compact, showCornerTypeBadge: true)
                            .accessibilityHidden(true)
                        Text(countLabel).font(AppTheme.Typography.heroTitle)
                            .foregroundStyle(AppTheme.Palette.scoreChange).lineLimit(1).minimumScaleFactor(0.65)
                            .accessibilityLabel("\(countLabel)谱面变化")
                    }
                    Text(change.row.title).font(AppTheme.Typography.songTitle).lineLimit(2)
                    Text(change.label).font(AppTheme.Typography.cellMetric).foregroundStyle(AppTheme.Palette.scoreChange)
                }
            }
        } else {
            status(recap.changeStatus)
        }
    }

    @ViewBuilder private func plays(_ recap: RatingRecap) -> some View {
        if let first = recap.popular.first, first.playCount > 0 {
            VStack(spacing: 0) {
                Button(action: visit) {
                    AppInsetRow(title: tool.title, subtitle: recap.playTimestamp, showsChevron: true)
                }
                ForEach(Array(recap.popular.enumerated()), id: \.offset) { index, entry in
                    AppInsetDivider()
                    Button(action: visit) {
                        ArchiveChartRow(song: entry.matchedSong(in: songs), title: entry.title, index: entry.levelIndex,
                                        value: .plays(rank: index + 1, entry: entry, peak: first.playCount))
                    }
                    .accessibilityHint("查看全部游玩次数")
                }
            }
            .buttonStyle(.plain)
        } else {
            status(recap.emptyPlayStatus)
        }
    }
}
