package dev.sorrowrain.starfold.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import kotlin.math.roundToInt

/** Positions are relative to the visible plot. Sync sequence, not wall time, identifies a sample. */
internal class ArchiveRatingSeries(history: List<SyncHistoryEntry>) {
    data class Sample(val entry: SyncHistoryEntry, val delta: Int?, val x: Float, val y: Float) {
        val change: String?
            get() = when {
                delta == null -> null
                delta == 0 -> "与上次持平"
                delta > 0 -> "较上次 +$delta"
                else -> "较上次 $delta"
            }
    }

    val samples: List<Sample>

    init {
        // Subtracting two nonnegative Ints is exact even at Int.MAX_VALUE. Filter
        // before slicing so the first visible delta also uses a valid predecessor.
        val valid = history.filter { it.cnRating >= 0 && it.b35Rating >= 0 && it.b15Rating >= 0 }
        val visible = valid.takeLast(12)
        val high = visible.maxOfOrNull { it.cnRating } ?: 0
        val low = visible.minOfOrNull { it.cnRating } ?: 0
        samples = visible.mapIndexed { index, entry ->
            val previous = valid.getOrNull(valid.size - visible.size + index - 1)
            Sample(
                entry = entry,
                delta = previous?.let { entry.cnRating - it.cnRating },
                x = if (visible.size == 1) 0.5f else index.toFloat() / visible.lastIndex,
                y = if (high == low) 0.5f else (high - entry.cnRating).toFloat() / (high - low)
            )
        }
    }

    fun indexAt(fraction: Float): Int? = if (samples.isEmpty()) null else
        (fraction.coerceIn(0f, 1f) * samples.lastIndex).roundToInt()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveRatingCard(history: List<SyncHistoryEntry>) {
    val series = remember(history) { ArchiveRatingSeries(history) }
    val last = series.samples.lastIndex
    var index by remember(series) { mutableIntStateOf(last) }

    AppCard {
        val secondary = MaterialTheme.colorScheme.onSurfaceVariant
        if (series.samples.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                Text("国服 Rating", style = AppTheme.AppTypography.songTitle)
                Text("暂无同步记录", style = AppTheme.AppTypography.body, color = secondary)
            }
            return@AppCard
        }
        val sample = series.samples[index]
        val entry = sample.entry
        val timestamp = ArchiveDisplay.time(entry.timestampEpochMs) + " 同步"
        val value = listOfNotNull(
            "第 ${index + 1} 条，共 ${series.samples.size} 条", timestamp, entry.cnRating.toString(),
            sample.change, "B35 ${entry.b35Rating}", "B15 ${entry.b15Rating}"
        ).joinToString("，")

        Column(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = "国服 Rating 同步历史"
                stateDescription = value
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
                            index = next
                            true
                        }
                    }
                }
            },
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        "国服 Rating", modifier = Modifier.padding(end = AppTheme.Space.s).align(Alignment.CenterVertically),
                        style = AppTheme.AppTypography.songTitle
                    )
                    Text(
                        timestamp, modifier = Modifier.align(Alignment.CenterVertically),
                        style = AppTheme.AppTypography.captionMono, color = secondary
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        entry.cnRating.toString(), modifier = Modifier.align(Alignment.CenterVertically),
                        style = AppTheme.AppTypography.ratingHero, maxLines = 1
                    )
                    sample.change?.let { change ->
                        AppCapsuleLabel(
                            text = change,
                            tint = if ((sample.delta ?: 0) > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown,
                            isNeutral = sample.delta == 0,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                }
            }
            ArchiveRatingPlot(series, index) { index = it }
            AppMetricStrip(
                listOf(
                    AppMetric("B35", entry.b35Rating.toString()),
                    AppMetric("B15", entry.b15Rating.toString())
                )
            )
        }
    }
}

@Composable
private fun ArchiveRatingPlot(series: ArchiveRatingSeries, index: Int, select: (Int) -> Unit) {
    val accent = AppTheme.accentText
    val background = AppTheme.cardSurfaceColor(LocalIsDarkTheme.current, LocalSurfaceLevel.current)
    val guide = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    val taps = if (series.samples.size == 1) Modifier else Modifier.pointerInput(series) {
        detectTapGestures { point ->
            val inset = AppTheme.Space.m.toPx()
            val width = (size.width - 2 * inset).coerceAtLeast(1f)
            series.indexAt((point.x - inset) / width)?.let(select)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(84.dp).then(taps)) {
        val inset = AppTheme.Space.m.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(1f)
        val points = series.samples.map {
            Offset(inset + it.x * width, inset + it.y * (size.height - 2 * inset))
        }
        val selected = points[index]
        if (points.size > 1) {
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
        }
        drawCircle(accent.copy(alpha = 0.16f), 10.dp.toPx(), selected)
        drawCircle(background, 6.5.dp.toPx(), selected)
        drawCircle(accent, 4.5.dp.toPx(), selected)
    }
}
