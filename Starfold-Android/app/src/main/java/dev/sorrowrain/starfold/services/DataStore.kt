package dev.sorrowrain.starfold.services

import android.content.Context
import androidx.annotation.MainThread
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.components.CheckDisplayMode
import dev.sorrowrain.starfold.models.AppReleaseInfo
import dev.sorrowrain.starfold.models.CNPlateCatalog
import dev.sorrowrain.starfold.models.CNPlateRuleGroup
import dev.sorrowrain.starfold.models.ChartDiffStat
import dev.sorrowrain.starfold.models.ChartStatEntry
import dev.sorrowrain.starfold.models.ChartStatsResponse
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.PlayIntent
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.DivingFishBinding
import dev.sorrowrain.starfold.models.DivingFishSecret
import dev.sorrowrain.starfold.models.LXNSAliasListResponse
import dev.sorrowrain.starfold.models.LXNSBinding
import dev.sorrowrain.starfold.models.LXNSConfiguration
import dev.sorrowrain.starfold.models.LXNSSecret
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.PlayerDecoration
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.confirmingLXNSPlayer
import dev.sorrowrain.starfold.models.recordBindingChange
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.ProberRecordsResponse
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingToolAccess
import dev.sorrowrain.starfold.models.ResolvedChart
import dev.sorrowrain.starfold.models.ScoreAuthMethod
import dev.sorrowrain.starfold.models.SelfHostedBinding
import dev.sorrowrain.starfold.models.SelfHostedEndpointConfig
import dev.sorrowrain.starfold.models.SelfHostedSecret
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.models.ActiveSyncTask
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.SyncBackendResponse
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.models.SyncOperationKind
import dev.sorrowrain.starfold.models.SyncOutcome
import dev.sorrowrain.starfold.models.SyncPlan
import dev.sorrowrain.starfold.models.WritebackChannelStatus
import dev.sorrowrain.starfold.models.WritebackSummary
import kotlinx.coroutines.CancellationException
import dev.sorrowrain.starfold.models.ChannelSecret
import dev.sorrowrain.starfold.models.bindingKey
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import android.widget.Toast
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val LocalDataStore = staticCompositionLocalOf<DataStore> {
    error("LocalDataStore has not been provided")
}

data class LevelCheckChartItem(
    val song: SongData,
    val chart: ResolvedChart
) {
    val id: String get() = "${song.id}_${chart.index}"
}

data class LevelCheckDSBucket(
    val ds: Double,
    val items: List<LevelCheckChartItem>
) {
    val id: Int get() = (ds * 10.0).roundToInt()
}

data class Best50Summary(
    val b35: List<ProberRecord>,
    val b15: List<ProberRecord>
) {
    val b35Rating: Int = b35.sumOf { it.computedRating }
    val b15Rating: Int = b15.sumOf { it.computedRating }
    val totalRating: Int get() = b35Rating + b15Rating
}

data class SyncFailureNotice(val identityId: String, val message: String)

/** Projections may change visible charts without changing scores. A scope change also
 * revokes pending comparisons, even if the player returns to the original scope. */
internal class RatingSyncState {
    class Request(
        val selectionEpoch: Long,
        val generation: Int,
        val owner: String?,
        val region: MaimaiConstants.ServerRegion,
        val records: Map<String, ProberRecord>?
    )

    companion object {
        // Only a re-read of the very same profile can reuse the on-screen data.
        fun canKeepSnapshot(owner: String?, target: String?, hasRecords: Boolean, failed: Boolean): Boolean =
            hasRecords && !failed && !owner.isNullOrEmpty() && owner == target?.lowercase(Locale.ROOT)
    }

    private var generation by mutableIntStateOf(0)
    private var awaitingSnapshot = false
    var revision by mutableIntStateOf(0)
        private set
    var previousRatingRecords by mutableStateOf<Map<String, ProberRecord>?>(null, referentialEqualityPolicy())
        private set
    var mode by mutableStateOf<SyncMode?>(null)
        private set
    val comparisonRevision: Int? get() = generation.takeIf { previousRatingRecords != null }

    fun request(selectionEpoch: Long, owner: String?, region: MaimaiConstants.ServerRegion,
                records: Map<String, ProberRecord>?) =
        Request(selectionEpoch, generation, owner, region, records?.takeIf { !awaitingSnapshot && it.isNotEmpty() })

    fun reproject() {
        revision += 1
    }

    fun invalidateComparison() {
        generation += 1
        previousRatingRecords = null
        reproject()
    }

    fun reset() {
        invalidateComparison()
        mode = null
        awaitingSnapshot = false
    }

    /** The visible rows can stay on screen, but cannot serve as the next baseline
     * until the durable batch has been read back or superseded by a new sync. */
    fun markUnpublished() {
        invalidateComparison()
        awaitingSnapshot = true
    }

    fun restore(mode: SyncMode?, recordsChanged: Boolean) {
        if (!awaitingSnapshot && !recordsChanged && this.mode == mode) return
        invalidateComparison()
        this.mode = mode
        awaitingSnapshot = false
    }

    fun commit(request: Request?, owner: String, region: MaimaiConstants.ServerRegion, mode: SyncMode) {
        previousRatingRecords = request?.takeIf {
            it.generation == generation && it.owner == owner && it.region == region
        }?.records
        awaitingSnapshot = false
        this.mode = mode
        generation += 1
        reproject()
    }
}

/** A cancelled dispatcher handoff can lose the return value of an already committed save.
 * Notify on the store dispatcher after publication, including a commit whose metadata failed. */
internal suspend fun saveRecordSnapshot(
    save: () -> List<ProberRecord>,
    publish: suspend (List<ProberRecord>) -> Unit,
    didCommit: (published: Boolean) -> Unit
) {
    var saved = false
    var published = false
    try {
        val committed = withContext(Dispatchers.IO) {
            val result = save()
            saved = true
            result
        }
        currentCoroutineContext().ensureActive()
        publish(committed)
        published = true
    } finally {
        if (saved) didCommit(published)
    }
}

internal fun recordSyncFailureMessage(error: Throwable): String? {
    if (error is CancellationException || error is MaimaiAPIException.SyncInProgress ||
        (error is MaimaiAPIException.BackendError && error.errorCode == "SYNC_IN_PROGRESS")) return null
    return (error as? MaimaiAPIException)?.recoveryMessage ?: error.message ?: "同步失败，请稍后重试。"
}

data class DataSyncNotice(
    val kind: Kind,
    val message: String,
    val id: String = UUID.randomUUID().toString()
) {
    enum class Kind {
        SONGS,
        STATS,
        RESOURCES
    }
}

enum class CatalogSetupPhase { PREPARING, PROMPT, DOWNLOADING, READY }

internal class CatalogDownloadException(val feedback: String) : IOException(feedback) {
    companion object {
        fun incompleteMetadata() = CatalogDownloadException("曲库数据未全部下载，请重试。")
    }
}

/** Keep automatic checks silent and acknowledge a manual tap during a check. */
internal class CatalogSyncActivity {
    companion object { const val BUSY_MESSAGE = "正在检查更新，请稍后重试。" }
    var busy = false
        private set
    var showsProgress by mutableStateOf(false)
        private set

    fun begin(silent: Boolean, onBusy: (String) -> Unit = {}): Boolean {
        if (busy) {
            if (!silent) onBusy(BUSY_MESSAGE)
            return false
        }
        showsProgress = !silent
        busy = true
        return true
    }

    fun finish() {
        busy = false
        showsProgress = false
    }
}

// Observe failures only after both branches finish, including when one request is cancelled.
private suspend fun runCatalogBranches(first: suspend () -> Unit, second: suspend () -> Unit) = supervisorScope {
    val left = async { first() }
    val right = async { second() }
    val leftError = runCatching { left.await() }.exceptionOrNull()
    val rightError = runCatching { right.await() }.exceptionOrNull()
    currentCoroutineContext().ensureActive()
    leftError?.let(CatalogPolicy::rethrowIfCancelled)
    rightError?.let(CatalogPolicy::rethrowIfCancelled)
    (leftError ?: rightError)?.let { throw it }
    Unit
}

/** Device-wide decision and the single download that can outlive the launch screen. */
internal class CatalogSetup(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val persist: (Boolean) -> Unit
) {
    var phase by mutableStateOf(CatalogSetupPhase.PREPARING)
        private set
    var enabled by mutableStateOf(false)
        private set
    var retrying by mutableStateOf(false)
        private set
    private var hasFailure = false
    private var needsCovers = true
    private var running: Deferred<Unit>? = null
    private var foregroundRoute: Long? = null
    private var observedRoute = false
    var manifestUnavailable = false
    private var resumeWork: Job? = null
    private var checkedAt: Long? = null

    fun restore(saved: Boolean?, hasCoverPacks: Boolean) {
        if (phase != CatalogSetupPhase.PREPARING) return
        if (saved == null && !hasCoverPacks) {
            phase = CatalogSetupPhase.PROMPT
            return
        }
        enabled = saved ?: true
        if (saved == null) persist(true)
        phase = CatalogSetupPhase.READY
    }

    val hasDecision: Boolean get() = phase == CatalogSetupPhase.READY || phase == CatalogSetupPhase.DOWNLOADING

    fun allowsRefresh(manual: Boolean) = hasDecision && (manual || enabled)

    fun choose(download: Boolean): Boolean {
        if (phase != CatalogSetupPhase.PROMPT) return false
        enabled = download
        persist(download)
        phase = if (download) CatalogSetupPhase.DOWNLOADING else CatalogSetupPhase.READY
        return true
    }

    fun continueInBackground() {
        if (phase == CatalogSetupPhase.DOWNLOADING) phase = CatalogSetupPhase.READY
    }

    private suspend fun completedOrCancelled(download: Deferred<Unit>): Boolean {
        val failure = runCatching { download.await() }.exceptionOrNull()
        currentCoroutineContext().ensureActive()
        return failure is CancellationException || (failure == null && !manifestUnavailable)
    }

    /** Only the waiter follows the foreground connection. A download belongs to the store. */
    fun networkChanged(route: Long?, retryDate: () -> Long?, start: () -> Deferred<Unit>?): Job? {
        // The first path belongs to the launch (or manual opt-in) already in progress.
        // An initial null is significant: a later route is a real recovery.
        val initial = !observedRoute
        observedRoute = true
        if (foregroundRoute == route) return null
        foregroundRoute = route
        resumeWork?.cancel()
        resumeWork = null
        if (initial || route == null || !allowsRefresh(manual = false)) return null
        val currentDownload = running
        return scope.launch {
            // The path can recover while the launch request is still failing.
            if (currentDownload != null && completedOrCancelled(currentDownload)) return@launch
            val deadline = retryDate()
            checkedAt?.let {
                val elapsed = now() - it
                if (elapsed in 0L until 15_000L) {
                    if (!needsCovers && !manifestUnavailable && deadline == null) return@launch
                    delay(15_000L - elapsed)
                }
            }
            if (deadline != null && deadline > now()) {
                // Recover covers first. Batch the remaining dataset retries once
                // their independent cooldowns have expired, without polling.
                if (needsCovers || manifestUnavailable) {
                    val download = start()
                    if (download != null && completedOrCancelled(download)) return@launch
                }
                delay(deadline - now())
                if (retryDate() == null) return@launch
            }
            start()
        }.also { resumeWork = it }
    }

    fun download(
        manual: Boolean, retry: Boolean = false, covers: suspend () -> Unit, metadata: suspend () -> Unit,
        overseasMap: DXDataIdMap? = null, missingMetadata: () -> Boolean = { false }, notice: (DataSyncNotice?) -> Unit = {}
    ): Deferred<Unit>? {
        if (!allowsRefresh(manual)) return null
        running?.let {
            if (retry && !retrying) notice(DataSyncNotice(DataSyncNotice.Kind.RESOURCES, CatalogSyncActivity.BUSY_MESSAGE))
            return it
        }
        if (retry && !hasFailure) return null
        if (manual) resumeWork?.cancel()
        checkedAt = null
        val resuming = manual && hasFailure
        // Opt-in survives a failure. Receipts decide which datasets still need work.
        val report = phase == CatalogSetupPhase.DOWNLOADING || manual
        val includeMetadata = !manual || missingMetadata() || CatalogSync.Overseas.needsRebuild(overseasMap)
        val includeCovers = !resuming || needsCovers || (!retry && !includeMetadata)
        if (!enabled) {
            enabled = true
            persist(true)
        }
        retrying = retry || (manual && includeMetadata)
        val task = scope.async(start = CoroutineStart.LAZY) {
            try {
                runCatalogBranches({
                    if (includeCovers) {
                        needsCovers = true
                        covers()
                        needsCovers = false
                    }
                }, { if (includeMetadata) metadata() })
                // A settings tap can also join a silent launch check.
                if (missingMetadata()) throw CatalogDownloadException.incompleteMetadata()
                checkedAt = now()
                if (hasFailure) notice(null)
                hasFailure = false
            } catch (error: Exception) {
                if ((needsCovers || manifestUnavailable) && error !is CancellationException) checkedAt = now()
                if (report && error !is CancellationException) {
                    hasFailure = true
                    notice(DataSyncNotice(DataSyncNotice.Kind.RESOURCES, "部分资源未下载，可先使用本地曲库。"))
                }
                throw error
            } finally {
                running = null
                retrying = false
                continueInBackground()
            }
        }
        running = task
        task.start()
        return task
    }
}

/**
 * Global application state center (1:1 architectural and business-rule parity with iOS `DataStore.swift`).
 * Exposes Compose snapshot-backed properties mutated on `Dispatchers.Main.immediate` while running all
 * JSON serialization, catalog conversion, and encrypted credential I/O off the main thread.
 */
@Stable
class DataStore(context: Context) {
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PreferenceKeys.PREFS_NAME, Context.MODE_PRIVATE)
    private val appFilesDir: File = appContext.filesDir
    private val storeErrors = CoroutineExceptionHandler { _, error ->
        val (status, code) = SyncDiagnostics.failureFields(error)
        SyncDiagnostics.record(operation = "store", statusCode = status, errorCode = code, message = "后台任务失败")
    }
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + storeErrors)
    private val coordinator = SyncCoordinator(storeScope)

    private object SyncPolicy {
        const val BOOTSTRAP_DELAY_MS = 3_000L
        const val OAUTH_EXPIRY_BUFFER_SEC = 30L
    }

    // Domain Catalog & Score State
    var chartTags by mutableStateOf(ChartTagIndex.empty)
        private set
    var songs: List<SongData> by mutableStateOf(emptyList())
        private set
    var songsById: Map<Int, SongData> by mutableStateOf(emptyMap())
        private set
    var levelCheckBuckets: Map<String, List<LevelCheckDSBucket>> by mutableStateOf(emptyMap())
        private set
    var cnSongs: List<SongData> by mutableStateOf(emptyList())
        private set
    var cnSongsById: Map<Int, SongData> by mutableStateOf(emptyMap())
        private set
    var plateCatalog: CNPlateCatalog? by mutableStateOf(null)
        private set
    private var zetarakuCatalog: ZetarakuCatalog? by mutableStateOf(null)
    private var dxDataIdMap: DXDataIdMap? = null

    var chartStats: Map<Int, List<ChartStatEntry>> by mutableStateOf(emptyMap())
        private set

    var chartDiffStats: Map<String, ChartDiffStat> by mutableStateOf(emptyMap())
        private set

    private var _records: List<ProberRecord> by mutableStateOf(emptyList())
    // A new immutable snapshot is published on every record update, even when the B50 is unchanged.
    var recordsByKey: Map<String, ProberRecord> by mutableStateOf(emptyMap(), referentialEqualityPolicy())
        private set
    private var recordsOwnerIdentityId: String? = null
    val records: List<ProberRecord>
        get() = _records

    internal data class B50RenderSignature(
        val b35: List<ProberRecord>,
        val b15: List<ProberRecord>,
        val region: MaimaiConstants.ServerRegion,
        val playerName: String,
        val decoration: PlayerDecoration,
        val identityId: String?,
        val catalogRevision: Int,
        val assetRevision: Long
    ) {
        // A render can itself publish the first readable asset index.
        fun canDisplay(current: B50RenderSignature) =
            identityId == current.identityId && region == current.region && catalogRevision == current.catalogRevision &&
                playerName == current.playerName && decoration == current.decoration &&
                b35 == current.b35 && b15 == current.b15

        fun canReuse(current: B50RenderSignature, missingCoverCount: Int) =
            missingCoverCount == 0 && assetRevision == current.assetRevision && canDisplay(current)
    }

    sealed interface B50RenderOutcome {
        data class Ready(val result: Best50Renderer.RenderResult) : B50RenderOutcome
        data object Stale : B50RenderOutcome
    }

    var isRenderingB50 by mutableStateOf(false)
        private set
    var b50RenderProgress by mutableStateOf(0 to 0)
        private set
    /** "已完成/总数" while exporting, otherwise null. Only export buttons should read it, so a tick redraws just them. */
    val b50ExportProgress: String?
        get() = if (isRenderingB50) "${b50RenderProgress.first}/${b50RenderProgress.second}" else null
    // Keep only the most recent ~34 MiB image. A preview/share may still own evicted images.
    private var b50RenderCache: Pair<B50RenderSignature, Best50Renderer.RenderResult>? = null
    private var b50RenderTask: Deferred<B50RenderOutcome?>? = null
    private var b50RenderEpoch = 0

    private fun b50RenderSignature() = B50RenderSignature(
        best50Summary.b35, best50Summary.b15, serverRegion, activeB50PlayerName,
        activeIdentity?.resolvedDecoration ?: PlayerDecoration(), activeIdentityId, catalogRevision, CatalogAssetChanges.revision.value
    )

    suspend fun renderBest50(forceRefresh: Boolean): B50RenderOutcome? = withContext(Dispatchers.Main.immediate) {
        if (isRenderingB50) return@withContext null
        val signature = b50RenderSignature()
        val total = signature.b35.size + signature.b15.size
        if (total == 0) return@withContext null
        val cached = b50RenderCache
        if (!forceRefresh && cached != null && cached.first.canReuse(signature, cached.second.missingCoverCount)) {
            return@withContext B50RenderOutcome.Ready(cached.second)
        }
        val frozenSongs = songsById
        val epoch = ++b50RenderEpoch
        isRenderingB50 = true
        b50RenderProgress = 0 to total
        val task = storeScope.async(start = CoroutineStart.LAZY) {
            try {
                val result = Best50Renderer.render(
                    appContext, signature.playerName, frozenSongs, signature.b35, signature.b15,
                    signature.region, signature.decoration
                ) { completed, count ->
                    if (epoch == b50RenderEpoch) b50RenderProgress = completed to count
                } ?: return@async null
                val current = b50RenderSignature()
                if (!signature.canDisplay(current)) {
                    b50RenderCache = null
                    return@async B50RenderOutcome.Stale
                }
                val identityId = signature.identityId
                val trophyId = signature.decoration.positiveTrophyId
                if (identityId != null && trophyId != null) {
                    result.trophyBackfill?.let { (name, color) ->
                        backfillTrophyMetadata(identityId, trophyId, name, color)
                    }
                }
                b50RenderCache = if (signature.canReuse(current, result.missingCoverCount)) signature to result else null
                B50RenderOutcome.Ready(result)
            } finally {
                if (epoch == b50RenderEpoch) {
                    isRenderingB50 = false
                    b50RenderTask = null
                }
            }
        }
        b50RenderTask = task
        task.await()
    }

    fun cancelBest50Render() {
        ++b50RenderEpoch
        b50RenderTask?.cancel()
        b50RenderTask = null
        isRenderingB50 = false
        b50RenderProgress = 0 to 0
    }

    /**
     * B35 / B15 split of [records]. Recomputed only when the records, the catalog or the region
     * change, so composables can read it on every recomposition.
     */
    val best50Summary: Best50Summary by derivedStateOf { ScoreSyncEngine.best50(records, songsById, serverRegion) }

    var catalogRevision: Int by mutableIntStateOf(0)
        private set
    // The selected region can change before its asynchronous catalog projection finishes.
    private var catalogRegion: MaimaiConstants.ServerRegion? by mutableStateOf(null)

    // Monotonic concurrency race guards
    private var regionEpoch: Int = 0
    private var projectionEpoch = 0
    private val pendingUnknownSongs = CatalogSync.PendingSongs()
    private var pendingAliases: LXNSAliasListResponse? = null
    private var recordsEpoch: Int = 0
    private var bootstrapPhase = AppBootstrapPhase.IDLE
    private val catalogSetup = CatalogSetup(storeScope) {
        prefs.edit().putBoolean(PreferenceKeys.catalogDownloadsEnabled, it).apply()
    }
    val catalogSetupPhase: CatalogSetupPhase get() = catalogSetup.phase
    val automaticCatalogEnabled: Boolean get() = catalogSetup.enabled

    // Sync & Loading Flags
    private var isFetchingCNSongs: Boolean by mutableStateOf(false)
    private var isFetchingZetaraku: Boolean by mutableStateOf(false)
    private val catalogActivity = CatalogSyncActivity()
    private val statsActivity = CatalogSyncActivity()
    val isSyncingSongs: Boolean
        get() = catalogActivity.showsProgress || isFetchingCNSongs || isFetchingZetaraku

    val isSyncingStats: Boolean get() = statsActivity.showsProgress
    var activeSyncTask: ActiveSyncTask? by mutableStateOf(null)
        private set
    val isSyncingRecords: Boolean
        get() = activeSyncTask != null
    var lastSyncFailure: SyncFailureNotice? by mutableStateOf(null)
        private set
    var isLoadingLocalData: Boolean by mutableStateOf(true)
        private set
    var isRestoringCachedRecords: Boolean by mutableStateOf(false)
        private set

    fun isSyncing(identityId: String, operation: SyncOperationKind): Boolean =
        activeSyncTask?.identityId == identityId.lowercase(Locale.ROOT) &&
            activeSyncTask?.operation == operation

    var catalogSyncMessage: String? by mutableStateOf(null)
    var catalogSyncToast: String? by mutableStateOf(null)
    var appUpdateMessage: String? by mutableStateOf(null)
    var appUpdateToast: String? by mutableStateOf(null)
    var syncNotice: DataSyncNotice? by mutableStateOf(null)
    private val bootstrapService = BootstrapService(appFilesDir, prefs)
    private val directSyncConfigService by lazy { DirectSyncConfigService(appFilesDir, prefs) }
    private val edgeDirectConfigured = EdgeServiceConfig.builtIn().isConfigured
    var globalAnnouncement: AppAnnouncement? by mutableStateOf(bootstrapService.announcement("global"))
        private set
    var syncAnnouncement: AppAnnouncement? by mutableStateOf(bootstrapService.announcement("sync"))
        private set
    var disabledEdgeFeatures: Set<String> by mutableStateOf(bootstrapService.disabledFeatures)
        private set
    private var dxFeaturesPreference by mutableStateOf(prefs.getBoolean(PreferenceKeys.dxFeaturesEnabled, false))
    var dxFeaturesEnabled: Boolean
        get() = dxFeaturesPreference
        set(value) {
            if (dxFeaturesPreference == value) return
            prefs.edit().putBoolean(PreferenceKeys.dxFeaturesEnabled, value).apply()
            dxFeaturesPreference = value
        }

    private var telemetryChoice by mutableStateOf(PreferenceKeys.anonymousTelemetryChoice(prefs))
    val needsTelemetryChoice: Boolean get() = telemetryChoice == null
    val enableAnonymousTelemetry: Boolean get() = telemetryChoice == true

    fun setAnonymousTelemetryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(PreferenceKeys.anonymousTelemetryOptIn, enabled).apply()
        telemetryChoice = enabled
    }

    var availableAppUpdate: AppReleaseInfo? by mutableStateOf(null)
    var latestKnownRelease: AppReleaseInfo? by mutableStateOf(null)
        private set
    val knownAppUpdate: AppReleaseInfo?
        get() = latestKnownRelease?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) }
    private var pendingAppUpdate: AppReleaseInfo? = null
    private var appUpdateBlockerCount: Int = 0
    var isCheckingAppUpdate: Boolean by mutableStateOf(false)
        private set

    // Only the store consumes callback URIs. A login sheet can observe the result
    // while present, but no code or error gets queued for a future login.
    private data class PendingPKCESession(
        val saved: AccountCredentialStore.PersistedPKCESession,
        val authorization: SyncGenerations.Ticket
    ) {
        val targetIdentityId get() = saved.targetIdentityId
    }

    @Volatile private var pendingPKCESession: PendingPKCESession? = null
    var completingOAuth by mutableStateOf(false)
        private set
    internal data class OAuthResult(val target: String?, val message: String? = null, val bound: Boolean = false)
    private val oauthResults = Channel<OAuthResult>(Channel.RENDEZVOUS)
    internal val oauthCompletions = oauthResults.receiveAsFlow()

    private val pendingOAuthMutex = Mutex()

    private suspend fun clearPendingAfterChange(id: String) {
        pendingOAuthMutex.withLock {
            val target = pendingPKCESession?.targetIdentityId
            if (target != null && target != id) return
            pendingPKCESession = null
            withContext(Dispatchers.IO) { AccountCredentialStore.clearPendingOAuthSession(appContext) }
        }
    }

    // Called under pendingOAuthMutex. A callback may arrive after process recreation
    // or while a channel is being removed. Never restore it across a generation change.
    private suspend fun loadActivePendingOAuthSession(): PendingPKCESession? {
        val session = pendingPKCESession ?: run {
            val authorization = coordinator.generations.capture(null)
            val saved = withContext(Dispatchers.IO) {
                AccountCredentialStore.loadPendingOAuthSession(appContext)
            } ?: return null
            authorization.check(saved.targetIdentityId)
            pendingPKCESession ?: PendingPKCESession(saved, authorization).also { pendingPKCESession = it }
        }
        if (!session.saved.matches(identities, System.currentTimeMillis())) {
            pendingPKCESession = null
            withContext(Dispatchers.IO) { AccountCredentialStore.clearPendingOAuthSession(appContext) }
            return null
        }
        session.authorization.check(session.targetIdentityId)
        return session
    }

    // Per-identity single-flight mutex for LXNS refresh_token rotation & identity list write serialization
    private val tokenRefreshMutexes = ConcurrentHashMap<String, Mutex>()
    private val identityPersistMutex = Mutex()
    private val recordRepository = RecordRepository(appContext)
    private var divingFishMusicTitles: Map<Int, String> = emptyMap()

    private var lastUnknownSongCatalogRefreshMs: Long?
        get() = readOptionalEpochMs(PreferenceKeys.unknownSongCatalogRefresh)
        set(value) = writeOptionalEpochMs(PreferenceKeys.unknownSongCatalogRefresh, value)

    // Persisted Preferences & Multi-Channel Player Identities
    var credentialStoreLoadFailed: Boolean by mutableStateOf(false)
        private set

    var selfHostedConfig: SelfHostedEndpointConfig by mutableStateOf(SelfHostedEndpointConfig())
        private set

    val isCNDirectAvailable: Boolean
        get() = edgeDirectConfigured || selfHostedConfig.isConfigured

    private var _favoriteIds: Set<String> by mutableStateOf(emptySet())
    var favoriteIds: Set<String>
        get() = _favoriteIds
        set(value) {
            if (_favoriteIds != value) {
                _favoriteIds = value
                prefs.edit().putStringSet(PreferenceKeys.favorites, HashSet(value)).apply()
            }
        }

    /** Snapshot of legacy device-wide preferences read once for one-time migration into [RatingModules]. */
    private val legacyDevicePins: Set<String>
    private val legacyDeviceExclusions: Set<String>

    /** Plan-list （规划清单） chart keys, `"${songId}_${difficultyIndex}"`. */
    val recommendPinnedKeys: Set<String>
        get() = ratingModules?.plan(activeIdentityId)?.pinned.orEmpty()

    /** Excluded-list （从推荐中排除） chart keys; mutually exclusive with [recommendPinnedKeys]. */
    val recommendExcludedKeys: Set<String>
        get() = ratingModules?.plan(activeIdentityId)?.excluded.orEmpty()

    private var ratingModules by mutableStateOf(
        RatingModules.restore(prefs.getString(PreferenceKeys.ratingModules, null))
    )
    private val ratingSync = RatingSyncState()
    private var activeRatingRequest: RatingSyncState.Request? = null
    val ratingRevision: Int get() = ratingSync.revision
    /** Identifies a comparable commit across catalog and plate refreshes. */
    val ratingScope: String get() = RatingModules.scope(activeIdentityId, serverRegion)
    val ratingAccess: RatingToolAccess get() = RatingToolAccess(activeIdentity != null, dxFeaturesEnabled)
    val ratingSyncTitle: String? get() = activeIdentity?.syncPlan?.actionTitle
    val canSyncRating: Boolean
        get() = ratingSyncTitle != null && !isLoadingLocalData && !isRestoringCachedRecords &&
            !isSyncingRecords && !credentialStoreLoadFailed
    private var sessionPractice by mutableStateOf<Map<String, PracticeQuery>>(emptyMap())
    val ratingBoard: RatingBoard get() {
        val board = ratingModules?.board(ratingScope) ?: RatingBoard()
        val current = sessionPractice[ratingScope]
        return if (current == board.practice) board else board.copy(practice = current)
    }
    val ratingAvailable: Boolean get() = ratingModules != null && !credentialStoreLoadFailed
    val needsRatingRepair: Boolean get() = ratingModules == null && !credentialStoreLoadFailed
    val ratingCatalogReady: Boolean
        get() = !isLoadingLocalData && catalogRegion == serverRegion && songs.isNotEmpty()
    val ratingCanSetGoals: Boolean get() = ratingAvailable && activeIdentity != null && ratingCatalogReady
    private val hasRatingScores: Boolean
        get() = ratingCanSetGoals && !isRestoringCachedRecords && recordsByKey.isNotEmpty() &&
            activeIdentityId?.lowercase(Locale.ROOT) == recordsOwnerIdentityId

    val ratingInput: RatingInput
        get() {
            if (!ratingCatalogReady) return RatingInput(region = serverRegion, catalogReady = false)
            val scored = hasRatingScores
            return RatingInput(
                songs = songs, songsById = songsById, recordsByKey = if (scored) recordsByKey else emptyMap(),
                previousRecords = if (scored) ratingSync.previousRatingRecords else null, region = serverRegion,
                levelBuckets = levelCheckBuckets, scopes = activePlateScopes,
                best50 = if (scored) best50Summary else Best50Summary(emptyList(), emptyList()),
                tags = chartTags, excluded = recommendExcludedKeys,
                hasScores = scored, isQuickSync = (ratingSync.mode ?: activeIdentity?.lastSyncMode) == SyncMode.QUICK,
                comparisonRevision = if (scored) ratingSync.comparisonRevision else null,
                queued = ratingBoard.waiting.charts.toSet()
            )
        }

    fun updateRatingBoard(change: (RatingBoard) -> RatingBoard) {
        if (!ratingAvailable) return
        val scope = ratingScope
        val board = change(ratingBoard)
        // A temporary direction must not pin the next launch to one style.
        val current = board.practice
        if (current != sessionPractice[scope]) {
            sessionPractice = if (current == null) sessionPractice - scope else sessionPractice + (scope to current)
        }
        updateModules { it.update(scope) { board.copy(practice = null) } }
    }

    fun isQueued(ref: ChartRef): Boolean = ref in ratingBoard.waiting.charts

    fun setQueued(selected: Boolean, chart: ChartRef, scope: String, intent: PlayIntent? = null): Boolean {
        if (!ratingAvailable || scope != ratingScope || isRestoringCachedRecords) return false
        if (selected) {
            val input = ratingInput
            val song = chart.resolve(input) ?: return false
            if (ScoreRecommender.hasScoreConflict(song, chart.index, input.recordsByKey, input.best50)) return false
        }
        updateRatingBoard { it.withWaiting(it.waiting.setting(selected, chart, intent)) }
        return isQueued(chart) == selected
    }

    fun removeUnresolvedPin(key: String, scope: String) {
        if (scope == ratingScope) updateRatingBoard { it.withWaiting(it.waiting.removingUnresolved(key)) }
    }

    private fun updateModules(change: (RatingModules) -> RatingModules) {
        val current = ratingModules ?: return
        val updated = change(current)
        if (updated == current) return
        val raw = kotlinx.serialization.json.Json.encodeToString(updated)
        prefs.edit().putString(PreferenceKeys.ratingModules, raw).apply()
        ratingModules = updated
    }

    fun resetUnreadableRatingModules() {
        if (!needsRatingRepair) return
        val raw = prefs.getString(PreferenceKeys.ratingModules, null) ?: return
        if (RatingModules.restore(raw) != null) return
        val empty = RatingModules().resetProfiles()
        prefs.edit().putString(PreferenceKeys.ratingModules + ".backup", raw)
            .putString(PreferenceKeys.ratingModules, kotlinx.serialization.json.Json.encodeToString(empty))
            .apply()
        ratingModules = empty
        sessionPractice = emptyMap()
    }

    private fun inheritPlanIfNeeded() {
        if (ratingAvailable) updateModules { modules ->
            val ids = identities.map { it.id }
            modules.finishGuestQueue(ids).inherit(ids, legacyDevicePins, legacyDeviceExclusions)
                .upgradeQueues(serverRegion, if (catalogRegion == serverRegion) songsById else emptyMap())
        }
    }

    private var _searchHistory: List<String> by mutableStateOf(emptyList())
    var searchHistory: List<String>
        get() = _searchHistory
        set(value) {
            if (_searchHistory != value) {
                _searchHistory = value
                prefs.edit()
                    .putString(PreferenceKeys.searchHistory, MaimaiAPI.json.encodeToString(value))
                    .apply()
            }
        }

    var identities: List<PlayerIdentity> by mutableStateOf(emptyList())
        private set

    // A failure from a previous profile selection must not repopulate the notice.
    private var identitySelectionEpoch = 0L
    private var selectedIdentityId: String? by mutableStateOf(null)
    var activeIdentityId: String?
        get() = selectedIdentityId
        private set(value) {
            if (selectedIdentityId == value) return
            ratingSync.reset()
            identitySelectionEpoch += 1
            lastSyncFailure = null
            selectedIdentityId = value
        }

    val activeIdentity: PlayerIdentity?
        get() {
            val id = activeIdentityId ?: return null
            return identities.firstOrNull { it.id == id }
        }

    val isLoggedIn: Boolean
        get() = activeIdentity != null

    private var _serverRegion: MaimaiConstants.ServerRegion by mutableStateOf(MaimaiConstants.ServerRegion.CN)
    var serverRegion: MaimaiConstants.ServerRegion
        get() = _serverRegion
        private set(value) {
            if (_serverRegion != value) {
                ratingSync.invalidateComparison()
                _serverRegion = value
                prefs.edit().putString(PreferenceKeys.serverRegion, value.rawValue).apply()
            }
        }

    private var _lastCNCatalogSyncEpochMs: Long? by mutableStateOf(null)
    var lastCNCatalogSyncEpochMs: Long?
        get() = _lastCNCatalogSyncEpochMs
        private set(value) {
            _lastCNCatalogSyncEpochMs = value
            writeOptionalEpochMs(PreferenceKeys.cnCatalogSync, value)
        }

    private var lastAliasSyncEpochMs: Long?
        get() = readOptionalEpochMs(PreferenceKeys.aliasSync)
        set(value) = writeOptionalEpochMs(PreferenceKeys.aliasSync, value)

    private var lastPlateSyncEpochMs: Long?
        get() = readOptionalEpochMs(PreferenceKeys.plateSync)
        set(value) = writeOptionalEpochMs(PreferenceKeys.plateSync, value)

    private var _lastZetarakuSyncEpochMs: Long? by mutableStateOf(null)
    var lastZetarakuSyncEpochMs: Long?
        get() = _lastZetarakuSyncEpochMs
        private set(value) {
            _lastZetarakuSyncEpochMs = value
            writeOptionalEpochMs(PreferenceKeys.zetarakuSync, value)
        }

    private var _lastChartStatsSyncEpochMs: Long? by mutableStateOf(null)
    var lastChartStatsSyncEpochMs: Long?
        get() = _lastChartStatsSyncEpochMs
        private set(value) {
            _lastChartStatsSyncEpochMs = value
            writeOptionalEpochMs(PreferenceKeys.chartStatsSync, value)
        }

    private var _lastVersionCheckIndex: Int by mutableIntStateOf(0)
    var lastVersionCheckIndex: Int
        get() = _lastVersionCheckIndex
        set(value) {
            if (_lastVersionCheckIndex != value) {
                _lastVersionCheckIndex = value
                prefs.edit().putInt(PreferenceKeys.lastVersionCheck, value).apply()
            }
        }

    private var _lastVersionCheckIntlIndex: Int by mutableIntStateOf(0)
    var lastVersionCheckIntlIndex: Int
        get() = _lastVersionCheckIntlIndex
        set(value) {
            if (_lastVersionCheckIntlIndex != value) {
                _lastVersionCheckIntlIndex = value
                prefs.edit().putInt(PreferenceKeys.lastVersionCheckIntl, value).apply()
            }
        }

    private var _lastVersionCheckJpIndex: Int by mutableIntStateOf(0)
    var lastVersionCheckJpIndex: Int
        get() = _lastVersionCheckJpIndex
        set(value) {
            if (_lastVersionCheckJpIndex != value) {
                _lastVersionCheckJpIndex = value
                prefs.edit().putInt(PreferenceKeys.lastVersionCheckJp, value).apply()
            }
        }

    private var _lastLevelCheckIndex: Int by mutableIntStateOf(0)
    var lastLevelCheckIndex: Int
        get() = _lastLevelCheckIndex
        set(value) {
            if (_lastLevelCheckIndex != value) {
                _lastLevelCheckIndex = value
                prefs.edit().putInt(PreferenceKeys.lastLevelCheck, value).apply()
            }
        }

    private var _lastVersionCheckScopeId: String? by mutableStateOf(null)
    var lastVersionCheckScopeId: String?
        get() = _lastVersionCheckScopeId
        set(value) {
            if (_lastVersionCheckScopeId != value) {
                _lastVersionCheckScopeId = value
                writeOptionalString(PreferenceKeys.lastVersionCheckScopeId, value)
            }
        }

    private var _lastVersionCheckIntlScopeId: String? by mutableStateOf(null)
    var lastVersionCheckIntlScopeId: String?
        get() = _lastVersionCheckIntlScopeId
        set(value) {
            if (_lastVersionCheckIntlScopeId != value) {
                _lastVersionCheckIntlScopeId = value
                writeOptionalString(PreferenceKeys.lastVersionCheckIntlScopeId, value)
            }
        }

    private var _lastVersionCheckJpScopeId: String? by mutableStateOf(null)
    var lastVersionCheckJpScopeId: String?
        get() = _lastVersionCheckJpScopeId
        set(value) {
            if (_lastVersionCheckJpScopeId != value) {
                _lastVersionCheckJpScopeId = value
                writeOptionalString(PreferenceKeys.lastVersionCheckJpScopeId, value)
            }
        }

    // In-memory session state across navigation push/pop and bottom tab switches
    var checklistDisplayMode: CheckDisplayMode by mutableStateOf(CheckDisplayMode.SSS)
    var checklistOnlyUnfinished: Boolean by mutableStateOf(false)
    var versionCheckDifficulty: DifficultyType by mutableStateOf(DifficultyType.MASTER)

    var activeVersionCheckIndex: Int
        get() = when (serverRegion) {
            MaimaiConstants.ServerRegion.CN -> lastVersionCheckIndex
            MaimaiConstants.ServerRegion.INTL -> lastVersionCheckIntlIndex
            MaimaiConstants.ServerRegion.JP -> lastVersionCheckJpIndex
        }
        set(value) {
            when (serverRegion) {
                MaimaiConstants.ServerRegion.CN -> lastVersionCheckIndex = value
                MaimaiConstants.ServerRegion.INTL -> lastVersionCheckIntlIndex = value
                MaimaiConstants.ServerRegion.JP -> lastVersionCheckJpIndex = value
            }
        }

    var activeVersionCheckScopeId: String?
        get() = when (serverRegion) {
            MaimaiConstants.ServerRegion.CN -> lastVersionCheckScopeId
            MaimaiConstants.ServerRegion.INTL -> lastVersionCheckIntlScopeId
            MaimaiConstants.ServerRegion.JP -> lastVersionCheckJpScopeId
        }
        set(value) {
            when (serverRegion) {
                MaimaiConstants.ServerRegion.CN -> lastVersionCheckScopeId = value
                MaimaiConstants.ServerRegion.INTL -> lastVersionCheckIntlScopeId = value
                MaimaiConstants.ServerRegion.JP -> lastVersionCheckJpScopeId = value
            }
        }

    val displayPlayerName: String
        get() = activeIdentity?.primaryDisplayName ?: "Player"

    val activeB50PlayerName: String
        get() = activeIdentity?.b50PlayerName ?: "Player"

    fun updateCustomNickname(raw: String, identityId: String) {
        if (credentialStoreLoadFailed) return
        val lower = identityId.lowercase(Locale.ROOT)
        val trimmed = raw.trim()
        storeScope.launch {
            updateIdentity(lower) { it.copy(customNickname = trimmed) }
        }
    }


    var cnPlateCheckGroups: List<CNPlateRuleGroup> by mutableStateOf(emptyList())
        private set

    var activePlateScopes: List<PlateCheckScope> by mutableStateOf(emptyList())
        private set

    private fun rebuildPlateScopeCache() {
        val sourceSongs = cnSongs.ifEmpty { songs }
        val list = appendingCurrentCNPlateGroups(
            officialGroups = plateCatalog?.groups.orEmpty(),
            songs = sourceSongs
        )
        cnPlateCheckGroups = list
        val scopes = LXNSCatalogConverter.buildPlateScopes(
            region = serverRegion,
            cnPlateGroups = list,
            activeSongs = songs,
            zetarakuVersions = zetarakuCatalog?.versions
        )
        if (activePlateScopes != scopes) ratingSync.reproject()
        activePlateScopes = scopes
        if (activeVersionCheckScopeId == null && activePlateScopes.isNotEmpty()) {
            activeVersionCheckScopeId = migrateLegacyPlateScopeId(
                legacyIndex = activeVersionCheckIndex,
                scopes = activePlateScopes
            )
        }
    }

    val lastCatalogSyncText: String?
        get() {
            val latest = when {
                lastCNCatalogSyncEpochMs != null && lastZetarakuSyncEpochMs != null ->
                    max(lastCNCatalogSyncEpochMs!!, lastZetarakuSyncEpochMs!!)
                lastCNCatalogSyncEpochMs != null -> lastCNCatalogSyncEpochMs
                lastZetarakuSyncEpochMs != null -> lastZetarakuSyncEpochMs
                else -> null
            }
            return latest?.let(::formatSyncTimestamp)
        }

    private val cachedSongsFile: File get() = File(appFilesDir, "songdata.json")
    private val cachedPlatesFile: File get() = File(appFilesDir, "plate_rules.json")
    private val cachedOverseasFile: File get() = File(appFilesDir, "catalog_overseas.json")
    private val cachedZetarakuFile: File get() = File(appFilesDir, "zetaraku_data.json")
    private val cachedDXDataIdMapFile: File get() = File(appFilesDir, "dxdata_id_map.json")
    private val cachedStatsFile: File get() = File(appFilesDir, "chart_stats.json")

    init {
        CatalogCDN.initialize(appContext)
        CatalogAssets.initialize(appContext)
        SyncDiagnostics.configure(appFilesDir)
        PreferenceKeys.ensureDefaultBooleans(prefs)
        PreferenceKeys.removeRetiredKeys(prefs)

        _favoriteIds = prefs.getStringSet(PreferenceKeys.favorites, null)?.toSet() ?: emptySet()
        // Pinned wins any corrupt overlap so the two lists stay exclusive.
        val loadedPinned = prefs.getStringSet(PreferenceKeys.recommendPinnedCharts, null)?.toSet() ?: emptySet()
        legacyDevicePins = loadedPinned
        legacyDeviceExclusions = (prefs.getStringSet(PreferenceKeys.recommendExcludedCharts, null)?.toSet()
            ?: emptySet()) - loadedPinned
        _searchHistory = prefs.getString(PreferenceKeys.searchHistory, null)?.let { raw ->
            runCatching { MaimaiAPI.json.decodeFromString<List<String>>(raw) }.getOrNull()
        } ?: emptyList()

        val loaded = AccountCredentialStore.loadOrMigrateIdentities(appContext, prefs)
        credentialStoreLoadFailed = loaded.loadFailed
        var initialIdentities = loaded.identities
        if (!loaded.loadFailed) {
            val legacyUseDF = prefs.getBoolean(PreferenceKeys.useDFNickname, true)
            val legacyCustom = prefs.getString(PreferenceKeys.customNickname, null).orEmpty()
            val migrated = ScoreSyncEngine.migrateLegacyB50Nickname(
                identities = initialIdentities,
                legacyUseProberNickname = legacyUseDF,
                legacyCustomNickname = legacyCustom
            )
            var savedMigrated = true
            if (migrated.didChange) {
                initialIdentities = migrated.identities
                savedMigrated = AccountCredentialStore.saveIdentities(appContext, initialIdentities)
            }
            if (!migrated.didChange || savedMigrated) {
                prefs.edit()
                    .remove(PreferenceKeys.useDFNickname)
                    .remove(PreferenceKeys.customNickname)
                    .apply()
            }
        }
        identities = initialIdentities
        activeIdentityId = loaded.activeIdentityId
        AccountCredentialStore.deleteSelfHostedEndpointConfig(appContext)
        selfHostedConfig = SyncServiceConfig.builtIn()

        _serverRegion = MaimaiConstants.ServerRegion.fromRawValue(
            prefs.getString(PreferenceKeys.serverRegion, null)
        )

        _lastCNCatalogSyncEpochMs = readOptionalEpochMs(PreferenceKeys.cnCatalogSync)
        _lastZetarakuSyncEpochMs = readOptionalEpochMs(PreferenceKeys.zetarakuSync)
        _lastChartStatsSyncEpochMs = readOptionalEpochMs(PreferenceKeys.chartStatsSync)

        _lastVersionCheckIndex = prefs.getInt(PreferenceKeys.lastVersionCheck, 0)
        _lastVersionCheckIntlIndex = prefs.getInt(PreferenceKeys.lastVersionCheckIntl, 0)
        _lastVersionCheckJpIndex = prefs.getInt(PreferenceKeys.lastVersionCheckJp, 0)
        _lastVersionCheckScopeId = prefs.getString(PreferenceKeys.lastVersionCheckScopeId, null)
        _lastVersionCheckIntlScopeId = prefs.getString(PreferenceKeys.lastVersionCheckIntlScopeId, null)
        _lastVersionCheckJpScopeId = prefs.getString(PreferenceKeys.lastVersionCheckJpScopeId, null)
        _lastLevelCheckIndex = prefs.getInt(PreferenceKeys.lastLevelCheck, 0)
        val os = android.os.Build.VERSION.RELEASE.substringBefore('.').toIntOrNull() ?: 0
        val edge = if (EdgeServiceConfig.builtIn().isConfigured) "on" else "off"
        val telemetry = if (enableAnonymousTelemetry) "on" else "off"
        SyncDiagnostics.record(operation = "app_launch", message =
            "启动应用（v${BuildConfig.VERSION_NAME} / Android$os / 区服:${serverRegion.rawValue} / 档案:${identities.size} / 当前渠道:${channelsSummary(activeIdentity)} / Edge:$edge / 统计:$telemetry）")
    }

    // Bootstrap & Local Caching

    fun launchBootstrap() {
        storeScope.launch {
            bootstrap()
        }
    }

    suspend fun bootstrap() = withContext(Dispatchers.Main.immediate) {
        if (bootstrapPhase != AppBootstrapPhase.IDLE) return@withContext
        bootstrapPhase = AppBootstrapPhase.STARTING
        val bundledTags = async(Dispatchers.IO) {
            try {
                appContext.assets.open("chart_tags_v1.json").bufferedReader().use {
                    ChartTagIndex.decode(it.readText())
                }
            } catch (_: IOException) {
                ChartTagIndex.empty
            } catch (_: IllegalArgumentException) {
                ChartTagIndex.empty
            }
        }
        loadLocalCaches()
        chartTags = bundledTags.await()
        ratingSync.reproject()
        val saved = if (prefs.contains(PreferenceKeys.catalogDownloadsEnabled)) {
            prefs.getBoolean(PreferenceKeys.catalogDownloadsEnabled, false)
        } else null
        catalogSetup.restore(saved, hasCoverPacks = saved == null && CatalogAssets.hasCoverPacks())
        if (catalogSetupPhase == CatalogSetupPhase.READY) startServices()
    }

    @MainThread
    fun chooseInitialDownload(download: Boolean) {
        if (catalogSetup.choose(download)) startServices()
    }

    @MainThread
    fun continueInBackground() {
        catalogSetup.continueInBackground()
    }

    private fun startServices() {
        startCatalogDownload(manual = false)
        storeScope.launch { checkLaunchUpdates() }
    }

    @MainThread
    fun catalogNetworkChanged(route: Long?) {
        catalogSetup.networkChanged(route, retryDate = {
            CatalogSyncTarget.entries.mapNotNull { target ->
                target.retryDate(readOptionalEpochMs(target.retryKey))
            }.maxOrNull()
        }, start = { startCatalogDownload(manual = false) })
    }

    val isRetryingCatalogResources: Boolean get() = catalogSetup.retrying

    @MainThread
    fun retryCatalogResources() {
        if (syncNotice?.kind != DataSyncNotice.Kind.RESOURCES || catalogSetup.retrying) return
        if (catalogActivity.busy || statsActivity.busy || isFetchingCNSongs || isFetchingZetaraku) {
            syncNotice = DataSyncNotice(DataSyncNotice.Kind.RESOURCES, CatalogSyncActivity.BUSY_MESSAGE)
            return
        }
        startCatalogDownload(manual = true, retry = true)
    }

    private fun startCatalogDownload(manual: Boolean, retry: Boolean = false): Deferred<Unit>? =
        catalogSetup.download(manual = manual, retry = retry, covers = {
            if (manual) CatalogAssets.updateCovers() else CatalogAssets.prepareCoversChecked()
        }, metadata = { refreshCatalogMetadata(manual = manual) }, overseasMap = dxDataIdMap, missingMetadata = {
            prefs.getBoolean(PreferenceKeys.aliasesPending, false) || CatalogSyncTarget.entries.any {
                catalogLastSync(it) == null || readOptionalEpochMs(it.retryKey) != null
            }
        }, notice = {
            if (it != null || syncNotice?.kind == DataSyncNotice.Kind.RESOURCES) syncNotice = it
        })

    suspend fun downloadCatalogResources() = withContext(Dispatchers.Main.immediate) {
        startCatalogDownload(manual = true)?.await()
        Unit
    }

    private suspend fun refreshCatalogMetadata(manual: Boolean) {
        val batch = CatalogSync(if (manual) CatalogRequest.RETRY_INCOMPLETE else CatalogRequest.AUTOMATIC)
        runCatalogBranches(
            { syncCatalogs(batch, notifySettings = false, silent = true) },
            { syncStats(batch, notifySettings = false, silent = true) }
        )
        // A cached, still valid image index can mask an unsuccessful release probe.
        catalogSetup.manifestUnavailable = batch.manifestUnavailable()
    }

    private suspend fun checkLaunchUpdates() {
        // Only the unrelated bootstrap and app-update checks are delayed.
        delay(SyncPolicy.BOOTSTRAP_DELAY_MS)
        coroutineScope {
            val bootstrapJob = async { refreshBootstrapIfNeeded() }
            val updateJob = async { checkAppUpdateIfNeeded(manual = false, ignoreInterval = true) }
            updateJob.await()
            bootstrapJob.await()
        }
        bootstrapPhase = AppBootstrapPhase.READY
    }

    suspend fun refreshBootstrapIfNeeded(force: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        if (!catalogSetup.hasDecision) return@withContext
        bootstrapService.refreshIfNeeded(force)
        applyBootstrapState()
    }

    fun dismissAnnouncement(announcement: AppAnnouncement) {
        bootstrapService.dismiss(announcement)
        applyBootstrapState()
    }

    private fun applyBootstrapState() {
        globalAnnouncement = bootstrapService.announcement("global")
        syncAnnouncement = bootstrapService.announcement("sync")
        disabledEdgeFeatures = bootstrapService.disabledFeatures
    }

    fun checkAppUpdateOnForeground() {
        storeScope.launch {
            retryCredentialStoreIfNeeded()
            checkAppUpdateIfNeeded(manual = false)
        }
    }

    suspend fun checkAppUpdateIfNeeded(manual: Boolean, ignoreInterval: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        if (!catalogSetup.hasDecision || isCheckingAppUpdate) return@withContext
        val nowMs = System.currentTimeMillis()
        if (!manual && !ignoreInterval) {
            val lastMs = prefs.getLong(PreferenceKeys.appUpdateCheck, 0L)
            if (!bootstrapPhase.foregroundUpdateDue(lastMs, nowMs)) return@withContext
        }

        val start = startDiagnostic("update_check", "开始检查更新（${if (manual) "手动" else "自动"}）")
        isCheckingAppUpdate = true
        try {
            if (manual) {
                appUpdateMessage = null
                appUpdateToast = null
            }
            val currentShort = BuildConfig.VERSION_NAME
            val check = bootstrapService.latestRelease(manual, currentShort, BuildConfig.VERSION_CODE, knownAppUpdate)
            applyBootstrapState()
            val latest = check.release
            val source = check.source.name.lowercase(Locale.ROOT)
            if (check.source != BootstrapService.ReleaseSource.CACHE) {
                prefs.edit().putLong(PreferenceKeys.appUpdateCheck, System.currentTimeMillis()).apply()
            }
            latestKnownRelease = latest
            val isNewer = latest.isNewerThan(currentShort, BuildConfig.VERSION_CODE)
            finishDiagnostic("update_check", if (isNewer) "发现新版本（来源：$source）" else "当前已是最新版本", start)
            if (isNewer) {
                val ignored = prefs.getString(PreferenceKeys.ignoredAppUpdateVersion, null)
                if (manual || ignored != latest.id) {
                    if (!manual && appUpdateBlockerCount > 0) {
                        pendingAppUpdate = latest
                    } else {
                        pendingAppUpdate = null
                        availableAppUpdate = latest
                    }
                }
            } else if (manual) {
                appUpdateToast = "当前已是最新版本（v$currentShort (${BuildConfig.VERSION_CODE})）"
            }
        } catch (error: Throwable) {
            recordDiagnosticFailure(operation = "update_check", error = error, start = start, message = "检查更新失败")
            if (error is CancellationException) throw error
            if (manual) {
                appUpdateMessage = "检查更新失败，请检查网络连接后重试"
            }
        } finally {
            isCheckingAppUpdate = false
        }
    }

    fun beginAppUpdatePresentationBlock() {
        appUpdateBlockerCount += 1
    }

    fun endAppUpdatePresentationBlock() {
        appUpdateBlockerCount = max(0, appUpdateBlockerCount - 1)
        if (appUpdateBlockerCount == 0) {
            val deferred = pendingAppUpdate ?: return
            pendingAppUpdate = null
            if (availableAppUpdate == null) {
                availableAppUpdate = deferred
            }
        }
    }

    fun ignoreAppUpdate(release: AppReleaseInfo) {
        prefs.edit().putString(PreferenceKeys.ignoredAppUpdateVersion, release.id).apply()
        availableAppUpdate = null
        pendingAppUpdate = null
    }

    private data class LocalCaches(
        val overseasNeedsRefresh: Boolean,
        val songSeed: ByteArray?,
        val plateSeed: ByteArray?,
        val songs: List<SongData>? = null,
        val plates: CNPlateCatalog? = null,
        val zetaraku: ZetarakuCatalog? = null,
        val dxIdMap: DXDataIdMap? = null,
        val stats: ChartStatsResponse? = null,
    )

    private data class SongSnapshot(
        val songs: List<SongData>,
        val songsById: Map<Int, SongData>,
        val levelCheckBuckets: Map<String, List<LevelCheckDSBucket>>,
    )

    private suspend fun cacheSeed(file: File, bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            runCatching { writeBytesAtomically(file, bytes) }.onFailure {
                SyncDiagnostics.record(operation = "catalog_sync", message = "内置数据缓存写入失败，继续使用内存数据")
            }
        }
    }

    private suspend fun loadLocalCaches() {
        val currentIdentityId = activeIdentityId
        recoverArchives()

        val caches = withContext(Dispatchers.IO) {
            var songSeed: ByteArray? = null
            var plateSeed: ByteArray? = null
            fun decodeSongs(bytes: ByteArray) = MaimaiAPI.json
                .decodeFromString<List<SongData>>(bytes.decodeToString(throwOnInvalidSequence = true)).takeIf { it.isNotEmpty() }
            fun decodePlates(bytes: ByteArray) = MaimaiAPI.json
                .decodeFromString<CNPlateCatalog>(bytes.decodeToString(throwOnInvalidSequence = true)).takeIf { it.groups.isNotEmpty() }
            val loadedSongs = runCatching { decodeSongs(cachedSongsFile.readBytes()) }.getOrNull() ?: runCatching {
                val bytes = appContext.assets.open("songdata_seed.json").use { it.readBytes() }
                decodeSongs(bytes)?.also { songSeed = bytes }
            }.getOrNull()
            val loadedPlates = runCatching { decodePlates(cachedPlatesFile.readBytes()) }.getOrNull() ?: runCatching {
                val bytes = appContext.assets.open("plate_rules_seed.json").use { it.readBytes() }
                decodePlates(bytes)?.also { plateSeed = bytes }
            }.getOrNull()

            val expectsPair = prefs.contains(CatalogSyncTarget.OVERSEAS.versionKey) || prefs.contains(CatalogSyncTarget.OVERSEAS.originKey)
            val overseas = CatalogSync.localOverseas(cachedOverseasFile, cachedZetarakuFile, cachedDXDataIdMapFile, expectsPair)
            val loadedStats = if (cachedStatsFile.exists()) {
                runCatching {
                    MaimaiAPI.json.decodeFromString<ChartStatsResponse>(cachedStatsFile.readText(Charsets.UTF_8))
                }.getOrNull()
            } else {
                null
            }

            LocalCaches(
                overseasNeedsRefresh = overseas.needsRefresh,
                songSeed = songSeed,
                plateSeed = plateSeed,
                songs = loadedSongs,
                plates = loadedPlates,
                zetaraku = overseas.catalog,
                dxIdMap = overseas.idMap,
                stats = loadedStats?.takeIf { CatalogPolicy.usableStats(it) > 0 },
            )
        }

        if (caches.songSeed != null || caches.songs == null) {
            lastCNCatalogSyncEpochMs = null
            lastAliasSyncEpochMs = null
        }
        if (caches.songs?.any { !it.alias.isNullOrEmpty() } != true) lastAliasSyncEpochMs = null
        if (caches.plateSeed != null || caches.plates == null) lastPlateSyncEpochMs = null
        if (caches.overseasNeedsRefresh) lastZetarakuSyncEpochMs = null
        if (caches.stats == null) lastChartStatsSyncEpochMs = null
        plateCatalog = caches.plates
        zetarakuCatalog = caches.zetaraku
        dxDataIdMap = caches.dxIdMap
        var cnSnapshot: SongSnapshot? = null
        if (caches.songs != null) {
            cnSnapshot = storeCNBaseline(caches.songs)
        }

        val epoch = regionEpoch
        when (serverRegion) {
            MaimaiConstants.ServerRegion.CN -> {
                cnSnapshot?.let { applySnapshot(it, epoch = epoch) }
            }
            MaimaiConstants.ServerRegion.INTL, MaimaiConstants.ServerRegion.JP -> {
                zetarakuCatalog?.let { catalog ->
                    applyZetarakuCatalog(catalog, region = serverRegion, epoch = epoch)
                }
            }
        }
        rebuildPlateScopeCache()

        caches.stats?.let(::applyChartStats)
        if (cnSnapshot == null) prepareArchives(emptyMap())
        if (currentIdentityId != null && activeIdentityId == currentIdentityId && recordsEpoch == 0) {
            restoreArchive(currentIdentityId, 0)
        }
        // Seeds are immediately usable but never count as successful remote refreshes.
        caches.songSeed?.let { cacheSeed(cachedSongsFile, it) }
        caches.plateSeed?.let { cacheSeed(cachedPlatesFile, it) }
        inheritPlanIfNeeded()
        isLoadingLocalData = false
    }

    private val cnProjection by lazy {
        CatalogPolicy.CNProjection { LXNSCatalogConverter.loadCN2027DSFallback(appContext) }
    }

    private suspend fun storeCNBaseline(rawList: List<SongData>): SongSnapshot {
        val zCatalog = zetarakuCatalog
        val (rawSnapshot, displaySnapshot) = withContext(Dispatchers.Default) {
            val baseline = cnProjection.baseline(rawList, zCatalog)
            val raw = buildSnapshotSync(baseline)
            val display = buildSnapshotSync(cnProjection.display(baseline))
            raw to display
        }
        cnSongs = rawSnapshot.songs
        cnSongsById = displaySnapshot.songsById
        prepareArchives(cnSongsById)
        return displaySnapshot
    }

    private fun applySnapshot(snapshot: SongSnapshot, epoch: Int? = null) {
        if (epoch != null && regionEpoch != epoch) return
        projectionEpoch++
        songs = snapshot.songs
        songsById = snapshot.songsById
        levelCheckBuckets = snapshot.levelCheckBuckets
        catalogRegion = serverRegion
        updateModules { it.upgradeQueues(serverRegion, snapshot.songsById) }
        catalogRevision += 1
        ratingSync.reproject()
        rebuildPlateScopeCache()
    }

    private suspend fun applySongs(list: List<SongData>, epoch: Int? = null) {
        val projection = ++projectionEpoch
        val snapshot = withContext(Dispatchers.Default) {
            buildSnapshotSync(cnProjection.display(list))
        }
        if (projection != projectionEpoch) return
        applySnapshot(snapshot, epoch = epoch)
    }

    private suspend fun applyZetarakuCatalog(
        catalog: ZetarakuCatalog,
        region: MaimaiConstants.ServerRegion,
        epoch: Int? = null
    ): Int? {
        val projection = ++projectionEpoch
        val cnRef = cnSongs
        val idMap = dxDataIdMap
        val (snapshot, migrations) = withContext(Dispatchers.Default) {
            val output = ZetarakuCatalogConverter.convertWithMigrations(
                catalog = catalog,
                region = region,
                cnReference = cnRef,
                dxIdMap = idMap
            )
            buildSnapshotSync(output.songs) to output.migratedIdPairs
        }
        if (epoch != null && regionEpoch != epoch) return null
        if (projection != projectionEpoch) return null
        migrateFavoriteIdsIfNeeded(migrations)
        applySnapshot(snapshot, epoch = epoch)
        return projectionEpoch
    }

    private fun migrateFavoriteIdsIfNeeded(pairs: List<ZetarakuCatalogConverter.MigratedIdPair>) {
        if (favoriteIds.isEmpty() || pairs.isEmpty()) return
        val updated = favoriteIds.toMutableSet()
        var changed = false
        for (pair in pairs) {
            if (updated.remove(pair.legacyId)) {
                updated.add(pair.resolvedId)
                changed = true
            }
        }
        if (changed) {
            favoriteIds = updated
        }
    }

    private fun applyChartStats(response: ChartStatsResponse) {
        val map = HashMap<Int, List<ChartStatEntry>>(response.charts.size)
        for ((key, value) in response.charts) {
            val id = key.toIntOrNull()
            if (id != null) {
                map[id] = value
            }
        }
        chartStats = map
        chartDiffStats = response.diffData ?: emptyMap()
    }

    private fun setRecordsSnapshot(list: List<ProberRecord>, ownerIdentityId: String?) {
        val map = HashMap<String, ProberRecord>(list.size)
        for (rec in list) {
            map["${rec.songId}_${rec.levelIndex}"] = rec
        }
        recordsByKey = map
        recordsOwnerIdentityId = ownerIdentityId?.lowercase(Locale.ROOT)
        _records = list
    }

    private fun setCachedRecords(list: List<ProberRecord>, ownerIdentityId: String?) {
        ratingSync.reset()
        setRecordsSnapshot(list, ownerIdentityId)
    }

    private fun canActivateAfterBinding(id: String) =
        activeIdentityId != id && activeRatingRequest?.selectionEpoch == identitySelectionEpoch

    // Server Region Switching & Multi-Tier Throttled Sync

    suspend fun switchServerRegion(newRegion: MaimaiConstants.ServerRegion) {
        val epoch = withContext(Dispatchers.Main.immediate) {
            if (newRegion == serverRegion) return@withContext null
            SyncDiagnostics.record(operation = "action", message = "切换游戏区服：${serverRegion.rawValue} -> ${newRegion.rawValue}")
            regionEpoch += 1
            serverRegion = newRegion
            syncNotice = null
            if (newRegion != MaimaiConstants.ServerRegion.CN && zetarakuCatalog == null) {
                songs = emptyList()
                songsById = emptyMap()
                levelCheckBuckets = emptyMap()
                catalogRegion = newRegion
                catalogRevision += 1
                rebuildPlateScopeCache()
            }
            regionEpoch
        } ?: return

        storeScope.async {
            if (regionEpoch != epoch) return@async
            when (newRegion) {
                MaimaiConstants.ServerRegion.CN -> applySongs(cnSongs, epoch = epoch)
                MaimaiConstants.ServerRegion.INTL, MaimaiConstants.ServerRegion.JP -> {
                    zetarakuCatalog?.let { applyZetarakuCatalog(it, region = newRegion, epoch = epoch) }
                    if (regionEpoch == epoch && catalogSetup.enabled) refreshZetarakuIfStale()
                }
            }
        }.await()
    }

    private fun catalogLastSync(target: CatalogSyncTarget): Long? = when (target) {
        CatalogSyncTarget.SONGS -> lastCNCatalogSyncEpochMs.takeIf { cnSongs.isNotEmpty() }
        CatalogSyncTarget.ALIASES -> lastAliasSyncEpochMs.takeIf { cnSongs.isNotEmpty() }
        CatalogSyncTarget.PLATE -> lastPlateSyncEpochMs.takeIf { plateCatalog != null }
        CatalogSyncTarget.OVERSEAS -> lastZetarakuSyncEpochMs.takeIf { zetarakuCatalog != null }
        CatalogSyncTarget.STATS -> lastChartStatsSyncEpochMs.takeIf { chartStats.isNotEmpty() }
    }

    private fun catalogMode(
        target: CatalogSyncTarget, now: Long, request: CatalogRequest = CatalogRequest.AUTOMATIC,
        backfill: Boolean = false, publication: CatalogRelease? = null,
        reapplyAliases: Boolean = false
    ) = target.mode(
        lastSync = catalogLastSync(target), attempted = readOptionalEpochMs(target.retryKey), now = now,
        request = request, backfill = backfill, signedVersion = prefs.getLong(target.versionKey, 0L),
        originVersion = prefs.getLong(target.originKey, -1L).takeIf { it >= 0L },
        publication = publication, reapplyAliases = reapplyAliases, overseasMap = dxDataIdMap
    )

    private suspend fun recordCatalogFailure(target: CatalogSyncTarget) {
        currentCoroutineContext().ensureActive()
        writeOptionalEpochMs(target.retryKey, System.currentTimeMillis())
    }

    private fun commitCatalogSync(target: CatalogSyncTarget, source: CatalogSyncSource) {
        val now = System.currentTimeMillis()
        val label = when (source) {
            is CatalogSyncSource.Signed -> {
                prefs.edit().putLong(target.versionKey, source.version).remove(target.originKey).remove(target.retryKey).apply()
                "CDN ${source.version}"
            }
            is CatalogSyncSource.Origin -> {
                prefs.edit().putLong(target.originKey, source.observedVersion).remove(target.versionKey)
                    .remove(target.retryKey).apply()
                "原站"
            }
        }
        when (target) {
            CatalogSyncTarget.SONGS -> lastCNCatalogSyncEpochMs = now
            CatalogSyncTarget.ALIASES -> lastAliasSyncEpochMs = now
            CatalogSyncTarget.PLATE -> lastPlateSyncEpochMs = now
            CatalogSyncTarget.OVERSEAS -> lastZetarakuSyncEpochMs = now
            CatalogSyncTarget.STATS -> lastChartStatsSyncEpochMs = now
        }
        SyncDiagnostics.record(operation = "catalog_sync", message = "已保存 ${target.name.lowercase()}（$label）")
    }

    suspend fun refreshCatalog(force: Boolean) = syncAllCatalogsAndRules(force)

    suspend fun syncAllCatalogsAndRules(force: Boolean = false, notifySettings: Boolean = false) =
        CatalogPolicy.runRefresh(storeScope) {
            syncCatalogs(CatalogSync(if (force) CatalogRequest.MANUAL else CatalogRequest.AUTOMATIC), notifySettings)
        }

    private suspend fun syncCatalogs(batch: CatalogSync, notifySettings: Boolean, silent: Boolean = false) {
        if (isFetchingCNSongs || isFetchingZetaraku || isLoadingLocalData || !catalogSetup.allowsRefresh(batch.request.userInitiated)) {
            if (notifySettings) catalogSyncToast = CatalogSyncActivity.BUSY_MESSAGE
            return
        }
        if (!catalogActivity.begin(silent) { if (notifySettings) catalogSyncToast = it }) return
        try {
            val force = batch.request == CatalogRequest.MANUAL
            val publication = if (force) null else batch.publishedRelease()
            val now = System.currentTimeMillis()
            val songMode = catalogMode(CatalogSyncTarget.SONGS, now, batch.request,
                backfill = cnSongs.all { it.releaseDate == null }, publication = publication)
            val aliasMode = catalogMode(CatalogSyncTarget.ALIASES, now, batch.request, publication = publication,
                reapplyAliases = prefs.getBoolean(PreferenceKeys.aliasesPending, false))
            val replay = if (songMode != null && aliasMode == null) {
                catalogMode(CatalogSyncTarget.ALIASES, now, batch.request, publication = publication, reapplyAliases = true)
            } else null
            val plateMode = catalogMode(CatalogSyncTarget.PLATE, now, batch.request, publication = publication)
            val overseasMode = catalogMode(CatalogSyncTarget.OVERSEAS, now, batch.request,
                backfill = serverRegion != MaimaiConstants.ServerRegion.CN && dxDataIdMap?.versionConstantsByKey == null,
                publication = publication)
            if (songMode == null && aliasMode == null && plateMode == null && overseasMode == null) {
                if (notifySettings) catalogSyncToast = "当前已是最新数据"
                return
            }

            val start = startDiagnostic("catalog_sync", "开始曲库同步（${if (force) "手动" else "自动"}，区服：${serverRegion.rawValue}）")
            val previousPlate = plateCatalog
            val (cnResult, zErr, earlyProjection) = try {
                CatalogSync.syncRegions(
                    overseasMode = overseasMode,
                    cn = { performLXNSCatalogSync(batch, songMode, aliasMode, plateMode, replayAliases = replay) },
                    overseas = { performZetarakuSync(batch, it) },
                    publishIfEmpty = {
                        val catalog = zetarakuCatalog
                        if (catalog != null && CatalogSync.Overseas.needsFirstProjection(serverRegion, catalogRegion, songs)) {
                            applyZetarakuCatalog(catalog, region = serverRegion, epoch = regionEpoch)
                        } else null
                    }
                )
            } catch (error: Throwable) {
                recordDiagnosticFailure(operation = "catalog_sync", error = error, start = start, message = "曲库同步失败")
                throw error
            }
            val cnErr = cnResult.error

            // A failed refresh must not re-apply an old snapshot over a newer projection.
            val updatedOverseas = overseasMode != null && zErr == null
            if (cnResult.songs != null || updatedOverseas) {
                val cnSource = cnResult.songs ?: cnSongs
                val cnSnapshot = if (cnSource.isNotEmpty()) storeCNBaseline(cnSource) else null
                val catalog = zetarakuCatalog
                when {
                    serverRegion == MaimaiConstants.ServerRegion.CN && cnSnapshot != null ->
                        applySnapshot(cnSnapshot, epoch = regionEpoch)
                    serverRegion != MaimaiConstants.ServerRegion.CN && catalog != null &&
                        (cnResult.songs != null || earlyProjection != projectionEpoch) ->
                        applyZetarakuCatalog(catalog, region = serverRegion, epoch = regionEpoch)
                    else -> rebuildPlateScopeCache()
                }
            } else if (plateCatalog != previousPlate) {
                rebuildPlateScopeCache()
            }

            cnErr?.let { recordDiagnosticFailure(operation = "catalog_sync", channel = "lxns", error = it, start = start, message = "曲库同步失败") }
            zErr?.let { recordDiagnosticFailure(operation = "catalog_sync", error = it, start = start, message = "外服曲库同步失败") }
            val isCN = serverRegion == MaimaiConstants.ServerRegion.CN
            val updated = if (isCN) cnResult.primaryUpdated else updatedOverseas
            // A manual retry may only have refreshed a failed secondary dataset, e.g. aliases.
            if ((updated || (force && cnErr == null && zErr == null)) && syncNotice?.kind == DataSyncNotice.Kind.SONGS) {
                syncNotice = null
            }
            val regionError = if (isCN) {
                cnErr.takeIf { songMode?.allowOrigin == true && !cnResult.primaryUpdated }
            } else {
                zErr.takeIf { overseasMode?.allowOrigin == true }
            }
            if (cnErr == null && zErr == null) {
                finishDiagnostic("catalog_sync", "曲库同步完成（曲目=${songs.size}）", start)
                if (notifySettings) catalogSyncToast = "已更新至最新数据"
            } else if (catalogActivity.showsProgress && (force || regionError != null)) {
                val error = regionError ?: cnErr ?: zErr ?: return
                if (notifySettings) catalogSyncMessage = "部分数据同步失败：${error.message ?: "网络请求异常"}"
                showCatalogFailure(error, regionFetchFailed = regionError != null)
            }
        } finally {
            catalogActivity.finish()
            currentCoroutineContext().ensureActive()
            drainUnknownSongs()
        }
    }

    private fun showCatalogFailure(error: Throwable, regionFetchFailed: Boolean) {
        syncNotice = DataSyncNotice(DataSyncNotice.Kind.SONGS, CatalogPolicy.failureMessage(
            region = serverRegion, displayedRegion = catalogRegion,
            hasVisibleSongs = songs.any { it.isDisabled != true },
            regionFetchFailed = regionFetchFailed, detail = error.message ?: "网络请求异常"
        ))
    }

    private suspend fun refreshZetarakuIfStale() {
        if (isLoadingLocalData || catalogActivity.busy || isFetchingZetaraku || serverRegion == MaimaiConstants.ServerRegion.CN) return
        val mode = catalogMode(CatalogSyncTarget.OVERSEAS, System.currentTimeMillis(), backfill = dxDataIdMap?.versionConstantsByKey == null) ?: return
        isFetchingZetaraku = true
        try {
            val batch = CatalogSync()
            if (!mode.allowOrigin) {
                val publication = batch.publishedRelease()
                if (publication != null && !mode.accepts(publication, CatalogSync.Key.ZETARAKU)) return
            }
            val start = startDiagnostic("catalog_sync", "开始外服曲库同步（自动，区服：${serverRegion.rawValue}）")
            val err = try { performZetarakuSync(batch, mode) } catch (error: Throwable) {
                recordDiagnosticFailure(operation = "catalog_sync", error = error, start = start, message = "外服曲库同步失败")
                throw error
            }
            val catalog = zetarakuCatalog
            if (err == null && catalog != null && serverRegion != MaimaiConstants.ServerRegion.CN) {
                applyZetarakuCatalog(catalog, region = serverRegion, epoch = regionEpoch)
            }
            if (err != null) {
                recordDiagnosticFailure(operation = "catalog_sync", error = err, start = start, message = "外服曲库同步失败")
            } else {
                finishDiagnostic("catalog_sync", "外服曲库同步完成（曲目=${songs.size}）", start)
            }
            if (serverRegion != MaimaiConstants.ServerRegion.CN) {
                if (err != null) {
                    if (mode.allowOrigin) showCatalogFailure(err, regionFetchFailed = true)
                } else if (syncNotice?.kind == DataSyncNotice.Kind.SONGS) syncNotice = null
            }
        } finally {
            isFetchingZetaraku = false
        }
    }

    private suspend fun performZetarakuSync(batch: CatalogSync, mode: CatalogSyncMode): Throwable? {
        return runCatchingCancellable {
            val download = batch.overseas(zetarakuCatalog, dxDataIdMap, mode)
            CatalogSync.persist(download.value, cachedOverseasFile)
            dxDataIdMap = download.value.idMap
            zetarakuCatalog = download.value.catalog
            commitCatalogSync(CatalogSyncTarget.OVERSEAS, download.source)
        }.onFailure { recordCatalogFailure(CatalogSyncTarget.OVERSEAS) }.exceptionOrNull()
    }

    private data class CNCatalogResult(
        val songs: List<SongData>? = null, val error: Throwable? = null, val primaryUpdated: Boolean = false
    )

    private suspend fun performLXNSCatalogSync(
        batch: CatalogSync, songs: CatalogSyncMode?,
        aliases: CatalogSyncMode? = null, plates: CatalogSyncMode? = null,
        replayAliases: CatalogSyncMode? = null, unknownSongIds: Set<Int> = emptySet()
    ): CNCatalogResult {
        // Keep LXNS requests sequential. Songs and aliases share a file but
        // each has its own validation, completion receipt and retry clock.
        var failure: Throwable? = null
        var pending = cnSongs
        var addedSongs = false
        val receipts = mutableMapOf<CatalogSyncTarget, CatalogSyncSource>()
        var persisted: List<SongData>? = null
        if (songs != null) {
            runCatchingCancellable {
                val download = batch.songs(pending, songs, unknownSongIds)
                pending = download.value
                addedSongs = pending.any { it.numericId !in cnSongsById }
                receipts[CatalogSyncTarget.SONGS] = download.source
            }.onFailure {
                recordCatalogFailure(CatalogSyncTarget.SONGS)
                failure = it
            }
        }
        val aliasMode = aliases ?: replayAliases?.takeIf { addedSongs }
        val aliasUpdate = if (aliasMode != null && pending.isNotEmpty()) {
            runCatchingCancellable {
                val replay = batch.request.userInitiated && readOptionalEpochMs(CatalogSyncTarget.ALIASES.retryKey) == null &&
                    (aliases == null || prefs.getBoolean(PreferenceKeys.aliasesPending, false))
                batch.aliases(pending, aliasMode, replay = if (replay) pendingAliases else null)
            }.onFailure {
                recordCatalogFailure(CatalogSyncTarget.ALIASES)
                failure = failure ?: it
            }.getOrNull()
        } else null
        if (aliasUpdate != null) {
            pending = aliasUpdate.value
            aliasUpdate.source?.let { receipts[CatalogSyncTarget.ALIASES] = it }
        }
        if (receipts.isNotEmpty() || aliasUpdate != null) {
            runCatchingCancellable {
                CatalogSync.persist(pending, cachedSongsFile)
                persisted = pending
                if (aliasUpdate != null) {
                    // Only the full response still contains names for songs absent from the seed.
                    val awaitingSongs = CatalogSyncTarget.SONGS !in receipts && readOptionalEpochMs(CatalogSyncTarget.SONGS.retryKey) != null
                    pendingAliases = if (awaitingSongs) aliasUpdate.response else null
                    prefs.edit().remove(PreferenceKeys.aliasesPending).apply()
                } else if (addedSongs) {
                    // A failed or throttled replay must remain eligible after the songs commit.
                    prefs.edit().putBoolean(PreferenceKeys.aliasesPending, true).apply()
                } else {
                    pendingAliases = null
                }
                for ((target, source) in receipts) commitCatalogSync(target, source)
            }.onFailure {
                receipts.keys.forEach { recordCatalogFailure(it) }
                failure = failure ?: it
            }
        }
        if (plates != null) {
            runCatchingCancellable {
                val download = batch.plates(plateCatalog?.groups?.size ?: 0, plates)
                CatalogSync.persist(download.value, cachedPlatesFile)
                plateCatalog = download.value
                commitCatalogSync(CatalogSyncTarget.PLATE, download.source)
            }.onFailure {
                recordCatalogFailure(CatalogSyncTarget.PLATE)
                failure = failure ?: it
            }
        }
        return CNCatalogResult(persisted, failure, persisted != null && CatalogSyncTarget.SONGS in receipts)
    }

    suspend fun refreshChartStatsIfStale(force: Boolean = false, notifySettings: Boolean = false) =
        CatalogPolicy.runRefresh(storeScope) {
            syncStats(CatalogSync(if (force) CatalogRequest.MANUAL else CatalogRequest.AUTOMATIC), notifySettings)
        }

    private suspend fun syncStats(batch: CatalogSync, notifySettings: Boolean, silent: Boolean = false) {
        if (isLoadingLocalData || !catalogSetup.allowsRefresh(batch.request.userInitiated)) return
        if (!statsActivity.begin(silent) { if (notifySettings) catalogSyncToast = it }) return
        try {
            val force = batch.request == CatalogRequest.MANUAL
            val publication = if (force) null else batch.publishedRelease()
            val now = System.currentTimeMillis()
            val mode = catalogMode(CatalogSyncTarget.STATS, now, batch.request, publication = publication)
            if (mode == null) {
                if (notifySettings) catalogSyncToast = "当前已是最新数据"
                return
            }
            performStatsSync(batch, mode, force, notifySettings)
        } finally {
            statsActivity.finish()
        }
    }

    private suspend fun performStatsSync(batch: CatalogSync, mode: CatalogSyncMode, force: Boolean, notifySettings: Boolean) {
        val start = startDiagnostic("stats_sync", "开始拟合定数同步（${if (force) "手动" else "自动"}，区服：${serverRegion.rawValue}）")
        try {
            val download = batch.stats(CatalogPolicy.usableStats(chartStats), mode)
            withContext(Dispatchers.IO) {
                writeBytesAtomically(cachedStatsFile, download.value.rawBytes)
            }
            commitCatalogSync(CatalogSyncTarget.STATS, download.source)
            applyChartStats(download.value.stats)
            finishDiagnostic("stats_sync", "拟合定数同步完成（条目=${chartStats.values.sumOf { it.size }}）", start)
            if (notifySettings) catalogSyncToast = "拟合定数已刷新"
            if (syncNotice?.kind == DataSyncNotice.Kind.STATS) syncNotice = null
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            recordCatalogFailure(CatalogSyncTarget.STATS)
            recordDiagnosticFailure(operation = "stats_sync", error = err, start = start, message = "拟合定数同步失败")
            if (!statsActivity.showsProgress || !mode.allowOrigin) return
            if (notifySettings) {
                val detail = err.message ?: "网络请求异常"
                catalogSyncMessage = "拟合定数获取失败：$detail"
            }
            syncNotice = DataSyncNotice(
                kind = DataSyncNotice.Kind.STATS,
                message = if (chartStats.isEmpty()) "暂时无法获取拟合定数。" else "拟合定数更新失败，仍显示上次的数据。"
            )
        }
    }

    // Multi-Channel Identity Connection, Sync & Writeback & OAuth 2.0 + PKCE

    private suspend fun recoverArchives() {
        if (credentialStoreLoadFailed) return
        val players = identities
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                recordRepository.recoverDeletions(players) { id ->
                    val cleared = AccountCredentialStore.deleteAllChannelSecrets(appContext, id)
                    AccountCredentialStore.deleteLegacyProfileSecret(appContext, id) && cleared
                }
            }.onFailure { SyncDiagnostics.record(operation = "archive", message = "档案清理未完成，将稍后重试") }
        }
    }

    // A committed sync, completed migration or rating backfill need not change identity metadata.
    internal var archiveRevisions by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    private fun didUpdateArchive(id: String) {
        if (credentialStoreLoadFailed || identities.none { it.id == id }) return
        archiveRevisions = archiveRevisions.filterKeys { key -> identities.any { it.id == key } } +
            (id to ((archiveRevisions[id] ?: 0) + 1))
    }

    private fun prepareArchives(songs: Map<Int, SongData>) {
        if (credentialStoreLoadFailed) return
        val players = identities
        storeScope.launch(Dispatchers.IO) {
            for (player in players) {
                runCatchingCancellable { recordRepository.prepare(player, songs) }
                    .onSuccess { withContext(Dispatchers.Main.immediate) { didUpdateArchive(player.id) } }
                    .onFailure { SyncDiagnostics.record(operation = "archive", message = "档案迁移或历史补算未完成，已保留原数据") }
            }
        }
    }

    fun switchIdentity(identityId: String) {
        val lower = identityId.lowercase(Locale.ROOT)
        if (identities.none { it.id == lower } || activeIdentityId == lower) return
        setActiveIdentityInternal(lower, restoreFromCache = true)
        SyncDiagnostics.record(operation = "action", message = "切换成绩档案（渠道：${channelsSummary(activeIdentity)}）")
    }

    private fun channelsSummary(identity: PlayerIdentity?): String = listOfNotNull(
        "cn".takeIf { identity?.selfHosted != null }, "lxns".takeIf { identity?.lxns != null },
        "df".takeIf { identity?.divingFish != null }
    ).joinToString("+").ifEmpty { "none" }

    private suspend fun oldBackendToken(id: String, removing: SyncChannelKind?): String? {
        if (removing != null && removing != SyncChannelKind.SELF_HOSTED) return null
        val binding = identities.firstOrNull { it.id == id }?.selfHosted ?: return null
        val secret = protectCredentials {
            withContext(Dispatchers.IO) {
                AccountCredentialStore.loadSecret(appContext, id, SyncChannelKind.SELF_HOSTED).valueOrNull()
            }
        } as? SelfHostedSecret ?: return null
        if (secret.accountKey != null && secret.accountKey != binding.externalUserId.toString()) return null
        return secret.syncToken
    }

    private fun revokeBackendToken(token: String?) {
        val endpoint = selfHostedConfig
        if (!endpoint.isConfigured || token.isNullOrEmpty() || token.startsWith("direct:")) return
        storeScope.launch(Dispatchers.IO) {
            runCatchingCancellable { MaimaiAPI.syncBackendUnbind(endpoint, token) }
        }
    }

    suspend fun removeIdentity(identityId: String) = removeBinding(null, identityId.lowercase(Locale.ROOT))

    suspend fun unbindChannel(channel: SyncChannelKind, identityId: String) =
        removeBinding(channel, identityId.lowercase(Locale.ROOT))

    // The caller can leave the screen after confirmation. The whole change belongs to the store.
    private suspend fun removeBinding(channel: SyncChannelKind?, id: String) = storeScope.async {
        ensureCredentialStoreWritable()
        coordinator.mutate(id) {
            identityPersistMutex.withLock {
                val updated = identities.toMutableList()
                val index = updated.indexOfFirst { it.id == id }
                if (index < 0) return@withLock
                val cur = updated[index]
                if (channel != null) {
                    if (cur.bindingKey(channel) == null) return@withLock
                    protectCredentials {
                        withContext(Dispatchers.IO) { AccountCredentialStore.checkUnbind(appContext, cur, channel) }
                    }
                }
                val oldToken = oldBackendToken(id, channel)
                if (channel == null) {
                    updated.removeAt(index)
                } else {
                    updated[index] = when (channel) {
                        SyncChannelKind.SELF_HOSTED -> cur.copy(selfHosted = null, hasMixedScoreSources = true)
                        SyncChannelKind.LXNS -> cur.copy(lxns = null, hasMixedScoreSources = true)
                        SyncChannelKind.DIVING_FISH -> cur.copy(divingFish = null, hasMixedScoreSources = true)
                    }.recordBindingChange(channel, cur)
                }
                if (channel == null) withContext(Dispatchers.IO) { recordRepository.planDeletion(id) }
                try {
                    persistLocked(updated, id)
                } catch (error: Exception) {
                    if (channel == null) recoverArchives()
                    throw error
                }
                if (lastSyncFailure?.identityId == id) lastSyncFailure = null
                if (activeIdentityId == id) ratingSync.invalidateComparison()
                if (channel == null) {
                    updateModules { it.forget(id) }
                    sessionPractice = sessionPractice.filterKeys { !it.startsWith(id.lowercase(Locale.ROOT) + "/") }
                }
                if (channel == null && activeIdentityId == id) {
                    setActiveIdentityInternal(updated.firstOrNull()?.id, restoreFromCache = true)
                }
                tokenRefreshMutexes.remove(id)
                clearPendingAfterChange(id)
                val deleted = withContext(Dispatchers.IO) {
                    if (channel == null) {
                        val removed = AccountCredentialStore.deleteAllChannelSecrets(appContext, id)
                        val cleared = AccountCredentialStore.deleteLegacyProfileSecret(appContext, id) && removed
                        if (cleared) recordRepository.delete(id)
                        cleared
                    } else {
                        AccountCredentialStore.deleteSecret(appContext, id, channel)
                    }
                }
                revokeBackendToken(oldToken)
                if (!deleted) {
                    // A committed channel removal can be retried without locking the remaining bindings.
                    if (channel == null) {
                        credentialStoreLoadFailed = true
                        ratingSync.invalidateComparison()
                    }
                    throw AccountCredentialStore.StorageError.WriteFailed()
                }
                SyncDiagnostics.record(operation = "action", message = if (channel == null) "移除成绩档案" else "解绑同步渠道")
            }
        }
    }.await()

    private suspend fun retryCredentialStoreIfNeeded() {
        if (!credentialStoreLoadFailed || coordinator.busy) return
        identityPersistMutex.withLock {
            if (!credentialStoreLoadFailed || coordinator.busy) return
            val selectionEpoch = identitySelectionEpoch
            val loaded = withContext(Dispatchers.IO) {
                AccountCredentialStore.loadOrMigrateIdentities(appContext, prefs).takeIf {
                    !it.loadFailed && AccountCredentialStore.boundSecretsReadable(appContext, it.identities)
                }
            } ?: return
            // Recovery can suspend before it starts the cache read. A later sync owns its scores.
            val restoreId = if (selectionEpoch == identitySelectionEpoch) loaded.activeIdentityId else activeIdentityId
            val recoveryEpoch = ++recordsEpoch
            isRestoringCachedRecords = activeIdentityId != null
            credentialStoreLoadFailed = false
            identities = loaded.identities
            inheritPlanIfNeeded()
            recoverArchives()
            prepareArchives(cnSongsById)
            if (recoveryEpoch != recordsEpoch || credentialStoreLoadFailed) return
            setActiveIdentityInternal(restoreId, restoreFromCache = true)
        }
    }

    suspend fun resetCredentialStoreAfterLoadFailure(): Boolean = storeScope.async {
        identityPersistMutex.withLock {
            if (!credentialStoreLoadFailed || coordinator.busy) return@withLock false
            coordinator.generations.invalidate(null)
            pendingPKCESession = null
            val cleared = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    recordRepository.reset { AccountCredentialStore.resetIdentitiesAfterLoadFailure(appContext, prefs) }
                }.isSuccess
            }
            if (!cleared) return@withLock false
            credentialStoreLoadFailed = false
            identities = emptyList()
            updateModules { it.resetProfiles() }
            sessionPractice = sessionPractice.filterKeys { it.startsWith("guest/") }
            lastSyncFailure = null
            setActiveIdentityInternal(null, restoreFromCache = true)
            true
        }
    }.await()

    fun onOAuthCallbackIntent(uriString: String) {
        storeScope.launch {
            if (completingOAuth) return@launch
            completingOAuth = true
            try {
                snapshotFlow { catalogSetup.hasDecision }.first { it }
                ensureCredentialStoreWritable()
                val session = pendingOAuthMutex.withLock { loadActivePendingOAuthSession() } ?: return@launch
                val target = session.targetIdentityId
                val result = try {
                    completeLXNSOAuth(uriString, session)
                    OAuthResult(target, bound = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (error: MaimaiAPIException) {
                    OAuthResult(target, error.recoveryMessage, error is MaimaiAPIException.RecordSyncFailedAfterLogin)
                } catch (_: Exception) {
                    OAuthResult(target, "落雪授权失败，请检查网络连接后重试")
                }
                if (oauthResults.trySend(result).isFailure) {
                    Toast.makeText(appContext, result.message ?: "已绑定落雪", Toast.LENGTH_LONG).show()
                }
            } finally {
                completingOAuth = false
            }
        }
    }

    fun cancelPendingLXNSOAuth() {
        pendingPKCESession = null
        storeScope.launch {
            pendingOAuthMutex.withLock {
                if (pendingPKCESession == null) {
                    withContext(Dispatchers.IO) { AccountCredentialStore.clearPendingOAuthSession(appContext) }
                }
            }
        }
    }

    suspend fun beginLXNSOAuth(targetIdentityId: String? = null): String {
        ensureCredentialStoreWritable()
        if (coordinator.busy) throw MaimaiAPIException.SyncInProgress()
        val verifier = PKCEHelper.generateCodeVerifier()
        val state = PKCEHelper.generateState()
        val nonce = PKCEHelper.generateState()
        val challenge = PKCEHelper.codeChallengeS256(verifier)
        val nowMs = System.currentTimeMillis()
        val target = targetIdentityId?.lowercase(Locale.ROOT)
        val revision = AccountCredentialStore.oauthRevision(identities, target)
            ?: throw MaimaiAPIException.OAuthStateMismatch()
        val saved = AccountCredentialStore.PersistedPKCESession(verifier, state, target, nowMs, revision)
        val session = PendingPKCESession(saved, coordinator.generations.capture(target))
        pendingOAuthMutex.withLock {
            if (completingOAuth) throw MaimaiAPIException.SyncInProgress()
            pendingPKCESession = session
            try {
                val stored = withContext(Dispatchers.IO) {
                    session.authorization.commit(target) {
                        pendingPKCESession === session && AccountCredentialStore.savePendingOAuthSession(appContext, saved)
                    }
                }
                if (!stored) throw MaimaiAPIException.Unauthorized("无法保存授权状态，请检查设备存储后重试")
                if (pendingPKCESession !== session) throw CancellationException()
                session.authorization.check(target)
            } catch (error: Exception) {
                if (pendingPKCESession === session) pendingPKCESession = null
                withContext(NonCancellable + Dispatchers.IO) { AccountCredentialStore.clearPendingOAuthSession(appContext) }
                throw error
            }
        }
        return MaimaiAPI.buildLXNSAuthorizeUrl(
            codeChallenge = challenge,
            state = state,
            nonce = nonce
        )
    }

    private suspend fun <T> runDetachedRecordSync(
        identityId: String? = null,
        operation: SyncOperationKind,
        channel: String? = null,
        block: suspend () -> T
    ): T =
        withContext(Dispatchers.Main.immediate) {
            val (name, label, defaultChannel) = when (operation) {
                SyncOperationKind.BIND -> Triple("bind", "绑定同步渠道", null)
                SyncOperationKind.QUICK_SYNC -> Triple("quick_sync", "快速同步", "selfHosted")
                SyncOperationKind.FULL_SYNC -> Triple("full_sync", "完整同步", "selfHosted")
                SyncOperationKind.PULL_LXNS -> Triple("pull_lxns", "同步落雪成绩", "lxns")
                SyncOperationKind.PULL_DIVING_FISH -> Triple("pull_df", "同步水鱼成绩", "divingFish")
                SyncOperationKind.PULL_MERGED -> Triple("pull_merged", "双查分器合并同步", null)
                SyncOperationKind.WRITEBACK -> Triple("writeback", "上传成绩", null)
            }
            val diagnosticChannel = channel ?: defaultChannel
            val start = startDiagnostic(name, "开始$label", diagnosticChannel)
            if (isSyncingRecords) {
                val error = MaimaiAPIException.SyncInProgress()
                recordDiagnosticFailure(name, diagnosticChannel, error, start, "${label}失败")
                throw error
            }
            val targetId = identityId?.lowercase(Locale.ROOT)
            val selectionEpoch = identitySelectionEpoch
            if (targetId != null && identities.none { it.id == targetId }) throw CancellationException("档案已移除")
            val comparable = targetId == recordsOwnerIdentityId && hasRatingScores
            val request = ratingSync.request(selectionEpoch, targetId, serverRegion, if (comparable) recordsByKey else null)
            coordinator.run(targetId, binding = operation == SyncOperationKind.BIND) {
                lastSyncFailure = null
                activeRatingRequest = request
                activeSyncTask = ActiveSyncTask(identityId = targetId, operation = operation)
                try {
                    ensureCredentialStoreWritable()
                    block().also {
                        lastSyncFailure = null
                        finishDiagnostic(name, "${label}结束", start, diagnosticChannel)
                    }
                } catch (error: Throwable) {
                    currentCoroutineContext().ensureActive()
                    if (selectionEpoch == identitySelectionEpoch && targetId != null &&
                        operation != SyncOperationKind.BIND && operation != SyncOperationKind.WRITEBACK &&
                        identities.any { it.id == targetId }
                    ) {
                        recordSyncFailureMessage(error)?.let { lastSyncFailure = SyncFailureNotice(targetId, it) }
                    }
                    recordDiagnosticFailure(name, diagnosticChannel, error, start, "${label}失败")
                    throw error
                } finally {
                    activeRatingRequest = null
                    activeSyncTask = null
                }
            }
        }

    private suspend fun observations(id: String, collect: () -> List<SourceSample>): List<ArchiveObservation> {
        val identity = identities.firstOrNull { it.id == id } ?: throw CancellationException("档案已移除")
        return withContext(Dispatchers.Default) { collect().map { it.observation(identity) } }
    }

    /** The binding is durable even if its first import fails. */
    private suspend fun <T> finishBinding(id: String, makeActive: Boolean, work: suspend () -> T): T = try {
        work()
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Exception) {
        ticket(id)
        if (makeActive && canActivateAfterBinding(id)) setActiveIdentityInternal(id, restoreFromCache = true)
        throw initialRecordSyncFailure(err, id)
    }

    private fun initialRecordSyncFailure(error: Throwable, identityId: String): Throwable {
        val message = recordSyncFailureMessage(error) ?: return error
        val failure = MaimaiAPIException.RecordSyncFailedAfterLogin(message)
        if (activeIdentityId == identityId && identities.any { it.id == identityId }) {
            lastSyncFailure = SyncFailureNotice(identityId, failure.recoveryMessage)
        }
        return failure
    }

    private suspend fun loadDirectSyncConfig(): LoadedDirectSyncConfig {
        bootstrapService.refreshIfNeeded(maxCacheAgeSec = 900)
        applyBootstrapState()
        if ("cn_direct" in disabledEdgeFeatures) {
            throw MaimaiAPIException.Unauthorized("国服直连正在维护中，请稍后再试")
        }
        return directSyncConfigService.loadConfig()
    }

    private val directProfileFields by lazy {
        val rules = appContext.assets.open("player_fields_v1.json").bufferedReader().use { it.readText() }
        kotlinx.serialization.json.Json.decodeFromString<Map<String, Map<String, String>>>(rules)
    }

    private suspend fun performDirectQRSync(
        loaded: LoadedDirectSyncConfig,
        operation: suspend (CNDirectSyncEngine) -> SyncBackendResponse
    ): SyncBackendResponse = try {
        operation(CNDirectSyncEngine(loaded.config, directProfileFields))
    } catch (error: CNDirectSyncError) {
        if (!error.isConfigRefreshable) throw error
        SyncDiagnostics.record(operation = "direct_config",
            message = "直连请求异常，尝试刷新远端配置（当前版本 ${loaded.version}）")
        val refreshed = runCatchingCancellable { directSyncConfigService.forceRefreshIfAllowed() }.getOrNull()
        if (refreshed != null && refreshed.version > loaded.version) {
            throw MaimaiAPIException.Unauthorized("直连协议已更新，请重新获取二维码后再试")
        }
        throw error
    }

    /** 0A. Self-Hosted Bind (paste QR text/URL -> initial quick or full sync) */
    suspend fun bindSelfHosted(
        qrContent: String,
        initialFullSync: Boolean,
        targetIdentityId: String? = null
    ): Pair<PlayerIdentity, Int> = runDetachedRecordSync(
        identityId = targetIdentityId,
        operation = SyncOperationKind.BIND,
        channel = "selfHosted"
    ) {
        ensureCredentialStoreWritable()
        val endpoint = selfHostedConfig
        val explicitLower = targetIdentityId?.lowercase(Locale.ROOT)
        val (resp, usedVersion) = if (edgeDirectConfigured) {
            val loaded = loadDirectSyncConfig()
            val uid = identities.firstOrNull { it.id == explicitLower }?.selfHosted?.externalUserId
            performDirectQRSync(loaded) { it.bind(qrContent, initialFullSync, uid) } to loaded.version
        } else {
            if (!endpoint.isConfigured) throw MaimaiAPIException.Unauthorized("当前版本暂不支持国服直连")
            MaimaiAPI.syncBackendBind(endpoint, qrContent = qrContent, fullSync = initialFullSync) to null
        }
        val syncToken = resp.syncToken?.takeIf { it.isNotEmpty() }
            ?: throw MaimaiAPIException.HttpError(-1, "服务端未返回同步令牌")

        val explicitTarget = explicitLower?.let { target -> identities.firstOrNull { it.id == target } }
        val existingUID = explicitTarget?.selfHosted?.externalUserId
        if (existingUID != null && existingUID != resp.profile.userId) {
            if (endpoint.isConfigured && !syncToken.startsWith("direct:")) {
                storeScope.launch(Dispatchers.IO) {
                    runCatchingCancellable { MaimaiAPI.syncBackendUnbind(endpoint, syncToken) }
                }
            }
            throw MaimaiAPIException.BackendError(
                statusCode = 403,
                errorCode = "USER_ID_MISMATCH",
                serverMessage = "二维码对应的玩家与该档案已绑定的国服账号不一致，请确认微信账号"
            )
        }

        val resolvedId = when {
            explicitTarget != null -> explicitTarget.id
            else -> identities.firstOrNull { it.selfHosted?.externalUserId == resp.profile.userId }?.id
                ?: UUID.randomUUID().toString().lowercase(Locale.ROOT)
        }

        val previousToken = oldBackendToken(resolvedId, SyncChannelKind.SELF_HOSTED)
        val mode = if (initialFullSync) SyncMode.FULL else SyncMode.QUICK
        val nowMs = if (resp.syncedAtUnixMs > 0L) resp.syncedAtUnixMs else System.currentTimeMillis()
        val displayName = resp.profile.userName?.takeIf { it.isNotEmpty() } ?: "UID ${resp.profile.userId}"
        // Decoration carried over from this archive's previous CN binding is
        // only kept when it belongs to the same CN account (same user id);
        // a changed trophy id drops stored trophy name/color as a group.
        val existingSelfHosted = identities.firstOrNull { it.id == resolvedId }?.selfHosted
        val isSameCNAccount = existingSelfHosted?.externalUserId == resp.profile.userId
        fun positiveDecorationId(value: Int?): Int? = value?.takeIf { it > 0 }
        fun cleanedDecorationText(value: String?): String? =
            value?.trim()?.takeIf { it.isNotEmpty() }
        val bindingIconId = positiveDecorationId(resp.profile.iconId)
            ?: if (isSameCNAccount) positiveDecorationId(existingSelfHosted?.iconId) else null
        val bindingNameplateId = positiveDecorationId(resp.profile.nameplateId)
            ?: if (isSameCNAccount) positiveDecorationId(existingSelfHosted?.nameplateId) else null
        val bindingTrophyId = positiveDecorationId(resp.profile.trophyId)
            ?: if (isSameCNAccount) positiveDecorationId(existingSelfHosted?.trophyId) else null
        val keepExistingTrophyMetadata = isSameCNAccount && bindingTrophyId != null &&
            positiveDecorationId(existingSelfHosted?.trophyId) == bindingTrophyId
        // Full-profile fields: the incoming value wins when provided;
        // quick sync (which omits them) retains the same account's stored
        // values, and a different account never inherits them.
        fun <T> retainedValue(incoming: T?, existing: T?): T? =
            incoming ?: if (isSameCNAccount) existing else null
        val binding = SelfHostedBinding(
            externalUserId = resp.profile.userId,
            displayName = displayName,
            playerRating = resp.profile.playerRating,
            boundAtEpochMs = nowMs,
            iconId = bindingIconId,
            nameplateId = bindingNameplateId,
            trophyId = bindingTrophyId,
            courseRank = retainedValue(resp.profile.courseRank, existingSelfHosted?.courseRank),
            classRank = retainedValue(resp.profile.classRank, existingSelfHosted?.classRank),
            trophyName = if (keepExistingTrophyMetadata) cleanedDecorationText(existingSelfHosted?.trophyName) else null,
            trophyColor = if (keepExistingTrophyMetadata) cleanedDecorationText(existingSelfHosted?.trophyColor) else null,
            frameId = positiveDecorationId(resp.profile.frameId)
                ?: if (isSameCNAccount) positiveDecorationId(existingSelfHosted?.frameId) else null,
            partnerId = positiveDecorationId(resp.profile.partnerId)
                ?: if (isSameCNAccount) positiveDecorationId(existingSelfHosted?.partnerId) else null,
            highestRating = retainedValue(resp.profile.highestRating, existingSelfHosted?.highestRating),
            playCount = retainedValue(resp.profile.playCount, existingSelfHosted?.playCount),
            totalAwake = retainedValue(resp.profile.totalAwake, existingSelfHosted?.totalAwake),
            lastDataVersion = retainedValue(
                cleanedDecorationText(resp.profile.lastDataVersion),
                cleanedDecorationText(existingSelfHosted?.lastDataVersion)
            ),
            lastPlayDate = retainedValue(
                cleanedDecorationText(resp.profile.lastPlayDate),
                cleanedDecorationText(existingSelfHosted?.lastPlayDate)
            )
        )

        identityPersistMutex.withLock {
            val permit = ticket(resolvedId, allowNew = true)
            val list = identities.toMutableList()
            val idx = list.indexOfFirst { it.id == resolvedId }
            if (idx >= 0) {
                list[idx] = list[idx].copy(selfHosted = binding)
            } else {
                list += PlayerIdentity(id = resolvedId, label = displayName, selfHosted = binding)
            }
            persistLocked(list, resolvedId, permit, SelfHostedSecret(syncToken = syncToken))
        }
        if (previousToken != syncToken) revokeBackendToken(previousToken)

        val shouldMakeActive = (activeIdentityId == null) || (targetIdentityId == null) || (activeIdentityId == resolvedId)
        finishBinding(resolvedId, shouldMakeActive) {
            val lookup = scoreImportSongLookup()
            val incoming = withContext(Dispatchers.Default) {
                ScoreSyncEngine.normalizeBackendRecords(
                    resp.records,
                    songsById = lookup,
                    region = MaimaiConstants.ServerRegion.CN
                )
            }
            val merged = if (initialFullSync) {
                ScoreSyncEngine.applyFullSync(incoming)
            } else {
                val existing = loadRecordsSnapshot(resolvedId)
                ScoreSyncEngine.mergeQuickSync(existing = existing, incoming = incoming)
            }

            installFetchedRecords(merged, resolvedId, mode, makeActive = shouldMakeActive, syncedAt = nowMs,
                observations = observations(resolvedId) { SourceSample.backend(resp, initialFullSync) })
            refreshCNCatalogIfUnknownSongsFound(merged, resolvedId)
            val completionMessage = usedVersion?.let { "绑定国服直连成功（客户端直连，配置版本 $it，共 ${merged.size} 条）" }
                ?: "绑定国服直连成功（共 ${merged.size} 条）"
            SyncDiagnostics.record(operation = "bind_cn", message = completionMessage)

            val updatedIdentity = identities.first { it.id == resolvedId }
            updatedIdentity to merged.size
        }
    }

    /** 0B. Self-Hosted Quick Sync (preserves local FC/FS badges) */
    suspend fun quickSyncSelfHosted(
        identityId: String? = null,
        writeback: Boolean = false
    ): WritebackSummary? {
        return runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.QUICK_SYNC) {
            val (targetId, endpoint, uid) = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                val identity = resolvedId?.let { id -> identities.firstOrNull { it.id == id } }
                if (resolvedId == null || identity == null || identity.selfHosted == null) {
                    throw MaimaiAPIException.Unauthorized("当前档案未绑定国服直连")
                }
                val cfg = selfHostedConfig
                if (!edgeDirectConfigured && !cfg.isConfigured) {
                    throw MaimaiAPIException.Unauthorized("当前版本暂不支持国服直连")
                }
                Triple(resolvedId, cfg, identity.selfHosted.externalUserId)
            }
            val (resp, usedVersion) = if (edgeDirectConfigured) {
                val loaded = loadDirectSyncConfig()
                try {
                    CNDirectSyncEngine(loaded.config, directProfileFields).quickSync(uid) to loaded.version
                } catch (error: CNDirectSyncError) {
                    if (!error.isConfigRefreshable) throw error
                    SyncDiagnostics.record(operation = "direct_config",
                        message = "直连请求异常，尝试刷新远端配置（当前版本 ${loaded.version}）")
                    val refreshed = directSyncConfigService.forceRefreshIfAllowed()
                    if (refreshed == null || refreshed.version <= loaded.version) throw error
                    CNDirectSyncEngine(refreshed.config, directProfileFields).quickSync(uid) to refreshed.version
                }
            } else {
                val secret = channelSecret<SelfHostedSecret>(targetId, SyncChannelKind.SELF_HOSTED)
                if (secret.syncToken.isEmpty()) {
                    throw MaimaiAPIException.Unauthorized("国服直连已失效，请重新绑定")
                }

                MaimaiAPI.syncBackendQuick(endpoint, syncToken = secret.syncToken) to null
            }
            val nowMs = if (resp.syncedAtUnixMs > 0L) resp.syncedAtUnixMs else System.currentTimeMillis()
            if (resp.profile.userId != uid) throw AccountCredentialStore.StorageError.AccountMismatch()
            val lookup = scoreImportSongLookup()
            val incoming = withContext(Dispatchers.Default) {
                ScoreSyncEngine.normalizeBackendRecords(
                    resp.records,
                    songsById = lookup,
                    region = MaimaiConstants.ServerRegion.CN
                )
            }
            val existing = loadRecordsSnapshot(targetId)
            val merged = ScoreSyncEngine.mergeQuickSync(existing = existing, incoming = incoming)

            installFetchedRecords(merged, targetId, SyncMode.QUICK, makeActive = false, syncedAt = nowMs,
                observations = observations(targetId) { SourceSample.backend(resp, false) }) { current ->
                val hosted = current.selfHosted ?: throw CancellationException("绑定已移除")
                val updated = hosted.copy(
                    displayName = resp.profile.userName?.takeIf { it.isNotEmpty() } ?: hosted.displayName,
                    playerRating = resp.profile.playerRating ?: hosted.playerRating
                )
                current.copy(selfHosted = applyCNProfileDecoration(updated, resp.profile))
            }
            refreshCNCatalogIfUnknownSongsFound(merged, targetId)
            val completionMessage = usedVersion?.let { "快速同步完成（客户端直连，配置版本 $it，共 ${merged.size} 条）" }
                ?: "快速同步完成（共 ${merged.size} 条）"
            SyncDiagnostics.record(operation = "quick_sync", message = completionMessage)

            if (writeback) {
                performWriteback(targetId, merged)
            } else {
                null
            }
        }
    }

    /** 0C. Self-Hosted Full Sync (requires pasted QR, authoritative badge overwrite) */
    suspend fun fullSyncSelfHosted(
        identityId: String? = null,
        qrContent: String,
        writeback: Boolean = false
    ): WritebackSummary? {
        return runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.FULL_SYNC) {
            val (targetId, endpoint, uid) = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                val identity = resolvedId?.let { id -> identities.firstOrNull { it.id == id } }
                if (resolvedId == null || identity == null || identity.selfHosted == null) {
                    throw MaimaiAPIException.Unauthorized("当前档案未绑定国服直连")
                }
                val cfg = selfHostedConfig
                if (!edgeDirectConfigured && !cfg.isConfigured) {
                    throw MaimaiAPIException.Unauthorized("当前版本暂不支持国服直连")
                }
                Triple(resolvedId, cfg, identity.selfHosted.externalUserId)
            }
            val (resp, usedVersion) = if (edgeDirectConfigured) {
                val loaded = loadDirectSyncConfig()
                performDirectQRSync(loaded) { it.fullSync(uid, qrContent) } to loaded.version
            } else {
                val secret = channelSecret<SelfHostedSecret>(targetId, SyncChannelKind.SELF_HOSTED)
                if (secret.syncToken.isEmpty()) {
                    throw MaimaiAPIException.Unauthorized("国服直连已失效，请重新绑定")
                }

                MaimaiAPI.syncBackendFull(endpoint, syncToken = secret.syncToken, qrContent = qrContent) to null
            }
            val nowMs = if (resp.syncedAtUnixMs > 0L) resp.syncedAtUnixMs else System.currentTimeMillis()
            if (resp.profile.userId != uid) throw AccountCredentialStore.StorageError.AccountMismatch()
            val lookup = scoreImportSongLookup()
            val incoming = withContext(Dispatchers.Default) {
                ScoreSyncEngine.normalizeBackendRecords(
                    resp.records,
                    songsById = lookup,
                    region = MaimaiConstants.ServerRegion.CN
                )
            }
            val replaced = ScoreSyncEngine.applyFullSync(incoming)

            installFetchedRecords(replaced, targetId, SyncMode.FULL, makeActive = false, syncedAt = nowMs,
                observations = observations(targetId) { SourceSample.backend(resp, true) }) { current ->
                val hosted = current.selfHosted ?: throw CancellationException("绑定已移除")
                val updated = hosted.copy(
                    displayName = resp.profile.userName?.takeIf { it.isNotEmpty() } ?: hosted.displayName,
                    playerRating = resp.profile.playerRating ?: hosted.playerRating
                )
                current.copy(selfHosted = applyCNProfileDecoration(updated, resp.profile))
            }
            refreshCNCatalogIfUnknownSongsFound(replaced, targetId)
            val completionMessage = usedVersion?.let { "完整同步完成（客户端直连，配置版本 $it，共 ${replaced.size} 条）" }
                ?: "完整同步完成（共 ${replaced.size} 条）"
            SyncDiagnostics.record(operation = "full_sync", message = completionMessage)

            if (writeback) {
                performWriteback(targetId, replaced)
            } else {
                null
            }
        }
    }

    /** 1. LXNS OAuth 2.0 + PKCE Bind */
    private suspend fun completeLXNSOAuth(callbackUriString: String, expected: PendingPKCESession): PlayerIdentity = withContext(Dispatchers.Main.immediate) {
        val start = System.nanoTime()
        val (session, code) = try {
            pendingOAuthMutex.withLock {
                val pending = loadActivePendingOAuthSession() ?: throw MaimaiAPIException.OAuthStateMismatch()
                if (pending !== expected) throw MaimaiAPIException.OAuthStateMismatch()
                val code = MaimaiAPI.parseOAuthCallback(callbackUriString, expectedState = pending.saved.state)
                pendingPKCESession = null
                withContext(NonCancellable + Dispatchers.IO) { AccountCredentialStore.clearPendingOAuthSession(appContext) }
                pending.authorization.check(pending.targetIdentityId)
                pending to code
            }
        } catch (error: Throwable) {
            recordDiagnosticFailure(operation = "bind", channel = "lxns", error = error, start = start, message = "落雪授权失败")
            throw error
        }

        runDetachedRecordSync(identityId = session.targetIdentityId, operation = SyncOperationKind.BIND, channel = "lxns") {
            ensureCredentialStoreWritable()
            val tokenResp = MaimaiAPI.exchangeLXNSCode(code = code, codeVerifier = session.saved.codeVerifier)
            val expiresAtSec = System.currentTimeMillis() / 1000L + tokenResp.expiresIn
            val userInfo = runCatchingCancellable { MaimaiAPI.fetchLXNSUserInfo(tokenResp.accessToken) }.getOrNull()

            val accountKey = userInfo?.sub?.takeIf { it.isNotEmpty() }?.let { "oidc_$it" }
                ?: "lxns_oauth_${UUID.randomUUID().toString().lowercase(Locale.ROOT)}"
            // Existing archives (including CN-only ones) must verify the player before replacing credentials.
            // A brand new archive pins its player on first pull and can retry that pull after a network error.
            val verifyBeforeCommit = session.targetIdentityId != null || identities.any { it.lxns?.accountKey == accountKey }
            val friendCode = if (verifyBeforeCommit) {
                retryScoreRead { MaimaiAPI.fetchLXNSOAuthPlayer(tokenResp.accessToken) }.friendCode?.takeIf { it > 0L }
            } else null
            val lxUsername = userInfo?.displayUsername.orEmpty()
            val grantedScopes = tokenResp.scope
            val hasWriteScope = grantedScopes?.split(Regex("\\s+"))?.contains("write_player") ?: true
            val nowMs = System.currentTimeMillis()

            val binding = LXNSBinding(
                authMethod = ScoreAuthMethod.LXNS_OAUTH,
                accountKey = accountKey,
                displayName = lxUsername.ifEmpty { "落雪用户" },
                friendCode = friendCode,
                hasWriteScope = hasWriteScope,
                boundAtEpochMs = nowMs
            )
            val targetId = resolveOrCreateIdentity(
                secret = LXNSSecret(accessToken = tokenResp.accessToken, refreshToken = tokenResp.refreshToken.orEmpty(),
                                    accessTokenExpiresAtEpochSec = expiresAtSec, grantedScopes = grantedScopes),
                targetIdentityId = session.targetIdentityId,
                matchingLXNSKey = accountKey,
                defaultLabel = binding.displayName
            ) { cur ->
                val mixed = cur.hasMixedScoreSources || cur.selfHosted != null || cur.divingFish != null
                // OAuth binding has no player decoration yet: carry over the
                // previous LXNS decoration only for the same LXNS account.
                // (When no CN binding exists, performPullLXNS below refills it.)
                val effectiveBinding = if (isSameLXNSAccount(binding, cur.lxns)) {
                    fillMissingLXNSDecoration(cur.lxns, binding)
                } else {
                    binding
                }
                cur.copy(lxns = effectiveBinding, hasMixedScoreSources = mixed)
            }

            val makeActive = (activeIdentityId == null) ||
                (session.targetIdentityId == null) ||
                (activeIdentityId == targetId)
            val resolvedIdentity = identities.first { it.id == targetId }
            if (resolvedIdentity.selfHosted != null) {
                if (makeActive && canActivateAfterBinding(targetId)) {
                    setActiveIdentityInternal(targetId, restoreFromCache = true)
                }
                SyncDiagnostics.record(operation = "bind", channel = "lxns", message = "绑定落雪账号（保留国服直连成绩）")
                return@runDetachedRecordSync resolvedIdentity
            }
            finishBinding(targetId, makeActive) {
                performPullLXNS(
                    identityId = targetId,
                    mergeExisting = ScoreSyncEngine.shouldMergeBindingRecords(session.targetIdentityId, resolvedIdentity),
                    makeActive = makeActive
                )
            }

            identities.first { it.id == targetId }
        }
    }

    /** 2. LXNS Personal API Key Bind (`X-User-Token`) */
    suspend fun bindLXNSPersonalToken(
        rawToken: String,
        remarkName: String = "",
        targetIdentityId: String? = null
    ): PlayerIdentity = runDetachedRecordSync(identityId = targetIdentityId, operation = SyncOperationKind.BIND, channel = "lxns") {
        ensureCredentialStoreWritable()
        val token = rawToken.trim()
        val playerAndScores = retryScoreRead { MaimaiAPI.fetchLXNSPersonalTokenPlayerAndScores(token) }
        val trimmedRemark = remarkName.trim()
        val friendCode = playerAndScores.player?.friendCode?.takeIf { it > 0L }
        val accountKey = LXNSBinding.personalTokenAccountKey(token, friendCode)
        val nickname = playerAndScores.player?.name?.takeIf { it.isNotEmpty() }
            ?: trimmedRemark.ifEmpty { "落雪用户" }
        val nowMs = System.currentTimeMillis()

        val playerDecoration = playerAndScores.player?.decoration ?: PlayerDecoration()
        val binding = LXNSBinding(
            authMethod = ScoreAuthMethod.LXNS_PERSONAL_TOKEN,
            accountKey = accountKey,
            displayName = nickname,
            friendCode = friendCode,
            hasWriteScope = true,
            boundAtEpochMs = nowMs,
            iconId = playerDecoration.positiveIconId,
            nameplateId = playerDecoration.positiveNameplateId,
            trophyId = playerDecoration.positiveTrophyId,
            courseRank = playerDecoration.courseRank,
            classRank = playerDecoration.classRank,
            trophyName = playerDecoration.trophyName,
            trophyColor = playerDecoration.trophyColor,
            frameId = playerDecoration.positiveFrameId,
            star = playerDecoration.totalAwake
        )
        val targetId = resolveOrCreateIdentity(
            secret = LXNSSecret(personalToken = token, grantedScopes = LXNSConfiguration.SCOPES),
            targetIdentityId = targetIdentityId,
            matchingLXNSKey = accountKey,
            defaultLabel = nickname
        ) { cur ->
            val mixed = cur.hasMixedScoreSources || cur.selfHosted != null || cur.divingFish != null
            val effectiveBinding = if (isSameLXNSAccount(binding, cur.lxns)) {
                fillMissingLXNSDecoration(cur.lxns, binding)
            } else {
                binding
            }
            cur.copy(lxns = effectiveBinding, hasMixedScoreSources = mixed)
        }

        val makeActive = (activeIdentityId == null) || (targetIdentityId == null) || (activeIdentityId == targetId)
        val resolvedIdentity = identities.first { it.id == targetId }
        if (resolvedIdentity.selfHosted != null) {
            if (makeActive && canActivateAfterBinding(targetId)) {
                setActiveIdentityInternal(targetId, restoreFromCache = true)
            }
            SyncDiagnostics.record(operation = "bind", channel = "lxns", message = "绑定落雪个人密钥（保留国服直连成绩）")
            return@runDetachedRecordSync resolvedIdentity
        }

        finishBinding(targetId, makeActive) {
            val lookup = scoreImportSongLookup()
            val converted = withContext(Dispatchers.Default) {
                LXNSCatalogConverter.convertScores(playerAndScores.scores, lookup)
            }
            val merge = ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId, resolvedIdentity)
            val existing = if (merge) loadRecordsSnapshot(targetId) else emptyList()
            val finalRecords = if (existing.isEmpty()) ScoreSyncEngine.applyFullSync(converted)
                else ScoreSyncEngine.mergeQuickSync(existing, converted)
            installFetchedRecords(finalRecords, targetId, SyncMode.LXNS, makeActive = makeActive,
                observations = observations(targetId) { listOf(SourceSample.lxns(playerAndScores.player, playerAndScores.scores)) }) {
                if (existing.isEmpty()) it else it.copy(hasMixedScoreSources = true)
            }
            refreshCNCatalogIfUnknownSongsFound(finalRecords, targetId)
        }
        identities.first { it.id == targetId }
    }

    /** 3. Diving-Fish Username + Password Bind */
    suspend fun bindDivingFishPassword(
        username: String,
        password: String,
        targetIdentityId: String? = null
    ): PlayerIdentity = runDetachedRecordSync(identityId = targetIdentityId, operation = SyncOperationKind.BIND, channel = "divingFish") {
        ensureCredentialStoreWritable()
        val trimmedUser = username.trim()
        val cookie = MaimaiAPI.loginDivingFish(trimmedUser, password)
        val nowMs = System.currentTimeMillis()
        val binding = DivingFishBinding(
            authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD,
            accountKey = trimmedUser,
            username = trimmedUser,
            nickname = "",
            boundAtEpochMs = nowMs
        )
        val targetId = resolveOrCreateIdentity(
            secret = DivingFishSecret(username = trimmedUser, password = password, cookie = cookie),
            targetIdentityId = targetIdentityId,
            matchingDFKey = trimmedUser,
            defaultLabel = trimmedUser
        ) { cur ->
            val mixed = cur.hasMixedScoreSources || cur.selfHosted != null || cur.lxns != null
            cur.copy(divingFish = binding, hasMixedScoreSources = mixed)
        }

        val makeActive = (activeIdentityId == null) || (targetIdentityId == null) || (activeIdentityId == targetId)
        val resolvedIdentity = identities.first { it.id == targetId }
        if (resolvedIdentity.selfHosted != null) {
            if (makeActive && canActivateAfterBinding(targetId)) {
                setActiveIdentityInternal(targetId, restoreFromCache = true)
            }
            SyncDiagnostics.record(operation = "bind", channel = "divingFish", message = "绑定水鱼账号（保留国服直连成绩）")
            return@runDetachedRecordSync resolvedIdentity
        }
        finishBinding(targetId, makeActive) {
            performPullDivingFish(
                identityId = targetId,
                mergeExisting = ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId, resolvedIdentity),
                makeActive = makeActive
            )
        }

        identities.first { it.id == targetId }
    }

    /** 4. Diving-Fish Import-Token Bind */
    suspend fun bindDivingFishImportToken(
        rawToken: String,
        remarkName: String = "",
        targetIdentityId: String? = null
    ): PlayerIdentity = runDetachedRecordSync(identityId = targetIdentityId, operation = SyncOperationKind.BIND, channel = "divingFish") {
        ensureCredentialStoreWritable()
        val token = rawToken.trim()
        val resp = retryScoreRead { MaimaiAPI.fetchDivingFishRecordsByImportToken(token) }
        val trimmedRemark = remarkName.trim()
        val resolvedUsername = resp.username?.takeIf { it.isNotEmpty() } ?: trimmedRemark
        val accountKey = resp.username?.takeIf { it.isNotEmpty() }
            ?: "df_token_${token.sha256Hex().take(16)}"
        val resolvedNickname = resp.nickname?.takeIf { it.isNotEmpty() } ?: trimmedRemark
        val nowMs = System.currentTimeMillis()

        val binding = DivingFishBinding(
            authMethod = ScoreAuthMethod.DIVING_FISH_IMPORT_TOKEN,
            accountKey = accountKey,
            username = resolvedUsername,
            nickname = resolvedNickname,
            boundAtEpochMs = nowMs
        )
        val targetId = resolveOrCreateIdentity(
            secret = DivingFishSecret(username = resolvedUsername, importToken = token),
            targetIdentityId = targetIdentityId,
            matchingDFKey = accountKey,
            defaultLabel = resolvedNickname.ifEmpty { resolvedUsername }
        ) { cur ->
            val mixed = cur.hasMixedScoreSources || cur.selfHosted != null || cur.lxns != null
            cur.copy(divingFish = binding, hasMixedScoreSources = mixed)
        }

        val makeActive = (activeIdentityId == null) || (targetIdentityId == null) || (activeIdentityId == targetId)
        val resolvedIdentity = identities.first { it.id == targetId }
        if (resolvedIdentity.selfHosted != null) {
            if (makeActive && canActivateAfterBinding(targetId)) {
                setActiveIdentityInternal(targetId, restoreFromCache = true)
            }
            SyncDiagnostics.record(operation = "bind", channel = "divingFish", message = "绑定水鱼导入密钥（保留国服直连成绩）")
            return@runDetachedRecordSync resolvedIdentity
        }

        finishBinding(targetId, makeActive) {
            val fetched = resp.records
            val merge = ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId, resolvedIdentity)
            val existing = if (merge) loadRecordsSnapshot(targetId) else emptyList()
            val finalRecords = if (existing.isEmpty()) ScoreSyncEngine.applyFullSync(fetched)
                else ScoreSyncEngine.mergeQuickSync(existing, fetched)
            installFetchedRecords(finalRecords, targetId, SyncMode.DIVING_FISH, makeActive = makeActive,
                observations = observations(targetId) { listOf(SourceSample.divingFish(resp)) }) {
                if (existing.isEmpty()) it else it.copy(hasMixedScoreSources = true)
            }
            refreshCNCatalogIfUnknownSongsFound(finalRecords, targetId)
        }
        identities.first { it.id == targetId }
    }

    suspend fun pullFromLXNS(identityId: String? = null) {
        runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.PULL_LXNS) {
            val (targetId, mergeExisting) = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                val identity = resolvedId?.let { id -> identities.firstOrNull { it.id == id } }
                if (resolvedId == null || identity == null || identity.lxns == null) {
                    throw MaimaiAPIException.Unauthorized("当前档案未绑定落雪咖啡屋")
                }
                if (identity.selfHosted != null) {
                    throw MaimaiAPIException.Unauthorized("已绑定国服直连，请使用快速同步或完整同步")
                }
                val merge = identity.hasMixedScoreSources ||
                    (identity.boundChannelCount > 1) ||
                    (identity.lastSyncMode != null && identity.lastSyncMode != SyncMode.LXNS)
                resolvedId to merge
            }
            performPullLXNS(identityId = targetId, mergeExisting = mergeExisting, makeActive = false)
        }
    }

    suspend fun pullFromDivingFish(identityId: String? = null) {
        runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.PULL_DIVING_FISH) {
            val (targetId, mergeExisting) = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                val identity = resolvedId?.let { id -> identities.firstOrNull { it.id == id } }
                if (resolvedId == null || identity == null || identity.divingFish == null) {
                    throw MaimaiAPIException.Unauthorized("当前档案未绑定水鱼查分器")
                }
                if (identity.selfHosted != null) {
                    throw MaimaiAPIException.Unauthorized("已绑定国服直连，请使用快速同步或完整同步")
                }
                val merge = identity.hasMixedScoreSources ||
                    (identity.boundChannelCount > 1) ||
                    (identity.lastSyncMode != null && identity.lastSyncMode != SyncMode.DIVING_FISH)
                resolvedId to merge
            }
            performPullDivingFish(identityId = targetId, mergeExisting = mergeExisting, makeActive = false)
        }
    }

    suspend fun pullMergedProbers(identityId: String? = null): SyncOutcome {
        return runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.PULL_MERGED) {
            val targetId = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                val identity = resolvedId?.let { id -> identities.firstOrNull { it.id == id } }
                if (resolvedId == null || identity == null || identity.lxns == null || identity.divingFish == null) {
                    throw MaimaiAPIException.Unauthorized("当前档案未同时绑定落雪咖啡屋和水鱼查分器")
                }
                if (identity.selfHosted != null) {
                    throw MaimaiAPIException.Unauthorized("已绑定国服直连，请使用快速同步或完整同步")
                }
                resolvedId
            }
            val start = System.nanoTime()
            val (lxRes, dfRes) = supervisorScope {
                val lxDeferred = async {
                    runCatchingCancellable {
                        fetchLXNSRecordsRaw(targetId)
                    }
                }
                val dfDeferred = async {
                    runCatchingCancellable {
                        fetchDivingFishRecordsRaw(targetId)
                    }
                }
                lxDeferred.await() to dfDeferred.await()
            }

            val nowMs = System.currentTimeMillis()
            val existing = loadRecordsSnapshot(targetId)
            val lxSuccess = lxRes.getOrNull()
            val dfSuccess = dfRes.getOrNull()

            when {
                lxSuccess != null && dfSuccess != null -> {
                    val withDF = if (existing.isEmpty()) {
                        ScoreSyncEngine.applyFullSync(dfSuccess.records)
                    } else {
                        ScoreSyncEngine.mergeQuickSync(existing, dfSuccess.records)
                    }
                    val finalRecords = ScoreSyncEngine.mergeQuickSync(withDF, lxSuccess.records)
                    installFetchedRecords(finalRecords, targetId, SyncMode.LXNS, makeActive = false, syncedAt = nowMs,
                        observations = observations(targetId) { listOf(lxSuccess.sample, SourceSample.divingFish(dfSuccess)) }) { cur ->
                        val nextLx = cur.lxns?.copy(
                            displayName = lxSuccess.playerName?.takeIf { it.isNotEmpty() } ?: cur.lxns.displayName
                        )?.let { applyLXNSDecoration(lxSuccess.decoration, it) }
                        val nextDf = cur.divingFish?.copy(
                            username = dfSuccess.username?.takeIf { it.isNotEmpty() } ?: cur.divingFish.username,
                            nickname = dfSuccess.nickname?.takeIf { it.isNotEmpty() } ?: cur.divingFish.nickname
                        )
                        cur.copy(
                            lxns = nextLx,
                            divingFish = nextDf,
                            hasMixedScoreSources = true
                        )
                    }
                    refreshCNCatalogIfUnknownSongsFound(finalRecords, targetId)
                    SyncDiagnostics.record(operation = "pull_merged", message = "双查分器合并同步完成（共 ${finalRecords.size} 条）")
                    SyncOutcome()
                }

                lxSuccess != null -> {
                    val dfErr = dfRes.exceptionOrNull()!!
                    val finalRecords = if (existing.isEmpty()) {
                        ScoreSyncEngine.applyFullSync(lxSuccess.records)
                    } else {
                        ScoreSyncEngine.mergeQuickSync(existing, lxSuccess.records)
                    }
                    installFetchedRecords(finalRecords, targetId, SyncMode.LXNS, makeActive = false, syncedAt = nowMs,
                        observations = observations(targetId) { listOf(lxSuccess.sample, SourceSample("divingFish", "failed")) }) { cur ->
                        val nextLx = cur.lxns?.copy(
                            displayName = lxSuccess.playerName?.takeIf { it.isNotEmpty() } ?: cur.lxns.displayName
                        )?.let { applyLXNSDecoration(lxSuccess.decoration, it) }
                        cur.copy(
                            lxns = nextLx,
                            hasMixedScoreSources = true
                        )
                    }
                    refreshCNCatalogIfUnknownSongsFound(finalRecords, targetId)
                    recordDiagnosticFailure(operation = "pull_merged", channel = "divingFish", error = dfErr, start = start, message = "双查分器合并同步失败")
                    val msg = (dfErr as? MaimaiAPIException)?.recoveryMessage ?: (dfErr.message ?: "请求失败")
                    SyncOutcome(warningMessage = "水鱼同步失败（已合并落雪与本地最佳成绩）：$msg")
                }

                dfSuccess != null -> {
                    val lxErr = lxRes.exceptionOrNull()!!
                    val finalRecords = if (existing.isEmpty()) {
                        ScoreSyncEngine.applyFullSync(dfSuccess.records)
                    } else {
                        ScoreSyncEngine.mergeQuickSync(existing, dfSuccess.records)
                    }
                    installFetchedRecords(finalRecords, targetId, SyncMode.DIVING_FISH, makeActive = false, syncedAt = nowMs,
                        observations = observations(targetId) { listOf(SourceSample("lxns", "failed"), SourceSample.divingFish(dfSuccess)) }) { cur ->
                        val nextDf = cur.divingFish?.copy(
                            username = dfSuccess.username?.takeIf { it.isNotEmpty() } ?: cur.divingFish.username,
                            nickname = dfSuccess.nickname?.takeIf { it.isNotEmpty() } ?: cur.divingFish.nickname
                        )
                        cur.copy(
                            divingFish = nextDf,
                            hasMixedScoreSources = true
                        )
                    }
                    refreshCNCatalogIfUnknownSongsFound(finalRecords, targetId)
                    recordDiagnosticFailure(operation = "pull_merged", channel = "lxns", error = lxErr, start = start, message = "双查分器合并同步失败")
                    val msg = (lxErr as? MaimaiAPIException)?.recoveryMessage ?: (lxErr.message ?: "请求失败")
                    SyncOutcome(warningMessage = "落雪同步失败（已合并水鱼与本地最佳成绩）：$msg")
                }

                else -> {
                    val lxErr = lxRes.exceptionOrNull()!!
                    val dfErr = dfRes.exceptionOrNull()!!
                    recordDiagnosticFailure(operation = "pull_merged", channel = "lxns", error = lxErr, start = start, message = "双查分器合并同步失败")
                    recordDiagnosticFailure(operation = "pull_merged", channel = "divingFish", error = dfErr, start = start, message = "双查分器合并同步失败")
                    val lxMsg = (lxErr as? MaimaiAPIException)?.recoveryMessage ?: (lxErr.message ?: "请求失败")
                    val dfMsg = (dfErr as? MaimaiAPIException)?.recoveryMessage ?: (dfErr.message ?: "请求失败")
                    throw MaimaiAPIException.HttpError(-1, "落雪与水鱼均同步失败：落雪（$lxMsg）；水鱼（$dfMsg）")
                }
            }
        }
    }

    suspend fun writebackToBoundProbers(identityId: String? = null): WritebackSummary {
        return runDetachedRecordSync(identityId = identityId ?: activeIdentityId, operation = SyncOperationKind.WRITEBACK) {
            val targetId = run {
                val resolvedId = (identityId ?: activeIdentityId)?.lowercase(Locale.ROOT)
                if (resolvedId == null || identities.none { it.id == resolvedId }) {
                    throw MaimaiAPIException.Unauthorized("请先选择要上传的成绩档案")
                }
                resolvedId
            }
            val localRecords = loadRecordsSnapshot(targetId)
            performWriteback(targetId, localRecords)
        }
    }

    suspend fun syncActiveIdentityDefault(): SyncOutcome = withContext(Dispatchers.Main.immediate) {
        val identity = activeIdentity
            ?: throw MaimaiAPIException.Unauthorized("请先添加成绩档案或绑定账号")
        when (val plan = identity.syncPlan) {
            SyncPlan.CNDirectQuick -> {
                quickSyncSelfHosted(identityId = identity.id, writeback = false)
                SyncOutcome()
            }
            is SyncPlan.SingleProber -> when (plan.channel) {
                SyncChannelKind.LXNS -> {
                    pullFromLXNS(identityId = identity.id)
                    SyncOutcome()
                }
                SyncChannelKind.DIVING_FISH -> {
                    pullFromDivingFish(identityId = identity.id)
                    SyncOutcome()
                }
                else -> throw MaimaiAPIException.Unauthorized("请先绑定账号或查分器")
            }
            SyncPlan.MergedProbers -> pullMergedProbers(identityId = identity.id)
            SyncPlan.None -> throw MaimaiAPIException.Unauthorized("请先绑定账号或查分器")
        }
    }

    // Internal Channel Sync & Writeback Helpers

    private fun isTransientSyncError(error: Throwable): Boolean {
        if (error is CancellationException) return false
        if (error is IOException) return true
        return when (error) {
            is MaimaiAPIException.HttpError -> error.code >= 500 || error.code == -1
            is MaimaiAPIException.BackendError -> error.statusCode >= 500
            else -> false
        }
    }

    private suspend fun <T> retryScoreRead(block: suspend () -> T): T {
        return try {
            block()
        } catch (err: Throwable) {
            if (!isTransientSyncError(err)) throw err
            delay(600L)
            block()
        }
    }

    private fun startDiagnostic(operation: String, message: String, channel: String? = null): Long {
        val start = System.nanoTime()
        SyncDiagnostics.record(operation = operation, channel = channel, message = message)
        return start
    }

    private fun finishDiagnostic(operation: String, message: String, start: Long, channel: String? = null) {
        SyncDiagnostics.record(operation = operation, channel = channel, message = message,
            durationMs = SyncDiagnostics.elapsedMs(start))
    }

    private fun recordDiagnosticFailure(operation: String, channel: String? = null, error: Throwable,
                                        start: Long? = null, message: String = "成绩同步失败") {
        val (status, code) = SyncDiagnostics.failureFields(error)
        SyncDiagnostics.record(operation = operation, channel = channel, statusCode = status,
            errorCode = code, message = message, durationMs = start?.let(SyncDiagnostics::elapsedMs))
    }

    private data class LXNSRawResult(
        val playerName: String?,
        val decoration: PlayerDecoration,
        val records: List<ProberRecord>,
        val sample: SourceSample
    )

    private fun ensureCredentialStoreWritable() {
        if (credentialStoreLoadFailed) {
            throw MaimaiAPIException.Unauthorized("本地安全存储读取异常，已暂停写入以保护档案；请重启应用后重试")
        }
    }

    private suspend fun ticket(id: String, allowNew: Boolean = false): SyncGenerations.Ticket {
        currentCoroutineContext().ensureActive()
        ensureCredentialStoreWritable()
        val ticket = currentCoroutineContext()[SyncGenerations.Ticket] ?: throw CancellationException("同步已取消")
        if (!allowNew && identities.none { it.id == id }) throw CancellationException("档案已移除")
        ticket.check(id)
        return ticket
    }

    private inline fun <T> protectCredentials(work: () -> T): T = try {
        work()
    } catch (error: AccountCredentialStore.StorageError) {
        if (error is AccountCredentialStore.StorageError.ReadFailed ||
            error is AccountCredentialStore.StorageError.RollbackFailed) {
            credentialStoreLoadFailed = true
            ratingSync.invalidateComparison()
        }
        throw error
    }

    /** Call with identityPersistMutex held, building the snapshot inside the lock, never before waiting. */
    private suspend fun persistLocked(
        snapshot: List<PlayerIdentity>, id: String, permit: SyncGenerations.Ticket? = null, secret: ChannelSecret? = null
    ) {
        ensureCredentialStoreWritable()
        val checked = if (secret == null) snapshot else {
            val index = snapshot.indexOfFirst { it.id == id }
            if (index < 0) throw CancellationException("档案已移除")
            snapshot.toMutableList().also { list ->
                list[index] = list[index].recordBindingChange(AccountCredentialStore.channel(secret), identities.firstOrNull { it.id == id })
            }
        }
        val firstBinding = secret != null && identities.isEmpty() && checked.size == 1
        if (firstBinding) updateModules { it.prepareGuestQueue(id, serverRegion) }
        protectCredentials {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    fun write() {
                        if (secret != null) {
                            AccountCredentialStore.commitBinding(appContext, id, secret, checked)
                        } else if (!AccountCredentialStore.saveIdentities(appContext, snapshot)) {
                            throw AccountCredentialStore.StorageError.WriteFailed()
                        }
                    }
                    if (permit != null) permit.commit(id, ::write) else write()
                }
                if (secret != null && activeIdentityId == id) ratingSync.invalidateComparison()
                if (firstBinding) updateModules { it.finishGuestQueue(checked.map { profile -> profile.id }) }
                identities = checked
            }
        }
    }

    private suspend fun updateIdentity(id: String, change: (PlayerIdentity) -> PlayerIdentity) {
        identityPersistMutex.withLock {
            val permit = currentCoroutineContext()[SyncGenerations.Ticket]?.let { ticket(id) }
            val list = identities.toMutableList()
            val index = list.indexOfFirst { it.id == id }
            if (index < 0) return
            val updated = change(list[index])
            if (updated == list[index]) return
            list[index] = updated
            persistLocked(list, id, permit)
        }
    }

    private suspend inline fun <reified T : ChannelSecret> channelSecret(id: String, channel: SyncChannelKind): T {
        val permit = ticket(id)
        val key = identities.firstOrNull { it.id == id }?.bindingKey(channel) ?: throw CancellationException("绑定已移除")
        val secret = protectCredentials {
            withContext(Dispatchers.IO) {
                AccountCredentialStore.checkedSecret(AccountCredentialStore.loadSecret(appContext, id, channel), key)
            }
        }
        permit.check(id)
        return secret as? T ?: throw MaimaiAPIException.Unauthorized("未找到已绑定的凭据，请重新绑定")
    }

    private suspend fun saveRotatedSecret(id: String, channel: SyncChannelKind, secret: ChannelSecret) {
        val permit = ticket(id)
        val key = identities.firstOrNull { it.id == id }?.bindingKey(channel)
        if (key == null || secret.accountKey != key) throw AccountCredentialStore.StorageError.AccountMismatch()
        withContext(NonCancellable + Dispatchers.IO) {
            permit.commit(id) {
                if (!AccountCredentialStore.saveSecret(appContext, id, secret) &&
                    !AccountCredentialStore.saveSecret(appContext, id, secret)) {
                    throw AccountCredentialStore.StorageError.WriteFailed()
                }
            }
        }
    }

    private suspend fun resolveOrCreateIdentity(
        secret: ChannelSecret,
        targetIdentityId: String?,
        matchingSelfHostedId: Long? = null,
        matchingLXNSKey: String? = null,
        matchingDFKey: String? = null,
        defaultLabel: String,
        mutate: (PlayerIdentity) -> PlayerIdentity
    ): String = identityPersistMutex.withLock {
        val list = identities.toMutableList()
        val explicitLower = targetIdentityId?.lowercase(Locale.ROOT)
        val explicitIdx = explicitLower?.let { target -> list.indexOfFirst { it.id == target } } ?: -1
        val idx = when {
            explicitIdx >= 0 -> explicitIdx
            explicitLower != null -> throw CancellationException("档案已移除")
            matchingSelfHostedId != null -> list.indexOfFirst { it.selfHosted?.externalUserId == matchingSelfHostedId }
            matchingLXNSKey != null -> list.indexOfFirst { it.lxns?.accountKey == matchingLXNSKey }
            matchingDFKey != null -> list.indexOfFirst { it.divingFish?.accountKey == matchingDFKey }
            else -> -1
        }
        val resolvedId: String
        if (idx >= 0) {
            var updated = mutate(list[idx])
            if (updated.label.isEmpty() && defaultLabel.isNotEmpty()) {
                updated = updated.copy(label = defaultLabel)
            }
            list[idx] = updated
            resolvedId = updated.id
        } else {
            val created = mutate(
                PlayerIdentity(
                    id = UUID.randomUUID().toString().lowercase(Locale.ROOT),
                    label = defaultLabel
                )
            )
            list += created
            resolvedId = created.id
        }
        persistLocked(list, resolvedId, ticket(resolvedId, allowNew = true), secret)
        resolvedId
    }

    private suspend fun fetchDivingFishRecordsRaw(identityId: String): ProberRecordsResponse {
        val identity = identities.firstOrNull { it.id == identityId }
        val df = identity?.divingFish
            ?: throw MaimaiAPIException.Unauthorized("当前档案未绑定水鱼查分器")
        val secret = channelSecret<DivingFishSecret>(identityId, SyncChannelKind.DIVING_FISH)

        val resp: ProberRecordsResponse = when (df.authMethod) {
            ScoreAuthMethod.DIVING_FISH_PASSWORD -> {
                val username = df.username.ifEmpty { secret.username }
                val password = secret.password
                var cookie = secret.cookie
                if (cookie.isEmpty()) {
                    if (username.isEmpty() || password.isEmpty()) {
                        throw MaimaiAPIException.Unauthorized("水鱼登录已过期，请解绑后重新绑定")
                    }
                    cookie = MaimaiAPI.loginDivingFish(username, password)
                }
                val (fetchedResp, usedCookie) = try {
                    retryScoreRead { MaimaiAPI.fetchDivingFishRecordsByCookie(cookie) } to cookie
                } catch (err: Throwable) {
                    if (MaimaiAPI.shouldRetryLogin(err) && username.isNotEmpty() && password.isNotEmpty()) {
                        val freshCookie = MaimaiAPI.loginDivingFish(username, password)
                        retryScoreRead { MaimaiAPI.fetchDivingFishRecordsByCookie(freshCookie) } to freshCookie
                    } else {
                        throw err
                    }
                }
                if (usedCookie != secret.cookie) {
                    saveRotatedSecret(identityId, SyncChannelKind.DIVING_FISH, secret.copy(cookie = usedCookie))
                }
                fetchedResp
            }

            ScoreAuthMethod.DIVING_FISH_IMPORT_TOKEN -> {
                if (secret.importToken.isEmpty()) {
                    throw MaimaiAPIException.Unauthorized("未找到保存的水鱼导入密钥，请解绑后重新绑定")
                }
                retryScoreRead { MaimaiAPI.fetchDivingFishRecordsByImportToken(secret.importToken) }
            }

            else -> throw MaimaiAPIException.Unauthorized("水鱼认证方式不受支持")
        }

        if (!df.accountKey.startsWith("df_token_") && !resp.username.isNullOrEmpty() && resp.username != df.accountKey) {
            throw AccountCredentialStore.StorageError.AccountMismatch()
        }
        return resp
    }

    // MARK: - Decoration Merge Helpers

    private fun positiveDecorationId(value: Int?): Int? = value?.takeIf { it > 0 }

    private fun cleanedDecorationText(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Whether two LXNS bindings demonstrably belong to the same LXNS account
     * (same non-empty account key, or same known friend code). Decoration is
     * only carried over from a previous binding when this holds, so rebinding
     * a different account never inherits the previous account's decoration.
     */
    private fun isSameLXNSAccount(binding: LXNSBinding, previous: LXNSBinding?): Boolean {
        if (previous == null) return false
        if (binding.accountKey.isNotEmpty() && binding.accountKey == previous.accountKey) return true
        val friendCode = binding.friendCode
        val previousFriendCode = previous.friendCode
        if (friendCode != null && previousFriendCode != null && friendCode > 0L &&
            previousFriendCode > 0L && friendCode == previousFriendCode
        ) {
            return true
        }
        return false
    }

    /**
     * Fills fields missing on a freshly built LXNS binding from the same
     * account's previous binding (`previous`). The trophy trio is filled as a
     * group matched on trophy id: name/color are only carried over when the
     * previous trophy id is the resolved trophy id.
     */
    private fun fillMissingLXNSDecoration(previous: LXNSBinding?, binding: LXNSBinding): LXNSBinding {
        if (previous == null) return binding
        var result = binding
        if (positiveDecorationId(result.iconId) == null) {
            result = result.copy(iconId = positiveDecorationId(previous.iconId))
        }
        if (positiveDecorationId(result.nameplateId) == null) {
            result = result.copy(nameplateId = positiveDecorationId(previous.nameplateId))
        }
        if (positiveDecorationId(result.frameId) == null) {
            result = result.copy(frameId = positiveDecorationId(previous.frameId))
        }
        val trophyId = positiveDecorationId(result.trophyId)
        if (trophyId != null) {
            if (positiveDecorationId(previous.trophyId) == trophyId) {
                if (cleanedDecorationText(result.trophyName) == null) {
                    result = result.copy(trophyName = cleanedDecorationText(previous.trophyName))
                }
                if (cleanedDecorationText(result.trophyColor) == null) {
                    result = result.copy(trophyColor = cleanedDecorationText(previous.trophyColor))
                }
            }
        } else {
            positiveDecorationId(previous.trophyId)?.let { previousTrophyId ->
                result = result.copy(
                    trophyId = previousTrophyId,
                    trophyName = cleanedDecorationText(previous.trophyName),
                    trophyColor = cleanedDecorationText(previous.trophyColor)
                )
            }
        }
        if (result.courseRank == null) result = result.copy(courseRank = previous.courseRank)
        if (result.classRank == null) result = result.copy(classRank = previous.classRank)
        if (result.star == null) result = result.copy(star = previous.star)
        return result
    }

    /**
     * Applies a freshly fetched LXNS decoration onto an existing binding.
     * Absent fields retain the binding's current values (e.g. a player payload
     * without a nameplate must not erase a previously known one). A new
     * trophy id replaces the trio as a group.
     */
    private fun applyLXNSDecoration(decoration: PlayerDecoration, binding: LXNSBinding): LXNSBinding =
        binding.applyLXNSDecoration(decoration)

    /**
     * Applies a CN-direct profile onto an existing binding (see
     * `SelfHostedBinding.applyCNProfile`): positive ids overwrite, absent
     * fields retain stored values, a changed trophy id clears trophy
     * name/color as a group.
     */
    private fun applyCNProfileDecoration(
        binding: SelfHostedBinding,
        profile: dev.sorrowrain.starfold.models.SyncBackendProfileDTO
    ): SelfHostedBinding = binding.applyCNProfile(
        iconId = profile.iconId,
        nameplateId = profile.nameplateId,
        trophyId = profile.trophyId,
        frameId = profile.frameId,
        partnerId = profile.partnerId,
        courseRank = profile.courseRank,
        classRank = profile.classRank,
        highestRating = profile.highestRating,
        playCount = profile.playCount,
        totalAwake = profile.totalAwake,
        lastDataVersion = profile.lastDataVersion,
        lastPlayDate = profile.lastPlayDate
    )

    /**
     * Backfills trophy name/color (typically just fetched into
     * `TrophyMetadataCache` during a B50 render) onto the bindings of one
     * archive whose trophy id still matches. No-op when the archive or its
     * trophy id has moved on, so stale metadata can never be reattached to
     * a different trophy.
     */
    fun backfillTrophyMetadata(identityId: String, trophyId: Int, name: String, color: String) {
        if (trophyId <= 0 || cleanedDecorationText(name) == null) return
        val lower = identityId.lowercase(Locale.ROOT)
        if (credentialStoreLoadFailed) return
        storeScope.launch {
            updateIdentity(lower) { it.applyTrophyMetadata(trophyId, name, color) ?: it }
        }
    }

    private suspend fun fetchLXNSRecordsRaw(identityId: String, forUpload: Boolean = false): LXNSRawResult {
        val identity = identities.firstOrNull { it.id == identityId }
        val lxns = identity?.lxns
            ?: throw MaimaiAPIException.Unauthorized("当前档案未绑定落雪咖啡屋")
        val secret = channelSecret<LXNSSecret>(identityId, SyncChannelKind.LXNS)

        val playerAndScores: MaimaiAPI.LXNSPlayerAndScores = when (lxns.authMethod) {
            ScoreAuthMethod.LXNS_OAUTH -> {
                val initialToken = validLXNSAccessToken(identityId, forceRefresh = false)
                try {
                    retryScoreRead { MaimaiAPI.fetchLXNSOAuthPlayerAndScores(initialToken) }
                } catch (_: MaimaiAPIException.Unauthorized) {
                    val refreshedToken = validLXNSAccessToken(
                        identityId = identityId,
                        forceRefresh = true,
                        failedAccessToken = initialToken
                    )
                    retryScoreRead { MaimaiAPI.fetchLXNSOAuthPlayerAndScores(refreshedToken) }
                }
            }

            ScoreAuthMethod.LXNS_PERSONAL_TOKEN -> {
                if (secret.personalToken.isEmpty()) {
                    throw MaimaiAPIException.Unauthorized("未找到保存的落雪个人密钥，请解绑后重新绑定")
                }
                retryScoreRead { MaimaiAPI.fetchLXNSPersonalTokenPlayerAndScores(secret.personalToken) }
            }

            else -> throw MaimaiAPIException.Unauthorized("落雪认证方式不受支持")
        }

        updateIdentity(identityId) { it.confirmingLXNSPlayer(playerAndScores.player?.friendCode, forUpload) }
        val lookup = scoreImportSongLookup()
        val converted = withContext(Dispatchers.Default) {
            LXNSCatalogConverter.convertScores(playerAndScores.scores, lookup)
        }
        return LXNSRawResult(
            sample = withContext(Dispatchers.Default) { SourceSample.lxns(playerAndScores.player, playerAndScores.scores) },
            playerName = playerAndScores.player?.name,
            decoration = playerAndScores.player?.decoration ?: PlayerDecoration(),
            records = converted
        )
    }

    private suspend fun performPullDivingFish(
        identityId: String,
        mergeExisting: Boolean,
        makeActive: Boolean
    ) {
        val fetched = fetchDivingFishRecordsRaw(identityId)

        val existing = if (mergeExisting) loadRecordsSnapshot(identityId) else emptyList()
        val finalRecords = if (existing.isEmpty()) ScoreSyncEngine.applyFullSync(fetched.records)
            else ScoreSyncEngine.mergeQuickSync(existing, fetched.records)
        installFetchedRecords(finalRecords, identityId, SyncMode.DIVING_FISH, makeActive = makeActive,
            observations = observations(identityId) { listOf(SourceSample.divingFish(fetched)) }) { cur ->
            val curDf = cur.divingFish
            val nextDf = curDf?.copy(
                username = fetched.username?.takeIf { it.isNotEmpty() } ?: curDf.username,
                nickname = fetched.nickname?.takeIf { it.isNotEmpty() } ?: curDf.nickname
            )
            cur.copy(
                divingFish = nextDf,
                hasMixedScoreSources = cur.hasMixedScoreSources || mergeExisting
            )
        }
        refreshCNCatalogIfUnknownSongsFound(finalRecords, identityId)
        SyncDiagnostics.record(operation = "pull_df", channel = "divingFish", message = "同步水鱼成绩完成（共 ${finalRecords.size} 条）")
    }

    private suspend fun performPullLXNS(
        identityId: String,
        mergeExisting: Boolean,
        makeActive: Boolean
    ) {
        val fetched = fetchLXNSRecordsRaw(identityId)

        val existing = if (mergeExisting) loadRecordsSnapshot(identityId) else emptyList()
        val finalRecords = if (existing.isEmpty()) ScoreSyncEngine.applyFullSync(fetched.records)
            else ScoreSyncEngine.mergeQuickSync(existing, fetched.records)
        installFetchedRecords(finalRecords, identityId, SyncMode.LXNS, makeActive = makeActive,
            observations = observations(identityId) { listOf(fetched.sample) }) { cur ->
            val curLxns = cur.lxns
            val nextLxns = curLxns?.copy(
                displayName = fetched.playerName?.takeIf { it.isNotEmpty() } ?: curLxns.displayName
            )?.let { applyLXNSDecoration(fetched.decoration, it) }
            cur.copy(
                lxns = nextLxns,
                hasMixedScoreSources = cur.hasMixedScoreSources || mergeExisting
            )
        }
        refreshCNCatalogIfUnknownSongsFound(finalRecords, identityId)
        SyncDiagnostics.record(operation = "pull_lxns", channel = "lxns", message = "同步落雪成绩完成（共 ${finalRecords.size} 条）")
    }

    private data class WritebackChannelOutcome(
        val uploadedCount: Int,
        val skippedCount: Int,
        val sampleSkippedIds: List<Int>
    )

    private suspend fun performWriteback(
        identityId: String,
        localRecords: List<ProberRecord>
    ): WritebackSummary {
        val identity = identities.firstOrNull { it.id == identityId } ?: return WritebackSummary(emptyList())
        val cnCatalog = pureCNSongsLookup()
        if (cnCatalog.isEmpty()) {
            throw MaimaiAPIException.HttpError(-1, "国服曲库尚未加载完成，请稍后再试")
        }
        val titleLookup = scoreImportSongLookup()
        val results = mutableListOf<WritebackChannelStatus>()

        for (channel in identity.uploadTargets) {
            when (channel) {
                SyncChannelKind.DIVING_FISH -> {
                    val df = identity.divingFish ?: continue
                    val start = startDiagnostic("writeback", "开始上传水鱼成绩", channel = "divingFish")
                    val outcome = runCatching {
                        writebackToDivingFish(
                            identityId = identityId,
                            binding = df,
                            localRecords = localRecords,
                            songsById = titleLookup,
                            cnSongsById = cnCatalog
                        )
                    }
                    results += outcome.fold(
                        onSuccess = { res ->
                            SyncDiagnostics.record(
                                operation = "writeback",
                                channel = "divingFish",
                                message = if (res.uploadedCount == 0) "水鱼无需更新" else "水鱼上传成功",
                                uploadedCount = res.uploadedCount,
                                skippedCount = res.skippedCount,
                                durationMs = SyncDiagnostics.elapsedMs(start)
                            )
                            WritebackChannelStatus(
                                channel = SyncChannelKind.DIVING_FISH,
                                uploadedCount = res.uploadedCount,
                                skippedCount = res.skippedCount
                            )
                        },
                        onFailure = { err ->
                            recordDiagnosticFailure(operation = "writeback", channel = "divingFish", error = err, start = start, message = "上传水鱼成绩失败")
                            if (err is CancellationException) throw err
                            WritebackChannelStatus(
                                channel = SyncChannelKind.DIVING_FISH,
                                uploadedCount = 0,
                                skippedCount = 0,
                                errorMessage = (err as? MaimaiAPIException)?.recoveryMessage ?: (err.message ?: "上传失败")
                            )
                        }
                    )
                }

                SyncChannelKind.LXNS -> {
                    val lxns = identity.lxns ?: continue
                    val start = startDiagnostic("writeback", "开始上传落雪成绩", channel = "lxns")
                    val outcome = runCatching {
                        writebackToLXNS(
                            identityId = identityId,
                            binding = lxns,
                            localRecords = localRecords,
                            cnSongsById = cnCatalog
                        )
                    }
                    results += outcome.fold(
                        onSuccess = { res ->
                            SyncDiagnostics.record(
                                operation = "writeback",
                                channel = "lxns",
                                message = if (res.uploadedCount == 0) "落雪无需更新" else "落雪上传成功",
                                uploadedCount = res.uploadedCount,
                                skippedCount = res.skippedCount,
                                durationMs = SyncDiagnostics.elapsedMs(start)
                            )
                            WritebackChannelStatus(
                                channel = SyncChannelKind.LXNS,
                                uploadedCount = res.uploadedCount,
                                skippedCount = res.skippedCount
                            )
                        },
                        onFailure = { err ->
                            recordDiagnosticFailure(operation = "writeback", channel = "lxns", error = err, start = start, message = "上传落雪成绩失败")
                            if (err is CancellationException) throw err
                            WritebackChannelStatus(
                                channel = SyncChannelKind.LXNS,
                                uploadedCount = 0,
                                skippedCount = 0,
                                errorMessage = (err as? MaimaiAPIException)?.recoveryMessage ?: (err.message ?: "上传失败")
                            )
                        }
                    )
                }

                SyncChannelKind.SELF_HOSTED -> Unit
            }
        }

        return WritebackSummary(results = results)
    }

    private suspend fun writebackToDivingFish(
        identityId: String,
        binding: DivingFishBinding,
        localRecords: List<ProberRecord>,
        songsById: Map<Int, SongData>,
        cnSongsById: Map<Int, SongData>
    ): WritebackChannelOutcome {
        val cloudRecords = fetchDivingFishRecordsRaw(identityId).records
        val secret = channelSecret<DivingFishSecret>(identityId, SyncChannelKind.DIVING_FISH)
        val username = binding.username.ifEmpty { secret.username }
        val password = secret.password
        val needsTitleMap = ScoreSyncEngine.needsDivingFishTitleMap(
            localRecords = localRecords,
            cloudRecords = cloudRecords,
            cnSongsById = cnSongsById
        )
        if (needsTitleMap && divingFishMusicTitles.isEmpty()) {
            val fetchedTitles = runCatchingCancellable { MaimaiAPI.fetchDivingFishMusicTitles() }.getOrNull()
            if (fetchedTitles.isNullOrEmpty()) {
                throw MaimaiAPIException.HttpError(-1, "获取水鱼曲名列表失败，已取消本次上传以避免误匹配曲目")
            }
            divingFishMusicTitles = fetchedTitles
        }

        val result = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords = localRecords,
            cloudRecords = cloudRecords,
            songsById = songsById,
            cnSongsById = cnSongsById,
            musicTitlesById = divingFishMusicTitles
        )
        val uploads = result.uploads
        if (uploads.isEmpty()) {
            return WritebackChannelOutcome(0, result.skippedDeletedCount, result.sampleSkippedSongIds)
        }

        when (binding.authMethod) {
            ScoreAuthMethod.DIVING_FISH_PASSWORD -> {
                val usedCookie = try {
                    ticket(identityId)
                    MaimaiAPI.uploadDivingFishRecordsByCookie(uploads, secret.cookie)
                    secret.cookie
                } catch (err: Throwable) {
                    if (MaimaiAPI.shouldRetryUploadLogin(err) && username.isNotEmpty() && password.isNotEmpty()) {
                        val freshCookie = MaimaiAPI.loginDivingFish(username, password)
                        ticket(identityId)
                        MaimaiAPI.uploadDivingFishRecordsByCookie(uploads, freshCookie)
                        freshCookie
                    } else {
                        throw err
                    }
                }
                if (usedCookie != secret.cookie) {
                    saveRotatedSecret(identityId, SyncChannelKind.DIVING_FISH, secret.copy(cookie = usedCookie))
                }
            }

            ScoreAuthMethod.DIVING_FISH_IMPORT_TOKEN -> {
                ticket(identityId)
                MaimaiAPI.uploadDivingFishRecordsByImportToken(uploads, secret.importToken)
            }

            else -> Unit
        }
        return WritebackChannelOutcome(uploads.size, result.skippedDeletedCount, result.sampleSkippedSongIds)
    }

    private suspend fun requireLXNSWrite(id: String): LXNSSecret {
        val secret = channelSecret<LXNSSecret>(id, SyncChannelKind.LXNS)
        if (identities.firstOrNull { it.id == id }?.lxns?.hasWriteScope != true ||
            !secret.allowsWrite(fallback = true)) {
            throw MaimaiAPIException.Unauthorized("落雪授权缺少写入权限，请重新授权")
        }
        return secret
    }

    private suspend fun writebackToLXNS(
        identityId: String,
        binding: LXNSBinding,
        localRecords: List<ProberRecord>,
        cnSongsById: Map<Int, SongData>
    ): WritebackChannelOutcome {
        val cloudRecords = fetchLXNSRecordsRaw(identityId, forUpload = true).records
        val result = ScoreSyncEngine.buildLXNSWriteback(
            localRecords = localRecords,
            cloudRecords = cloudRecords,
            cnSongsById = cnSongsById
        )
        val uploads = result.uploads
        if (uploads.isEmpty()) {
            return WritebackChannelOutcome(0, result.skippedDeletedCount, result.sampleSkippedSongIds)
        }

        try {
            when (binding.authMethod) {
                ScoreAuthMethod.LXNS_OAUTH -> {
                    // The preceding read has already refreshed and verified this credential.
                    val bearer = requireLXNSWrite(identityId).accessToken
                    try {
                        MaimaiAPI.uploadLXNSScoresByBearer(uploads, bearer)
                    } catch (_: MaimaiAPIException.Unauthorized) {
                        val refreshed = validLXNSAccessToken(
                            identityId = identityId,
                            forceRefresh = true,
                            failedAccessToken = bearer
                        )
                        requireLXNSWrite(identityId)
                        val player = retryScoreRead { MaimaiAPI.fetchLXNSOAuthPlayer(refreshed) }
                        updateIdentity(identityId) { it.confirmingLXNSPlayer(player.friendCode, forUpload = true) }
                        ticket(identityId)
                        MaimaiAPI.uploadLXNSScoresByBearer(uploads, refreshed)
                    }
                }

                ScoreAuthMethod.LXNS_PERSONAL_TOKEN -> {
                    val secret = channelSecret<LXNSSecret>(identityId, SyncChannelKind.LXNS)
                    MaimaiAPI.uploadLXNSScoresByPersonalToken(uploads, secret.personalToken)
                }

                else -> Unit
            }
        } catch (err: MaimaiAPIException.HttpError) {
            if (err.code == 403) {
                updateIdentity(identityId) { it.copy(lxns = it.lxns?.copy(hasWriteScope = false)) }
            }
            throw err
        }
        return WritebackChannelOutcome(uploads.size, result.skippedDeletedCount, result.sampleSkippedSongIds)
    }

    /**
     * Single-flight per-identity `Mutex` serialization for LXNS OAuth `refresh_token` rotation.
     * Immediately persists rotated `refresh_token` under `NonCancellable` before releasing the lock.
     */
    private suspend fun validLXNSAccessToken(
        identityId: String,
        forceRefresh: Boolean,
        failedAccessToken: String? = null
    ): String {
        val lower = identityId.lowercase(Locale.ROOT)
        val mutex = tokenRefreshMutexes.getOrPut(lower) { Mutex() }
        return mutex.withLock {
            val currentSecret = channelSecret<LXNSSecret>(lower, SyncChannelKind.LXNS)
            val nowSec = System.currentTimeMillis() / 1000L
            val alreadyRotatedSinceFailure = failedAccessToken != null &&
                currentSecret.accessToken.isNotEmpty() &&
                currentSecret.accessToken != failedAccessToken

            if ((!forceRefresh || alreadyRotatedSinceFailure) &&
                currentSecret.accessToken.isNotEmpty() &&
                currentSecret.accessTokenExpiresAtEpochSec != null &&
                nowSec < currentSecret.accessTokenExpiresAtEpochSec - SyncPolicy.OAUTH_EXPIRY_BUFFER_SEC
            ) {
                return@withLock currentSecret.accessToken
            }

            if (currentSecret.refreshToken.isEmpty()) {
                throw MaimaiAPIException.Unauthorized("落雪授权已过期，请解绑后重新绑定")
            }

            val refreshed = MaimaiAPI.refreshLXNSToken(currentSecret.refreshToken)
            ticket(lower)
            val rotatedAtSec = System.currentTimeMillis() / 1000L
            val updatedSecret = currentSecret.copy(
                accessToken = refreshed.accessToken,
                refreshToken = refreshed.refreshToken?.takeIf { it.isNotEmpty() } ?: currentSecret.refreshToken,
                accessTokenExpiresAtEpochSec = rotatedAtSec + refreshed.expiresIn,
                grantedScopes = refreshed.scope ?: currentSecret.grantedScopes
            )
            saveRotatedSecret(lower, SyncChannelKind.LXNS, updatedSecret)
            if (refreshed.scope != null) {
                updateIdentity(lower) {
                    it.copy(lxns = it.lxns?.copy(hasWriteScope = updatedSecret.allowsWrite(fallback = false)))
                }
            }
            refreshed.accessToken
        }
    }

    private fun pureCNSongsLookup(): Map<Int, SongData> = cnSongsById

    // A profile can be opened without switching the active player or catalog.
    internal val archiveSongs: Map<Int, SongData> get() = cnSongsById

    private suspend fun <T> readArchive(
        identityId: String, read: (RecordRepository, PlayerIdentity) -> T
    ): T = withContext(Dispatchers.Main.immediate) {
        val id = identityId.lowercase(Locale.ROOT)
        if (credentialStoreLoadFailed) throw RecordRepository.Failure.Unreadable()
        val identity = identities.firstOrNull { it.id == id } ?: throw RecordRepository.Failure.Unreadable()
        val permit = coordinator.generations.capture(id)
        val revision = archiveRevisions[id]
        val result = withContext(Dispatchers.IO) {
            permit.check(id)
            read(recordRepository, identity)
        }
        permit.check(id)
        if (credentialStoreLoadFailed || identity !in identities || archiveRevisions[id] != revision) {
            throw CancellationException("档案已变更")
        }
        result
    }

    internal suspend fun playerArchive(identityId: String): PlayerArchiveSnapshot =
        readArchive(identityId) { repo, player -> repo.loadPlayerArchive(player) }

    internal suspend fun archiveReview(identityId: String, seq: Long): ArchiveReview =
        readArchive(identityId) { repo, player -> repo.loadArchiveReview(player, seq) }

    internal suspend fun archivePlays(identityId: String, seq: Long): ArchivePlayTable? =
        readArchive(identityId) { repo, player -> repo.loadArchivePlays(player, seq) }

    internal suspend fun archiveChart(identityId: String, songId: Int, levelIndex: Int, seq: Long?, type: String?): ArchiveChartHistory =
        readArchive(identityId) { repo, player -> repo.loadArchiveChart(player, songId, levelIndex, seq, type) }

    private fun scoreImportSongLookup(): Map<Int, SongData> {
        val merged = HashMap<Int, SongData>(songsById.size + cnSongsById.size)
        merged.putAll(songsById)
        merged.putAll(cnSongsById)
        return merged
    }

    private suspend fun loadRecordsSnapshot(identityId: String): List<ProberRecord> {
        val lower = identityId.lowercase(Locale.ROOT)
        val permit = ticket(lower)
        val player = identities.firstOrNull { it.id == lower } ?: throw CancellationException("档案已移除")
        val disk = withContext(Dispatchers.IO) { recordRepository.load(player) }
        permit.check(lower)
        if (disk.isEmpty() && recordsOwnerIdentityId == lower && records.isNotEmpty()) throw RecordRepository.Failure.Unreadable()
        return disk
    }

    private suspend fun installFetchedRecords(
        fetched: List<ProberRecord>,
        identityId: String,
        syncMode: SyncMode,
        makeActive: Boolean,
        syncedAt: Long = System.currentTimeMillis(),
        observations: List<ArchiveObservation>,
        update: (PlayerIdentity) -> PlayerIdentity = { it }
    ) {
        val lower = identityId.lowercase(Locale.ROOT)
        val permit = ticket(lower)
        val player = identities.firstOrNull { it.id == lower } ?: throw CancellationException("档案已移除")
        val hasMemoryRecords = recordsOwnerIdentityId == lower && records.isNotEmpty()
        val catalog = cnSongsById
        saveRecordSnapshot(
            save = {
                recordRepository.save(fetched, player, permit, syncMode, syncedAt, observations, catalog, hasMemoryRecords)
            },
            publish = { committed ->
                ticket(lower)
                updateIdentity(lower) { identity ->
                    val updated = update(identity)
                    updated.copy(
                        lastSyncMode = syncMode,
                        lastSyncedAtEpochMs = syncedAt,
                        lastFullSyncAtEpochMs = if (syncMode == SyncMode.FULL) syncedAt else updated.lastFullSyncAtEpochMs,
                        hasMixedScoreSources = syncMode != SyncMode.FULL && updated.hasMixedScoreSources
                    )
                }
                ticket(lower)
                if (makeActive && canActivateAfterBinding(lower)) {
                    isRestoringCachedRecords = false
                    setActiveIdentityInternal(lower, restoreFromCache = false)
                }
                if (activeIdentityId == lower) {
                    recordsEpoch += 1
                    isRestoringCachedRecords = false
                    ratingSync.commit(activeRatingRequest, lower, serverRegion, syncMode)
                    setRecordsSnapshot(committed, ownerIdentityId = lower)
                }
            },
            didCommit = { published ->
                // A durable batch may outlive its ticket. Re-read it as cache, without a confirmation.
                if (!published && activeIdentityId == lower) {
                    ratingSync.markUnpublished()
                    restoreCachedRecords()
                }
                didUpdateArchive(lower)
                if (published && catalog.isEmpty() && cnSongsById.isNotEmpty()) prepareArchives(cnSongsById)
            }
        )
    }

    private val unknownSongScope: CatalogSync.PendingSongs.Scope?
        get() {
            val id = activeIdentityId ?: return null
            if (recordsOwnerIdentityId != id) return null
            return CatalogSync.PendingSongs.Scope(id, identitySelectionEpoch, regionEpoch)
        }

    private suspend fun refreshCNCatalogIfUnknownSongsFound(
        syncedRecords: List<ProberRecord>,
        identityId: String
    ) {
        val scope = unknownSongScope ?: return
        if (!catalogSetup.enabled || syncedRecords.isEmpty() || isLoadingLocalData || scope.identityId != identityId.lowercase(Locale.ROOT) ||
            !CatalogSyncTarget.unknownSongDue(lastUnknownSongCatalogRefreshMs, System.currentTimeMillis())) return
        pendingUnknownSongs.enqueue(syncedRecords, scope, cnSongsById)
        drainUnknownSongs()
    }

    private suspend fun drainUnknownSongs() {
        val scope = unknownSongScope
        val unknownSongIds = pendingUnknownSongs.take(scope, records, cnSongsById, busy = catalogActivity.busy || isFetchingCNSongs)
        if (scope == null || unknownSongIds.isEmpty()) return
        currentCoroutineContext().ensureActive()
        val now = System.currentTimeMillis()
        if (!CatalogSyncTarget.unknownSongDue(lastUnknownSongCatalogRefreshMs, now)) return
        val mode = catalogMode(CatalogSyncTarget.SONGS, now, CatalogRequest.UNKNOWN_SONG) ?: return
        lastUnknownSongCatalogRefreshMs = now
        isFetchingCNSongs = true
        try {
            val start = startDiagnostic("catalog_sync", "开始国服曲库同步（自动，区服：cn）", channel = "lxns")
            val (fetchedSongs, error) = try {
                performLXNSCatalogSync(CatalogSync(CatalogRequest.UNKNOWN_SONG), songs = mode, unknownSongIds = unknownSongIds)
            } catch (error: Throwable) {
                recordDiagnosticFailure(operation = "catalog_sync", channel = "lxns", error = error, start = start, message = "国服曲库同步失败")
                throw error
            }
            if (error != null) {
                recordDiagnosticFailure(operation = "catalog_sync", channel = "lxns", error = error, start = start, message = "国服曲库同步失败")
            } else {
                finishDiagnostic("catalog_sync", "国服曲库同步完成（曲目=${fetchedSongs?.size ?: 0}）", start, channel = "lxns")
            }
            if (fetchedSongs.isNullOrEmpty()) return

            val cnSnapshot = storeCNBaseline(fetchedSongs)
            if (serverRegion == MaimaiConstants.ServerRegion.CN) {
                applySnapshot(cnSnapshot, epoch = regionEpoch)
            } else {
                zetarakuCatalog?.let { applyZetarakuCatalog(it, region = serverRegion, epoch = regionEpoch) }
            }

            if (scope == unknownSongScope) {
                val lookup = scoreImportSongLookup()
                val reprojected = records.map { rec ->
                    lookup[rec.songId]?.let { rec.projected(onto = it, region = serverRegion) } ?: rec
                }
                ratingSync.reproject()
                setRecordsSnapshot(reprojected, ownerIdentityId = scope.identityId)
            }
        } finally {
            isFetchingCNSongs = false
        }
    }

    private fun setActiveIdentityInternal(identityId: String?, restoreFromCache: Boolean) {
        val previousId = activeIdentityId
        val lower = identityId?.lowercase(Locale.ROOT)
        activeIdentityId = lower
        if (lower != null) {
            prefs.edit().putString(PreferenceKeys.activeIdentityId, lower).apply()
        } else {
            prefs.edit().remove(PreferenceKeys.activeIdentityId).apply()
        }
        if (restoreFromCache) {
            restoreCachedRecords()
        } else if (lower != previousId) {
            recordsEpoch += 1
            isRestoringCachedRecords = false
            setCachedRecords(emptyList(), ownerIdentityId = null)
        }
    }

    private fun restoreCachedRecords(): Job? {
        val targetId = activeIdentityId
        recordsEpoch += 1
        val epoch = recordsEpoch
        val keep = RatingSyncState.canKeepSnapshot(recordsOwnerIdentityId, targetId, records.isNotEmpty(), credentialStoreLoadFailed)
        isRestoringCachedRecords = targetId != null && !keep
        if (!keep) setCachedRecords(emptyList(), ownerIdentityId = null)
        if (targetId == null) return null

        return storeScope.launch { restoreArchive(targetId, epoch) }
    }

    private suspend fun restoreArchive(id: String, epoch: Int) {
        if (activeIdentityId != id || recordsEpoch != epoch) return
        val player = identities.firstOrNull { it.id == id }
        if (credentialStoreLoadFailed || player == null) {
            isRestoringCachedRecords = false
            return
        }
        val restored = withContext(Dispatchers.IO) { runCatchingCancellable { recordRepository.loadSnapshot(player) } }
        if (activeIdentityId != id || recordsEpoch != epoch) return
        isRestoringCachedRecords = false
        if (credentialStoreLoadFailed) return
        val current = activeIdentity ?: return
        if (current.archiveLinks != player.archiveLinks) {
            restoreCachedRecords()?.join()
            return
        }
        restored.onSuccess {
            if (it.records.isEmpty() && recordsOwnerIdentityId == id.lowercase(Locale.ROOT) && records.isNotEmpty()) {
                lastSyncFailure = SyncFailureNotice(id, "本地成绩库不可用，已停止覆盖")
                return
            }
            val changed = recordsOwnerIdentityId != id.lowercase(Locale.ROOT) || records != it.records
            ratingSync.restore(it.mode, recordsChanged = changed)
            if (changed) setRecordsSnapshot(it.records, ownerIdentityId = id)
        }.onFailure { lastSyncFailure = SyncFailureNotice(id, it.message ?: "本地成绩库不可用，已停止覆盖") }
    }

    // Search, Filter & Favorites

    fun isFavorite(song: SongData): Boolean = song.id in favoriteIds

    fun toggleFavorite(song: SongData) {
        favoriteIds = if (song.id in favoriteIds) {
            favoriteIds - song.id
        } else {
            favoriteIds + song.id
        }
    }

    // MARK: - Recommendation Plan (red / black list)

    fun recommendPlanStatus(songId: Int, difficultyIndex: Int): RecommendPlanStatus {
        val key = ScoreRecommender.chartPlanKey(songId, difficultyIndex)
        if (key in recommendPinnedKeys) return RecommendPlanStatus.PINNED
        if (key in recommendExcludedKeys) return RecommendPlanStatus.EXCLUDED
        return RecommendPlanStatus.NONE
    }

    /** Sets one chart's plan status strictly exclusively: pinning removes any exclusion and vice versa; `NONE` removes it from both lists. */
    fun setRecommendPlanStatus(status: RecommendPlanStatus, songId: Int, difficultyIndex: Int) {
        val key = ScoreRecommender.chartPlanKey(songId, difficultyIndex)
        if (!ratingCanSetGoals) return
        val id = activeIdentityId ?: return
        updateModules { modules -> modules.updatePlan(id) { it.setting(status, key) } }
    }

    fun clearRecommendExcluded() {
        if (!ratingCanSetGoals) return
        val id = activeIdentityId ?: return
        updateModules { it.updatePlan(id) { plan -> plan.copy(excluded = emptySet()) } }
    }

    fun addSearchHistory(term: String) {
        val trimmed = term.trim()
        if (trimmed.isEmpty()) return
        val next = buildList {
            add(trimmed)
            for (item in searchHistory) {
                if (item != trimmed && size < 20) {
                    add(item)
                }
            }
        }
        searchHistory = next
    }

    fun clearSearchHistory() {
        searchHistory = emptyList()
    }

    fun songFilterQuery(criteria: SongFilterCriteria) = SongFilter.Query(
        revision = catalogRevision,
        criteria = criteria,
        region = serverRegion,
        favoriteIds = if (criteria.onlyFavorites) favoriteIds else emptySet()
    ).matchingCatalog(catalogRegion ?: serverRegion)

    // Rating, Records & Counterpart Queries

    fun songById(rawId: String): SongData? {
        val numeric = rawId.toIntOrNull()
        if (numeric != null) {
            songsById[numeric]?.let { return it }
        }
        return songs.firstOrNull { it.id == rawId }
    }

    fun record(songId: Int, difficultyIndex: Int): ProberRecord? {
        if (songId <= 0) return null
        recordsByKey["${songId}_$difficultyIndex"]?.let { return it }
        if (difficultyIndex == 11) {
            return recordsByKey["${songId}_10"]
        }
        return null
    }

    fun fitDiff(songId: Int, chartIndex: Int): Double? {
        if (songId <= 0) return null
        return chartStats[songId]?.getOrNull(chartIndex)?.fitDiff
    }

    fun counterpartSong(song: SongData): SongData? {
        if (song.isUtage) return null
        if (song.numericId > 0) {
            val targetId = if (song.numericId < 10_000) song.numericId + 10_000 else song.numericId - 10_000
            val candidate = songsById[targetId]
            if (candidate != null &&
                !candidate.isUtage &&
                candidate.isDisabled != true &&
                candidate.title == song.title &&
                candidate.isDX != song.isDX
            ) {
                return candidate
            }
        }
        return songs.firstOrNull { candidate ->
            !candidate.isUtage &&
                candidate.isDisabled != true &&
                candidate.isDX != song.isDX &&
                candidate.title == song.title &&
                candidate.basicInfo.genre == song.basicInfo.genre
        }
    }

    /**
     * Baseline single-song rating a chart must exceed to increase total B50 rating.
     * Enabled across ALL 3 regions (`CN`, `INTL`, `JP`) whenever [isLoggedIn] is true.
     */
    fun b50BaselineRating(song: SongData, difficultyIndex: Int): Int? {
        if (!isLoggedIn || song.isUtage || song.isDisabled == true) return null
        return ScoreRecommender.bucketBaselineRating(song, difficultyIndex, best50Summary)
    }

    // Internal Utilities

    private fun readOptionalEpochMs(key: String): Long? {
        if (!prefs.contains(key)) return null
        val raw = runCatching { prefs.getLong(key, -1L) }.getOrDefault(-1L)
        if (raw <= 0L) return null
        return if (raw < 100_000_000_000L) raw * 1000L else raw
    }

    private fun writeOptionalString(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(key)
        } else {
            editor.putString(key, value)
        }
        editor.apply()
    }

    private fun writeOptionalEpochMs(key: String, value: Long?) {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(key)
        } else {
            editor.putLong(key, value)
        }
        editor.apply()
    }

    companion object {
        private val SYNC_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

        private val knownTransitionalCNPlates: Map<String, Pair<String, List<String>>> = mapOf(
            "舞萌DX 2026" to ("彩 · 舞萌DX 2026" to listOf("彩極", "彩将", "彩神", "彩舞舞")),
            "舞萌DX 2027" to (
                "丸 / 廻 · 舞萌DX 2027" to listOf(
                    "丸極", "丸将", "丸神", "丸舞舞", "廻極", "廻将", "廻神", "廻舞舞"
                )
                )
        )

        /**
         * Pure transitional plate-scope builder: for every non-classic CN version
         * present in the effective CN catalog that the official LXNS plate list
         * does not cover yet (title/version), append an independent
         * `current_<version>` preview group, in `cnVersionRegistry` order.
         * Deliberately decoupled from `isNew`: since 2027 B15 spans two majors,
         * filtering by `isNew` would merge 2026 and 2027 songs into one plate.
         */
        fun appendingCurrentCNPlateGroups(
            officialGroups: List<CNPlateRuleGroup>,
            songs: List<SongData>
        ): List<CNPlateRuleGroup> {
            val list = officialGroups.toMutableList()
            val eligible = songs.filter { !it.isUtage && it.isDisabled != true && it.numericId > 0 }
            for (spec in MaimaiConstants.cnVersionRegistry) {
                if (spec.isClassicEra) continue
                val ids = eligible.filter { it.basicInfo.from == spec.name }.map { it.numericId }
                if (ids.isEmpty()) continue
                val alreadyCovered = officialGroups.any {
                    it.title == spec.name || it.title.contains(spec.name) ||
                        it.resolvedVersionAsset == spec.asset
                }
                if (alreadyCovered) continue
                val plateMeta = knownTransitionalCNPlates[spec.name]
                list += CNPlateRuleGroup(
                    id = "current_${spec.name}",
                    title = plateMeta?.first ?: spec.name,
                    versionAsset = MaimaiConstants.cnVersionAsset(spec.name) ?: spec.asset,
                    badges = plateMeta?.second ?: emptyList(),
                    basicToMasterSongIds = ids,
                    remasterSongIds = emptyList()
                )
            }
            return list
        }

        fun migrateLegacyPlateScopeId(legacyIndex: Int, scopes: List<PlateCheckScope>): String? {
            val legacyOrder = scopes.filter { it.id != "覇者" }
            return if (legacyIndex in legacyOrder.indices) {
                legacyOrder[legacyIndex].id
            } else {
                scopes.firstOrNull()?.id
            }
        }

        private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
            return try {
                Result.success(block())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

        private fun buildSnapshotSync(list: List<SongData>): SongSnapshot {
            val enriched = SongData.mergingCounterpartAliases(list)
            val sorted = enriched.sortedWith(SongData.defaultSortComparator)
            val seenIds = HashSet<String>(sorted.size)
            val ordered = sorted.filter { seenIds.add(it.id) }
            val map = HashMap<Int, SongData>(ordered.size)
            val byLevel = HashMap<String, MutableList<LevelCheckChartItem>>()
            for (song in ordered) {
                if (song.numericId > 0) {
                    map[song.numericId] = song
                }
                if (!song.isUtage && song.isDisabled != true) {
                    for (chart in song.resolvedCharts) {
                        byLevel.getOrPut(chart.level) { mutableListOf() }
                            .add(LevelCheckChartItem(song = song, chart = chart))
                    }
                }
            }
            val levelBuckets = HashMap<String, List<LevelCheckDSBucket>>(byLevel.size)
            for ((level, items) in byLevel) {
                val grouped = items.groupBy { (it.chart.ds * 10.0).roundToInt() }
                levelBuckets[level] = grouped.keys
                    .sortedDescending()
                    .map { tenths ->
                        LevelCheckDSBucket(
                            ds = tenths / 10.0,
                            items = grouped[tenths].orEmpty()
                        )
                    }
            }
            return SongSnapshot(
                songs = ordered,
                songsById = map,
                levelCheckBuckets = levelBuckets
            )
        }

        private fun formatSyncTimestamp(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs)
                .atZone(ZoneId.systemDefault())
                .format(SYNC_TIME_FORMATTER)
    }
}
