package dev.sorrowrain.starfold.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.ArchiveRatingSeries
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.services.ArchiveBatch
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveRatingCard(batches: List<ArchiveBatch>, selectedSeq: Long, onSelect: (Long) -> Unit) {
    val series = remember(batches) { ArchiveRatingSeries(batches) }
    val selection = series.selection(selectedSeq)
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            if (selection == null) {
                Text("国服 Rating", style = AppTheme.AppTypography.songTitle)
                Text("暂无同步记录", style = AppTheme.AppTypography.body, color = secondary)
                return@Column
            }
            val index = selection.index
            val last = series.batches.lastIndex
            Column(
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "国服 Rating 同步历史"
                    stateDescription = "第 ${index + 1} 条，共 ${series.batches.size} 条，${selection.value}"
                    if (last > 0) {
                        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), last - 1)
                        setProgress { target ->
                            // Two samples have no interior steps. TalkBack can send fractional increments.
                            val next = when {
                                last == 1 && target > index -> 1
                                last == 1 && target < index -> 0
                                else -> target.roundToInt().coerceIn(0, last)
                            }
                            if (next == index) false else {
                                onSelect(series.batches[next].seq)
                                true
                            }
                        }
                    }
                },
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        "国服 Rating", style = AppTheme.AppTypography.songTitle,
                        modifier = Modifier.padding(end = AppTheme.Space.s).align(Alignment.CenterVertically)
                    )
                    Text(
                        selection.shortTimestamp, style = AppTheme.AppTypography.captionMono, color = secondary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                val entry = selection.batch.rating
                if (entry != null) {
                    Ratings(entry, selection.delta)
                } else {
                    Row(Modifier.heightIn(min = AppTheme.rowMinHeight), verticalAlignment = Alignment.CenterVertically) {
                        Text("Rating 待计算", style = AppTheme.AppTypography.heroTitle)
                    }
                }
                if (series.samples.size > 1) ArchiveRatingPlot(series, selection.batch.seq, onSelect)
                selection.note?.let { Text(it, style = AppTheme.AppTypography.captionMono, color = secondary) }
            }
            RatingFooter(series, selection, onSelect)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Ratings(entry: SyncHistoryEntry, delta: ArchiveRatingSeries.Delta?) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Row(
            Modifier.padding(end = AppTheme.Space.s).align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(entry.cnRating.toString(), style = AppTheme.AppTypography.ratingHero, maxLines = 1)
            // Keep the same wrapping threshold when the predecessor is missing.
            Box(Modifier.widthIn(min = AppTheme.Space.xl * 2)) {
                delta?.total?.let { change ->
                    AppCapsuleLabel(
                        text = ArchiveRatingSeries.Delta.label(change),
                        tint = if (change > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown,
                        isNeutral = change == 0
                    )
                }
            }
        }
        Row(
            Modifier.align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RatingMetric("B35", entry.b35Rating, delta?.b35)
            RatingMetric("B15", entry.b15Rating, delta?.b15)
        }
    }
}

@Composable
private fun RatingMetric(name: String, value: Int, change: Int?) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, style = AppTheme.AppTypography.caption2Semibold, color = secondary)
        Text(value.toString(), style = AppTheme.AppTypography.sectionMetric, maxLines = 1)
        val tint = if ((change ?: 0) > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown
        Text(
            change?.let { ArchiveRatingSeries.Delta.label(it) } ?: " ", style = AppTheme.AppTypography.captionMeta,
            color = if (change == 0) secondary else AppTheme.textOnTint(tint, LocalIsDarkTheme.current)
        )
    }
}

// Navigation and comparison notes stay below the plot so a drag keeps its vertical position.
@Composable
private fun RatingFooter(series: ArchiveRatingSeries, selection: ArchiveRatingSeries.Selection, onSelect: (Long) -> Unit) {
    val last = series.samples.lastOrNull() ?: return
    if (series.batches.size < 2) return
    val latest = series.batches.last()
    val showDates = series.samples.size > 1
    val style = AppTheme.AppTypography.captionMono
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    AppDenseFontScale {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showDates) Text(series.samples.first().day, style = style, color = secondary)
            Spacer(Modifier.weight(1f))
            when {
                selection.batch.seq != latest.seq -> AppInlineButton("回到最新") { onSelect(latest.seq) }
                latest.rating == null -> AppInlineButton("查看最近结算") { onSelect(last.seq) }
                else -> Text(
                    "最近 ${series.samples.size} 次结算", style = style, color = secondary,
                    modifier = Modifier.padding(vertical = AppTheme.Space.m / 2)
                )
            }
            if (showDates) {
                Spacer(Modifier.weight(1f))
                Text(last.day, style = style, color = secondary)
            }
        }
    }
}

@Composable
private fun ArchiveRatingPlot(series: ArchiveRatingSeries, selectedSeq: Long, onSelect: (Long) -> Unit) {
    val accent = AppTheme.accentText
    val background = AppTheme.cardSurfaceColor(LocalIsDarkTheme.current, LocalSurfaceLevel.current)
    val guide = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    // Keep the ongoing drag alive as the parent updates its selection.
    val select by rememberUpdatedState<(Long) -> Unit> { if (it != selectedSeq) onSelect(it) }
    val gestures = Modifier.pointerInput(series) {
        val inset = AppTheme.Space.m.toPx()
        detectTapGestures { point ->
            series.seqAt((point.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))?.let(select)
        }
    }.pointerInput(series) {
        val inset = AppTheme.Space.m.toPx()
        detectHorizontalDragGestures { change, _ ->
            series.seqAt((change.position.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))?.let(select)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(72.dp).then(gestures)) {
        val inset = AppTheme.Space.m.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(1f)
        val points = series.samples.map {
            Offset(inset + it.x * width, inset + it.y * (size.height - 2 * inset))
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
        for (y in listOf(inset, size.height - inset)) {
            drawLine(guide, Offset(inset, y), Offset(size.width - inset, y), 1.dp.toPx(), pathEffect = dash)
        }
        val line = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1..points.lastIndex) lineTo(points[i].x, points[i].y)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(size.width - inset, size.height)
            lineTo(inset, size.height)
            close()
        }
        drawPath(
            fill,
            Brush.verticalGradient(listOf(accent.copy(alpha = 0.2f), accent.copy(alpha = 0f)), startY = inset)
        )
        drawPath(line, accent, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        points.forEach { drawCircle(accent, 2.5.dp.toPx(), it) }
        val selected = points.getOrNull(series.samples.indexOfFirst { it.seq == selectedSeq }) ?: return@Canvas
        drawCircle(accent.copy(alpha = 0.16f), 10.dp.toPx(), selected)
        drawCircle(background, 6.5.dp.toPx(), selected)
        drawCircle(accent, 4.5.dp.toPx(), selected)
    }
}
