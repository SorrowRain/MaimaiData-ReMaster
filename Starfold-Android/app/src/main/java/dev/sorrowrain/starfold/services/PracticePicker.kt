package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.ChartStyle
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.PracticePreview
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import java.util.Locale

internal data class PracticeChart(
    val song: SongData,
    val index: Int,
    val level: String,
    val ds: Double,
    val labels: List<String>,
    val achievement: Double?,
    val redLevel: String?,
    val hasScoreConflict: Boolean,
    val canConfirmUnplayed: Boolean,
    val trialCue: String? = null,
    val goalMode: CheckDisplayMode? = null,
    val style: ChartStyle? = null,
    val gainTier: RatingGainTier? = null
) {
    val queueIntent: PlayIntent get() = when {
        goalMode != null -> PlayIntent.goal(goalMode)
        gainTier != null -> PlayIntent.pushGrade(gainTier.label)
        else -> PlayIntent.practice
    }
    val gainText: String? get() = gainTier?.let { "到 ${it.label} 可加 ${it.gain} 分" }
    val goalCue: String? get() = goalMode?.let { "目标 ${it.title}" }
    val ref: ChartRef get() = ChartRef(song, index)
    val difficulty: DifficultyType get() = DifficultyType.from(song.basicInfo.genre, index)
    val badge: String get() = PracticePicker.badge(song, index)
    val scoreText: String
        get() = when {
            hasScoreConflict -> "成绩待核对"
            achievement != null -> ArchiveDisplay.achievement(achievement)
            canConfirmUnplayed -> "未游玩"
            else -> "暂无成绩"
        }
    val accessibilityLabel: String
        get() {
            val gain = gainTier?.let { "达到 ${it.label} 可加 ${it.gain} 分" }
            return listOfNotNull(song.title, song.type, badge, style?.title, scoreText, goalCue ?: detail, gain)
                .joinToString("，")
        }
    val detail: String?
        get() = when {
            trialCue != null -> redLevel?.let { "同曲红谱 $it 有成绩 · $trialCue" } ?: trialCue
            !hasScoreConflict && achievement == null && redLevel != null -> "同曲红谱 $redLevel 有成绩"
            else -> null
        }
}

/** Use the recommendation bands on the personalized order, without the old +1…+5 filter. */
internal data class PracticeGroup(val title: String, val rows: List<PracticeChart>) {
    companion object {
        const val LIMIT = 30

        fun partition(candidates: List<PracticeChart>): List<PracticeGroup> {
            val count = minOf(candidates.size, LIMIT)
            if (count == 0) return emptyList()
            // Match the rounded 20% and 50% cutoffs in ScoreRecommender.tier.
            val cuts = intArrayOf(0, maxOf(1, (count + 2) / 5), (count + 1) / 2, count)
            return RecommendTier.entries.mapIndexedNotNull { index, tier ->
                val start = cuts[index]
                val end = cuts[index + 1]
                if (start == end) null else PracticeGroup(tier.subtitle, candidates.subList(start, end).toList())
            }
        }
    }
}

internal data class PracticePage(
    val query: PracticeQuery,
    val rows: List<PracticeChart>,
    val canRefresh: Boolean,
    val nextBatch: PracticeQuery,
    val preview: PracticePreview,
    val groups: List<PracticeGroup>,
    val nextList: PracticeQuery? = null
) {
    /** Changing filters focuses the first suggestion. Advancing either cursor keeps the selected slot. */
    val tileFilters: PracticeQuery get() = query.filterKey

    /** The Rating preview leads with the suggested trial. The practice page still lists it third. */
    val tileRows: List<PracticeChart>
        get() {
            val trial = rows.lastOrNull() ?: return rows
            return if (trial.trialCue != null && trial.ref == preview.suggestion) listOf(trial) + rows.dropLast(1) else rows
        }
}

/** Automatic suggestions infer a fresh range from the current snapshot. */
object PracticePicker {
    internal data class Trial(val row: PracticeChart, val insertionRate: Double, val peak: Int)

    // Labels can veto a conflicting match, never admit an unmeasured chart.
    private val trialConflicts = setOf("错位", "星星", "穿心", "一笔画", "发牌", "如龙", "初见杀", "双押接三角")
    internal val trialOrder = compareBy<Trial> { it.row.redLevel == null }
        .thenBy { it.insertionRate }.thenBy { it.peak }.thenBy { it.row.ds }.thenByDescending { it.row.song.numericId }

    /** A held chart may outlive its constant. Keep the catalog grade as the fallback. */
    internal fun badge(song: SongData, index: Int): String {
        val ds = song.ds.getOrNull(index)
        if (ds == null || !ds.isFinite() || ds <= 0.0) return ArchiveDisplay.level(song, index).second
        val difficulty = DifficultyType.from(song.basicInfo.genre, index)
        return String.format(Locale.US, "%s %.1f", difficulty.shortName, ds)
    }

    internal fun page(query: PracticeQuery?, input: RatingInput): PracticePage {
        val available = if (input.catalogReady) input.songs.filter { it.isStandardSong }.distinctBy { it.numericId } else emptyList()
        val current = query?.takeIf { it.isAutomatic } ?: PracticeQuery.automatic()
        return AutomaticPractice.page(current, input, available)
    }

    // Require independently measured, low-pressure MASTER charts.
    // Song 11135 ("全力ハッピーライフ") is explicitly excluded as an unsuitable beginner MASTER trial.
    internal fun trial(song: SongData, input: RatingInput, includeQueued: Boolean = false): Trial? {
        val evidence = input.tags.trial(song) ?: return null
        if (song.numericId == 11135 || song.title == "全力ハッピーライフ") return null
        val row = chart(song, 3, input, includeQueued = includeQueued) ?: return null
        if (row.achievement != null || row.labels.any { it in trialConflicts } ||
            row.ds !in 11.0..<12.6 || song.maximumDXScore(3) == null
        ) return null
        val cue = if (evidence.inserted == 0) "起滑前未见插键" else "起滑前插键较少"
        return Trial(row.copy(trialCue = cue), evidence.inserted.toDouble() / evidence.heads, evidence.peak)
    }

    internal fun record(song: SongData, index: Int, input: RatingInput): ProberRecord? {
        val record = input.record(song, index) ?: return null
        return record.takeIf { !it.isUtage && it.achievements > 0.0 && it.achievements <= 101.0 }
    }

    internal fun chart(
        song: SongData, index: Int, input: RatingInput, includeQueued: Boolean = false,
        includeGain: Boolean = true
    ): PracticeChart? {
        val key = ScoreRecommender.chartPlanKey(song.numericId, index)
        if (!song.isStandardChart(index) ||
            key in input.excluded || (!includeQueued && ChartRef(song, index) in input.queued)
        ) return null
        // The filtered score lookup drops a mismatched edition. Check the original slot first.
        val raw = input.recordsByKey[key]
        val bucket = if (song.basicInfo.isNew) RecommendBucket.B15 else RecommendBucket.B35
        val cached = bucket.records(input.best50)
        val projected = cached.firstOrNull { it.songId == song.numericId && it.levelIndex == index }
        val invalid = input.hasScores && listOfNotNull(raw, projected).any { !(it.achievements > 0.0 && it.achievements <= 101.0) }
        val conflict = input.hasScores && (invalid || ScoreRecommender.hasScoreConflict(song, index, input.recordsByKey, input.best50))
        if (conflict) return null
        val match = if (index >= 2) input.tags.lookup(song, index, rawRecord = raw, conflict = conflict) else null
        val labels = match?.labels.orEmpty().map { if (it == "轴三角") "轴交互" else it }
        val knownRed = index == 3 && song.isStandardChart(2) && record(song, 2, input) != null &&
            !ScoreRecommender.hasScoreConflict(song, 2, input.recordsByKey, input.best50)
        val achievement = if (input.hasScores) (raw ?: projected)?.achievements else null
        val gain = if (includeGain && input.hasScores) {
            ScoreRecommender.chartGains(song, index, achievement, input.best50, limit = 1).firstOrNull()
        } else null
        return PracticeChart(
            song, index, song.level.getOrNull(index).orEmpty(), song.ds.getOrNull(index) ?: 0.0,
            labels, achievement, if (knownRed) song.level[2] else null,
            hasScoreConflict = false,
            canConfirmUnplayed = input.hasScores && !input.isQuickSync && input.recordsByKey.isNotEmpty(),
            style = match?.style, gainTier = gain
        )
    }
}
