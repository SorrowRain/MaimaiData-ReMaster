package dev.sorrowrain.starfold.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.bestAchievementText
import dev.sorrowrain.starfold.models.bestConstantText
import dev.sorrowrain.starfold.models.bestRecordLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChartStyle
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.isStandard
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme

internal val ChartRef.queueName: String
    get() {
        val difficulty = PracticeQuery.difficultyNames.getOrNull(index) ?: "谱面"
        return "《$title》$type $difficulty"
    }

/** The same explicit add/remove action everywhere, including single-chart previews. */
@Composable
fun QueueChartButton(chart: ChartRef, isQueued: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val action = if (isQueued) "移出待打" else "加入待打"
    AppDenseFontScale {
        AppInlineButton(
            title = if (isQueued) "已加入" else action,
            enabled = enabled, isSolidActive = isQueued, widthReference = "加入待打",
            modifier = Modifier.semantics {
                contentDescription = "$action，${chart.queueName}"
                selected = isQueued
            }
        ) { onChange(!isQueued) }
    }
}

/**
 * A chart on the leading side with its actions trailing. When the row cannot keep the
 * cover and a full percentage on one line, `narrow` stacks the actions below the chart,
 * or drops them when the chart already carries the same text. Both slots receive `true`
 * for the narrow layout.
 */
@Composable
internal fun ChartActionRow(
    modifier: Modifier = Modifier,
    allowsStacking: Boolean = true,
    chart: @Composable (narrow: Boolean) -> Unit,
    actions: @Composable (narrow: Boolean) -> Unit
) {
    // Reserve the badge and full percentage, independent of how long the song title is.
    val scoreWidth = (AppTheme.rowMinHeight * 2 + AppTheme.Space.m) * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val minimum = SongCoverSize.Compact.dimension + AppTheme.Space.s + scoreWidth
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val spacing = AppTheme.Space.s.roundToPx()
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        fun slot(id: String, content: @Composable () -> Unit) =
            subcompose(id) { Box(propagateMinConstraints = true) { content() } }.single()

        val trailing = slot("actions") { actions(false) }.measure(loose)
        val room = width - trailing.width - spacing
        if (room >= minimum.roundToPx()) {
            val leading = slot("chart") { chart(false) }.measure(Constraints.fixedWidth(room))
            val height = maxOf(leading.height, trailing.height)
            layout(width, height) {
                leading.placeRelative(0, (height - leading.height) / 2)
                trailing.placeRelative(width - trailing.width, (height - trailing.height) / 2)
            }
        } else {
            val leading = slot("narrow-chart") { chart(true) }.measure(Constraints.fixedWidth(width))
            val below = if (allowsStacking) slot("narrow-actions") { actions(true) }.measure(loose) else null
            val height = leading.height + (below?.let { spacing + it.height } ?: 0)
            layout(width, height) {
                leading.placeRelative(0, 0)
                below?.placeRelative(width - below.width, leading.height + spacing)
            }
        }
    }
}

/** Callers own the navigation target and accessibility description. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChartListRow(
    song: SongData?,
    title: String,
    // Unresolved entries keep their original badge text without inventing a chart colour.
    difficulty: DifficultyType?,
    badge: String,
    modifier: Modifier = Modifier,
    showCover: Boolean = true,
    singleLineTitle: Boolean = false,
    context: String? = null,
    chartStyle: ChartStyle? = null,
    status: @Composable () -> Unit
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        if (showCover) {
            if (song != null) SongCoverBadgeView(song, SongCoverSize.Compact, showCornerTypeBadge = true)
            else Spacer(Modifier.size(SongCoverSize.Compact.dimension))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            Text(
                text = title, style = AppTheme.AppTypography.rowTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = when {
                    difficulty == null -> Int.MAX_VALUE
                    showCover && !singleLineTitle -> Int.MAX_VALUE
                    else -> 1
                },
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                if (difficulty != null) {
                    DifficultyLevelBadge(
                        difficulty = difficulty,
                        text = if (difficulty.isStandard) difficulty.ratingLevel(badge) else badge
                    )
                } else {
                    Text(badge, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                status()
                if (chartStyle != null) {
                    AppCapsuleLabel(chartStyle.title, isNeutral = true, style = CapsuleStyle.Compact)
                }
            }
            if (!context.isNullOrEmpty()) {
                Text(context, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ChartListRow(
    song: SongData,
    index: Int,
    detail: String?,
    modifier: Modifier = Modifier,
    showCover: Boolean = true,
    singleLineTitle: Boolean = false,
    chartStyle: ChartStyle? = null
) {
    ChartListRow(
        song, song.title, DifficultyType.from(song.basicInfo.genre, index),
        PracticePicker.badge(song, index), modifier, showCover, singleLineTitle, chartStyle = chartStyle
    ) {
        if (!detail.isNullOrEmpty()) {
            Text(detail, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The original two-column record cell also serves full-width, ranked rows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BestRecordCell(
    record: ProberRecord,
    song: SongData?,
    modifier: Modifier = Modifier,
    rank: Int? = null,
    region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
    showcaseGroup: String? = null,
    onClick: (() -> Unit)? = null
) {
    val showcase = showcaseGroup != null
    val coverHeight = SongCoverSize.Compact.dimension
    val description = record.bestRecordLabel(rank, showcaseGroup, song != null)
    Row(
        modifier = modifier
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .clearAndSetSemantics {
                contentDescription = description
                if (onClick != null) {
                    role = Role.Button
                    onClick(label = "查看曲目详情") { onClick(); true }
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        SongCoverBadgeView(song, SongCoverSize.Compact, borderColor = record.difficulty.boardDarkColor,
            showCornerTypeBadge = rank != null)
        Column(
            modifier = Modifier.weight(1f).then(if (showcase) Modifier.heightIn(min = coverHeight) else Modifier),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
        ) {
            if (rank == null) {
                Text(record.title, style = AppTheme.AppTypography.cellTitle, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                val position = AppTheme.AppTypography.captionMetaBold.toSpanStyle()
                    .copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    buildAnnotatedString {
                        withStyle(position) { append("#$rank") }
                        append(" ${record.title}")
                    },
                    style = AppTheme.AppTypography.songTitle, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                if (showcase) DifficultyLevelBadge(record.difficulty, record.bestConstantText)
                Text(record.bestAchievementText, style = AppTheme.AppTypography.cellMetric,
                    color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                if (rank != null) RecordStatusBadges(record, region = region)
            }
            if (!showcase) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    DifficultyLevelBadge(record.difficulty, record.bestConstantText)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.outline)
                        Text(if (rank == null) "${record.computedRating}" else "Rating ${record.computedRating}",
                            style = AppTheme.AppTypography.captionMetaBold, color = AppTheme.accentText, maxLines = 1)
                    }
                }
            }
            if (song == null) {
                Text("谱面待核对", style = AppTheme.AppTypography.caption, color = AppTheme.warningText)
            }
        }
        if (showcase) {
            Column(
                Modifier.heightIn(min = coverHeight).widthIn(min = AppTheme.rowMinHeight - AppTheme.Space.xs),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
            ) {
                Text("Rating", style = AppTheme.AppTypography.captionBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${record.computedRating}", style = AppTheme.AppTypography.rowMetric,
                    color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            }
        }
    }
}
