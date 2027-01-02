import SwiftUI

struct RatingBestView: View {
    @Environment(DataStore.self) private var store
    let scope: String
    @State private var bucket: RecommendBucket

    init(scope: String, initialBucket: Int) {
        self.scope = scope
        _bucket = State(initialValue: RatingBestList.bucket(for: initialBucket))
    }

    var body: some View {
        Group {
            if scope != store.ratingScope || !store.ratingAvailable {
                AppEmptyState(icon: "person.crop.circle", title: "榜单不可用",
                              description: "请返回 Rating 页重新打开当前档案的榜单。") { EmptyView() }
            } else if store.isLoadingLocalData || store.isRestoringCachedRecords {
                AppLoadingState(message: "正在读取成绩…")
            } else if !store.ratingCatalogReady {
                AppEmptyState(icon: "music.note.list", title: "曲库未就绪",
                              description: "请先更新当前区服的曲库。") { EmptyView() }
            } else {
                let input = store.ratingInput
                // Built once for this snapshot. Changing pages doesn't re-run this body.
                let boards = RecommendBucket.allCases.map {
                    RatingBestList(summary: input.best50, bucket: $0, songsById: input.songsById)
                }
                RatingBestPages(boards: boards, region: input.region, bucket: $bucket)
            }
        }
        .appPageBackground()
        .navigationTitle(RatingShortcut.best.title)
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct RatingBestPages: View {
    /// One list per bucket, in `RecommendBucket.allCases` order.
    let boards: [RatingBestList]
    let region: MaimaiConstants.ServerRegion
    @Binding var bucket: RecommendBucket

    var body: some View {
        AppSegmentedPager(
            pages: RecommendBucket.allCases,
            selection: $bucket,
            accessibilityTitle: "版本分区",
            horizontalPadding: AppTheme.pagePadding,
            fillsHeight: true,
            title: \.title
        ) { page in
            // Each group owns its scroll position. Swiping cannot shrink the vertical viewport.
            ScrollView {
                if let index = RecommendBucket.allCases.firstIndex(of: page), !boards[index].entries.isEmpty {
                    AppCard(padding: 0) {
                        LazyVStack(spacing: 0) {
                            ForEach(boards[index].entries) { entry in
                                if entry.rank > 1 { AppInsetDivider() }
                                chart(entry)
                            }
                        }
                    }
                    .padding(.bottom, AppTheme.Space.m)
                } else {
                    AppEmptyState(icon: "trophy", title: "本组暂无上榜谱面",
                                  description: "切换分组，或返回 Rating 页同步成绩。") { EmptyView() }
                }
            }
        }
        .padding(.top, AppTheme.Space.m)
    }

    @ViewBuilder
    private func chart(_ entry: RatingBestList.Entry) -> some View {
        let row = BestRecordCell(record: entry.record, song: entry.song, rank: entry.rank, region: region)
            .padding(.horizontal, AppTheme.compactCardPadding)
            .padding(.vertical, AppTheme.itemSpacing)
            .contentShape(Rectangle())
        if let song = entry.song {
            NavigationLink(value: SongDetailRoute(song: song, initialDifficulty: entry.record.difficulty)) { row }
                .buttonStyle(.plain)
        } else {
            row
        }
    }
}
