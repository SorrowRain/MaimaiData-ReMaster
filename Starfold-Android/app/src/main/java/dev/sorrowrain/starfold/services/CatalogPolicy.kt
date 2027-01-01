package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ChartStatEntry
import dev.sorrowrain.starfold.models.ChartStatsResponse
import dev.sorrowrain.starfold.models.LXNSAliasListResponse
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import java.io.IOException

/** Use converted row counts, since one source song can yield multiple charts. */
internal object CatalogPolicy {
    // OkHttp can report cancellation before the parent coroutine is marked cancelled.
    fun rethrowIfCancelled(error: Throwable) {
        if (error is CancellationException) throw error
        if (error is IOException && error.message == "Canceled") {
            throw CancellationException("Canceled").also { it.initCause(error) }
        }
    }

    // A page may stop waiting between writing the cache and publishing its in-memory snapshot.
    suspend fun runRefresh(storeScope: CoroutineScope, refresh: suspend () -> Unit) =
        storeScope.async { refresh() }.await()

    // A CN major spans 500 version codes. Patch numbers can vary across mirrors.
    fun cnMajor(version: Int): Int = version / 500 * 500

    fun cnB15Minimum(version: Int): Int {
        val major = cnMajor(version)
        return if (major >= 26_000) major - 500 else major
    }

    // Load the immutable table once on the snapshot worker. Keep the corrected
    // display constants out of the baseline used for the next oldDs migration.
    class CNProjection(loadFallback: () -> CN2027DSFallback?) {
        private val fallback = loadFallback()

        fun baseline(songs: List<SongData>, overseas: ZetarakuCatalog?): List<SongData> {
            val normalized = LXNSCatalogConverter.normalizedCNB15Flags(songs)
            return ZetarakuCatalogConverter.enrichCNSongsWithUtageMetadata(normalized, overseas)
        }

        fun display(baseline: List<SongData>) = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(baseline, fallback)
    }

    fun acceptsVersion(next: Int, previous: Int): Boolean = next > 0 && cnMajor(next) >= cnMajor(previous)

    fun accepts(count: Int, previous: Int): Boolean =
        count > 0 && (previous < 100 || count >= (previous + 1) / 2)

    // One file serves both regions. A healthy projection in one must not hide loss in the other.
    fun acceptsZetaraku(next: ZetarakuCatalog, previous: ZetarakuCatalog?): Boolean =
        listOf(MaimaiConstants.ServerRegion.JP, MaimaiConstants.ServerRegion.INTL).all { region ->
            val count = ZetarakuCatalogConverter.convertedSongCount(next, region)
            val prior = previous?.let { ZetarakuCatalogConverter.convertedSongCount(it, region) } ?: 0
            accepts(count, prior)
        }

    fun needsRefresh(last: Long?, now: Long, interval: Long): Boolean =
        last == null || now - last !in 0L until interval

    // Only the visible region's nonempty projection is a usable fallback.
    fun failureMessage(
        region: MaimaiConstants.ServerRegion, displayedRegion: MaimaiConstants.ServerRegion?,
        hasVisibleSongs: Boolean, regionFetchFailed: Boolean, detail: String
    ): String {
        if (!regionFetchFailed) return "部分曲库或规则未能更新，请稍后重试。\n$detail"
        val hint = if (displayedRegion == region && hasVisibleSongs) "正在使用本地缓存" else "请稍后重试"
        return "${region.shortName}曲库获取失败，$hint。\n$detail"
    }

    // Preserve difficulty slots, but never count a placeholder-only song as a measurement.
    private fun hasFit(entries: List<ChartStatEntry>) =
        entries.any { entry -> entry.fitDiff?.let { it.isFinite() && it > 0.0 } == true }

    fun usableStats(charts: Map<Int, List<ChartStatEntry>>) = charts.count { it.key > 0 && hasFit(it.value) }

    fun usableStats(response: ChartStatsResponse) = response.charts.mapNotNull { (key, entries) ->
        key.toIntOrNull()?.takeIf { it > 0 && hasFit(entries) }
    }.toSet().size

    /** Aliases share the song file but can be retried without requesting songs again. */
    fun applying(response: LXNSAliasListResponse, songs: List<SongData>): List<SongData> {
        val byId = response.aliases.filter { it.aliases.isNotEmpty() }.associate { it.songId to it.aliases }
        var matches = 0
        val result = songs.map { song ->
            val aliases = byId[song.numericId] ?: byId[song.baseJacketId] ?: return@map song
            matches++
            song.copy(alias = aliases)
        }
        if (!accepts(matches, songs.count { !it.alias.isNullOrEmpty() })) {
            throw MaimaiAPIException.InvalidPayload("别名数据为空或异常缩减，已保留原有别名")
        }
        return result
    }
}
