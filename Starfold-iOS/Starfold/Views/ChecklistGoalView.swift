import SwiftUI

/// Use the committed selection before filtering. A promoted preview keeps its original saved ID.
@MainActor
func checklistGoalButton(
    store: DataStore, goal: ChecklistGoal, hasCharts: Bool, toast: ToastState,
    enabled: Bool = true, isCurrent: @escaping () -> Bool
) -> ChecklistGoalButton? {
    guard store.ratingAvailable else { return nil }
    let owner = store.ratingScope
    let catalog = store.catalogRevision
    let revision = store.ratingRevision
    let scopes = store.activePlateScopes
    let region = store.serverRegion
    let plate = goal.resolve(in: scopes, region: region)
    let current = plate.map { ChecklistGoal(isPlate: true, key: $0.id, mode: goal.mode) } ?? goal
    let saved = store.ratingBoard.trackedChecklist(current, scopes: scopes, region: region)
    let supported = goal.isPlate ? plate.map(goal.supports) == true : goal.mode != .clear
    guard saved != nil || (store.ratingCanSetGoals && supported && hasCharts) else { return nil }

    let target = saved ?? goal
    let shouldSave = saved == nil
    return ChecklistGoalButton(title: target.actionTitle(for: plate), isSaved: !shouldSave, isDisabled: !enabled) {
        guard enabled, store.ratingScope == owner, store.ratingAvailable,
              store.catalogRevision == catalog, store.ratingRevision == revision,
              !shouldSave || store.ratingCanSetGoals, isCurrent(),
              store.ratingBoard.trackedChecklist(current, scopes: scopes, region: region) == saved else { return }
        store.updateRatingBoard { $0.setChecklist(target, tracked: shouldSave) }
        let board = store.ratingBoard
        guard board.checklists.contains(target) == shouldSave else {
            toast.show("未能更新目标", isError: true)
            return
        }
        toast.show(target.changeMessage(for: plate, isSaved: shouldSave, layout: board.layout))
    }
}

/// Resolve the saved identity once. The existing tools own all temporary selections and the scroll position.
struct ChecklistGoalView: View {
    @Environment(DataStore.self) private var store
    let goalID: String
    let scope: String
    @State private var opened: ChecklistGoal?
    @State private var toast = ToastState()

    var body: some View {
        let active = store.ratingAvailable && store.ratingScope == scope
        let saved = active ? store.ratingBoard.checklists.first { $0.id == goalID } : nil
        let target = saved ?? (active && opened?.id == goalID ? opened : nil)
        Group {
            if let target {
                let plate = target.resolve(in: store.activePlateScopes, region: store.serverRegion)
                if store.isLoadingLocalData || store.isRestoringCachedRecords {
                    AppLoadingState(message: "正在读取成绩…").appPageBackground()
                } else if let plate, target.supports(plate) {
                    VersionCheckView(initialGoal: target)
                } else if let index = target.levelIndex {
                    LevelCheckView(initialGoal: target, levelIndex: index)
                } else {
                    AppEmptyState(
                        icon: "magnifyingglass", title: target.actionTitle(for: plate),
                        description: saved == nil ? "已移除目标。" : "当前曲库没有对应的目标，仍可移除。"
                    ) {
                        checklistGoalButton(store: store, goal: target, hasCharts: false, toast: toast) {
                            store.ratingScope == scope && target.id == goalID
                        }
                    }
                    .appPageBackground()
                    .navigationTitle(target.isPlate ? RatingShortcut.plate.title : RatingShortcut.level.title)
                    .navigationBarTitleDisplayMode(.inline)
                    .statusToast(toast)
                }
            } else {
                AppEmptyState(icon: "magnifyingglass", title: "无法查看进度",
                              description: "目标已移除，或档案、区服已切换。") { EmptyView() }
                    .appPageBackground()
            }
        }
        .onChange(of: saved, initial: true) { _, goal in
            // Removing a valid goal in the table must not close it or reset its filters.
            if let goal { opened = goal }
        }
        .onChange(of: active) { _, current in
            if !current { opened = nil }
        }
    }
}

/// The same grid handles a single color, mixed plate ranges and all charts at a display level.
struct ChecklistRows: View {
    @Environment(DataStore.self) private var store
    let progress: ChecklistProgress
    let goal: ChecklistGoal
    @Binding var filter: ChecklistProgress.Filter
    let region: MaimaiConstants.ServerRegion
    let toast: ToastState
    var singleDifficulty: DifficultyType? = nil

    var body: some View {
        let groups = progress.groups(for: filter)
        if groups.isEmpty {
            let recent = filter == .recent
            let complete = !recent && progress.isComplete
            let pending = progress.unknown > 0
            AppEmptyState(
                icon: complete ? "checkmark.seal.fill" : "magnifyingglass",
                title: recent ? "暂无新达成" : complete ? "已全部达成 \(goal.mode.title)" :
                    pending ? "还有谱面待确认" : "暂无匹配曲目",
                description: recent ? "同步成绩后，可在这里查看新达成的谱面。" :
                    complete ? "当前筛选下全部谱面均已达成该目标" :
                    pending ? "待确认的谱面尚未计入达成数。" : "当前范围没有匹配谱面，请尝试其他选项"
            ) {
                if filter != .all {
                    AppPrimaryButton(title: "显示全部曲目") { filter = .all }
                }
            }
            .padding(.top, AppTheme.Space.xl)
        }
        ForEach(groups) { group in
            AppSectionCard(title: group.title) {
                if let singleDifficulty {
                    AppCapsuleLabel(text: "\(group.items.count) 首", tint: singleDifficulty.color, isNeutral: false)
                } else {
                    AppCapsuleLabel(text: "\(group.items.count) 张")
                }
            } content: {
                ChecklistSongGrid {
                    ForEach(group.items) { item in
                        let difficulty = DifficultyType.from(genre: item.song.basicInfo.genre, index: item.index)
                        NavigationLink(value: SongDetailRoute(song: item.song, initialDifficulty: difficulty)) {
                            ChecklistSongTile(song: item.song, record: item.record, difficulty: difficulty,
                                              displayMode: goal.mode, showTypeBadge: !goal.isPlate, region: region,
                                              isUnknown: item.isUnknown)
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            if store.ratingAvailable && !store.isRestoringCachedRecords {
                                let owner = store.ratingScope
                                let ref = ChartRef(song: item.song, index: item.index)
                                let queued = store.isQueued(ref)
                                Button(queued ? "移出待打" : "加入待打", systemImage: queued ? "minus.circle" : "plus.circle") {
                                    guard owner == store.ratingScope, store.isQueued(ref) == queued else { return }
                                    if store.setQueued(!queued, chart: ref, scope: owner, intent: .goal(goal.mode)) {
                                        toast.show(queued ? "已移出待打" : "已加入待打")
                                    } else {
                                        toast.show("未能更新待打", isError: true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
