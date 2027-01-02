package dev.sorrowrain.starfold.views

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.models.RatingCardHold
import dev.sorrowrain.starfold.models.RatingDropSlots
import dev.sorrowrain.starfold.models.RatingDropTarget
import dev.sorrowrain.starfold.models.RatingLayoutDraft
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.models.RatingWidgetSection
import dev.sorrowrain.starfold.services.RatingCard
import dev.sorrowrain.starfold.services.RatingTile
import dev.sorrowrain.starfold.services.RatingTileRow
import dev.sorrowrain.starfold.theme.AppTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** Remember the tapped row's viewport position across the queue card's initial and loaded sizes. */
internal class RatingRowAnchor {
    private var pinned: Float? = null
    /** The row's current viewport position, asked for only when it is needed. */
    var locate: () -> Float? = { null }

    val isPinned: Boolean get() = pinned != null

    fun capture() { pinned = locate() }
    fun release() { pinned = null }

    fun place(position: Float?, scroll: LazyListState) {
        val target = pinned ?: return
        if (position == null || scroll.isScrollInProgress) {
            release()
            return
        }
        val delta = position - target
        if (abs(delta) >= 1f) {
            // The list may already have clamped itself at the bottom when the queue shrank.
            val consumed = scroll.dispatchRawDelta(delta)
            if (abs(delta - consumed) > 1f) release()
        }
    }
}

/** One keyed layout keeps the original cards, their pagers and the active pointer
 * mounted across entering edit mode, crossing rows and dropping. */
@Composable
internal fun RatingEditCanvas(
    kinds: List<RatingWidgetKind>, cards: List<RatingCard>, layout: RatingWidgetLayout,
    editor: RatingPageEditor, scrollState: LazyListState, ready: Boolean,
    onBeginEdit: (RatingWidgetKind) -> Unit, modifier: Modifier, anchor: RatingRowAnchor,
    tileView: @Composable (RatingTile, Boolean, Modifier) -> Unit
) {
    val canvas = remember(editor) { WidgetCanvas() }
    val drag = canvas.drag?.takeIf { it.draft === editor.draft }
    val density = LocalDensity.current
    val singleColumn = shouldStackHeader(density.fontScale)
    val gap = AppTheme.cardSpacing
    val preview = remember(drag, drag?.target, layout) {
        drag?.let { it.draft.dropping(it.slots, it.target) }?.takeIf { it != layout }
    }
    val items = remember(kinds, cards, layout, singleColumn, drag, preview) {
        val order = if (drag != null && preview != null) drag.draft.context.visible(preview) else kinds
        buildList<Pair<RatingTile, RatingWidgetKind?>> {
            for (row in RatingTileRow.make(order, cards, singleColumn, preview ?: layout)) {
                add(row.first to row.second?.kind)
                row.second?.let { add(it to row.first.kind) }
            }
        }
    }
    val pairable = remember(items, singleColumn) {
        if (singleColumn) emptySet() else items.mapTo(mutableSetOf()) { (tile, _) -> tile.kind }
    }
    val landingIndex = if (preview == null) -1 else items.indexOfFirst { it.first.kind == drag?.slots?.source }

    LaunchedEffect(drag, scrollState) {
        if (drag == null) return@LaunchedEffect
        val edge = with(density) { AppTheme.rowMinHeight.toPx() }
        var last = withFrameNanos { it }
        while (canvas.drag === drag) {
            val now = withFrameNanos { it }
            val area = canvas.area?.takeIf { it.isAttached } ?: break
            val speed = drag.refresh(area, edge, scrollState.canScrollForward)
            if ((speed > 0f && scrollState.canScrollForward) || (speed < 0f && scrollState.canScrollBackward)) {
                val seconds = ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                drag.scrolled += scrollState.scrollBy(speed * seconds)
            }
            last = now
        }
    }

    // Lookahead measures each real card at its natural height. The regular pass
    // gives both siblings the taller measurement before either is drawn. The
    // cache is local to this layout, never published as state for a later frame.
    val heights = remember(items) { IntArray(items.size) }
    fun anchorPosition(): Float? {
        val area = canvas.area?.takeIf { it.isAttached } ?: return null
        return canvas.frames[RatingWidgetKind.PRACTICE]?.let { area.positionInRoot().y + it.top }
    }
    SideEffect { anchor.locate = ::anchorPosition }
    LookaheadScope {
        Layout(modifier = modifier.fillMaxWidth().onGloballyPositioned { area ->
            canvas.area = area
            if (anchor.isPinned) {
                if (editor.editing) anchor.release() else anchor.place(anchorPosition(), scrollState)
            }
        }
            .widgetGestures(canvas, editor, ready, onBeginEdit, pairable), content = {
            if (landingIndex >= 0) {
                val shape = RoundedCornerShape(AppTheme.Radius.card)
                Box(Modifier.layoutId(LandingMarker).zIndex(3f)
                    .background(AppTheme.accent.copy(alpha = 0.08f), shape)
                    .border(AppTheme.Stroke.focus, AppTheme.accentText, shape)
                    .clearAndSetSemantics { })
            }
            items.forEachIndexed { index, (tile, partner) ->
                key(tile.kind) {
                    val held = drag?.takeIf { it.slots.source == tile.kind }
                    val switcher = if (tile.pagesGoals) Modifier.onGloballyPositioned {
                        canvas.controls[tile.kind] = it
                    } else Modifier
                    WidgetCell(tile.kind, canvas, held, editor, ready, onBeginEdit, index, items.size) {
                        val wide = held?.slots?.wide ?: (partner == null)
                        if (tile.kind.section == RatingWidgetSection.SCORE || tile.kind.section == RatingWidgetSection.TOOLS) {
                            tileView(tile, wide, switcher)
                        } else {
                            // Let a swipe start in the horizontal margins of a goal pager.
                            AppCard(padding = if (tile.pagesGoals) 0.dp else AppTheme.cardPadding) {
                                val inset = if (tile.pagesGoals) Modifier.padding(vertical = AppTheme.cardPadding) else Modifier
                                AppInsetGroup(modifier = if (wide) inset else inset.pairedContentHeight()) {
                                    tileView(tile, wide, switcher)
                                }
                            }
                        }
                    }
                }
            }
        }) { children, limits ->
            val byKind = children.associateBy { it.layoutId }
            val gapPx = gap.roundToPx()
            val half = ((limits.maxWidth - gapPx) / 2).coerceAtLeast(0)
            val cells = ArrayList<Placeable>(items.size)
            val top = IntArray(items.size)
            var height = 0
            var start = 0
            var marker: Placeable? = null
            var markerX = 0
            while (start < items.size) {
                val paired = items[start].second != null
                val count = if (paired) 2 else 1
                val width = if (paired) half else limits.maxWidth
                val equalHeight = if (!isLookingAhead && paired) heights[start] else 0
                var rowHeight = 0
                for (index in start until start + count) {
                    val kind = items[index].first.kind
                    val held = drag?.slots?.takeIf { it.source == kind }
                    val constraints = when {
                        held != null -> Constraints.fixed(held.origin.width.roundToInt(), held.origin.height.roundToInt())
                        equalHeight > 0 -> Constraints.fixed(width, equalHeight)
                        else -> Constraints.fixedWidth(width)
                    }
                    val card = byKind.getValue(kind).measure(constraints)
                    cells.add(card)
                    top[index] = height
                    rowHeight = maxOf(rowHeight, card.height)
                }
                if (isLookingAhead) heights[start] = rowHeight
                if (landingIndex in start until start + count) {
                    markerX = if (landingIndex == start) 0 else limits.maxWidth - half
                    marker = byKind[LandingMarker]?.measure(Constraints.fixed(width, rowHeight))
                }
                height += rowHeight + gapPx
                start += count
            }
            layout(limits.maxWidth, (height - gapPx).coerceAtLeast(0)) {
                marker?.placeRelative(markerX, top[landingIndex])
                val rtl = layoutDirection == LayoutDirection.Rtl
                cells.forEachIndexed { i, cell ->
                    val second = i > 0 && top[i - 1] == top[i]
                    val relX = if (second) limits.maxWidth - half else 0
                    // Record final frame before parent onGloballyPositioned fires, so row anchor compensates in the same frame.
                    if (!isLookingAhead) {
                        val absX = if (rtl) limits.maxWidth - relX - cell.width else relX
                        canvas.frames[items[i].first.kind] = Rect(
                            Offset(absX.toFloat(), top[i].toFloat()),
                            androidx.compose.ui.geometry.Size(cell.width.toFloat(), cell.height.toFloat())
                        )
                    }
                    cell.placeRelative(relX, top[i])
                }
            }
        }
    }
}

/** A plain inset group trims the row's own vertical padding after measuring it.
 * Restore that allowance when a finite row height is supplied to its button. */
private fun Modifier.pairedContentHeight() = layout { measurable, constraints ->
    val inner = if (constraints.hasBoundedHeight) {
        constraints.copy(maxHeight = constraints.maxHeight + 2 * AppTheme.itemSpacing.roundToPx())
    } else constraints
    val child = measurable.measure(inner)
    layout(child.width, child.height) { child.placeRelative(0, 0) }
}

@Composable
private fun WidgetCell(
    kind: RatingWidgetKind, canvas: WidgetCanvas, held: WidgetDrag?, editor: RatingPageEditor,
    ready: Boolean, onBeginEdit: (RatingWidgetKind) -> Unit, index: Int, count: Int, content: @Composable () -> Unit
) {
    val requester = remember { BringIntoViewRequester() }
    val locate = ready && editor.destination == kind
    LaunchedEffect(locate) {
        if (locate) {
            withFrameNanos { }
            requester.bringIntoView()
            if (editor.destination == kind) editor.located()
        }
    }
    DisposableEffect(canvas, kind) {
        onDispose {
            canvas.frames.remove(kind)
            canvas.controls.remove(kind)
        }
    }
    // Browsing keeps the position in a plain holder, so a card that grows or shrinks recomposes no neighbour.
    // The animated slot exists only while editing, seeded with where the card already is.
    val placed = remember { PlacedPosition() }
    val active = editor.editing || held != null
    var slot by remember(active) { mutableStateOf(if (active) placed.value else Offset.Unspecified) }
    var settling by remember { mutableStateOf(false) }
    val elevation = animateDpAsState(if (held == null) 0.dp else AppTheme.Space.m, label = "Widget elevation")
    val motion = if (slot.isSpecified) remember { Animatable(slot, Offset.VectorConverter) } else null
    LaunchedEffect(slot, held, editor.editing) {
        if (motion == null) {
            settling = false
            return@LaunchedEffect
        }
        if (!editor.editing) {
            motion.snapTo(slot)
            settling = false
        } else if (held != null) {
            settling = true
            snapshotFlow { held.topLeft }.collect { motion.snapTo(it) }
        } else {
            val damping = if (settling) Spring.DampingRatioLowBouncy else Spring.DampingRatioNoBouncy
            motion.animateTo(slot, spring(dampingRatio = damping, stiffness = Spring.StiffnessMediumLow))
            settling = false
        }
    }

    val shape = RoundedCornerShape(AppTheme.Radius.card)
    val editing = editor.editing
    val editProgress = animateFloatAsState(if (editing) 1f else 0f, label = "Widget edit controls")
    Box(Modifier.layoutId(kind).bringIntoViewRequester(requester)
        .onPlaced {
            val position = it.positionInParent()
            canvas.frames[kind] = Rect(position, it.size.toSize())
            placed.value = position
            if (active) slot = position
        }
        .zIndex(if (held != null) 2f else if (settling) 1f else 0f)
        .graphicsLayer {
            if (editing && slot.isSpecified && motion != null) {
                val offset = (held?.topLeft ?: motion.value) - slot
                translationX = offset.x
                translationY = offset.y
            }
            this.shape = shape
            clip = false
            shadowElevation = elevation.value.toPx().coerceAtLeast(0f)
            scaleX = 1f + (elevation.value / AppTheme.Space.m) * 0.025f
            scaleY = scaleX
        }
        .editAction(kind, ready && !editing, onBeginEdit)
    ) {
        Box(Modifier.fillMaxSize().then(if (editing) Modifier.clearAndSetSemantics {}
            .focusProperties { canFocus = false } else Modifier), propagateMinConstraints = true) { content() }
        if (editing) {
            val focused = editor.focused == kind
            val configure = editor.canConfigure(kind)
            val action = if (configure) {
                Modifier.clickable(role = Role.Button, onClickLabel = "调整内容") { editor.configure(kind) }
            } else {
                // Block the original controls without advertising an empty settings action.
                Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }
            }
            Box(Modifier.matchParentSize().graphicsLayer { alpha = editProgress.value }.clip(shape).then(action)
                .then(if (focused && canvas.drag == null) Modifier.border(AppTheme.Stroke.focus, AppTheme.accentText, shape) else Modifier)
                .semantics {
                    contentDescription = kind.title
                    selected = focused
                    stateDescription = "第 ${index + 1} 项，共 $count 项"
                    customActions = buildList {
                        if (index > 0) add(CustomAccessibilityAction("上移") {
                            editor.moveBy(kind, -1)
                            true
                        })
                        if (index < count - 1) add(CustomAccessibilityAction("下移") {
                            editor.moveBy(kind, 1)
                            true
                        })
                    }
                })
            val surface = MaterialTheme.colorScheme.surface
            val ink = MaterialTheme.colorScheme.onSurfaceVariant
            val badge = Modifier.size(AppTheme.Space.xl).graphicsLayer {
                alpha = editProgress.value
                scaleX = 0.75f + 0.25f * editProgress.value
                scaleY = scaleX
            }.background(surface, CircleShape)
            IconButton(onClick = { editor.hide(kind) }, modifier = Modifier.align(Alignment.TopStart)
                .offset(-AppTheme.Space.l, -AppTheme.Space.l)) {
                Icon(Icons.Rounded.RemoveCircle, "移出${kind.title}", tint = ink, modifier = badge)
            }
            if (configure) {
                // The whole card already owns the action, including the area under the pencil.
                Icon(Icons.Rounded.Edit, null, tint = surface, modifier = Modifier.align(Alignment.TopEnd)
                    .offset(AppTheme.Space.xs, -AppTheme.Space.xs).then(badge)
                    .padding(AppTheme.Stroke.focus).background(ink, CircleShape).padding(AppTheme.Space.xs))
            }
        }
    }
}

private fun Modifier.editAction(kind: RatingWidgetKind, enabled: Boolean, begin: (RatingWidgetKind) -> Unit) =
    if (!enabled) this else semantics {
        onLongClick(label = "编辑布局") {
            begin(kind)
            true
        }
    }

private object LandingMarker

/** The last placed position, deliberately not snapshot state. */
private class PlacedPosition {
    var value = Offset.Unspecified
}

private class WidgetCanvas {
    val frames = mutableMapOf<RatingWidgetKind, Rect>()
    val controls = mutableMapOf<RatingWidgetKind, LayoutCoordinates>()
    var area: LayoutCoordinates? = null
    var drag by mutableStateOf<WidgetDrag?>(null)
}

/** Listen above the cards so replacing a button with its edit overlay cannot cancel
 * a hold. Before the timeout both axes remain available to the list and pagers. */
@Composable
private fun Modifier.widgetGestures(
    canvas: WidgetCanvas, editor: RatingPageEditor, ready: Boolean, onBeginEdit: (RatingWidgetKind) -> Unit,
    pairable: Set<RatingWidgetKind>
): Modifier {
    val begin by rememberUpdatedState(onBeginEdit)
    val available by rememberUpdatedState(ready)
    val compact by rememberUpdatedState(pairable)
    val rtl by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val haptics = LocalHapticFeedback.current
    return pointerInput(canvas) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val initialDraft = editor.draft
            if ((!available && initialDraft == null) || !editor.acceptsCardGesture) return@awaitEachGesture
            val area = canvas.area?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val kind = canvas.frames.entries.firstOrNull { down.position in it.value }?.key ?: return@awaitEachGesture
            val root = area.localToRoot(down.position)
            val overSwitcher = canvas.controls[kind]?.takeIf { it.isAttached }?.boundsInRoot()?.contains(root) == true
            val slop = viewConfiguration.touchSlop
            val editing = initialDraft != null
            if (!RatingCardHold.accepts(editing, overSwitcher, 0f, slop)) return@awaitEachGesture
            val delay = if (editing) RatingCardHold.EDIT_DELAY_MILLIS else viewConfiguration.longPressTimeoutMillis
            val cancelled = withTimeoutOrNull(delay) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || !change.pressed || change.isConsumed) break
                    val delta = change.position - down.position
                    if (!RatingCardHold.accepts(editing, overSwitcher, delta.getDistance(), slop)) {
                        if (editing && abs(delta.x) > abs(delta.y)) change.consume()
                        break
                    }
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                }
                true
            }
            // Stopping a fling or waiting through a layout refresh isn't a hold on this card.
            if (cancelled == true || !area.isAttached || !editor.acceptsCardGesture || editor.draft !== initialDraft ||
                (area.localToRoot(down.position) - root).getDistance() >= slop) return@awaitEachGesture
            val frame = canvas.frames[kind]?.takeIf { down.position in it } ?: return@awaitEachGesture
            if (initialDraft == null) {
                if (!available) return@awaitEachGesture
                begin(kind)
            }
            val draft = editor.draft ?: return@awaitEachGesture
            val visible = draft.context.visible(draft.layout)
            if (kind !in visible) return@awaitEachGesture
            val slots = RatingDropSlots(kind, frame, down.position, canvas.frames.filterKeys { it in visible }, compact, rtl)
            val drag = WidgetDrag(draft, slots, root, slop)
            canvas.drag = drag
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
                while (true) {
                    val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                    val change = changes.singleOrNull()?.takeUnless { it.isConsumed }
                    changes.forEach { it.consume() }
                    if (change == null || change.id != down.id || !editor.acceptsCardGesture ||
                        editor.draft !== draft || !area.isAttached) break
                    drag.finger = area.localToRoot(change.position)
                    drag.place(change.position)
                    if (!change.pressed) {
                        editor.drop(slots, drag.target)
                        break
                    }
                }
            } finally {
                canvas.drag = null
            }
        }
    }
}

/** Keep the grabbed card under the pointer even while its parent is scrolling. */
private class WidgetDrag(
    val draft: RatingLayoutDraft, val slots: RatingDropSlots, private val pickup: Offset, private val slop: Float
) {
    var target by mutableStateOf<RatingDropTarget>(RatingDropTarget.Original)
    var topLeft by mutableStateOf(slots.origin.topLeft)
    var finger = pickup
    var scrolled = 0f
    private var lastDelta = Offset.Zero
    private var bottom = false
    private var moving = false

    fun place(point: Offset) {
        topLeft = slots.origin.topLeft + (point - slots.anchor)
        // Repacking a pair can change the list height. Only actual scrolling
        // contributes to the landing threshold, not a compensating layout shift.
        val delta = finger - pickup + Offset(0f, scrolled)
        if (delta == lastDelta) return
        lastDelta = delta
        if (!moving && delta.getDistance() <= slop) return
        moving = true
        target = slots.landing(slots.anchor + delta, target, bottom, slop)
    }

    fun refresh(area: LayoutCoordinates, edge: Float, canScrollForward: Boolean): Float {
        val viewport = area.boundsInRoot()
        val atBottom = (bottom || !canScrollForward) && finger.y > viewport.bottom - edge / 2
        if (atBottom != bottom) {
            bottom = atBottom
            lastDelta = Offset.Unspecified
        }
        place(finger - area.positionInRoot())
        if (!moving) return 0f
        val distance = when {
            finger.y < viewport.top + edge -> finger.y - viewport.top - edge
            finger.y > viewport.bottom - edge -> finger.y - viewport.bottom + edge
            else -> 0f
        }
        return distance.coerceIn(-edge, edge) * 10f
    }
}
