package dev.sorrowrain.starfold.services

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Same-version repairs also invalidate rendered images, without altering the signed version. */
object CatalogAssetChanges {
    private val changes = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changes.asStateFlow()
    private val covers = MutableStateFlow(0L)
    val coverRevision: StateFlow<Long> = covers.asStateFlow()
    private val icons = MutableStateFlow(0L)
    val iconRevision: StateFlow<Long> = icons.asStateFlow()
    private val pending = mutableSetOf<String>()
    private var scheduled = false

    @Synchronized
    internal fun advance(kinds: Set<String>) {
        if (kinds.isEmpty()) return
        pending.removeAll(kinds)
        if ("jacket" in kinds || "overseas" in kinds) covers.update { it + 1L }
        if ("icon" in kinds) icons.update { it + 1L }
        changes.update { it + 1L }
    }

    // A pack publication supersedes only replacements from its own group.
    @Synchronized
    internal fun queueReplacement(scope: CoroutineScope, kind: String) {
        pending.add(kind)
        if (scheduled) return
        scheduled = true
        scope.launch {
            delay(250)
            synchronized(this@CatalogAssetChanges) {
                scheduled = false
                advance(pending.toSet())
            }
        }
    }
}

data class CatalogAssetStatus(
    val thumbnailBytes: Long = 0,
    val originalBytes: Long = 0,
    val ready: Int = 0,
    val total: Int = 0,
    val busy: Boolean = false
)

object CatalogAssets {
    @Volatile private var application: Context? = null
    @Volatile private var instance: CatalogAssetStore? = null

    @Synchronized
    fun initialize(context: Context) {
        if (application == null) application = context.applicationContext
    }

    // Resolving directories and restoring pins both happen off the main thread, just once.
    private suspend fun store(): CatalogAssetStore? {
        instance?.let { return it }
        val app = application ?: return null
        return withContext(Dispatchers.IO) {
            synchronized(this@CatalogAssets) {
                instance ?: CatalogAssetStore(
                    CatalogAssetFiles(File(app.noBackupFilesDir, "CatalogAssets-v1"), File(app.cacheDir, "CatalogOriginals-v1"))
                ).also { instance = it }
            }
        }
    }

    suspend fun hasCoverPacks(): Boolean = store()?.hasCoverPacks() ?: false
    suspend fun prepareCoversChecked() = checkNotNull(store()).prepareCoversChecked()
    suspend fun image(kind: String, id: String, original: Boolean): ByteArray? = store()?.image(kind, id, original)
    suspend fun revision(): Long = store()?.revision() ?: 0L
    internal fun observe(release: CatalogRelease) { instance?.observe(release) }
    internal suspend fun needsOverseasCover(filename: String, jacketId: String) =
        store()?.needsOverseasCover(filename, jacketId) ?: false
    suspend fun status(): CatalogAssetStatus = store()?.status() ?: CatalogAssetStatus()
    suspend fun updateCovers() = checkNotNull(store()).updateCovers()
    suspend fun repair() = checkNotNull(store()).repair()
    suspend fun clearOriginals() { store()?.clearOriginals() }
}

/** Maintenance is serial. Row loads share index and single-file work without waiting for a ZIP transfer. */
internal class CatalogAssetStore(
    private val files: CatalogAssetFiles,
    private val originalLimit: Long = 192L * 1_048_576,
    private val writeThumbnail: suspend (File, ByteArray) -> Unit = { file, data -> writeBytesAtomically(file, data) },
    private val onRangeFailure: suspend () -> Unit = {},
    private val release: suspend (Boolean) -> CatalogRelease = CatalogCDN::release,
    private val fetch: suspend (CatalogObject, Boolean) -> ByteArray = CatalogCDN::data
) {
    private enum class Job { PREPARE, UPDATE, REPAIR }

    private val coverKinds = listOf("jacket", "overseas")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val maintenance = Mutex()
    private val jobs = mutableMapOf<Job, Deferred<Unit>>()
    private val loading = mutableMapOf<CatalogObject, Deferred<CatalogAssetIndex>>()
    private val writing = ConcurrentHashMap<File, CompletableDeferred<Unit>>()
    private val indexes = ConcurrentHashMap<CatalogObject, CatalogAssetIndex>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val publication = Any()
    private val originalLock = Any()
    @Volatile private var state = files.loadState()
    @Volatile private var latest: CatalogRelease? = null
    @Volatile private var originalEpoch = 0L
    private var originalSize: Long? = null
    private var readers = 0
    private var needsCleanup = false
    private val verifiedForCleanup = mutableMapOf<String, CatalogAssetPin>()

    fun revision(): Long = state.version

    // A manual metadata refresh can advance the manifest without opting in to any packs.
    fun observe(release: CatalogRelease) = synchronized(publication) {
        if (release.configVersion > (latest?.configVersion ?: 0L) &&
            release.configVersion >= state.version &&
            (release.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis()) latest = release
    }

    // A shared song identity can have different art. No network requests for row planning.
    suspend fun needsOverseasCover(filename: String, jacketId: String): Boolean = withContext(Dispatchers.IO) {
        val snapshot = state
        val index = localIndex(snapshot.current("overseas")?.index, "overseas")
        val extra = index?.supplement ?: return@withContext false
        filename in index.items && (extra.shared[filename] != jacketId ||
            extra.jacketSha256 != snapshot.current("jacket")?.index?.sha256)
    }

    // Only complete installations have pins here. Loose images never opt a user in.
    fun hasCoverPacks(): Boolean = state.installed.keys.containsAll(coverKinds)

    suspend fun prepareCoversChecked() {
        currentCoroutineContext().ensureActive()
        try {
            run(Job.PREPARE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (status, code) = SyncDiagnostics.failureFields(e)
            SyncDiagnostics.record(operation = "catalog_assets", statusCode = status,
                errorCode = code, message = "曲绘包未全部更新，保留可用资源")
            throw e
        }
    }

    suspend fun updateCovers() = run(Job.UPDATE)
    suspend fun repair() = run(Job.REPAIR)

    suspend fun clearOriginals() = withContext(Dispatchers.IO) {
        synchronized(originalLock) {
            originalEpoch++
            files.originals.deleteRecursively()
            originalSize = null
        }
    }

    private suspend fun <K, V> shared(
        tasks: MutableMap<K, Deferred<V>>, key: K, operation: suspend () -> V
    ): V {
        val task = synchronized(tasks) {
            tasks[key] ?: scope.async(start = CoroutineStart.LAZY) { operation() }.also { created ->
                tasks[key] = created
                created.invokeOnCompletion { synchronized(tasks) { tasks.remove(key, created) } }
            }
        }
        return task.await()
    }

    private suspend fun run(job: Job) = shared(jobs, job) {
        maintenance.withLock {
            try { refresh(job) } finally { cleanup() }
        }
    }

    private suspend fun manifest(force: Boolean): CatalogRelease {
        val value = release(force)
        synchronized(publication) {
            checkCurrent(value)
            latest = value
        }
        return value
    }

    private fun checkCurrent(value: CatalogRelease) {
        if (value.configVersion < maxOf(state.version, latest?.configVersion ?: 0) ||
            (value.expiresAt ?: Long.MAX_VALUE) <= System.currentTimeMillis()) throw IOException("Stale catalog")
    }

    // The CDN stops sharing as soon as the response arrives. Serialize through
    // the atomic write, then let the next caller recheck the content-addressed file.
    private suspend inline fun <T> withWriter(file: File, operation: () -> T): T {
        val completed = CompletableDeferred<Unit>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val owner = writing.putIfAbsent(file, completed) ?: break
            owner.await() // Cancellation only releases this waiter.
        }
        return try {
            operation()
        } finally {
            writing.remove(file, completed)
            completed.complete(Unit)
        }
    }

    private suspend fun refresh(job: Job) {
        val auto = job == Job.PREPARE
        val kinds = coverKinds.filter { job != Job.REPAIR || it in state.installed }
        if (kinds.isEmpty() && state.singles.isEmpty()) return verifyLegacyPacks()
        val value = manifest(force = !auto)
        // Keep a previous supplement and its exact jacket live until both replacements are ready.
        val paired = state.installed["overseas"]?.supplement == true
        if (paired) {
            if (auto && currentPair(value)) return
            // A failed pair can leave staged ZIPs and loose overlays.
            synchronized(publication) { needsCleanup = true }
        }
        for ((kind, pin) in state.installed) {
            if (kind in coverKinds) continue
            for (ref in listOfNotNull(pin.index, pin.base).distinct()) {
                if (!files.present(ref, emptySet())) files.legacyFiles(ref)
            }
        }
        val standalone = if (job == Job.REPAIR && !paired && kinds == listOf("overseas"))
            state.installed["overseas"] else null
        val staged = mutableListOf<Installation>()
        var failure: Exception? = null
        for (kind in kinds) {
            try {
                if (paired && failure != null) break
                val ref = value.resources[kind] ?: throw IOException("Missing catalog resource")
                install(kind, standalone?.index ?: ref, value, auto, jacketReady = failure == null && "jacket" in kinds,
                    standaloneVersion = standalone?.version)?.let(staged::add)
                if (!paired || kind == "overseas") {
                    publish(staged, value)
                    staged.clear()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                staged.clear()
                if (failure == null) failure = e // Legacy full packs can still install independently.
            }
        }
        if (job == Job.REPAIR) {
            try {
                verifyLegacyPacks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
            try {
                repairSingles(value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        failure?.let { throw it }
    }

    private fun currentPair(release: CatalogRelease): Boolean {
        val snapshot = state
        val jacket = snapshot.installed["jacket"] ?: return false
        val overseas = snapshot.installed["overseas"] ?: return false
        if (jacket.version != release.configVersion || overseas.version != release.configVersion ||
            jacket.index != release.resources["jacket"] || overseas.index != release.resources["overseas"] ||
            jacket.supplement || jacket.baseSupplement || overseas.bindingExpiresAt != release.expiresAt) return false
        val domestic = localIndex(jacket.index, "jacket", recheck = true) ?: return false
        val foreign = localIndex(overseas.index, "overseas", recheck = true) ?: return false
        val extra = foreign.supplement ?: return false
        if (!extra.matches(jacket.index, domestic)) return false
        val domesticBase = if (jacket.base == jacket.index) domestic else
            localIndex(jacket.base, "jacket", recheck = true) ?: return false
        val foreignBase = if (overseas.base == overseas.index) foreign else
            localIndex(overseas.base, "overseas", recheck = true) ?: return false
        val physical = overseas.physical(foreignBase) ?: return false
        return files.available(domestic, domesticBase, snapshot.damagedPacks) &&
            files.available(extra.subset, physical, snapshot.damagedPacks) && state == snapshot
    }

    // Only explicit repair can restore a missing installed index. Never advance
    // collectible pins to the current release or redownload a collectible ZIP.
    private suspend fun verifyLegacyPacks() {
        suspend fun pinnedIndex(ref: CatalogObject, kind: String): CatalogAssetIndex {
            localIndex(ref, kind, recheck = true)?.let { return it }
            val index = resolve(ref, kind, recheck = true)
            synchronized(publication) { needsCleanup = true }
            CatalogAssetChanges.advance(setOf(kind))
            return index
        }
        suspend fun verify(pin: CatalogAssetPin, kind: String) {
            val ref = pin.base ?: throw IOException("Missing cached base index")
            val index = pinnedIndex(pin.index, kind)
            val base = if (ref == pin.index) index else pinnedIndex(ref, kind)
            if (!files.verifiedPack(base)) {
                markDamaged(base.pack)
                throw IOException("Damaged cached pack")
            }
            if (pin.base != pin.index && files.patchThumbnails(index, base).any { files.looseImage(it, false) == null }) {
                throw IOException("Missing or damaged cached thumbnail")
            }
        }
        var failure: Exception? = null
        for ((kind, pin) in state.installed) {
            if (kind in coverKinds) continue
            try {
                verify(pin, kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        failure?.let { throw it }
    }

    private suspend fun repairSingles(release: CatalogRelease) {
        val epoch = originalEpoch
        val partial = mutableListOf<CatalogAssetIndex>()
        var failure: Exception? = null
        val repairedKinds = mutableSetOf<String>()
        val repairedImages = mutableSetOf<CatalogObject>()
        // Recheck the exact indexes still pinned after pack repair. Never install a
        // new group or fetch IDs that were only listed in the index.
        for ((kind, pin) in state.singles) {
            if (kind !in release.resources) {
                if (failure == null) failure = IOException("Missing catalog resource")
                continue
            }
            for (ref in listOfNotNull(pin.index, pin.previous)) {
                try {
                    val index = localIndex(ref, kind, recheck = true) ?: run {
                        // A missing collectible index may only be fetched on demand.
                        if (kind !in coverKinds) throw IOException("Missing cached index")
                        resolve(ref, kind, recheck = true).also { repairedKinds.add(kind) }
                    }
                    partial.add(index)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (failure == null) failure = e
                }
            }
        }
        // Sparse installs may still use an old ZIP. Only the current index owns originals.
        val installed = state.installed.mapNotNull { (kind, pin) ->
            if (release.resources[kind] != pin.index && verifiedForCleanup[kind] != pin) return@mapNotNull null
            val index = localIndex(pin.index, kind) ?: return@mapNotNull null
            // Shared overseas thumbnails may have been fetched individually.
            if (pin.supplement) { partial.add(index); null } else index
        }
        val covered = synchronized(publication) {
            verifiedForCleanup.mapNotNull { (kind, pin) ->
                val base = pin.physical(pin.base?.let { indexes[it] })
                if (state.installed[kind] == pin && base != null && base.pack.sha256 !in state.damagedPacks)
                    kind to base else null
            }.toMap()
        }
        for ((ref, original) in files.damagedSingles(partial, installed, covered)) {
            try {
                val file = files.file(ref, original)
                withWriter<Unit>(file) {
                    if (original && epoch != originalEpoch) return@withWriter
                    if (!file.isFile || files.looseImage(ref, original) != null) return@withWriter
                    if (original && ref.bytes > originalLimit) throw IOException("Original exceeds cache budget")
                    checkCurrent(release)
                    val bytes = download(ref, automatic = false)
                    checkCurrent(release)
                    if (cacheSingle(bytes, ref, original, epoch, repairing = true)) repairedImages.add(ref)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
                break // A failed transfer must not fan out into a full catalog retry.
            }
        }
        if (repairedImages.isNotEmpty()) {
            for (index in partial + installed) {
                if (index.items.values.any { it.thumb in repairedImages || it.original in repairedImages }) {
                    repairedKinds.add(index.kind)
                }
            }
        }
        if (repairedKinds.isNotEmpty()) CatalogAssetChanges.advance(repairedKinds)
        failure?.let { throw it }
    }

    private data class Installation(
        val pin: CatalogAssetPin, val pack: CatalogObject, val kind: String, val repaired: Boolean, val count: Int
    )

    private suspend fun install(
        kind: String, ref: CatalogObject, release: CatalogRelease, auto: Boolean, jacketReady: Boolean,
        standaloneVersion: Long?
    ): Installation? {
        val installed = state.installed[kind]
        val oldRef = installed?.base
        val local = localIndex(ref, kind, recheck = true)
        val full = local ?: resolve(ref, kind, recheck = !auto)
        // Keep the full signed index for singles and originals. Only physical ZIP
        // offsets and the set of thumbnails to install come from the subset.
        // A standalone legacy repair must stay on the full overseas view.
        val subset = full.supplement?.takeIf { standaloneVersion == null }?.let { extra ->
            val jacket = release.resources["jacket"]
            val domestic = jacket?.let { indexes[it] }
            if (!jacketReady || jacket == null || domestic == null) throw IOException("Jacket pack unavailable")
            extra.subset.takeIf { extra.matches(jacket, domestic) }
        }
        if (subset != null && installed == null) synchronized(publication) {
            checkCurrent(release)
            val next = state.copy(supplementTarget = ref, counts = state.counts + (kind to subset.items.size))
            if (next != state) {
                files.save(next)
                state = next
            }
        }
        val index = subset ?: full
        val previous = if (oldRef == ref) full else localIndex(oldRef, kind, recheck = true)
        val old = installed?.physical(previous)
        if (auto && local != null && installed?.index == ref && installed.version == release.configVersion &&
            state.installed["overseas"]?.index == release.resources["overseas"] &&
            state.installed["overseas"]?.supplement != true && subset == null &&
            old != null && files.available(index, old, state.damagedPacks) &&
            old.pack.sha256 !in state.damagedPacks) return null
        var repaired = local == null && installed?.index == ref
        var pin = CatalogAssetPin(standaloneVersion ?: release.configVersion, ref, ref,
            baseSupplement = subset != null, supplement = subset != null,
            bindingExpiresAt = if (subset != null) release.expiresAt else null)
        var pack = index.pack
        // A pre-upgrade client may already have downloaded the entire ZIP.
        val plan = if (subset != null && files.verifiedPack(full)) CatalogAssetFiles.Plan.UseFull
            else files.plan(index, old)
        when (plan) {
            CatalogAssetFiles.Plan.UseFull -> {
                pin = pin.copy(baseSupplement = false)
                pack = full.pack
            }
            CatalogAssetFiles.Plan.UsePack -> Unit
            is CatalogAssetFiles.Plan.Patch -> {
                repaired = repaired || plan.missing.isNotEmpty()
                if (plan.missing.all { fillPatch(it, automatic = auto) }) {
                    val prior = checkNotNull(installed)
                    pin = pin.copy(base = prior.base, baseSupplement = prior.baseSupplement)
                    pack = checkNotNull(old).pack
                } else {
                    downloadPack(index, automatic = false)
                }
            }
            is CatalogAssetFiles.Plan.DownloadPack -> {
                if (plan.damaged && old != null) markDamaged(old.pack)
                downloadPack(index, automatic = auto)
                repaired = true
            }
        }
        return Installation(pin, pack, kind, repaired, index.items.size)
    }

    private suspend fun fillPatch(thumb: CatalogObject, automatic: Boolean): Boolean = withWriter(files.file(thumb)) {
        if (files.looseImage(thumb, original = false) != null) return@withWriter true
        val bytes = try {
            download(thumb, automatic)
        } catch (e: Exception) {
            if (automatic || e is CancellationException) throw e
            return@withWriter false
        }
        cacheSingle(bytes, thumb, original = false, epoch = originalEpoch)
    }

    private suspend fun downloadPack(index: CatalogAssetIndex, automatic: Boolean) {
        val bytes = download(index.pack, automatic)
        try {
            files.observeVerification()
            index.verify(bytes)
            writeBytesAtomically(files.file(index.pack), bytes)
        } catch (e: Exception) {
            recordFailure(index.pack)
            throw e
        }
    }

    private fun publish(packs: List<Installation>, release: CatalogRelease) {
        if (packs.isEmpty()) return
        val changed = mutableSetOf<String>()
        synchronized(publication) {
            checkCurrent(release)
            val counts = release.counts().toMutableMap()
            val target = state.pendingSupplement(release)?.takeIf { packs.none { it.kind == "overseas" } }
            if (target != null) state.counts["overseas"]?.let { counts["overseas"] = it }
            var next = state.copy(counts = counts, supplementTarget = target)
            for ((pin, pack, kind, repaired, count) in packs) {
                val current = state.current(kind)
                counts[kind] = count
                val singles = if ((next.singles[kind]?.version ?: 0) <= pin.version) next.singles - kind else next.singles
                next = next.copy(installed = next.installed + (kind to pin), singles = singles,
                    damagedPacks = next.damagedPacks - pack.sha256)
                if (repaired || current == null || current.index != pin.index || current.base != pin.base ||
                    current.baseSupplement != pin.baseSupplement || current.supplement != pin.supplement ||
                    current.bindingExpiresAt != pin.bindingExpiresAt ||
                    pack.sha256 in state.damagedPacks) changed.add(kind)
            }
            if (next != state) {
                files.save(next)
                state = next
            }
            needsCleanup = true
            for (entry in packs) verifiedForCleanup[entry.kind] = entry.pin
        }
        CatalogAssetChanges.advance(changed)
    }

    private fun publishSingle(kind: String, release: CatalogRelease, ref: CatalogObject, replaced: Boolean) {
        synchronized(publication) {
            checkCurrent(release)
            if (state.current(kind)?.index == ref) {
                if (replaced) CatalogAssetChanges.queueReplacement(scope, kind)
                return
            }
            val prior = state.singles[kind]
            val previous = prior?.let { if (indexes.containsKey(it.index)) it.index else it.previous }
            val pin = CatalogAssetPin(release.configVersion, ref, previous = previous?.takeUnless { it == ref })
            val target = state.pendingSupplement(release)
            val counts = if (state.installed["overseas"]?.supplement == true || target != null)
                state.counts else release.counts()
            val next = state.copy(singles = state.singles + (kind to pin), counts = counts, supplementTarget = target)
            files.save(next)
            state = next
            if (prior != null) needsCleanup = true
        }
        CatalogAssetChanges.advance(setOf(kind))
    }

    private fun markDamaged(pack: CatalogObject) {
        synchronized(publication) {
            if (pack.sha256 in state.damagedPacks) return
            state = state.copy(damagedPacks = state.damagedPacks + pack.sha256)
            try { files.save(state) } catch (_: IOException) { /* Still invalidate the in-memory count. */ }
        }
    }

    private fun localIndex(ref: CatalogObject?, kind: String, recheck: Boolean = false): CatalogAssetIndex? {
        if (ref == null) return null
        if (!recheck) indexes[ref]?.let { return it.takeIf { cached -> cached.kind == kind } }
        return synchronized(indexes) {
            if (!recheck) indexes[ref]?.let { return@synchronized it.takeIf { cached -> cached.kind == kind } }
            val index = files.localIndex(ref, kind)
            if (index != null) indexes[ref] = index else if (recheck) indexes.remove(ref)
            index
        }
    }

    private suspend fun resolve(ref: CatalogObject, kind: String, recheck: Boolean = false): CatalogAssetIndex {
        require(ref.isValid && ref.ext == "json")
        if (!recheck) indexes[ref]?.takeIf { it.kind == kind }?.let { return it }
        return shared(loading, ref) {
            checkCooldown(ref, automatic = !recheck)
            try {
                localIndex(ref, kind, recheck) ?: run {
                    val bytes = fetch(ref, true)
                    val index = CatalogAssetIndex.decode(bytes, ref, kind)
                    writeBytesAtomically(files.file(ref), bytes)
                    indexes[ref] = index
                    failures.remove(ref.sha256)
                    index
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordFailure(ref)
                throw e
            }
        }.also { require(it.kind == kind) }
    }

    private fun checkCooldown(ref: CatalogObject, automatic: Boolean) {
        val stamp = failures[ref.sha256] ?: return
        if (automatic && System.nanoTime() - stamp in 0L until 15_000_000_000L) {
            throw IOException("Catalog download unavailable")
        }
    }

    private fun recordFailure(ref: CatalogObject) {
        if (failures.size >= 256) failures.clear()
        failures[ref.sha256] = System.nanoTime()
    }

    private suspend fun download(ref: CatalogObject, automatic: Boolean): ByteArray {
        checkCooldown(ref, automatic)
        return try {
            val data = fetch(ref, false)
            if (ref.ext != "zip") require(ref.matches(data)) // Packs are verified alongside their entries.
            failures.remove(ref.sha256)
            data
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(ref)
            throw e
        }
    }

    suspend fun image(kind: String, id: String, original: Boolean): ByteArray? = withContext(Dispatchers.IO) {
        if (kind.isEmpty() || id.isEmpty()) return@withContext null
        request(kind, id, original, originalEpoch, replacing = null)
    }

    private suspend fun request(kind: String, id: String, original: Boolean, epoch: Long, replacing: String?): ByteArray? {
        if (replacing != null && (maintenance.isLocked || original && epoch != originalEpoch)) return null
        val snapshot = synchronized(publication) { readers++; state }
        return try {
            loadImage(snapshot, kind, id, original, epoch, replacing)
        } finally {
            val collect = synchronized(publication) { --readers == 0 && needsCleanup }
            if (collect && maintenance.tryLock()) {
                try { cleanup() } finally { maintenance.unlock() }
            } else if (collect) {
                scope.launch { maintenance.withLock { cleanup() } }
            }
        }
    }

    private suspend fun loadImage(
        snapshot: CatalogAssetState, kind: String, id: String, original: Boolean, epoch: Long, replacing: String?
    ): ByteArray? {
        val installed = snapshot.installed[kind]
        val base = if (original) null else installed?.physical(localIndex(installed.base, kind))
        if (replacing == null) {
            // A partial index cannot hide the previous installation or delay a verified hit.
            for (ref in snapshot.candidates(kind)) {
                val item = localIndex(ref, kind)?.items?.get(id) ?: continue
                val displayed = if (original) item.original else item.thumb
                val data = read(displayed, original, base) ?: continue
                val current = latest
                val desired = current?.resources?.get(kind)
                if (!maintenance.isLocked && current != null && desired != null && desired != ref &&
                    (current.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis() &&
                    (indexes[desired] == null || indexes[desired]?.items?.get(id) != null)) {
                    currentCoroutineContext().ensureActive()
                    scope.launch { request(kind, id, original, epoch, replacing = displayed.sha256) }
                }
                return data
            }
            if (kind == "overseas" && !original && base != null) {
                sharedThumbnail(id, snapshot, base)?.let { return it }
            }
        }
        return try {
            currentCoroutineContext().ensureActive()
            val release = latest?.takeIf { (it.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis() }
                ?: manifest(force = false)
            val ref = release.resources[kind] ?: return null
            val item = resolve(ref, kind).items[id] ?: return null
            val obj = if (original) item.original else item.thumb
            val data = withWriter(files.file(obj, original)) {
                read(obj, original, base)?.let { return@withWriter it }
                currentCoroutineContext().ensureActive()
                val bytes = download(obj, automatic = true)
                currentCoroutineContext().ensureActive()
                if (latest?.resources?.get(kind) != ref) return null
                if ((release.expiresAt ?: Long.MAX_VALUE) <= System.currentTimeMillis()) return null
                try {
                    if (!cacheSingle(bytes, obj, original, epoch)) return bytes
                } catch (_: IOException) {
                    return bytes // Display the verified response without rotating the offline pins.
                }
                bytes
            }
            if (latest?.resources?.get(kind) != ref) return null
            if (original && epoch != originalEpoch) return data
            try {
                publishSingle(kind, release, ref, replaced = replacing != null && replacing != obj.sha256)
            } catch (_: IOException) { /* Best effort for singles. */ }
            data
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // A stale song catalog may still ask for the overseas-only source. Resolve
    // the pinned domestic thumbnail locally, without publishing it as overseas.
    private suspend fun sharedThumbnail(
        id: String, snapshot: CatalogAssetState, overseasBase: CatalogAssetIndex
    ): ByteArray? {
        currentCoroutineContext().ensureActive()
        val jacket = snapshot.sharedJacket(latest) ?: return null
        val foreign = snapshot.installed["overseas"] ?: return null
        val extra = localIndex(foreign.index, "overseas")?.supplement ?: return null
        if (extra.jacketSha256 != jacket.index.sha256) return null
        val mapped = extra.shared[id] ?: return null
        val thumb = localIndex(jacket.index, "jacket")?.items?.get(mapped)?.thumb ?: return null
        val base = localIndex(jacket.base, "jacket") ?: return null
        if (!files.present(overseasBase.pack, snapshot.damagedPacks) ||
            !files.present(base.pack, snapshot.damagedPacks)) return null
        val data = read(thumb, false, base) ?: return null
        return data.takeIf { state == snapshot && state.sharedJacket(latest) == jacket }
    }

    private suspend fun read(ref: CatalogObject, original: Boolean, base: CatalogAssetIndex?): ByteArray? {
        if (!original && base != null) {
            base.offsets[ref.sha256]?.let { offset ->
                files.packedImage(ref, base.pack, offset)?.let { return it }
                onRangeFailure()
                // A repair may have atomically replaced the file behind the old handle.
                synchronized(publication) {
                    files.packedImage(ref, base.pack, offset)?.let { return it }
                    markDamaged(base.pack)
                }
            }
        }
        return files.looseImage(ref, original)
    }

    private suspend fun cacheSingle(
        data: ByteArray, ref: CatalogObject, original: Boolean, epoch: Long, repairing: Boolean = false
    ): Boolean {
        if (!original) {
            writeThumbnail(files.file(ref), data)
            return true
        }
        return synchronized(originalLock) {
            if (epoch != originalEpoch || data.size > originalLimit) return@synchronized false
            val file = files.file(ref, true)
            if (repairing && !file.isFile) return@synchronized false
            writeBytesAtomically(file, data)
            val estimated = (originalSize ?: originalLimit) + data.size
            originalSize = if (estimated > originalLimit) files.trimOriginals(originalLimit, file) else estimated
            true
        }
    }

    private fun CatalogRelease.counts() = resources.mapNotNull { (kind, ref) -> ref.count?.let { kind to it } }.toMap()

    suspend fun status(): CatalogAssetStatus = withContext(Dispatchers.IO) {
        val snapshot = state
        // A newer single must not change the size of a previously installed pair.
        val paired = snapshot.installed["overseas"]?.supplement == true
        val current = latest
        val pending = snapshot.pendingSupplement(current)
        val known = if (paired || pending != null) snapshot.counts else current?.counts() ?: snapshot.counts
        val inventory = files.inventory(verifyLoose = true)
        var ready = 0
        var total = 0L
        for (kind in coverKinds) {
            val candidates = snapshot.candidates(kind).mapNotNull { localIndex(it, kind) }
            val installed = snapshot.installed[kind]
            val subset = if (kind == "overseas" && pending != null) localIndex(pending, kind)?.supplement?.subset
                else installed?.takeIf { it.supplement }?.let { indexes[it.index]?.supplement?.subset }
            val count = subset?.items?.size ?: known[kind] ?: candidates.firstOrNull()?.items?.size ?: 0
            total += count
            val target = if (paired) installed?.let { indexes[it.index] } else null
            val index = subset ?: target ?: candidates.firstOrNull() ?: continue
            val base = installed?.physical(localIndex(installed.base, kind))
            val packed = base?.takeIf {
                it.pack.sha256 !in snapshot.damagedPacks && inventory.files[files.file(it.pack)] == it.pack.bytes.toLong()
            }
            // Count each current ID once, including a usable offline fallback for that ID.
            val available = index.items.keys.count { id ->
                candidates.any { candidate ->
                    val thumb = candidate.items[id]?.thumb ?: return@any false
                    packed?.offsets?.containsKey(thumb.sha256) == true ||
                        inventory.files[files.file(thumb)] == thumb.bytes.toLong()
                }
            }
            ready += minOf(available, count)
        }
        val count = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        CatalogAssetStatus(inventory.thumbnailBytes, inventory.originalBytes, minOf(ready, count), count, maintenance.isLocked)
    }

    private fun cleanup() {
        val (snapshot, verified) = synchronized(publication) {
            if (!needsCleanup || readers != 0 || writing.isNotEmpty()) return
            state to verifiedForCleanup.toMap()
        }
        val live = latest?.resources.orEmpty().values.toMutableSet()
        snapshot.supplementTarget?.let(live::add)
        synchronized(loading) { live.addAll(loading.keys) }
        for ((kind, pin) in snapshot.installed.toList() + snapshot.singles.toList()) {
            for (ref in listOfNotNull(pin.index, pin.previous, pin.base)) {
                live.add(ref)
                localIndex(ref, kind)
            }
        }
        val obsolete = files.obsolete(snapshot, indexes, live, verified)
        synchronized(publication) {
            if (readers != 0 || writing.isNotEmpty() || state != snapshot) return
            obsolete.forEach { it.delete() }
            indexes.keys.retainAll(live)
            verifiedForCleanup.clear()
            needsCleanup = false
        }
    }
}
