package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartDiffStat
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.ChartStatEntry
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingCalculator
import dev.sorrowrain.starfold.models.ResolvedChart
import dev.sorrowrain.starfold.models.SongData
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/// Which half of Best 50 a recommendation pushes against.
enum class RecommendBucket(val title: String, val expectedCount: Int) {
    B35("旧版本 B35", 35),
    B15("现行版本 B15", 15);

    fun records(summary: Best50Summary): List<ProberRecord> = when (this) {
        B35 -> summary.b35
        B15 -> summary.b15
    }
}

/// Achievement target a recommended chart should be pushed to.
enum class RecommendTarget(val achievement: Double) {
    SSSP(100.5),
    SSS(100.0),
    SSP(99.5);

    val label: String
        get() = when (this) {
            SSSP -> "SSS+"
            SSS -> "SSS"
            SSP -> "SS+"
        }

    val percentText: String
        get() = String.format(Locale.US, "%.1f%%", achievement)

    /// Rank-bucket index in the 14-bucket Diving-Fish distribution
    /// (SS+ = 11, SSS = 12, SSS+ = 13).
    val rankBucketIndex: Int
        get() = when (this) {
            SSP -> 11
            SSS -> 12
            SSSP -> 13
        }
}

/// Play-state filter for the recommendation list.
enum class RecommendPlayFilter(val title: String) {
    ALL("全部"),
    UNPLAYED("未游玩"),
    PLAYED("已游玩")
}

/// Per-chart pushing plan: pinned to the wishlist (red list), excluded
/// from recommendations (black list), or neither. Pinned and excluded
/// are mutually exclusive for a given chart.
enum class RecommendPlanStatus {
    NONE,
    PINNED,
    EXCLUDED;

    // An existing mark is always removable. Exclusions also apply to practice and near-miss lists.
    fun canTogglePin(conflict: Boolean, hasScores: Boolean, pushable: Boolean): Boolean =
        this == PINNED || (!conflict && (!hasScores || pushable))

    fun canToggleExclusion(conflict: Boolean): Boolean = this == EXCLUDED || !conflict

    // Discovery only adds exclusions. A repeated tap has no write or toast.
    val exclusionChange: RecommendPlanStatus? get() = EXCLUDED.takeUnless { this == it }
}

/// Tier band of a recommendation score, from easiest to push to most challenging.
enum class RecommendTier(val tierValue: Int, val subtitle: String) {
    TIER1(1, "优先推荐"),
    TIER2(2, "常规推荐"),
    TIER3(3, "备选");

    val title: String get() = "Tier $tierValue"
}

/// One scored recommendation row, driven purely by objective Diving-Fish
/// statistics (fit constant, pass-rate distribution, sample size, spread).
data class ScoreRecommendation(
    val song: SongData,
    val difficulty: DifficultyType,
    val difficultyIndex: Int,
    val ds: Double,
    val projectedRa: Int,
    val baselineRa: Int,
    val deltaRa: Int,
    val record: ProberRecord?,
    // Objective Diving-Fish indicators used for ranking & unit test diagnostics.
    val fitDiff: Double?,
    /// Fraction of plays on this chart reaching the current target rank.
    val targetPassRate: Double?,
    /// Whole-server pass rate for this chart's big level at the target rank.
    val levelBaselinePassRate: Double?,
    val sampleCount: Int?,
    val stdDev: Double?,
    // Scoring breakdown (total 100: 50 + 30 + 12 + 8).
    val score: Double,
    val fitScore: Double,
    val excessPassScore: Double,
    val stabilityScore: Double,
    val progressBonus: Double,
    /// Pyramid tier (20% / 30% / 50%) assigned after sorting and
    /// truncation in `recommend(...)`; `var` so the ranked slices can
    /// be stamped in place before returning.
    var tier: RecommendTier
) {
    val id: String get() = "${song.id}_$difficultyIndex"
    val currentAchievement: Double? get() = record?.achievements
}

/// One wishlist (pinned) chart resolved against the current bucket, for
/// rendering the wishlist card. `isReachedTarget` charts sink to the end
/// and are badged 已达标 instead of showing a (meaningless) Ra gain.
data class PinnedChartEntry(
    val song: SongData,
    val difficulty: DifficultyType,
    val difficultyIndex: Int,
    val ds: Double,
    val record: ProberRecord?,
    val projectedRa: Int,
    val baselineRa: Int,
    val deltaRa: Int,
    val isReachedTarget: Boolean,
    val isInBucket: Boolean,
    val hasScoreConflict: Boolean
) {
    val id: String get() = "${song.id}_$difficultyIndex"
    val currentAchievement: Double? get() = record?.achievements
}

/** One S...SSS+ milestone that would raise the player's Best 50 total. */
data class RatingGainTier(
    val rate: String,
    val label: String,
    val achiTenThousandths: Int,
    val projectedRating: Int,
    val gain: Int
)

/** Rating push potential of a single chart. [tiers] only holds positive gains, lowest tier first. */
data class ChartRatingGain(
    val chart: ResolvedChart,
    val record: ProberRecord?,
    val baselineRating: Int,
    val tiers: List<RatingGainTier>,
    val hasScoreConflict: Boolean
) {
    val isPushable: Boolean get() = tiers.isNotEmpty()
    val maxGain: Int get() = tiers.maxOfOrNull { it.gain } ?: 0
}

/** Rating push potential of a whole song within its Best 50 bucket. */
data class PushPotential(
    val bucket: RecommendBucket,
    val filledCount: Int,
    /** Lowest rating in a full bucket; 0 while the bucket still has free slots. */
    val floorRating: Int,
    /** Every plan-eligible chart, gentlest constant first. */
    val charts: List<ChartRatingGain>
) {
    val isBucketFull: Boolean get() = filledCount >= bucket.expectedCount
    val pushable: List<ChartRatingGain> get() = charts.filter { it.isPushable }
    val maxGain: Int get() = charts.maxOfOrNull { it.maxGain } ?: 0
    val recommendedChartIndex: Int? get() = pushable.firstOrNull()?.chart?.index
}

/** Rows follow the difficulty selector, independent of the order used to recommend a chart. */
internal data class SongRatingComparison(
    val rows: List<Row>,
    val recommendedChartIndex: Int?,
    val tierRows: List<RatingCalculator.TierRow>,
    val showB50: Boolean
) {
    data class Row(
        val chart: ResolvedChart,
        val record: ProberRecord?,
        val eligible: Boolean,
        val conflict: Boolean,
        val tiers: List<RatingGainTier>,
        val apOnlyGain: Int?
    ) {
        val queueIntent: PlayIntent get() = when {
            tiers.isNotEmpty() -> PlayIntent.pushGrade(tiers.first().label)
            apOnlyGain != null -> PlayIntent.pushGrade(CheckDisplayMode.AP.title)
            else -> PlayIntent.practice
        }
    }
}

/**
 * Pure-function score-pushing recommender based solely on objective
 * Diving-Fish data. A full bucket is hard-locked to a steady
 * `+1 ... +5` Ra gain, so an over-level chart can never be recommended
 * just because it would add many points; an unfilled bucket instead caps
 * charts at the median constant of the player's played charts.
 */
object ScoreRecommender {

    /// Stable plan key for one chart (`"${songId}_${difficultyIndex}"`),
    /// also used as the record lookup key shape throughout the app.
    fun chartPlanKey(songId: Int, difficultyIndex: Int): String =
        "${songId}_$difficultyIndex"

    // The index key omits SD/DX. A conflicting record cannot be treated as unplayed.
    private fun mismatches(record: ProberRecord, song: SongData, index: Int): Boolean =
        record.isUtage || record.songId != song.numericId || record.levelIndex != index || record.type != song.type

    fun hasScoreConflict(song: SongData, index: Int, recordsByKey: Map<String, ProberRecord>, best50: Best50Summary): Boolean {
        if (song.isUtage || song.numericId <= 0) return false
        val key = chartPlanKey(song.numericId, index)
        if (recordsByKey[key]?.let { mismatches(it, song, index) } == true) return true
        val bucket = if (song.basicInfo.isNew) RecommendBucket.B15 else RecommendBucket.B35
        return bucket.records(best50).any {
            it.songId == song.numericId && it.levelIndex == index && mismatches(it, song, index)
        }
    }

    /** Individual gains may replace the same floor entry. Report progress instead of summing them. */
    fun planSummary(entries: List<PinnedChartEntry>, hasScores: Boolean): String =
        if (hasScores) "共 ${entries.size} 张 · 已达标 ${entries.count { it.isReachedTarget }} 张"
        else "同步成绩后显示加分空间"

    /**
     * Pyramid tier for a ranked recommendation list: the top 20%
     * form Tier 1, the next 30% Tier 2, and the remaining 50%
     * Tier 3, guarded by low-score floors so a hard chart is never
     * forced into Tier 1 (`score >= 60` required) or Tier 2
     * (`score >= 45` required). With 30 high-scoring entries this
     * yields exactly 6 Tier 1 / 9 Tier 2 / 15 Tier 3.
     */
    fun tier(forRank: Int, totalCount: Int, score: Double): RecommendTier {
        if (totalCount <= 0) return RecommendTier.TIER3
        val t1Limit = maxOf(1, (totalCount.toDouble() * 0.20).roundToInt())
        val t2Limit = maxOf(t1Limit, (totalCount.toDouble() * 0.50).roundToInt())
        if (forRank < t1Limit && score >= 60.0) return RecommendTier.TIER1
        if (forRank < t2Limit && score >= 45.0) return RecommendTier.TIER2
        return RecommendTier.TIER3
    }

    /// Non-empty tier groups in strict Tier 1 -> Tier 2 -> Tier 3 order.
    fun groupedByTier(
        items: List<ScoreRecommendation>
    ): List<Pair<RecommendTier, List<ScoreRecommendation>>> =
        RecommendTier.entries.mapNotNull { tier ->
            val group = items.filter { it.tier == tier }
            if (group.isEmpty()) null else tier to group
        }

    /// Picks a humane default target from the player's B50 average:
    /// average < 99.7% -> SS+, < 100.25% -> SSS, otherwise SSS+.
    fun defaultTarget(summary: Best50Summary): RecommendTarget {
        val all = summary.b35 + summary.b15
        if (all.isEmpty()) return RecommendTarget.SSP
        val average = all.sumOf { it.achievements } / all.size.toDouble()
        if (average < 99.7) return RecommendTarget.SSP
        if (average < 100.25) return RecommendTarget.SSS
        return RecommendTarget.SSSP
    }

    fun recommend(
        songs: List<SongData>,
        records: List<ProberRecord>,
        best50: Best50Summary,
        chartStats: Map<Int, List<ChartStatEntry>>,
        diffStats: Map<String, ChartDiffStat> = emptyMap(),
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget,
        minDeltaRa: Int = 1,
        maxDeltaRa: Int = 5,
        playFilter: RecommendPlayFilter = RecommendPlayFilter.ALL,
        excludedKeys: Set<String> = emptySet(),
        limit: Int = 30
    ): List<ScoreRecommendation> = recommend(
        songs = songs,
        recordsByKey = indexRecordsByKey(records),
        best50 = best50,
        chartStats = chartStats,
        diffStats = diffStats,
        region = region,
        bucket = bucket,
        targetAchievement = targetAchievement,
        minDeltaRa = minDeltaRa,
        maxDeltaRa = maxDeltaRa,
        playFilter = playFilter,
        excludedKeys = excludedKeys,
        limit = limit
    )

    fun recommend(
        songs: List<SongData>,
        recordsByKey: Map<String, ProberRecord>,
        best50: Best50Summary,
        chartStats: Map<Int, List<ChartStatEntry>>,
        diffStats: Map<String, ChartDiffStat> = emptyMap(),
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget,
        minDeltaRa: Int = 1,
        maxDeltaRa: Int = 5,
        playFilter: RecommendPlayFilter = RecommendPlayFilter.ALL,
        excludedKeys: Set<String> = emptySet(),
        limit: Int = 30,
        catalogIndex: Map<Int, SongData>? = null
    ): List<ScoreRecommendation> {
        if (limit <= 0) return emptyList()

        val songsById = catalogIndex ?: indexSongsById(songs)
        val bucketCtx = makeBucketContext(bucket, best50)
        val bucketRecords = bucketCtx.records
        val isBucketFull = bucketCtx.isFull

        fun resolvedDs(record: ProberRecord): Double? {
            if (record.isUtage) return null
            val song = songsById[record.songId]
            if (song != null) {
                if (mismatches(record, song, record.levelIndex)) return null
                val idx = song.chartArrayIndex(record.levelIndex)
                if (idx != null && idx in song.ds.indices && song.ds[idx] > 0.0) {
                    return song.ds[idx]
                }
            }
            return record.ds.takeIf { it > 0.0 }
        }

        // Median constant: current bucket first, then the whole B50, then
        // every played chart (10.5 when nothing has been played yet).
        var medianDsList = bucketRecords.mapNotNull(::resolvedDs)
        if (medianDsList.isEmpty()) {
            medianDsList = (best50.b35 + best50.b15).mapNotNull(::resolvedDs)
        }
        if (medianDsList.isEmpty()) {
            medianDsList = recordsByKey.mapNotNull { (key, record) ->
                if (key == chartPlanKey(record.songId, record.levelIndex)) resolvedDs(record) else null
            }
        }
        val medianDs = medianOf(medianDsList) ?: 10.5

        val allowedDifficulties: Set<DifficultyType> = if (medianDs < 10.0) {
            setOf(DifficultyType.ADVANCED, DifficultyType.EXPERT, DifficultyType.MASTER, DifficultyType.REMASTER)
        } else {
            setOf(DifficultyType.EXPERT, DifficultyType.MASTER, DifficultyType.REMASTER)
        }

        // Unfilled buckets cannot use a `deltaRa <= 5` lock (any chart adds
        // hundreds over a zero floor), so cap by the median constant band.
        val unfilledCap = minOf(15.0, medianDs + 0.5)

        val results = mutableListOf<ScoreRecommendation>()

        for (song in songs) {
            if (song.isUtage || song.isDisabled == true || song.numericId <= 0 ||
                song.basicInfo.isNew != (bucket == RecommendBucket.B15)
            ) {
                continue
            }

            for (chart in song.resolvedCharts) {
                if (chart.difficulty !in allowedDifficulties || chart.ds <= 0.0) continue
                if (!isBucketFull && chart.ds > unfilledCap) continue

                val difficultyIndex = chart.index
                val recordKey = "${song.numericId}_$difficultyIndex"
                // Black-listed charts are dropped before the `limit`
                // truncation, so excluded entries are refilled by the
                // next candidates and the list never shrinks.
                if (chartPlanKey(song.numericId, difficultyIndex) in excludedKeys) continue
                val record = recordsByKey[recordKey]
                if (bucketCtx.conflicts(recordKey, song, difficultyIndex, record)) continue

                when (playFilter) {
                    RecommendPlayFilter.ALL -> Unit
                    RecommendPlayFilter.UNPLAYED -> if (record != null) continue
                    RecommendPlayFilter.PLAYED -> if (record == null) continue
                }

                if (record != null && record.achievements >= targetAchievement.achievement) continue

                val projectedRa = RatingCalculator.singleSongRating(
                    ds = chart.ds,
                    achievement = targetAchievement.achievement,
                    isAP = false,
                    apBonusEnabled = region.usesAPBonus
                )
                val baselineRa = bucketCtx.baseline(recordKey)
                val deltaRa = projectedRa - baselineRa

                if (isBucketFull) {
                    if (deltaRa < minDeltaRa || deltaRa > maxDeltaRa) continue
                } else {
                    if (deltaRa < maxOf(1, minDeltaRa)) continue
                }

                // Objective Diving-Fish statistics for this chart.
                val stat = chartStats[song.numericId]?.getOrNull(difficultyIndex)
                val hasEnoughSamples = stat?.cnt?.let { it >= 100.0 } ?: true
                val fitDiff = stat?.fitDiff
                val targetPassRate: Double? = if (hasEnoughSamples) {
                    stat?.passRate(targetAchievement.rankBucketIndex)
                } else {
                    null
                }
                val diffStatRate = diffStat(chart, diffStats)
                    ?.passRate(targetAchievement.rankBucketIndex)
                val baselineRate = diffStatRate ?: 0.45
                val levelBaselinePassRate: Double? = diffStatRate
                    ?: if (targetPassRate != null) 0.45 else null
                val sampleCount = stat?.cnt?.let { it.toInt() }
                val stdDev = stat?.stdDev

                // 1. Fit advantage at the same marked constant (0...50).
                val fitScore: Double = if (fitDiff != null && fitDiff > 0.0 && hasEnoughSamples) {
                    val gap = chart.ds - fitDiff
                    minOf(50.0, maxOf(0.0, 25.0 + gap * 45.0))
                } else {
                    20.0
                }

                // 2. Excess pass rate over the same-level server baseline
                // (0...30), so veteran absolute pass rates are levelled out.
                val excessPassScore: Double = if (targetPassRate != null) {
                    val excess = targetPassRate - baselineRate
                    minOf(30.0, maxOf(0.0, 15.0 + excess * 60.0))
                } else {
                    12.0
                }

                // 3. Stability & sample heat (0...12).
                var stabilityScore: Double = if (stdDev != null && stdDev > 0.0) {
                    minOf(8.0, maxOf(0.0, (2.6 - stdDev) * 4.0))
                } else {
                    4.0
                }
                stat?.cnt?.let { cnt ->
                    if (cnt >= 5000.0) {
                        stabilityScore += 4.0
                    } else if (cnt >= 1000.0) {
                        stabilityScore += 2.0
                    } else if (cnt >= 200.0) {
                        stabilityScore += 1.0
                    }
                }

                // 4. Gentle progress bonus (0...8) for charts already close
                // to the target, without dominating the objective scores.
                var progressBonus = 0.0
                if (record != null) {
                    val distance = targetAchievement.achievement - record.achievements
                    if (distance <= 1.0) {
                        progressBonus = 6.0
                    } else if (distance <= 2.0) {
                        progressBonus = 3.0
                    }
                }

                val score = fitScore + excessPassScore + stabilityScore + progressBonus

                results += ScoreRecommendation(
                    song = song,
                    difficulty = chart.difficulty,
                    difficultyIndex = difficultyIndex,
                    ds = chart.ds,
                    projectedRa = projectedRa,
                    baselineRa = baselineRa,
                    deltaRa = deltaRa,
                    record = record,
                    fitDiff = fitDiff,
                    targetPassRate = targetPassRate,
                    levelBaselinePassRate = levelBaselinePassRate,
                    sampleCount = sampleCount,
                    stdDev = stdDev,
                    score = score,
                    fitScore = fitScore,
                    excessPassScore = excessPassScore,
                    stabilityScore = stabilityScore,
                    progressBonus = progressBonus,
                    // Provisional tier: the pyramid tier is stamped
                    // onto the sorted, truncated slice below.
                    tier = RecommendTier.TIER3
                )
            }
        }

        results.sortWith { lhs, rhs ->
            when {
                lhs.score != rhs.score -> rhs.score.compareTo(lhs.score)
                lhs.ds != rhs.ds -> lhs.ds.compareTo(rhs.ds)
                lhs.deltaRa != rhs.deltaRa -> rhs.deltaRa.compareTo(lhs.deltaRa)
                lhs.song.numericId != rhs.song.numericId -> lhs.song.numericId.compareTo(rhs.song.numericId)
                else -> lhs.difficultyIndex.compareTo(rhs.difficultyIndex)
            }
        }
        val top = results.take(limit).toMutableList()
        for (index in top.indices) {
            top[index].tier = tier(index, top.size, top[index].score)
        }
        return top
    }

    /** Missing catalog data must never make every pin removable. Include both buckets and novice ADVANCED pins. */
    fun unavailableKeys(pinnedKeys: Set<String>, songsById: Map<Int, SongData>): Set<String> =
        if (songsById.isEmpty()) emptySet() else pinnedKeys.filterTo(mutableSetOf()) { pinnedSlot(it, songsById) == null }

    /** Upgrade a validated legacy pin without guessing the edition or substituting another difficulty. */
    internal fun legacyChart(key: String, songsById: Map<Int, SongData>): ChartRef? {
        val slot = pinnedSlot(key, songsById) ?: return null
        if (!slot.song.isStandardChart(slot.index, requiresConstant = false)) return null
        return ChartRef(slot.song, slot.index)
    }

    private data class PinnedSlot(val song: SongData, val index: Int, val ds: Double)

    private fun pinnedSlot(key: String, songsById: Map<Int, SongData>): PinnedSlot? {
        val parts = key.split("_")
        if (parts.size != 2) return null
        val songId = parts[0].toIntOrNull() ?: return null
        val index = parts[1].toIntOrNull() ?: return null
        if (songId <= 0 || index !in 0..4 || key != chartPlanKey(songId, index)) return null
        val song = songsById[songId] ?: return null
        if (song.numericId != songId || song.isUtage || song.isDisabled == true || index !in song.charts.indices) return null
        val ds = song.ds.getOrNull(index) ?: return null
        return if (ds.isFinite() && ds > 0.0) PinnedSlot(song, index, ds) else null
    }

    /**
     * Resolves wishlist (pinned) keys against the catalog for one bucket:
     * only charts whose `isNew` matches the bucket are returned, charts
     * already at the target sink to the end flagged `isReachedTarget`,
     * the rest sort by `deltaRa` descending then constant ascending.
     */
    fun resolvePinnedEntries(
        pinnedKeys: Set<String>,
        songs: List<SongData>,
        records: List<ProberRecord>,
        best50: Best50Summary,
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget
    ): List<PinnedChartEntry> {
        return resolvePinnedEntries(
            pinnedKeys, indexSongsById(songs), indexRecordsByKey(records), best50, region, bucket, targetAchievement
        )
    }

    fun resolvePinnedEntries(
        pinnedKeys: Set<String>,
        songsById: Map<Int, SongData>,
        recordsByKey: Map<String, ProberRecord>,
        best50: Best50Summary,
        region: MaimaiConstants.ServerRegion,
        bucket: RecommendBucket,
        targetAchievement: RecommendTarget
    ): List<PinnedChartEntry> {
        val bucketCtx = makeBucketContext(bucket, best50)

        val entries = mutableListOf<PinnedChartEntry>()
        for (key in pinnedKeys) {
            val (song, difficultyIndex, ds) = pinnedSlot(key, songsById) ?: continue
            if (song.basicInfo.isNew != (bucket == RecommendBucket.B15)) continue

            val raw = recordsByKey[key]
            val conflict = bucketCtx.conflicts(key, song, difficultyIndex, raw)
            val record = if (conflict) null else raw
            val isReachedTarget = (record?.achievements ?: -1.0) >= targetAchievement.achievement
            val projectedRa = if (conflict) 0 else RatingCalculator.singleSongRating(
                ds = ds,
                achievement = targetAchievement.achievement,
                isAP = false,
                apBonusEnabled = region.usesAPBonus
            )
            val isInBucket = !conflict && key in bucketCtx.projectedByKey
            val baselineRa = if (conflict) 0 else bucketCtx.baseline(key)

            entries += PinnedChartEntry(
                song = song,
                difficulty = DifficultyType.from(song.basicInfo.genre, difficultyIndex),
                difficultyIndex = difficultyIndex,
                ds = ds,
                record = record,
                projectedRa = projectedRa,
                baselineRa = baselineRa,
                deltaRa = projectedRa - baselineRa,
                isReachedTarget = isReachedTarget,
                isInBucket = isInBucket,
                hasScoreConflict = conflict
            )
        }

        entries.sortWith { lhs, rhs ->
            when {
                lhs.isReachedTarget != rhs.isReachedTarget -> if (!lhs.isReachedTarget) -1 else 1
                !lhs.isReachedTarget && lhs.deltaRa != rhs.deltaRa -> rhs.deltaRa.compareTo(lhs.deltaRa)
                lhs.ds != rhs.ds -> lhs.ds.compareTo(rhs.ds)
                lhs.song.numericId != rhs.song.numericId -> lhs.song.numericId.compareTo(rhs.song.numericId)
                else -> lhs.difficultyIndex.compareTo(rhs.difficultyIndex)
            }
        }
        return entries
    }

    /** An S...SSS+ milestone evaluated by [pushPotential]. */
    data class GainTierSpec(val rate: String, val label: String, val achiTenThousandths: Int)

    /**
     * S...SSS+ milestones evaluated by [pushPotential], lowest first. The AP
     * `+1` bonus is intentionally left to the Rating tab.
     */
    val gainTiers: List<GainTierSpec> = listOf(
        GainTierSpec("s", "S", 970_000),
        GainTierSpec("sp", "S+", 980_000),
        GainTierSpec("ss", "SS", 990_000),
        GainTierSpec("ssp", "SS+", 995_000),
        GainTierSpec("sss", "SSS", 1_000_000),
        GainTierSpec("sssp", "SSS+", 1_005_000)
    )

    /**
     * Expert / Master / Re:MASTER charts that can hold plan marks and be
     * evaluated for Rating gain. Empty for special charts, disabled songs and
     * songs without a numeric ID.
     */
    fun planEligibleCharts(song: SongData): List<ResolvedChart> {
        if (song.isUtage || song.isDisabled == true || song.numericId <= 0) return emptyList()
        val eligibleDifficulties: Set<DifficultyType> =
            setOf(DifficultyType.EXPERT, DifficultyType.MASTER, DifficultyType.REMASTER)
        return song.resolvedCharts.filter {
            it.ds.isFinite() && it.ds > 0.0 && it.difficulty in eligibleDifficulties
        }
    }

    /**
     * Single-chart rating that must be exceeded to raise the Best 50 total:
     * the chart's own bucket entry when it already counts, otherwise the
     * bucket floor (0 while the bucket still has free slots).
     */
    fun bucketBaselineRating(
        song: SongData,
        difficultyIndex: Int,
        best50: Best50Summary
    ): Int = baselineRecord(song, difficultyIndex, best50)?.computedRating ?: 0

    private fun baselineRecord(song: SongData, index: Int, best50: Best50Summary): ProberRecord? {
        val bucket = if (song.basicInfo.isNew) RecommendBucket.B15 else RecommendBucket.B35
        val rows = bucket.records(best50)
        if (song.numericId > 0) rows.firstOrNull { !mismatches(it, song, index) }?.let { return it }
        return if (rows.size >= bucket.expectedCount) rows.lastOrNull() else null
    }

    /** Practice and the queue can also target lower difficulties. They use the same
     * cached replacement cost and positive milestones as the song comparison. */
    fun chartGains(
        song: SongData, index: Int, achievement: Double?, best50: Best50Summary, limit: Int = Int.MAX_VALUE
    ): List<RatingGainTier> {
        if (!song.isStandardChart(index)) return emptyList()
        val entry = baselineRecord(song, index, best50)
        if (entry != null && !(entry.ds > 0.0 && entry.ds <= 15.9 && entry.achievements > 0.0 && entry.achievements <= 101.0)) {
            return emptyList()
        }
        return milestoneGains(song.ds[index], achievement, entry?.computedRating ?: 0, limit)
    }

    /** The baseline already reflects AP. A future grade alone does not promise AP. */
    private fun milestoneGains(
        ds: Double, achievement: Double?, baseline: Int, limit: Int = Int.MAX_VALUE
    ): List<RatingGainTier> {
        if (!(ds > 0.0 && ds <= 15.9) || limit <= 0) return emptyList()
        if (achievement != null && !(achievement >= 0.0 && achievement <= 101.0)) return emptyList()
        val current = ((achievement ?: 0.0) * 10_000).roundToInt()
        val tenths = (ds * 10).roundToInt()
        return buildList {
            for (tier in gainTiers) {
                if (tier.achiTenThousandths <= current) continue
                val projected = RatingCalculator.achievementToRating(tenths, tier.achiTenThousandths)
                if (projected <= baseline) continue
                add(RatingGainTier(tier.rate, tier.label, tier.achiTenThousandths, projected, projected - baseline))
                if (size == limit) break
            }
        }
    }

    /**
     * Rating push potential of every plan-eligible chart on a song, ordered
     * from the gentlest constant up (Master > Re:MASTER > Expert on ties).
     * Each chart keeps only the tiers that would raise the Best 50 total;
     * charts without any such tier stay listed with empty `tiers`.
     * Baselines come from [best50], whose records are already re-projected
     * onto the active catalog. Returns `null` when no chart is eligible.
     */
    fun pushPotential(
        song: SongData,
        records: List<ProberRecord>,
        best50: Best50Summary
    ): PushPotential? {
        return pushPotential(song, indexRecordsByKey(records), best50)
    }

    fun pushPotential(
        song: SongData,
        recordsByKey: Map<String, ProberRecord>,
        best50: Best50Summary
    ): PushPotential? {
        val candidates = planEligibleCharts(song)
        if (candidates.isEmpty()) return null

        val bucket = if (song.basicInfo.isNew) RecommendBucket.B15 else RecommendBucket.B35
        val bucketCtx = makeBucketContext(bucket, best50)

        val charts = candidates.map { chart ->
            val key = chartPlanKey(song.numericId, chart.index)
            val raw = recordsByKey[key]
            if (bucketCtx.conflicts(key, song, chart.index, raw)) {
                return@map ChartRatingGain(chart, null, 0, emptyList(), hasScoreConflict = true)
            }
            val record = raw ?: bucketCtx.projectedByKey[key]?.firstOrNull()
            val baseline = bucketCtx.baseline(key)
            val tiers = milestoneGains(chart.ds, record?.achievements, baseline)
            ChartRatingGain(chart = chart, record = record, baselineRating = baseline, tiers = tiers, hasScoreConflict = false)
        }.sortedWith { lhs, rhs ->
            when {
                lhs.chart.ds != rhs.chart.ds -> lhs.chart.ds.compareTo(rhs.chart.ds)
                else -> difficultyTieBreakOrder(lhs.chart.difficulty)
                    .compareTo(difficultyTieBreakOrder(rhs.chart.difficulty))
            }
        }

        return PushPotential(
            bucket = bucket,
            filledCount = minOf(bucketCtx.records.size, bucket.expectedCount),
            floorRating = bucketCtx.floorRa,
            charts = charts
        )
    }

    /**
     * Evaluate the whole song even when the selected chart is ineligible or has a conflicting score.
     * A manual bookmark and a recommendation exclusion never hide a chart's actual gains.
     */
    internal fun detailComparison(
        song: SongData, selectedIndex: Int, recordsByKey: Map<String, ProberRecord>,
        best50: Best50Summary, hasScores: Boolean, includeAPBonus: Boolean,
        excludedKeys: Set<String> = emptySet(), markedIndices: Set<Int> = emptySet()
    ): SongRatingComparison {
        val potential = if (hasScores) pushPotential(song, recordsByKey, best50) else null
        val pushable = potential?.pushable.orEmpty()
        val preferred = pushable.firstOrNull { chartPlanKey(song.numericId, it.chart.index) !in excludedKeys }
        val unscoredCharts = if (hasScores) emptyList() else planEligibleCharts(song)
        var tierRows = emptyList<RatingCalculator.TierRow>()
        var showB50 = false
        val rows = mutableListOf<SongRatingComparison.Row>()
        for (chart in song.resolvedCharts.asReversed()) {
            val index = chart.index
            val key = chartPlanKey(song.numericId, index)
            val selected = index == selectedIndex
            val gain = potential?.charts?.firstOrNull { it.chart.index == index }
            val eligible = gain != null || unscoredCharts.any { it.index == index }
            val keep = selected || index in markedIndices || key in excludedKeys
            if (!eligible && !keep) continue
            val conflict = hasScores && (gain?.hasScoreConflict ?: hasScoreConflict(song, index, recordsByKey, best50))
            val scored = hasScores && !conflict && song.numericId > 0
            val record = if (scored) gain?.record ?: recordsByKey[key] else null
            val tiers = gain?.tiers.orEmpty().take(3)
            // Read the optional AP exception from the same table, without adding it to the grade ladder.
            val checkAP = includeAPBonus && scored && eligible && tiers.isEmpty()
            var apOnlyGain: Int? = null
            if ((selected || checkAP) && chart.ds.isFinite() && chart.ds > 0.0) {
                val baseline = if (scored) gain?.baselineRating ?: bucketBaselineRating(song, index, best50) else null
                val table = RatingCalculator.buildTierRows(
                    ds = chart.ds, currentAchievement = record?.achievements, currentIsAP = record?.isAllPerfect == true,
                    b50BaselineRating = baseline, includeAPBonusRow = includeAPBonus
                )
                if (selected) {
                    tierRows = table
                    showB50 = scored
                }
                if (checkAP) apOnlyGain = table.firstOrNull { it.isAPRow }?.b50Gain?.takeIf { it > 0 }
            }
            if (!keep && tiers.isEmpty() && apOnlyGain == null && hasScores) continue
            rows += SongRatingComparison.Row(chart, record, eligible, conflict, tiers, apOnlyGain)
        }
        return SongRatingComparison(rows, if (pushable.size > 1) preferred?.chart?.index else null, tierRows, showB50)
    }

    private fun difficultyTieBreakOrder(difficulty: DifficultyType): Int = when (difficulty) {
        DifficultyType.MASTER -> 0
        DifficultyType.REMASTER -> 1
        DifficultyType.EXPERT -> 2
        else -> 3
    }

    /**
     * Whole-server baseline for a chart's big level. Exact level
     * strings win first (`"14+"` resolves `diffStats["14+"]`, never
     * the plain `"14"` baseline, and `"14"` resolves `"14"`), then
     * the plus variant for plus-range charts, then the level without
     * `+` and finally the floored big level, so either upstream
     * keying style resolves without cross-contaminating `+` charts.
     */
    private fun diffStat(
        chart: ResolvedChart,
        diffStats: Map<String, ChartDiffStat>
    ): ChartDiffStat? {
        val floorKey = floor(chart.ds).toInt().toString()
        val level = chart.level.trim()
        val levelWithoutPlus = if (level.endsWith("+")) level.dropLast(1) else level
        val candidates = mutableListOf<String>()
        fun appendCandidate(key: String) {
            if (key.isEmpty() || key == "-" || key in candidates) return
            candidates += key
        }
        // Exact level first: "14+" must hit diffStats["14+"] and
        // "14" must hit diffStats["14"].
        appendCandidate(level)
        // Only plus-range charts (level carries `+`, or the constant
        // itself sits in the `+` half of the big level) may fall back
        // to the `"<floor>+"` key before the plain big level.
        if (level.endsWith("+") || chart.ds - floor(chart.ds) >= 0.5) {
            appendCandidate("$floorKey+")
        }
        appendCandidate(levelWithoutPlus)
        appendCandidate(floorKey)
        for (key in candidates) {
            diffStats[key]?.let { return it }
        }
        return null
    }

    private data class BucketContext(
        val records: List<ProberRecord>,
        val isFull: Boolean,
        val floorRa: Int,
        // Only the cached bucket has the active catalog constants and AP rule.
        val projectedByKey: Map<String, List<ProberRecord>>
    ) {
        fun conflicts(key: String, song: SongData, index: Int, raw: ProberRecord?): Boolean {
            if (raw != null && ScoreRecommender.mismatches(raw, song, index)) return true
            return projectedByKey[key]?.any { ScoreRecommender.mismatches(it, song, index) } == true
        }

        fun baseline(key: String): Int = projectedByKey[key]?.firstOrNull()?.computedRating ?: floorRa
    }

    private fun makeBucketContext(
        bucket: RecommendBucket,
        best50: Best50Summary
    ): BucketContext {
        val bucketRecords = bucket.records(best50)
        val isFull = bucketRecords.size >= bucket.expectedCount
        val floorRa = if (isFull) (bucketRecords.lastOrNull()?.computedRating ?: 0) else 0
        val projected = bucketRecords.groupBy { chartPlanKey(it.songId, it.levelIndex) }
        return BucketContext(bucketRecords, isFull, floorRa, projected)
    }

    private fun indexSongsById(songs: List<SongData>): Map<Int, SongData> {
        val result = LinkedHashMap<Int, SongData>()
        for (song in songs) {
            if (song.numericId > 0) result.putIfAbsent(song.numericId, song)
        }
        return result
    }

    private fun indexRecordsByKey(records: List<ProberRecord>): Map<String, ProberRecord> {
        val result = LinkedHashMap<String, ProberRecord>()
        // A mislabeled record at an ordinary slot is conflicting evidence, not an unplayed chart.
        for (record in records) {
            result.putIfAbsent(chartPlanKey(record.songId, record.levelIndex), record)
        }
        return result
    }

    private fun medianOf(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        } else {
            sorted[mid]
        }
    }
}
