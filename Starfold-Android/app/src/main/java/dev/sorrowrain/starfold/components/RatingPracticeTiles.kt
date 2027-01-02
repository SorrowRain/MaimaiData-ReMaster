package dev.sorrowrain.starfold.components

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.services.CoverImageView
import dev.sorrowrain.starfold.services.PracticeChart
import dev.sorrowrain.starfold.services.PracticePage
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme

private val PracticeChart.practiceSummaryLabel: String
    get() = listOfNotNull(song.title, song.type, badge, scoreText, style?.title).joinToString("，")

@Composable
internal fun RatingPracticeTile(
    page: PracticePage?, busy: Boolean, shuffle: () -> Unit, open: (RatingWidgetAction) -> Unit,
    queued: Set<ChartRef>, onQueue: ((PracticeChart, Boolean) -> Unit)?, current: Boolean, lineup: List<PracticeChart> = emptyList(),
    onReroll: () -> Unit = {}, canReroll: Boolean = true
) {
    var freePractice by rememberSaveable { mutableStateOf(false) }
    var goalSlot by rememberSaveable { mutableIntStateOf(0) }
    var freeSlot by rememberSaveable(page?.tileFilters) { mutableIntStateOf(0) }
    val goal = lineup.isNotEmpty() && !freePractice
    val freeRows = page?.tileRows.orEmpty()
    val rows = if (goal) lineup else freeRows
    val position = (if (goal) goalSlot else freeSlot).coerceAtMost(rows.lastIndex)
    val active = rows.getOrNull(position)
    val enabled = !busy && current
    val canShuffle = if (goal) canReroll else page?.canRefresh == true
    Column(Modifier.fillMaxWidth().padding(vertical = AppTheme.itemSpacing),
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
        AppSectionHeader(title = RatingWidgetKind.PRACTICE.title, style = AppSectionHeaderStyle.Widget) {
            AppDenseFontScale {
                AppInlineButton("换一批", Icons.Rounded.Refresh, isLoading = busy, enabled = current && (busy || canShuffle),
                    modifier = Modifier.semantics { if (busy) contentDescription = "正在换一批" }) {
                    if (enabled && canShuffle) {
                        if (goal) onReroll() else shuffle()
                    }
                }
            }
        }
        if (lineup.isNotEmpty()) {
            AppDenseFontScale {
                AppSegmentedControl(
                    options = listOf("目标曲目", "推荐曲目"), selectedIndex = if (goal) 0 else 1,
                    onSelect = { if (enabled) freePractice = it == 1 },
                    modifier = Modifier.semantics { contentDescription = "选曲方式" }
                )
            }
        }
        PracticeCovers(rows, position, enabled, busy, open) { index ->
            if (goal) goalSlot = index else freeSlot = index
        }
        // One list instance while the rows are unchanged, so the hidden copies below can be skipped.
        val measured = remember(lineup, freeRows) { lineup + freeRows }
        PracticeSummary(active, measured, enabled, queued, onQueue, open)
        PracticeFooter(active, goal, enabled) { open(RatingWidgetAction.Practice(page?.query)) }
    }
}

@Composable
private fun PracticeCovers(
    rows: List<PracticeChart>, position: Int, enabled: Boolean, busy: Boolean,
    open: (RatingWidgetAction) -> Unit, select: (Int) -> Unit
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selectSlot by rememberUpdatedState(select)
    val swipe = if (!enabled || rows.size < 2) Modifier else Modifier.pointerInput(rows.map { it.ref }, position, rtl) {
        detectRatingJacketGesture(onSwipe = { distance ->
            val step = if ((distance < 0) != rtl) 1 else -1
            selectSlot((position + step + rows.size) % rows.size)
        })
    }
    Box(contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().then(swipe), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            repeat(3) { index ->
                Box(Modifier.weight(1f).aspectRatio(1f)) slot@{
                    val row = rows.getOrNull(index) ?: return@slot
                    val current = index == position
                    val shape = RoundedCornerShape(AppTheme.Radius.inset)
                    Box(
                        Modifier.fillMaxSize().clip(shape)
                            .clickable(enabled = enabled, role = Role.Button,
                                onClickLabel = if (current) "查看这张谱面的详情" else "选择这首歌") {
                                if (current) open(RatingWidgetAction.Song(row.ref)) else select(index)
                            }
                            .clearAndSetSemantics {
                                contentDescription = "${row.song.title}，${row.song.type} ${row.badge}"
                                selected = current
                            }
                            .then(if (current) Modifier.border(AppTheme.Stroke.focus, AppTheme.accentText, shape) else Modifier)
                    ) {
                        CoverImageView(row.song, modifier = Modifier.fillMaxSize())
                        ChartTypeBadge(isDX = row.song.isDX, compact = true,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(AppTheme.Space.xs))
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            Text(if (busy) "正在找谱…" else "暂无候选谱面", style = AppTheme.AppTypography.body,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PracticeSummary(
    active: PracticeChart?, rows: List<PracticeChart>, enabled: Boolean, queued: Set<ChartRef>,
    onQueue: ((PracticeChart, Boolean) -> Unit)?, open: (RatingWidgetAction) -> Unit
) {
    AppDenseFontScale {
        Row(
            Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight)
                .then(if (active == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            val item = active ?: rows.firstOrNull() ?: return@Row
            // Measure both modes with the same button width so a wrapped score never shifts the footer.
            Box(Modifier.weight(1f)
                .clickable(enabled = enabled && active != null, role = Role.Button, onClickLabel = "查看曲目详情") {
                    open(RatingWidgetAction.Song(item.ref))
                }
                .clearAndSetSemantics { contentDescription = item.practiceSummaryLabel }
            ) {
                PracticeRowReservation(rows)
                ChartListRow(item.song, item.index, item.scoreText, modifier = Modifier.fillMaxWidth(),
                    showCover = false, chartStyle = item.style)
            }
            if (onQueue != null) {
                QueueChartButton(chart = item.ref, isQueued = item.ref in queued, enabled = enabled && active != null,
                    onChange = { onQueue(item, it) })
            }
        }
    }
}

/** Reserves the tallest of both modes' rows. Selecting or queueing leaves these hidden copies alone. */
@Composable
private fun PracticeRowReservation(rows: List<PracticeChart>) {
    rows.forEach { row ->
        ChartListRow(row.song, row.index, row.scoreText, modifier = Modifier.fillMaxWidth().alpha(0f),
            showCover = false, chartStyle = row.style)
    }
}

@Composable
private fun PracticeFooter(active: PracticeChart?, goal: Boolean, enabled: Boolean, open: () -> Unit) {
    AppDenseFontScale {
        Row(
            Modifier.fillMaxWidth().heightIn(min = AppTheme.controlHitSize),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            val hint = active?.goalCue ?: active?.gainText
            Box(Modifier.weight(1f)) {
                if (hint != null) {
                    AppAutoShrinkText(hint, style = AppTheme.AppTypography.bodySecondary,
                        color = MaterialTheme.colorScheme.onSurface, minScale = 0.8f)
                }
            }
            if (!goal) {
                Row(
                    Modifier.heightIn(min = AppTheme.controlHitSize).clickable(enabled = enabled, role = Role.Button,
                        onClickLabel = "查看所有推荐曲目", onClick = open),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("查看全部", style = AppTheme.AppTypography.bodySecondary, color = AppTheme.accentText)
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = AppTheme.accentText,
                        modifier = Modifier.size(AppTheme.Space.l))
                }
            }
        }
    }
}
