package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import kotlin.math.roundToInt

/** Both tabs are derived from one immutable score snapshot. */
internal object RatingDistances {
    enum class Target(val label: String, val line: Int? = null, val stars: Int? = null) {
        SSS(RecommendTarget.SSS.label, (RecommendTarget.SSS.achievement * 10_000).toInt()),
        SSSP(RecommendTarget.SSSP.label, (RecommendTarget.SSSP.achievement * 10_000).toInt()),
        FOUR("四星", stars = 4),
        FIVE("五星", stars = 5);

        val intent: PlayIntent get() = stars?.let { PlayIntent.dx(it) } ?: PlayIntent.grade(label)
        val tabTitle: String get() = if (stars == null) "距 $label" else "距$label"
        val title: String get() = if (stars == null) "接近 $label 的谱面" else "接近${label}的谱面"
        val isHigher: Boolean get() = this == SSSP || this == FIVE

        companion object {
            fun options(dx: Boolean) = if (dx) listOf(FOUR, FIVE) else listOf(SSS, SSSP)
        }
    }

    data class Entry(
        val ref: ChartRef,
        val song: SongData,
        val target: Target,
        val gap: Int,
        val currentText: String
    ) {
        val difficulty: DifficultyType get() = DifficultyType.fromRawValue(ref.index)
        val badge: String get() = PracticePicker.badge(song, ref.index)
        val distance: String get() = if (target.stars == null) percent(gap) else "$gap 分"
        val note: String get() = if (target.stars == null) "距 ${target.label} 还差 $distance" else "距${target.label}还差 $distance"
        val accessibilityLabel: String get() = listOf(ref.title, ref.type, badge, "当前 $currentText", note).joinToString("，")
    }

    data class Page(
        val matches: List<Entry>,
        val expertMatches: List<Entry>,
        val emptyHint: String
    ) {
        val lowerCount get() = matches.size - expertMatches.size
        fun rows(includeLower: Boolean) = if (includeLower) matches else expertMatches
    }

    private val order = compareBy<Entry> { it.gap }.thenByDescending { it.target.isHigher }
        .thenBy { it.song.numericId }.thenBy { it.ref.index }

    fun closest(input: RatingInput, dx: Boolean): RatingCard.Preview? {
        val first = candidates(input, dx, includeLower = false).minWithOrNull(order) ?: return null
        return RatingCard.Preview(first.song, first.ref.index, first.note,
            distanceTarget = first.target, currentText = first.currentText)
    }

    fun project(input: RatingInput, dx: Boolean): Map<Target, Page> {
        val rows = candidates(input, dx, includeLower = true).groupBy { it.target }
        return Target.options(dx).associateWith { target ->
            val all = rows[target].orEmpty().sortedWith(order)
            val main = all.filter { it.ref.index >= 2 }
            val hint = when {
                !input.catalogReady -> "当前区服曲库未就绪"
                !input.hasScores || input.recordsByKey.isEmpty() -> "请先同步成绩，再查看${target.title}"
                all.isNotEmpty() && main.isEmpty() -> "还有 ${all.size} 张绿谱或黄谱"
                !dx -> "暂无接近 ${target.label} 且达标后能加分的谱面"
                else -> "暂无${target.title}"
            }
            Page(all, main, hint)
        }
    }

    // Each score can approach only one of the two adjacent thresholds.
    private fun candidates(input: RatingInput, dx: Boolean, includeLower: Boolean): Sequence<Entry> {
        if (!input.catalogReady || !input.hasScores || input.recordsByKey.isEmpty()) return emptySequence()
        val catalog = input.songsById.ifEmpty { input.songs.distinctBy { it.numericId }.associateBy { it.numericId } }
        return input.recordsByKey.asSequence().mapNotNull { (key, record) ->
            val index = record.levelIndex
            val inRange = if (dx) index in 3..4 else includeLower || index >= 2
            if (!inRange || key in input.excluded || record.isUtage) return@mapNotNull null
            val song = catalog[record.songId] ?: return@mapNotNull null
            if (song.numericId != record.songId || record.type != song.type ||
                key != ScoreRecommender.chartPlanKey(song.numericId, index)
            ) return@mapNotNull null
            if (dx) {
                val level = song.level.getOrNull(index) ?: return@mapNotNull null
                if (record.dxScore <= 0 || level == "ALL" || level !in MaimaiConstants.allLevels) return@mapNotNull null
                val progress = DXProgress.project(song, index, input) ?: return@mapNotNull null
                if (progress.gap <= 0 || progress.gap > progress.maximum / 50) return@mapNotNull null
                val target = if (progress.stars == 5) Target.FIVE else Target.FOUR
                Entry(ChartRef(song, index), song, target, progress.gap, "${progress.current} / ${progress.maximum}")
            } else {
                if (!(record.achievements > 0.0 && record.achievements <= 101.0) || !song.isStandardChart(index)) return@mapNotNull null
                val current = (record.achievements * 10_000).roundToInt()
                val target = if (current >= 1_000_000) Target.SSSP else Target.SSS
                val line = target.line ?: return@mapNotNull null
                if (line - current !in 1..1_500 || ScoreRecommender.hasScoreConflict(song, index, input.recordsByKey, input.best50) ||
                    !gainsAtTarget(line, record, song, input)
                ) return@mapNotNull null
                Entry(ChartRef(song, index), song, target, line - current, percent(current))
            }
        }
    }

    private fun gainsAtTarget(line: Int, record: ProberRecord, song: SongData, input: RatingInput): Boolean {
        val index = record.levelIndex
        // The raw constant may predate a catalog update. The cached contribution must be from this snapshot.
        for (bucket in RecommendBucket.entries) {
            for (cached in bucket.records(input.best50)) {
                if (cached.songId != record.songId || cached.levelIndex != index) continue
                if ((bucket == RecommendBucket.B15) != song.basicInfo.isNew || cached.ds != song.ds[index] ||
                    cached.achievements != record.achievements || cached.isAllPerfect != record.isAllPerfect
                ) return false
            }
        }
        // The displayed grade itself must raise Rating. A later milestone cannot qualify it.
        val first = ScoreRecommender.chartGains(song, index, record.achievements, input.best50, limit = 1).firstOrNull()
        return first?.achiTenThousandths == line
    }

    private fun percent(scaled: Int) = ArchiveDisplay.achievement(scaled / 10_000.0)
}
