package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChartStyle
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.PracticePreview
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the cursor travels between batches. All estimates use the current local snapshot. */
internal object AutomaticPractice {
    data class Sample(
        val id: Int, val index: Int, val level: String, val tenths: Int, val achievement: Int,
        val style: ChartStyle?, val inBest: Boolean
    )

    private data class RangeEstimate(
        val index: Int, val level: String, val center: Int, val upper: Int, val allowTrial: Boolean, val personal: Boolean
    )

    private data class Candidate(val row: PracticeChart, val rank: Int, val explorationRank: Int)
    private val SongData.nameKey get() = title to basicInfo.artist

    fun page(
        query: PracticeQuery, input: RatingInput, available: List<SongData>
    ): PracticePage {
        val samples = observations(available, input)
        val focus = estimate(samples, available)
        val current = PracticeQuery(focus.level, focus.index, batch = query.batch,
            automaticOptions = PracticeQuery.AutomaticOptions())
        val pool = candidates(focus, samples, available, input, input.queued)
        // Removing bookmarks after placing the cursor keeps the neighbours of a later hand stable.
        val start = if (pool.isEmpty()) 0 else current.batch.coerceAtLeast(0) % pool.size
        val ordered = mutableListOf<PracticeChart>()
        var stride = 0
        var nextList: PracticeQuery? = null
        for (step in pool.indices) {
            val offset = (start + step) % pool.size
            val row = pool[offset] ?: continue
            // A card advances three songs. A full list starts at the first unseen candidate.
            if (ordered.size == PracticeGroup.LIMIT) {
                nextList = current.nextBatch(stride = step)
                break
            }
            if (ordered.size < 3) stride = step + 1
            ordered += row.copy(labels = emptyList(), redLevel = null, trialCue = null)
        }
        // Keep a measured MASTER trial last. Gains take precedence within the usual colour.
        val rows = ordered.take(3).sortedWith(
            compareBy<PracticeChart> { it.index != focus.index }
                .thenBy { it.gainTier == null }
                .thenBy { (it.ds * 10).roundToInt() >= focus.center + 2 }
        )
        val hint = when {
            !input.catalogReady -> "等待曲库加载"
            rows.isNotEmpty() -> ""
            pool.isNotEmpty() -> "匹配曲目已加入待打"
            else -> "当前范围暂无匹配谱面"
        }
        val preview = PracticePreview(hint, if (focus.personal) rows.firstOrNull()?.ref else null)
        return PracticePage(
            current, rows, canRefresh = ordered.size > 3,
            nextBatch = current.nextBatch(stride = stride), preview = preview,
            groups = PracticeGroup.partition(rows + ordered.drop(rows.size)), nextList = nextList
        )
    }

    private fun observations(available: List<SongData>, input: RatingInput): List<Sample> {
        if (!input.hasScores) return emptyList()
        val best = (input.best50.b35 + input.best50.b15).filter {
            !it.isUtage && it.achievements <= 101.0 && CheckDisplayMode.CLEAR.isCompleted(it)
        }.distinctBy { ScoreRecommender.chartPlanKey(it.songId, it.levelIndex) }
            .associateBy { ScoreRecommender.chartPlanKey(it.songId, it.levelIndex) }
        val samples = mutableListOf<Sample>()
        for (song in available) {
            for (index in song.charts.indices) {
                if (index > 4) continue
                val key = ScoreRecommender.chartPlanKey(song.numericId, index)
                val score = input.recordsByKey[key] ?: best[key] ?: continue
                if (score.type != song.type || score.achievements > 101.0 || !CheckDisplayMode.CLEAR.isCompleted(score) ||
                    !song.isStandardChart(index) || song.ds[index] > 15.9 ||
                    ScoreRecommender.hasScoreConflict(song, index, input.recordsByKey, input.best50)
                ) continue
                val style = if (index >= 2) input.tags.lookup(song, index, expectedType = score.type)?.style else null
                samples += Sample(
                    song.numericId, index, song.level[index], (song.ds[index] * 10).roundToInt(),
                    (score.achievements * 10_000).roundToInt(), style, best[key]?.type == song.type
                )
            }
        }
        return samples
    }

    private fun estimate(samples: List<Sample>, available: List<SongData>): RangeEstimate {
        val groups = samples.groupBy { it.index }
        val best = samples.filter { it.inBest }
        val majority = (2..3).firstOrNull { colour ->
            best.size >= 15 && best.count { it.index == colour } * 3 >= best.size * 2
        }
        val green = groups[0].orEmpty().size
        val yellow = groups[1].orEmpty().size
        val red = groups[2].orEmpty().size
        val purple = groups[3].orEmpty().size
        val index = when {
            majority != null -> majority
            green > maxOf(yellow, red, purple) -> 0
            yellow > 0 && yellow >= maxOf(red, purple) -> 1
            purple >= 5 && purple > red -> 3
            red > 0 -> 2
            purple > 0 -> 3
            4 in groups -> 4
            else -> {
                // A missing low-level catalog never licenses an EXPERT or MASTER jump.
                val beginner = if (available.any { it.isStandardChart(0) && it.ds[0] <= 5.0 }) 0 else 1
                val preferred = if (beginner == 0) 30 else 60
                val ceiling = if (beginner == 0) 50 else 70
                val nearest = available.filter { it.isStandardChart(beginner) && it.ds[beginner] <= ceiling / 10.0 }
                    .minWithOrNull(compareBy<SongData> { abs((it.ds[beginner] * 10).roundToInt() - preferred) }
                        .thenBy { it.numericId })
                val center = nearest?.let { (it.ds[beginner] * 10).roundToInt() } ?: preferred
                return RangeEstimate(
                    beginner, nearest?.level?.get(beginner) ?: "6", center, minOf(ceiling, center + 10), false, false
                )
            }
        }
        val cleared = groups[index].orEmpty()
        // High EXPERT clears qualify a trial without displacing the rest of the player's range.
        val evidence = if (majority != null) best.filter { it.index == index } else cleared
        // Lower median, with at least three clears at or above the chosen constant when possible.
        val ranked = evidence.sortedWith(compareByDescending<Sample> { it.tenths }.thenByDescending { it.id })
        val anchor = ranked[minOf(ranked.lastIndex, maxOf(2, ranked.size / 2))]
        val nearby = cleared.filter { abs(it.tenths - anchor.tenths) <= 5 }.map { it.achievement }.sorted()
        val typical = if (nearby.size >= 3) nearby[(nearby.size - 1) / 2] else 0
        val step = when {
            typical >= 995_000 -> 5
            typical >= 970_000 -> 3
            typical >= 900_000 -> 1
            else -> 0
        }
        // EXPERT 13 clears can justify a gentle MASTER trial without raising the EXPERT ceiling.
        val ceiling = if (index == 2) 129 else 159
        val center = minOf(anchor.tenths, ceiling)
        val allowTrial = index == 2 && center >= 120 && cleared.count { it.level in PracticeQuery.trialLevels } >= 3
        return RangeEstimate(
            index, if (center < anchor.tenths) "12+" else anchor.level, center, minOf(ceiling, center + step),
            allowTrial, index == 2 && red >= 3 || index >= 3 && cleared.size >= 5
        )
    }

    /** Compare independent charts against other known styles at similar constants in the same colour. */
    fun affinity(style: ChartStyle, index: Int, tenths: Int, samples: List<Sample>): Int {
        val local = samples.filter { it.index == index && it.style != null && abs(it.tenths - tenths) <= 3 }
            .distinctBy { it.id }
        val (own, peers) = local.partition { it.style == style }
        if (own.size < 3 || peers.size < 3) return 0
        fun median(values: List<Int>) = values.sorted()[(values.size - 1) / 2]
        if (abs(median(own.map { it.tenths }) - median(peers.map { it.tenths })) > 1) return 0
        val baseline = median(peers.map { it.achievement })
        if (own.count { it.achievement >= baseline + 3_000 } * 3 >= own.size * 2) return 1
        if (own.count { it.achievement <= baseline - 3_000 } * 3 >= own.size * 2) return -1
        return 0
    }

    private fun candidates(
        focus: RangeEstimate, samples: List<Sample>, available: List<SongData>,
        input: RatingInput, blocked: Set<ChartRef>
    ): List<PracticeChart?> {
        val weights = mutableMapOf<Pair<ChartStyle, Int>, Int>()
        val regular = mutableListOf<Candidate>()
        val trials = mutableListOf<PracticePicker.Trial>()
        val lower = focus.center - if (focus.index <= 1) 10 else 8
        for (song in available) {
            if (focus.allowTrial) {
                val entry = PracticePicker.trial(song, input, includeQueued = true)
                if (entry != null) trials += entry
            }
            if (!song.isStandardChart(focus.index) || song.ds[focus.index] > 15.9) continue
            val tenths = (song.ds[focus.index] * 10).roundToInt()
            if (tenths !in lower..focus.upper) continue
            val row = PracticePicker.chart(song, focus.index, input, includeQueued = true) ?: continue
            val weight = if (row.style != null) {
                weights.getOrPut(row.style to tenths) { affinity(row.style, focus.index, tenths, samples) }
            } else 0
            val delta = tenths - focus.center
            // A style vote is weaker than even one tenth of a constant.
            val rank = abs(delta) * 4 + (if (row.achievement == null) 0 else 1) - weight * 2
            val exploration = abs(delta - 2) * 4 + (if (row.achievement == null) 0 else 2) + abs(weight)
            regular += Candidate(row, rank, exploration)
        }
        return interleave(regular, trials, blocked)
    }

    private fun interleave(
        candidates: List<Candidate>, trials: List<PracticePicker.Trial>, blocked: Set<ChartRef>
    ): List<PracticeChart?> {
        // Prefer a real gain within each eligible pool, never a larger gain or a harder chart.
        fun ranked(rank: (Candidate) -> Int) = candidates.sortedWith(
            compareBy<Candidate> { it.row.gainTier == null }.thenBy(rank).thenByDescending { it.row.song.numericId }
        ).map { it.row }
        val familiar = ranked { it.rank }
        val fresh = ranked { it.explorationRank }
        val exploration = trials.sortedWith(
            compareBy<PracticePicker.Trial> { it.row.gainTier == null }.then(PracticePicker.trialOrder)
        ).map { it.row } + fresh
        // Reserve the song's position independently of the queue. Each ranking selects its best
        // available edition only after removing exact chart matches.
        fun options(rows: List<PracticeChart>): Map<Pair<String, String>, PracticeChart> {
            val result = mutableMapOf<Pair<String, String>, PracticeChart>()
            for (row in rows) if (row.ref !in blocked) result.putIfAbsent(row.song.nameKey, row)
            return result
        }
        val regular = options(familiar)
        val alternate = options(exploration)
        val used = mutableSetOf<Pair<String, String>>()
        val ordinary = familiar.iterator()
        val other = exploration.iterator()
        val slots = mutableListOf<PracticeChart?>()
        fun take(rows: Iterator<PracticeChart>, exploring: Boolean = false): Boolean {
            while (rows.hasNext()) {
                val name = rows.next().song.nameKey
                if (!used.add(name)) continue
                slots.add(if (exploring) alternate[name] else regular[name] ?: alternate[name])
                return true
            }
            return false
        }
        while (take(ordinary) && take(ordinary)) take(other, exploring = true)
        if (trials.isNotEmpty()) spaceTrials(slots, regular)
        return slots
    }

    /** Preserve two EXPERT songs between trials around the entire ring. Fall back to the same
     * song's eligible EXPERT version when a queued chart makes a trial no longer fit. */
    private fun spaceTrials(slots: MutableList<PracticeChart?>, fallback: Map<Pair<String, String>, PracticeChart>) {
        var regular = 2
        var firstTrial = -1
        var lastTrial = -1
        for (offset in slots.indices) {
            val row = slots[offset] ?: continue
            if (row.trialCue == null) {
                regular++
            } else if (regular < 2) {
                slots[offset] = fallback[row.song.nameKey]
                if (slots[offset] != null) regular++
            } else {
                regular = 0
                if (firstTrial < 0) firstTrial = offset
                lastTrial = offset
            }
        }
        if (lastTrial >= 0 && regular + (0 until firstTrial).count { slots[it] != null } < 2) {
            slots[lastTrial] = fallback[checkNotNull(slots[lastTrial]).song.nameKey]
        }
    }
}
