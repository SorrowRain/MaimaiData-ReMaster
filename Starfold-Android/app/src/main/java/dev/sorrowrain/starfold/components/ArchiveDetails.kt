package dev.sorrowrain.starfold.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveRatingSeries
import dev.sorrowrain.starfold.models.isStandard
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.earnedGrade
import dev.sorrowrain.starfold.models.rowText
import dev.sorrowrain.starfold.services.ArchiveChange
import dev.sorrowrain.starfold.services.ArchiveChangeKind
import dev.sorrowrain.starfold.services.ArchivePlayEntry
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel

internal sealed interface ArchiveChartValue {
    data class Plays(val rank: Int, val entry: ArchivePlayEntry, val peak: Long) : ArchiveChartValue
    data class Change(val score: ArchiveChange) : ArchiveChartValue
}

@Composable
internal fun ArchiveChartRow(
    song: SongData?, title: String, index: Int, value: ArchiveChartValue, onClick: () -> Unit
) {
    val (difficulty, level) = ArchiveDisplay.level(song, index)
    val badgeText = if (difficulty.isStandard) difficulty.ratingLevel(level) else level
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = AppTheme.itemSpacing).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (value is ArchiveChartValue.Plays) {
            Text(value.rank.toString().padStart(2, '0'), style = AppTheme.AppTypography.captionMetaBold,
                color = if (value.rank <= 3) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SongCoverBadgeView(song, size = SongCoverSize.Compact, showCornerTypeBadge = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
            Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(song?.title ?: title, modifier = Modifier.weight(1f), style = AppTheme.AppTypography.songTitle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                when (value) {
                    is ArchiveChartValue.Plays -> {
                        val increase = value.entry.increase
                        Text((increase?.let { "+$it" } ?: value.entry.playCount.toString()) + " 次",
                            style = AppTheme.AppTypography.rowMetric,
                            color = if (increase == null) MaterialTheme.colorScheme.onSurface else AppTheme.accentText)
                    }
                    is ArchiveChartValue.Change -> DifficultyLevelBadge(difficulty, badgeText)
                }
            }
            when (value) {
                is ArchiveChartValue.Plays -> Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DifficultyLevelBadge(difficulty, badgeText)
                    val ratio = ((value.entry.increase ?: value.entry.playCount).toFloat() / value.peak.coerceAtLeast(1)).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { ratio }, modifier = Modifier.weight(1f).height(AppTheme.progressBarHeight).clearAndSetSemantics {},
                        color = AppTheme.accent, trackColor = MaterialTheme.colorScheme.outlineVariant,
                        gapSize = 0.dp, drawStopIndicator = {}
                    )
                    value.entry.previousCount?.let { previous ->
                        Text("$previous → ${value.entry.playCount}", style = AppTheme.AppTypography.captionMeta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                is ArchiveChartValue.Change -> AchievementChange(value.score)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AchievementChange(change: ArchiveChange) {
    val (detail, tag) = change.rowText
    val grade = change.earnedGrade
    val sprite = grade?.let { MaimaiConstants.drawableResId(MaimaiConstants.rankAssetName(it, MaimaiConstants.ServerRegion.CN)) }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(detail, modifier = Modifier.align(Alignment.CenterVertically),
            style = AppTheme.AppTypography.captionMeta, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (sprite != null) {
            Image(painterResource(sprite), contentDescription = "升至" + grade.uppercase().replace("P", "+"),
                modifier = Modifier.size(44.dp, 18.dp), contentScale = ContentScale.Fit)
        } else {
            AppCapsuleLabel(text = tag, tint = AppTheme.accentText, isNeutral = change.kind == ArchiveChangeKind.CORRECTION,
                style = CapsuleStyle.Compact)
        }
    }
}

/** A preview shares the history plot but leaves all gestures to its enclosing card. */
@Composable
internal fun ArchiveRatingPlot(series: ArchiveRatingSeries, selectedSeq: Long, onSelect: ((Long) -> Unit)? = null) {
    if (series.samples.size < 2) return
    val accent = AppTheme.accentText
    val background = AppTheme.cardSurfaceColor(LocalIsDarkTheme.current, LocalSurfaceLevel.current)
    val guide = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    // Keep the ongoing drag alive as the parent updates its selection.
    val select by rememberUpdatedState<(Long) -> Unit> { if (it != selectedSeq) onSelect?.invoke(it) }
    val gestures = if (onSelect == null) Modifier else Modifier.pointerInput(series) {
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
    val interactive = onSelect != null
    val height = if (interactive) AppTheme.Space.xl * 3 else AppTheme.rowMinHeight
    // The selection is read while drawing, so a scrub redraws the marker over the cached paths.
    val marked = rememberUpdatedState(selectedSeq)
    val plot = remember(series, accent, background, guide, interactive) {
        Modifier.drawWithCache {
            val inset = (if (interactive) AppTheme.Space.m else AppTheme.Space.xs).toPx()
            val width = (size.width - 2 * inset).coerceAtLeast(1f)
            val points = series.samples.map {
                Offset(inset + it.x * width, inset + it.y * (size.height - 2 * inset))
            }
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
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
            val shade = Brush.verticalGradient(
                listOf(accent.copy(alpha = 0.2f), accent.copy(alpha = 0f)), startY = inset, endY = size.height
            )
            val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                for (y in listOf(inset, size.height - inset)) {
                    drawLine(guide, Offset(inset, y), Offset(size.width - inset, y), 1.dp.toPx(), pathEffect = dash)
                }
                drawPath(fill, shade)
                drawPath(line, accent, style = stroke)
                points.forEach { drawCircle(accent, 2.5.dp.toPx(), it) }
                if (!interactive) return@onDrawBehind
                val selected = points.getOrNull(series.samples.indexOfFirst { it.seq == marked.value })
                    ?: return@onDrawBehind
                drawCircle(accent.copy(alpha = 0.16f), 10.dp.toPx(), selected)
                drawCircle(background, 6.5.dp.toPx(), selected)
                drawCircle(accent, 4.5.dp.toPx(), selected)
            }
        }
    }
    Spacer(Modifier.fillMaxWidth().height(height).then(gestures).then(plot))
}
