package dev.sorrowrain.maimaidata.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppDeferredScrollScaffold
import dev.sorrowrain.maimaidata.components.AppDropdownMenu
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppLoadingState
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppMenuCapsule
import dev.sorrowrain.maimaidata.components.shouldStackHeader
import dev.sorrowrain.maimaidata.components.CheckDisplayMode
import dev.sorrowrain.maimaidata.components.ChecklistEmptyCatalog
import dev.sorrowrain.maimaidata.components.ChecklistList
import dev.sorrowrain.maimaidata.components.checklistSongGrid
import dev.sorrowrain.maimaidata.components.ChecklistSongTile
import dev.sorrowrain.maimaidata.components.ChecklistStatsHeader
import dev.sorrowrain.maimaidata.models.ChecklistStats
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.PlateCheckScope
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private data class PlateLevelGroup(
    val level: String,
    val songs: List<SongData>
)

private data class PlateScopeCache(
    val songsByDifficulty: Map<DifficultyType, List<SongData>>,
    val groupedByDifficulty: Map<DifficultyType, List<PlateLevelGroup>>
)

@Composable
fun VersionCheckScreen(
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val catalogScope = rememberCoroutineScope()
    var showPlateMenu by remember { mutableStateOf(false) }
    var showDifficultyMenu by remember { mutableStateOf(false) }

    val scopes = store.activePlateScopes

    val savedScopeId = store.activeVersionCheckScopeId
    val activeScope = remember(scopes, savedScopeId) {
        PlateCheckScope.restore(savedScopeId, scopes)
    }

    val availableDifficulties = remember(activeScope.supportsRemaster) {
        if (activeScope.supportsRemaster) {
            listOf(
                DifficultyType.BASIC,
                DifficultyType.ADVANCED,
                DifficultyType.EXPERT,
                DifficultyType.MASTER,
                DifficultyType.REMASTER
            )
        } else {
            listOf(
                DifficultyType.BASIC,
                DifficultyType.ADVANCED,
                DifficultyType.EXPERT,
                DifficultyType.MASTER
            )
        }
    }

    val effectiveDifficulty = if (store.versionCheckDifficulty in availableDifficulties) {
        store.versionCheckDifficulty
    } else {
        DifficultyType.MASTER
    }

    LaunchedEffect(availableDifficulties) {
        if (store.versionCheckDifficulty !in availableDifficulties) {
            store.versionCheckDifficulty = DifficultyType.MASTER
        }
    }

    val effectiveMode = if (activeScope.goal == PlateCheckScope.Goal.CLEAR) {
        CheckDisplayMode.CLEAR
    } else if (store.checklistDisplayMode == CheckDisplayMode.CLEAR) {
        CheckDisplayMode.SSS
    } else {
        store.checklistDisplayMode
    }

    val songs = store.songs
    val listState = rememberLazyListState()
    val revision = store.catalogRevision
    val region = store.serverRegion
    var scopeCache by remember(revision, region, activeScope) { mutableStateOf<PlateScopeCache?>(null) }
    LaunchedEffect(revision, region, activeScope) {
        scopeCache = withContext(Dispatchers.Default) {
            val songsByDiff = HashMap<DifficultyType, List<SongData>>(availableDifficulties.size)
            val groupedByDiff = HashMap<DifficultyType, List<PlateLevelGroup>>(availableDifficulties.size)

            for (diff in availableDifficulties) {
                ensureActive()
                val idx = diff.rawValue
                val filtered = songs.filter { activeScope.contains(it, diff) }
                val sorted = filtered.sortedByDescending { it.ds.getOrElse(idx) { 0.0 } }
                songsByDiff[diff] = sorted

                val byLevel = sorted.groupBy { it.level.getOrElse(idx) { "?" } }
                groupedByDiff[diff] = byLevel.keys
                    .sortedByDescending(MaimaiConstants::levelSortOrder)
                    .map { level ->
                        PlateLevelGroup(
                            level = level,
                            songs = byLevel[level].orEmpty()
                        )
                    }
            }

            PlateScopeCache(
                songsByDifficulty = songsByDiff,
                groupedByDifficulty = groupedByDiff
            )
        }
    }

    val diffIdx = effectiveDifficulty.rawValue
    val diffTint = effectiveDifficulty.color
    val syncingEmptyCatalog = songs.isEmpty() && store.isSyncingSongs
    val loadingMessage = if (syncingEmptyCatalog) "正在同步${region.shortName}曲库…" else "正在整理谱面…"

    AppPageBackground {
        AppDeferredScrollScaffold(
            title = "牌子进度表",
            onBack = onBack,
            scrollState = listState,
            data = scopeCache.takeUnless { store.isLoadingLocalData || syncingEmptyCatalog },
            loadingMessage = loadingMessage
        ) { innerPadding, state, cache ->
            val activeSongs = cache?.songsByDifficulty?.getValue(effectiveDifficulty).orEmpty()
            val activeGroups = cache?.groupedByDifficulty?.getValue(effectiveDifficulty).orEmpty()

            val activeStats = remember(activeSongs, store.records, diffIdx) {
                val matched = activeSongs.mapNotNull { store.record(it.numericId, diffIdx) }
                ChecklistStats(
                    records = matched,
                    totalCount = activeSongs.size
                )
            }

            val visibleGroups = remember(activeGroups, store.checklistOnlyUnfinished, effectiveMode, store.records, diffIdx) {
                if (!store.checklistOnlyUnfinished) {
                    activeGroups
                } else {
                    activeGroups.mapNotNull { group ->
                        val remaining = group.songs.filter { song ->
                            !effectiveMode.isCompleted(store.record(song.numericId, diffIdx))
                        }
                        if (remaining.isEmpty()) null else PlateLevelGroup(group.level, remaining)
                    }
                }
            }

            val countSummary = if (cache == null) loadingMessage else "共 ${activeSongs.size} 首"
            val footnoteText = if (!activeScope.hasJiangBadge && activeScope.goal == PlateCheckScope.Goal.STANDARD) {
                "真代无「将」牌，SSS 仅作统计"
            } else {
                null
            }

            ChecklistList(modifier = Modifier.padding(innerPadding), state = state) { gridLayout ->
                // 1. Plate Scope Card (single-row balanced layout, stacks at large font scale)
                item(key = "plate_scope_header") {
                    val isLargeFont = shouldStackHeader(LocalDensity.current.fontScale)
                    val versionResId = MaimaiConstants.drawableResId(activeScope.versionAsset)

                    AppCard(
                        modifier = Modifier.padding(bottom = AppTheme.cardSpacing),
                        padding = AppTheme.cardPadding
                    ) {
                        val plateMenuButton: @Composable () -> Unit = {
                            Box {
                                AppMenuCapsule(
                                    title = "切换牌子",
                                    onClick = { showPlateMenu = true }
                                )

                                AppDropdownMenu(
                                    expanded = showPlateMenu,
                                    onDismissRequest = { showPlateMenu = false },
                                    modifier = Modifier.heightIn(max = 380.dp)
                                ) {
                                    scopes.forEach { item ->
                                        val isSelected = item.id == activeScope.id
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = item.title,
                                                    style = AppTheme.AppTypography.body,
                                                    color = if (isSelected) {
                                                        AppTheme.accentText
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    }
                                                )
                                            },
                                            trailingIcon = if (isSelected) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = AppTheme.accentText,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                            onClick = {
                                                store.activeVersionCheckScopeId = item.id
                                                showPlateMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (isLargeFont) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                                ) {
                                    Box(
                                        modifier = Modifier.size(width = 76.dp, height = 34.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (versionResId != null) {
                                            Image(
                                                painter = painterResource(versionResId),
                                                contentDescription = activeScope.title,
                                                contentScale = ContentScale.Fit,
                                                alignment = Alignment.CenterStart,
                                                modifier = Modifier.size(width = 76.dp, height = 34.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    plateMenuButton()
                                }

                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = activeScope.title,
                                        style = AppTheme.AppTypography.rowTitle,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = countSummary,
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                            ) {
                                Box(
                                    modifier = Modifier.size(width = 76.dp, height = 34.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (versionResId != null) {
                                        Image(
                                            painter = painterResource(versionResId),
                                            contentDescription = activeScope.title,
                                            contentScale = ContentScale.Fit,
                                            alignment = Alignment.Center,
                                            modifier = Modifier.size(width = 76.dp, height = 34.dp)
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = activeScope.title,
                                        style = AppTheme.AppTypography.rowTitle,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = countSummary,
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }

                                plateMenuButton()
                            }
                        }
                    }
                }

                // 2. Completion Stats + Difficulty Switcher
                item(key = "plate_stats_header") {
                    ChecklistStatsHeader(
                        modifier = Modifier.padding(bottom = AppTheme.cardSpacing),
                        stats = activeStats,
                        displayMode = effectiveMode,
                        onDisplayModeChange = { next ->
                            if (activeScope.goal != PlateCheckScope.Goal.CLEAR) {
                                store.checklistDisplayMode = next
                            }
                        },
                        onlyUnfinished = store.checklistOnlyUnfinished,
                        onOnlyUnfinishedChange = { store.checklistOnlyUnfinished = it },
                        isClearGoal = activeScope.goal == PlateCheckScope.Goal.CLEAR,
                        showsHeroProgress = true,
                        footnote = footnoteText,
                        extraTrailing = {
                            Box {
                                AppMenuCapsule(
                                    title = effectiveDifficulty.shortName,
                                    tint = diffTint,
                                    onClick = { showDifficultyMenu = true }
                                )

                                AppDropdownMenu(
                                    expanded = showDifficultyMenu,
                                    onDismissRequest = { showDifficultyMenu = false }
                                ) {
                                    availableDifficulties.forEach { diff ->
                                        val isSelected = diff == effectiveDifficulty
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = diff.shortName,
                                                    style = AppTheme.AppTypography.body,
                                                    color = if (isSelected) {
                                                        AppTheme.accentText
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    }
                                                )
                                            },
                                            trailingIcon = if (isSelected) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = AppTheme.accentText,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                            onClick = {
                                                store.versionCheckDifficulty = diff
                                                showDifficultyMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    )
                }

                // 3. Loading / Empty / Level-Grouped Song Grids
                when {
                    cache == null -> {
                        item(key = "plate_loading") { AppLoadingState(message = loadingMessage) }
                    }

                    songs.isEmpty() -> {
                        item(key = "plate_empty_catalog") {
                            ChecklistEmptyCatalog(region = store.serverRegion.shortName) {
                                catalogScope.launch { store.refreshCatalog(force = true) }
                            }
                        }
                    }

                    visibleGroups.isEmpty() -> {
                        item(key = "no_visible_charts") {
                            val hasCharts = activeGroups.isNotEmpty()
                            AppEmptyState(
                                icon = if (hasCharts) Icons.Rounded.CheckCircle else Icons.Rounded.SearchOff,
                                title = if (hasCharts) "已全部达成 ${effectiveMode.title}" else "暂无匹配曲目",
                                description = if (hasCharts) "当前筛选下全部谱面均已达成该目标" else "当前牌子没有匹配谱面，请尝试其他选项",
                                action = if (store.checklistOnlyUnfinished) {
                                    { AppPrimaryButton(title = "显示全部曲目", onClick = { store.checklistOnlyUnfinished = false }) }
                                } else null
                            )
                        }
                    }

                    else -> visibleGroups.forEachIndexed { index, group ->
                        checklistSongGrid(
                            sectionKey = "plate:${activeScope.id}:$diffIdx:${group.level}",
                            title = "Level ${group.level}",
                            layout = gridLayout,
                            items = group.songs,
                            itemKey = { it.id },
                            spaceAfter = if (index == visibleGroups.lastIndex) 0.dp else AppTheme.cardSpacing,
                            trailing = {
                                AppCapsuleLabel(text = "${group.songs.size} 首", tint = diffTint, isNeutral = false)
                            }
                        ) { song, tileSize ->
                            ChecklistSongTile(
                                song = song,
                                record = store.record(song.numericId, diffIdx),
                                difficulty = effectiveDifficulty,
                                displayMode = effectiveMode,
                                region = store.serverRegion,
                                tileSize = tileSize,
                                onClick = { onOpenSong(song.id, diffIdx) }
                            )
                        }
                    }
                }
            }
        }
    }
}
