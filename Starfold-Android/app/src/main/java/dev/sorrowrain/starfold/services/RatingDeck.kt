package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData

/** Swiping, collapsing and opening a chart do not change the projection key. */
internal data class RatingDeckQuery(
    val scope: String,
    val revision: Int,
    val checklists: List<ChecklistGoal>,
    val practice: PracticeQuery?,
    val excluded: Set<String>,
    val hasScores: Boolean,
    val catalogReady: Boolean,
    val quickSync: Boolean,
    val catalogRevision: Int = 0
) {
    constructor(scope: String, revision: Int, board: RatingBoard, input: RatingInput,
                catalogRevision: Int = 0) :
        this(scope, revision, board.checklists, board.practice?.takeIf { it.isAutomatic },
            input.excluded, input.hasScores, input.catalogReady, input.isQuickSync, catalogRevision)

    /** True when only the practice cursor differs within the same score, catalog and goal snapshot. */
    fun matchesSnapshot(other: RatingDeckQuery): Boolean =
        scope == other.scope && revision == other.revision && catalogRevision == other.catalogRevision &&
            checklists == other.checklists && excluded == other.excluded && hasScores == other.hasScores &&
            catalogReady == other.catalogReady && quickSync == other.quickSync
}

internal data class RatingCard(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val isCountable: Boolean = false,
    val complete: Boolean = false,
    val update: String? = null,
    val preview: Preview? = null,
    val check: RatingCheckTile? = null,
    val picks: List<ChartRef> = emptyList()
) {
    enum class Kind(val title: String) {
        PLATE("牌子"), LEVEL("等级")
    }

    data class Preview(
        val song: SongData, val index: Int, val note: String?,
        val distanceTarget: RatingDistances.Target? = null,
        val currentText: String? = null
    ) {
        val difficulty get() = DifficultyType.from(song.basicInfo.genre, index)
        val badge get() = "${difficulty.shortName} ${song.level.getOrNull(index).orEmpty()}"
    }
}

internal class RatingDeck(
    val query: RatingDeckQuery, val cards: List<RatingCard>, val practice: PracticePage?
) {
    companion object {
        /** Build all previews and counts together from a single immutable snapshot. */
        fun project(query: RatingDeckQuery, input: RatingInput, includePractice: Boolean = true,
                    draft: PracticeQuery? = null): RatingDeck {
            if (!input.catalogReady) return RatingDeck(query, emptyList(), null)
            fun preview(ref: ChartRef?): RatingCard.Preview? {
                val song = ref?.resolve(input) ?: return null
                return RatingCard.Preview(song, ref.index, null)
            }

            val items = mutableListOf<RatingCard>()
            for (plate in listOf(true, false)) {
                for (goal in query.checklists) {
                    if (goal.isPlate != plate) continue
                    val progress = ChecklistProgress.project(goal, input)
                    val delta = progress.newlyCompleted
                    items += RatingCard(
                        id = goal.id,
                        kind = if (plate) RatingCard.Kind.PLATE else RatingCard.Kind.LEVEL,
                        title = progress.title, detail = progress.statusText,
                        isCountable = progress.unavailable == null && progress.total > 0,
                        complete = progress.isComplete,
                        update = if (delta > 0) "本次新达成 $delta 张" else null,
                        preview = preview(progress.suggestion),
                        check = RatingCheckTile(goal, progress, input),
                        picks = if (includePractice) progress.arcadePicks else emptyList()
                    )
                }
            }
            val page = if (includePractice) PracticePicker.page(draft ?: query.practice, input) else null
            return RatingDeck(query, items, page)
        }
    }
}
