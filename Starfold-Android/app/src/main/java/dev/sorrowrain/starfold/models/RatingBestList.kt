package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.RecommendBucket
import java.util.Locale

/** The total opens a nonempty list even for players with only current-version scores. */
internal val Best50Summary.initialBestPage: Int get() = if (b35.isEmpty() && b15.isNotEmpty()) 1 else 0

internal val ProberRecord.bestAchievementText: String get() = ArchiveDisplay.achievement(achievements)
internal val ProberRecord.bestConstantText: String get() = String.format(Locale.US, "%.1f", ds)

internal fun ProberRecord.bestRecordLabel(rank: Int?, group: String? = null, matched: Boolean): String =
    listOfNotNull(
        group, rank?.let { "第 $it 名" }, title, type, difficulty.shortName,
        "定数 $bestConstantText", "达成率 $bestAchievementText", "Rating $computedRating",
        rankAccessibilityLabel, fcAssetName?.let { fcAccessibilityLabel },
        fsAssetName?.let { fsAccessibilityLabel }, if (matched) null else "谱面待核对"
    ).joinToString("，")

/** Preserve the original order and rank even when a cached chart cannot be opened. */
internal class RatingBestList(summary: Best50Summary, bucket: RecommendBucket, songsById: Map<Int, SongData>) {
    class Entry(val rank: Int, val record: ProberRecord, val song: SongData?) {
        val accessibilityLabel get() = record.bestRecordLabel(rank, matched = song != null)
    }

    constructor(summary: Best50Summary, index: Int, songsById: Map<Int, SongData>) :
        this(summary, bucketFor(index), songsById)

    val entries = bucket.records(summary).mapIndexed { offset, record ->
        Entry(offset + 1, record, matchedSong(record, songsById))
    }

    companion object {
        fun bucketFor(index: Int) = if (index == 1) RecommendBucket.B15 else RecommendBucket.B35

        /** Match projected Best 50 entries only. Projection has already selected
         * the local title. A stale row cannot borrow another song's aliases. */
        fun matchedSong(record: ProberRecord, songsById: Map<Int, SongData>): SongData? {
            if (record.songId <= 0 || record.isUtage || record.levelIndex !in 0..4 ||
                (record.type != MaimaiConstants.CHART_TYPE_SD && record.type != MaimaiConstants.CHART_TYPE_DX)
            ) return null
            return songsById[record.songId]?.takeIf { song ->
                song.numericId == record.songId && song.type == record.type &&
                    song.title.isNotEmpty() && song.title == record.title &&
                    !song.isUtage && song.isDisabled != true && record.levelIndex in song.charts.indices
            }
        }
    }
}
