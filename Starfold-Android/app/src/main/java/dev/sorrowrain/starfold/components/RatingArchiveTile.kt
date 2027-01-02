package dev.sorrowrain.starfold.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.RatingRecap
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.services.matchedSong
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
internal fun RatingArchiveTile(
    tool: RatingShortcut, recap: RatingRecap?, pending: Boolean, wide: Boolean,
    songs: Map<Int, SongData>, open: (RatingWidgetAction) -> Unit
) {
    val visit = { open(RatingWidgetAction.Tool(tool)) }
    CompositionLocalProvider(LocalCatalogRegion provides MaimaiConstants.ServerRegion.CN) {
        when {
            pending -> RatingTileStatus(tool, "正在读取…", wide, visit)
            recap == null -> RatingTileStatus(tool, "读取失败", wide, visit)
            tool == RatingShortcut.HISTORY -> History(recap, wide, visit)
            tool == RatingShortcut.CHANGES -> Changes(recap, wide, songs, visit)
            else -> Plays(recap, songs, visit)
        }
    }
}

@Composable
private fun History(recap: RatingRecap, wide: Boolean, visit: () -> Unit) {
    val latest = recap.latest
    if (latest == null || (!wide && recap.delta == null && recap.series.samples.size < 2)) {
        RatingTileStatus(RatingShortcut.HISTORY, recap.historyStatus, wide, visit)
        return
    }
    RatingSummaryRow(RatingShortcut.HISTORY.title, wide = wide, hint = "查看同步记录", action = visit) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Column(Modifier.fillMaxWidth().clearAndSetSemantics {
            val status = if (recap.delta == null) recap.historyStatus else "较上次${recap.historyStatus}"
            contentDescription = latest.batch.rating?.let {
                "$status，总分 ${it.cnRating}，B35 ${it.b35Rating}，B15 ${it.b15Rating}"
            } ?: status
        }, verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            if (recap.delta != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                    Text(recap.historyStatus, style = AppTheme.AppTypography.heroTitle,
                        color = AppTheme.accentText, modifier = Modifier.alignByBaseline())
                    Text("较上次", style = AppTheme.AppTypography.caption, color = muted, modifier = Modifier.alignByBaseline())
                }
            } else {
                Text(recap.historyStatus, style = AppTheme.AppTypography.rowTitle)
            }
            if (recap.series.samples.size > 1) ArchiveRatingPlot(recap.series, latest.batch.seq)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Changes(recap: RatingRecap, wide: Boolean, songs: Map<Int, SongData>, visit: () -> Unit) {
    val change = recap.leadingChange
    val count = recap.changeCount
    val tool = RatingShortcut.CHANGES
    if (change == null || count == null) {
        RatingTileStatus(tool, recap.changeStatus, wide, visit)
        return
    }
    val song = change.row.matchedSong(songs)
    val countLabel = "$count 张"
    if (wide) {
        Column(Modifier.fillMaxWidth()) {
            AppInsetRow(title = tool.title, showsChevron = true, onClick = visit) {
                AppCapsuleLabel(text = countLabel)
            }
            AppInsetDivider()
            ArchiveChartRow(song, change.row.title, change.row.levelIndex, ArchiveChartValue.Change(change.row),
                onClick = visit)
        }
    } else {
        RatingSummaryRow(tool.title, wide = false, hint = "查看成绩变化", action = visit) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                SongCoverBadgeView(song, size = SongCoverSize.Compact, showCornerTypeBadge = true,
                    modifier = Modifier.align(Alignment.CenterVertically).clearAndSetSemantics {})
                AppAutoShrinkText(countLabel, style = AppTheme.AppTypography.heroTitle,
                    color = AppTheme.Palette.scoreChange, minScale = 0.65f,
                    modifier = Modifier.align(Alignment.CenterVertically)
                        .clearAndSetSemantics { contentDescription = "${countLabel}谱面变化" })
            }
            Text(change.row.title, style = AppTheme.AppTypography.songTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(change.label, style = AppTheme.AppTypography.cellMetric, color = AppTheme.Palette.scoreChange)
        }
    }
}

@Composable
private fun Plays(recap: RatingRecap, songs: Map<Int, SongData>, visit: () -> Unit) {
    val first = recap.popular.firstOrNull()
    if (first == null || first.playCount <= 0) {
        RatingToolEntry(RatingShortcut.PLAYS, recap.emptyPlayStatus, visit)
        return
    }
    Column(Modifier.fillMaxWidth()) {
        AppInsetRow(title = RatingShortcut.PLAYS.title, subtitle = recap.playTimestamp, showsChevron = true, onClick = visit)
        recap.popular.forEachIndexed { index, entry ->
            AppInsetDivider()
            ArchiveChartRow(entry.matchedSong(songs), entry.title, entry.levelIndex,
                ArchiveChartValue.Plays(index + 1, entry, first.playCount), onClick = visit)
        }
    }
}
