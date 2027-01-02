package dev.sorrowrain.starfold.views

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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.copyOnLongPress
import dev.sorrowrain.starfold.components.AppAutoShrinkText
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppDropdownMenu
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppErrorDialog
import dev.sorrowrain.starfold.components.AppFavoriteButton
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetColumnDivider
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetStyle
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppMetric
import dev.sorrowrain.starfold.components.AppMetricStrip
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSegmentedPager
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.CapsuleStyle
import dev.sorrowrain.starfold.components.DifficultyLevelBadge
import dev.sorrowrain.starfold.components.GenreCapsuleTag
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.components.PreviewDifficultyPicker
import dev.sorrowrain.starfold.components.QueueChartButton
import dev.sorrowrain.starfold.components.RatingTierTable
import dev.sorrowrain.starfold.components.RecordStatusBadges
import dev.sorrowrain.starfold.components.SongCoverBadgeView
import dev.sorrowrain.starfold.components.SongCoverSize
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.components.difficultyBadgeAppearance
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.ResolvedChart
import dev.sorrowrain.starfold.models.SongChartSelection
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.SongRatingComparison
import dev.sorrowrain.starfold.bridges.PhotoPreviewDialog
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.OriginalCoverRequest
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.RecommendPlanStatus
import dev.sorrowrain.starfold.services.ScoreRecommender
import dev.sorrowrain.starfold.services.SongCardRenderer
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import java.util.Locale

/**
 * Exact 3-tab layout matching iOS `SongDetailView.swift`:
 * 1. `谱面概览` (Chart Info 3 tiles + 2-row Charter/Record inset + Utage comment or chart tags + 5-bar Notes + Aliases)
 * 2. `Rating 与推分` (song-wide comparison and the selected chart's RatingTierTable)
 * 3. `容错参考` (4-column Tap/Hold/Slide loss table + 2-3-2 Break cells + SD FiNALE max)
 */
private enum class DetailTab(val title: String) {
    OVERVIEW("谱面概览"),
    RATING("Rating 与推分"),
    TOLERANCE("容错参考")
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class
)
@Composable
internal fun SongDetailScreen(
    initialSelection: SongChartSelection,
    onOpenChart: (String, Int, Int, String) -> Unit,
    onBack: () -> Unit
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val toastState = rememberToastState()

    var selection by rememberSaveable(initialSelection) { mutableStateOf(initialSelection) }
    val current = selection
    val activeSongId = current.songId
    val song = remember(activeSongId, store.catalogRevision, store.songsById, store.songs) {
        store.songById(activeSongId)?.takeIf { it.id == activeSongId && it.isDisabled != true }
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

    if (song == null || !current.matches(song)) {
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
                            title = "当前曲库没有原谱种",
                            description = "请返回曲库重新选择曲目"
                        )
                    }
                }
            }
        }
        return
    }

    val chartsDesc = remember(song) { song.resolvedCharts.reversed() }
    val activeChart = remember(song, current) { current.chart(song) }
    SideEffect {
        if (activeChart == null) showSongCardPreview = false
    }

    val isFav = store.isFavorite(song)
    val counterpart = store.counterpartSong(song)
    val selectDifficulty: (Int) -> Unit = { index ->
        if (selection == current) current.selecting(index, song)?.let { selection = it }
    }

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
                            ) {
                                if (selection == current && store.songById(song.id)?.let(current::matches) == true) {
                                    store.toggleFavorite(song)
                                }
                            }
                            IconButton(onClick = {
                                if (selection == current && activeChart != null) showSongCardPreview = true
                                else toastState.show("请选择可用的难度", isError = true)
                            }) {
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
                                    if (selection == current) current.switching(target)?.let { selection = it }
                                },
                                onCopyText = copyToClipboard
                            )
                        }
                    }

                    if (chartsDesc.isNotEmpty()) {
                        // 2. Difficulty Switcher Row
                        item(key = "difficulty_selector") {
                            Box(modifier = Modifier.padding(horizontal = AppTheme.pagePadding)) {
                                DifficultySelectorRow(
                                    song = song,
                                    chartsDesc = chartsDesc,
                                    selectedChartIndex = current.index,
                                    onSelectChart = selectDifficulty
                                )
                            }
                        }
                    }

                    if (activeChart == null) {
                        item(key = "missing_difficulty") {
                            Text(
                                text = if (chartsDesc.isEmpty()) "当前谱种暂无可用谱面" else "该难度暂不可用，请重新选择难度",
                                style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = AppTheme.pagePadding)
                            )
                        }
                    } else {
                        if (song.isUtage) {
                            item(key = "utage_overview") {
                                Box(modifier = Modifier.padding(horizontal = AppTheme.pagePadding)) {
                                    OverviewSection(
                                        song = song,
                                        chart = activeChart,
                                        onOpenChart = onOpenChart,
                                        onCopyText = copyToClipboard
                                    )
                                }
                            }
                        } else {
                            // 3. 3-Way Segmented Pager: 谱面概览 | Rating 与推分 | 容错参考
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
                                            onOpenChart = onOpenChart,
                                            onCopyText = copyToClipboard
                                        )
                                        DetailTab.RATING -> RatingSection(
                                            song = song,
                                            chart = activeChart,
                                            toastState = toastState,
                                            isSelected = { selection == current && current.index == activeChart.index },
                                            onSelectChart = selectDifficulty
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

    if (showSongCardPreview && activeChart != null) {
        // Match the iOS sheet's snapshot while the catalog updates in the background.
        SongCardPreviewDialog(
            song = remember(song.id) { song },
            initialChartIndex = remember(song.id) { activeChart.index },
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
    var ambientCover by remember(OriginalCoverRequest(song), LocalCatalogRegion.current) { mutableStateOf<Bitmap?>(null) }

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
                Brush.horizontalGradient(listOf(surface.copy(alpha = 0.22f), surface.copy(alpha = 0.7f)))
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

    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        AppDenseFontScale {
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
                        .padding(vertical = 9.dp, horizontal = AppTheme.Space.xs),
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

// Key retries by the last miss so incoming revisions never interrupt a render in progress.
internal data class SongCardPreviewRequest(val index: Int, val retryAfter: Long?)

internal fun songCardPreviewRequest(
    selectedIndex: Int, renderedIndex: Int?, missingRevision: Long?, coverRevision: Long
): SongCardPreviewRequest? = when {
    selectedIndex != renderedIndex -> SongCardPreviewRequest(selectedIndex, null)
    missingRevision != null && missingRevision != coverRevision -> SongCardPreviewRequest(selectedIndex, missingRevision)
    else -> null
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

    val fitDiffs = remember(song.id) {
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
    val region = store.serverRegion
    val revision = CatalogAssetChanges.coverRevision.collectAsState().value
    var renderedCard by remember(song, region) { mutableStateOf<SongCardRenderer.RenderResult?>(null) }
    var missingRevision by remember(song, region) { mutableStateOf<Long?>(null) }
    val request = songCardPreviewRequest(selectedChartIndex, renderedCard?.renderedChartIndex, missingRevision, revision)

    LaunchedEffect(song, region, request) {
        if (request == null) return@LaunchedEffect
        val requestedIndex = request.index
        val previous = renderedCard
        try {
            val result = SongCardRenderer.render(
                context = context,
                song = song,
                selectedChartIndex = requestedIndex,
                region = region,
                fitDiffsByIndex = fitDiffs,
                userInitiated = request.retryAfter == null
            )
            if (requestedIndex != selectedChartIndex) return@LaunchedEffect
            // Published bitmaps can still be in use by Compose or an in-flight share/save.
            // Drop the reference and let the last consumer release the pixels.
            missingRevision = if (result.usedFallbackCover) revision else null
            if (request.retryAfter != null && result.usedFallbackCover) return@LaunchedEffect
            renderedCard = result
        } catch (err: Throwable) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            if (requestedIndex != selectedChartIndex) return@LaunchedEffect
            if (request.retryAfter != null) missingRevision = revision
            if (previous == null) onDismiss() else selectedChartIndex = previous.renderedChartIndex
            onError(err.message ?: "生成曲目卡片失败")
        }
    }

    val prefix = SongCardRenderer.exportFilePrefix(song, selectedChartIndex, renderedCard?.renderedChartIndex)

    PhotoPreviewDialog(
        title = "分享曲目卡片",
        bitmap = renderedCard?.image,
        fileNamePrefix = prefix,
        onDismiss = onDismiss,
        renderProgress = if (prefix == null && renderedCard != null) "切换难度…" else null,
        notice = if (renderedCard?.usedFallbackCover == true) "封面加载超时，已使用占位图" else null,
        bottomAccessory = if (chartsDesc.size > 1) {
            {
                PreviewDifficultyPicker(
                    charts = chartsDesc,
                    selectedIndex = selectedChartIndex,
                    enabled = prefix != null
                ) { index ->
                    selectedChartIndex = index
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
    onOpenChart: (String, Int, Int, String) -> Unit,
    onCopyText: (String, String) -> Unit
) {
    val store = LocalDataStore.current
    val rawRecord = store.record(song.numericId, chart.recordLevelIndex)
    val conflict = ScoreRecommender.hasScoreConflict(song, chart.index, store.recordsByKey, store.best50Summary)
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
                        RecordRow(rawRecord, onOpenChart)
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

                        if (conflict) {
                            DetailRow("我的成绩") {
                                Text("成绩待核对", style = AppTheme.AppTypography.body,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            RecordRow(rawRecord, onOpenChart)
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

        // 3. 谱面标签 and 物量分布
        if (!song.isUtage) {
            store.chartTags.detail(song, chart.index, rawRecord, conflict)?.let { detail ->
                key(detail) { ChartTagLine(detail) }
            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartTagLine(detail: ChartTagIndex.Detail) {
    var showFeedback by rememberSaveable { mutableStateOf(false) }
    AppSectionCard(title = "谱面标签", trailing = {
        AppInlineButton("反馈", modifier = Modifier.semantics { contentDescription = "反馈谱面标签" }) {
            showFeedback = true
        }
    }) {
        val description = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = detail.accessibilityLabel }
        if (detail.displayTags.isEmpty()) {
            Text(detail.tagText, style = AppTheme.AppTypography.bodySecondary,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = description)
        } else {
            FlowRow(
                modifier = description,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                detail.displayTags.forEach { label ->
                    AppCapsuleLabel(text = label, isNeutral = label != detail.style?.title, style = CapsuleStyle.Filter)
                }
            }
        }
    }
    if (showFeedback) FeedbackSheet(chart = detail, onDismiss = { showFeedback = false })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordRow(record: ProberRecord?, onOpenChart: (String, Int, Int, String) -> Unit) {
    val store = LocalDataStore.current
    val id = store.activeIdentity?.id
    val open = if (record != null && id != null) {
        { onOpenChart(id, record.songId, record.levelIndex, record.type) }
    } else null
    DetailRow(title = "我的成绩", onClick = open) {
        RecordSummarySlot(record = record, region = store.serverRegion)
        if (open != null) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DetailRow(
    title: String,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 42.dp)
            .then(if (onClick == null) Modifier else Modifier.clickable(
                role = Role.Button, onClickLabel = "查看单谱记录", onClick = onClick))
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

// MARK: - Tab 2: Compare the song's charts, then inspect the selected chart's table

private class DetailPlan(
    val comparison: SongRatingComparison,
    val scope: String,
    val ready: Boolean,
    val hasScores: Boolean,
    val canEdit: Boolean,
    val available: Set<Int>,
    val isCurrent: () -> Boolean
)

@Composable
private fun detailPlan(song: SongData, chart: ResolvedChart, isSelected: () -> Boolean): DetailPlan {
    val store = LocalDataStore.current
    val scope = store.ratingScope
    val revision = store.ratingRevision
    val catalog = store.catalogRevision
    val input = store.ratingInput
    val ready = store.ratingCatalogReady && !store.isRestoringCachedRecords
    val records = store.recordsByKey
    val best = store.best50Summary
    val region = store.serverRegion
    val hasScores = ready && input.hasScores
    val excluded = store.recommendExcludedKeys
    val available = song.charts.indices.filter { index ->
        ChartRef(song, index).resolve(input) != null
    }.toSet()
    val marked = song.charts.indices.filter { index ->
        store.isQueued(ChartRef(song, index))
    }.toSet()
    val comparison = remember(song, chart.index, hasScores, records, best, region, excluded, marked) {
        ScoreRecommender.detailComparison(
            song, chart.index, records, best, hasScores, region.usesAPBonus,
            excludedKeys = excluded, markedIndices = marked
        )
    }
    return DetailPlan(comparison, scope, ready, hasScores, ready && store.ratingCanSetGoals, available) {
        isSelected() && store.ratingScope == scope && store.ratingRevision == revision && store.catalogRevision == catalog
    }
}

@Composable
private fun RatingSection(
    song: SongData, chart: ResolvedChart, toastState: ToastState, isSelected: () -> Boolean, onSelectChart: (Int) -> Unit
) {
    val store = LocalDataStore.current
    val plan = detailPlan(song, chart, isSelected)
    val comparison = plan.comparison
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
        AppSectionCard(title = "推分空间") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                AppDenseFontScale {
                    AppInsetGroup(style = AppInsetStyle.Filled) {
                        comparison.rows.forEachIndexed { position, row ->
                            if (position > 0) AppInsetDivider()
                            key(row.chart.index, plan.scope, store.ratingRevision, store.catalogRevision) {
                                ComparisonRow(song, row, row.chart.index == chart.index, plan, toastState) {
                                    if (plan.isCurrent()) onSelectChart(row.chart.index)
                                }
                            }
                        }
                    }
                }
                if (!plan.hasScores) {
                    if (store.isLoadingLocalData || store.isRestoringCachedRecords) {
                        Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                            verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(AppTheme.Space.l), strokeWidth = 2.dp)
                            Text("读取成绩中…", style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        val hint = when {
                            !plan.ready -> "当前区服曲库未就绪"
                            store.isLoggedIn -> "同步成绩后显示加分空间"
                            else -> "绑定档案后显示加分空间"
                        }
                        Text(hint, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (comparison.tierRows.isNotEmpty()) {
            AppSectionCard(title = "分段 Rating 对照", trailing = { ConstantBadge(song, chart) }) {
                AppDenseFontScale {
                    RatingTierTable(rows = comparison.tierRows, showB50Column = comparison.showB50, region = store.serverRegion)
                }
            }
        }
    }
}

@Composable
private fun ConstantBadge(song: SongData, chart: ResolvedChart) {
    val value = if (chart.ds.isFinite() && chart.ds > 0.0) String.format(Locale.US, "%.1f", chart.ds) else "—"
    DifficultyLevelBadge(chart.difficulty, value,
        modifier = Modifier.clearAndSetSemantics { contentDescription = PracticePicker.badge(song, chart.index) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComparisonRow(
    song: SongData, row: SongRatingComparison.Row, active: Boolean, plan: DetailPlan,
    toastState: ToastState, onSelect: () -> Unit
) {
    val store = LocalDataStore.current
    val chart = row.chart
    val status = store.recommendPlanStatus(song.numericId, chart.index)
    val recommended = plan.comparison.recommendedChartIndex == chart.index
    val label = PracticePicker.badge(song, chart.index)
    val score = when {
        row.conflict -> "成绩待核对"
        row.record != null -> ArchiveDisplay.achievement(row.record.achievements)
        plan.hasScores -> "未游玩"
        else -> "暂无成绩"
    }
    Column(
        Modifier.fillMaxWidth().padding(AppTheme.Space.s),
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f)
                    .semantics(mergeDescendants = true) { selected = active }
                    .clickable(role = Role.Button, onClickLabel = "查看这张谱面的分段 Rating 对照", onClick = onSelect)
                    .padding(start = AppTheme.Space.s),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                FlowRow(
                    itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    ConstantBadge(song, chart)
                    Text(score, style = AppTheme.AppTypography.captionMono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (recommended) {
                        AppCapsuleLabel("推荐", tint = AppTheme.Palette.deltaDown, style = CapsuleStyle.Compact)
                    } else if (status == RecommendPlanStatus.EXCLUDED) {
                        AppCapsuleLabel("已排除", isNeutral = true, style = CapsuleStyle.Compact)
                    }
                }
                if (row.tiers.isEmpty()) {
                    val message = when {
                        row.conflict -> null
                        !chart.ds.isFinite() || chart.ds <= 0.0 -> "当前谱面暂无定数"
                        row.apOnlyGain != null -> "仅 AP 可加 ${row.apOnlyGain} 分"
                        plan.hasScores && row.eligible -> "暂无加分"
                        else -> null
                    }
                    if (message != null) Text(message, style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ComparisonActions(song, row, status, plan, toastState)
        }
        if (row.tiers.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                    .clickable(role = Role.Button, onClickLabel = "查看这张谱面的分段 Rating 对照", onClick = onSelect)
                    .clearAndSetSemantics {
                        selected = active
                        contentDescription = label + "，" + row.tiers.joinToString("，") { "达到 ${it.label} 可加 ${it.gain} 分" }
                    }
                    .padding(vertical = AppTheme.Space.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                row.tiers.forEachIndexed { column, tier ->
                    if (column > 0) AppInsetColumnDivider(verticalPadding = AppTheme.Space.xs)
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterHorizontally)
                    ) {
                        Text(tier.label, modifier = Modifier.alignByBaseline(), style = AppTheme.AppTypography.captionBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        Text("+${tier.gain}", modifier = Modifier.alignByBaseline(), style = AppTheme.AppTypography.rowMetric,
                            color = if (column == 0) AppTheme.accentText else MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparisonActions(
    song: SongData, row: SongRatingComparison.Row, status: RecommendPlanStatus, plan: DetailPlan, toastState: ToastState
) {
    val store = LocalDataStore.current
    val chart = row.chart
    val ref = ChartRef(song, chart.index)
    val available = chart.index in plan.available
    val canEdit = plan.canEdit && available
    val label = PracticePicker.badge(song, chart.index)
    fun update(target: RecommendPlanStatus) {
        if (!plan.isCurrent() || !canEdit || !store.ratingCatalogReady || store.isRestoringCachedRecords ||
            !store.ratingCanSetGoals || ref.resolve(store.ratingInput) == null ||
            store.recommendPlanStatus(song.numericId, chart.index) != status
        ) return
        store.setRecommendPlanStatus(target, song.numericId, chart.index)
        if (store.recommendPlanStatus(song.numericId, chart.index) != target) {
            toastState.show("未能更新推荐设置", isError = true)
            return
        }
        toastState.show(
            if (target == RecommendPlanStatus.EXCLUDED) "已将 $label 移入排除列表"
            else "已恢复 $label 的推荐"
        )
    }
    val queued = store.isQueued(ref)
    val canAdd = plan.ready && store.ratingAvailable && !row.conflict && available
    if (queued || canAdd) {
        QueueChartButton(chart = ref, isQueued = queued, enabled = true) { requested ->
            if (!plan.isCurrent() || store.isQueued(ref) != queued || (requested && !canAdd)) return@QueueChartButton
            if (store.setQueued(requested, ref, plan.scope, row.queueIntent)) {
                toastState.show(if (requested) "已加入待打" else "已移出待打")
            } else {
                toastState.show("未能更新待打", isError = true)
            }
        }
    }
    if (canEdit && status.canToggleExclusion(row.conflict)) {
        val excluded = status == RecommendPlanStatus.EXCLUDED
        var menu by remember(ref, status) { mutableStateOf(false) }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(AppTheme.controlHitSize)) {
                Icon(Icons.Rounded.MoreHoriz, "$label，更多操作", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AppDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (excluded) "恢复推荐" else "排除推荐", style = AppTheme.AppTypography.rowTitle) },
                    leadingIcon = { Icon(if (excluded) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, null) },
                    onClick = {
                        menu = false
                        update(if (excluded) RecommendPlanStatus.NONE else RecommendPlanStatus.EXCLUDED)
                    }
                )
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
