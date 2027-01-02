package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppCircleIconButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppSlider
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.CheckDisplayMode
import dev.sorrowrain.starfold.components.ChecklistEmptyCatalog
import dev.sorrowrain.starfold.components.ChecklistList
import dev.sorrowrain.starfold.components.ChecklistStatsHeader
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.services.ChecklistProgress
import dev.sorrowrain.starfold.services.ChecklistProgress.Filter
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.checklistInput
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlinx.coroutines.launch

@Composable
fun LevelCheckScreen(
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit,
    initialGoal: ChecklistGoal? = null,
    levelIndex: Int = 0
) {
    val store = LocalDataStore.current
    val catalogScope = rememberCoroutineScope()
    val toast = key(store.ratingScope) { rememberToastState() }
    var adjustingLevel by remember { mutableStateOf(false) }
    val tool = initialGoal == null
    var localIndex by rememberSaveable(initialGoal) { mutableIntStateOf(levelIndex) }
    var localMode by rememberSaveable(initialGoal) { mutableStateOf(initialGoal?.mode ?: CheckDisplayMode.SSS) }
    var localFilter by rememberSaveable(initialGoal) { mutableStateOf(Filter.REMAINING) }
    fun currentMode(): CheckDisplayMode {
        val selected = if (tool) store.checklistDisplayMode else localMode
        return if (selected == CheckDisplayMode.CLEAR) CheckDisplayMode.SSS else selected
    }
    fun currentIndex() = if (tool) store.lastLevelCheckIndex else localIndex
    fun selectFilter(next: Filter) {
        if (tool) store.checklistOnlyUnfinished = next == Filter.REMAINING else localFilter = next
    }

    val levels = remember { MaimaiConstants.allLevels.drop(1) }
    val committedIndex = currentIndex()
    val selectedLevel = levels.getOrElse(committedIndex.coerceIn(0, max(0, levels.lastIndex))) { "1" }
    val goal = ChecklistGoal(false, selectedLevel, currentMode())
    val progress = remember(
        goal, tool, store.ratingScope, store.ratingRevision, store.catalogRevision,
        store.recordsByKey, store.levelCheckBuckets, store.ratingCatalogReady,
        store.isRestoringCachedRecords, store.ratingAvailable, store.activeIdentity?.lastSyncMode
    ) {
        ChecklistProgress.table(goal, store.checklistInput(tool), tool = tool)
    }
    val stats = remember(progress) { progress.stats }
    val filter = progress.tableFilter(if (tool) {
        if (store.checklistOnlyUnfinished) Filter.REMAINING else Filter.ALL
    } else localFilter)

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = RatingShortcut.LEVEL.title,
                    onBack = onBack
                )
            },
            containerColor = Color.Transparent
        ) { innerPadding ->
            ChecklistList(modifier = Modifier.padding(innerPadding)) { gridLayout ->
                // 1. Level Stepper + Slider Card
                item(key = "level_selector_card") {
                    LevelSelectorCard(levels, committedIndex, onCommit = {
                        if (tool) store.lastLevelCheckIndex = it else localIndex = it
                    }) { adjustingLevel = it }
                }

                // 2. Completion Stats Header
                item(key = "level_stats_header") {
                    ChecklistStatsHeader(
                        stats = stats,
                        displayMode = goal.mode,
                        onDisplayModeChange = { if (tool) store.checklistDisplayMode = it else localMode = it },
                        filter = filter, onFilterChange = ::selectFilter, recentCount = progress.newlyCompleted,
                        canFilter = progress.canFilter, footnote = progress.tableNote,
                        goalButton = checklistGoalButton(
                            store, goal, hasCharts = progress.total > 0, toast = toast, enabled = !adjustingLevel,
                            isCurrent = { !adjustingLevel && currentIndex() == committedIndex && currentMode() == goal.mode }
                        ),
                        modifier = Modifier.padding(bottom = AppTheme.cardSpacing)
                    )
                }

                // 3. Syncing / Empty / Flattened Lazy Chart Rows
                when {
                    store.songs.isEmpty() && (store.isLoadingLocalData || store.isSyncingSongs) -> {
                        item(key = "level_syncing_state") {
                            AppLoadingState(message = "正在同步${store.serverRegion.shortName}曲库…")
                        }
                    }

                    store.songs.isEmpty() -> {
                        item(key = "level_empty_catalog") {
                            ChecklistEmptyCatalog(region = store.serverRegion.shortName) {
                                catalogScope.launch { store.refreshCatalog(force = true) }
                            }
                        }
                    }

                    else -> checklistRows(progress, goal, filter, store.serverRegion, gridLayout, toast,
                        onShowAll = { selectFilter(Filter.ALL) }, onOpenSong = onOpenSong)
                }
            }
        }
        StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

@Composable
private fun LevelSelectorCard(
    levels: List<String>, committedIndex: Int, onCommit: (Int) -> Unit, onAdjusting: (Boolean) -> Unit
) {
    val store = LocalDataStore.current
    val currentCommit by rememberUpdatedState(onCommit)
    val latestIndex by rememberUpdatedState(committedIndex)
    var sliderLevelIndex by remember { mutableIntStateOf(committedIndex.coerceIn(0, max(0, levels.lastIndex))) }

    LaunchedEffect(committedIndex) {
        sliderLevelIndex = committedIndex.coerceIn(0, max(0, levels.lastIndex))
    }
    DisposableEffect(Unit) {
        onDispose {
            if (sliderLevelIndex != latestIndex) currentCommit(sliderLevelIndex)
            onAdjusting(false)
        }
    }
    LaunchedEffect(sliderLevelIndex) {
        if (sliderLevelIndex == latestIndex) return@LaunchedEffect
        delay(120L)
        if (sliderLevelIndex != latestIndex) currentCommit(sliderLevelIndex)
    }

    val currentLevelIndex = sliderLevelIndex.coerceIn(0, max(0, levels.lastIndex))
    val selectedLevel = levels.getOrElse(currentLevelIndex) { "1" }

    val totalChartCount = store.levelCheckBuckets[selectedLevel].orEmpty().sumOf { it.items.size }

    AppCard(
        modifier = Modifier.padding(bottom = AppTheme.cardSpacing),
        padding = AppTheme.cardPadding
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppCircleIconButton(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "上一个等级",
                    enabled = currentLevelIndex > 0,
                    onClick = {
                        if (currentLevelIndex > 0) {
                            val next = currentLevelIndex - 1
                            sliderLevelIndex = next
                            onCommit(next)
                        }
                    }
                )

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "LEVEL $selectedLevel",
                        style = AppTheme.AppTypography.sectionMetric,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "共 $totalChartCount 张谱面",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AppCircleIconButton(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "下一个等级",
                    enabled = currentLevelIndex < levels.lastIndex,
                    onClick = {
                        if (currentLevelIndex < levels.lastIndex) {
                            val next = currentLevelIndex + 1
                            sliderLevelIndex = next
                            onCommit(next)
                        }
                    }
                )
            }

            if (levels.size > 1) {
                AppSlider(
                    value = currentLevelIndex,
                    onValueChange = { next ->
                        onAdjusting(true)
                        sliderLevelIndex = next
                    },
                    onValueChangeFinished = {
                        if (sliderLevelIndex != committedIndex) onCommit(sliderLevelIndex)
                        onAdjusting(false)
                    },
                    valueRange = 0..levels.lastIndex
                )
            }
        }
    }
}
