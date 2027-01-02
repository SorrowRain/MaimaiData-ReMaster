package dev.sorrowrain.starfold.models

import kotlinx.serialization.Serializable

/** The batch is a cursor into a deterministic order, never a copy of a player's scores. */
@Serializable
data class PracticeQuery(
    val level: String,
    val index: Int,
    val tag: String? = null,
    val batch: Int = 0,
    val tryMaster: Boolean = false,
    // Previous boards have no trial cursor. Red batches must never skip a first purple suggestion.
    val trialOffset: Int? = null,
    // Missing in previous boards. An inferred colour or grade never becomes a permanent filter.
    val automaticOptions: AutomaticOptions? = null
) {
    /** Marks a board that follows the automatic grade. It carries no filters of its own. */
    @Serializable
    class AutomaticOptions {
        override fun equals(other: Any?): Boolean = other is AutomaticOptions
        override fun hashCode(): Int = 0
    }

    companion object {
        val difficultyNames = listOf("绿谱", "黄谱", "红谱", "紫谱", "白谱")
        val trialLevels = setOf("12", "12+", "13")

        fun automatic(): PracticeQuery =
            PracticeQuery("7", 1, automaticOptions = AutomaticOptions())
    }

    val isAutomatic: Boolean get() = automaticOptions != null

    /** The filters are independent of both paging cursors. */
    val filterKey: PracticeQuery get() =
        if (isAutomatic) automatic() else copy(batch = 0, trialOffset = null)

    fun matchesFilters(other: PracticeQuery?): Boolean = filterKey == other?.filterKey

    fun nextBatch(stride: Int = 3, advanceTrial: Boolean = true): PracticeQuery {
        if (stride <= 0) return this
        val offset = trialOffset ?: 0
        return copy(
            batch = if (batch in 0..(Int.MAX_VALUE - stride)) batch + stride else 0,
            trialOffset = if (tryMaster && advanceTrial) {
                if (offset in 0 until Int.MAX_VALUE) offset + 1 else 0
            } else trialOffset
        )
    }
}

data class PracticePreview(
    val hint: String,
    val suggestion: ChartRef?
)

fun RatingBoard.withPractice(value: PracticeQuery?): RatingBoard = copy(practice = value)
