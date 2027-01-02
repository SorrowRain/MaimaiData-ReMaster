import SwiftUI

struct VersionCheckView: View {
    @Environment(DataStore.self) private var store
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var scopeCache: ScopeCache?
    @State private var showDifficultyPopover = false
    @State private var toast = ToastState()

    private typealias Selection = ChecklistProgress.PlateSelection
    private let initialGoal: ChecklistGoal?
    @State private var localScopeID: String?
    @State private var localMode: CheckDisplayMode
    @State private var localSelection = Selection.primary
    @State private var localFilter = ChecklistProgress.Filter.remaining

    init(initialGoal: ChecklistGoal? = nil) {
        self.initialGoal = initialGoal
        _localMode = State(initialValue: initialGoal?.mode ?? .sss)
    }

    private var tool: Bool { initialGoal == nil }

    private struct ScopeKey: Equatable {
        let scope: PlateCheckScope
        let region: MaimaiConstants.ServerRegion
        let revision: Int
    }

    private struct ScopeCache {
        let key: ScopeKey
        let charts: ChecklistProgress.PlateCharts
    }

    private var scopes: [PlateCheckScope] {
        store.activePlateScopes
    }

    private var activeScope: PlateCheckScope {
        guard let initialGoal else {
            return PlateCheckScope.restore(store.activeVersionCheckScopeId, from: scopes)
        }
        if let localScopeID, let selected = scopes.first(where: { $0.id == localScopeID }) { return selected }
        // The entry bridge checks the original saved identity, including promoted previews.
        return initialGoal.resolve(in: scopes, region: store.serverRegion) ?? .fallback
    }

    private var effectiveMode: CheckDisplayMode {
        if activeScope.goal == .clear { return .clear }
        let selected = tool ? store.checklistDisplayMode : localMode
        return selected == .clear ? .sss : selected
    }

    private func options(_ scope: PlateCheckScope, includesWhite: Bool) -> [Selection] {
        var values: [Selection] = [.single(.basic), .single(.advanced), .single(.expert), .single(.master)]
        if scope.supportsRemaster { values.append(.single(.remaster)) }
        if !tool {
            if includesWhite { values.insert(.primary, at: 0) }
            values.append(.all)
        }
        return values
    }

    private nonisolated static func buildCache(key: ScopeKey, songs: [SongData]) async -> ScopeCache {
        ScopeCache(key: key, charts: ChecklistProgress.PlateCharts(scope: key.scope, songs: songs, allDifficulties: true))
    }

    var body: some View {
        let scope = activeScope
        let key = ScopeKey(scope: scope, region: store.serverRegion, revision: store.catalogRevision)
        let charts = scopeCache?.key == key ? scopeCache?.charts : nil
        let choices = options(scope, includesWhite: charts?.includesRemaster ?? scope.supportsRemaster)
        let requested: Selection = tool ? .single(store.versionCheckDifficulty) : localSelection
        let selection: Selection = choices.contains(requested) ? requested : .single(.master)
        let goal = ChecklistGoal(isPlate: true, key: scope.id, mode: effectiveMode)
        let progress = ChecklistProgress.table(goal: goal, input: store.checklistInput(tool: tool),
                                               plate: charts, selection: selection, tool: tool)
        let filter = store.checklistFilter(tool: tool, local: $localFilter, progress: progress)
        let scopeSelection = Binding<String>(
            get: { scope.id },
            set: { id in
                if tool { store.activeVersionCheckScopeId = id }
                else {
                    localScopeID = id
                    localSelection = .primary
                    if localFilter == .recent { localFilter = .remaining }
                }
            }
        )
        let countSummary = charts == nil ? "正在整理谱面…" : "共 \(progress.total) \(selection.difficulty == nil ? "张" : "首")"
        let footnote = !scope.hasJiangBadge && scope.goal == .standard ? "真代无「将」牌，SSS 仅作统计" : nil
        let notes = [footnote, progress.tableNote].compactMap { $0 }.joined(separator: "\n")
        ScrollView {
            LazyVStack(spacing: AppTheme.cardSpacing) {
                AppCard(padding: AppTheme.cardPadding) {
                    if dynamicTypeSize >= .xxLarge {
                        VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                            HStack(spacing: AppTheme.Space.m) {
                                Image(scope.versionAsset)
                                    .resizable()
                                    .scaledToFit()
                                    .frame(width: 76, height: 34, alignment: .leading)

                                Spacer(minLength: AppTheme.Space.s)

                                Menu {
                                    Picker("牌子", selection: scopeSelection) {
                                        ForEach(scopes) { item in
                                            Text(item.title).tag(item.id)
                                        }
                                    }
                                } label: {
                                    AppMenuCapsule(title: "切换牌子")
                                }
                            }

                            VStack(alignment: .leading, spacing: 2) {
                                Text(goal.shortTitle(for: scope))
                                    .font(AppTheme.Typography.rowTitle)
                                    .foregroundStyle(.primary)
                                    .lineLimit(2)
                                Text(countSummary)
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .contentTransition(.numericText())
                            }
                        }
                    } else {
                        HStack(alignment: .center, spacing: AppTheme.Space.m) {
                            Image(scope.versionAsset)
                                .resizable()
                                .scaledToFit()
                                .frame(width: 76, height: 34, alignment: .center)

                            VStack(alignment: .leading, spacing: 2) {
                                Text(goal.shortTitle(for: scope))
                                    .font(AppTheme.Typography.rowTitle)
                                    .foregroundStyle(.primary)
                                    .lineLimit(2)
                                    .minimumScaleFactor(0.88)
                                Text(countSummary)
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .contentTransition(.numericText())
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            Menu {
                                Picker("牌子", selection: scopeSelection) {
                                    ForEach(scopes) { item in
                                        Text(item.title).tag(item.id)
                                    }
                                }
                            } label: {
                                AppMenuCapsule(title: "切换牌子")
                            }
                            .fixedSize()
                        }
                    }
                }

                ChecklistStatsHeader(
                    stats: progress.stats,
                    displayMode: Binding(
                        get: { goal.mode },
                        set: { next in
                            guard scope.goal != .clear else { return }
                            if tool { store.checklistDisplayMode = next } else { localMode = next }
                        }
                    ),
                    filter: filter, recentCount: progress.newlyCompleted, canFilter: progress.canFilter,
                    isClearGoal: scope.goal == .clear, showsProgressBar: true, footnote: notes,
                    goalButton: checklistGoalButton(
                        store: store, goal: goal, hasCharts: charts?.hasPrimaryCharts == true,
                        toast: toast, enabled: charts != nil,
                        isCurrent: { activeScope.id == scope.id && effectiveMode == goal.mode }
                    )
                ) {
                    difficultyMenu(choices: choices, selection: selection)
                }

                if store.songs.isEmpty && (store.isLoadingLocalData || store.isSyncingSongs) {
                    AppLoadingState(message: "正在同步\(store.serverRegion.shortName)曲库…")
                } else if store.songs.isEmpty {
                    ChecklistEmptyCatalog(region: store.serverRegion.shortName) {
                        Task { await store.refreshCatalog(force: true) }
                    }
                } else if charts == nil {
                    AppLoadingState(message: "正在整理谱面…")
                } else {
                    ChecklistRows(progress: progress, goal: goal, filter: filter, region: store.serverRegion, toast: toast,
                                  singleDifficulty: selection.difficulty)
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .sensoryFeedback(.selection, trigger: scope.id)
        .sensoryFeedback(.selection, trigger: selection)
        .navigationTitle(RatingShortcut.plate.title)
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .onChange(of: store.ratingScope) { _, _ in toast = ToastState() }
        .task(id: key) {
            if tool && !choices.contains(.single(store.versionCheckDifficulty)) { store.versionCheckDifficulty = .master }
            guard scopeCache?.key != key else { return }
            let result = await Self.buildCache(key: key, songs: store.songs)
            guard !Task.isCancelled, store.catalogRevision == key.revision, activeScope == key.scope,
                  store.serverRegion == key.region else { return }
            scopeCache = result
        }
    }

    private func difficultyMenu(choices: [Selection], selection: Selection) -> some View {
        Button {
            showDifficultyPopover = true
        } label: {
            AppMenuCapsule(title: selection.title, tint: selection.difficulty?.color ?? AppTheme.accent)
        }
        .buttonStyle(ScalePressButtonStyle())
        .popover(isPresented: $showDifficultyPopover, arrowEdge: .top) {
            let isDark = colorScheme == .dark
            VStack(spacing: AppTheme.Space.xs) {
                ForEach(choices, id: \.self) { option in
                    let selected = option == selection
                    let diff = option.difficulty
                    let remaster = diff == .remaster
                    let fill: Color = remaster ? (isDark ? AppTheme.Palette.remasterDarkFill : .white)
                        : diff?.solidFill(isDark: isDark) ?? AppTheme.accent
                    let foreground: Color = remaster ? (isDark ? AppTheme.Palette.remasterDarkText : AppTheme.Palette.chartRemaster)
                        : diff?.readableForeground ?? .white
                    Button {
                        if tool, let diff { store.versionCheckDifficulty = diff } else { localSelection = option }
                        showDifficultyPopover = false
                    } label: {
                        Text(option.title)
                            .font(selected ? AppTheme.Typography.captionBold : AppTheme.Typography.body)
                            .foregroundStyle(selected ? foreground : Color.primary)
                            .frame(minWidth: 92, minHeight: 34)
                            .background(selected ? fill : Color.clear, in: Capsule())
                            .overlay {
                                if selected && remaster, let diff {
                                    Capsule().strokeBorder(diff.color, lineWidth: 1.2)
                                }
                            }
                            .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .padding(AppTheme.Space.s)
            .fixedSize(horizontal: true, vertical: true)
            .presentationCornerRadius(AppTheme.Radius.card)
            .presentationCompactAdaptation(.popover)
        }
    }
}
