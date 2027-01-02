package dev.sorrowrain.starfold.models

import kotlin.math.abs

/** The wall and the ranked list share the same two cached groups. */
internal class RatingShowcase(input: RatingInput) {
    companion object {
        /** Diagonal movement should keep scrolling the enclosing page. */
        fun isSweep(dx: Float, dy: Float) = abs(dx) > abs(dy) * 1.35f
    }

    class Item(val bucket: Int, val entry: RatingBestList.Entry) {
        val id: String = "$bucket/${entry.record.id}"
        val group: String get() = if (bucket == 0) "B35" else "B15"
        val accessibilityLabel: String get() = "$group，${entry.accessibilityLabel}"
    }

    class Panel(val bucket: Int, val columns: Int, val count: Int) {
        val title: String get() = if (bucket == 0) "B35" else "B15"
    }

    val region = input.region
    val items: List<Item>
    val panels: List<Panel>
    val columns: Int
    val lines: Int
    val wall: List<Item?>

    init {
        fun items(bucket: Int): List<Item> {
            if (!input.hasScores || !input.catalogReady) return emptyList()
            return RatingBestList(input.best50, bucket, input.songsById).entries.map { Item(bucket, it) }
        }
        val old = items(0)
        val current = items(1)
        this.items = old + current
        val split = old.isNotEmpty() && current.isNotEmpty()
        val oldWidth = when {
            old.isEmpty() -> 0
            split || old.size > 10 -> 7
            else -> 5
        }
        val currentWidth = when {
            current.isEmpty() -> 0
            split -> 3
            else -> 5
        }
        panels = listOf(Panel(0, oldWidth, old.size), Panel(1, currentWidth, current.size)).filter { it.count > 0 }
        columns = oldWidth + currentWidth
        lines = panels.maxOfOrNull { (it.count + it.columns - 1) / it.columns } ?: 0
        wall = buildList {
            repeat(lines) { line ->
                repeat(oldWidth) { column -> add(old.getOrNull(line * oldWidth + column)) }
                repeat(currentWidth) { column -> add(current.getOrNull(line * currentWidth + column)) }
            }
        }
    }

    fun hit(x: Double, y: Double): Item? {
        if (!(x >= 0 && x < 1 && y >= 0 && y < 1) || wall.isEmpty()) return null
        val offset = (y * lines).toInt() * columns + (x * columns).toInt()
        return wall[offset]
    }

    fun selection(id: String?, step: Int = 0): Item? {
        if (items.isEmpty()) return null
        val current = items.indexOfFirst { it.id == id }.coerceAtLeast(0)
        return items[(current + step % items.size + items.size) % items.size]
    }
}
