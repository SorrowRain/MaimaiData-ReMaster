package dev.sorrowrain.maimaidata.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppCircleIconButton
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppLoadingState
import dev.sorrowrain.maimaidata.components.AppSlider
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CheckDisplayMode
import dev.sorrowrain.maimaidata.components.ChecklistSongTile
import dev.sorrowrain.maimaidata.components.ChecklistEmptyCatalog
import dev.sorrowrain.maimaidata.components.ChecklistList
import dev.sorrowrain.maimaidata.components.checklistSongGrid
import dev.sorrowrain.maimaidata.components.ChecklistStatsHeader
import dev.sorrowrain.maimaidata.models.ChecklistStats
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.services.LevelCheckDSBucket
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
fun LevelCheckScreen(
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val catalogScope = rememberCoroutineScope()
    val effectiveDisplayMode = if (store.checklistDisplayMode == CheckDisplayMode.CLEAR) {
        CheckDisplayMode.SSS
    } else {
        store.checklistDisplayMode
    }

    val levels = remember { MaimaiConstants.allLevels.drop(1) }
    // Keep per-drag state in the selector so expensive matching and grouping only
    // observe the committed level and never run for every slider tick.
    val selectedLevel = levels.getOrElse(store.lastLevelCheckIndex.coerceIn(0, max(0, levels.lastIndex))) { "1" }
    val dsGroups = store.levelCheckBuckets[selectedLevel].orEmpty()
    val totalChartCount = remember(dsGroups) {
        dsGroups.sumOf { it.items.size }
    }

    val stats = remember(dsGroups, totalChartCount, store.records) {
        val matched = dsGroups
            .asSequence()
            .flatMap { it.items.asSequence() }
            .mapNotNull { item -> store.record(item.song.numericId, item.chart.index) }
            .toList()
        ChecklistStats(records = matched, totalCount = totalChartCount)
    }

    val visibleGroups = remember(dsGroups, store.checklistOnlyUnfinished, effectiveDisplayMode, store.records) {
        if (!store.checklistOnlyUnfinished) {
            dsGroups
        } else {
            dsGroups.mapNotNull { group ->
                val remaining = group.items.filter { item ->
                    !effectiveDisplayMode.isCompleted(
                        store.record(item.song.numericId, item.chart.index)
                    )
                }
                if (remaining.isEmpty()) null else LevelCheckDSBucket(ds = group.ds, items = remaining)
            }
        }
    }

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "等级进度表",
                    onBack = onBack
                )
            },
            containerColor = Color.Transparent
        ) { innerPadding ->
            ChecklistList(modifier = Modifier.padding(innerPadding)) { gridLayout ->
                // 1. Level Stepper + Slider Card
                item(key = "level_selector_card") {
                    LevelSelectorCard(levels)
                }

                // 2. Completion Stats Header
                item(key = "level_stats_header") {
                    ChecklistStatsHeader(
                        stats = stats,
                        displayMode = effectiveDisplayMode,
                        onDisplayModeChange = { store.checklistDisplayMode = it },
                        onlyUnfinished = store.checklistOnlyUnfinished,
                        onOnlyUnfinishedChange = { store.checklistOnlyUnfinished = it },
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

                    visibleGroups.isEmpty() -> {
                        item(key = "no_visible_charts") {
                            val hasCharts = totalChartCount > 0
                            AppEmptyState(
                                icon = if (hasCharts) Icons.Rounded.CheckCircle else Icons.Rounded.SearchOff,
                                title = if (hasCharts) "已全部达成 ${effectiveDisplayMode.title}" else "暂无匹配曲目",
                                description = if (hasCharts) "本等级全部谱面均已达成该目标" else "本等级没有匹配谱面，请尝试其他选项",
                                action = if (store.checklistOnlyUnfinished) {
                                    { AppPrimaryButton(title = "显示全部曲目", onClick = { store.checklistOnlyUnfinished = false }) }
                                } else null
                            )
                        }
                    }

                    else -> visibleGroups.forEachIndexed { index, group ->
                        checklistSongGrid(
                            sectionKey = "level:${selectedLevel}:${(group.ds * 10).roundToInt()}",
                            title = String.format(Locale.US, "定数 %.1f", group.ds),
                            layout = gridLayout,
                            items = group.items,
                            itemKey = { it.id },
                            spaceAfter = if (index == visibleGroups.lastIndex) 0.dp else AppTheme.cardSpacing,
                            trailing = { AppCapsuleLabel(text = "${group.items.size} 张") }
                        ) { item, tileSize ->
                            ChecklistSongTile(
                                song = item.song,
                                record = store.record(item.song.numericId, item.chart.index),
                                difficulty = item.chart.difficulty,
                                displayMode = effectiveDisplayMode,
                                showTypeBadge = true,
                                region = store.serverRegion,
                                tileSize = tileSize,
                                onClick = { onOpenSong(item.song.id, item.chart.index) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LevelSelectorCard(levels: List<String>) {
    val store = LocalDataStore.current
    var sliderLevelIndex by remember {
        mutableIntStateOf(store.lastLevelCheckIndex.coerceIn(0, max(0, levels.lastIndex)))
    }

    LaunchedEffect(store.lastLevelCheckIndex) {
        val clamped = store.lastLevelCheckIndex.coerceIn(0, max(0, levels.lastIndex))
        if (sliderLevelIndex != clamped) {
            sliderLevelIndex = clamped
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (sliderLevelIndex != store.lastLevelCheckIndex) store.lastLevelCheckIndex = sliderLevelIndex
        }
    }

    LaunchedEffect(sliderLevelIndex) {
        if (sliderLevelIndex == store.lastLevelCheckIndex) return@LaunchedEffect
        delay(120L)
        if (sliderLevelIndex != store.lastLevelCheckIndex) {
            store.lastLevelCheckIndex = sliderLevelIndex
        }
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
                            store.lastLevelCheckIndex = next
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
                            store.lastLevelCheckIndex = next
                        }
                    }
                )
            }

            if (levels.size > 1) {
                AppSlider(
                    value = currentLevelIndex,
                    onValueChange = { next ->
                        sliderLevelIndex = next
                    },
                    onValueChangeFinished = {
                        if (sliderLevelIndex != store.lastLevelCheckIndex) {
                            store.lastLevelCheckIndex = sliderLevelIndex
                        }
                    },
                    valueRange = 0..levels.lastIndex
                )
            }
        }
    }
}
