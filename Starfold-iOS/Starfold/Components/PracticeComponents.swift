import SwiftUI

extension ChartRef {
    var queueName: String {
        let difficulty = PracticeQuery.difficultyNames[safe: index] ?? "谱面"
        return "《\(title)》\(type) \(difficulty)"
    }
}

/// One control for every surface where a player can save a chart for later.
struct QueueChartButton: View {
    let chart: ChartRef
    let isQueued: Bool
    let onChange: (Bool) -> Void

    var body: some View {
        let action = isQueued ? "已加入" : "加入待打"
        AppInlineButton(title: action, isSolidActive: isQueued, widthReference: "加入待打") {
            onChange(!isQueued)
        }
        .appDenseDynamicType()
        .fixedSize()
        .accessibilityLabel("\(isQueued ? "移出待打" : action)，\(chart.queueName)")
        .accessibilityAddTraits(isQueued ? .isSelected : [])
    }
}

/// A chart on the leading side with its actions trailing. When the row cannot keep the
/// cover and a full percentage on one line, `narrow` stacks the actions below the chart.
/// Both closures receive `true` for the narrow layout.
struct ChartActionRow<Chart: View, Actions: View>: View {
    @ScaledMetric(relativeTo: .caption) private var scoreWidth: CGFloat = AppTheme.rowMinHeight * 2 + AppTheme.Space.m
    var allowsStacking = true
    @ViewBuilder let chart: (_ narrow: Bool) -> Chart
    @ViewBuilder let actions: (_ narrow: Bool) -> Actions

    var body: some View {
        // Reserve the badge and full percentage, independent of how long the song title is.
        let minimum = SongCoverBadgeView.Size.compact.dimension + AppTheme.Space.s + scoreWidth
        ViewThatFits(in: .horizontal) {
            HStack(spacing: AppTheme.Space.s) {
                chart(false).frame(minWidth: minimum, idealWidth: minimum, maxWidth: .infinity, alignment: .leading)
                actions(false).fixedSize()
            }
            if allowsStacking {
                VStack(alignment: .trailing, spacing: AppTheme.Space.s) {
                    chart(true).frame(maxWidth: .infinity, alignment: .leading)
                    actions(true)
                }
            } else {
                chart(true).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}

/// Callers own the navigation target and accessibility description.
struct ChartListRow<Status: View>: View {
    let song: SongData?
    let title: String
    // Unresolved entries keep their original badge text without inventing a chart colour.
    let difficulty: DifficultyType?
    let badge: String
    var showCover = true
    var singleLineTitle: Bool = false
    var context: String? = nil
    var chartStyle: ChartStyle? = nil
    @ViewBuilder let status: () -> Status

    var body: some View {
        HStack(spacing: AppTheme.Space.s) {
            if showCover {
                if let song {
                    SongCoverBadgeView(song: song, size: .compact, showCornerTypeBadge: true)
                } else {
                    let side = SongCoverBadgeView.Size.compact.dimension
                    Color.clear.frame(width: side, height: side)
                }
            }
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                let wrapsTitle = difficulty == nil || (showCover && !singleLineTitle)
                Text(title)
                    .font(AppTheme.Typography.rowTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(wrapsTitle ? nil : 1)
                    .fixedSize(horizontal: false, vertical: wrapsTitle)
                FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.xs) {
                    if let difficulty {
                        DifficultyLevelBadge(
                            difficulty: difficulty,
                            text: difficulty.isStandard ? difficulty.ratingLevel(badge) : badge
                        )
                    } else {
                        Text(badge).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
                    }
                    status()
                    if let chartStyle {
                        AppCapsuleLabel(text: chartStyle.title, isNeutral: true, style: .compact)
                    }
                }
                if let context, !context.isEmpty {
                    Text(context)
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(nil)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .contentShape(Rectangle())
    }
}

extension ChartListRow where Status == Text? {
    init(song: SongData, index: Int, detail: String?, showCover: Bool = true, singleLineTitle: Bool = false,
         chartStyle: ChartStyle? = nil) {
        self.init(song: song, title: song.title, difficulty: .from(genre: song.basicInfo.genre, index: index),
                  badge: PracticePicker.badge(for: song, index: index), showCover: showCover,
                  singleLineTitle: singleLineTitle, chartStyle: chartStyle) {
            detail.flatMap { value in
                value.isEmpty ? nil : Text(value).font(AppTheme.Typography.caption).foregroundStyle(.secondary)
            }
        }
    }
}

/// The original two-column record cell also serves full-width, ranked rows.
struct BestRecordCell: View {
    let record: ProberRecord
    let song: SongData?
    var rank: Int? = nil
    var region: MaimaiConstants.ServerRegion = .cn
    var showcaseGroup: String? = nil

    private var constant: some View {
        DifficultyLevelBadge(difficulty: record.difficulty, text: record.bestConstantText)
    }

    private var title: Text {
        guard let rank else { return Text(record.title).font(AppTheme.Typography.cellTitle) }
        let position = Text("#\(rank)")
            .font(AppTheme.Typography.captionMetaBold)
            .foregroundStyle(Color.secondary)
        return Text("\(position) \(record.title)").font(AppTheme.Typography.songTitle)
    }

    var body: some View {
        let coverHeight = SongCoverBadgeView.Size.compact.dimension
        HStack(alignment: showcaseGroup == nil ? .center : .top, spacing: AppTheme.Space.s) {
            SongCoverBadgeView(song: song, size: .compact, borderColor: record.difficulty.boardDarkColor,
                               showCornerTypeBadge: rank != nil)
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                title
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.leading)
                    .lineLimit(rank == nil ? 1 : 2)
                FlowLayout(spacing: AppTheme.Space.s, lineSpacing: AppTheme.Space.xs) {
                    if showcaseGroup != nil { constant }
                    Text(record.bestAchievementText)
                        .font(AppTheme.Typography.cellMetric)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    if rank != nil {
                        RecordStatusBadges(record: record, region: region)
                            .fixedSize()
                    }
                }
                if showcaseGroup == nil {
                    FlowLayout(spacing: AppTheme.Space.xs, lineSpacing: AppTheme.Space.xs) {
                        constant
                        HStack(spacing: AppTheme.Space.xs) {
                            Image(systemName: "arrow.right")
                                .font(AppTheme.Typography.caption2Bold)
                                .foregroundStyle(.tertiary)
                            Text(rank == nil ? "\(record.computedRating)" : "Rating \(record.computedRating)")
                                .font(AppTheme.Typography.captionMetaBold)
                                .foregroundStyle(AppTheme.accentText)
                                .lineLimit(1)
                        }
                    }
                }
                if song == nil {
                    Text("谱面待核对")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(AppTheme.warningText)
                }
            }
            .frame(maxWidth: .infinity, minHeight: showcaseGroup == nil ? nil : coverHeight, alignment: .leading)
            if showcaseGroup != nil {
                RatingColumn(title: "Rating", value: String(record.computedRating))
                    .fixedSize()
                    .frame(minHeight: coverHeight, alignment: .trailing)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(record.bestRecordLabel(rank: rank, group: showcaseGroup, matched: song != nil))
    }
}

struct RatingColumn: View {
    let title: String
    let value: String

    var body: some View {
        VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
            Text(title).font(AppTheme.Typography.captionBold).foregroundStyle(.secondary)
            Text(value).font(AppTheme.Typography.rowMetric).foregroundStyle(.primary)
        }
        .lineLimit(1)
        .frame(minWidth: AppTheme.rowMinHeight - AppTheme.Space.xs, alignment: .trailing)
    }
}
