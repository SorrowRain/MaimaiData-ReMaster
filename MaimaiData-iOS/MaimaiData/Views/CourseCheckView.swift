import SwiftUI

/// 段位认定 (舞萌DX 2027 / Ver.CN1.60): browse the 22 fixed courses
/// (初段～十段 and 真初段～里皆传), their LIFE gauge rules, and the four
/// assigned tracks with local records. Tapping a track opens that chart's
/// difficulty tab in the song detail page.
struct CourseCheckView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var catalog = CourseCatalogLoader.loadDefault()
    @State private var selectedCategory: CourseCategory = .normal
    @State private var selectedNormalCourseId: Int = 0
    @State private var selectedShinCourseId: Int = 0
    @State private var didResolveDefaults = false
    @State private var pickerHapticTrigger = 0
    @State private var plateImages: [String: UIImage] = [:]

    private var currentCourseRank: Int? {
        store.activeIdentity?.resolvedDecoration.courseRank
    }

    /// Category derived from the player's rank until defaults are materialized,
    /// so the pager's first frame already lands on the right category.
    private var effectiveCategory: CourseCategory {
        if didResolveDefaults { return selectedCategory }
        if let defaultId = CourseSpec.defaultSelectedId(for: currentCourseRank, in: catalog.courses),
           let course = catalog.course(id: defaultId) {
            return course.category
        }
        return .normal
    }

    private func course(for category: CourseCategory) -> CourseSpec? {
        if didResolveDefaults {
            let selectedId = category == .normal ? selectedNormalCourseId : selectedShinCourseId
            if let course = catalog.course(id: selectedId), course.category == category {
                return course
            }
        }
        if let defaultId = CourseSpec.defaultSelectedId(
            in: category,
            currentCourseRank: currentCourseRank,
            courses: catalog.courses
        ), let course = catalog.course(id: defaultId) {
            return course
        }
        return catalog.courses(in: category).first
    }

    /// Materializes the rank-derived defaults into the per-category selections
    /// exactly once (also invoked lazily from the bindings before any write).
    private func materializeDefaultSelections() {
        guard !didResolveDefaults else { return }
        selectedCategory = effectiveCategory
        if let normalId = CourseSpec.defaultSelectedId(
            in: .normal,
            currentCourseRank: currentCourseRank,
            courses: catalog.courses
        ) {
            selectedNormalCourseId = normalId
        }
        if let shinId = CourseSpec.defaultSelectedId(
            in: .shin,
            currentCourseRank: currentCourseRank,
            courses: catalog.courses
        ) {
            selectedShinCourseId = shinId
        }
        didResolveDefaults = true
    }

    private var categorySelection: Binding<CourseCategory> {
        Binding(
            get: { effectiveCategory },
            set: { newCategory in
                materializeDefaultSelections()
                selectedCategory = newCategory
            }
        )
    }

    private func courseSelection(for category: CourseCategory) -> Binding<Int> {
        Binding(
            get: { course(for: category)?.id ?? 0 },
            set: { newId in
                materializeDefaultSelections()
                let previousId = category == .normal ? selectedNormalCourseId : selectedShinCourseId
                if category == .normal {
                    selectedNormalCourseId = newId
                } else {
                    selectedShinCourseId = newId
                }
                if newId != previousId {
                    pickerHapticTrigger += 1
                }
            }
        )
    }

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                if catalog.courses.isEmpty {
                    ContentUnavailableView(
                        "暂无段位数据",
                        systemImage: "trophy",
                        description: Text("段位认定课题曲数据暂不可用")
                    )
                    .padding(.horizontal, AppTheme.pagePadding)
                    .padding(.top, AppTheme.Space.xl)
                } else {
                    AppSegmentedPager(
                        pages: [CourseCategory.normal, CourseCategory.shin],
                        selection: categorySelection,
                        accessibilityTitle: "段位分类",
                        horizontalPadding: AppTheme.pagePadding,
                        title: { $0 == .normal ? "普通段位" : "真段位" }
                    ) { category in
                        if let course = course(for: category) {
                            VStack(spacing: AppTheme.cardSpacing) {
                                overviewCard(course: course)
                                tracksCard(course: course)
                            }
                        }
                    }
                }
            }
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("段位认定")
        .navigationBarTitleDisplayMode(.inline)
        .sensoryFeedback(.selection, trigger: pickerHapticTrigger)
        .onAppear {
            materializeDefaultSelections()
        }
    }

    // MARK: - Overview card

    private func overviewCard(course: CourseSpec) -> some View {
        let subtitle = overviewSubtitle(for: course)

        return AppCard {
            VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                if dynamicTypeSize >= .xxLarge {
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        HStack(spacing: AppTheme.Space.m) {
                            plateView(course: course)
                            Spacer(minLength: AppTheme.Space.s)
                            coursePickerMenu(courses: catalog.courses(in: course.category), selection: courseSelection(for: course.category))
                        }
                        overviewHeaderText(course: course, subtitle: subtitle)
                    }
                } else {
                    HStack(alignment: .center, spacing: AppTheme.Space.m) {
                        plateView(course: course)
                        overviewHeaderText(course: course, subtitle: subtitle)
                        coursePickerMenu(courses: catalog.courses(in: course.category), selection: courseSelection(for: course.category))
                    }
                }

                HStack(spacing: AppTheme.Space.s) {
                    AppMetricTile(title: "初始 LIFE", value: "\(course.life)")
                    AppMetricTile(title: "单曲回血", value: "+\(course.recover)")
                    AppMetricTile(
                        title: "扣血 GR/GD/MS",
                        value: "-\(course.greatDamage)/-\(course.goodDamage)/-\(course.missDamage)"
                    )
                }
            }
        }
        .task(id: course.plateAsset) {
            loadPlate(for: course)
        }
    }

    private func loadPlate(for course: CourseSpec) {
        let asset = course.plateAsset
        guard plateImages[asset] == nil else { return }
        if let image = Best50Renderer.loadB50Sprite(named: asset) {
            plateImages[asset] = image
        }
    }

    private func overviewHeaderText(course: CourseSpec, subtitle: String?) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            if let statusText = statusText(for: course) {
                AppCapsuleLabel(
                    text: statusText,
                    tint: statusTint(for: course),
                    style: .compact
                )
            }
            if let subtitle {
                Text(subtitle)
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .contentTransition(.numericText())
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func coursePickerMenu(
        courses: [CourseSpec],
        selection: Binding<Int>
    ) -> some View {
        Menu {
            Picker("选择段位", selection: selection) {
                ForEach(courses) { item in
                    let isCurrent = item.courseRank == currentCourseRank
                    Text(isCurrent ? "\(item.name)（当前）" : item.name)
                        .tag(item.id)
                }
            }
        } label: {
            AppMenuCapsule(title: "切换段位")
        }
        .fixedSize()
        .accessibilityLabel("切换段位")
    }

    /// Overview subtitle: only the tracks' constant range on its own line.
    private func overviewSubtitle(for course: CourseSpec) -> String? {
        let constants = course.tracks.compactMap { track -> Double? in
            guard let song = store.song(forId: String(track.songId)),
                  let ds = song.ds[safe: track.difficulty],
                  ds > 0 else { return nil }
            return ds
        }
        guard let minDs = constants.min(), let maxDs = constants.max() else { return nil }
        if abs(minDs - maxDs) < 0.05 {
            return String(format: "定数 %.1f", minDs)
        }
        return String(format: "定数 %.1f ~ %.1f", minDs, maxDs)
    }

    /// Tracks-card subtitle: always present so switching courses never
    /// shifts the cards below up or down.
    private func tracksSubtitle(for course: CourseSpec) -> String {
        guard store.isLoggedIn else { return "未绑定成绩档案" }
        let played = course.tracks.compactMap {
            store.record(forSongId: $0.songId, difficultyIndex: $0.difficulty)
        }
        guard !played.isEmpty else {
            return "已玩 0/\(course.tracks.count)"
        }
        let average = played.reduce(0.0) { $0 + $1.achievements } / Double(played.count)
        return String(format: "已玩 %d/%d · 均分 %.2f%%", played.count, course.tracks.count, average)
    }

    private func plateView(course: CourseSpec) -> some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous)
        return Group {
            if let plateImage = plateImages[course.plateAsset] {
                Image(uiImage: plateImage)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 96, height: 40)
            } else {
                ZStack {
                    shape.fill(Color.primary.opacity(0.06))
                    Text(course.name)
                        .font(AppTheme.Typography.captionBold)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                .frame(width: 96, height: 40)
            }
        }
        .accessibilityLabel("\(course.name)段位牌")
    }

    private func statusText(for course: CourseSpec) -> String? {
        guard let currentCourseRank, currentCourseRank > 0 else { return nil }
        if course.courseRank == currentCourseRank { return "当前段位" }
        if course.courseRank < currentCourseRank { return "已达成" }
        return nil
    }

    private func statusTint(for course: CourseSpec) -> Color {
        if let currentCourseRank, course.courseRank == currentCourseRank {
            return AppTheme.Palette.statFC
        }
        return AppTheme.accent
    }

    // MARK: - Tracks card

    private func tracksCard(course: CourseSpec) -> some View {
        AppSectionCard(title: "课题曲目", subtitle: tracksSubtitle(for: course)) {
            AppInsetGroup {
                VStack(spacing: 0) {
                    ForEach(Array(course.tracks.enumerated()), id: \.element.id) { index, track in
                        if index > 0 {
                            AppInsetDivider()
                        }
                        trackRow(track: track)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func trackRow(track: CourseTrack) -> some View {
        let song = store.song(forId: String(track.songId))
        let difficulty = DifficultyType(rawValue: track.difficulty) ?? .unknown
        let record = store.record(forSongId: track.songId, difficultyIndex: track.difficulty)
        let row = CourseTrackRowContent(
            track: track,
            song: song,
            difficulty: difficulty,
            record: record,
            region: store.serverRegion
        )

        if let song {
            NavigationLink(value: SongDetailRoute(song: song, initialDifficulty: difficulty)) {
                row
            }
            .buttonStyle(.plain)
        } else {
            row
        }
    }
}

/// One assigned track row: clean 52x52 cover with the SD/DX badge tucked
/// into its bottom-trailing corner, title with clean difficulty+constant
/// badge, and the local record on the trailing side.
private struct CourseTrackRowContent: View {
    let track: CourseTrack
    let song: SongData?
    let difficulty: DifficultyType
    let record: ProberRecord?
    let region: MaimaiConstants.ServerRegion

    var body: some View {
        HStack(spacing: AppTheme.Space.m) {
            coverView

            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                Text(song?.title ?? track.title)
                    .font(AppTheme.Typography.songTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)

                DifficultyLevelBadge(
                    difficulty: difficulty,
                    text: difficultyLabelText
                )
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            trailingView
        }
        .padding(.horizontal, AppTheme.Space.m)
        .padding(.vertical, AppTheme.Space.s)
        .frame(minHeight: AppTheme.rowMinHeight)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityLabel)
    }

    private var coverView: some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous)
        return CoverImageView(song: song)
            .frame(width: 52, height: 52)
            .clipShape(shape)
            .overlay(
                shape.strokeBorder(difficulty.color.opacity(0.65), lineWidth: 1.5)
            )
            .overlay(alignment: .bottomTrailing) {
                if let song {
                    ChartTypeBadge(isDX: song.isDX, compact: true)
                        .padding(3)
                }
            }
            .frame(width: 52)
    }

    private var difficultyLabelText: String {
        if let song, let ds = song.ds[safe: track.difficulty], ds > 0 {
            return String(format: "%@ %.1f", difficulty.shortName, ds)
        }
        if let song, let level = song.level[safe: track.difficulty], !level.isEmpty {
            return "\(difficulty.shortName) \(level)"
        }
        return difficulty.shortName
    }

    @ViewBuilder
    private var trailingView: some View {
        if song == nil {
            AppCapsuleLabel(text: "未收录", style: .compact)
        } else if let record {
            VStack(alignment: .trailing, spacing: AppTheme.Space.xs) {
                Text(String(format: "%.4f%%", record.achievements))
                    .font(AppTheme.Typography.rowMetric)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                RecordStatusBadges(record: record, region: region)
            }
        } else {
            Text("未游玩")
                .font(AppTheme.Typography.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
    }

    private var accessibilityLabel: String {
        var parts = [song?.title ?? track.title, difficulty.shortName]
        if song == nil {
            parts.append("未收录")
        } else if let record {
            parts.append(String(format: "达成率 %.4f%%", record.achievements))
            parts.append(record.rankAccessibilityLabel)
            if record.fcAssetName != nil {
                parts.append(record.fcAccessibilityLabel)
            }
        } else {
            parts.append("未游玩")
        }
        return parts.joined(separator: "，")
    }
}
