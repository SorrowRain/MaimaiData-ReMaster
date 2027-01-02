import SwiftUI

struct LevelCheckView: View {
    @Environment(DataStore.self) private var store
    @State private var toast = ToastState()
    @State private var adjustingLevel = false

    private let tool: Bool
    @State private var localIndex: Int
    @State private var localMode: CheckDisplayMode
    @State private var localFilter = ChecklistProgress.Filter.remaining

    init(initialGoal: ChecklistGoal? = nil, levelIndex: Int = 0) {
        tool = initialGoal == nil
        _localIndex = State(initialValue: levelIndex)
        _localMode = State(initialValue: initialGoal?.mode ?? .sss)
    }

    var body: some View {
        @Bindable var preferences = store
        let levels = Array(MaimaiConstants.allLevels.dropFirst())
        let index = tool ? $preferences.lastLevelCheckIndex : $localIndex
        let mode = tool ? $preferences.checklistDisplayMode : $localMode
        let committedIndex = index.wrappedValue
        let selectedLevel = levels[safe: min(max(0, committedIndex), levels.count - 1)] ?? "1"
        let effectiveMode: CheckDisplayMode = mode.wrappedValue == .clear ? .sss : mode.wrappedValue
        let goal = ChecklistGoal(isPlate: false, key: selectedLevel, mode: effectiveMode)
        let progress = ChecklistProgress.table(goal: goal, input: store.checklistInput(tool: tool), tool: tool)
        let filter = store.checklistFilter(tool: tool, local: $localFilter, progress: progress)

        ScrollView {
            LazyVStack(spacing: AppTheme.cardSpacing) {
                LevelSelectorCard(levels: levels, committedIndex: index, adjustingLevel: $adjustingLevel)

                ChecklistStatsHeader(
                    stats: progress.stats,
                    displayMode: Binding(get: { effectiveMode }, set: { mode.wrappedValue = $0 }),
                    filter: filter, recentCount: progress.newlyCompleted, canFilter: progress.canFilter,
                    footnote: progress.tableNote,
                    goalButton: checklistGoalButton(
                        store: store, goal: goal, hasCharts: progress.total > 0,
                        toast: toast, enabled: !adjustingLevel,
                        isCurrent: {
                            let current = mode.wrappedValue == .clear ? .sss : mode.wrappedValue
                            return !adjustingLevel && index.wrappedValue == committedIndex && current == effectiveMode
                        }
                    )
                )

                if store.songs.isEmpty && (store.isLoadingLocalData || store.isSyncingSongs) {
                    AppLoadingState(message: "正在同步\(store.serverRegion.shortName)曲库…")
                } else if store.songs.isEmpty {
                    ChecklistEmptyCatalog(region: store.serverRegion.shortName) {
                        Task { await store.refreshCatalog(force: true) }
                    }
                } else {
                    ChecklistRows(progress: progress, goal: goal, filter: filter, region: store.serverRegion, toast: toast)
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle(RatingShortcut.level.title)
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .onChange(of: store.ratingScope) { _, _ in toast = ToastState() }
    }
}

private struct LevelSelectorCard: View {
    @Environment(DataStore.self) private var store
    let levels: [String]
    @Binding var committedIndex: Int
    @Binding var adjustingLevel: Bool
    @State private var sliderLevelIndex: Double
    @State private var sliderCommitTask: Task<Void, Never>?

    init(levels: [String], committedIndex: Binding<Int>, adjustingLevel: Binding<Bool>) {
        self.levels = levels
        _committedIndex = committedIndex
        _adjustingLevel = adjustingLevel
        _sliderLevelIndex = State(initialValue: Double(min(max(0, committedIndex.wrappedValue), max(0, levels.count - 1))))
    }

    private var displayLevelIndex: Int {
        guard !levels.isEmpty else { return 0 }
        return min(max(0, Int(sliderLevelIndex.rounded())), levels.count - 1)
    }

    private var selectedLevel: String {
        levels[safe: displayLevelIndex] ?? "1"
    }

    private func commitLevelIndex(_ idx: Int) {
        sliderCommitTask?.cancel()
        let clamped = min(max(0, idx), max(0, levels.count - 1))
        sliderLevelIndex = Double(clamped)
        if committedIndex != clamped {
            committedIndex = clamped
        }
    }

    private func scheduleDebouncedCommit(_ idx: Int) {
        sliderCommitTask?.cancel()
        let clamped = min(max(0, idx), max(0, levels.count - 1))
        sliderCommitTask = Task {
            try? await Task.sleep(for: .milliseconds(120))
            guard !Task.isCancelled else { return }
            if committedIndex != clamped {
                committedIndex = clamped
            }
        }
    }

    var body: some View {
        let totalChartCount = (store.levelCheckBuckets[selectedLevel] ?? []).reduce(0) { $0 + $1.items.count }
        AppCard(padding: AppTheme.cardPadding) {
            VStack(spacing: AppTheme.Space.m) {
                HStack {
                    AppCircleIconButton(
                        systemImage: "chevron.left",
                        accessibilityLabel: "上一个等级",
                        isDisabled: displayLevelIndex == 0
                    ) {
                        if displayLevelIndex > 0 {
                            commitLevelIndex(displayLevelIndex - 1)
                        }
                    }

                    Spacer()
                    VStack(spacing: 2) {
                        Text("LEVEL \(selectedLevel)")
                            .font(AppTheme.Typography.sectionMetric)
                            .contentTransition(.numericText())
                        Text("共 \(totalChartCount) 张谱面")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .contentTransition(.numericText())
                    }
                    Spacer()

                    AppCircleIconButton(
                        systemImage: "chevron.right",
                        accessibilityLabel: "下一个等级",
                        isDisabled: displayLevelIndex == levels.count - 1
                    ) {
                        if displayLevelIndex < levels.count - 1 {
                            commitLevelIndex(displayLevelIndex + 1)
                        }
                    }
                }

                Slider(
                    value: $sliderLevelIndex,
                    in: 0...Double(max(0, levels.count - 1)),
                    step: 1,
                    onEditingChanged: { editing in
                        if !editing {
                            commitLevelIndex(Int(sliderLevelIndex.rounded()))
                        }
                        adjustingLevel = editing
                    }
                )
                .tint(AppTheme.accent)
            }
        }
        .sensoryFeedback(.selection, trigger: displayLevelIndex)
        .onAppear {
            sliderLevelIndex = Double(min(max(0, committedIndex), max(0, levels.count - 1)))
        }
        .onDisappear {
            sliderCommitTask?.cancel()
            adjustingLevel = false
            let current = Int(sliderLevelIndex.rounded())
            if committedIndex != current {
                committedIndex = current
            }
        }
        .onChange(of: sliderLevelIndex) { _, newValue in
            let next = Int(newValue.rounded())
            if next != committedIndex {
                scheduleDebouncedCommit(next)
            } else {
                sliderCommitTask?.cancel()
            }
        }
        .onChange(of: committedIndex) { _, newValue in
            if Int(sliderLevelIndex.rounded()) != newValue {
                sliderLevelIndex = Double(newValue)
            }
        }
    }
}
