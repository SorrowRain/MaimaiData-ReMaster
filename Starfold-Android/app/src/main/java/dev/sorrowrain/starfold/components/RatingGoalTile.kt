package dev.sorrowrain.starfold.components

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.RatingCard
import dev.sorrowrain.starfold.services.RatingCheckTile
import dev.sorrowrain.starfold.services.RatingTile
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.theme.AppTheme

/** Rows own their inset spacing. The containing group owns the surface and dividers. */
@Composable
internal fun RatingSummaryRow(
    title: String?, trailing: String? = null,
    wide: Boolean = true, hint: String, action: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    val inset = LocalInsetRowPadding.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().then(if (wide) Modifier else Modifier.fillMaxHeight())
            .clickable(role = Role.Button, onClickLabel = hint, onClick = action)
            .padding(horizontal = inset)
            .padding(top = if (title == null) 0.dp else AppTheme.itemSpacing, bottom = AppTheme.itemSpacing),
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                Text(title, style = AppTheme.AppTypography.songTitle, modifier = Modifier.weight(1f),
                    maxLines = if (wide) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                if (trailing != null) Text(trailing, style = AppTheme.AppTypography.cellTitle, color = muted)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = muted, modifier = Modifier.size(AppTheme.Space.l))
            }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(min = if (wide) 0.dp else AppTheme.rowMinHeight * 2)
                .then(if (wide) Modifier else Modifier.fillMaxHeight()),
            verticalArrangement = Arrangement.spacedBy(if (wide) AppTheme.Space.s else AppTheme.Space.xs, Alignment.CenterVertically),
            content = content
        )
    }
}

/** The empty side of a pair retains the same tap area as a populated tile. */
@Composable
internal fun RatingTileStatus(tool: RatingShortcut, message: String, wide: Boolean, action: () -> Unit) {
    if (wide && tool != RatingShortcut.PLATE && tool != RatingShortcut.LEVEL) {
        RatingToolEntry(tool, message, action)
    } else {
        RatingSummaryRow(tool.title, wide = wide, hint = "打开${tool.title}", action = action) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                ShortcutIcon(tool, AppTheme.rowMinHeight)
                Text(message, style = AppTheme.AppTypography.cellTitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
            }
        }
    }
}

/** Keep the goal names stationary as the detail pages slide under them. */
@Composable
internal fun RatingGoalPager(
    tile: RatingTile, tool: RatingShortcut, wide: Boolean, selectedID: String?, select: (String) -> Unit,
    open: (RatingWidgetAction) -> Unit, switcher: Modifier
) {
    val header = tile.goalHeader
    val titles = header.titles
    val index = tile.cards.indexOfFirst { it.id == selectedID }.coerceAtLeast(0)
    val choose: (Int) -> Unit = { i -> tile.cards.getOrNull(i)?.takeIf { it.id != selectedID }?.let { select(it.id) } }
    key(tile.cards.map { it.id }) {
        Column {
            // The compact arrow includes the trailing card inset in its hit target.
            Row(
                Modifier.fillMaxWidth().padding(start = AppTheme.cardPadding, end = if (wide) AppTheme.cardPadding else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (wide) AppTheme.Space.s else 0.dp)
            ) {
                RatingGoalPicker(header, wide, index, choose, switcher, if (wide) Modifier else Modifier.weight(1f))
                val arrow = if (wide) Modifier.weight(1f) else Modifier.width(AppTheme.rowMinHeight - AppTheme.Space.xs)
                Box(
                    arrow.clickable(role = Role.Button) { open(RatingWidgetAction.Goal(tile.cards[index].id)) }
                        .semantics { contentDescription = "查看${titles[index]}进度" }
                        .padding(end = if (wide) 0.dp else AppTheme.cardPadding)
                        .padding(vertical = AppTheme.itemSpacing),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(AppTheme.Space.l))
                }
            }
            AppSegmentedPager(pages = tile.cards, selectedIndex = index, onSelect = choose,
                title = { it.title }, horizontalPadding = AppTheme.cardPadding, showsTabs = false) { card ->
                RatingGoalTile(tool, card, null, wide = wide, open = open, header = header)
            }
        }
    }
}

@Composable
private fun RatingGoalPicker(
    header: RatingTile.GoalHeader, wide: Boolean, index: Int, choose: (Int) -> Unit, switcher: Modifier, modifier: Modifier
) {
    val titles = header.titles
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val labelStyle = AppTheme.AppTypography.songTitle
    val measurer = rememberTextMeasurer()
    val inset = Modifier.padding(top = AppTheme.itemSpacing, bottom = AppTheme.Space.s)
    val density = LocalDensity.current
    // Text measurement is the costly part. Only new titles, type or scale repeat it.
    val titleWidths = remember(titles, labelStyle, measurer) {
        titles.map { measurer.measure(it, style = labelStyle, softWrap = false).size.width }
    }
    BoxWithConstraints(modifier) {
        val available = if (wide) (maxWidth - AppTheme.rowMinHeight - AppTheme.Space.s).coerceAtLeast(0.dp) else maxWidth
        val fits = header.allowsTabs(wide) && with(density) {
            titleWidths.sumOf { width ->
                maxOf(AppTheme.rowMinHeight.roundToPx(), width + AppTheme.Space.l.roundToPx())
            } + AppTheme.Stroke.thin.roundToPx() <= available.roundToPx()
        }
        if (fits) {
            Row(switcher.height(IntrinsicSize.Min).selectableGroup()) {
                titles.forEachIndexed { i, title ->
                    if (i > 0) AppInsetColumnDivider(verticalPadding = AppTheme.Space.m)
                    val padding = if (i == 0) Modifier.padding(end = AppTheme.Space.l) else Modifier.padding(start = AppTheme.Space.l)
                    Text(title, style = labelStyle, color = if (i == index) MaterialTheme.colorScheme.onSurface else muted,
                        maxLines = 1, modifier = Modifier.selectable(i == index, role = Role.Tab) { if (i != index) choose(i) }
                            .widthIn(min = AppTheme.rowMinHeight).then(padding).then(inset))
                }
            }
        } else {
            AppOptionMenu(
                title = titles[index], options = titles.indices.toList(), selected = index, label = { titles[it] },
                maxHeight = AppTheme.rowMinHeight * 6, onSelect = choose,
                anchor = { openMenu ->
                    val space = if (wide) Modifier.widthIn(max = available) else Modifier.fillMaxWidth()
                    val titleFits = with(density) {
                        val room = available - AppTheme.Space.l - AppTheme.Space.xs
                        titleWidths[index] <= room.roundToPx()
                    }
                    Row(switcher.then(space).clickable(role = Role.Button, onClick = openMenu)
                        .clearAndSetSemantics { contentDescription = "切换目标，${titles[index]}" }.then(inset),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                        Text(if (titleFits) titles[index] else header.wrappedTitle(index), style = labelStyle,
                            modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.Rounded.ExpandMore, null, tint = muted, modifier = Modifier.size(AppTheme.Space.l))
                    }
                }
            )
        }
    }
}

@Composable
internal fun RatingGoalTile(
    tool: RatingShortcut, card: RatingCard?, suggested: RatingCard.Preview?, wide: Boolean,
    open: (RatingWidgetAction) -> Unit, header: RatingTile.GoalHeader? = null
) {
    val sideBySide = wide && !shouldStackHeader(LocalDensity.current.fontScale)
    val target = suggested?.distanceTarget
    val info = card?.check
    when {
        info != null -> {
            RatingSummaryRow(if (header == null) info.headline else null, wide = wide, hint = "查看${info.headline}明细",
                action = { open(RatingWidgetAction.Goal(card.id)) }) {
                GoalChecklist(tool, info, card, wide, sideBySide, showLabel = header?.includesMode != true)
            }
        }
        tool == RatingShortcut.PLATE || tool == RatingShortcut.LEVEL -> {
            RatingTileStatus(tool, "选择目标", wide) { open(RatingWidgetAction.Tool(tool)) }
        }
        target != null -> {
            RatingSummaryRow(tool.title, wide = wide, hint = "打开${tool.title}",
                action = { open(RatingWidgetAction.Distance(target)) }) {
                GoalDistance(suggested, wide, sideBySide)
            }
        }
        else -> RatingTileStatus(tool, if (tool == RatingShortcut.NEAR) "暂无可加分推荐" else "暂无推荐", wide) {
            open(RatingWidgetAction.Tool(tool))
        }
    }
}

@Composable
private fun GoalChecklist(
    tool: RatingShortcut, tile: RatingCheckTile, card: RatingCard, wide: Boolean, sideBySide: Boolean, showLabel: Boolean
) {
    if (sideBySide) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.l)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                if (showLabel) GoalLabel(tool, tile)
                GoalProgress(tile, card)
            }
            card.preview?.let { GoalSuggestion(it, Modifier.weight(1f)) }
        }
    } else {
        if (showLabel) GoalLabel(tool, tile)
        GoalProgress(tile, card)
        if (wide) card.preview?.let { GoalSuggestion(it, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun GoalLabel(tool: RatingShortcut, tile: RatingCheckTile) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
        val logo = tile.asset?.let { MaimaiConstants.drawableResId(it) }
        if (logo != null) {
            Image(painterResource(logo), contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.size(width = AppTheme.Space.xl * 2, height = AppTheme.Space.xl))
        } else {
            ShortcutIcon(tool, AppTheme.IconTileSize.compact)
        }
        Text(tile.subtitle ?: tool.title, style = AppTheme.AppTypography.cellTitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GoalProgress(tile: RatingCheckTile, card: RatingCard) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
        if (card.isCountable) {
            // The checklist already includes unavailable charts in its denominator.
            ChecklistCompletionHero(card.detail, tile.completed, tile.total, Modifier.goalCompletion(card.id, tile.completion))
        } else {
            Text(card.detail, style = AppTheme.AppTypography.bodySecondary, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        card.update?.let { Text(it, style = AppTheme.AppTypography.cellTitle, color = AppTheme.Palette.goalComplete) }
    }
}

@Composable
private fun GoalSuggestion(row: RatingCard.Preview, modifier: Modifier) {
    ChartListRow(row.song, row.song.title, row.difficulty, row.badge, singleLineTitle = true,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "${row.song.title}，${row.song.type}，${row.badge}"
        }) {}
}

@Composable
private fun GoalDistance(row: RatingCard.Preview, wide: Boolean, sideBySide: Boolean) {
    val chart: @Composable (Modifier) -> Unit = { modifier ->
        ChartListRow(row.song, row.index, detail = null, singleLineTitle = true,
            modifier = modifier.clearAndSetSemantics {
                contentDescription = "${row.song.title}，${row.song.type}，${PracticePicker.badge(row.song, row.index)}"
            })
    }
    val scores: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, horizontalAlignment = if (sideBySide) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            row.currentText?.let {
                AppAutoShrinkText("当前 $it", style = AppTheme.AppTypography.rowMetric,
                    color = MaterialTheme.colorScheme.onSurface, minScale = 0.8f)
            }
            row.note?.let {
                if (wide) {
                    Text(it, style = AppTheme.AppTypography.cellMetric, color = AppTheme.accentText, maxLines = 2,
                        textAlign = if (sideBySide) TextAlign.End else TextAlign.Start, overflow = TextOverflow.Ellipsis)
                } else {
                    AppAutoShrinkText(it, style = AppTheme.AppTypography.captionMono, color = AppTheme.accentText,
                        minScale = 0.75f)
                }
            }
        }
    }
    if (sideBySide) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            chart(Modifier.weight(1f))
            scores(Modifier.weight(1f))
        }
    } else {
        chart(Modifier.fillMaxWidth())
        scores(Modifier.fillMaxWidth())
    }
}

private class GoalPulse(var previous: RatingCheckTile.Completion) {
    val phase = Animatable(1f)
}

/** Let the new status settle into place once, only after observing that goal finish. */
@Composable
private fun Modifier.goalCompletion(id: String, result: RatingCheckTile.Completion): Modifier {
    val pulse = remember(id) { GoalPulse(result) }
    LaunchedEffect(pulse, result) {
        val previous = pulse.previous
        pulse.previous = result
        if (result.justCompletedAfter(previous) && ValueAnimator.areAnimatorsEnabled()) {
            pulse.phase.snapTo(0f)
            pulse.phase.animateTo(1f, tween(durationMillis = 360, easing = LinearOutSlowInEasing))
        } else if (pulse.phase.value != 1f) {
            pulse.phase.snapTo(1f)
        }
    }
    if (!result.complete || !result.hasNewResults) return this
    return graphicsLayer {
        val remaining = 1f - pulse.phase.value
        alpha = 1f - 0.32f * remaining
        translationY = remaining * AppTheme.Space.xs.toPx()
    }
}
