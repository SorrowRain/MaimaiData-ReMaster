package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.ChecklistRange
import dev.sorrowrain.starfold.models.ChecklistStats
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import java.util.Locale

/** One immutable projection drives the Rating card, its suggested chart and every detail filter. */
class ChecklistProgress private constructor(
    val title: String,
    val range: ChecklistRange,
    val completed: Int = 0,
    /** Includes unknowns, even official requirements for which no jacket can be displayed. */
    val total: Int = 0,
    val unknown: Int = 0,
    val missingCharts: Int = 0,
    val newlyCompleted: Int = 0,
    val needsBadgeSync: Boolean = false,
    val unavailable: String? = null,
    private val candidates: List<Candidate> = emptyList(),
    val suggestion: ChartRef? = null,
    val groups: List<Group> = emptyList(),
    val remainingGroups: List<Group> = emptyList(),
    val recentGroups: List<Group> = emptyList()
) {
    data class PlateBucket(val id: String, val level: String, val songs: List<SongData>)

    /** The saved goal always opens on its primary range. Other ranges are local to this visit. */
    enum class PlateSelection(val difficulty: DifficultyType? = null) {
        PRIMARY, ALL, BASIC(DifficultyType.BASIC), ADVANCED(DifficultyType.ADVANCED),
        EXPERT(DifficultyType.EXPERT), MASTER(DifficultyType.MASTER), REMASTER(DifficultyType.REMASTER);

        val title: String get() = difficulty?.shortName ?: if (this == PRIMARY) "紫白谱" else "全部难度"

        companion object {
            fun single(difficulty: DifficultyType): PlateSelection = entries.firstOrNull { it.difficulty == difficulty } ?: MASTER
        }
    }

    /** Collect all requested difficulties in one catalog pass and sort only within each level. */
    class PlateCharts(scope: PlateCheckScope, songs: List<SongData>, allDifficulties: Boolean) {
        val difficulties = buildList {
            if (scope.supportsRemaster) add(DifficultyType.REMASTER)
            add(DifficultyType.MASTER)
            if (allDifficulties) {
                add(DifficultyType.EXPERT)
                add(DifficultyType.ADVANCED)
                add(DifficultyType.BASIC)
            }
        }
        val buckets: Map<DifficultyType, List<PlateBucket>>
        private val regularCount: Int
        private val whiteCount: Int
        val includesRemaster: Boolean
        val hasPrimaryCharts: Boolean get() = !buckets[DifficultyType.MASTER].isNullOrEmpty() || includesRemaster

        fun requiredCount(selection: PlateSelection): Int = when (selection) {
            PlateSelection.PRIMARY -> regularCount + whiteCount
            PlateSelection.ALL -> regularCount * 4 + whiteCount
            PlateSelection.REMASTER -> whiteCount
            else -> regularCount
        }

        fun selectedDifficulties(selection: PlateSelection): List<DifficultyType> = when (selection) {
            PlateSelection.PRIMARY -> difficulties.filter { it == DifficultyType.MASTER || it == DifficultyType.REMASTER }
            PlateSelection.ALL -> difficulties
            else -> listOfNotNull(selection.difficulty)
        }

        init {
            val retired = HashSet<Int>()
            val levels = difficulties.associateWith { mutableMapOf<String, MutableList<SongData>>() }
            for (song in songs) {
                if (song.isDisabled == true || song.isUtage) {
                    retired.add(song.numericId)
                    continue
                }
                for (difficulty in difficulties) {
                    if (!scope.contains(song, difficulty)) continue
                    val level = song.level.getOrElse(difficulty.rawValue) { "?" }
                    levels.getValue(difficulty).getOrPut(level) { mutableListOf() }.add(song)
                }
            }
            buckets = levels.mapValues { (difficulty, byLevel) ->
                val index = difficulty.rawValue
                byLevel.keys.sortedByDescending(MaimaiConstants::levelSortOrder).map { level ->
                    val charts = byLevel.getValue(level)
                    charts.sortByDescending { it.ds.getOrElse(index) { 0.0 } }
                    PlateBucket("${scope.id}_${index}_$level", level, charts)
                }
            }
            // Missing official requirements stay unknown. Version rules only count matched charts.
            val rule = scope.rule
            if (rule is PlateCheckScope.Rule.ExplicitIds) {
                regularCount = rule.basicToMaster.size - retired.count { it in rule.basicToMaster }
                whiteCount = rule.remaster.size - retired.count { it in rule.remaster }
                includesRemaster = whiteCount > 0
            } else {
                regularCount = 0
                whiteCount = 0
                includesRemaster = !buckets[DifficultyType.REMASTER].isNullOrEmpty()
            }
        }
    }

    data class Item(
        val song: SongData,
        val index: Int,
        val record: ProberRecord?,
        val isUnknown: Boolean,
        val isNew: Boolean
    ) {
        val id: String get() = "${song.id}_$index"
    }

    data class Group(val id: String, val title: String, val items: List<Item>)

    enum class Filter(val title: String) {
        REMAINING("只看剩余"), ALL("全部"), RECENT("新达成")
    }

    fun groups(filter: Filter): List<Group> = when (filter) {
        Filter.REMAINING -> remainingGroups
        Filter.ALL -> groups
        Filter.RECENT -> recentGroups
    }

    // The cover needs only the best row. Sort the complete pool once when building a practice deck.
    // RatingLineup applies the current queue on a batch change and can restore a removed bookmark.
    val arcadePicks: List<ChartRef> get() = candidates.sorted().map { it.chart }
    val rangeLabel: String get() = range.label
    val completionText: String get() = range.completionText
    /** All four cells use the unfiltered chart set, including missing requirements in the denominator. */
    val stats: ChecklistStats
        get() = ChecklistStats(
            groups.asSequence().flatMap { it.items.asSequence() }.mapNotNull { if (it.isUnknown) null else it.record }.asIterable(),
            total
        )

    val canFilter: Boolean get() = unavailable == null && groups.isNotEmpty()
    val remaining: Int get() = total - completed - unknown
    val isComplete: Boolean get() = unavailable == null && total > 0 && completed == total && unknown == 0

    val tableNote: String? get() = if (unavailable != null && total > 0) unavailable else note

    fun tableFilter(selected: Filter): Filter = when {
        !canFilter -> Filter.ALL
        selected == Filter.RECENT && newlyCompleted == 0 -> Filter.REMAINING
        else -> selected
    }

    val statusText: String
        get() = when {
            unavailable != null -> unavailable
            isComplete -> completionText
            unknown > 0 && remaining == 0 -> "待确认 $unknown 张"
            unknown > 0 -> "剩余 $remaining 张 · 待确认 $unknown 张"
            else -> "剩余 $remaining 张"
        }

    val note: String?
        get() = buildList {
            if (missingCharts > 0) add("曲库缺少 ${missingCharts} 张要求谱面，已计入待确认。")
            if (unavailable == null && unknown > missingCharts) add("部分谱面无法匹配成绩，已计入待确认。")
            if (needsBadgeSync) add("快速同步沿用本地徽章。请完整同步以确认新徽章。")
        }.takeIf { it.isNotEmpty() }?.joinToString("\n")

    /** Keep only the chart identity and ranking values, not another copy of every song and score. */
    private class Candidate(
        val chart: ChartRef, private val songID: Int, private val progress: Double, private val ds: Double
    ) : Comparable<Candidate> {
        override fun compareTo(other: Candidate): Int = when {
            progress != other.progress -> other.progress.compareTo(progress)
            ds != other.ds -> ds.compareTo(other.ds)
            songID != other.songID -> songID.compareTo(other.songID)
            else -> chart.index.compareTo(other.chart.index)
        }
    }

    companion object {
        private fun candidate(row: Item, key: String, mode: CheckDisplayMode, input: RatingInput): Candidate? {
            val song = row.song
            if (key in input.excluded || !song.isStandardChart(row.index)) return null
            val ds = song.ds[row.index]
            val progress = row.record?.let { record ->
                when (mode) {
                    CheckDisplayMode.SSS, CheckDisplayMode.CLEAR -> record.achievements.takeIf { it.isFinite() }
                    CheckDisplayMode.FC -> 0.0
                    CheckDisplayMode.AP -> ScoreSyncEngine.fcRank(record.fc).toDouble()
                    CheckDisplayMode.FSD -> ScoreSyncEngine.fsRank(record.fs).toDouble()
                }
            } ?: -1.0
            return Candidate(ChartRef(song, row.index), song.numericId, progress, ds)
        }

        fun project(goal: ChecklistGoal, input: RatingInput, allDifficulties: Boolean = false): ChecklistProgress {
            val scope = goal.resolve(input.scopes, input.region)
            val plate = if (input.catalogReady && scope != null && goal.supports(scope)) {
                PlateCharts(scope, input.songs, allDifficulties)
            } else null
            return build(goal, input, scope, plate, if (allDifficulties) PlateSelection.ALL else PlateSelection.PRIMARY,
                tool = false, recommend = true)
        }

        /** Reuse the full plate cache while browsing. The regular tool keeps its original local record lookup. */
        fun table(
            goal: ChecklistGoal, input: RatingInput, plate: PlateCharts? = null,
            selection: PlateSelection = PlateSelection.PRIMARY, tool: Boolean = false
        ): ChecklistProgress {
            val scope = goal.resolve(input.scopes, input.region)
            return build(goal, input, scope, plate, selection, tool, recommend = false)
        }

        private fun build(
            goal: ChecklistGoal, input: RatingInput, scope: PlateCheckScope?, plate: PlateCharts?,
            selection: PlateSelection, tool: Boolean, recommend: Boolean
        ): ChecklistProgress {
            val primary = goal.primaryRange(plate?.includesRemaster == true)
            val range = if (goal.isPlate && selection == PlateSelection.ALL) ChecklistRange.ALL else primary
            val title = goal.title(scope, range)
            fun unavailable(reason: String) = ChecklistProgress(title, range, unavailable = reason)
            if (!input.catalogReady) return unavailable("当前区服曲库未就绪")

            val mode = goal.mode
            val needsBadgeSync = input.hasScores && input.isQuickSync && mode != CheckDisplayMode.SSS && mode != CheckDisplayMode.CLEAR
            val groups = mutableListOf<Group>()
            val remaining = mutableListOf<Group>()
            val recent = mutableListOf<Group>()
            val candidates = mutableListOf<Candidate>()
            var bestCandidate: Candidate? = null
            var visible = 0
            var completed = 0
            var unknown = 0
            var newlyCompleted = 0

            // Resolve each chart once. Unknown charts belong only to the full list and the denominator.
            fun <T> appendGroup(
                id: String, groupTitle: String, charts: List<T>, songOf: (T) -> SongData, indexOf: (T) -> Int
            ) {
                if (charts.isEmpty()) return
                val items = ArrayList<Item>(charts.size)
                val pending = mutableListOf<Item>()
                val gained = mutableListOf<Item>()
                for (source in charts) {
                    val song = songOf(source)
                    val index = indexOf(source)
                    val key = ScoreRecommender.chartPlanKey(song.numericId, index)
                    val record = if (tool) input.recordsByKey[key]?.takeIf { song.numericId > 0 } else input.record(song, index)
                    val isUnknown = !tool && (!input.hasScores || (record == null &&
                        (key in input.recordsByKey || !song.isStandardChart(index, requiresConstant = false))))
                    val done = !isUnknown && mode.isCompleted(record)
                    val previous = input.previousRecords
                    val isNew = if (done && !needsBadgeSync && previous != null) {
                        val old = previous[key]
                        val matches = old == null || (old.songId == song.numericId && old.levelIndex == index && old.type == song.type)
                        matches && !mode.isCompleted(old)
                    } else false
                    val row = Item(song, index, record, isUnknown, isNew)
                    items.add(row)
                    when {
                        isUnknown -> unknown++
                        done -> {
                            completed++
                            if (isNew) gained.add(row)
                        }
                        else -> {
                            pending.add(row)
                            if (recommend) candidate(row, key, mode, input)?.let { option ->
                                candidates.add(option)
                                val best = bestCandidate
                                if (best == null || option < best) bestCandidate = option
                            }
                        }
                    }
                }
                visible += items.size
                groups.add(Group(id, groupTitle, items))
                if (pending.isNotEmpty()) remaining.add(Group(id, groupTitle, pending))
                if (gained.isNotEmpty()) {
                    newlyCompleted += gained.size
                    recent.add(Group(id, groupTitle, gained))
                }
            }

            if (goal.isPlate) {
                if (scope == null) return unavailable("当前曲库未找到此牌子")
                if (plate == null) return unavailable("此牌子没有对应的达成条件")
                val selected = plate.selectedDifficulties(selection)
                for (difficulty in selected) {
                    for (bucket in plate.buckets.getValue(difficulty)) {
                        val label = if (!recommend && selected.size == 1) "Level ${bucket.level}" else "${difficulty.shortName} · ${bucket.level}"
                        appendGroup(bucket.id, label, bucket.songs,
                            songOf = { it }, indexOf = { difficulty.rawValue })
                    }
                }
            } else {
                if (mode == CheckDisplayMode.CLEAR) return unavailable("此等级没有对应的达成条件")
                for (bucket in input.levelBuckets[goal.key].orEmpty()) {
                    appendGroup(bucket.id.toString(), String.format(Locale.US, "定数 %.1f", bucket.ds), bucket.items,
                        songOf = { it.song }, indexOf = { it.chart.index })
                }
            }
            val missing = if (tool) 0 else ((plate?.requiredCount(selection) ?: 0) - visible).coerceAtLeast(0)
            if (visible + missing == 0) return unavailable("当前曲库没有匹配谱面")
            return ChecklistProgress(
                title = title, range = range, completed = completed, total = visible + missing,
                unknown = unknown + missing, missingCharts = missing, newlyCompleted = newlyCompleted, needsBadgeSync = needsBadgeSync,
                unavailable = if (tool || input.hasScores) null else "同步成绩后可确认进度",
                candidates = candidates, suggestion = bestCandidate?.chart,
                groups = groups, remainingGroups = remaining, recentGroups = recent
            )
        }
    }
}

/** The regular tool is available to guests and uses its existing records independently of Rating. */
internal fun DataStore.checklistInput(tool: Boolean): RatingInput =
    if (!tool) ratingInput else RatingInput(recordsByKey = recordsByKey, region = serverRegion,
        levelBuckets = levelCheckBuckets, scopes = activePlateScopes)
