package dev.sorrowrain.maimaidata.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.copyOnLongPress
import dev.sorrowrain.maimaidata.components.AppAutoShrinkText
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppErrorDialog
import dev.sorrowrain.maimaidata.components.AppFavoriteButton
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppInsetColumnDivider
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppInsetStyle
import dev.sorrowrain.maimaidata.components.AppLoadingState
import dev.sorrowrain.maimaidata.components.AppMetric
import dev.sorrowrain.maimaidata.components.AppMetricStrip
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSegmentedPager
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.DifficultyLevelBadge
import dev.sorrowrain.maimaidata.components.GenreCapsuleTag
import dev.sorrowrain.maimaidata.components.RatingTierTable
import dev.sorrowrain.maimaidata.components.RecordStatusBadges
import dev.sorrowrain.maimaidata.components.SongCoverBadgeView
import dev.sorrowrain.maimaidata.components.SongCoverSize
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.ToastState
import dev.sorrowrain.maimaidata.components.difficultyBadgeAppearance
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.models.RatingCalculator
import dev.sorrowrain.maimaidata.models.ResolvedChart
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.bridges.PhotoPreviewDialog
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.services.RatingGainTier
import dev.sorrowrain.maimaidata.services.RecommendPlanStatus
import dev.sorrowrain.maimaidata.services.ScoreRecommender
import dev.sorrowrain.maimaidata.services.SongCardRenderer
import dev.sorrowrain.maimaidata.theme.AppDenseFontScale
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalIsDarkTheme
import dev.sorrowrain.maimaidata.theme.LocalSurfaceLevel
import java.util.Locale

/**
 * Exact 3-tab layout matching iOS `SongDetailView.swift`:
 * 1. `谱面概览` (Chart Info 3 tiles + 2-row Charter/Record inset + Utage comment + 5-bar Notes + Aliases)
 * 2. `Rating与推分` (3-column RatingTierTable across all 3 server regions when logged in)
 * 3. `容错参考` (4-column Tap/Hold/Slide loss table + 2-3-2 Break cells + SD FiNALE max)
 */
private enum class DetailTab(val title: String) {
    OVERVIEW("谱面概览"),
    RATING("Rating与推分"),
    TOLERANCE("容错参考")
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class
)
@Composable
fun SongDetailScreen(
    songId: String,
    initialDifficultyIndex: Int?,
    onBack: () -> Unit
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val toastState = rememberToastState()

    var activeSongId by rememberSaveable(songId) { mutableStateOf(songId) }
    var lastResolvedSong by remember { mutableStateOf<SongData?>(null) }
    val catalogRevision = store.catalogRevision

    val song: SongData? = remember(activeSongId, catalogRevision, store.songsById, store.songs) {
        store.songById(activeSongId)
            ?: lastResolvedSong?.let { prev ->
                store.songs.firstOrNull {
                    it.title == prev.title &&
                        it.basicInfo.genre == prev.basicInfo.genre &&
                        it.type == prev.type
                }
            }
    }

    SideEffect {
        if (song != null) {
            lastResolvedSong = song
        }
    }

    var showCoverZoom by rememberSaveable { mutableStateOf(false) }
    var showSongCardPreview by rememberSaveable { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val haptic = LocalHapticFeedback.current
    val copyToClipboard: (String, String) -> Unit = { value, label ->
        if (value.isNotBlank()) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(label, value))
            toastState.show("已复制$label：$value")
        }
    }

    if (song == null) {
        AppPageBackground {
            Scaffold(
                topBar = { AppTopBar(title = "曲目详情", onBack = onBack) },
                containerColor = Color.Transparent
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    if (store.isLoadingLocalData || store.isSyncingSongs) {
                        AppLoadingState(message = "正在读取曲库…")
                    } else {
                        AppEmptyState(
                            icon = Icons.Rounded.SearchOff,
                            title = "未找到对应曲目数据"
                        )
                    }
                }
            }
        }
        return
    }

    val chartsDesc = remember(song) { song.resolvedCharts.reversed() }

    var selectedRawChartIndex by rememberSaveable(songId, initialDifficultyIndex) {
        val defaultIdx = initialDifficultyIndex?.takeIf { target ->
            song.resolvedCharts.any { it.index == target }
        } ?: chartsDesc.firstOrNull()?.index ?: 0
        mutableIntStateOf(defaultIdx)
    }

    val activeChart: ResolvedChart? = chartsDesc.firstOrNull { it.index == selectedRawChartIndex }
        ?: chartsDesc.firstOrNull()

    val genreColors = MaimaiConstants.genreColors(song.basicInfo.genre)
    val isFav = store.isFavorite(song)
    val counterpart = store.counterpartSong(song)

    AppPageBackground {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    AppTopBar(
                        title = "曲目详情",
                        onBack = onBack,
                        actions = {
                            AppFavoriteButton(
                                checked = isFav,
                                contentDescription = if (isFav) "取消收藏" else "收藏歌曲"
                            ) { store.toggleFavorite(song) }
                            IconButton(onClick = { showSongCardPreview = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "分享曲目卡片"
                                )
                            }
                        }
                    )
                },
                containerColor = Color.Transparent
            ) { innerPadding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = innerPadding.calculateTopPadding() + AppTheme.Space.m,
                        bottom = innerPadding.calculateBottomPadding() + AppTheme.Space.xl
                    ),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    // 1. Hero Header Card (Cover + Title/Artist + top-right SD/DX badge + 3 Fact Pills: BPM / 歌曲分类 / 歌曲 ID)
                    item(key = "hero_header") {
                        Box(modifier = Modifier.padding(horizontal = AppTheme.pagePadding)) {
                            SongHeroHeaderCard(
                                song = song,
                                counterpart = counterpart,
                                onZoomCover = { showCoverZoom = true },
                                onSwitchCounterpart = { target ->
                                    val currentDifficulty = activeChart?.difficulty
                                    val targetChartsDesc = target.resolvedCharts.reversed()
                                    val matchedIdx = currentDifficulty?.let { diff ->
                                        targetChartsDesc.firstOrNull { it.difficulty == diff }?.index
                                    } ?: targetChartsDesc.firstOrNull()?.index ?: 0
                                    activeSongId = target.id
                                    selectedRawChartIndex = matchedIdx
                                },
                                onCopyText = copyToClipboard
                            )
                        }
                    }

                    if (chartsDesc.isNotEmpty() && activeChart != null) {
                        // 2. Difficulty Switcher Row
                        item(key = "difficulty_selector") {
                            Box(modifier = Modifier.padding(horizontal = AppTheme.pagePadding)) {
                                DifficultySelectorRow(
                                    song = song,
                                    chartsDesc = chartsDesc,
                                    selectedChartIndex = activeChart.index,
                                    onSelectChart = { chartIdx -> selectedRawChartIndex = chartIdx }
                                )
                            }
                        }

                        if (song.isUtage) {
                            item(key = "utage_overview") {
                                Box(modifier = Modifier.padding(horizontal = AppTheme.pagePadding)) {
                                    OverviewSection(
                                        song = song,
                                        chart = activeChart,
                                        onCopyText = copyToClipboard
                                    )
                                }
                            }
                        } else {
                            // 3. 3-Way Segmented Pager: 谱面概览 | Rating与推分 | 容错参考
                            item(key = "detail_pager") {
                                AppSegmentedPager(
                                    pages = DetailTab.entries,
                                    title = { it.title },
                                    horizontalPadding = AppTheme.pagePadding
                                ) { tab ->
                                    when (tab) {
                                        DetailTab.OVERVIEW -> OverviewSection(
                                            song = song,
                                            chart = activeChart,
                                            onCopyText = copyToClipboard
                                        )
                                        DetailTab.RATING -> RatingSection(
                                            song = song,
                                            chart = activeChart,
                                            toastState = toastState
                                        )
                                        DetailTab.TOLERANCE -> {
                                            val metrics = activeChart.toleranceMetrics
                                            if (metrics != null) {
                                                Column(
                                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                                ) {
                                                    ChartToleranceCard(
                                                        metrics = metrics,
                                                        finaleTheoreticalMax = activeChart.finaleTheoreticalMax(isDX = song.isDX),
                                                        tintColor = MaimaiConstants.genreTextColor(
                                                            genre = song.basicInfo.genre,
                                                            isDark = LocalIsDarkTheme.current
                                                        )
                                                    )
                                                    Text(
                                                        text = "Tap 包含 Tap 与 Touch，Hold 包含 Hold 与 Touch Hold",
                                                        style = AppTheme.AppTypography.caption,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = AppTheme.Space.m)
                                                    )
                                                }
                                            } else {
                                                AppSectionCard(title = "容错扣分参考") {
                                                    Text(
                                                        text = "当前谱面暂无物量数据",
                                                        style = AppTheme.AppTypography.body,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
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

            StatusToastHost(
                toastState = toastState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }

    if (showCoverZoom) {
        CoverZoomDialog(
            song = song,
            onDismiss = { showCoverZoom = false },
            onSavedToast = { msg -> toastState.show(msg) },
            onError = { err -> errorMessage = err }
        )
    }

    if (showSongCardPreview) {
        SongCardPreviewDialog(
            song = song,
            initialChartIndex = activeChart?.index ?: song.resolvedCharts.lastOrNull()?.index ?: 0,
            onDismiss = { showSongCardPreview = false },
            onSavedToast = { msg -> toastState.show(msg) },
            onError = { err -> errorMessage = err }
        )
    }

    AppErrorDialog(
        message = errorMessage,
        onDismiss = { errorMessage = null }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongHeroHeaderCard(
    song: SongData,
    counterpart: SongData?,
    onZoomCover: () -> Unit,
    onSwitchCounterpart: (SongData) -> Unit,
    onCopyText: (String, String) -> Unit
) {
    val genre = MaimaiConstants.genreColors(song.basicInfo.genre).bg
    val isDark = LocalIsDarkTheme.current
    val surface = AppTheme.cardSurfaceColor(isDark = isDark, surfaceLevel = LocalSurfaceLevel.current)
    val cardShape = RoundedCornerShape(AppTheme.Radius.card)
    val bpm = if (song.basicInfo.bpm > 0) song.basicInfo.bpm.toString() else "—"
    val category = MaimaiConstants.shortGenreDisplayName(song.basicInfo.genre)
    val id = song.id.takeIf { song.numericId > 0 }
    var ambientCover by remember(song.id, song.coverCacheKey) { mutableStateOf<Bitmap?>(null) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(surface)
            .border(1.dp, AppTheme.cardBorderColor(isDark), cardShape)
    ) {
        ambientCover?.let { bitmap ->
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.35f,
                modifier = Modifier.matchParentSize()
            )
        }
        Box(
            Modifier.matchParentSize().background(
                Brush.linearGradient(listOf(genre.copy(alpha = if (isDark) 0.35f else 0.22f), genre.copy(alpha = 0f)))
            )
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(listOf(surface.copy(alpha = 0f), surface.copy(alpha = 0.7f)))
            )
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(AppTheme.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppTheme.cardPadding)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
            ) {
                SongCoverBadgeView(
                    song = song,
                    size = SongCoverSize.Hero,
                    showCornerTypeBadge = true,
                    modifier = Modifier
                        .semantics { contentDescription = "放大查看《${song.title}》封面" }
                        .clickable(role = Role.Button, onClick = onZoomCover),
                    onAmbientCover = { ambientCover = it }
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    if (counterpart != null) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.End)
                                .clip(CircleShape)
                                .background(AppTheme.accent.copy(alpha = 0.12f))
                                .semantics { contentDescription = if (counterpart.isDX) "切换至 DX 谱面" else "切换至标准谱面" }
                                .clickable(role = Role.Button, onClick = { onSwitchCounterpart(counterpart) })
                                .padding(horizontal = AppTheme.Space.s, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                tint = AppTheme.accentText,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = if (counterpart.isDX) "DX" else "标准",
                                style = AppTheme.AppTypography.caption2Semibold,
                                color = AppTheme.accentText,
                                maxLines = 1
                            )
                        }
                    }
                    Text(
                        text = song.title,
                        style = AppTheme.AppTypography.detailHeroTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.copyOnLongPress("歌曲名") { onCopyText(song.title, "歌曲名") }
                    )
                    Text(
                        text = song.basicInfo.artist,
                        style = AppTheme.AppTypography.body,
                        color = AppTheme.heroSecondaryText,
                        modifier = Modifier.copyOnLongPress("曲师") { onCopyText(song.basicInfo.artist, "曲师") }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clip(RoundedCornerShape(AppTheme.Radius.inset))
                    .background(surface.copy(alpha = if (isDark) 0.55f else 0.58f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SongHeroMetadataColumn("BPM", bpm, Modifier.weight(1f))
                AppInsetColumnDivider(verticalPadding = AppTheme.Space.s)
                SongHeroMetadataColumn("歌曲分类", category, Modifier.weight(1f), isNumeric = false)
                AppInsetColumnDivider(verticalPadding = AppTheme.Space.s)
                SongHeroMetadataColumn(
                    title = "歌曲 ID",
                    value = id ?: "—",
                    modifier = Modifier.weight(1f),
                    onCopy = id?.let { { onCopyText(it, "歌曲 ID") } }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongHeroMetadataColumn(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    isNumeric: Boolean = true,
    onCopy: (() -> Unit)? = null
) {
    val interaction = if (onCopy != null) {
        Modifier.copyOnLongPress("歌曲 ID", onCopy)
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .then(interaction)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
    ) {
        AppAutoShrinkText(title, AppTheme.AppTypography.caption2Semibold, AppTheme.heroSecondaryText, minScale = 0.75f)
        AppAutoShrinkText(
            text = value,
            style = if (isNumeric) AppTheme.AppTypography.rowMetric else AppTheme.AppTypography.rowTitle,
            color = MaterialTheme.colorScheme.onSurface,
            minScale = 0.75f
        )
    }
}

@Composable
private fun DifficultySelectorRow(
    song: SongData,
    chartsDesc: List<ResolvedChart>,
    selectedChartIndex: Int,
    onSelectChart: (Int) -> Unit
) {
    val chipShape = RoundedCornerShape(AppTheme.Radius.chip)

    AppDenseFontScale {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            chartsDesc.forEach { chart ->
                val isSelected = chart.index == selectedChartIndex
                val badgeTitle = if (song.isUtage) {
                    chart.kanji ?: chart.difficulty.shortName
                } else {
                    chart.difficulty.shortName
                }

                val style = difficultyBadgeAppearance(chart.difficulty, isSelected = isSelected, isSwitcher = true)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(chipShape)
                        .background(style.fill, chipShape)
                        .then(if (style.border != null) Modifier.border(1.dp, style.border, chipShape) else Modifier)
                        .semantics {
                            selected = isSelected
                            contentDescription = "$badgeTitle，等级 ${chart.level}"
                        }
                        .clickable(
                            role = Role.Tab,
                            onClick = { onSelectChart(chart.index) }
                        )
                        .padding(vertical = 9.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    AppAutoShrinkText(
                        text = badgeTitle,
                        style = AppTheme.AppTypography.captionBold,
                        color = style.foreground,
                        minScale = 0.72f
                    )
                    AppAutoShrinkText(
                        text = chart.level,
                        style = AppTheme.AppTypography.badge,
                        color = style.foreground,
                        minScale = 0.72f
                    )
                }
            }
        }
    }
}

// MARK: - Chart Plan Menu (wishlist / excluded list)

private fun difficultyLongName(difficulty: DifficultyType): String = when (difficulty) {
    DifficultyType.BASIC -> "BASIC"
    DifficultyType.ADVANCED -> "ADVANCED"
    DifficultyType.EXPERT -> "EXPERT"
    DifficultyType.MASTER -> "MASTER"
    DifficultyType.REMASTER -> "RE:MASTER"
    DifficultyType.UTAGE -> "宴会場"
    DifficultyType.UTAGE_PLAYER2 -> "宴会場 2P"
    DifficultyType.UNKNOWN -> "?"
}

@Composable
private fun SongCardPreviewDialog(
    song: SongData,
    initialChartIndex: Int,
    onDismiss: () -> Unit,
    onSavedToast: (String) -> Unit,
    onError: (String) -> Unit
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val chartsDesc = remember(song) { song.resolvedCharts.reversed() }

    val fitDiffs = remember(song.id, store.chartStats) {
        if (!song.isUtage && song.numericId > 0) {
            val map = HashMap<Int, Double>()
            store.chartStats[song.numericId]?.forEachIndexed { idx, entry ->
                entry.fitDiff?.let { map[idx] = it }
            }
            map
        } else {
            emptyMap()
        }
    }

    var selectedChartIndex by rememberSaveable(song.id, initialChartIndex) { mutableIntStateOf(initialChartIndex) }
    var cardBitmap by remember(song.id) { mutableStateOf<Bitmap?>(null) }
    var cachedCover by remember(song.id) { mutableStateOf<Bitmap?>(null) }
    var notice by remember(song.id) { mutableStateOf<String?>(null) }
    var isRendering by remember(song.id) { mutableStateOf(true) }

    LaunchedEffect(song.id, selectedChartIndex, store.serverRegion) {
        isRendering = true
        try {
            val result = SongCardRenderer.render(
                context = context,
                song = song,
                selectedChartIndex = selectedChartIndex,
                region = store.serverRegion,
                fitDiffsByIndex = fitDiffs,
                preloadedCover = cachedCover
            )
            if (result.coverImage != null) {
                cachedCover = result.coverImage
            }
            val old = cardBitmap
            cardBitmap = result.image
            if (old != null && old !== result.image && !old.isRecycled) {
                old.recycle()
            }
            if (result.usedFallbackCover && notice == null) {
                notice = "封面加载超时，已使用占位图"
            }
        } catch (err: Throwable) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            onError(err.message ?: "生成曲目卡片失败")
        } finally {
            isRendering = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cardBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    val activeChart = SongCardRenderer.resolvedSelectedChart(song, selectedChartIndex)
    val suffix = activeChart?.let { "_${it.difficulty.shortName}" }.orEmpty()

    PhotoPreviewDialog(
        title = "分享曲目卡片",
        bitmap = cardBitmap,
        fileNamePrefix = "MaimaiData_Song_${song.id}$suffix",
        onDismiss = onDismiss,
        notice = notice,
        bottomAccessory = if (chartsDesc.size > 1) {
            {
                Surface(
                    shape = RoundedCornerShape(AppTheme.Radius.card),
                    color = Color.White.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(AppTheme.Space.s),
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        val chipShape = RoundedCornerShape(AppTheme.Radius.chip)
                        chartsDesc.forEach { chart ->
                            val isSelected = chart.index == selectedChartIndex
                            val style = difficultyBadgeAppearance(
                                difficulty = chart.difficulty,
                                isSelected = isSelected,
                                isSwitcher = true
                            )
                            val label = if (song.isUtage) {
                                chart.kanji ?: chart.difficulty.shortName
                            } else {
                                chart.difficulty.shortName
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(chipShape)
                                    .background(style.fill, chipShape)
                                    .then(if (style.border != null) Modifier.border(1.dp, style.border, chipShape) else Modifier)
                                    .clickable(enabled = !isRendering) {
                                        if (selectedChartIndex != chart.index) {
                                            selectedChartIndex = chart.index
                                        }
                                    }
                                    .padding(vertical = 7.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                AppAutoShrinkText(
                                    text = label,
                                    style = AppTheme.AppTypography.caption2Bold,
                                    color = style.foreground,
                                    minScale = 0.72f
                                )
                                AppAutoShrinkText(
                                    text = chart.level,
                                    style = AppTheme.AppTypography.caption2,
                                    color = style.foreground,
                                    minScale = 0.72f
                                )
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
        onSavedToast = onSavedToast,
        onError = onError
    )
}

// MARK: - Tab 1: 谱面概览 (Exact iOS overviewSection parity)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun OverviewSection(
    song: SongData,
    chart: ResolvedChart,
    onCopyText: (String, String) -> Unit
) {
    val store = LocalDataStore.current
    val record = store.record(song.numericId, chart.recordLevelIndex)
    val fitDiff = if (!song.isUtage) store.fitDiff(song.numericId, chart.index) else null
    val (versionAsset, versionFallback) = MaimaiConstants.activeServerVersionDisplay(
        info = song.basicInfo,
        region = store.serverRegion
    )

    val dsTileTitle = chart.oldDs?.let { old ->
        String.format(Locale.US, "定数 (旧%.1f)", old)
    } ?: "谱面定数"

    val aliases = remember(song.id, song.alias) {
        if (song.alias.isNullOrEmpty()) {
            emptyList()
        } else {
            val titleKey = song.title.trim()
            song.alias
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(titleKey, ignoreCase = true) }
        }
    }

    val hasCharter = chart.charter.isNotBlank() && chart.charter != "-"

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
    ) {
        // 1. 谱面信息 Card (Metric Strip + Chart Rows)
        AppSectionCard(title = "谱面信息") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
            ) {
                AppMetricStrip(
                    metrics = listOf(
                        AppMetric(title = dsTileTitle, highlight = true) {
                            val old = chart.oldDs
                            if (old != null) {
                                val isUp = old < chart.ds
                                val deltaColor = if (isUp) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = String.format(Locale.US, "%.1f", chart.ds),
                                        style = AppTheme.AppTypography.sectionMetric,
                                        color = deltaColor,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = if (isUp) "↑" else "↓",
                                        style = AppTheme.AppTypography.captionBold,
                                        color = deltaColor,
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .offset(x = 11.dp)
                                    )
                                }
                            } else {
                                Text(
                                    text = String.format(Locale.US, "%.1f", chart.ds),
                                    style = AppTheme.AppTypography.sectionMetric,
                                    color = AppTheme.accentText,
                                    maxLines = 1
                                )
                            }
                        },
                        AppMetric(
                            title = "水鱼拟合定数",
                            value = fitDiff?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                        ),
                        AppMetric(title = "收录版本") {
                            val resId = versionAsset?.let { MaimaiConstants.drawableResId(it) }
                            if (resId != null) {
                                Image(
                                    painter = painterResource(resId),
                                    contentDescription = versionFallback,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .widthIn(max = 88.dp)
                                        .height(28.dp)
                                )
                            } else {
                                Text(
                                    text = versionFallback,
                                    style = AppTheme.AppTypography.inlineAction,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    ),
                    valueSlotHeight = 28.dp
                )

                if (song.isUtage && !hasCharter) {
                    AppInsetGroup {
                        DetailRow(title = "我的成绩") {
                            RecordSummarySlot(record = record, region = store.serverRegion)
                        }
                    }
                } else {
                    val displayCharter = if (hasCharter) chart.charter else "—"
                    AppInsetGroup {
                        DetailRow(
                            title = "谱面作者",
                            onLongPress = if (hasCharter) {
                                { onCopyText(chart.charter, "谱面作者") }
                            } else {
                                null
                            }
                        ) {
                            Text(
                                text = displayCharter,
                                style = AppTheme.AppTypography.rowTitle,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.End
                            )
                        }

                        AppInsetDivider()

                        DetailRow(title = "我的成绩") {
                            RecordSummarySlot(record = record, region = store.serverRegion)
                        }
                    }
                }
            }
        }

        // 2. Utage 谱面说明 Card
        if (song.isUtage && !hasCharter) {
            val desc = song.comment?.takeIf { it.isNotBlank() }
            AppSectionCard(title = "谱面说明") {
                Text(
                    text = desc ?: "暂无说明",
                    style = AppTheme.AppTypography.rowTitle,
                    color = if (desc == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { base ->
                            if (desc != null) {
                                base.copyOnLongPress("谱面说明") { onCopyText(desc, "谱面说明") }
                            } else {
                                base
                            }
                        }
                )
            }
        }

        // 3. 物量分布 Card (5 bars: Tap, Hold, Slide, Touch, Break)
        if (!song.isUtage) {
            ChartNotesBarCard(chart = chart)
        }

        // 4. 歌曲别名 Card
        if (aliases.isNotEmpty()) {
            AppSectionCard(title = "歌曲别名") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    aliases.forEach { alias ->
                        GenreCapsuleTag(
                            genre = song.basicInfo.genre,
                            regularSize = true,
                            text = alias,
                            modifier = Modifier
                                .clip(CircleShape)
                                .copyOnLongPress("别名") { onCopyText(alias, "别名") }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DetailRow(
    title: String,
    onLongPress: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 42.dp)
            .let { base ->
                if (onLongPress != null) {
                    base.copyOnLongPress(title, onLongPress)
                } else {
                    base
                }
            }
            .padding(vertical = AppTheme.itemSpacing),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        Text(
            text = title,
            style = AppTheme.AppTypography.inlineAction,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.weight(1f))
        content()
    }
}

@Composable
private fun RecordSummarySlot(
    record: ProberRecord?,
    region: MaimaiConstants.ServerRegion
) {
    if (record != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Text(
                text = String.format(Locale.US, "%.4f%%", record.achievements),
                style = AppTheme.AppTypography.rowMetric,
                color = MaterialTheme.colorScheme.onSurface
            )
            RecordStatusBadges(
                record = record,
                regularSize = true,
                region = region
            )
        }
    } else {
        Text(
            text = "暂无成绩",
            style = AppTheme.AppTypography.body,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ChartNotesBarCard(
    chart: ResolvedChart
) {
    val total = chart.totalNotes
    val rows = remember(chart) {
        listOf(
            Triple("Tap", chart.tap, AppTheme.Palette.noteTap),
            Triple("Hold", chart.hold, AppTheme.Palette.noteHold),
            Triple("Slide", chart.slide, AppTheme.Palette.noteSlide),
            Triple("Touch", chart.touch, AppTheme.Palette.noteTouch),
            Triple("Break", chart.breakCount, AppTheme.Palette.noteBreak)
        )
    }

    AppSectionCard(
        title = "物量分布",
        subtitle = "各类型音符占本谱面总物量比例",
        trailing = {
            Text(
                text = "共 ${chart.totalNotes} Notes",
                style = AppTheme.AppTypography.captionMeta,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            rows.forEach { (label, value, color) ->
                val ratio = if (total > 0) {
                    (value.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val animatedRatio by animateFloatAsState(
                    targetValue = ratio,
                    animationSpec = tween(durationMillis = 260),
                    label = "note_bar_$label"
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$label $value 个"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                ) {
                    Row(
                        modifier = Modifier.width(53.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(color)
                        )
                        Text(
                            text = label,
                            style = AppTheme.AppTypography.captionMeta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(40.dp)
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .height(10.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                    ) {
                        if (value > 0) {
                            val barW = (maxWidth * animatedRatio).coerceAtLeast(6.dp)
                            Box(
                                modifier = Modifier
                                    .width(barW)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(color)
                            )
                        }
                    }

                    Text(
                        text = "$value",
                        style = AppTheme.AppTypography.captionMeta,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(40.dp)
                    )
                }
            }
        }
    }
}

// MARK: - Tab 2: Push Planner Card (top) + Rating Tier Table (bottom)

@Composable
private fun RatingSection(
    song: SongData,
    chart: ResolvedChart,
    toastState: ToastState
) {
    val store = LocalDataStore.current

    if (song.isUtage || chart.ds <= 0.0) {
        AppSectionCard(title = "分段 Rating 对照") {
            Text(
                text = "宴会场谱面不计入 Rating",
                style = AppTheme.AppTypography.body,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val eligibleCharts = remember(song) { ScoreRecommender.planEligibleCharts(song) }
    val record = store.record(song.numericId, chart.index)
    val showB50 = store.isLoggedIn
    val baseline = if (showB50) store.b50BaselineRating(song, chart.index) else null
    val rows = remember(chart.ds, record, baseline, store.serverRegion) {
        RatingCalculator.buildTierRows(
            ds = chart.ds,
            currentAchievement = record?.achievements,
            currentIsAP = record?.isAllPerfect == true,
            b50BaselineRating = baseline,
            includeAPBonusRow = store.serverRegion.usesAPBonus
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
    ) {
        if (eligibleCharts.isNotEmpty()) {
            PushPlannerCard(
                song = song,
                eligibleCharts = eligibleCharts,
                toastState = toastState
            )
        }

        AppSectionCard(
            title = "分段 Rating 对照",
            trailing = {
                AppCapsuleLabel(text = String.format(Locale.US, "定数 %.1f", chart.ds))
            }
        ) {
            RatingTierTable(
                rows = rows,
                showB50Column = showB50,
                region = store.serverRegion
            )
        }
    }
}

@Composable
private fun PushPlannerCard(
    song: SongData,
    eligibleCharts: List<ResolvedChart>,
    toastState: ToastState
) {
    val store = LocalDataStore.current
    val potential = remember(song, store.isLoggedIn, store.records, store.best50Summary) {
        if (store.isLoggedIn) {
            ScoreRecommender.pushPotential(song, store.records, store.best50Summary)
        } else {
            null
        }
    }

    AppSectionCard(title = "推分规划") {
        when {
            store.isLoadingLocalData -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = AppTheme.Space.s),
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.accent
                    )
                    Text(
                        text = "读取成绩中…",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            !store.isLoggedIn -> {
                val ordered = remember(eligibleCharts) {
                    eligibleCharts.sortedByDescending { it.index }
                }
                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                    AppInsetGroup {
                        ordered.forEachIndexed { idx, item ->
                            if (idx > 0) AppInsetDivider()
                            PlanHeaderRow(
                                song = song,
                                chart = item,
                                isRecommended = false,
                                toastState = toastState,
                                modifier = Modifier.padding(vertical = AppTheme.Space.s)
                            )
                        }
                    }
                    Text(
                        text = "绑定档案后显示加分空间",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            potential != null -> {
                // Fixed descending difficulty order: Re:MAS -> MAS -> EXP
                val pushableOrdered = remember(potential.pushable) {
                    potential.pushable.sortedByDescending { it.chart.index }
                }
                val markedNoGain = potential.charts
                    .filter { item ->
                        !item.isPushable &&
                            store.recommendPlanStatus(song.numericId, item.chart.index) != RecommendPlanStatus.NONE
                    }
                    .sortedByDescending { it.chart.index }

                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)) {
                    if (pushableOrdered.isEmpty()) {
                        Text(
                            text = "推至 SSS+ 暂无加分",
                            style = AppTheme.AppTypography.body,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val showRecommendTag = pushableOrdered.size > 1
                        AppInsetGroup {
                            pushableOrdered.forEachIndexed { idx, item ->
                                if (idx > 0) AppInsetDivider()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = AppTheme.itemSpacing),
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    PlanHeaderRow(
                                        song = song,
                                        chart = item.chart,
                                        isRecommended = showRecommendTag && item.chart.index == potential.recommendedChartIndex,
                                        toastState = toastState
                                    )
                                    CompactGainStrip(tiers = item.tiers.take(3))
                                }
                            }
                        }

                        if (pushableOrdered.size > 1) {
                            Text(
                                text = "各难度加分单独计算，不直接叠加",
                                style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (markedNoGain.isNotEmpty()) {
                        if (pushableOrdered.isNotEmpty()) {
                            Text(
                                text = "已标记",
                                style = AppTheme.AppTypography.captionBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AppInsetGroup {
                            markedNoGain.forEachIndexed { idx, item ->
                                if (idx > 0) AppInsetDivider()
                                MarkedNoGainInlineRow(song = song, chart = item.chart, toastState = toastState)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanHeaderRow(
    song: SongData,
    chart: ResolvedChart,
    isRecommended: Boolean,
    toastState: ToastState,
    modifier: Modifier = Modifier
) {
    val store = LocalDataStore.current
    val status = store.recommendPlanStatus(song.numericId, chart.index)
    val isPinned = status == RecommendPlanStatus.PINNED
    val isExcluded = status == RecommendPlanStatus.EXCLUDED
    val shortLabel = String.format(Locale.US, "%s %.1f", chart.difficulty.shortName, chart.ds)
    val longLabel = String.format(Locale.US, "%s %.1f", difficultyLongName(chart.difficulty), chart.ds)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        DifficultyLevelBadge(difficulty = chart.difficulty, text = shortLabel)
        if (isRecommended) {
            AppCapsuleLabel(text = "推荐", tint = AppTheme.Palette.deltaDown, style = CapsuleStyle.Compact)
        }
        Spacer(modifier = Modifier.weight(1f))
        AppInlineButton(
            title = if (isPinned) "已规划" else "加入规划",
            icon = if (isPinned) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
            tint = AppTheme.accent,
            isSolidActive = isPinned
        ) {
            store.toggleRecommendPinned(song.numericId, chart.index)
            toastState.show(if (isPinned) "已将 $longLabel 移出规划清单" else "已将 $longLabel 加入规划清单")
        }
        AppInlineButton(
            title = if (isExcluded) "恢复" else "排除",
            icon = if (isExcluded) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            tint = if (isExcluded) AppTheme.accent else AppTheme.destructive
        ) {
            store.toggleRecommendExcluded(song.numericId, chart.index)
            toastState.show(if (isExcluded) "已恢复 $longLabel 的推荐" else "已将 $longLabel 移入排除列表")
        }
    }
}

@Composable
private fun CompactGainStrip(tiers: List<RatingGainTier>) {
    val maxVisibleGain = tiers.maxOfOrNull { it.gain } ?: 0
    AppMetricStrip(
        metrics = tiers.map { tier ->
            AppMetric(
                title = tier.label,
                value = "+${tier.gain}",
                highlight = tier.gain == maxVisibleGain
            )
        }
    )
}

@Composable
private fun MarkedNoGainInlineRow(
    song: SongData,
    chart: ResolvedChart,
    toastState: ToastState
) {
    val store = LocalDataStore.current
    val status = store.recommendPlanStatus(song.numericId, chart.index)
    val shortLabel = String.format(Locale.US, "%s %.1f", chart.difficulty.shortName, chart.ds)
    val longLabel = String.format(Locale.US, "%s %.1f", difficultyLongName(chart.difficulty), chart.ds)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = AppTheme.Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        DifficultyLevelBadge(difficulty = chart.difficulty, text = shortLabel)
        Spacer(modifier = Modifier.weight(1f))
        if (status == RecommendPlanStatus.PINNED) {
            AppInlineButton(
                title = "移出规划",
                icon = Icons.Rounded.BookmarkRemove,
                isNeutral = true
            ) {
                store.toggleRecommendPinned(song.numericId, chart.index)
                toastState.show("已将 $longLabel 移出规划清单")
            }
        } else if (status == RecommendPlanStatus.EXCLUDED) {
            AppInlineButton(
                title = "恢复推荐",
                icon = Icons.Rounded.Visibility,
                tint = AppTheme.accent
            ) {
                store.toggleRecommendExcluded(song.numericId, chart.index)
                toastState.show("已恢复 $longLabel 的推荐")
            }
        }
    }
}

// MARK: - Tab 3: 容错参考 (Exact iOS ChartToleranceCard parity)

@Composable
private fun ChartToleranceCard(
    metrics: ResolvedChart.ToleranceMetrics,
    finaleTheoreticalMax: Double?,
    tintColor: Color
) {
    fun pct(ratio: Double): String = String.format(Locale.US, "%.4f%%", ratio * 100.0)

    AppSectionCard(
        title = "容错扣分参考",
        subtitle = "各判定单项损失达成率"
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            AppInsetGroup(style = AppInsetStyle.Filled) {
                ToleranceRow(label = "音符", values = listOf("Great", "Good", "Miss"), isHeader = true)
                AppInsetDivider()
                ToleranceRow(
                    label = "Tap",
                    values = listOf(pct(metrics.tapGreat), pct(metrics.tapGood), pct(metrics.tapMiss))
                )
                AppInsetDivider()
                ToleranceRow(
                    label = "Hold",
                    values = listOf(pct(metrics.holdGreat), pct(metrics.holdGood), pct(metrics.holdMiss))
                )
                AppInsetDivider()
                ToleranceRow(
                    label = "Slide",
                    values = listOf(pct(metrics.slideGreat), pct(metrics.slideGood), pct(metrics.slideMiss))
                )
            }

            val p50 = metrics.breakPerfect50
            val p100 = metrics.breakPerfect100
            val g4x = metrics.breakGreat4x
            val g3x = metrics.breakGreat3x
            val g25x = metrics.breakGreat25x
            val bGood = metrics.breakGood
            val bMiss = metrics.breakMiss

            if (p50 != null && p100 != null && g4x != null && g3x != null && g25x != null && bGood != null && bMiss != null) {
                Text(
                    text = "Break（绝赞）单项扣分",
                    style = AppTheme.AppTypography.inlineAction,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )

                AppInsetGroup(style = AppInsetStyle.Filled) {
                    BreakLossRow {
                        BreakLossCell("Perfect", pct(p50), Modifier.weight(1f), AppTheme.Palette.judgePerfect, "-50")
                        AppInsetColumnDivider()
                        BreakLossCell("Perfect", pct(p100), Modifier.weight(1f), AppTheme.Palette.judgePerfect, "-100")
                    }
                    AppInsetDivider()
                    BreakLossRow {
                        BreakLossCell("Great", pct(g4x), Modifier.weight(1f), AppTheme.Palette.judgeGreat, "4x")
                        AppInsetColumnDivider()
                        BreakLossCell("Great", pct(g3x), Modifier.weight(1f), AppTheme.Palette.judgeGreat, "3x")
                        AppInsetColumnDivider()
                        BreakLossCell("Great", pct(g25x), Modifier.weight(1f), AppTheme.Palette.judgeGreat, "2.5x")
                    }
                    AppInsetDivider()
                    BreakLossRow {
                        BreakLossCell("Good", pct(bGood), Modifier.weight(1f))
                        AppInsetColumnDivider()
                        BreakLossCell("Miss", pct(bMiss), Modifier.weight(1f))
                    }
                }
            }

            if (finaleTheoreticalMax != null) {
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = tintColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "FiNALE 旧框理论值（全 2600）：%.2f%%",
                            finaleTheoreticalMax
                        ),
                        style = AppTheme.AppTypography.captionMeta,
                        color = tintColor
                    )
                }
            }
        }
    }
}

@Composable
private fun BreakLossRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun BreakLossCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    badge: String? = null
) {
    Column(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.itemSpacing),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            AppAutoShrinkText(
                text = label,
                style = AppTheme.AppTypography.caption2Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minScale = 0.75f,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (badge != null) {
                AppCapsuleLabel(text = badge, tint = tint, style = CapsuleStyle.Compact)
            }
        }
        AppAutoShrinkText(
            text = "-$value",
            style = AppTheme.AppTypography.captionMeta,
            color = MaterialTheme.colorScheme.onSurface,
            minScale = 0.8f
        )
    }
}

@Composable
private fun ToleranceRow(
    label: String,
    values: List<String>,
    isHeader: Boolean = false
) {
    val textStyle = if (isHeader) AppTheme.AppTypography.captionBold else AppTheme.AppTypography.captionMono
    val textColor = if (isHeader) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AppTheme.Space.m, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        Text(
            text = label,
            style = textStyle,
            color = textColor,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(48.dp)
        )
        values.forEach { v ->
            Text(
                text = if (isHeader) v else "-$v",
                style = textStyle,
                color = textColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
