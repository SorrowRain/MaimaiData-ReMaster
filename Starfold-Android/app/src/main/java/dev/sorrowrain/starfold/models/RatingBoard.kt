package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.LevelCheckDSBucket
import dev.sorrowrain.starfold.services.RecommendTarget
import dev.sorrowrain.starfold.services.ScoreRecommender
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** Bookmarks are never retargeted by title or by a shared jacket. */
@Serializable
data class ChartRef(val songID: String, val type: String, val index: Int, val title: String) {
    constructor(song: SongData, index: Int) : this(song.id, song.type, index, song.title)

    internal val legacySlot: String? get() = songID.toIntOrNull()?.let { ScoreRecommender.chartPlanKey(it, index) }

    fun resolve(input: RatingInput): SongData? {
        if (!input.catalogReady || index !in 0..4) return null
        val match = songID.toIntOrNull()?.let { input.songsById[it] }
            ?: input.songs.firstOrNull { it.id == songID } ?: return null
        return match.takeIf {
            it.id == songID && it.type == type && it.title == title &&
                it.isStandardChart(index, requiresConstant = false)
        }
    }
}

/** Only the choice is durable. All thresholds, gaps and gains come from the live snapshot. */
sealed class PlayIntent {
    data class Goal(val mode: CheckDisplayMode) : PlayIntent()
    data class Dx(val stars: Int) : PlayIntent()
    data class Grade(val label: String) : PlayIntent()
    data class PushGrade(val label: String) : PlayIntent()
    data object Practice : PlayIntent()

    internal val token: String get() = when (this) {
        is Goal -> "goal:${mode.title}"
        is Dx -> "dx:$stars"
        is Grade -> "grade:$label"
        is PushGrade -> "pushGrade:$label"
        Practice -> "practice"
    }

    companion object {
        fun goal(mode: CheckDisplayMode): PlayIntent = Goal(mode)
        fun dx(stars: Int): PlayIntent = Dx(stars)
        fun grade(label: String): PlayIntent = Grade(label)
        fun pushGrade(label: String): PlayIntent = PushGrade(label)
        val practice: PlayIntent get() = Practice

        internal val supported: Map<String, PlayIntent> by lazy {
            val choices = listOf(Practice, Dx(4), Dx(5), PushGrade(CheckDisplayMode.AP.title),
                Grade(RecommendTarget.SSS.label), Grade(RecommendTarget.SSSP.label)) +
                CheckDisplayMode.entries.map { Goal(it) } + ScoreRecommender.gainTiers.map { PushGrade(it.label) }
            choices.associateBy { it.token }
        }
    }
}

/** Ordered by explicit selection. A legacy pin with no chart is never silently discarded. */
@Serializable(with = PlayQueue.Serializer::class)
data class PlayQueue(
    val charts: List<ChartRef> = emptyList(),
    val unresolved: Set<String> = emptySet(),
    private val intents: Map<ChartRef, PlayIntent> = emptyMap()
) {
    object Serializer : KSerializer<PlayQueue> {
        @Serializable
        private data class Snapshot(
            val charts: List<ChartRef> = emptyList(), val unresolved: Set<String> = emptySet(),
            val intents: JsonElement? = null
        )

        @Serializable
        private data class SavedIntent(val chart: ChartRef, val intent: String)

        private val json = Json { ignoreUnknownKeys = true }
        override val descriptor = Snapshot.serializer().descriptor

        override fun serialize(encoder: Encoder, value: PlayQueue) {
            val stored = value.charts.mapNotNull { chart ->
                value.intent(chart)?.let { SavedIntent(chart, it.token) }
            }
            val annotations = if (stored.isEmpty()) null else json.encodeToJsonElement(stored)
            encoder.encodeSerializableValue(Snapshot.serializer(), Snapshot(value.charts, value.unresolved, annotations))
        }

        override fun deserialize(decoder: Decoder): PlayQueue {
            val snapshot = decoder.decodeSerializableValue(Snapshot.serializer())
            val saved = snapshot.charts.toSet()
            val intents = mutableMapOf<ChartRef, PlayIntent>()
            // Each optional annotation fails independently. Unknown targets never erase the queue.
            for (element in (snapshot.intents as? JsonArray).orEmpty()) {
                if (element !is JsonObject) continue
                val item = try {
                    json.decodeFromJsonElement<SavedIntent>(element)
                } catch (_: IllegalArgumentException) {
                    continue
                }
                if (item.chart !in saved || item.chart in intents) continue
                intents[item.chart] = PlayIntent.supported[item.intent] ?: continue
            }
            return PlayQueue(saved.toList(), snapshot.unresolved, intents)
        }
    }

    fun intent(chart: ChartRef): PlayIntent? = intents[chart]
    val isEmpty: Boolean get() = charts.isEmpty() && unresolved.isEmpty()
    val count: Int get() = charts.size + unresolved.size

    fun setting(selected: Boolean, chart: ChartRef, intent: PlayIntent? = null): PlayQueue {
        val keys = chart.legacySlot?.let { unresolved - it } ?: unresolved
        if (!selected) {
            return copy(charts = charts.filterNot { it == chart }, unresolved = keys, intents = intents - chart)
        }
        if (chart in charts) return copy(unresolved = keys)
        val target = intent?.let { PlayIntent.supported[it.token] }
        return copy(charts = listOf(chart) + charts, unresolved = keys,
            intents = if (target == null) intents - chart else intents + (chart to target))
    }

    fun removingUnresolved(key: String) = copy(unresolved = unresolved - key)

    fun merging(other: PlayQueue) = PlayQueue(
        (charts + other.charts).distinct(), unresolved, other.intents + intents
    ).binding(other.unresolved, emptyMap())

    fun binding(keys: Set<String>, songsById: Map<Int, SongData>): PlayQueue {
        // An exact bookmark supersedes the old numeric slot even before the catalog is available.
        if (unresolved.isEmpty() && keys.isEmpty()) return this
        val pending = (unresolved + keys) - charts.mapNotNull { it.legacySlot }.toSet()
        if (pending.isEmpty() || songsById.isEmpty()) return copy(unresolved = pending)
        val seen = charts.toMutableSet()
        val missing = mutableSetOf<String>()
        val resolved = pending.sorted().mapNotNull { key ->
            val ref = ScoreRecommender.legacyChart(key, songsById)
            if (ref == null) missing += key
            ref?.takeIf { seen.add(it) }
        }
        return copy(charts = charts + resolved, unresolved = missing)
    }
}

/** Only explicit choices persist. Scores, artwork and computed progress stay in the store. */
@Serializable
data class RatingBoard(
    val checklists: List<ChecklistGoal> = emptyList(),
    val practice: PracticeQuery? = null,
    val next: ChartRef? = null,
    // Previous demos saved one selection for the entire board.
    private val selectedID: String? = null,
    private val selectedIDs: Map<RatingWidgetKind, String> = emptyMap(),
    val dashboard: RatingWidgetLayout? = null,
    private val playQueue: PlayQueue? = null
) {
    // Compare what the page shows, so a default layout never blocks empty-board pruning.
    override fun equals(other: Any?): Boolean = this === other || (other is RatingBoard &&
        checklists == other.checklists && practice == other.practice &&
        next == other.next && playQueue == other.playQueue &&
        selectedID == other.selectedID && selectedIDs == other.selectedIDs &&
        layout == other.layout)

    override fun hashCode(): Int =
        java.util.Objects.hash(checklists, practice, next, playQueue, selectedID, selectedIDs, layout)
    val waiting: PlayQueue get() = playQueue ?: PlayQueue(listOfNotNull(next))
    fun withWaiting(queue: PlayQueue) = copy(next = null, playQueue = queue.takeUnless { it.isEmpty })

    val layout get() = dashboard ?: RatingWidgetLayout.standard

    fun withLayout(value: RatingWidgetLayout) = copy(dashboard = value.takeUnless { it == RatingWidgetLayout.standard })


    val selections: Map<RatingWidgetKind, String> get() {
        val legacy = checklists.firstOrNull { it.id == selectedID } ?: return selectedIDs
        return if (legacy.widget in selectedIDs) selectedIDs else selectedIDs + (legacy.widget to legacy.id)
    }

    fun selecting(id: String): RatingBoard {
        val goal = checklists.firstOrNull { it.id == id } ?: return this
        return copy(selectedID = null, selectedIDs = selections + (goal.widget to id))
    }

    fun removingChecklist(goal: ChecklistGoal): RatingBoard {
        val pages = selections
        return copy(checklists = checklists - goal, selectedID = null,
            selectedIDs = if (pages[goal.widget] == goal.id) pages - goal.widget else pages)
    }
}

internal val ChecklistGoal.widget get() = if (isPlate) RatingWidgetKind.PLATE else RatingWidgetKind.LEVEL

/** A read-only snapshot for background work. Use the same cached Best50 as the Rating page. */
class RatingInput(
    val songs: List<SongData> = emptyList(),
    val songsById: Map<Int, SongData> = emptyMap(),
    val recordsByKey: Map<String, ProberRecord> = emptyMap(),
    val previousRecords: Map<String, ProberRecord>? = null,
    val region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
    val levelBuckets: Map<String, List<LevelCheckDSBucket>> = emptyMap(),
    val scopes: List<PlateCheckScope> = emptyList(),
    val best50: Best50Summary = Best50Summary(emptyList(), emptyList()),
    val tags: ChartTagIndex = ChartTagIndex.empty,
    val excluded: Set<String> = emptySet(),
    val hasScores: Boolean = false,
    val catalogReady: Boolean = true,
    val isQuickSync: Boolean = false,
    val comparisonRevision: Int? = null,
    val queued: Set<ChartRef> = emptySet()
) {
    fun record(song: SongData, index: Int): ProberRecord? {
        if (!hasScores || !catalogReady || !song.isStandardChart(index, requiresConstant = false)) return null
        return recordsByKey["${song.numericId}_$index"]?.takeIf {
            it.songId == song.numericId && it.levelIndex == index && it.type == song.type
        }
    }
}
