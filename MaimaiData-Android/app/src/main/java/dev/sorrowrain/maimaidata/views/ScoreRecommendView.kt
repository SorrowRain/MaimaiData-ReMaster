package dev.sorrowrain.maimaidata.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppDeferredScrollScaffold
import dev.sorrowrain.maimaidata.components.AppDropdownMenu
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppLoadingState
import dev.sorrowrain.maimaidata.components.AppMenuCapsule
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSegmentedControl
import dev.sorrowrain.maimaidata.components.AppSegmentedPager
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.ChartTypeBadge
import dev.sorrowrain.maimaidata.components.DifficultyLevelBadge
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.ToastState
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.Best50Summary
import dev.sorrowrain.maimaidata.services.CoverImageView
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.services.RecommendBucket
import dev.sorrowrain.maimaidata.services.RecommendPlanStatus
import dev.sorrowrain.maimaidata.services.RecommendPlayFilter
import dev.sorrowrain.maimaidata.services.RecommendTarget
import dev.sorrowrain.maimaidata.services.RecommendTier
import dev.sorrowrain.maimaidata.services.ScoreRecommendation
import dev.sorrowrain.maimaidata.services.ScoreRecommender
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppSurfaceLevel
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalSurfaceLevel
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Shared bucket/target session between Level 1 （规划清单） and Level 2
 * （系统推荐） so switching screens (and pushing a song detail on top)
 * never resets the player's selection. Hoisted in `MainTabView`.
 */
class ScoreRecommendSessionState {
    var bucket by mutableStateOf(RecommendBucket.B35)
    var target by mutableStateOf(RecommendTarget.SSS)
    var didResolveDefaultTarget by mutableStateOf(false)
}

private val scoreRecommendSessionSaver = listSaver<ScoreRecommendSessionState, Any>(
    save = { listOf(it.bucket.name, it.target.name, it.didResolveDefaultTarget) },
    restore = { saved ->
        ScoreRecommendSessionState().apply {
            bucket = RecommendBucket.valueOf(saved[0] as String)
            target = RecommendTarget.valueOf(saved[1] as String)
            didResolveDefaultTarget = saved[2] as Boolean
        }
    }
)

@Composable
fun rememberScoreRecommendSessionState(): ScoreRecommendSessionState =
    rememberSaveable(saver = scoreRecommendSessionSaver) { ScoreRecommendSessionState() }

// MARK: - Level 1: wishlist （规划清单）

/**
 * Level 1 of the score-pushing workbench: the player's own plan list
 * （规划清单）, paired with a top entry card into Level 2 （系统推荐）.
 * 1:1 with iOS `ScoreRecommendView`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScoreRecommendScreen(
    session: ScoreRecommendSessionState,
    onBack: () -> Unit,
    onNavigateDiscovery: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()
    var showExcludedSheet by remember { mutableStateOf(false) }

    val bucket = session.bucket
    val target = session.target

    LaunchedEffect(Unit) {
        if (!session.didResolveDefaultTarget) {
            session.target = ScoreRecommender.defaultTarget(store.best50Summary)
            session.didResolveDefaultTarget = true
        }
    }

    AppPageBackground {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    AppTopBar(
                        title = "推分规划",
                        onBack = onBack,
                        actions = {
                            if (store.recommendExcludedKeys.isNotEmpty()) {
                                IconButton(onClick = { showExcludedSheet = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.VisibilityOff,
                                        contentDescription = "打开排除列表，共 ${store.recommendExcludedKeys.size} 首"
                                    )
                                }
                            }
                        }
                    )
                },
                containerColor = Color.Transparent
            ) { innerPadding ->
                if (store.activeIdentity == null || store.records.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.Center
                    ) {
                        AppEmptyState(
                            icon = Icons.Rounded.AutoAwesome,
                            title = "暂无成绩数据",
                            description = "绑定并同步成绩档案后即可使用推分规划"
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = AppTheme.Space.m),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                    ) {
                        AppSegmentedPager(
                            pages = RecommendBucket.entries,
                            selectedIndex = if (bucket == RecommendBucket.B35) 0 else 1,
                            onSelect = { index ->
                                session.bucket = if (index == 0) RecommendBucket.B35 else RecommendBucket.B15
                            },
                            title = { it.title },
                            horizontalPadding = AppTheme.pagePadding
                        ) { pageBucket ->
                            val pageEntries = remember(
                                store.recommendPinnedKeys,
                                store.songsById,
                                store.recordsByKey,
                                store.best50Summary,
                                store.serverRegion,
                                pageBucket,
                                target
                            ) {
                                ScoreRecommender.resolvePinnedEntries(
                                    pinnedKeys = store.recommendPinnedKeys,
                                    songsById = store.songsById,
                                    recordsByKey = store.recordsByKey,
                                    best50 = store.best50Summary,
                                    region = store.serverRegion,
                                    bucket = pageBucket,
                                    targetAchievement = target
                                )
                            }
                            val pageSubtitle = if (pageEntries.isEmpty()) {
                                recommendBucketSummary(pageBucket, store.best50Summary)
                            } else {
                                val unreached = pageEntries.filter { !it.isReachedTarget }
                                if (unreached.isEmpty()) {
                                    "共 ${pageEntries.size} 首 · 均已达标"
                                } else {
                                    val totalGain = unreached.sumOf { maxOf(0, it.deltaRa) }
                                    "共 ${pageEntries.size} 首 · 预计 +$totalGain 分"
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {

                        // 浏览系统推荐 entry card
                        AppCard(padding = 0.dp) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = AppTheme.rowMinHeight)
                                    .clip(RoundedCornerShape(AppTheme.Radius.card))
                                    .clickable(role = Role.Button, onClick = onNavigateDiscovery)
                                    .padding(horizontal = AppTheme.cardPadding, vertical = AppTheme.Space.m),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = AppTheme.accentText,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "浏览系统推荐",
                                    style = AppTheme.AppTypography.rowTitle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // 规划清单 card
                        AppSectionCard(
                            title = "规划清单",
                            subtitle = pageSubtitle,
                            trailing = {
                                RecommendTargetMenu(
                                    target = target,
                                    onTargetChange = { session.target = it }
                                )
                            }
                        ) {
                            if (pageEntries.isEmpty()) {
                                AppInsetGroup {
                                    Text(
                                        text = "暂无规划曲目",
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = AppTheme.Space.m)
                                    )
                                }
                            } else {
                                AppInsetGroup {
                                    Column {
                                        pageEntries.forEachIndexed { index, entry ->
                                            Row(
                                                modifier = Modifier.padding(end = AppTheme.Space.m),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                            ) {
                                                RecommendChartRow(
                                                    song = entry.song,
                                                    difficulty = entry.difficulty,
                                                    ds = entry.ds,
                                                    record = entry.record,
                                                    region = store.serverRegion,
                                                    trailing = if (entry.isReachedTarget) {
                                                        RecommendTrailing.Reached
                                                    } else {
                                                        RecommendTrailing.Gain(entry.deltaRa)
                                                    },
                                                    isPinnedForVoiceOver = true,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable(role = Role.Button) {
                                                            onOpenSong(entry.song.id, entry.difficultyIndex)
                                                        }
                                                )
                                                // Sibling remove button: never conflicts with the row tap.
                                                Box(
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .clip(RoundedCornerShape(AppTheme.Radius.tile))
                                                        .clickable(role = Role.Button) {
                                                            store.toggleRecommendPinned(
                                                                songId = entry.song.numericId,
                                                                difficultyIndex = entry.difficultyIndex
                                                            )
                                                            toastState.show("已移出规划清单")
                                                        }
                                                        .clearAndSetSemantics {
                                                            contentDescription = "移出规划清单"
                                                        },
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.BookmarkRemove,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            }
                                            if (index < pageEntries.size - 1) {
                                                AppInsetDivider()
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
            }

            StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }

    if (showExcludedSheet) {
        ScoreRecommendExcludedSheet(
            toastState = toastState,
            onDismiss = { showExcludedSheet = false }
        )
    }
}

// MARK: - Level 2: system recommendations (discovery)

/**
 * Level 2 of the score-pushing workbench: Tier 1 / 2 / 3 system
 * recommendations, fully expanded, with sibling bookmark / exclude
 * action buttons so row taps never conflict with action buttons.
 * 1:1 with iOS `ScoreRecommendDiscoveryView`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScoreRecommendDiscoveryScreen(
    session: ScoreRecommendSessionState,
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()
    var playFilter by rememberSaveable { mutableStateOf(RecommendPlayFilter.ALL) }
    var showExcludedSheet by remember { mutableStateOf(false) }

    val bucket = session.bucket
    val target = session.target
    val songs = store.songs
    val catalog = store.songsById
    val records = store.recordsByKey
    val best50 = store.best50Summary
    val stats = store.chartStats
    val diffStats = store.chartDiffStats
    val region = store.serverRegion
    val excluded = store.recommendExcludedKeys
    val scrollState = rememberScrollState()
    // Keep the remaining rows mounted while an exclusion is refilled. Other query
    // changes must invalidate both buckets before a result can be tapped.
    val recommendations = remember(
        store.activeIdentityId, songs, catalog, records, best50, stats, diffStats, region, target, playFilter
    ) { mutableStateOf<Map<RecommendBucket, List<ScoreRecommendation>>?>(null) }
    val filter = playFilter
    LaunchedEffect(recommendations, excluded) {
        recommendations.value = withContext(Dispatchers.Default) {
            RecommendBucket.entries.associateWith { page ->
                ensureActive()
                ScoreRecommender.recommend(
                    songs = songs, recordsByKey = records, best50 = best50,
                    chartStats = stats, diffStats = diffStats, region = region,
                    bucket = page, targetAchievement = target, playFilter = filter,
                    excludedKeys = excluded, catalogIndex = catalog
                )
            }
        }
    }

    AppPageBackground {
        Box(modifier = Modifier.fillMaxSize()) {
            AppDeferredScrollScaffold(
                title = "系统推荐",
                onBack = onBack,
                scrollState = scrollState,
                data = recommendations.value.takeUnless { store.isLoadingLocalData || (songs.isEmpty() && store.isSyncingSongs) },
                loadingMessage = "正在生成推荐…"
            ) { innerPadding, state, results ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(state)
                        .padding(vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    AppSegmentedPager(
                        pages = RecommendBucket.entries,
                        selectedIndex = if (bucket == RecommendBucket.B35) 0 else 1,
                        onSelect = { index ->
                            session.bucket = if (index == 0) RecommendBucket.B35 else RecommendBucket.B15
                        },
                        title = { it.title },
                        horizontalPadding = AppTheme.pagePadding
                    ) { pageBucket ->
                        val pageItems = results?.getValue(pageBucket)
                        val tierGroups = remember(pageItems, excluded) {
                            pageItems?.let { rows ->
                                ScoreRecommender.groupedByTier(rows.filterNot {
                                    ScoreRecommender.chartPlanKey(it.song.numericId, it.difficultyIndex) in excluded
                                })
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {

                            // 筛选条件 card
                            AppSectionCard(
                                title = "筛选条件",
                                subtitle = recommendBucketSummary(pageBucket, store.best50Summary),
                                trailing = {
                                    RecommendTargetMenu(
                                        target = target,
                                        onTargetChange = { session.target = it }
                                    )
                                }
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    AppSegmentedControl(
                                        options = RecommendPlayFilter.entries.map { it.title },
                                        selectedIndex = RecommendPlayFilter.entries.indexOf(playFilter).coerceAtLeast(0),
                                        onSelect = { index ->
                                            playFilter = RecommendPlayFilter.entries[index]
                                        }
                                    )
                                    if (store.recommendExcludedKeys.isNotEmpty()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                        ) {
                                            Text(
                                                text = "已排除 ${store.recommendExcludedKeys.size} 首",
                                                style = AppTheme.AppTypography.caption,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            AppInlineButton(title = "排除列表") {
                                                showExcludedSheet = true
                                            }
                                        }
                                    }
                                }
                            }

                            if (tierGroups == null) {
                                AppLoadingState(message = "正在生成推荐…")
                            } else if (tierGroups.isEmpty()) {
                                AppSectionCard(title = "暂无推荐") {
                                    AppInsetGroup {
                                        Text(
                                            text = "切换游玩状态或目标达成率试试",
                                            style = AppTheme.AppTypography.caption,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = AppTheme.Space.m)
                                        )
                                    }
                                }
                            } else {
                                tierGroups.forEach { (tier, items) ->
                                    RecommendTierCard(
                                        tier = tier,
                                        items = items,
                                        onOpenSong = onOpenSong,
                                        onTogglePinned = { item, isPinned ->
                                            store.toggleRecommendPinned(
                                                songId = item.song.numericId,
                                                difficultyIndex = item.difficultyIndex
                                            )
                                            toastState.show(if (isPinned) "已移出规划清单" else "已加入规划清单")
                                        },
                                        onExclude = { item ->
                                            val id = item.song.numericId
                                            val index = item.difficultyIndex
                                            store.recommendPlanStatus(id, index).exclusionChange?.let { change ->
                                                store.setRecommendPlanStatus(change, id, index)
                                                toastState.show("已移入排除列表")
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }

    if (showExcludedSheet) {
        ScoreRecommendExcludedSheet(
            toastState = toastState,
            onDismiss = { showExcludedSheet = false }
        )
    }
}

@Composable
private fun RecommendTierCard(
    tier: RecommendTier,
    items: List<ScoreRecommendation>,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit,
    onTogglePinned: (ScoreRecommendation, Boolean) -> Unit,
    onExclude: (ScoreRecommendation) -> Unit
) {
    val store = LocalDataStore.current

    AppSectionCard(
        title = tier.title,
        subtitle = "${tier.subtitle} 共 ${items.size} 首"
    ) {
        AppInsetGroup {
            Column {
                items.forEachIndexed { index, item ->
                    val status = store.recommendPlanStatus(
                        songId = item.song.numericId,
                        difficultyIndex = item.difficultyIndex
                    )
                    val isPinned = status == RecommendPlanStatus.PINNED
                    val canExclude = status.exclusionChange != null

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        RecommendChartRow(
                            song = item.song,
                            difficulty = item.difficulty,
                            ds = item.ds,
                            record = item.record,
                            region = store.serverRegion,
                            trailing = RecommendTrailing.Gain(item.deltaRa),
                            isPinnedForVoiceOver = isPinned,
                            modifier = Modifier
                                .weight(1f)
                                .clickable(role = Role.Button) {
                                    onOpenSong(item.song.id, item.difficultyIndex)
                                }
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                            // Bookmark (sibling button, in-place highlight toggle)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(AppTheme.Radius.tile))
                                    .clickable(role = Role.Button) { onTogglePinned(item, isPinned) }
                                    .clearAndSetSemantics {
                                        contentDescription = if (isPinned) "移出规划清单" else "加入规划清单"
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isPinned) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                    contentDescription = null,
                                    tint = if (isPinned) {
                                        AppTheme.accentText
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            // Exclude (sibling button)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(AppTheme.Radius.tile))
                                    .clickable(enabled = canExclude, role = Role.Button) { onExclude(item) }
                                    .clearAndSetSemantics {
                                        contentDescription = if (canExclude) "不再推荐" else "已排除"
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VisibilityOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    if (index < items.size - 1) {
                        AppInsetDivider()
                    }
                }
            }
        }
    }
}

// MARK: - Excluded-list sheet (shared by both levels)

private data class ExcludedEntry(
    val song: SongData,
    val difficulty: DifficultyType,
    val difficultyIndex: Int,
    val ds: Double
) {
    val id: String get() = "${song.numericId}_$difficultyIndex"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScoreRecommendExcludedSheet(
    toastState: ToastState,
    onDismiss: () -> Unit
) {
    val store = LocalDataStore.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val excludedEntries = remember(store.recommendExcludedKeys, store.songsById) {
        store.recommendExcludedKeys.mapNotNull { key ->
            val parts = key.split("_")
            if (parts.size != 2) return@mapNotNull null
            val songId = parts[0].toIntOrNull() ?: return@mapNotNull null
            val difficultyIndex = parts[1].toIntOrNull() ?: return@mapNotNull null
            val song = store.songsById[songId] ?: return@mapNotNull null
            val chart = song.resolvedCharts.firstOrNull { it.index == difficultyIndex }
                ?: return@mapNotNull null
            ExcludedEntry(
                song = song,
                difficulty = chart.difficulty,
                difficultyIndex = difficultyIndex,
                ds = chart.ds
            )
        }.sortedBy { it.song.title }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Header: 关闭 (left) / 排除列表 (center) / 全部恢复 (right, native TextButton)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppTheme.pagePadding),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            TextButton(onClick = onDismiss) {
                                Text(
                                    text = "关闭",
                                    style = AppTheme.AppTypography.rowTitle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = "排除列表",
                            style = AppTheme.AppTypography.cardTitle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            TextButton(
                                onClick = {
                                    store.clearRecommendExcluded()
                                    toastState.show("已恢复全部推荐")
                                },
                                enabled = store.recommendExcludedKeys.isNotEmpty()
                            ) {
                                Text(
                                    text = "全部恢复",
                                    style = AppTheme.AppTypography.rowTitle,
                                    color = AppTheme.accentText
                                )
                            }
                        }
                    }

                    AppInsetDivider()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                    ) {
                        if (excludedEntries.isEmpty()) {
                            Text(
                                text = "暂无排除曲目",
                                style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = AppTheme.Space.xl)
                            )
                        } else {
                            AppSectionCard(
                                title = "已排除曲目",
                                subtitle = "共 ${excludedEntries.size} 首"
                            ) {
                                AppInsetGroup {
                                    Column {
                                        excludedEntries.forEachIndexed { index, entry ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = AppTheme.rowMinHeight)
                                                    .padding(vertical = AppTheme.itemSpacing),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                            ) {
                                                RecommendChartCover(song = entry.song)
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                                                ) {
                                                    Text(
                                                        text = entry.song.title,
                                                        style = AppTheme.AppTypography.rowTitle,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    DifficultyLevelBadge(
                                                        difficulty = entry.difficulty,
                                                        text = String.format(Locale.US, "%.1f", entry.ds)
                                                    )
                                                }
                                                AppInlineButton(title = "恢复") {
                                                    store.setRecommendPlanStatus(
                                                        RecommendPlanStatus.NONE,
                                                        songId = entry.song.numericId,
                                                        difficultyIndex = entry.difficultyIndex
                                                    )
                                                    toastState.show("已恢复推荐")
                                                }
                                            }
                                            if (index < excludedEntries.size - 1) {
                                                AppInsetDivider()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

// MARK: - Shared subviews & helpers

private fun recommendBucketSummary(bucket: RecommendBucket, best50: Best50Summary): String {
    val bucketRecords = bucket.records(best50)
    return if (bucketRecords.size >= bucket.expectedCount) {
        "地板 ${bucketRecords.lastOrNull()?.computedRating ?: 0}"
    } else {
        "当前 ${bucketRecords.size}/${bucket.expectedCount} 首"
    }
}

@Composable
private fun RecommendTargetMenu(
    target: RecommendTarget,
    onTargetChange: (RecommendTarget) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AppMenuCapsule(
            title = "目标 ${target.label}",
            enabled = true,
            onClick = { expanded = true }
        )
        AppDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            RecommendTarget.entries.forEach { option ->
                val isSelected = option == target
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "${option.label} ${option.percentText}",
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
                        onTargetChange(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

/// 48x48 cover with the SD/DX badge tucked into its bottom-trailing corner.
@Composable
private fun RecommendChartCover(song: SongData) {
    val shape = RoundedCornerShape(AppTheme.Radius.chip)
    Box(modifier = Modifier.size(48.dp)) {
        CoverImageView(
            song = song,
            modifier = Modifier
                .fillMaxSize()
                .clip(shape),
            contentScale = ContentScale.Crop
        )
        ChartTypeBadge(
            isDX = song.isDX,
            compact = true,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(2.dp)
        )
    }
}

private sealed interface RecommendTrailing {
    data class Gain(val delta: Int) : RecommendTrailing
    data object Reached : RecommendTrailing
}

/// Unified score-card style row shared by the wishlist and discovery lists:
/// cover on the leading side, title + difficulty constant + player's own
/// achievement & rank badge in the middle, and projected Ra gain (or 已达标)
/// on the trailing side.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendChartRow(
    song: SongData,
    difficulty: DifficultyType,
    ds: Double,
    record: ProberRecord?,
    region: MaimaiConstants.ServerRegion,
    trailing: RecommendTrailing,
    isPinnedForVoiceOver: Boolean,
    modifier: Modifier = Modifier
) {
    val rankResId = record?.let { MaimaiConstants.drawableResId(it.rankAssetName(region)) }

    val accessibilityLabel = buildList {
        add(song.title)
        add(difficulty.shortName)
        add(String.format(Locale.US, "定数 %.1f", ds))
        if (isPinnedForVoiceOver) add("已在规划清单")
        if (record != null) {
            add(String.format(Locale.US, "当前达成率 %.4f%%", record.achievements))
            add(record.rankAccessibilityLabel)
        } else {
            add("未游玩")
        }
        when (trailing) {
            RecommendTrailing.Reached -> add("已达标")
            is RecommendTrailing.Gain ->
                add(if (trailing.delta > 0) "预计 +${trailing.delta} Rating" else "不加分")
        }
    }.joinToString("，")

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = AppTheme.rowMinHeight)
            .clearAndSetSemantics {
                contentDescription = accessibilityLabel
            }
            .padding(vertical = AppTheme.itemSpacing),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        RecommendChartCover(song = song)

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            Text(
                text = song.title,
                style = AppTheme.AppTypography.rowTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                DifficultyLevelBadge(
                    difficulty = difficulty,
                    text = String.format(Locale.US, "%.1f", ds)
                )
                if (record != null) {
                    Text(
                        text = String.format(Locale.US, "%.4f%%", record.achievements),
                        style = AppTheme.AppTypography.cellMetric,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    if (rankResId != null) {
                        val rankPainter = painterResource(rankResId)
                        val rankRatio = rankPainter.intrinsicSize.let { size ->
                            if (size.isSpecified && size.width > 0f && size.height > 0f) {
                                size.width / size.height
                            } else {
                                256f / 120f
                            }
                        }
                        androidx.compose.foundation.Image(
                            painter = rankPainter,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(width = 13.dp * rankRatio, height = 13.dp)
                        )
                    }
                } else {
                    Text(
                        text = "未游玩",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }

        when (trailing) {
            RecommendTrailing.Reached -> {
                AppCapsuleLabel(
                    text = "已达标",
                    tint = AppTheme.Palette.statFC,
                    style = CapsuleStyle.Compact
                )
            }
            is RecommendTrailing.Gain -> {
                if (trailing.delta > 0) {
                    Text(
                        text = "+${trailing.delta}",
                        style = AppTheme.AppTypography.rowMetric,
                        color = AppTheme.accentText,
                        maxLines = 1
                    )
                } else {
                    Text(
                        text = "不加分",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
