package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingCalculator
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import kotlin.math.roundToInt

/** One note for the dashboard column, the full list and the spoken description. */
internal data class PlayQueueNote(val title: String, val detail: String? = null) {
    val line: String get() = detail?.let { "$title  $it" } ?: title
}

/** The original reference stays removable even when the current catalog cannot open it. */
internal data class PlayQueueEntry(
    val id: String,
    val chart: ChartRef?,
    val unresolvedKey: String?,
    val song: SongData?,
    val title: String,
    val badge: String,
    val currentText: String?,
    val note: PlayQueueNote?
) {
    val context: String? get() = note?.line
}

/** Render the saved order, never a recommendation ranking. The caller supplies a single board and score snapshot. */
internal object PlayQueueProjection {
    fun rows(
        waiting: PlayQueue, input: RatingInput, goals: List<ChecklistGoal> = emptyList(), dxEnabled: Boolean = false
    ): List<PlayQueueEntry> {
        if (waiting.isEmpty) return emptyList()
        // An indexed miss must not scan the full catalog for every retired chart.
        val byId = if (input.catalogReady && input.songsById.isEmpty() && waiting.charts.isNotEmpty()) {
            input.songs.groupBy { it.numericId }.mapNotNull { (id, songs) -> songs.singleOrNull()?.let { id to it } }.toMap()
        } else input.songsById
        val catalog = RatingInput(songsById = byId, catalogReady = input.catalogReady)
        val targets = goals.mapNotNull { target(it, input) }
        val result = waiting.charts.map { ref ->
            val song = ref.resolve(catalog)
            val fallback = DifficultyType.fromRawValue(ref.index)
                .takeUnless { it == DifficultyType.UNKNOWN }?.shortName ?: "?"
            val badge = song?.let { PracticePicker.badge(it, ref.index) } ?: "${ref.type} $fallback"
            fun entry(currentText: String? = null, hint: PlayQueueNote? = null) = PlayQueueEntry(
                id = "chart:${ref.songID}:${ref.type}:${ref.index}:${ref.title}", chart = ref,
                unresolvedKey = null, song = song, title = ref.title, badge = badge,
                currentText = currentText, note = hint
            )
            if (song == null) {
                return@map entry(hint = PlayQueueNote(if (input.catalogReady) "当前区服暂无此谱" else "当前区服曲库未就绪"))
            }
            val saved = waiting.intent(ref)
            if (input.hasScores && ScoreRecommender.hasScoreConflict(song, ref.index, input.recordsByKey, input.best50)) {
                return@map entry(hint = PlayQueueNote("成绩待核对"))
            }
            val bucket = if (song.basicInfo.isNew) input.best50.b15 else input.best50.b35
            val record = if (!input.hasScores) null else input.record(song, ref.index) ?: bucket.firstOrNull {
                it.songId == song.numericId && it.levelIndex == ref.index && it.type == song.type
            }
            if (record != null && !valid(record)) {
                // A valid DX score does not require a reported achievement percentage.
                if (saved is PlayIntent.Dx) {
                    return@map entry(hint = dxHint(saved.stars, song, ref.index, record.takeIf { dxEnabled }))
                }
                return@map entry(hint = PlayQueueNote("成绩待核对"))
            }
            val full = input.hasScores && !input.isQuickSync && input.recordsByKey.isNotEmpty()
            val current = record?.let { ArchiveDisplay.achievement(it.achievements) } ?: if (full) "未游玩" else null
            if (saved == PlayIntent.pushGrade(CheckDisplayMode.AP.title)) {
                return@map entry(current, apHint(song, ref.index, record, input))
            }
            val intent = saved ?: if (input.hasScores) inferredGoal(targets, song, ref.index, record, input.isQuickSync) else null
            val hint = context(intent, song, ref.index, record, input.hasScores && input.isQuickSync, dxEnabled) {
                // A quick sync cannot prove that a missing chart is unplayed. Its saved
                // grade still has a conditional gain against the current Best 50.
                val explicit = saved is PlayIntent.PushGrade && input.hasScores && input.recordsByKey.isNotEmpty()
                if (record == null && !full && !explicit) emptyList()
                else ScoreRecommender.chartGains(song, ref.index, record?.achievements, input.best50)
            }
            entry(current, hint)
        }
        // The old set had no ordering or edition. Only the migration layer can bind it to a chart.
        return result + waiting.unresolved.sorted().map(::legacyEntry)
    }

    private fun valid(record: ProberRecord) = record.achievements > 0.0 && record.achievements <= 101.0

    /** Mirror the saved checklist's primary range, not an expanded detail filter or its ranked picks. */
    private class Target(val goal: ChecklistGoal, val scope: PlateCheckScope?) {
        fun includes(song: SongData, index: Int): Boolean {
            if (scope == null) return song.level.getOrNull(index) == goal.key
            val difficulty = DifficultyType.fromRawValue(index)
            if (difficulty != DifficultyType.MASTER && difficulty != DifficultyType.REMASTER) return false
            return scope.contains(song, difficulty)
        }
    }

    private fun target(goal: ChecklistGoal, input: RatingInput): Target? {
        if (!goal.isPlate) {
            if (goal.levelIndex == null) return null
            return Target(goal, null)
        }
        val plate = goal.resolve(input.scopes, input.region) ?: return null
        if (!goal.supports(plate)) return null
        return Target(goal, plate)
    }

    private fun inferredGoal(
        targets: List<Target>, song: SongData, index: Int, record: ProberRecord?, quick: Boolean
    ): PlayIntent? {
        var completed: PlayIntent? = null
        var unconfirmed: PlayIntent? = null
        for (target in targets) {
            if (!target.includes(song, index)) continue
            val mode = target.goal.mode
            if (mode.isCompleted(record)) {
                if (completed == null) completed = PlayIntent.goal(mode)
            } else if (quick && mode != CheckDisplayMode.SSS && mode != CheckDisplayMode.CLEAR) {
                if (unconfirmed == null) unconfirmed = PlayIntent.goal(mode)
            } else {
                return PlayIntent.goal(mode)
            }
        }
        return unconfirmed ?: completed
    }

    private fun context(
        intent: PlayIntent?, song: SongData, index: Int, record: ProberRecord?,
        quick: Boolean, dxEnabled: Boolean, tiers: () -> List<RatingGainTier>
    ): PlayQueueNote? = when (intent) {
        is PlayIntent.Goal -> {
            val mode = intent.mode
            if (mode.isCompleted(record)) PlayQueueNote("已达成 ${mode.title}") else {
                val pending = quick && mode != CheckDisplayMode.SSS && mode != CheckDisplayMode.CLEAR
                PlayQueueNote("目标 ${mode.title}", if (pending) "待完整同步" else null)
            }
        }
        // A saved goal is the player's note. Only its calculated gap is optional.
        is PlayIntent.Dx -> dxHint(intent.stars, song, index, record.takeIf { dxEnabled })
        is PlayIntent.Grade -> gradeHint(intent.label, record, false, tiers)
        is PlayIntent.PushGrade -> gradeHint(intent.label, record, true, tiers)
        PlayIntent.Practice, null -> tiers().firstOrNull()?.let {
            PlayQueueNote("目标 ${it.label}", "可加 ${it.gain} 分")
        } ?: if (intent == PlayIntent.practice) PlayQueueNote("练习") else null
    }

    private fun gradeHint(label: String, record: ProberRecord?, push: Boolean, tiers: () -> List<RatingGainTier>): PlayQueueNote? {
        val target = "目标 $label"
        val spec = ScoreRecommender.gainTiers.firstOrNull { it.label == label } ?: return null
        if (record != null) {
            val gap = spec.achiTenThousandths - (record.achievements * 10_000).roundToInt()
            if (gap <= 0) return PlayQueueNote("已达成 $label")
            if (!push) return PlayQueueNote(target, "还差 ${ArchiveDisplay.achievement(gap / 10_000.0)}")
        }
        if (push) tiers().firstOrNull { it.label == label }?.let { return PlayQueueNote(target, "可加 ${it.gain} 分") }
        return PlayQueueNote(target)
    }

    private fun apHint(song: SongData, index: Int, record: ProberRecord?, input: RatingInput): PlayQueueNote {
        if (CheckDisplayMode.AP.isCompleted(record)) return PlayQueueNote("已达成 AP")
        val target = PlayQueueNote("目标 AP")
        if (input.hasScores && input.isQuickSync) return target.copy(detail = "待完整同步")
        if (!input.hasScores || !input.region.usesAPBonus || (record == null && input.recordsByKey.isEmpty())) return target
        if (index < 2 || !song.isStandardChart(index) ||
            ScoreRecommender.chartGains(song, index, record?.achievements, input.best50, limit = 1).isNotEmpty()
        ) return target
        val baseline = ScoreRecommender.bucketBaselineRating(song, index, input.best50)
        val table = RatingCalculator.buildTierRows(
            ds = song.ds[index], currentAchievement = record?.achievements, currentIsAP = record?.isAllPerfect == true,
            b50BaselineRating = baseline, includeAPBonusRow = true
        )
        // Do not attribute a missing bucket entry's full Rating to the AP bonus.
        val gain = table.firstOrNull { it.isAPRow }?.b50Gain
        return if (gain == 1) target.copy(detail = "可加 $gain 分") else target
    }

    private fun dxHint(stars: Int, song: SongData, index: Int, record: ProberRecord?): PlayQueueNote {
        val label = if (stars == 4) "DX 四星" else "DX 五星"
        val target = PlayQueueNote("目标 $label")
        val maximum = song.maximumDXScore(index) ?: return target
        val current = record?.dxScore?.takeIf { it in 1..maximum } ?: return target
        val threshold = DXProgress.threshold(maximum, stars) ?: return target
        if (current >= threshold) return PlayQueueNote("已达成 $label")
        return target.copy(detail = "还差 ${threshold - current} 分")
    }

    private fun legacyEntry(key: String): PlayQueueEntry {
        val parts = key.split("_")
        val id = parts.getOrNull(0)?.toIntOrNull()
        val index = parts.getOrNull(1)?.toIntOrNull()
        var title = "旧规划谱面"
        var badge = "待确认"
        if (parts.size == 2 && id != null && id > 0 && index != null && index in 0..4 &&
            key == ScoreRecommender.chartPlanKey(id, index)
        ) {
            title = "曲目 ID $id"
            badge = DifficultyType.fromRawValue(index).shortName
        }
        return PlayQueueEntry("legacy:$key", null, key, null, title, badge, null, PlayQueueNote("旧规划暂未匹配"))
    }
}
