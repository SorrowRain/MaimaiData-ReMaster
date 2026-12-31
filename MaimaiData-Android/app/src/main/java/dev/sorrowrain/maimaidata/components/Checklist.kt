package dev.sorrowrain.maimaidata.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.models.ChecklistStats
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.CoverImageView
import dev.sorrowrain.maimaidata.theme.AppDenseFontScale
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalIsDarkTheme

@Composable
internal fun ChecklistEmptyCatalog(region: String, onRetry: () -> Unit) {
    AppEmptyState(
        icon = Icons.Rounded.Sync,
        title = "暂无${region}曲库数据",
        description = "也可前往「设置与数据 → 曲库与数据」更新。",
        action = { AppPrimaryButton(title = "重新加载曲库", onClick = onRetry) }
    )
}

enum class CheckDisplayMode(val title: String) {
    SSS("SSS"),
    FC("FC"),
    AP("AP"),
    FSD("FSD"),
    CLEAR("CLEAR");

    fun isCompleted(record: ProberRecord?): Boolean {
        if (record == null) return false
        return when (this) {
            SSS -> record.achievements >= 100.0
            FC -> record.fc.isNotEmpty()
            AP -> record.fc == "ap" || record.fc == "app"
            FSD -> record.fs == "fsd" || record.fs == "fsdp"
            CLEAR -> record.achievements >= 80.0
        }
    }

    companion object {
        val standardModes: List<CheckDisplayMode> = listOf(SSS, FC, AP, FSD)
    }
}

/**
 * Shared checklist completion statistics card used by `VersionCheckView` and `LevelCheckView`.
 */
@Composable
fun ChecklistStatsHeader(
    stats: ChecklistStats,
    displayMode: CheckDisplayMode,
    onDisplayModeChange: (CheckDisplayMode) -> Unit,
    onlyUnfinished: Boolean,
    onOnlyUnfinishedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isClearGoal: Boolean = false,
    showsHeroProgress: Boolean = false,
    footnote: String? = null,
    extraTrailing: (@Composable () -> Unit)? = null
) {
    AppSectionCard(
        title = "完成度统计",
        modifier = modifier,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                extraTrailing?.invoke()
                AppInlineButton(
                    title = "仅看未达成",
                    icon = Icons.Rounded.FilterList,
                    tint = AppTheme.accent,
                    isNeutral = !onlyUnfinished,
                    isSolidActive = onlyUnfinished,
                    onClick = { onOnlyUnfinishedChange(!onlyUnfinished) }
                )
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            if (showsHeroProgress || isClearGoal) {
                val mode = if (isClearGoal) CheckDisplayMode.CLEAR else displayMode
                ChecklistCompletionHero(mode = mode, stats = stats)
            }
            if (!isClearGoal) {
                AppSegmentedTrack(
                    segmentCount = CheckDisplayMode.standardModes.size,
                    selectedIndex = CheckDisplayMode.standardModes.indexOf(displayMode),
                    onSelect = { onDisplayModeChange(CheckDisplayMode.standardModes[it]) }
                ) { index ->
                    val mode = CheckDisplayMode.standardModes[index]
                    val (count, tint) = statAppearance(mode, stats)
                    StatModeSegment(
                        mode = mode,
                        count = count,
                        total = stats.totalCount,
                        tint = tint,
                        isSelected = displayMode == mode
                    )
                }
            }

            if (!footnote.isNullOrEmpty()) {
                Text(
                    text = footnote,
                    style = AppTheme.AppTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ChecklistCompletionHero(mode: CheckDisplayMode, stats: ChecklistStats) {
    val (count, _) = statAppearance(mode, stats)
    val label = if (mode == CheckDisplayMode.CLEAR) "CLEAR (≥80%)" else mode.title
    val total = stats.totalCount
    val progress = count.toFloat() / total.coerceAtLeast(1)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = "$label 进度 $count / $total"
                progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
            },
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(label, style = AppTheme.AppTypography.caption2Semibold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("$count/$total", style = AppTheme.AppTypography.metricHero, color = MaterialTheme.colorScheme.onSurface)
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = AppTheme.accent,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            gapSize = 0.dp,
            drawStopIndicator = {}
        )
    }
}

private fun statAppearance(
    mode: CheckDisplayMode,
    stats: ChecklistStats
): Pair<Int, Color> = when (mode) {
    CheckDisplayMode.SSS -> stats.sssCount to AppTheme.Palette.statSSS
    CheckDisplayMode.FC -> stats.fcCount to AppTheme.Palette.statFC
    CheckDisplayMode.AP -> stats.apCount to AppTheme.Palette.statAP
    CheckDisplayMode.FSD -> stats.fsdCount to AppTheme.Palette.statFSD
    CheckDisplayMode.CLEAR -> stats.clearCount to AppTheme.accent
}

@Composable
private fun StatModeSegment(
    mode: CheckDisplayMode,
    count: Int,
    total: Int,
    tint: Color,
    isSelected: Boolean
) {
    val isDark = LocalIsDarkTheme.current

    AppDenseFontScale {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
                .semantics {
                    contentDescription = "${mode.title} 进度 $count / $total"
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
        ) {
            AppAutoShrinkText(
                text = mode.title,
                style = AppTheme.AppTypography.caption2Bold,
                color = AppTheme.textOnTint(tint, isDark),
                minScale = 0.75f
            )
            AppAutoShrinkText(
                text = "$count/$total",
                style = AppTheme.AppTypography.captionMetaBold,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                minScale = 0.75f
            )
        }
    }
}

data class ChecklistGridLayout(
    val columns: Int,
    val tileSize: Dp
)

/**
 * Resolves checklist jacket columns and tile size for [availableWidth].
 * Keeps standard `72.dp` tiles whenever 4+ columns fit naturally, and gracefully scales down
 * to `60.dp` on ultra-narrow windows so portrait phones avoid collapsing to awkward 3-column gaps.
 */
fun resolveChecklistGridLayout(
    availableWidth: Dp,
    spacing: Dp = AppTheme.Space.s,
    preferredTileSize: Dp = 72.dp,
    minTileSize: Dp = 60.dp
): ChecklistGridLayout {
    if (availableWidth <= 0.dp) {
        return ChecklistGridLayout(columns = 1, tileSize = preferredTileSize)
    }
    val naturalColumns = ((availableWidth + spacing) / (preferredTileSize + spacing)).toInt()
    val maxColumnsAtMin = ((availableWidth + spacing) / (minTileSize + spacing)).toInt()
    val columns = when {
        naturalColumns >= 4 -> naturalColumns
        maxColumnsAtMin >= 4 -> 4
        else -> maxColumnsAtMin.coerceAtLeast(1)
    }
    val tileSize = if (naturalColumns >= columns) {
        preferredTileSize
    } else {
        ((availableWidth - spacing * (columns - 1)) / columns).coerceIn(minTileSize, preferredTileSize)
    }
    return ChecklistGridLayout(columns = columns, tileSize = tileSize)
}

/** Measure the available width once for both checklist pages, including split-screen resizes. */
@Composable
fun ChecklistList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.(ChecklistGridLayout) -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val width = maxWidth - AppTheme.pagePadding * 2 - AppTheme.cardPadding * 2
        val layout = resolveChecklistGridLayout(availableWidth = width)
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m)
        ) { content(layout) }
    }
}

/** The equivalent of iOS ChecklistSongGrid, lazily emitting only the requested tile rows. */
fun <T> LazyListScope.checklistSongGrid(
    sectionKey: String,
    title: String,
    layout: ChecklistGridLayout,
    items: List<T>,
    itemKey: (T) -> Any,
    spaceAfter: Dp,
    trailing: @Composable () -> Unit,
    tileContent: @Composable (T, Dp) -> Unit
) {
    lazySectionCard(
        sectionKey = sectionKey,
        title = title,
        items = items,
        columns = layout.columns,
        spaceAfter = spaceAfter,
        trailing = trailing
    ) { row ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (layout.columns > 1) Arrangement.SpaceBetween else Arrangement.Start
        ) {
            row.forEach { item ->
                key(itemKey(item)) { tileContent(item, layout.tileSize) }
            }
            repeat(layout.columns - row.size) { Spacer(modifier = Modifier.size(layout.tileSize)) }
        }
    }
}

/**
 * 72dp rounded checklist jacket tile with 3-state encoding,
 * double-layer Re:MASTER border, and optional top-end [ChartTypeBadge].
 */
@Composable
fun ChecklistSongTile(
    song: SongData,
    record: ProberRecord?,
    difficulty: DifficultyType,
    displayMode: CheckDisplayMode,
    showTypeBadge: Boolean = false,
    region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
    tileSize: Dp = 72.dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(AppTheme.Radius.tile)
    val isRemaster = difficulty == DifficultyType.REMASTER
    val isCompleted = record != null && displayMode.isCompleted(record)
    val scrimAlpha = when {
        record == null -> 0f
        isCompleted -> 0.60f
        else -> 0.34f
    }
    val accessibilityText = when {
        record == null -> "${song.title}，未游玩"
        else -> {
            val completionText = if (isCompleted) "已达成 ${displayMode.title}" else "未达成 ${displayMode.title}"
            when (displayMode) {
                CheckDisplayMode.SSS, CheckDisplayMode.CLEAR -> "${song.title}，$completionText，${record.rankAccessibilityLabel}"
                CheckDisplayMode.FC, CheckDisplayMode.AP -> {
                    if (isCompleted && record.fcAssetName != null) {
                        "${song.title}，$completionText，${record.fcAccessibilityLabel}"
                    } else {
                        "${song.title}，$completionText"
                    }
                }
                CheckDisplayMode.FSD -> {
                    if (isCompleted && record.fsAssetName != null) {
                        "${song.title}，$completionText，${record.fsAccessibilityLabel}"
                    } else {
                        "${song.title}，$completionText"
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier
            .size(tileSize)
            .clip(shape)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityText
            }
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        CoverImageView(
            song = song,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        if (record != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha)),
                contentAlignment = Alignment.Center
            ) {
                ChecklistOverlayMark(
                    record = record,
                    displayMode = displayMode,
                    isCompleted = isCompleted,
                    region = region
                )
            }
        }

        if (isRemaster) {
            val outerColor = if (isDark) AppTheme.Palette.diffRemaster else AppTheme.Palette.chartRemaster
            val innerShape = RoundedCornerShape(AppTheme.Radius.tile - 1.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, outerColor, shape)
                    .padding(1.dp)
                    .border(2.dp, AppTheme.Palette.boardMainRemaster, innerShape)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, difficulty.color, shape)
            )
        }

        if (isCompleted) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(16.dp)
                    .background(AppTheme.Palette.statFC, CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.90f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(10.dp)
                )
            }
        }

        if (showTypeBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
            ) {
                ChartTypeBadge(isDX = song.isDX, compact = true)
            }
        }
    }
}

@Composable
private fun ChecklistOverlayMark(
    record: ProberRecord,
    displayMode: CheckDisplayMode,
    isCompleted: Boolean,
    region: MaimaiConstants.ServerRegion
) {
    when (displayMode) {
        CheckDisplayMode.SSS, CheckDisplayMode.CLEAR -> {
            MaimaiConstants.drawableResId(record.rankAssetName(region))?.let { resId ->
                Image(
                    painter = painterResource(resId),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(width = 52.dp, height = 24.dp)
                )
            }
        }
        CheckDisplayMode.FC, CheckDisplayMode.AP -> {
            if (isCompleted) {
                record.fcAssetName?.let { MaimaiConstants.drawableResId(it) }?.let { resId ->
                    Image(
                        painter = painterResource(resId),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
        }
        CheckDisplayMode.FSD -> {
            if (isCompleted) {
                record.fsAssetName?.let { MaimaiConstants.drawableResId(it) }?.let { resId ->
                    Image(
                        painter = painterResource(resId),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
        }
    }
}
