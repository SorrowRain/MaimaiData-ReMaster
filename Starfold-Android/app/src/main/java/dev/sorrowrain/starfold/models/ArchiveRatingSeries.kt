package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.ArchiveBatch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The plot shows recent settlements. A parent selection may also be older or still pending. */
internal class ArchiveRatingSeries(batches: List<ArchiveBatch>) {
    data class Sample(val seq: Long, val observedAtMs: Long, val x: Float, val y: Float) {
        val day: String get() = ArchiveDisplay.time(observedAtMs).drop(5).take(5)
    }

    data class Delta(val total: Int, val b35: Int, val b15: Int) {
        companion object {
            fun label(value: Int): String = when {
                value == 0 -> "持平"
                value > 0 -> "+$value"
                else -> value.toString()
            }
        }
    }

    data class Selection(val index: Int, val batch: ArchiveBatch, val delta: Delta?, val note: String?) {
        val timestamp: String
            get() = ArchiveDisplay.time(batch.observedAtMs) + " · " + ArchiveDisplay.mode(batch.mode)

        // ArchiveDisplay.time uses yyyy-MM-dd HH:mm. Keep the year in the spoken value.
        val shortTimestamp: String get() = timestamp.drop(5)

        val value: String
            get() {
                fun metric(name: String, value: Int, change: Int?): String {
                    val result = "$name $value"
                    return when {
                        change == null -> result
                        change == 0 -> "$result，与上次持平"
                        change > 0 -> "$result，较上次增加 $change"
                        else -> "$result，较上次减少 ${abs(change)}"
                    }
                }
                val rating = batch.rating?.let {
                    listOf(
                        metric("总分", it.cnRating, delta?.total), metric("B35", it.b35Rating, delta?.b35),
                        metric("B15", it.b15Rating, delta?.b15)
                    ).joinToString("，")
                }
                return listOfNotNull(timestamp, rating ?: "Rating 待计算", note).joinToString("，")
            }
    }

    val batches: List<ArchiveBatch>
    val samples: List<Sample>
    /** Every history row looks itself up, including while the plot is scrubbed. */
    private val positions: Map<Long, Int>
    /** Sequences whose displayed predecessor had no missing, pending or invalid settlement in between. */
    private val contiguous: Set<Long>

    init {
        val settled = mutableListOf<ArchiveBatch>()
        val linked = mutableSetOf<Long>()
        var lastValidSeq: Long? = null
        for (batch in batches) {
            val rating = batch.rating
            if (rating == null || rating.cnRating < 0 || rating.b35Rating < 0 || rating.b15Rating < 0) {
                lastValidSeq = null
                continue
            }
            val adjacent = lastValidSeq == batch.seq - 1
            val prev = settled.lastOrNull()
            val last = prev?.rating
            // Skip consecutive saves where every score and rating component stayed identical.
            if (prev != null && last != null && adjacent && !batch.hasScoreChange && !batch.isLegacy && !prev.isLegacy &&
                rating.cnRating == last.cnRating && rating.b35Rating == last.b35Rating && rating.b15Rating == last.b15Rating &&
                batch.catalog == prev.catalog && batch.rules == prev.rules
            ) {
                lastValidSeq = batch.seq
                continue
            }
            if (adjacent && settled.isNotEmpty()) linked.add(batch.seq)
            settled.add(batch)
            lastValidSeq = batch.seq
        }
        contiguous = linked
        val latest = batches.lastOrNull()
        this.batches = if (latest != null && latest.rating == null) settled + latest else settled
        positions = this.batches.withIndex().associate { it.value.seq to it.index }
        val visible = settled.takeLast(12)
        val ratings = visible.mapNotNull { it.rating?.cnRating }
        val high = ratings.maxOrNull() ?: 0
        val low = ratings.minOrNull() ?: 0
        samples = ratings.mapIndexed { index, rating ->
            Sample(
                seq = visible[index].seq, observedAtMs = visible[index].observedAtMs,
                x = if (ratings.size == 1) 0.5f else index.toFloat() / ratings.lastIndex,
                y = if (high == low) 0.5f else (high - rating).toFloat() / (high - low)
            )
        }
    }

    fun seqAt(fraction: Float): Long? = if (samples.isEmpty()) null else
        samples[(fraction.coerceIn(0f, 1f) * samples.lastIndex).roundToInt()].seq

    fun selection(seq: Long): Selection? {
        if (batches.isEmpty()) return null
        val index = positions[seq] ?: batches.lastIndex
        val batch = batches[index]
        val previous = batches.getOrNull(index - 1)
        fun result(delta: Delta? = null, note: String? = null) = Selection(index, batch, delta, note)
        val rating = batch.rating
        val last = previous?.rating
        if (rating == null) {
            if (previous == null || last == null) return result()
            return result(note = "最近结算 ${ArchiveDisplay.time(previous.observedAtMs)} · ${last.cnRating}")
        }
        // The reader can omit pending or invalid rows between two displayed settlements.
        if (previous == null || last == null || batch.seq <= 0 || batch.seq !in contiguous) {
            if (batch.isLegacy) return result(note = "旧版摘要")
            return result(note = if (batch.seq > 1) "缺少上次结算记录" else null)
        }
        if (!batch.isLegacy && !previous.isLegacy) {
            if (batch.catalog.isNullOrEmpty() || batch.rules.isNullOrEmpty() ||
                previous.catalog.isNullOrEmpty() || previous.rules.isNullOrEmpty()
            ) return result(note = "缺少算分信息，无法比较增量")
            if (batch.catalog != previous.catalog || batch.rules != previous.rules) {
                return result(note = "曲库或算分规则已变，无法比较增量")
            }
        }
        return result(delta = Delta(
            total = rating.cnRating - last.cnRating,
            b35 = rating.b35Rating - last.b35Rating,
            b15 = rating.b15Rating - last.b15Rating
        ))
    }
}
