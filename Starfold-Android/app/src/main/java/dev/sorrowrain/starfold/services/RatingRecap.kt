package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveRatingSeries
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.heading
import dev.sorrowrain.starfold.models.rowText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale

/** One local save supplies the score changes, settlement and cutoff for play counts. */
internal class RatingRecap(
    val archive: PlayerArchiveSnapshot,
    review: ArchiveReview? = null,
    includePlays: Boolean = false,
    plays: ArchivePlayTable? = null,
    private val includeDXChanges: Boolean = false
) {
    val series = ArchiveRatingSeries(archive.batches)
    val review: ArchiveReview?
    val popular: List<ArchivePlayEntry>
    val latest: ArchiveRatingSeries.Selection?
    val delta: Int? get() = latest?.delta?.total
    val changeCount: Int?
    val leadingChange: Highlight?

    /** The first entry follows the archive's order. Format its value once for the dashboard. */
    class Highlight(val row: ArchiveChange) {
        val label = if (row.kind == ArchiveChangeKind.ACHIEVEMENT && row.before != null) {
            "达成率 ${row.rowText.second}%"
        } else row.kind.heading
    }

    init {
        // Keep showing the latest trend node when the newest save was completely unchanged and folded out,
        // while still rejecting corrupt negative settlements.
        val rawLast = archive.batches.lastOrNull()
        val rawLastValid = rawLast != null && (rawLast.rating == null ||
            (rawLast.rating.cnRating >= 0 && rawLast.rating.b35Rating >= 0 && rawLast.rating.b15Rating >= 0))
        val batch = if (rawLastValid) series.batches.lastOrNull() else null
        latest = batch?.let { series.selection(it.seq) }
        val current = review?.takeIf { rawLastValid && rawLast?.isLegacy == false && it.seq == rawLast.seq }
        this.review = current
        val changes = current?.comparison?.visibleChanges(includeDXChanges)
        changeCount = changes?.size
        leadingChange = changes?.firstOrNull()?.let(::Highlight)

        // Both sources are already ranked by cumulative count, then song ID and difficulty.
        popular = when {
            !includePlays || current?.playsAtMs == null -> emptyList()
            current.comparison == null -> current.preview.take(3)
            plays != null && plays.observedAtMs == current.playsAtMs -> plays.entries.take(3)
            else -> emptyList()
        }
    }

    val historyStatus: String
        get() {
            val selection = latest ?: return archive.profile?.highestRating?.takeIf { it >= 0 }
                ?.let { "机台历史最高 $it" } ?: "同步后查看国服走势"
            delta?.let { return ArchiveRatingSeries.Delta.label(it) }
            if (selection.batch.rating == null) return "Rating 待计算"
            if (selection.batch.isLegacy) return RatingHistoryStatus.legacy.title
            return selection.note ?: "首次结算"
        }

    val changeStatus: String
        get() = review?.let { RatingHistoryStatus.summary(it).visible(includeDXChanges).title }
            ?: if (latest?.batch?.isLegacy == true) RatingHistoryStatus.legacy.title else "同步后可对比成绩"

    val playTimestamp: String?
        get() = review?.playsAtMs?.let { ArchiveDisplay.time(it) + " 完整同步" }

    val emptyPlayStatus: String
        get() = archive.profile?.playCount?.takeIf { it >= 0 }?.let { "机台累计 $it 次" }
            ?: if (review?.playsAtMs == null) "等待完整同步" else "暂无常玩谱面"

    companion object {
        suspend fun load(store: DataStore, id: String, includePlays: Boolean): RatingRecap =
            withContext(Dispatchers.Main.immediate) {
                val owner = id.lowercase(Locale.ROOT)
                val revision = store.archiveRevisions[owner]
                val player = store.identities.firstOrNull { it.id == owner } ?: throw RecordRepository.Failure.Unreadable()
                // DataStore validates each read. Keep the same identity and commit across the whole sequence.
                val context = currentCoroutineContext()
                fun checkSnapshot() {
                    context.ensureActive()
                    if (store.credentialStoreLoadFailed || player !in store.identities || store.archiveRevisions[owner] != revision) {
                        throw CancellationException("档案已变更")
                    }
                }
                val archive = store.playerArchive(owner)
                checkSnapshot()
                val latest = archive.batches.lastOrNull()
                if (latest == null || latest.isLegacy) return@withContext RatingRecap(archive)
                val review = store.archiveReview(owner, latest.seq)
                checkSnapshot()
                if (review.seq != latest.seq) throw CancellationException("档案已变更")
                // With no baseline, archiveReview has already read the top three, even for an empty ranking.
                val plays = if (includePlays && review.playsAtMs != null && review.comparison != null) {
                    store.archivePlays(owner, latest.seq).also { checkSnapshot() }
                } else null
                RatingRecap(archive, review, includePlays, plays, includeDXChanges = store.dxFeaturesEnabled)
            }
    }
}

internal fun ArchiveChange.matchedSong(songs: Map<Int, SongData>): SongData? =
    archiveSong(songs[songId], songId, levelIndex, title, type)

internal fun ArchivePlayEntry.matchedSong(songs: Map<Int, SongData>): SongData? {
    // Direct counts use the domestic ID for SD/DX and the two distinct banquet indices.
    val type = if (songId >= 100_000) "UTAGE" else if (songId >= 10_000) "DX" else "SD"
    return archiveSong(songs[songId], songId, levelIndex, title, type)
}

private fun archiveSong(song: SongData?, songId: Int, levelIndex: Int, title: String, type: String): SongData? {
    val slot = song?.chartArrayIndex(levelIndex) ?: return null
    return song.takeIf {
        it.numericId == songId && it.domesticJacketId != null && it.type.equals(type, ignoreCase = true) &&
            it.title == title && slot in it.charts.indices && (levelIndex != 11 || slot == 1)
    }
}

/** Cache both counts with the action so preference changes never require another archive read. */
internal data class RatingHistoryStatus(
    val title: String, val action: Action? = null, private val countIncludingDX: Int? = null
) {
    enum class Action { OPEN, RETRY }

    fun visible(includeDX: Boolean): RatingHistoryStatus =
        if (includeDX && countIncludingDX != null) RatingHistoryStatus(changeTitle(countIncludingDX), Action.OPEN) else this

    companion object {
        private fun changeTitle(count: Int) = if (count == 0) "成绩未变" else "查看 $count 张谱面变化"

        val legacy = RatingHistoryStatus("旧版摘要")
        val loading = RatingHistoryStatus("正在读取变化…")
        val failed = RatingHistoryStatus("读取失败，点按重试", Action.RETRY)

        fun summary(review: ArchiveReview): RatingHistoryStatus {
            val comparison = review.comparison ?: return RatingHistoryStatus("本机首次收录")
            val count = comparison.defaultChanges.size
            return RatingHistoryStatus(changeTitle(count), if (count == 0) null else Action.OPEN,
                if (comparison.hasDXChanges) comparison.changes.size else null)
        }
    }
}
