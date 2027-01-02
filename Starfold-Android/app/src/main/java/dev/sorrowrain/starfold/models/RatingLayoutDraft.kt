package dev.sorrowrain.starfold.models

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

/** Freeze the layout context, not the scores, until this account finishes editing. */
internal class RatingLayoutDraft(
    val scope: String,
    val context: RatingLayoutContext,
    val original: RatingWidgetLayout,
    private val changes: List<RatingWidgetLayout> = emptyList()
) {
    val layout get() = changes.lastOrNull() ?: original
    val canUndo get() = changes.isNotEmpty()
    val isDirty get() = layout != original

    fun commit(currentScope: String): RatingWidgetLayout? = layout.takeIf { currentScope == scope && isDirty }

    fun applying(next: RatingWidgetLayout) = if (layout == next) this
        else RatingLayoutDraft(scope, context, original, changes + next)

    fun undoing() = if (!canUndo) this else RatingLayoutDraft(scope, context, original, changes.dropLast(1))

    fun position(kind: RatingWidgetKind) = context.visible(layout).indexOf(kind).takeIf { it >= 0 }

    fun moving(kind: RatingWidgetKind, onto: RatingWidgetKind): RatingWidgetLayout {
        val index = position(onto) ?: return layout
        return context.moved(layout, kind, index)
    }

    /** Preview and commit use the frozen order. Gaps refer to the first card after the landing. */
    fun dropping(slots: RatingDropSlots, target: RatingDropTarget): RatingWidgetLayout {
        val source = slots.source
        val visible = context.visible(layout)
        if (source !in visible) return layout
        val others = visible - source
        val index: Int
        val row: RatingWidgetRow
        when (target) {
            RatingDropTarget.Original -> return layout
            is RatingDropTarget.Card -> return moving(source, target.kind)
            is RatingDropTarget.Row -> {
                if (source !in slots.pairable) return layout
                index = target.before?.let { others.indexOf(it) } ?: others.size
                if (index < 0) return layout
                row = RatingWidgetRow(source)
            }
            is RatingDropTarget.Half -> {
                val offset = others.indexOf(target.partner)
                if (source !in slots.pairable || target.partner !in slots.pairable || offset < 0) return layout
                index = if (target.leading) offset else offset + 1
                row = if (target.leading) RatingWidgetRow(source, target.partner) else RatingWidgetRow(target.partner, source)
            }
        }
        return context.placing(layout, source, index, row, slots.pairs)
    }
}

internal sealed interface RatingDropTarget {
    data object Original : RatingDropTarget
    data class Card(val kind: RatingWidgetKind) : RatingDropTarget
    data class Row(val before: RatingWidgetKind?) : RatingDropTarget
    data class Half(val partner: RatingWidgetKind, val leading: Boolean) : RatingDropTarget
}

/** A stationary hold can start anywhere, including on the jackets. During browsing
 * leave the goal switcher to its own menu. */
internal object RatingCardHold {
    const val EDIT_DELAY_MILLIS = 260L

    fun accepts(editing: Boolean, overSwitcher: Boolean, travel: Float, slop: Float) =
        (editing || !overSwitcher) && travel < slop
}

/** Positions at pickup stay fixed while neighbouring cards animate into their new places. */
internal class RatingDropSlots(
    val source: RatingWidgetKind,
    val origin: Rect,
    val anchor: Offset,
    val frames: Map<RatingWidgetKind, Rect>,
    pairable: Set<RatingWidgetKind> = emptySet(),
    private val rightToLeft: Boolean = false
) {
    val wide = origin.width > (frames.values.maxOfOrNull { it.right } ?: 0f) / 2
    private val bottom = frames.values.maxOfOrNull { it.bottom } ?: origin.center.y

    val pairable = pairable.filterTo(mutableSetOf()) { it.canShareRow }
    private data class Band(val start: Int, val frame: Rect, val row: RatingWidgetRow) {
        val end get() = start + if (row.second == null) 1 else 2
    }
    private val bands: List<Band>
    private val order: List<RatingWidgetKind>
    val pairs: List<RatingWidgetRow>

    init {
        val ordered = frames.entries.sortedWith(
            compareBy<Map.Entry<RatingWidgetKind, Rect>> { it.value.top }
                .thenBy { if (rightToLeft) -it.value.left else it.value.left }
        )
        order = ordered.map { it.key }
        val rows = mutableListOf<Band>()
        for ((offset, entry) in ordered.withIndex()) {
            val last = rows.lastOrNull()
            val rect = entry.value
            if (last != null && last.row.second == null && abs(rect.center.y - last.frame.center.y) < 1f) {
                val bounds = Rect(minOf(last.frame.left, rect.left), minOf(last.frame.top, rect.top),
                    maxOf(last.frame.right, rect.right), maxOf(last.frame.bottom, rect.bottom))
                rows[rows.lastIndex] = last.copy(frame = bounds, row = last.row.copy(second = entry.key))
            } else {
                rows.add(Band(offset, rect, RatingWidgetRow(entry.key)))
            }
        }
        bands = rows
        pairs = rows.map { it.row }.filter { it.second != null }
    }

    private fun gap(offset: Int): RatingDropTarget.Row {
        val next = if (order.getOrNull(offset) == source) offset + 1 else offset
        return RatingDropTarget.Row(order.getOrNull(next))
    }

    /** Compact cards follow the finger. A slightly wider exit threshold avoids flicker at a gap. */
    fun landing(point: Offset, keeping: RatingDropTarget, atBottom: Boolean, tolerance: Float): RatingDropTarget {
        if (source !in frames) return RatingDropTarget.Original
        if (source !in pairable) {
            val previous = (keeping as? RatingDropTarget.Card)?.kind ?: source
            val nearest = target(point, previous, atBottom, tolerance)
            return if (nearest == source) RatingDropTarget.Original else RatingDropTarget.Card(nearest)
        }
        val delta = point - anchor
        if (delta.getDistance() <= tolerance) return RatingDropTarget.Original
        if (atBottom) return RatingDropTarget.Row(null)
        fun extra(target: RatingDropTarget) = if (target == keeping) tolerance * 0.75f else 0f
        for (band in bands) {
            val rect = band.frame
            val across = source in band.row && abs(delta.y) <= tolerance
            val edge = minOf(rect.height / 5, tolerance * 1.5f)
            val before = gap(band.start)
            val after = gap(band.end)
            if (!across && point.y <= rect.top + edge + extra(before)) return before
            if (!across && point.y >= rect.bottom - edge - extra(after)) continue
            val x = (point.x - rect.center.x) * if (rightToLeft) -1 else 1
            val second = band.row.second
            if (second != null) {
                val between = gap(band.start + 1)
                if (abs(x) <= tolerance * 1.5f + extra(between)) return between
                val partner = if (x < 0f) band.row.first else second
                if (partner == source) return RatingDropTarget.Original
                return RatingDropTarget.Half(partner, leading = x < 0f)
            }
            val partner = band.row.first
            if (partner == source) return RatingDropTarget.Original
            if (partner in pairable) {
                if (abs(x) < tolerance && keeping is RatingDropTarget.Half && keeping.partner == partner) return keeping
                return RatingDropTarget.Half(partner, leading = x < 0f)
            }
            if (abs(point.y - rect.center.y) < tolerance && (keeping == before || keeping == after)) return keeping
            return if (point.y < rect.center.y) before else after
        }
        return RatingDropTarget.Row(null)
    }

    /** Taller widgets and a single-column accessibility layout keep their moving-edge gesture. */
    fun target(point: Offset, keeping: RatingWidgetKind, atBottom: Boolean, tolerance: Float): RatingWidgetKind {
        val current = frames[keeping] ?: return keeping
        if (source !in frames) return keeping
        val delta = point - anchor
        if (delta.getDistance() <= tolerance) return source
        // Lead with the moving edge so tall cards can displace shorter neighbours.
        val inset = minOf(origin.height / 3, tolerance * 3)
        val y = when {
            atBottom -> bottom
            delta.y > tolerance -> origin.bottom - inset + delta.y
            delta.y < -tolerance -> origin.top + inset + delta.y
            else -> origin.center.y
        }
        val x = if (wide) point.x else origin.center.x + delta.x
        fun distance(frame: Rect) = Offset(
            x - x.coerceIn(frame.left, frame.right),
            y - y.coerceIn(frame.top, frame.bottom)
        ).getDistance()
        // A point exactly between two columns has the same answer in either map order.
        val nearest = frames.entries.minWithOrNull(
            compareBy<Map.Entry<RatingWidgetKind, Rect>> { distance(it.value) }
                .thenBy { it.value.top }.thenBy { it.value.left }
        ) ?: return keeping
        return if (distance(nearest.value) + tolerance < distance(current)) nearest.key else keeping
    }
}
