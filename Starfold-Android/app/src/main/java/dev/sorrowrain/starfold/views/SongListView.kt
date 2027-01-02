package dev.sorrowrain.starfold.views

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppFavoriteButton
import dev.sorrowrain.starfold.components.AppFavoriteIcon
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppNoticeBanner
import dev.sorrowrain.starfold.components.AppTabRootBackground
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.CapsuleStyle
import dev.sorrowrain.starfold.components.ChartTypeBadge
import dev.sorrowrain.starfold.components.DifficultyLevelBadge
import dev.sorrowrain.starfold.components.FilterCapsuleChip
import dev.sorrowrain.starfold.components.GenreCapsuleTag
import dev.sorrowrain.starfold.components.SongCoverBadgeView
import dev.sorrowrain.starfold.components.SyncStatusBanner
import dev.sorrowrain.starfold.models.ConstantChangeFilter
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.models.SongSortOption
import dev.sorrowrain.starfold.services.DataSyncNotice
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.SongFilter
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import java.util.Locale
import kotlinx.coroutines.launch

private val SongFilterCriteriaSaver = listSaver<SongFilterCriteria, Any>(
    save = { c ->
        listOf(
            c.keyword,
            ArrayList(c.selectedGenres),
            ArrayList(c.selectedVersions),
            c.selectedLevel,
            c.useExactDS,
            c.exactDS,
            c.onlyFavorites,
            c.sortOption.name,
            ArrayList(c.constantChangeFilters.map { it.name })
        )
    },
    restore = { list ->
        @Suppress("UNCHECKED_CAST")
        SongFilterCriteria(
            keyword = list[0] as String,
            selectedGenres = (list[1] as List<String>).toSet(),
            selectedVersions = (list[2] as List<String>).toSet(),
            selectedLevel = list[3] as String,
            useExactDS = list[4] as Boolean,
            exactDS = list[5] as Double,
            onlyFavorites = list[6] as Boolean,
            sortOption = runCatching { SongSortOption.valueOf(list[7] as String) }
                .getOrDefault(SongSortOption.DEFAULT_DESC),
            constantChangeFilters = if (list.size > 8) {
                (list[8] as List<*>).mapNotNull { entry ->
                    (entry as? String)?.let { name ->
                        runCatching { ConstantChangeFilter.valueOf(name) }.getOrNull()
                    }
                }.toSet()
            } else {
                emptySet()
            }
        )
    }
)

// Retain just the last filtered list across tab switches, never the full catalog in saved state.
internal class SongListSession {
    var displayed by mutableStateOf<SongFilter.Snapshot?>(null)
}

@Composable
internal fun SongListScreen(
    session: SongListSession,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var criteria by rememberSaveable(stateSaver = SongFilterCriteriaSaver) {
        mutableStateOf(SongFilterCriteria())
    }
    var searchFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(criteria.keyword))
    }
    var isSearchFocused by remember { mutableStateOf(false) }
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }

    val songs = store.songs
    // After process recreation the saved scroll index belongs to the loaded catalog.
    // Measuring an initial empty result would clamp it to the loading row.
    val waitingForCatalog = songs.isEmpty() && store.isLoadingLocalData
    val query = if (waitingForCatalog) null else store.songFilterQuery(criteria)
    val displayed = session.displayed
    LaunchedEffect(query) {
        if (query == null || query == displayed?.query) return@LaunchedEffect
        val matches = query.results(songs)
        if (query == store.songFilterQuery(criteria)) session.displayed = SongFilter.Snapshot(query, matches)
    }

    LaunchedEffect(criteria.keyword) {
        if (searchFieldValue.text != criteria.keyword) {
            searchFieldValue = TextFieldValue(
                text = criteria.keyword,
                selection = TextRange(criteria.keyword.length)
            )
        }
    }

    LaunchedEffect(store.serverRegion) {
        val pruned = SongFilter.prunedCriteria(criteria, store.serverRegion)
        if (pruned != criteria) {
            criteria = pruned
        }
    }

    AppTabRootBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "${store.serverRegion.shortName}曲库",
                    showsTabRootBackground = true,
                    titleMenu = { dismiss ->
                        MaimaiConstants.ServerRegion.entries.forEach { region ->
                            DropdownMenuItem(
                                text = { Text(region.displayName, style = AppTheme.AppTypography.rowTitle) },
                                onClick = {
                                    dismiss()
                                    scope.launch { store.switchServerRegion(region) }
                                },
                                trailingIcon = if (store.serverRegion == region) {
                                    {
                                        Icon(Icons.Rounded.Check, contentDescription = "已选中", tint = AppTheme.accentText)
                                    }
                                } else {
                                    null
                                }
                            )
                        }
                    },
                    actions = {
                        AppFavoriteButton(
                            checked = criteria.onlyFavorites,
                            contentDescription = if (criteria.onlyFavorites) "取消收藏筛选" else "仅显示收藏歌曲"
                        ) { checked ->
                            focusManager.clearFocus()
                            criteria = criteria.copy(onlyFavorites = checked)
                        }

                        IconButton(
                            onClick = {
                                focusManager.clearFocus()
                                showFilterSheet = true
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FilterList,
                                contentDescription = "筛选",
                                tint = if (criteria.isActive) {
                                    AppTheme.accentText
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                )
            },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                SearchPillInputBar(
                    fieldValue = searchFieldValue,
                    isFocused = isSearchFocused,
                    onValueChange = { next ->
                        searchFieldValue = next
                        if (criteria.keyword != next.text) {
                            criteria = criteria.copy(keyword = next.text)
                        }
                    },
                    onFocusChange = { focused -> isSearchFocused = focused },
                    onClear = {
                        searchFieldValue = TextFieldValue("")
                        criteria = criteria.copy(keyword = "")
                    },
                    onSubmit = {
                        store.addSearchHistory(criteria.keyword)
                        focusManager.clearFocus()
                    }
                )

                Box(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = displayed,
                        modifier = Modifier.fillMaxSize(),
                        contentKey = { it?.query?.criteria?.onlyFavorites ?: criteria.onlyFavorites },
                        transitionSpec = {
                            val enter = fadeIn(tween(180)) +
                                slideInVertically(tween(220)) { it / 60 }
                            enter togetherWith fadeOut(tween(180))
                        },
                        label = "Favorites filter"
                    ) { snapshot ->
                        SongListResults(
                            criteria = criteria,
                            query = query,
                            snapshot = snapshot,
                            isSearchFocused = isSearchFocused,
                            onUpdate = { criteria = it },
                            onRetry = { kind ->
                                scope.launch {
                                    when (kind) {
                                        DataSyncNotice.Kind.SONGS -> store.refreshCatalog(force = true)
                                        DataSyncNotice.Kind.STATS -> store.refreshChartStatsIfStale(force = true)
                                        DataSyncNotice.Kind.RESOURCES -> store.retryCatalogResources()
                                    }
                                }
                            },
                            onOpenSong = { id, difficulty ->
                                // A tap can arrive before recomposition or on an outgoing favorite layer.
                                if (snapshot != null && snapshot.query == store.songFilterQuery(criteria)) {
                                    if (criteria.keyword.isNotBlank()) store.addSearchHistory(criteria.keyword)
                                    focusManager.clearFocus()
                                    onOpenSong(id, difficulty)
                                }
                            }
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = isSearchFocused && criteria.keyword.isBlank() && store.searchHistory.isNotEmpty(),
                        enter = fadeIn() + slideInVertically { -it / 4 },
                        exit = fadeOut() + slideOutVertically { -it / 4 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(
                                start = AppTheme.pagePadding,
                                end = AppTheme.pagePadding,
                                top = AppTheme.Space.s
                            )
                    ) {
                        RecentSearchesCard(
                            history = store.searchHistory.take(12),
                            onSelectTerm = { term ->
                                searchFieldValue = TextFieldValue(
                                    text = term,
                                    selection = TextRange(term.length)
                                )
                                criteria = criteria.copy(keyword = term)
                                store.addSearchHistory(term)
                                focusManager.clearFocus()
                            },
                            onClearAll = {
                                store.clearSearchHistory()
                            }
                        )
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        SearchFilterSheet(
            criteria = criteria,
            region = store.serverRegion,
            onApply = { updated ->
                criteria = updated
                showFilterSheet = false
            },
            onDismiss = {
                showFilterSheet = false
            }
        )
    }
}

@Composable
private fun SongListResults(
    criteria: SongFilterCriteria,
    query: SongFilter.Query?,
    snapshot: SongFilter.Snapshot?,
    isSearchFocused: Boolean,
    onUpdate: (SongFilterCriteria) -> Unit,
    onRetry: (DataSyncNotice.Kind) -> Unit,
    onOpenSong: (String, Int?) -> Unit
) {
    val store = LocalDataStore.current
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    var lastScrollCriteria by rememberSaveable(stateSaver = SongFilterCriteriaSaver) {
        mutableStateOf(criteria)
    }
    var lastScrollRegionName by rememberSaveable {
        mutableStateOf(store.serverRegion.name)
    }

    LaunchedEffect(criteria, store.serverRegion) {
        if (criteria != lastScrollCriteria || store.serverRegion.name != lastScrollRegionName) {
            lastScrollCriteria = criteria
            lastScrollRegionName = store.serverRegion.name
            listState.scrollToItem(0)
        }
    }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && isSearchFocused) {
            focusManager.clearFocus()
        }
    }

    // Do not measure an empty LazyColumn while restoring a position after a detail push.
    val displayedSongs = snapshot?.songs ?: run {
        AppLoadingState(message = if (store.isLoadingLocalData && store.songs.isEmpty()) "正在读取曲库…" else "正在筛选曲目…")
        return
    }
    val currentCount = snapshot.currentCount(query)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AppTheme.pagePadding,
            end = AppTheme.pagePadding,
            bottom = AppTheme.Space.m
        ),
        verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
    ) {
        // Keep the first key even with no notices. The spacing after this slot supplies the
        // normal top inset. Updates expand the same anchor instead of prepending a hidden item.
        item(key = "catalog_notices") {
            val announcement = store.globalAnnouncement
            val notice = store.syncNotice
            val retryingStats = notice?.kind == DataSyncNotice.Kind.STATS && store.isSyncingStats
            val syncing = store.isLoadingLocalData || store.isSyncingSongs || retryingStats || store.isRetryingCatalogResources
            val hasBanner = announcement != null || syncing || notice != null
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = if (hasBanner) AppTheme.itemSpacing else 0.dp),
                verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
            ) {
                if (announcement != null) {
                    AppNoticeBanner(announcement) { store.dismissAnnouncement(announcement) }
                }
                if (syncing) {
                    SyncStatusBanner(
                        message = when {
                            store.isLoadingLocalData -> "正在读取本地曲库…"
                            store.isRetryingCatalogResources -> "正在补齐曲库和曲绘…"
                            store.isSyncingSongs -> "正在同步曲库与规则…"
                            else -> "正在同步拟合定数…"
                        },
                        isLoading = true
                    )
                } else if (notice != null) {
                    SyncStatusBanner(
                        message = notice.message,
                        isLoading = false,
                        onDismiss = { store.syncNotice = null },
                        onRetry = { onRetry(notice.kind) }
                    )
                }
            }
        }

        if (criteria.isActive || criteria.keyword.isNotBlank()) {
            item(key = "active_filter_summary") {
                ActiveFilterSummaryCard(
                    criteria = criteria,
                    count = currentCount,
                    onUpdate = onUpdate,
                    onReset = {
                        onUpdate(criteria.resettingFilters())
                    }
                )
            }
        }

        when {
            store.isLoadingLocalData && store.songs.isEmpty() -> {
                item(key = "loading_placeholder") {
                    AppLoadingState(message = "正在读取曲库…")
                }
            }

            store.songs.isEmpty() -> {
                item(key = "empty_catalog") {
                    AppEmptyState(
                        icon = Icons.Rounded.Sync,
                        title = "暂无曲库数据",
                        description = "同步曲库后即可浏览与搜索曲目",
                        action = {
                            AppPrimaryButton(title = "立即拉取曲库", isLoading = store.isSyncingSongs,
                                onClick = { onRetry(DataSyncNotice.Kind.SONGS) })
                        }
                    )
                }
            }

            currentCount == null && displayedSongs.isEmpty() -> {
                item(key = "filtering") { AppLoadingState(message = "正在筛选曲目…") }
            }

            displayedSongs.isEmpty() -> {
                item(key = "empty_placeholder") {
                    val emptyFavorites = criteria.onlyFavorites && store.favoriteIds.isEmpty()
                    AppEmptyState(
                        icon = if (emptyFavorites) {
                            Icons.Rounded.FavoriteBorder
                        } else {
                            Icons.Rounded.SearchOff
                        },
                        title = if (emptyFavorites) "还没有收藏歌曲" else "未找到匹配曲目",
                        description = if (emptyFavorites) {
                            "在曲目详情页点击右上角心形按钮即可收藏"
                        } else {
                            "试试修改关键词或重置筛选条件"
                        },
                        action = {
                            AppPrimaryButton(title = "清空搜索与筛选", onClick = {
                                onUpdate(SongFilterCriteria())
                                focusManager.clearFocus()
                            })
                        }
                    )
                }
            }

            else -> {
                items(
                    items = displayedSongs,
                    key = { it.id }
                ) { song ->
                    SongRowCard(
                        song = song,
                        isFavorite = store.isFavorite(song),
                        onClick = if (currentCount != null) ({ onOpenSong(song.id, snapshot.preferredChartIndex(song)) }) else null
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchPillInputBar(
    fieldValue: TextFieldValue,
    isFocused: Boolean,
    onValueChange: (TextFieldValue) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val borderColor = if (isFocused) {
        AppTheme.accentText
    } else if (isDark) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.50f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = AppTheme.pagePadding,
                end = AppTheme.pagePadding,
                top = AppTheme.itemSpacing,
                bottom = 0.dp
            ),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (fieldValue.text.isEmpty()) {
                    Text(
                        text = "搜索曲名、别名、谱师或 ID",
                        style = AppTheme.AppTypography.body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = fieldValue,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = AppTheme.AppTypography.body.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(AppTheme.accentText),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { state -> onFocusChange(state.isFocused) }
                )
            }

            if (fieldValue.text.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = "清除搜索词",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentSearchesCard(
    history: List<String>,
    onSelectTerm: (String) -> Unit,
    onClearAll: () -> Unit
) {
    AppCard(
        padding = AppTheme.compactCardPadding,
        useRaisedSurface = true
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最近搜索",
                    style = AppTheme.AppTypography.inlineAction,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                AppInlineButton(
                    title = "清空",
                    isNeutral = true,
                    onClick = onClearAll
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                history.forEach { term ->
                    FilterCapsuleChip(
                        title = term,
                        isSelected = false,
                        onClick = { onSelectTerm(term) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveFilterSummaryCard(
    criteria: SongFilterCriteria,
    count: Int?,
    onUpdate: (SongFilterCriteria) -> Unit,
    onReset: () -> Unit
) {
    AppCard(
        padding = AppTheme.compactCardPadding
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = count?.let { "共 $it 首曲目" } ?: "筛选中…",
                    style = AppTheme.AppTypography.inlineAction,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                if (criteria.isActive) {
                    AppInlineButton(title = "清空筛选", icon = Icons.Rounded.Refresh, onClick = onReset)
                }
            }

            if (criteria.isActive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (criteria.onlyFavorites) {
                        AppCapsuleLabel(
                            text = "仅看收藏",
                            tint = AppTheme.favoritePink,
                            style = CapsuleStyle.Filter,
                            onRemove = { onUpdate(criteria.copy(onlyFavorites = false)) }
                        )
                    }
                    ConstantChangeFilter.entries.forEach { filter ->
                        if (filter in criteria.constantChangeFilters) {
                            AppCapsuleLabel(
                                text = "定数调整 · ${filter.title}",
                                tint = filter.difficulty.color,
                                style = CapsuleStyle.Filter,
                                onRemove = {
                                    onUpdate(criteria.copy(constantChangeFilters = criteria.constantChangeFilters - filter))
                                }
                            )
                        }
                    }
                    if (criteria.sortOption != SongSortOption.DEFAULT_DESC) {
                        AppCapsuleLabel(
                            text = criteria.sortOption.label,
                            style = CapsuleStyle.Filter,
                            onRemove = { onUpdate(criteria.copy(sortOption = SongSortOption.DEFAULT_DESC)) }
                        )
                    }
                    if (criteria.useExactDS) {
                        AppCapsuleLabel(
                            text = String.format(Locale.US, "定数 %.1f", criteria.exactDS),
                            style = CapsuleStyle.Filter,
                            onRemove = {
                                onUpdate(criteria.copy(useExactDS = false, selectedLevel = "ALL"))
                            }
                        )
                    } else if (criteria.selectedLevel != "ALL") {
                        AppCapsuleLabel(
                            text = "等级 ${criteria.selectedLevel}",
                            style = CapsuleStyle.Filter,
                            onRemove = { onUpdate(criteria.copy(selectedLevel = "ALL")) }
                        )
                    }
                    criteria.selectedGenres.sorted().forEach { genre ->
                        AppCapsuleLabel(
                            text = genre,
                            tint = MaimaiConstants.genreColors(genre).bg,
                            style = CapsuleStyle.Filter,
                            onRemove = {
                                onUpdate(criteria.copy(selectedGenres = criteria.selectedGenres - genre))
                            }
                        )
                    }
                    criteria.selectedVersions.sorted().forEach { ver ->
                        AppCapsuleLabel(
                            text = ver,
                            style = CapsuleStyle.Filter,
                            onRemove = {
                                onUpdate(criteria.copy(selectedVersions = criteria.selectedVersions - ver))
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SongRowCard(
    song: SongData,
    isFavorite: Boolean,
    onClick: (() -> Unit)?
) {
    AppCard(
        padding = AppTheme.compactCardPadding,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            SongCoverBadgeView(song = song)

            Column(
                modifier = Modifier.weight(1f)
            ) {
                // Line 1: Title + Favorite Heart + ChartTypeBadge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = song.title,
                            style = AppTheme.AppTypography.songRowTitle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        if (isFavorite) {
                            AppFavoriteIcon(
                                checked = true,
                                contentDescription = "已收藏",
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .size(13.dp)
                            )
                        }
                    }

                    ChartTypeBadge(
                        isDX = song.isDX,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                Spacer(modifier = Modifier.height(5.dp))

                GenreCapsuleTag(genre = song.basicInfo.genre)

                Spacer(modifier = Modifier.height(7.dp))

                // Line 3: DifficultyLevelBadge for each resolved chart
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    song.resolvedCharts.forEach { chart ->
                        DifficultyLevelBadge(
                            difficulty = chart.difficulty,
                            text = if (song.isUtage) {
                                chart.level
                            } else {
                                String.format(Locale.US, "%.1f", chart.ds)
                            }
                        )
                    }
                }
            }
        }
    }
}
