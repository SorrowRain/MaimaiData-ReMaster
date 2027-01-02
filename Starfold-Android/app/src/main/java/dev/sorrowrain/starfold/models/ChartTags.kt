package dev.sorrowrain.starfold.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class ChartStyle(val title: String) {
    @SerialName("stars") STARS("星星谱"),
    @SerialName("keyboard") KEYBOARD("键盘谱"),
    @SerialName("stamina") STAMINA("底力谱"),
    @SerialName("mixed") MIXED("综合谱")
}

/** Read-only hints keyed by the original difficulty index, never the position in a picker. */
class ChartTagIndex private constructor(
    private val items: Map<Pair<Int, Int>, Item>,
    private val trials: Map<Int, TrialEvidence> = emptyMap()
) {
    /** A snapshot of the public chart information shown when feedback is opened. */
    data class Detail(
        val title: String, val identity: String, val style: ChartStyle?,
        val displayTags: List<String>, val accessibilityLabel: String
    ) {
        val tagText: String get() = if (displayTags.isEmpty()) "暂无标签" else displayTags.joinToString("、")
        val summary: String get() = "《$title》\n$identity\n$tagText"
    }

    data class Match(
        val labels: List<String>,
        val difficultyLabel: String,
        val sourceLabel: String,
        val style: ChartStyle?,
        val configurations: List<String>
    ) {
        val hasVisibleTags: Boolean get() = style != null || configurations.isNotEmpty()

        /** Keep the badge order and the spoken order identical, without exposing raw calibration labels. */
        val displayTags: List<String> get() = (listOfNotNull(style?.title) + configurations).distinct()

        val accessibilityLabel: String
            get() {
                if (!hasVisibleTags) return ""
                return "$difficultyLabel 谱面标签，${displayTags.joinToString("、")}"
            }
    }

    @Serializable
    private data class Pack(
        val version: Int,
        val terms: Map<String, String>,
        val charts: List<Entry>,
        val trials: List<TrialEvidence> = emptyList()
    )

    /** A separately measured MASTER sample. A missing public tag is never evidence of ease. */
    @Serializable
    data class TrialEvidence(
        val id: Int,
        val type: String,
        val title: String,
        val level: String,
        val notes: List<Int>,
        val heads: Int,
        val inserted: Int,
        val peak: Int
    ) {
        internal val isValid: Boolean
            get() = id > 0 && level in setOf("11", "11+", "12") &&
                ((type == MaimaiConstants.CHART_TYPE_SD && notes.size == 4) ||
                    (type == MaimaiConstants.CHART_TYPE_DX && notes.size == 5)) &&
                heads >= 8 && inserted >= 0 && inserted * 100L <= heads * 8L && peak in 1..18
    }

    @Serializable
    private data class Entry(
        val id: Int,
        val type: String,
        val index: Int,
        val title: String,
        val level: String,
        val notes: List<Int>,
        val tags: List<String>,
        val reference: Boolean? = null
    )

    private data class Item(val entry: Entry, val match: Match)

    fun trial(song: SongData): TrialEvidence? {
        if (song.isUtage || song.isDisabled == true) return null
        val trial = trials[song.numericId] ?: return null
        return trial.takeIf {
            it.type == song.type && it.title == song.title && it.level == song.level.getOrNull(3) &&
                it.notes == song.charts.getOrNull(3)?.notes
        }
    }

    /** Check the unfiltered score before a mismatched edition can be mistaken for an empty slot. */
    fun lookup(song: SongData, index: Int, rawRecord: ProberRecord?, conflict: Boolean): Match? =
        if (conflict) null else lookup(song, index, expectedType = rawRecord?.type)

    /** Feedback is available on valid charts outside the tag pack's coverage, too. */
    fun detail(song: SongData, index: Int, rawRecord: ProberRecord?, conflict: Boolean): Detail? {
        if (conflict || !song.isStandardChart(index, requiresConstant = false)) return null
        val level = song.level.getOrNull(index) ?: return null
        if (level == "ALL" || level !in MaimaiConstants.allLevels) return null
        if (rawRecord != null &&
            (rawRecord.isUtage || rawRecord.songId != song.numericId || rawRecord.levelIndex != index || rawRecord.type != song.type)
        ) return null
        val match = lookup(song, index, expectedType = rawRecord?.type)
        val difficulty = DifficultyType.from(song.basicInfo.genre, index).shortName
        val chart = "$difficulty $level"
        return Detail(song.title, "${song.type} $chart（ID ${song.numericId}）", match?.style,
            match?.displayTags.orEmpty(), match?.accessibilityLabel.orEmpty().ifEmpty { "$chart 谱面标签，暂无标签" })
    }

    fun lookup(song: SongData?, index: Int, expectedType: String? = null): Match? {
        if (items.isEmpty() || song == null || !song.isStandardChart(index)) return null
        val item = items[song.numericId to index] ?: return null
        val entry = item.entry
        if (song.ds[index] !in levels.getValue(entry.level) ||
            (expectedType != null && expectedType != song.type) ||
            entry.type != song.type || entry.title != song.title ||
            song.level.getOrNull(index) != entry.level ||
            song.charts.getOrNull(index)?.notes != entry.notes
        ) return null
        return item.match
    }

    companion object {
        val empty = ChartTagIndex(emptyMap())
        // v1 stores a level, not an exact constant. Check the corresponding catalog band.
        private val levels = mapOf(
            "11" to 11.0..<11.6, "11+" to 11.6..<12.0, "12" to 12.0..<12.6, "12+" to 12.6..<13.0,
            "13" to 13.0..<13.6, "13+" to 13.6..<14.0, "14" to 14.0..<14.6
        )
        private val difficulties = mapOf(2 to "红", 3 to "紫", 4 to "白")
        private val json = Json { ignoreUnknownKeys = true }

        private val hits = setOf(
            "交互", "长交互", "轴交互", "三角交互", "纵连", "子弹", "散点", "连续双押", "单双押"
        )
        private val sweeps = setOf("扫键", "转圈", "单侧扫", "往返扫", "双押接扫", "如龙")
        private val slides = setOf("错位", "穿心", "一笔画")
        private val touches = setOf("触屏扫", "触屏散点", "发牌")
        // Keep unreviewed terms and broad tendencies in labels only.
        private val publicConfigurations = hits + sweeps + slides + touches + setOf(
            "定拍", "跳拍", "大位移", "爆发", "绝赞段"
        )

        // Configuration tags and separately measured trial charts have a wider scope than styles.
        private val styleLevels = setOf("11+", "12", "12+", "13", "13+")

        private fun classify(entry: Entry, labels: Set<String>, total: Long): ChartStyle? {
            if (entry.index != DifficultyType.MASTER.rawValue || entry.level !in styleLevels) return null
            val tap = entry.notes[0].toLong()
            val slide = entry.notes[2].toLong()
            val touch = if (entry.notes.size == 5) entry.notes[3].toLong() else 0L
            val key = "键盘" in labels
            val star = "星星" in labels
            if (star && (key || slide == 0L)) return null

            val hitCount = labels.count { it in hits }
            val sweep = labels.any { it in sweeps }
            val hasKeys = key || hitCount > 0 || sweep
            val tapHeavy = tap * 5 >= total * 3
            // The v1 keyboard 90th percentile and star 10th percentile are both near 10% slides.
            // A few isolated slides cannot establish a sustained focus, even at a high percentage.
            val slideFocus = slide >= 8 && labels.any { it in slides } && (entry.reference == true || slide * 10 >= total)
            val touchFocus = touch * 10 >= total && labels.any { it in touches }
            if (hasKeys && tapHeavy && (touchFocus || slideFocus || (star && hitCount > 0 && sweep))) {
                return ChartStyle.MIXED
            }
            if (star || slideFocus) return ChartStyle.STARS

            // Reviewed stamina charts can be demanding even with many slides.
            if (entry.reference == true && "底力" in labels && (hitCount > 0 || sweep)) return ChartStyle.STAMINA
            if (!hasKeys || slide * 10 > total || !tapHeavy) return null
            val load = "底力" in labels || "体力" in labels
            val strain = "长交互" in labels || "大位移" in labels || "爆发" in labels
            // Without an explicit load tag, require an upper-decile tap count as well as a taxing pattern.
            if ((load && (tap >= 600 || strain)) || (strain && tap >= 700)) return ChartStyle.STAMINA
            if (key || hitCount > 1 || (hitCount > 0 && (sweep || load || strain))) return ChartStyle.KEYBOARD
            return null
        }

        fun decode(text: String): ChartTagIndex {
            val pack = json.decodeFromString<Pack>(text)
            if (pack.version != 1) return empty
            val trials = mutableMapOf<Int, TrialEvidence>()
            val trialIDs = mutableSetOf<Int>()
            for (trial in pack.trials) {
                if (!trialIDs.add(trial.id)) trials.remove(trial.id)
                else if (trial.isValid) trials[trial.id] = trial
            }
            val seen = mutableSetOf<Pair<Int, Int>>()
            val items = mutableMapOf<Pair<Int, Int>, Item>()
            for (entry in pack.charts) {
                val key = entry.id to entry.index
                // Ambiguous slots are hidden regardless of row order.
                if (!seen.add(key)) {
                    items.remove(key)
                    if (entry.index == 3) trials.remove(entry.id)
                    continue
                }
                val difficulty = difficulties[entry.index] ?: continue
                val noteCount = when (entry.type) {
                    MaimaiConstants.CHART_TYPE_SD -> 4
                    MaimaiConstants.CHART_TYPE_DX -> 5
                    else -> continue
                }
                if (entry.id <= 0 || entry.level !in levels || entry.notes.size != noteCount ||
                    entry.tags.size !in 1..3
                ) continue
                val total = entry.notes.sumOf(Int::toLong)
                if (entry.notes.any { it < 0 } || total !in 1L..(Int.MAX_VALUE / 3).toLong()) continue
                val labels = entry.tags.mapNotNull(pack.terms::get)
                val uniqueLabels = labels.toSet()
                if (uniqueLabels.size != entry.tags.size || labels.any { it.isBlank() }) continue
                items[key] = Item(entry, Match(
                    labels = labels,
                    difficultyLabel = "$difficulty ${entry.level}",
                    sourceLabel = if (entry.reference == true) "参考谱例" else "自动识别",
                    style = classify(entry, uniqueLabels, total),
                    configurations = labels.filter { it in publicConfigurations }
                ))
            }
            return ChartTagIndex(items, trials)
        }
    }
}
