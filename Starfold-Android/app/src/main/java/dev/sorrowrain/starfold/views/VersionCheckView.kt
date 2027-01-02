package dev.sorrowrain.starfold.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppDeferredScrollScaffold
import dev.sorrowrain.starfold.components.AppDropdownMenu
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppMenuCapsule
import dev.sorrowrain.starfold.components.AppOptionMenu
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.components.CheckDisplayMode
import dev.sorrowrain.starfold.components.ChecklistEmptyCatalog
import dev.sorrowrain.starfold.components.ChecklistList
import dev.sorrowrain.starfold.components.ChecklistStatsHeader
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.services.ChecklistProgress
import dev.sorrowrain.starfold.services.ChecklistProgress.Filter
import dev.sorrowrain.starfold.services.ChecklistProgress.PlateSelection
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.checklistInput
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
fun VersionCheckScreen(
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit,
    initialGoal: ChecklistGoal? = null
) {
    val store = LocalDataStore.current
    val catalogScope = rememberCoroutineScope()
    val toast = key(store.ratingScope) { rememberToastState() }
    var showPlateMenu by remember { mutableStateOf(false) }
    val tool = initialGoal == null
    var localScopeId by rememberSaveable(initialGoal) { mutableStateOf<String?>(null) }
    var localMode by rememberSaveable(initialGoal) { mutableStateOf(initialGoal?.mode ?: CheckDisplayMode.SSS) }
    var localSelection by rememberSaveable(initialGoal) { mutableStateOf(PlateSelection.PRIMARY) }
    var localFilter by rememberSaveable(initialGoal) { mutableStateOf(Filter.REMAINING) }
    val scopes = store.activePlateScopes
    fun currentScope(): PlateCheckScope {
        if (initialGoal == null) return PlateCheckScope.restore(store.activeVersionCheckScopeId, scopes)
        return scopes.firstOrNull { it.id == localScopeId }
            ?: initialGoal.resolve(scopes, store.serverRegion) ?: PlateCheckScope.fallback
    }
    fun currentMode(scope: PlateCheckScope): CheckDisplayMode {
        if (scope.goal == PlateCheckScope.Goal.CLEAR) return CheckDisplayMode.CLEAR
        val selected = if (tool) store.checklistDisplayMode else localMode
        return if (selected == CheckDisplayMode.CLEAR) CheckDisplayMode.SSS else selected
    }
    fun selectFilter(next: Filter) {
        if (tool) store.checklistOnlyUnfinished = next == Filter.REMAINING else localFilter = next
    }
    val activeScope = currentScope()
    val goal = ChecklistGoal(true, activeScope.id, currentMode(activeScope))
    LaunchedEffect(activeScope, tool) {
        if (tool && !activeScope.supportsRemaster && store.versionCheckDifficulty == DifficultyType.REMASTER) {
            store.versionCheckDifficulty = DifficultyType.MASTER
        }
    }

    val songs = store.songs
    val listState = rememberLazyListState()
    val revision = store.catalogRevision
    val region = store.serverRegion
    var scopeCache by remember(revision, region, activeScope) { mutableStateOf<ChecklistProgress.PlateCharts?>(null) }
    LaunchedEffect(revision, region, activeScope) {
        scopeCache = withContext(Dispatchers.Default) {
            ChecklistProgress.PlateCharts(activeScope, songs, allDifficulties = true)
        }
    }

    val choices = remember(activeScope, tool, scopeCache?.includesRemaster) {
        buildList {
            if (!tool && (scopeCache?.includesRemaster ?: activeScope.supportsRemaster)) add(PlateSelection.PRIMARY)
            add(PlateSelection.BASIC)
            add(PlateSelection.ADVANCED)
            add(PlateSelection.EXPERT)
            add(PlateSelection.MASTER)
            if (activeScope.supportsRemaster) add(PlateSelection.REMASTER)
            if (!tool) add(PlateSelection.ALL)
        }
    }
    val requested = if (tool) PlateSelection.single(store.versionCheckDifficulty) else localSelection
    val selection = if (requested in choices) requested else PlateSelection.MASTER
    val syncingEmptyCatalog = songs.isEmpty() && store.isSyncingSongs
    val loadingMessage = if (syncingEmptyCatalog) "正在同步${region.shortName}曲库…" else "正在整理谱面…"

    AppPageBackground {
        AppDeferredScrollScaffold(
            title = RatingShortcut.PLATE.title,
            onBack = onBack,
            scrollState = listState,
            data = scopeCache.takeUnless { store.isLoadingLocalData || syncingEmptyCatalog },
            loadingMessage = loadingMessage
        ) { innerPadding, state, cache ->
            val progress = remember(
                cache, goal, tool, selection, store.ratingScope, store.ratingRevision,
                store.recordsByKey, revision, store.ratingCatalogReady,
                store.isRestoringCachedRecords, store.ratingAvailable, store.activeIdentity?.lastSyncMode
            ) {
                ChecklistProgress.table(goal, store.checklistInput(tool), cache, selection, tool)
            }
            val stats = remember(progress) { progress.stats }
            val filter = progress.tableFilter(if (tool) {
                if (store.checklistOnlyUnfinished) Filter.REMAINING else Filter.ALL
            } else localFilter)
            val unit = if (selection.difficulty == null) "张" else "首"
            val countSummary = if (cache == null) loadingMessage else "共 ${progress.total} $unit"
            val footnote = if (!activeScope.hasJiangBadge && activeScope.goal == PlateCheckScope.Goal.STANDARD) {
                "真代无「将」牌，SSS 仅作统计"
            } else null
            val notes = listOfNotNull(footnote, progress.tableNote).joinToString("\n")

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
                                                if (tool) store.activeVersionCheckScopeId = item.id else {
                                                    localScopeId = item.id
                                                    localSelection = PlateSelection.PRIMARY
                                                    if (localFilter == Filter.RECENT) localFilter = Filter.REMAINING
                                                }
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
                                        text = goal.shortTitle(activeScope),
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
                                        text = goal.shortTitle(activeScope),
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
                        stats = stats, displayMode = goal.mode,
                        onDisplayModeChange = { next ->
                            if (activeScope.goal != PlateCheckScope.Goal.CLEAR) {
                                if (tool) store.checklistDisplayMode = next else localMode = next
                            }
                        },
                        filter = filter, onFilterChange = ::selectFilter, recentCount = progress.newlyCompleted,
                        canFilter = progress.canFilter, isClearGoal = activeScope.goal == PlateCheckScope.Goal.CLEAR,
                        showsProgressBar = true, footnote = notes,
                        goalButton = checklistGoalButton(
                            store, goal, hasCharts = cache?.hasPrimaryCharts == true, toast = toast, enabled = cache != null,
                            isCurrent = { currentScope() == activeScope && currentMode(activeScope) == goal.mode }
                        ),
                        extraTrailing = {
                            AppOptionMenu(
                                title = selection.title, options = choices, selected = selection, label = { it.title },
                                anchor = { open ->
                                    AppMenuCapsule(selection.title, tint = selection.difficulty?.color ?: AppTheme.accent, onClick = open)
                                }
                            ) { next ->
                                if (tool) store.versionCheckDifficulty = next.difficulty ?: DifficultyType.MASTER
                                else localSelection = next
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

                    else -> checklistRows(progress, goal, filter, region, gridLayout, toast,
                        onShowAll = { selectFilter(Filter.ALL) }, onOpenSong = onOpenSong, singleDifficulty = selection.difficulty)
                }
            }
        }
        StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}
