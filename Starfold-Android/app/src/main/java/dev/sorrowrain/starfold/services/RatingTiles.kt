package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.RatingWidgetGroups
import dev.sorrowrain.starfold.models.RatingWidgetMember
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetSection
import dev.sorrowrain.starfold.models.RatingShowcase
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.PracticeQuery

internal sealed interface RatingWidgetAction {
    data class Tool(val tool: RatingShortcut) : RatingWidgetAction
    data class Distance(val target: RatingDistances.Target) : RatingWidgetAction
    data class Song(val chart: ChartRef) : RatingWidgetAction
    data class Best(val bucket: Int) : RatingWidgetAction
    data class Practice(val query: PracticeQuery?) : RatingWidgetAction
    data class Goal(val id: String) : RatingWidgetAction
}

internal fun DataStore.ratingQuery(input: RatingInput) =
    RatingDeckQuery(ratingScope, ratingRevision, ratingBoard, input, catalogRevision)

internal fun RatingBoard.activeWidgets(hasNear: Boolean = false) = buildSet {
    if (!waiting.isEmpty) add(RatingWidgetKind.NEXT)
    checklists.forEach { add(if (it.isPlate) RatingWidgetKind.PLATE else RatingWidgetKind.LEVEL) }
    if (hasNear) add(RatingWidgetKind.NEAR)
}

/** Keep the list independent of progress so even unavailable saved goals can be managed. */
internal fun RatingBoard.widgetGroups(input: RatingInput): RatingWidgetGroups {
    val groups = mutableMapOf<RatingWidgetKind, MutableList<RatingWidgetMember>>()
    for (goal in checklists) {
        val plate = goal.resolve(input.scopes, input.region)
        val name = goal.shortTitle(plate)
        val kind = if (goal.isPlate) RatingWidgetKind.PLATE else RatingWidgetKind.LEVEL
        groups.getOrPut(kind) { mutableListOf() }.add(RatingWidgetMember(goal.id, name))
    }
    return groups
}

internal class RatingCheckTile(goal: ChecklistGoal, progress: ChecklistProgress, input: RatingInput) {
    /** A catalog refresh may correct the remaining count without a new score submission. */
    data class Completion(val complete: Boolean, val comparison: Int?, val hasNewResults: Boolean) {
        fun justCompletedAfter(previous: Completion): Boolean =
            !previous.complete && complete && hasNewResults && comparison != null && comparison != previous.comparison
    }

    val completion = Completion(progress.isComplete, input.comparisonRevision, progress.newlyCompleted > 0)
    private val plate = goal.resolve(input.scopes, input.region)
    val asset = plate?.versionAsset
    val headline = if (goal.isPlate) goal.shortTitle(plate) else "LV ${goal.key}"
    val completed = progress.completed
    val total = progress.total
    val subtitle: String?

    init {
        val suffix = " · " + goal.mode.title
        val qualifier = if (headline.endsWith(suffix)) "" else "  ${goal.mode.title}"
        subtitle = if (goal.isPlate) progress.rangeLabel + qualifier else goal.mode.title
    }
}

internal val RatingCard.Kind.widget: RatingWidgetKind get() = when (this) {
    RatingCard.Kind.PLATE -> RatingWidgetKind.PLATE
    RatingCard.Kind.LEVEL -> RatingWidgetKind.LEVEL
}

internal class RatingTile(val kind: RatingWidgetKind, val cards: List<RatingCard>) {
    val id = kind.name
    val pagesGoals get() = kind.section == RatingWidgetSection.GOALS && cards.size > 1

    class GoalHeader(val titles: List<String>, val includesMode: Boolean) {
        /** A full-width card can show two titles side by side when both fit. */
        fun allowsTabs(wide: Boolean) = wide && titles.size == 2

        /** Keep each badge intact when a compound name needs a second line. */
        fun wrappedTitle(index: Int) = titles[index].replace(" / ", "\n")
    }

    /** Qualify all titles together so every page keeps the same line count during a swipe. */
    val goalHeader: GoalHeader get() {
        val names = cards.map { it.check?.headline ?: it.title }
        if (kind != RatingWidgetKind.LEVEL || names.toSet().size == names.size) {
            return GoalHeader(names, includesMode = false)
        }
        val titles = names.mapIndexed { index, name ->
            cards[index].check?.subtitle?.let { "$name $it" } ?: name
        }
        return GoalHeader(titles, includesMode = true)
    }
}

internal data class RatingTileRow(
    val first: RatingTile, val second: RatingTile? = null
) {
    val id = first.id + "#" + second?.id.orEmpty()

    companion object {
        /** Pack adjacent widgets without changing their order or splitting a group of goals. */
        fun make(kinds: List<RatingWidgetKind>, cards: List<RatingCard>, singleColumn: Boolean,
                 layout: RatingWidgetLayout = RatingWidgetLayout.standard): List<RatingTileRow> {
            val groups = cards.filter { layout.shows(it.id) }.groupBy { it.kind.widget }
            fun compact(tile: RatingTile) = tile.kind.canShareRow && !layout.occupiesRow(tile.kind)

            val rows = mutableListOf<RatingTileRow>()
            val tiles = kinds.distinct().map { RatingTile(it, groups[it].orEmpty()) }
            for ((index, tile) in tiles.withIndex()) {
                val last = rows.lastOrNull()
                // Automatic order keeps trends with changes and plates with levels. A sorted page may mix them.
                if (!singleColumn && last != null && last.second == null && compact(last.first) && compact(tile) &&
                    (layout.hasCustomOrder || last.first.kind.section == tile.kind.section)
                ) {
                    // An adjacent manual pair takes precedence over the previous single.
                    val next = tiles.getOrNull(index + 1)
                    if (next == null || !compact(next) || !layout.pairs(tile.kind, next.kind)) {
                        rows[rows.lastIndex] = last.copy(second = tile)
                        continue
                    }
                }
                rows += RatingTileRow(tile)
            }
            return rows
        }
    }
}

internal data class RatingTileRequest(
    val base: RatingDeckQuery, val practice: Boolean, val near: Boolean, val dx: Boolean,
    val showcase: Boolean
) {
    // The distance card appears only once a chart qualifies, so it is prepared before it is visible.
    constructor(base: RatingDeckQuery, kinds: List<RatingWidgetKind>, includesNear: Boolean = false) : this(
        base, RatingWidgetKind.PRACTICE in kinds, includesNear || RatingWidgetKind.NEAR in kinds,
        RatingWidgetKind.STARS in kinds,
        RatingWidgetKind.SHOWCASE in kinds
    )

    /** Retain prepared sections only while the underlying player, catalog, scores and goals match. */
    fun reusing(previous: RatingTileRequest?): RatingTileRequest {
        if (previous == null || !previous.base.matchesSnapshot(base)) return this
        // Never retain the opt-in DX preview after the player disables it.
        return copy(practice = practice || previous.practice, near = near || previous.near,
            showcase = showcase || previous.showcase)
    }
}

internal class RatingTileData(
    val request: RatingTileRequest,
    val deck: RatingDeck,
    val practiceQuery: PracticeQuery?,
    val near: RatingCard.Preview?,
    val dx: RatingCard.Preview?,
    val lineup: RatingLineup,
    val showcase: RatingShowcase?
) {
    companion object {
        fun project(request: RatingTileRequest, input: RatingInput, draft: PracticeQuery? = null,
                    reusing: RatingTileData? = null): RatingTileData {
            val previous = reusing?.takeIf { it.request.base.matchesSnapshot(request.base) }
            val practiceQuery = draft ?: request.base.practice
            val deck: RatingDeck
            val lineup: RatingLineup
            when {
                previous != null && !request.practice -> {
                    deck = RatingDeck(request.base, previous.deck.cards, null)
                    lineup = RatingLineup.empty
                }
                previous != null && previous.request.practice -> {
                    if (previous.practiceQuery == practiceQuery) {
                        deck = if (previous.deck.query == request.base) previous.deck
                        else RatingDeck(request.base, previous.deck.cards, previous.deck.practice)
                        lineup = previous.lineup
                    } else {
                        // Shuffling practice changes only the batch cursor; reuse checklist cards and goal slots.
                        val page = if (input.catalogReady) PracticePicker.page(practiceQuery, input) else null
                        deck = RatingDeck(request.base, previous.deck.cards, page)
                        lineup = previous.lineup.filling(page, input.queued)
                    }
                }
                else -> {
                    deck = RatingDeck.project(request.base, input, includePractice = request.practice, draft = draft)
                    lineup = if (request.practice) RatingLineup.make(deck, input) else RatingLineup.empty
                }
            }
            fun preview(enabled: Boolean, dx: Boolean): RatingCard.Preview? {
                if (!enabled) return null
                if (previous != null && (if (dx) previous.request.dx else previous.request.near)) {
                    return if (dx) previous.dx else previous.near
                }
                return RatingDistances.closest(input, dx)
            }
            return RatingTileData(
                request, deck, practiceQuery, preview(request.near, false), preview(request.dx, true), lineup,
                if (request.showcase) previous?.showcase ?: RatingShowcase(input) else null
            )
        }
    }
}
