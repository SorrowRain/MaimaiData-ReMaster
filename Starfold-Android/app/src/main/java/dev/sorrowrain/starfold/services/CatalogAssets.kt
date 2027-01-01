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
    private val pendingCleanup = mutableMapOf<String, CatalogAssetPin>()

    fun revision(): Long = state.version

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
        maintenance.withLock { refresh(job) }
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
        var failure: Exception? = null
        for (kind in kinds) {
            try {
                val ref = value.resources[kind] ?: throw IOException("Missing catalog resource")
                install(kind, ref, value, auto)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e // Do not prevent another region from installing.
            }
        }
        if (job == Job.REPAIR) {
            try {
                repairSingles(value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        cleanup()
        failure?.let { throw it }
        if (job == Job.REPAIR) verifyLegacyPacks()
    }

    // Legacy collectibles are read-only here. Keep their pins and any usable ranges
    // so a damaged member can fall back to a verified single on demand.
    private fun verifyLegacyPacks() {
        for ((kind, pin) in state.installed) {
            if (kind in coverKinds) continue
            val index = localIndex(pin.index, kind, recheck = true) ?: throw IOException("Invalid cached index")
            val base = localIndex(pin.base, kind, recheck = pin.base != pin.index)
                ?: throw IOException("Invalid cached base index")
            if (!files.verifiedPack(base)) {
                markDamaged(base.pack)
                throw IOException("Damaged cached pack")
            }
            if (pin.base != pin.index && files.patchThumbnails(index, base).any { files.looseImage(it, false) == null }) {
                throw IOException("Missing or damaged cached thumbnail")
            }
        }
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
            if (release.resources[kind] == pin.index) localIndex(pin.index, kind) else null
        }
        for ((ref, original) in files.damagedSingles(partial, installed)) {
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

    private suspend fun install(kind: String, ref: CatalogObject, release: CatalogRelease, auto: Boolean) {
        // A sparse install needs both files on disk. The base only supplies offsets,
        // never the current ID mapping, even when the newer index is unreadable.
        val installed = state.installed[kind]
        val oldRef = installed?.base
        val local = localIndex(ref, kind, recheck = true)
        val index = local ?: resolve(ref, kind, recheck = !auto)
        val old = if (oldRef == ref) index else localIndex(oldRef, kind, recheck = true)
        if (auto && local != null && installed?.index == ref && installed.version == release.configVersion &&
            old != null && old.pack.sha256 !in state.damagedPacks &&
            files.file(old.pack).length() == old.pack.bytes.toLong()) return
        var repaired = local == null && installed?.index == ref
        val base = when (val plan = files.plan(index, old)) {
            CatalogAssetFiles.Plan.UsePack -> ref
            is CatalogAssetFiles.Plan.Patch -> {
                var pin = checkNotNull(oldRef)
                repaired = repaired || plan.missing.isNotEmpty()
                for (thumb in plan.missing) {
                    if (fillPatch(thumb, automatic = auto)) continue
                    // Release the single-file reservation before falling back to a full pack.
                    downloadPack(index, automatic = false)
                    pin = ref
                    break
                }
                pin
            }
            is CatalogAssetFiles.Plan.DownloadPack -> {
                if (plan.damaged && old != null) markDamaged(old.pack)
                downloadPack(index, automatic = auto)
                repaired = true
                ref
            }
        }
        publish(kind, release, ref, base, repaired)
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
            index.verify(bytes)
            writeBytesAtomically(files.file(index.pack), bytes)
        } catch (e: Exception) {
            recordFailure(index.pack)
            throw e
        }
    }

    private fun publish(
        kind: String, release: CatalogRelease, ref: CatalogObject, base: CatalogObject?,
        repaired: Boolean = false, replaced: Boolean = false
    ) {
        val changed = synchronized(publication) {
            checkCurrent(release)
            val current = state.current(kind)
            if (base == null && current?.index == ref) {
                if (replaced) CatalogAssetChanges.queueReplacement(scope, kind)
                return
            }
            val prior = if (base == null) state.singles[kind] else null
            // If the last index could not be read, keep its usable fallback instead.
            val previous = prior?.let { if (indexes.containsKey(it.index)) it.index else it.previous }
            val pin = CatalogAssetPin(release.configVersion, ref, base, previous?.takeUnless { it == ref })
            val next = if (base != null) {
                val digest = indexes[base]?.pack?.sha256
                state.copy(installed = state.installed + (kind to pin), singles = state.singles - kind,
                    counts = release.counts(), damagedPacks = if (digest == null) state.damagedPacks else state.damagedPacks - digest)
            } else {
                state.copy(singles = state.singles + (kind to pin), counts = release.counts())
            }
            // A manifest-only version bump still updates the pin on disk.
            val different = current == null || current.index != ref || current.base != base ||
                next.damagedPacks != state.damagedPacks
            if (next != state) {
                files.save(next)
                state = next
            }
            // A rotation retires older singles even for groups that never install a pack.
            // Do not displace an outstanding verification of the installed ZIP.
            if (base != null || (prior != null && kind !in pendingCleanup)) pendingCleanup[kind] = pin
            different
        }
        if (changed || repaired) CatalogAssetChanges.advance(setOf(kind))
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
            val collect = synchronized(publication) { --readers == 0 && pendingCleanup.isNotEmpty() }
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
        val base = if (original) null else localIndex(installed?.base, kind)
        fun read(ref: CatalogObject): ByteArray? {
            if (!original && base != null) {
                base.offsets[ref.sha256]?.let { offset ->
                    files.packedImage(ref, base.pack, offset)?.let { return it }
                    markDamaged(base.pack)
                }
            }
            return files.looseImage(ref, original)
        }
        if (replacing == null) {
            // A partial index cannot hide the previous installation or delay a verified hit.
            for (ref in snapshot.candidates(kind)) {
                val item = localIndex(ref, kind)?.items?.get(id) ?: continue
                val displayed = if (original) item.original else item.thumb
                val data = read(displayed) ?: continue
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
        }
        return try {
            currentCoroutineContext().ensureActive()
            val release = latest?.takeIf { (it.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis() }
                ?: manifest(force = false)
            val ref = release.resources[kind] ?: return null
            val item = resolve(ref, kind).items[id] ?: return null
            val obj = if (original) item.original else item.thumb
            val data = withWriter(files.file(obj, original)) {
                read(obj)?.let { return@withWriter it }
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
                publish(kind, release, ref, base = null, replaced = replacing != null && replacing != obj.sha256)
            } catch (_: IOException) { /* Best effort for singles. */ }
            data
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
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
        val known = latest?.counts() ?: snapshot.counts
        val inventory = files.inventory(verifyLoose = true)
        var ready = 0
        var total = 0L
        for (kind in coverKinds) {
            val candidates = snapshot.candidates(kind).mapNotNull { localIndex(it, kind) }
            val count = known[kind] ?: candidates.firstOrNull()?.items?.size ?: 0
            total += count
            val index = candidates.firstOrNull() ?: continue
            val base = localIndex(snapshot.installed[kind]?.base, kind)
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
            if (pendingCleanup.isEmpty() || readers != 0) return
            state to pendingCleanup.toMap()
        }
        val live = latest?.resources.orEmpty().values.toMutableSet()
        for ((kind, pin) in snapshot.installed.toList() + snapshot.singles.toList()) {
            for (ref in listOfNotNull(pin.index, pin.previous, pin.base)) {
                live.add(ref)
                localIndex(ref, kind)
            }
        }
        val obsolete = files.obsolete(snapshot, indexes, live, verified)
        synchronized(publication) {
            if (readers != 0 || state != snapshot) return
            obsolete.forEach { it.delete() }
            indexes.keys.retainAll(live)
            pendingCleanup.clear()
        }
    }
}
