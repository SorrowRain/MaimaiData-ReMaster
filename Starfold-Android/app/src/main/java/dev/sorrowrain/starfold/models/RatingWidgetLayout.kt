package dev.sorrowrain.starfold.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

enum class RatingWidgetSection { SCORE, RECAP, GOALS, PRACTICE, TOOLS }

@Serializable
enum class RatingWidgetKind(val title: String, val detail: String) {
    @SerialName("showcase") SHOWCASE("B50", "查看 B35 和 B15 的上榜曲绘"),
    @SerialName("history") HISTORY("Rating 趋势", "回看每次同步的 Rating 走势"),
    @SerialName("changes") CHANGES("成绩变化", "找出最近提升的谱面"),
    @SerialName("plays") PLAYS("常玩谱面", "查看常玩的谱面和游玩次数"),
    @SerialName("near") NEAR("临门一脚", "找出接近 SSS 或 SSS+ 且达标后能加分的谱面"),
    @SerialName("plate") PLATE("牌子进度", "看目标牌子还差哪些谱面"),
    @SerialName("level") LEVEL("等级进度", "按等级查看未达成的谱面"),
    @SerialName("practice") PRACTICE("随便看看", "根据目标和成绩推荐谱面"),
    @SerialName("next") NEXT("接下来…", "查看待打谱面和目标"),
    @SerialName("stars") STARS("DX 星级", "查看接近四星或五星的谱面"),
    @SerialName("shortcuts") SHORTCUTS("快捷工具", "把 3 个或 6 个常用工具放在一起");

    val canShareRow: Boolean get() = this == HISTORY || this == CHANGES || this == PLATE || this == LEVEL

    /** In automatic order these leave the page until there is something to show. */
    val showsOnlyWhenActive: Boolean get() = this == NEXT || this == PLATE || this == LEVEL || this == NEAR

    fun isAvailable(signedIn: Boolean) = signedIn || this == PRACTICE || this == NEXT || this == SHORTCUTS

    // Keep the editor icon and the empty tile route on the same tool.
    val shortcut: RatingShortcut? get() = RatingShortcut.entries.firstOrNull { it.widget == this }

    val section: RatingWidgetSection get() = when (this) {
        SHOWCASE -> RatingWidgetSection.SCORE
        HISTORY, CHANGES, PLAYS -> RatingWidgetSection.RECAP
        PLATE, LEVEL, NEAR, STARS -> RatingWidgetSection.GOALS
        PRACTICE, NEXT -> RatingWidgetSection.PRACTICE
        SHORTCUTS -> RatingWidgetSection.TOOLS
    }
}

@Serializable
enum class RatingShortcut(val title: String, val widget: RatingWidgetKind? = null) {
    @SerialName("best") BEST("B50 榜单", RatingWidgetKind.SHOWCASE),
    @SerialName("export") EXPORT("生成 B50"),
    @SerialName("calculator") CALCULATOR("Rating 计算器"),
    @SerialName("course") COURSE("段位认定"),
    @SerialName("plan") PLAN(RatingWidgetKind.NEXT),
    @SerialName("practice") PRACTICE(RatingWidgetKind.PRACTICE),
    @SerialName("plate") PLATE(RatingWidgetKind.PLATE),
    @SerialName("level") LEVEL(RatingWidgetKind.LEVEL),
    @SerialName("archive") ARCHIVE("玩家详情"),
    @SerialName("profile") PROFILE("档案管理"),
    @SerialName("history") HISTORY(RatingWidgetKind.HISTORY),
    @SerialName("changes") CHANGES(RatingWidgetKind.CHANGES),
    @SerialName("plays") PLAYS(RatingWidgetKind.PLAYS),
    @SerialName("near") NEAR(RatingWidgetKind.NEAR),
    @SerialName("stars") STARS(RatingWidgetKind.STARS);

    constructor(widget: RatingWidgetKind) : this(widget.title, widget)

    fun isAvailable(signedIn: Boolean) = signedIn || this in guestTools

    companion object {
        val guestTools = listOf(PRACTICE, CALCULATOR, COURSE, PLATE, LEVEL, PROFILE, PLAN)
    }
}

/** A temporary filter over the player's layout. Changing access never edits saved preferences. */
data class RatingToolAccess(val signedIn: Boolean, val dxEnabled: Boolean) {
    fun allows(kind: RatingWidgetKind) = kind.isAvailable(signedIn) && (dxEnabled || kind != RatingWidgetKind.STARS)

    fun allows(tool: RatingShortcut) = tool.isAvailable(signedIn) && (dxEnabled || tool != RatingShortcut.STARS)

    // The gallery is curated separately from editable shortcuts.
    val groups: List<Pair<String, List<RatingShortcut>>> get() = if (signedIn) listOf(
        "练习与推分" to listOf(RatingShortcut.PRACTICE, RatingShortcut.PLAN, RatingShortcut.NEAR),
        "进度与挑战" to listOf(RatingShortcut.PLATE, RatingShortcut.LEVEL, RatingShortcut.COURSE),
        "查分与工具" to listOf(RatingShortcut.EXPORT, RatingShortcut.CALCULATOR,
            if (dxEnabled) RatingShortcut.STARS else RatingShortcut.ARCHIVE)
    ) else listOf(
        "找谱与计算" to listOf(RatingShortcut.PRACTICE, RatingShortcut.PLAN, RatingShortcut.CALCULATOR),
        "进度与挑战" to listOf(RatingShortcut.PLATE, RatingShortcut.LEVEL, RatingShortcut.COURSE)
    )

    val shortcutGroups: List<Pair<String, List<RatingShortcut>>> get() = listOf(
        "查分与记录" to listOf(RatingShortcut.BEST, RatingShortcut.HISTORY, RatingShortcut.CHANGES,
            RatingShortcut.PLAYS, RatingShortcut.ARCHIVE),
        "练习与挑战" to listOf(RatingShortcut.PRACTICE, RatingShortcut.PLAN, RatingShortcut.NEAR,
            RatingShortcut.STARS, RatingShortcut.COURSE),
        "进度与工具" to listOf(RatingShortcut.PLATE, RatingShortcut.LEVEL, RatingShortcut.CALCULATOR,
            RatingShortcut.EXPORT, RatingShortcut.PROFILE)
    ).mapNotNull { (title, tools) ->
        val available = tools.filter { allows(it) }
        if (available.isEmpty()) null else title to available
    }

    fun shortcuts(layout: RatingWidgetLayout): List<RatingShortcut> = layout.shortcuts(this)

    /** The picker may swap with a collapsed slot, but a temporary replacement owns no slot. */
    fun shortcutSwapIndex(tool: RatingShortcut, index: Int, layout: RatingWidgetLayout): Int? =
        layout.shortcutEdit(tool, index, this)?.swapIndex
}

data class RatingWidgetMember(val id: String, val title: String)
typealias RatingWidgetGroups = Map<RatingWidgetKind, List<RatingWidgetMember>>

/** A missing second member records a deliberate full row. Pairs apply only while adjacent. */
@Serializable
data class RatingWidgetRow(val first: RatingWidgetKind, val second: RatingWidgetKind? = null) {
    operator fun contains(kind: RatingWidgetKind) = kind == first || kind == second

    internal fun overlaps(other: RatingWidgetRow) = other.first in this || (other.second != null && other.second in this)

    internal fun isAllowedBy(access: RatingToolAccess) = access.allows(first) && (second == null || access.allows(second))
}

/**
 * A saved layout may name a card or tool this build no longer has. Skip it instead of rejecting
 * the player's plans and goals along with it.
 */
private open class SavedValuesSerializer<T : Any>(
    serializer: KSerializer<T>, private val keep: (JsonElement) -> JsonElement?
) : JsonTransformingSerializer<T>(serializer) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonArray) JsonArray(element.mapNotNull(keep)) else element
}

private val JsonElement.savedName: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

// Saved names are the lowercase case names.
private fun savedKind(element: JsonElement): JsonElement? =
    element.takeIf { value -> RatingWidgetKind.entries.any { it.name.lowercase() == value.savedName } }

// "showcase" was a second route to Best 50. Keep its position.
private fun savedShortcut(element: JsonElement): JsonElement? =
    if (element.savedName == "showcase") JsonPrimitive("best")
    else element.takeIf { value -> RatingShortcut.entries.any { it.name.lowercase() == value.savedName } }

private fun savedRow(element: JsonElement): JsonElement? = element.takeIf {
    val row = element as? JsonObject ?: return@takeIf false
    val second = row["second"]
    row["first"]?.let(::savedKind) != null && (second == null || second is JsonNull || savedKind(second) != null)
}

private object SavedKindSet :
    SavedValuesSerializer<Set<RatingWidgetKind>>(SetSerializer(RatingWidgetKind.serializer()), ::savedKind)
private object SavedKindList :
    SavedValuesSerializer<List<RatingWidgetKind>>(ListSerializer(RatingWidgetKind.serializer()), ::savedKind)
private object SavedShortcuts :
    SavedValuesSerializer<List<RatingShortcut>>(ListSerializer(RatingShortcut.serializer()), ::savedShortcut)
private object SavedRows :
    SavedValuesSerializer<Set<RatingWidgetRow>>(SetSerializer(RatingWidgetRow.serializer()), ::savedRow)

/** Keep user preferences independent of current scores and projected activities. */
@Serializable
data class RatingWidgetLayout(
    @Serializable(with = SavedKindSet::class) private val hidden: Set<RatingWidgetKind> = emptySet(),
    @Serializable(with = SavedKindList::class) private val order: List<RatingWidgetKind> = emptyList(),
    @Serializable(with = SavedShortcuts::class) private val slots: List<RatingShortcut> = emptyList(),
    private val hiddenMembers: Set<String> = emptySet(),
    private val showsDX: Boolean = false,
    private val showsEmptyQueue: Boolean = false,
    private val showsPlays: Boolean = false,
    /** Goal and distance cards the player added, so they stay while empty. */
    @Serializable(with = SavedKindSet::class) private val showsEmpty: Set<RatingWidgetKind> = emptySet(),
    private val collapsedShortcuts: Boolean = false,
    @Serializable(with = SavedRows::class) private val placedRows: Set<RatingWidgetRow> = emptySet()
) {
    private val effectiveHidden: Set<RatingWidgetKind> get() = buildSet {
        addAll(hidden)
        if (showsDX) remove(RatingWidgetKind.STARS) else add(RatingWidgetKind.STARS)
        if (showsPlays) remove(RatingWidgetKind.PLAYS) else add(RatingWidgetKind.PLAYS)
    }

    fun isHidden(kind: RatingWidgetKind): Boolean = kind in effectiveHidden

    // Compare what the page shows, so writing out a default never makes the editor appear dirty.
    override fun equals(other: Any?): Boolean = this === other || (other is RatingWidgetLayout &&
        effectiveHidden == other.effectiveHidden && order == other.order &&
        showsEmptyQueue == other.showsEmptyQueue && placedRows == other.placedRows &&
        showsEmpty == other.showsEmpty && collapsedShortcuts == other.collapsedShortcuts &&
        normalizedSlots(signedIn = true) == other.normalizedSlots(signedIn = true) &&
        normalizedSlots(signedIn = false) == other.normalizedSlots(signedIn = false) &&
        hiddenMembers == other.hiddenMembers)

    override fun hashCode(): Int = java.util.Objects.hash(
        effectiveHidden, order, showsEmptyQueue, placedRows, showsEmpty, collapsedShortcuts,
        normalizedSlots(signedIn = true), normalizedSlots(signedIn = false), hiddenMembers
    )

    fun shows(id: String) = id !in hiddenMembers

    fun togglingMember(id: String) =
        copy(hiddenMembers = if (shows(id)) hiddenMembers + id else hiddenMembers - id)

    fun counts(groups: RatingWidgetGroups) = groups.mapValues { (_, members) -> members.count { shows(it.id) } }

    fun visible(active: Set<RatingWidgetKind>, signedIn: Boolean, groups: RatingWidgetGroups = emptyMap()): List<RatingWidgetKind> {
        val excluded = effectiveHidden
        return ordered(active, signedIn, groups).filter { kind ->
            val members = groups[kind].orEmpty()
            kind !in excluded && (members.isEmpty() || members.any { shows(it.id) })
        }
    }

    /** Include hidden slots when establishing a manual order for the first time. */
    internal fun ordered(active: Set<RatingWidgetKind>, signedIn: Boolean, groups: RatingWidgetGroups): List<RatingWidgetKind> {
        // A dormant card takes no slot, so sorting other rows never pins it to the page.
        val automatic = automaticRows.filter { kind ->
            if (!kind.showsOnlyWhenActive || isKept(kind)) return@filter true
            val members = groups[kind].orEmpty()
            kind in active && (members.isEmpty() || members.any { shows(it.id) })
        }
        return (order + automatic).distinct().filter { it.isAvailable(signedIn) }
    }

    private fun isKept(kind: RatingWidgetKind) =
        if (kind == RatingWidgetKind.NEXT) showsEmptyQueue else kind in showsEmpty

    fun occupiesRow(kind: RatingWidgetKind) = RatingWidgetRow(kind) in placedRows

    fun pairs(first: RatingWidgetKind, second: RatingWidgetKind) = RatingWidgetRow(first, second) in placedRows

    internal fun placing(
        row: RatingWidgetRow, preserving: List<RatingWidgetRow>, access: RatingToolAccess
    ): RatingWidgetLayout {
        val choices = placedRows.toMutableSet()
        // Preserve neighbours, but don't save a temporary pairing over one hidden by the DX switch.
        val dormant = choices.filterNot { it.isAllowedBy(access) }
        val retained = preserving.filter { pair -> pair.isAllowedBy(access) && dormant.none { it.overlaps(pair) } }
        for (choice in retained + row) {
            choices.removeAll { it.overlaps(choice) }
            choices.add(choice)
        }
        return copy(placedRows = choices)
    }

    val hasCustomOrder: Boolean get() = order.isNotEmpty() || placedRows.isNotEmpty()

    fun automaticOrder() = copy(order = emptyList(), placedRows = emptySet())

    fun adding(kind: RatingWidgetKind, members: List<RatingWidgetMember> = emptyList()): RatingWidgetLayout {
        if (kind == RatingWidgetKind.NEXT) return copy(showsEmptyQueue = true, hidden = hidden - kind)
        if (kind == RatingWidgetKind.STARS) return copy(showsDX = true, hidden = hidden - kind)
        if (kind == RatingWidgetKind.PLAYS) return copy(showsPlays = true, hidden = hidden - kind)
        val restore = members.isNotEmpty() && members.none { shows(it.id) }
        return copy(hidden = hidden - kind,
            showsEmpty = if (kind.showsOnlyWhenActive) showsEmpty + kind else showsEmpty,
            hiddenMembers = if (restore) hiddenMembers - members.map { it.id }.toSet() else hiddenMembers)
    }

    fun hiding(kind: RatingWidgetKind) = when (kind) {
        RatingWidgetKind.NEXT -> copy(showsEmptyQueue = false, hidden = hidden + kind)
        // Opt-in cards return to their default without leaving a hidden entry behind.
        RatingWidgetKind.STARS -> copy(showsDX = false, hidden = hidden - kind)
        RatingWidgetKind.PLAYS -> copy(showsPlays = false, hidden = hidden - kind)
        else -> copy(hidden = hidden + kind, showsEmpty = showsEmpty - kind)
    }

    /** Hidden rows keep their positions while the player edits the visible rows. */
    fun arranging(kinds: List<RatingWidgetKind>): RatingWidgetLayout {
        val pending = kinds.iterator()
        val reordered = order.map { if (it in kinds && pending.hasNext()) pending.next() else it }
        return copy(order = reordered + pending.asSequence().toList())
    }

    // Switching to three slots retains the second row for a later switch back.
    private fun normalizedSlots(signedIn: Boolean): List<RatingShortcut> {
        val saved = slots.take(6)
        val defaults = if (signedIn) defaultSlots else RatingShortcut.guestTools
        val fallback = defaults.filterNot { it in saved }.iterator()
        val used = mutableSetOf<RatingShortcut>()
        return List(6) { index ->
            saved.getOrNull(index)?.takeIf { it.isAvailable(signedIn) && used.add(it) } ?: fallback.next()
        }
    }

    internal fun shortcuts(access: RatingToolAccess): List<RatingShortcut> =
        displayedSlots(normalizedSlots(access.signedIn), access)

    private fun displayedSlots(saved: List<RatingShortcut>, access: RatingToolAccess): List<RatingShortcut> {
        val visible = saved.take(if (collapsedShortcuts) 3 else 6)
        if (visible.all { access.allows(it) }) return visible
        // Reserve both rows before filling a disabled slot, even while the second row is collapsed.
        val fallback = (listOf(RatingShortcut.ARCHIVE) + defaultSlots)
            .filter { access.allows(it) && it !in saved }.iterator()
        return visible.map { if (access.allows(it)) it else fallback.next() }
    }

    fun resizeShortcuts(count: Int): RatingWidgetLayout =
        if (count == 3 || count == 6) copy(collapsedShortcuts = count == 3) else this

    fun setShortcut(shortcut: RatingShortcut, index: Int, access: RatingToolAccess): RatingWidgetLayout =
        shortcutEdit(shortcut, index, access)?.let { copy(slots = it.slots) } ?: this

    internal class ShortcutEdit(val slots: List<RatingShortcut>, val swapIndex: Int?)

    internal fun shortcutEdit(shortcut: RatingShortcut, index: Int, access: RatingToolAccess): ShortcutEdit? {
        val updated = normalizedSlots(access.signedIn).toMutableList()
        val displayed = displayedSlots(updated, access)
        if (!access.allows(shortcut) || index !in displayed.indices || displayed[index] == shortcut) return null
        // Only a deliberate edit of the temporary slot may replace its saved binding.
        updated[index] = displayed[index]
        val previous = updated.indexOf(shortcut).takeIf { it >= 0 }
        if (previous != null) updated[previous] = updated[index]
        updated[index] = shortcut
        return ShortcutEdit(updated, previous)
    }

    companion object {
        private val defaultSlots = listOf(RatingShortcut.PLATE, RatingShortcut.LEVEL, RatingShortcut.COURSE,
            RatingShortcut.PLAYS, RatingShortcut.CALCULATOR, RatingShortcut.PROFILE)
        private val automaticRows = listOf(
            RatingWidgetKind.HISTORY, RatingWidgetKind.CHANGES, RatingWidgetKind.NEXT, RatingWidgetKind.SHOWCASE,
            RatingWidgetKind.PLATE, RatingWidgetKind.LEVEL, RatingWidgetKind.NEAR, RatingWidgetKind.PRACTICE,
            RatingWidgetKind.PLAYS, RatingWidgetKind.STARS, RatingWidgetKind.SHORTCUTS
        )

        val standard = RatingWidgetLayout()
    }
}

/** The editor moves one widget at a time, independent of how adjacent widgets share a row. */
data class RatingLayoutContext(
    val active: Set<RatingWidgetKind>,
    val access: RatingToolAccess,
    val groups: RatingWidgetGroups = emptyMap()
) {
    val signedIn: Boolean get() = access.signedIn

    fun visible(layout: RatingWidgetLayout) = layout.visible(active, signedIn, groups).filter { access.allows(it) }

    fun moved(layout: RatingWidgetLayout, kind: RatingWidgetKind, to: Int): RatingWidgetLayout {
        val rows = visible(layout).toMutableList()
        val from = rows.indexOf(kind)
        if (from < 0) return layout
        val target = to.coerceIn(rows.indices)
        if (target == from) return layout
        rows.add(target, rows.removeAt(from))

        return layout.arranging(layout.ordered(active, signedIn, groups)).arranging(rows)
    }

    internal fun placing(
        layout: RatingWidgetLayout, kind: RatingWidgetKind, index: Int,
        row: RatingWidgetRow, preserving: List<RatingWidgetRow>
    ): RatingWidgetLayout {
        if (!access.allows(kind) || !row.isAllowedBy(access)) return layout
        var result = moved(layout, kind, index)
        // A gap beside the original card can change just its width.
        if (!result.hasCustomOrder) result = result.arranging(layout.ordered(active, signedIn, groups))
        return result.placing(row, preserving, access)
    }

    fun hiding(layout: RatingWidgetLayout, kind: RatingWidgetKind) =
        if (kind in visible(layout)) layout.hiding(kind) else layout

    fun adding(layout: RatingWidgetLayout, kind: RatingWidgetKind) =
        if (access.allows(kind) && kind !in visible(layout)) layout.adding(kind, groups[kind].orEmpty()) else layout
}
