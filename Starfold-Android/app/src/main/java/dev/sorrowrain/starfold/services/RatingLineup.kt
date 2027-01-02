package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData

/** Build the ordered set once with the deck. Moving the cursor never reprojects a goal. */
internal class RatingLineup private constructor(
    private val slots: List<List<PracticeChart>>, private val extras: List<PracticeChart>, queued: Set<ChartRef>
) {
    data class Hand(val rows: List<PracticeChart>, val next: Int)

    private val hands: List<Hand>
    val canReroll: Boolean

    /** Apply a new queue only when moving to another hand. The visible snapshot stays unchanged. */
    fun skipping(queued: Set<ChartRef>): RatingLineup = RatingLineup(slots, extras, queued)

    /** Reuse verified checklist slots while refreshing only the practice fill and active queue. */
    fun filling(practice: PracticePage?, queued: Set<ChartRef>): RatingLineup {
        if (slots.isEmpty()) return empty
        val used = slots.mapNotNullTo(mutableSetOf()) { it.firstOrNull()?.song?.nameKey }
        val extras = practiceExtras(practice, slots.size, used)
        return RatingLineup(slots, extras, queued)
    }

    init {
        // Keep the original slot numbers. Different difficulties can represent independent goals.
        val live = slots.mapIndexedNotNull { offset, alternatives ->
            alternatives.firstOrNull { it.ref !in queued }?.let { offset to it }
        }
        canReroll = live.size > PAGE_SIZE
        val fill = extras.filterNot { it.ref in queued }.take((PAGE_SIZE - live.size).coerceAtLeast(0))
        var first = 0
        hands = if (live.isEmpty()) emptyList() else slots.indices.map { start ->
            while (first < live.size && live[first].first < start) first++
            val picked = List(minOf(PAGE_SIZE, live.size)) { live[(first + it) % live.size] }
            val next = if (canReroll) (picked.last().first + 1) % slots.size else start
            Hand(picked.map { it.second } + fill, next)
        }
    }

    operator fun get(offset: Int): Hand =
        if (hands.isEmpty()) Hand(emptyList(), 0) else hands[offset.coerceAtLeast(0) % hands.size]

    private data class Source(val id: String, val kind: RatingCard.Kind, val mode: CheckDisplayMode, val priority: Int)

    private class Candidate(val row: PracticeChart, val sources: MutableList<Source>, var rank: Int, val order: Int)

    companion object {
        val empty = RatingLineup(emptyList(), emptyList(), emptySet())
        private const val PAGE_SIZE = 3
        private val SongData.nameKey get() = title to basicInfo.artist
        private val strength = compareByDescending<Candidate> { it.sources.size }.thenBy { it.rank }.thenBy { it.order }

        fun make(deck: RatingDeck, input: RatingInput): RatingLineup {
            if (!input.catalogReady) return empty
            // Cross-goal priority follows the saved checklist order, independent of the card groups.
            val goals = deck.query.checklists.withIndex().distinctBy { it.value.id }.associateBy { it.value.id }
            val exact = mutableMapOf<ChartRef, Candidate>()
            for (card in deck.cards) {
                if (card.complete) continue
                val (priority, goal) = goals[card.id] ?: continue
                if (goal.isPlate != (card.kind == RatingCard.Kind.PLATE)) continue
                val source = Source(goal.id, card.kind, goal.mode, priority)
                for ((rank, ref) in card.picks.withIndex()) {
                    val existing = exact[ref]
                    if (existing != null) {
                        if (existing.sources.any { it.id == source.id }) continue
                        existing.sources += source
                        existing.rank = minOf(existing.rank, rank)
                    } else {
                        val row = verified(ref, input) ?: continue
                        exact[ref] = Candidate(row, mutableListOf(source), rank, exact.size)
                    }
                }
            }
            // Only an identical chart may share credit. Choose one representative per song afterwards.
            val groups = exact.values.sortedWith(strength).groupBy { it.row.song.nameKey }
            val songs = groups.values.map { it.first() }
            if (songs.isEmpty()) return empty
            val slots = interleave(songs).map {
                groups.getValue(it.row.song.nameKey).map { option ->
                    option.row.copy(goalMode = option.sources.minBy { source -> source.priority }.mode)
                }
            }
            // Deck practice rows are already verified on the same input. Deduplicate by song name.
            val extra = practiceExtras(deck.practice, songs.size, groups.keys.toMutableSet())
            return RatingLineup(slots, extra, input.queued)
        }

        private fun practiceExtras(
            practice: PracticePage?, slotsCount: Int, used: MutableSet<Pair<String, String>>
        ): List<PracticeChart> {
            if (slotsCount >= PAGE_SIZE || practice == null) return emptyList()
            val extra = mutableListOf<PracticeChart>()
            for (row in practice.rows) {
                if (!used.add(row.song.nameKey)) continue
                extra += row
                if (slotsCount + extra.size == PAGE_SIZE) break
            }
            return extra
        }

        private fun verified(ref: ChartRef, input: RatingInput): PracticeChart? {
            val song = ref.resolve(input) ?: return null
            return PracticePicker.chart(song, ref.index, input, includeQueued = true, includeGain = false)
        }

        /** Compare only the queue heads, preferring a source kind not yet covered in this hand. */
        private fun interleave(sorted: List<Candidate>): List<Candidate> {
            val queues = sorted.groupBy { it.sources.first().kind }.values.map { ArrayDeque(it) }
            val used = mutableSetOf<RatingCard.Kind>()
            val result = mutableListOf<Candidate>()
            while (result.size < sorted.size) {
                if (result.size % PAGE_SIZE == 0) used.clear()
                val heads = queues.mapNotNull { it.firstOrNull() }
                val fresh = heads.filter { item -> item.sources.any { it.kind !in used } }
                val best = fresh.ifEmpty { heads }.minWithOrNull(strength) ?: break
                queues.first { it.firstOrNull() === best }.removeFirst()
                used += best.sources.map { it.kind }
                result += best
            }
            return result
        }
    }
}
