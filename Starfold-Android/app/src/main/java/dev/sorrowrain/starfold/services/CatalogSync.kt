package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.CNPlateCatalog
import dev.sorrowrain.starfold.models.ChartStatsResponse
import dev.sorrowrain.starfold.models.LXNSAliasListResponse
import dev.sorrowrain.starfold.models.LXNSPlateListResponse
import dev.sorrowrain.starfold.models.LXNSSongListResponse
import dev.sorrowrain.starfold.models.LXNSTrophy
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

/** Only a release published after a direct fetch may supersede that data, even on manual refresh. */
internal data class CatalogSyncMode(
    val allowOrigin: Boolean,
    val signedVersion: Long = 0,
    val originThrough: Long? = null
) {
    fun accepts(release: CatalogRelease, key: CatalogSync.Key): Boolean {
        val version = release.configVersion
        if (version <= 0L || version < signedVersion) return false
        // A newer manifest can reuse a stale object when its source was unavailable.
        if (originThrough == null) return true
        val verifiedAt = key.verifiedAt(release) ?: return false
        return version > originThrough && verifiedAt > originThrough
    }

    companion object {
        val REFRESH = CatalogSyncMode(true)
        val SIGNED_ONLY = CatalogSyncMode(false)
    }
}

internal sealed interface CatalogSyncSource {
    data class Signed(val version: Long) : CatalogSyncSource
    data class Origin(val observedVersion: Long) : CatalogSyncSource
}

internal enum class CatalogSyncTarget {
    SONGS, ALIASES, PLATE, OVERSEAS, STATS;

    val retryKey get() = "catalog_retry_${name.lowercase()}"
    val versionKey get() = "catalog_signed_version_${name.lowercase()}"
    val originKey get() = "catalog_origin_version_${name.lowercase()}"
    private val cooldown get() = (if (this == STATS) 5L else 10L) * 60_000L
    private val interval get() = (if (this == STATS) 5L else 7L) * 86_400_000L

    private val sourceKey: CatalogSync.Key get() = when (this) {
        SONGS -> CatalogSync.Key.SONGS
        ALIASES -> CatalogSync.Key.ALIASES
        PLATE -> CatalogSync.Key.PLATE
        OVERSEAS -> CatalogSync.Key.ZETARAKU // Both overseas keys check the earlier verification.
        STATS -> CatalogSync.Key.STATS
    }

    fun mode(
        lastSync: Long?, attempted: Long?, now: Long, force: Boolean, backfill: Boolean = false,
        signedVersion: Long = 0, originVersion: Long? = null, unknownSong: Boolean = false,
        publication: CatalogRelease? = null, reapplyAliases: Boolean = false, retryIncomplete: Boolean = false,
        overseasMap: DXDataIdMap? = null
    ): CatalogSyncMode? {
        // A valid old pair stays usable and keeps its origin timestamp. An empty index is already rebuilt.
        val rebuild = this == OVERSEAS && CatalogSync.Overseas.needsRebuild(overseasMap)
        // A resource retry keeps completed datasets and uses the manual failure clock.
        if (retryIncomplete && lastSync != null && attempted == null && !reapplyAliases && !rebuild) return null
        val retry = if ((force || retryIncomplete) && !unknownSong) FAILURE_RETRY_MS else cooldown
        if (!CatalogPolicy.needsRefresh(attempted, now, retry)) return null
        if (originVersion != null && !CatalogPolicy.needsRefresh(lastSync, now, cooldown)) return null
        val refresh = unknownSong || CatalogPolicy.needsRefresh(lastSync, now, if (force || backfill) cooldown else interval)
        val publishedVersion = publication?.configVersion
        // A new publication can be applied before the origin refresh interval.
        // A matching version is sufficient only if the local payload survived.
        if (!force && lastSync != null && signedVersion > 0L && publishedVersion != null && publishedVersion <= signedVersion) {
            // Aliases may have been applied to the seed while the songs request failed.
            val replay = rebuild || (this == ALIASES && reapplyAliases) || (retryIncomplete && attempted != null)
            if (!replay || originVersion != null || publishedVersion != signedVersion) return null
            return CatalogSyncMode(allowOrigin = false, signedVersion = signedVersion)
        }
        // A manual or region-switch request may have no probe. Rebuilding alone never enables origin.
        if (!refresh && !rebuild && (force || (signedVersion > 0L && originVersion == null && publishedVersion == null))) return null

        // Legacy seed timestamps have no origin marker and must not block the first signed publication.
        val through = if (originVersion != null && lastSync != null && lastSync in 1L..now) {
            maxOf(originVersion, lastSync / 1000L)
        } else originVersion
        val mode = CatalogSyncMode(refresh, signedVersion, through)
        // Skip a known stale signed-only probe before starting a download or recording a failure.
        if (!force && lastSync != null && !mode.allowOrigin && publication != null && !mode.accepts(publication, sourceKey)) {
            return null
        }
        return mode
    }

    companion object {
        private const val FAILURE_RETRY_MS = 30_000L

        fun unknownSongDue(attempted: Long?, now: Long) =
            CatalogPolicy.needsRefresh(attempted, now, 12L * 3_600_000L)

        fun retrySeconds(attempted: Long?, lastSync: Long?, now: Long): Int {
            if (attempted == null || (lastSync != null && attempted <= lastSync) ||
                CatalogPolicy.needsRefresh(attempted, now, FAILURE_RETRY_MS)) return 0
            return ((FAILURE_RETRY_MS - (now - attempted) + 999L) / 1000L).toInt()
        }
    }
}

internal typealias CatalogSyncReader = suspend (CatalogSync.Key) -> ByteArray

/** One instance per refresh. Concurrent consumers share one signed manifest, including failures. */
internal class CatalogSync(
    private val force: Boolean = false,
    private val release: suspend (Boolean) -> CatalogRelease = {
        CatalogCDN.release(force = it).also(CatalogAssets::observe)
    },
    private val dataset: suspend (String, CatalogRelease) -> ByteArray = { key, pin -> CatalogCDN.dataset(key, pin) },
    private val direct: CatalogSyncReader = MaimaiAPI::fetchPublicData
) {
    enum class Key {
        SONGS, ALIASES, PLATE, ZETARAKU, DXRATING, STATS, MUSIC;

        fun verifiedAt(release: CatalogRelease): Long? {
            if (this != ZETARAKU && this != DXRATING) return release.verifiedAt[name.lowercase()]
            val songs = release.verifiedAt[ZETARAKU.name.lowercase()] ?: return null
            val mapping = release.verifiedAt[DXRATING.name.lowercase()] ?: return null
            return minOf(songs, mapping)
        }
    }

    /** Only a payload from the signed release has a version. */
    data class Download<T>(val value: T, val source: CatalogSyncSource) {
        val version get() = (source as? CatalogSyncSource.Signed)?.version
    }

    @Serializable
    data class Overseas(val catalog: ZetarakuCatalog, val idMap: DXDataIdMap) {
        companion object {
            fun needsRebuild(map: DXDataIdMap?) = map != null && map.utageByTitle == null

            fun needsFirstProjection(
                region: MaimaiConstants.ServerRegion, displayedRegion: MaimaiConstants.ServerRegion?, songs: List<SongData>
            ) = region != MaimaiConstants.ServerRegion.CN && (region != displayedRegion || songs.none { it.isDisabled != true })
        }
    }

    data class LocalOverseas(val catalog: ZetarakuCatalog?, val idMap: DXDataIdMap?, val needsRefresh: Boolean)

    /** Keep only candidate IDs. A later full sync can remove scores while a catalog batch runs. */
    class PendingSongs {
        data class Scope(val identityId: String, val identityEpoch: Long, val regionEpoch: Int)

        private var owner: Scope? = null
        private val ids = mutableSetOf<Int>()

        fun enqueue(records: List<ProberRecord>, scope: Scope, known: Map<Int, SongData>) {
            if (owner != scope) ids.clear()
            owner = scope
            for (record in records) {
                if (record.songId > 0 && record.songId !in known) ids.add(record.songId)
            }
        }

        fun take(scope: Scope?, records: List<ProberRecord>, known: Map<Int, SongData>, busy: Boolean = false): Set<Int> {
            if (busy) return emptySet()
            val pending = if (scope != null && scope == owner && ids.isNotEmpty()) {
                records.asSequence().map { it.songId }.filter { it in ids && it !in known }.toSet()
            } else emptySet()
            owner = null
            ids.clear()
            return pending
        }
    }

    private val pinLock = Mutex()
    private var pinned: Result<CatalogRelease>? = null

    private suspend fun pin(): CatalogRelease = pinLock.withLock {
        val result: Result<CatalogRelease> = pinned ?: try {
            Result.success(release(force))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        pinned = result
        result.getOrThrow()
    }

    // The probe and all subsequent dataset reads share the same result, including a failed check.
    suspend fun publishedRelease(): CatalogRelease? = try {
        pin()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    // Persistence happens outside this scope. A disk failure never starts more downloads.
    private suspend fun <T> load(
        mode: CatalogSyncMode, read: suspend (CatalogSyncReader) -> T
    ): Download<T> = withContext(Dispatchers.Default) {
        var observed = maxOf(mode.signedVersion, mode.originThrough ?: 0L)
        try {
            val snapshot = pin()
            observed = maxOf(observed, snapshot.configVersion)
            val value = read { key ->
                if (!mode.accepts(snapshot, key)) {
                    throw MaimaiAPIException.InvalidPayload("镜像尚未核验更新的数据，已保留本地数据")
                }
                dataset(key.name.lowercase(), snapshot)
            }
            Download(value, CatalogSyncSource.Signed(snapshot.configVersion))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!mode.allowOrigin) throw error
            Download(read(direct), CatalogSyncSource.Origin(observed))
        }
    }

    suspend fun songs(
        baseline: List<SongData>, mode: CatalogSyncMode = CatalogSyncMode.REFRESH, unknownSongIds: Set<Int> = emptySet()
    ): Download<List<SongData>> = withContext(Dispatchers.Default) {
        val decodeSongs: suspend (CatalogSyncReader) -> List<SongData> = { read ->
            val response = decode<LXNSSongListResponse>(read(Key.SONGS))
            val converted = LXNSCatalogConverter.convertCatalog(response, null, baseline)
            val previous = baseline.maxOfOrNull { it.basicInfo.version.toIntOrNull() ?: 0 } ?: 0
            val newest = converted.songs.maxOfOrNull { it.basicInfo.version.toIntOrNull() ?: 0 } ?: 0
            if (response.versions.isEmpty() || !CatalogPolicy.accepts(converted.songs.size, baseline.size) ||
                CatalogPolicy.cnMajor(newest) != CatalogPolicy.cnMajor(converted.latestMajorVersion) ||
                !CatalogPolicy.acceptsVersion(newest, previous) ||
                !CatalogPolicy.acceptsVersion(converted.latestMajorVersion, previous)) {
                throw MaimaiAPIException.InvalidPayload("国服曲库为空、版本回退或异常缩减，已保留原有曲库")
            }
            if (unknownSongIds.isNotEmpty() && converted.songs.none { it.numericId in unknownSongIds }) {
                throw MaimaiAPIException.InvalidPayload("曲库尚未收录待确认曲目，已保留原有曲库")
            }
            converted.songs
        }
        val candidate = load(mode, decodeSongs)
        val version = candidate.version
        if (unknownSongIds.isEmpty() || !mode.allowOrigin || version == null) return@withContext candidate
        val missing = unknownSongIds - candidate.value.asSequence().map { it.numericId }
        if (missing.isEmpty()) return@withContext candidate

        // A partly useful mirror can still be better than the origin. Never
        // discard a resolved ID, or issue a second origin request after fallback.
        try {
            currentCoroutineContext().ensureActive()
            val replacement = decodeSongs(direct)
            val remaining = unknownSongIds - replacement.asSequence().map { it.numericId }
            if (remaining.size < missing.size && missing.containsAll(remaining)) {
                Download(replacement, CatalogSyncSource.Origin(version))
            } else candidate
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            candidate
        }
    }

    suspend fun aliases(
        songs: List<SongData>, mode: CatalogSyncMode = CatalogSyncMode.REFRESH
    ): Download<List<SongData>> = load(mode) { read ->
        CatalogPolicy.applying(decode<LXNSAliasListResponse>(read(Key.ALIASES)), songs)
    }

    suspend fun plates(
        count: Int, mode: CatalogSyncMode = CatalogSyncMode.REFRESH
    ): Download<CNPlateCatalog> = load(mode) { read ->
        val catalog = LXNSCatalogConverter.extractPlateCatalog(decode<LXNSPlateListResponse>(read(Key.PLATE)))
        if (!CatalogPolicy.accepts(catalog.groups.size, count)) {
            throw MaimaiAPIException.InvalidPayload("牌子规则为空或异常缩减，已保留原有规则")
        }
        catalog
    }

    suspend fun stats(
        count: Int, mode: CatalogSyncMode = CatalogSyncMode.REFRESH
    ): Download<MaimaiAPI.RawChartStats> = load(mode) { read ->
        val raw = read(Key.STATS)
        val stats = decode<ChartStatsResponse>(raw)
        if (!CatalogPolicy.accepts(CatalogPolicy.usableStats(stats), count)) {
            throw MaimaiAPIException.InvalidPayload("拟合数据为空或异常缩减，已保留原有数据")
        }
        MaimaiAPI.RawChartStats(raw, stats)
    }

    suspend fun overseas(
        previous: ZetarakuCatalog?, previousMap: DXDataIdMap?, mode: CatalogSyncMode = CatalogSyncMode.REFRESH
    ): Download<Overseas> = load(mode) { read ->
        // A failure on either side retries BOTH against the original sources.
        coroutineScope {
            val songs = async { decode<ZetarakuCatalog>(read(Key.ZETARAKU)) }
            val mapping = async { DXDataIdMap.extract(decode<DXDataRawCatalog>(read(Key.DXRATING))) }
            val catalog = songs.await()
            val idMap = mapping.await()
            val previousHistory = previousMap?.versionConstantsByKey?.size ?: 0
            if (!CatalogPolicy.acceptsZetaraku(catalog, previous) ||
                !CatalogPolicy.accepts(idMap.idsByKey.size, previousMap?.idsByKey?.size ?: 0) ||
                (previousHistory > 0 && !CatalogPolicy.accepts(idMap.versionConstantsByKey?.size ?: 0, previousHistory))) {
                throw MaimaiAPIException.InvalidPayload("外服曲库或曲目 ID 映射为空或异常缩减")
            }
            Overseas(catalog, idMap)
        }
    }

    suspend fun musicTitles(): Download<Map<Int, String>> = load(CatalogSyncMode.REFRESH) { read ->
        val titles = MaimaiAPI.decodeDivingFishMusicTitles(read(Key.MUSIC))
        if (titles.isEmpty()) throw MaimaiAPIException.InvalidPayload("水鱼曲名列表为空")
        titles
    }

    @Serializable
    private data class TrophyList(val trophies: List<LXNSTrophy>)

    companion object {
        /** The CN branch may still be waiting for aliases or plates when the overseas pair is ready. */
        suspend fun <CN> syncRegions(
            overseasMode: CatalogSyncMode?,
            cn: suspend () -> CN,
            overseas: suspend (CatalogSyncMode) -> Throwable?,
            publishIfEmpty: suspend () -> Int?
        ): Triple<CN, Throwable?, Int?> = coroutineScope {
            val result = async { cn() }
            val error = overseasMode?.let { overseas(it) }
            val projection = if (overseasMode != null && error == null) publishIfEmpty() else null
            Triple(result.await(), error, projection)
        }

        private inline fun <reified T> decode(bytes: ByteArray): T =
            MaimaiAPI.json.decodeFromString(bytes.decodeToString(throwOnInvalidSequence = true))

        fun trophy(id: Int, data: ByteArray): TrophyMetadata? {
            if (id <= 0) return null
            val item = decode<TrophyList>(data).trophies.firstOrNull { it.id == id } ?: return null
            val name = item.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return TrophyMetadata(name, item.color?.trim().orEmpty())
        }

        suspend inline fun <reified T> persist(value: T, file: File) = withContext(Dispatchers.IO) {
            writeBytesAtomically(file, MaimaiAPI.json.encodeToString(value).encodeToByteArray())
        }

        /** Keep legacy files read-only. Never combine one new half with a stale half. */
        fun localOverseas(pair: File, legacySongs: File, legacyMap: File, expectsPair: Boolean = false): LocalOverseas {
            val cached = runCatching { decode<Overseas>(pair.readBytes()) }.getOrNull()
            if (cached != null && CatalogPolicy.acceptsZetaraku(cached.catalog, null) && cached.idMap.idsByKey.isNotEmpty()) {
                return LocalOverseas(cached.catalog, cached.idMap, false)
            }
            val songs = runCatching { decode<ZetarakuCatalog>(legacySongs.readBytes()) }.getOrNull()
                ?.takeIf { CatalogPolicy.acceptsZetaraku(it, null) } ?: return LocalOverseas(null, null, true)
            val ids = runCatching { decode<DXDataIdMap>(legacyMap.readBytes()) }.getOrNull()
                ?.takeIf { it.idsByKey.isNotEmpty() }
            return LocalOverseas(songs, ids, expectsPair || ids == null || pair.exists())
        }
    }
}
