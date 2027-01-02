package dev.sorrowrain.starfold.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.RatingShowcase
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.services.CoverImageView
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable
internal fun RatingShowcaseTile(
    showcase: RatingShowcase,
    onBrowse: () -> Unit,
    onChart: (ChartRef) -> Unit,
    isEditing: () -> Boolean,
    /** Read only by the export button. See `DataStore.b50ExportProgress`. */
    exportProgress: () -> String?,
    onExport: () -> Unit
) {
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardPadding)) {
            AppDenseFontScale {
                AppSectionHeader(
                    title = RatingWidgetKind.SHOWCASE.title, style = AppSectionHeaderStyle.Widget,
                    titleActionLabel = "查看 B50 榜单", titleAction = { if (!isEditing()) onBrowse() }
                ) {
                    ShowcaseExportButton(exportProgress) { if (!isEditing()) onExport() }
                }
            }
            if (showcase.items.isEmpty()) {
                Text("同步成绩后查看上榜曲绘", style = AppTheme.AppTypography.bodySecondary,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                ShowcaseSelection(showcase, isEditing, onChart)
            }
        }
    }
}

@Composable
private fun ShowcaseExportButton(exportProgress: () -> String?, onClick: () -> Unit) {
    val progress = exportProgress()
    val dark = LocalIsDarkTheme.current
    AppInlineButton(
        title = progress?.let { "取消 $it" } ?: "生成",
        icon = if (progress == null) Icons.Rounded.Image else Icons.Rounded.Stop,
        tint = if (dark) Color.White else Color.Black,
        isSolidActive = !dark,
        widthReference = if (progress == null) null else "取消 50/50",
        modifier = Modifier.semantics {
            contentDescription = if (progress == null) "生成 B50 图片" else "取消生成 B50 图片"
            if (progress != null) stateDescription = progress
        },
        onClick = onClick
    )
}

/** Owns the selection, so a scrub moves only the highlight and the selected row. */
@Composable
private fun ShowcaseSelection(showcase: RatingShowcase, isEditing: () -> Boolean, onChart: (ChartRef) -> Unit) {
    var pickedID by rememberSaveable { mutableStateOf<String?>(null) }
    val current = showcase.selection(pickedID) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardPadding)) {
        JacketWall(showcase, current) { if (!isEditing()) pickedID = it.id }
        val entry = current.entry
        BestRecordCell(record = entry.record, song = entry.song,
            modifier = Modifier.fillMaxWidth(),
            rank = entry.rank, region = showcase.region, showcaseGroup = current.group,
            onClick = entry.song?.let { song ->
                { if (!isEditing()) onChart(ChartRef(song, entry.record.levelIndex)) }
            })
    }
}

@Composable
private fun JacketWall(showcase: RatingShowcase, current: RatingShowcase.Item, onPick: (RatingShowcase.Item) -> Unit) {
    fun pick(point: Offset, size: IntSize) {
        if (size.width == 0 || size.height == 0) return
        showcase.hit(point.x.toDouble() / size.width, point.y.toDouble() / size.height)?.let(onPick)
    }
    fun advance(step: Int): Boolean {
        val next = showcase.selection(current.id, step) ?: return false
        onPick(next)
        return true
    }
    val split = showcase.panels.firstOrNull()?.columns?.takeIf { showcase.panels.size > 1 }
    // Read while drawing only: moving the highlight touches none of the covers.
    val mark = rememberUpdatedState(showcase.wall.indexOfFirst { it?.id == current.id } to current.bucket)
    val dark = LocalIsDarkTheme.current
    val contrast = if (dark) AppTheme.Palette.pageDark else AppTheme.Palette.surfaceLight
    val oldTint = if (dark) AppTheme.Palette.b35 else AppTheme.textOnTint(AppTheme.Palette.b35, isDark = false)
    val newTint = if (dark) AppTheme.Palette.b15 else AppTheme.textOnTint(AppTheme.Palette.b15, isDark = false)
    Box(
        Modifier.fillMaxWidth().aspectRatio(showcase.columns.toFloat() / showcase.lines)
            .clearAndSetSemantics {
                contentDescription = "上榜曲绘，${current.accessibilityLabel}"
                customActions = listOf(
                    CustomAccessibilityAction("上一张谱面") { advance(-1) },
                    CustomAccessibilityAction("下一张谱面") { advance(1) }
                )
            }
            .pointerInput(showcase) { detectRatingJacketGesture(onPick = ::pick) }
            .drawWithContent {
                drawContent()
                val (position, bucket) = mark.value
                if (position < 0) return@drawWithContent
                val cell = wallCell(showcase, split, position, IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    layoutDirection == LayoutDirection.Rtl)
                val radius = AppTheme.Radius.micro.toPx()
                fun outline(color: Color, width: Dp) {
                    val line = ceil(width.toPx())
                    drawRoundRect(color, topLeft = Offset(cell.left + line / 2, cell.top + line / 2),
                        size = Size(cell.width - line, cell.height - line),
                        cornerRadius = CornerRadius((radius - line / 2).coerceAtLeast(0f)), style = Stroke(line))
                }
                outline(contrast, AppTheme.Stroke.outline)
                outline(if (bucket == 0) oldTint else newTint, AppTheme.Stroke.focus)
            }
    ) {
        JacketGrid(showcase, split)
    }
}

/** The covers never depend on the selection, so a scrub skips this whole grid. */
@Composable
private fun JacketGrid(showcase: RatingShowcase, split: Int?) {
    val shape = RoundedCornerShape(AppTheme.Radius.micro)
    val placeholder = if (LocalIsDarkTheme.current) AppTheme.Palette.insetDark else AppTheme.Palette.insetLight
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            showcase.wall.forEach { item ->
                Box(Modifier.clip(shape).background(placeholder)) {
                    if (item != null) CoverImageView(item.entry.song, modifier = Modifier.fillMaxSize())
                }
            }
        }
    ) { cells, constraints ->
        val size = IntSize(constraints.maxWidth, constraints.maxHeight)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val placed = cells.mapIndexed { position, cell ->
            val rect = wallCell(showcase, split, position, size, rtl)
            cell.measure(Constraints.fixed(rect.width, rect.height)) to rect
        }
        layout(size.width, size.height) {
            placed.forEach { (cell, rect) -> cell.place(rect.left, rect.top) }
        }
    }
}

/** A cover's pixel bounds, shared by the grid and its highlight. Spacing applies only between cells,
 * keeping the outside edges flush and hit areas unchanged. */
private fun Density.wallCell(showcase: RatingShowcase, split: Int?, position: Int, size: IntSize, rtl: Boolean): IntRect {
    val column = position % showcase.columns
    val line = position / showcase.columns
    val inset = AppTheme.wallInset.roundToPx()
    val wide = (AppTheme.wallInset + AppTheme.coverGutter).roundToPx()
    val start = if (column == 0) 0 else if (column == split) wide else inset
    val end = if (column + 1 == showcase.columns) 0 else if (column + 1 == split) wide else inset
    val top = if (line == 0) 0 else inset
    val bottom = if (line + 1 == showcase.lines) 0 else inset
    val left = size.width * column / showcase.columns + start
    val right = (size.width * (column + 1) / showcase.columns - end).coerceAtLeast(left)
    val upper = size.height * line / showcase.lines + top
    val lower = (size.height * (line + 1) / showcase.lines - bottom).coerceAtLeast(upper)
    return if (rtl) IntRect(size.width - right, upper, size.width - left, lower) else IntRect(left, upper, right, lower)
}

/** Both the showcase and practice covers yield diagonal and vertical motion to the page. */
internal suspend fun PointerInputScope.detectRatingJacketGesture(
    onPick: ((Offset, IntSize) -> Unit)? = null,
    onSwipe: ((Float) -> Unit)? = null
) {
    awaitEachGesture {
        // In the picker, the child clickable owns taps. Take over only a clear horizontal drag.
        val down = awaitFirstDown(requireUnconsumed = false)
        var sweeping = false
        while (true) {
            val change = awaitPointerEvent().changes.singleOrNull() ?: break
            if (change.id != down.id || change.isConsumed) break
            val delta = change.position - down.position
            if (!sweeping && delta.getDistance() >= viewConfiguration.touchSlop) {
                if (!RatingShowcase.isSweep(delta.x, delta.y)) break
                sweeping = true
            }
            if (sweeping) change.consume()
            if (sweeping || !change.pressed) onPick?.invoke(change.position, size)
            if (!change.pressed) {
                if (sweeping && abs(delta.x) > AppTheme.Space.xl.toPx() && RatingShowcase.isSweep(delta.x, delta.y)) {
                    onSwipe?.invoke(delta.x)
                }
                break
            }
        }
    }
}
