package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppDropdownMenu
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ChecklistGoalButton
import dev.sorrowrain.starfold.components.ChecklistGridLayout
import dev.sorrowrain.starfold.components.ChecklistSongTile
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.components.checklistSongGrid
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.trackedChecklist
import dev.sorrowrain.starfold.models.withChecklist
import dev.sorrowrain.starfold.services.ChecklistProgress
import dev.sorrowrain.starfold.services.ChecklistProgress.Filter
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme

/** Use the committed selection before filtering. A promoted preview keeps its original saved ID. */
internal fun checklistGoalButton(
    store: DataStore, goal: ChecklistGoal, hasCharts: Boolean, toast: ToastState,
    enabled: Boolean = true, isCurrent: () -> Boolean
): (@Composable () -> Unit)? {
    if (!store.ratingAvailable) return null
    val owner = store.ratingScope
    val catalog = store.catalogRevision
    val revision = store.ratingRevision
    val scopes = store.activePlateScopes
    val region = store.serverRegion
    val plate = goal.resolve(scopes, region)
    val current = if (plate == null) goal else goal.copy(key = plate.id)
    val saved = store.ratingBoard.trackedChecklist(current, scopes, region)
    val supported = if (goal.isPlate) plate != null && goal.supports(plate) else goal.mode != CheckDisplayMode.CLEAR
    if (saved == null && (!store.ratingCanSetGoals || !supported || !hasCharts)) return null

    val target = saved ?: goal
    val shouldSave = saved == null
    return {
        ChecklistGoalButton(title = target.actionTitle(plate), isSaved = !shouldSave, enabled = enabled) {
            if (enabled && store.ratingScope == owner && store.ratingAvailable &&
                store.catalogRevision == catalog && store.ratingRevision == revision &&
                (!shouldSave || store.ratingCanSetGoals) && isCurrent() &&
                store.ratingBoard.trackedChecklist(current, scopes, region) == saved
            ) {
                store.updateRatingBoard { it.withChecklist(target, tracked = shouldSave) }
                val board = store.ratingBoard
                if (board.checklists.contains(target) == shouldSave) {
                    toast.show(target.changeMessage(plate, isSaved = shouldSave, layout = board.layout))
                } else {
                    toast.show("未能更新目标", isError = true)
                }
            }
        }
    }
}

private val openedGoalSaver = listSaver<ChecklistGoal?, Any>(
    save = { goal -> goal?.let { listOf(it.isPlate, it.key, it.mode.name) }.orEmpty() },
    restore = { values ->
        if (values.size == 3) ChecklistGoal(values[0] as Boolean, values[1] as String,
            CheckDisplayMode.valueOf(values[2] as String)) else null
    }
)

/** Resolve the saved identity once. The existing tools own all temporary selections and the scroll position. */
@Composable
fun ChecklistGoalScreen(goalID: String, scope: String, onBack: () -> Unit, onOpenSong: (String, Int?) -> Unit) {
    val store = LocalDataStore.current
    val active = store.ratingAvailable && store.ratingScope == scope
    val saved = if (active) store.ratingBoard.checklists.firstOrNull { it.id == goalID } else null
    var opened by rememberSaveable(goalID, scope, active, stateSaver = openedGoalSaver) { mutableStateOf(saved) }
    LaunchedEffect(saved) { if (saved != null) opened = saved }
    val goal = saved ?: opened?.takeIf { active && it.id == goalID }
    val plate = goal?.resolve(store.activePlateScopes, store.serverRegion)
    val levelIndex = goal?.levelIndex
    val loading = store.isLoadingLocalData || store.isRestoringCachedRecords
    if (!loading && goal != null) {
        if (plate != null && goal.supports(plate)) {
            VersionCheckScreen(onBack, onOpenSong, initialGoal = goal)
            return
        }
        if (levelIndex != null) {
            LevelCheckScreen(onBack, onOpenSong, initialGoal = goal, levelIndex = levelIndex)
            return
        }
    }
    val toast = rememberToastState()
    val title = when (goal?.isPlate) {
        true -> RatingShortcut.PLATE.title
        false -> RatingShortcut.LEVEL.title
        null -> "进度详情"
    }
    AppPageBackground {
        Scaffold(topBar = { AppTopBar(title = title, onBack = onBack) }, containerColor = Color.Transparent) { padding ->
            when {
                loading -> AppLoadingState(message = "正在读取成绩…", modifier = Modifier.padding(padding))
                goal == null -> AppEmptyState(
                    icon = Icons.Rounded.SearchOff, title = "无法查看进度",
                    description = "目标已移除，或档案、区服已切换。", modifier = Modifier.padding(padding)
                )
                else -> AppEmptyState(
                    icon = Icons.Rounded.SearchOff, title = goal.actionTitle(plate),
                    description = if (saved == null) "已移除目标。" else "当前曲库没有对应的目标，仍可移除。",
                    modifier = Modifier.padding(padding),
                    action = checklistGoalButton(store, goal, hasCharts = false, toast = toast) {
                        store.ratingScope == scope && goal.id == goalID
                    }
                )
            }
        }
        StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

/** The same grid handles a single color, mixed plate ranges and all charts at a display level. */
internal fun LazyListScope.checklistRows(
    progress: ChecklistProgress, goal: ChecklistGoal, filter: Filter, region: MaimaiConstants.ServerRegion,
    layout: ChecklistGridLayout, toast: ToastState, onShowAll: () -> Unit, onOpenSong: (String, Int?) -> Unit,
    singleDifficulty: DifficultyType? = null
) {
    val groups = progress.groups(filter)
    if (groups.isEmpty()) {
        item(key = "no_visible_charts") {
            val recent = filter == Filter.RECENT
            val complete = !recent && progress.isComplete
            val pending = progress.unknown > 0
            AppEmptyState(
                icon = if (complete) Icons.Rounded.CheckCircle else Icons.Rounded.SearchOff,
                title = when {
                    recent -> "暂无新达成"
                    complete -> "已全部达成 ${goal.mode.title}"
                    pending -> "还有谱面待确认"
                    else -> "暂无匹配曲目"
                },
                description = when {
                    recent -> "同步成绩后，可在这里查看新达成的谱面。"
                    complete -> "当前筛选下全部谱面均已达成该目标"
                    pending -> "待确认的谱面尚未计入达成数。"
                    else -> "当前范围没有匹配谱面，请尝试其他选项"
                },
                action = if (filter != Filter.ALL) {
                    { AppPrimaryButton(title = "显示全部曲目", onClick = onShowAll) }
                } else null
            )
        }
    }
    groups.forEachIndexed { index, group ->
        checklistSongGrid(
            sectionKey = "check:${goal.key}:${group.id}", title = group.title, layout = layout,
            items = group.items, itemKey = { it.id },
            spaceAfter = if (index == groups.lastIndex) 0.dp else AppTheme.cardSpacing,
            trailing = {
                if (singleDifficulty != null) AppCapsuleLabel("${group.items.size} 首", tint = singleDifficulty.color, isNeutral = false)
                else AppCapsuleLabel("${group.items.size} 张")
            }
        ) { item, tileSize ->
            val store = LocalDataStore.current
            val owner = store.ratingScope
            val ref = ChartRef(item.song, item.index)
            val canQueue = store.ratingAvailable && !store.isRestoringCachedRecords
            var menu by remember(owner, ref, canQueue) { mutableStateOf(false) }
            Box {
                ChecklistSongTile(
                    song = item.song, record = item.record, difficulty = DifficultyType.from(item.song.basicInfo.genre, item.index),
                    displayMode = goal.mode, showTypeBadge = !goal.isPlate, region = region, tileSize = tileSize,
                    isUnknown = item.isUnknown,
                    onLongClickLabel = if (canQueue) "管理待打" else null,
                    onLongClick = if (canQueue) ({ menu = true }) else null,
                    onClick = { onOpenSong(item.song.id, item.index) }
                )
                if (menu) {
                    val queued = store.isQueued(ref)
                    AppDropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(if (queued) "移出待打" else "加入待打") }, onClick = {
                            menu = false
                            if (owner == store.ratingScope && store.isQueued(ref) == queued) {
                                if (store.setQueued(!queued, ref, owner, PlayIntent.goal(goal.mode))) {
                                    toast.show(if (queued) "已移出待打" else "已加入待打")
                                } else toast.show("未能更新待打", isError = true)
                            }
                        })
                    }
                }
            }
        }
    }
}
