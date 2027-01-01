package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.CatalogImageSource
import dev.sorrowrain.starfold.services.CatalogAssetFiles
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CatalogAssetIndex
import dev.sorrowrain.starfold.services.CatalogAssetRetry
import dev.sorrowrain.starfold.services.CatalogAssetPin
import dev.sorrowrain.starfold.services.CatalogAssetState
import dev.sorrowrain.starfold.services.CatalogAssetStore
import dev.sorrowrain.starfold.services.CatalogObject
import dev.sorrowrain.starfold.services.CatalogRelease
import dev.sorrowrain.starfold.services.writeBytesAtomically
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CatalogAssetsTests {
    private class Fixture(
        val kind: String = "jacket",
        labels: List<String> = listOf("a", "b", "c", "d", "a"),
        hd: String = "",
        firstOffset: Int? = null,
        jacket: CatalogObject? = null,
        subset: Fixture? = null,
        shared: Map<String, String> = mapOf("JP-0.png" to "8")
    ) {
        val objects = mutableMapOf<String, ByteArray>()
        val rows = mutableMapOf<String, CatalogAssetIndex.Item>()
        val index: CatalogObject
        val pack: CatalogObject

        private fun put(bytes: ByteArray, ext: String, count: Int? = null): CatalogObject {
            val digest = bytes.toByteString().sha256().hex()
            objects[digest] = bytes
            return CatalogObject(digest, bytes.size, ext, count)
        }

        init {
            val output = ByteArrayOutputStream()
            val offsets = mutableMapOf<String, Int>()
            ZipOutputStream(output).use { zip ->
                labels.forEachIndexed { i, label ->
                    val thumb = "thumb-$label".encodeToByteArray()
                    val offset = offsets.getOrPut(label) {
                        // Deliberately unsafe archive paths must never be extracted.
                        val entry = ZipEntry("../ignored-$i.webp").apply {
                            method = ZipEntry.STORED
                            size = thumb.size.toLong()
                            compressedSize = size
                            crc = CRC32().also { it.update(thumb) }.value
                            time = 315_619_200_000L
                        }
                        zip.putNextEntry(entry)
                        val start = output.size()
                        zip.write(thumb)
                        zip.closeEntry()
                        start
                    }
                    val id = if (kind == "overseas") "JP-$i.png" else (i + 8).toString()
                    rows[id] = CatalogAssetIndex.Item(
                        put("orig-$label$hd".encodeToByteArray(), "png"), put(thumb, "webp"),
                        if (i == 0 && firstOffset != null) firstOffset else offset
                    )
                }
            }
            pack = put(output.toByteArray(), "zip")
            val doc = buildJsonObject {
                put("schemaVersion", 1)
                put("kind", kind)
                put("futureField", true)
                put("pack", Json.encodeToJsonElement(pack))
                if (jacket != null && subset != null) {
                    objects[subset.pack.sha256] = subset.objects.getValue(subset.pack.sha256)
                    put("supplement", buildJsonObject {
                        put("schemaVersion", 1)
                        put("jacketSha256", jacket.sha256)
                        put("pack", Json.encodeToJsonElement(subset.pack))
                        put("shared", Json.encodeToJsonElement(shared))
                        put("offsets", buildJsonObject {
                            for (i in 0 until subset.rows.size) {
                                put("JP-${i + 1}.png", subset.rows.getValue("JP-$i.png").offset)
                            }
                        })
                    })
                }
                put("items", buildJsonObject {
                    for ((id, row) in rows) {
                        put(id, buildJsonObject {
                            put("original", Json.encodeToJsonElement(row.original))
                            put("thumb", Json.encodeToJsonElement(row.thumb))
                            put("offset", row.offset)
                        })
                    }
                })
            }
            index = put(doc.toString().encodeToByteArray(), "json", rows.size)
        }
    }

    private class Source {
        private var groups = emptyList<Fixture>()
        private var version = 0L
        private var unavailable = emptySet<CatalogObject>()
        var offline = false
        val history = CopyOnWriteArrayList<CatalogObject>()
        val checks = CopyOnWriteArrayList<Boolean>()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var hold: CatalogObject? = null
        var holdWrite = false
        var failWrite = false
        var holdRangeFailure = false
        var holdFirst = emptySet<CatalogObject>()

        fun set(version: Long, vararg fixtures: Fixture, unavailable: Set<CatalogObject> = emptySet()) {
            groups = fixtures.toList()
            this.version = version
            this.unavailable = unavailable
            history.clear()
        }

        // Keep the overseas pack stable for tests that exercise one changing jacket.
        fun setCovers(version: Long, jacket: Fixture, unavailable: Set<CatalogObject> = emptySet()) {
            set(version, jacket, Fixture("overseas", listOf("foreign")), unavailable = unavailable)
        }

        fun store(files: CatalogAssetFiles, limit: Long = 1_048_576) = CatalogAssetStore(
            files, limit,
            writeThumbnail = { file, bytes ->
                if (holdWrite && started.complete(Unit)) resume.await()
                if (failWrite) throw IOException("Disk full")
                writeBytesAtomically(file, bytes)
            },
            onRangeFailure = { if (holdRangeFailure && started.complete(Unit)) resume.await() },
            release = { force ->
                checks.add(force)
                if (offline) throw IOException("Offline")
                CatalogRelease(version, emptyMap(), groups.associate { it.kind to it.index })
            },
            fetch = { ref, cache, _ ->
                history.add(ref)
                assertEquals(ref.ext == "json", cache)
                val response = groups.firstNotNullOfOrNull { it.objects[ref.sha256] }
                if ((ref == hold || ref in holdFirst) && started.complete(Unit)) {
                    resume.await()
                }
                if (offline || ref in unavailable || response == null) throw IOException("Unavailable")
                response.copyOf()
            }
        )
    }

    private val root = Files.createTempDirectory("catalog-assets-").toFile()
    private val files = CatalogAssetFiles(File(root, "thumbs"), File(root, "originals"))
    private val source = Source()

    @After
    fun cleanup() {
        source.resume.complete(Unit)
        root.deleteRecursively()
    }

    private suspend fun expectDownloadFailure(operation: suspend () -> Unit) {
        try {
            operation()
            fail("Expected incomplete download")
        } catch (_: IOException) {}
    }

    @Test
    fun oneExportRetriesOnlyPreviousFailuresAndSharesAFailedManifest() = runBlocking {
        val jacket = Fixture()
        val thumb = jacket.rows.getValue("8").thumb
        source.set(1, jacket, unavailable = setOf(thumb))
        val store = source.store(files)
        assertNull(store.image("jacket", "8", original = false))
        source.set(1, jacket, unavailable = setOf(thumb))
        val render = CatalogAssetRetry()
        // Two song IDs share a cover. One retry per digest, per tap.
        for (id in listOf("8", "12")) {
            assertNull(store.image("jacket", id, original = false, retry = render))
        }
        assertEquals(listOf(thumb), source.history)
        source.set(1, jacket)
        assertNull(store.image("jacket", "12", original = false))
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "12", false, retry = CatalogAssetRetry()))

        val offline = Source().apply { offline = true }
        val cold = offline.store(files)
        val batch = CatalogAssetRetry()
        for (id in listOf("1", "2", "3")) cold.image("icon", id, original = false, retry = batch)
        assertEquals(listOf(true), offline.checks)
        cold.image("icon", "1", original = false, retry = CatalogAssetRetry())
        assertEquals(listOf(true, true), offline.checks)
    }

    @Test
    fun oneExportNeverAdoptsALaterReleaseEvenAfterItsImagesAreCached() = runBlocking {
        val first = Fixture("jacket", listOf("a", "b"))
        val next = Fixture("jacket", listOf("c", "d"))
        val store = source.store(files)
        val export = CatalogAssetRetry()
        source.set(1, first)
        val initial = store.image("jacket", "8", false, retry = export)
        assertArrayEquals("thumb-a".encodeToByteArray(), initial)
        source.set(2, next)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to next.index)))
        assertNull(store.image("jacket", "9", false, retry = export))
        assertTrue(source.history.isEmpty())

        assertArrayEquals("thumb-d".encodeToByteArray(),
            store.image("jacket", "9", false, retry = CatalogAssetRetry()))
        val before = source.history.toList()
        for (localOnly in listOf(true, false)) {
            assertNull(store.image("jacket", "9", false, retry = export, localOnly = localOnly))
            assertArrayEquals(initial, store.image("jacket", "8", false, retry = export, localOnly = localOnly))
        }
        assertEquals(before, source.history)
        assertEquals(listOf(true), source.checks)
        assertEquals(next.index, files.loadState().singles["jacket"]?.index)
    }

    @Test
    fun coldExportKeepsLocalIndexWhenTheManifestReordersOldZIPMembers() = runBlocking {
        val first = Fixture("jacket", listOf("a", "b"))
        val extra = Fixture("overseas", listOf("extra"))
        val shared = Fixture("overseas", listOf("shared", "extra"), jacket = first.index, subset = extra)
        source.set(1, first, shared)
        source.store(files).updateCovers()
        val next = Fixture("jacket", listOf("b", "a", "c"))
        val distinct = Fixture("overseas", listOf("foreign"))
        val cold = Source()
        val store = cold.store(files)
        cold.set(2, next, distinct)
        val export = CatalogAssetRetry()
        val initial = store.image("jacket", "8", false, retry = export)
        assertArrayEquals("thumb-a".encodeToByteArray(), initial)
        assertNull(store.image("jacket", "10", false, retry = export))
        assertTrue(cold.checks.isEmpty())
        assertNull(store.image("jacket", "8", true, retry = export))
        assertEquals(listOf(true), cold.checks)
        assertTrue(cold.history.isEmpty())
        // Loading both newer indexes elsewhere cannot retarget an existing export.
        store.image("overseas", "JP-0.png", true)
        store.image("jacket", "10", false)
        assertArrayEquals(initial, store.image("jacket", "8", false, retry = export))
        assertFalse(store.needsOverseasCover("JP-0.png", "8", export))
    }

    @Test
    fun coldExportAcceptsANewerManifestForTheSameIndex() = runBlocking {
        val jacket = Fixture()
        source.setCovers(1, jacket)
        source.store(files).updateCovers()
        source.setCovers(2, jacket)
        val store = source.store(files)
        val export = CatalogAssetRetry()
        store.image("jacket", "8", false, retry = export)
        assertArrayEquals("orig-a".encodeToByteArray(), store.image("jacket", "8", true, retry = export))
        assertEquals(listOf(jacket.rows.getValue("8").original), source.history)
    }

    @Test
    fun aCancelledManifestIsSharedWithinOneExportOnly() = runBlocking {
        for (cause in listOf(CancellationException("Canceled"), IOException("Canceled"))) {
            val checks = AtomicInteger()
            val store = CatalogAssetStore(files, release = {
                checks.incrementAndGet()
                throw cause
            }, fetch = { _, _, _ -> error("A cancelled manifest cannot authorize an image") })
            val batch = CatalogAssetRetry()
            for (id in listOf("8", "9", "10")) {
                val error = runCatching { store.image("jacket", id, original = false, retry = batch) }.exceptionOrNull()
                assertTrue(error is CancellationException)
            }
            assertEquals(1, checks.get())
            val next = runCatching { store.image("jacket", "8", original = false, retry = CatalogAssetRetry()) }
            assertTrue(next.exceptionOrNull() is CancellationException)
            assertEquals(2, checks.get())
        }
    }

    @Test
    fun cancelledWaiterDoesNotPoisonAnotherReaderOfTheSameManifest() = runBlocking {
        val jacket = Fixture()
        val checks = AtomicInteger()
        val store = CatalogAssetStore(files, release = {
            if (checks.incrementAndGet() == 1) {
                source.started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index))
        }, fetch = { ref, _, _ -> jacket.objects.getValue(ref.sha256) })
        val batch = CatalogAssetRetry()
        val reader = async { store.image("jacket", "8", original = false, retry = batch) }
        withTimeout(5_000) { source.started.await() }
        reader.cancelAndJoin()
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false, retry = batch))
        assertEquals(2, checks.get())
    }

    @Test
    fun cancelledExportDoesNotStartAnIndexWhenTheManifestReturns() = runBlocking {
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("foreign"))
        val checks = AtomicInteger()
        val requests = CopyOnWriteArrayList<CatalogObject>()
        val store = CatalogAssetStore(files, release = {
            checks.incrementAndGet()
            source.started.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { source.resume.await() }
            CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to overseas.index))
        }, fetch = { ref, _, _ ->
            requests.add(ref)
            jacket.objects.getValue(ref.sha256)
        })
        val export = CatalogAssetRetry()
        val cancelled = async { store.needsOverseasCover("JP-0.png", "8", export) }
        try {
            withTimeout(5_000) { source.started.await() }
            cancelled.cancel()
        } finally {
            source.resume.complete(Unit)
        }
        cancelled.join()
        assertTrue(requests.isEmpty())
        assertNull(files.loadState().singleBinding)
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false, retry = export))
        assertEquals(1, checks.get())
    }

    @Test
    fun exportFreezesTheLocalMappingAndOriginalOnFirstCacheHit() = runBlocking {
        val jacket = Fixture()
        val subset = Fixture("overseas", listOf("extra"))
        val overseas = Fixture("overseas", listOf("shared", "extra"), jacket = jacket.index, subset = subset)
        source.set(1, jacket, overseas)
        val store = source.store(files)
        store.updateCovers()
        val export = CatalogAssetRetry()
        assertFalse(store.needsOverseasCover("JP-0.png", "8", export))
        val next = Fixture("jacket", listOf("new"))
        val distinct = Fixture("overseas", listOf("foreign"))
        source.set(2, next, distinct)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to next.index, "overseas" to distinct.index)))
        val warm = CatalogAssetRetry()
        assertFalse(store.needsOverseasCover("JP-0.png", "8", warm))
        assertArrayEquals("orig-foreign".encodeToByteArray(), store.image("overseas", "JP-0.png", true))
        assertArrayEquals("orig-new".encodeToByteArray(), store.image("jacket", "8", true))
        val before = source.history.toList()
        assertTrue(store.needsOverseasCover("JP-0.png", "8", CatalogAssetRetry()))
        assertFalse(store.needsOverseasCover("JP-0.png", "8", export))
        assertFalse(store.needsOverseasCover("JP-0.png", "8", warm))
        assertNull(store.image("jacket", "8", true, mappedFrom = "JP-0.png", retry = export))
        val mapped = store.image("jacket", "8", false, mappedFrom = "JP-0.png", retry = export, localOnly = true)
        assertArrayEquals("thumb-a".encodeToByteArray(), mapped)
        assertArrayEquals(mapped, store.image("overseas", "JP-0.png", false, retry = export))
        assertEquals(before, source.history)
        assertEquals(distinct.index, files.loadState().singleBinding?.overseas)
    }

    @Test
    fun concurrentExportSharesOneManifestAndLateWriterCannotRotateNewPin() = runBlocking {
        val first = Fixture("jacket", listOf("a", "b"))
        val next = Fixture("jacket", listOf("c", "d"))
        val store = source.store(files)
        val export = CatalogAssetRetry()
        source.set(1, first)
        val old = first.rows.getValue("8").thumb
        source.hold = old
        val slow = async { store.image("jacket", "8", false, retry = export) }
        val fast = async { store.image("jacket", "9", false, retry = export) }
        try {
            withTimeout(5_000) { source.started.await() }
            assertArrayEquals("thumb-b".encodeToByteArray(), fast.await())
            assertEquals(listOf(true), source.checks)
            source.set(2, next)
            store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to next.index)))
            assertArrayEquals("thumb-c".encodeToByteArray(),
                store.image("jacket", "8", false, retry = CatalogAssetRetry()))
        } finally {
            source.resume.complete(Unit)
        }
        assertNull(slow.await())
        assertNull(store.image("jacket", "8", false, retry = export))
        assertFalse(files.file(old).exists())
        assertEquals(next.index, files.loadState().singles["jacket"]?.index)
    }

    @Test
    fun zoomRefreshesAMissingRowOnlyOncePerTap() = runBlocking {
        val old = Fixture(labels = listOf("old"))
        val new = Fixture(labels = listOf("old", "new"))
        source.set(1, old)
        val store = source.store(files)
        for (manual in listOf(true, false, true)) {
            assertNull(store.originalCover("9", null, userInitiated = manual))
        }
        assertEquals(listOf(true, true), source.checks)
        assertEquals(listOf(old.index), source.history)

        source.set(2, new)
        assertArrayEquals("orig-new".encodeToByteArray(), store.originalCover("9", null, userInitiated = true))
        assertArrayEquals("orig-old".encodeToByteArray(), store.originalCover("8", null, userInitiated = true))
        assertEquals(listOf(true, true, true), source.checks)
        assertEquals(listOf(new.index, new.rows.getValue("9").original, new.rows.getValue("8").original), source.history)
    }

    @Test
    fun zoomRechecksBothIndexesAfterMissingGroupWithoutUsingOldForeignPin() = runBlocking {
        val old = Fixture("overseas", listOf("old"))
        val jacket = Fixture(labels = listOf("new"))
        val extra = Fixture("overseas", listOf("extra"))
        val foreign = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = extra)
        val store = source.store(files)
        source.set(1, jacket, old)
        assertArrayEquals("orig-old".encodeToByteArray(), store.image("overseas", "JP-0.png", original = true))
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to jacket.index)))
        source.set(3, jacket, foreign)
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = false))
        assertArrayEquals("orig-new".encodeToByteArray(), store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(false, true), source.checks)
        assertEquals(listOf(foreign.index, jacket.index, jacket.rows.getValue("8").original), source.history)
    }

    @Test
    fun zoomColdReadRejectsAnOlderJacketThanTheLastVerifiedBinding() = runBlocking {
        val old = Fixture(labels = listOf("old"))
        source.set(1, old)
        assertArrayEquals("orig-old".encodeToByteArray(), source.store(files).image("jacket", "8", original = true))
        val jacket = Fixture(labels = listOf("new"))
        val overseas = Fixture("overseas", listOf("foreign"))
        source.set(2, jacket, overseas)
        source.store(files).needsOverseasCover("JP-0.png", "8")
        assertEquals(jacket.index, files.loadState().singleBinding?.jacket)
        source.offline = true
        assertNull(source.store(files).originalCover("8", null, userInitiated = true))
    }

    @Test
    fun localOnlyReadsDoNotStartManifestRouteOrReplacementRequests() = runBlocking {
        val jacket = Fixture()
        val extra = Fixture("overseas", listOf("extra"))
        val foreign = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = extra)
        source.set(1, jacket, foreign)
        val store = source.store(files)
        assertNull(store.image("jacket", "8", original = false, localOnly = true))
        assertTrue(store.needsOverseasCover("JP-0.png", "8", localOnly = true))
        assertTrue(source.checks.isEmpty())

        store.prepareCoversChecked()
        assertFalse(store.needsOverseasCover("JP-0.png", "8", localOnly = true))
        assertArrayEquals("thumb-a".encodeToByteArray(),
            store.image("jacket", "8", original = false, mappedFrom = "JP-0.png", localOnly = true))
        assertNull(store.image("jacket", "9", original = false, mappedFrom = "JP-0.png", localOnly = true))

        val next = Fixture(labels = listOf("new"))
        val distinct = Fixture("overseas", listOf("distinct"))
        source.set(2, next, distinct)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to next.index, "overseas" to distinct.index)))
        store.needsOverseasCover("JP-0.png", "8", localOnly = true)
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", original = false, localOnly = true))
        assertNull(store.image("jacket", "8", original = true, localOnly = true))
        delay(100)
        assertTrue(source.history.isEmpty())
    }

    @Test
    fun zoomRetriesFailedOriginalImmediatelyWhileAutomaticReadsStayThrottled() = runBlocking {
        val jacket = Fixture()
        val original = jacket.rows.getValue("8").original
        source.setCovers(11, jacket, unavailable = setOf(original))
        val store = source.store(files)
        store.prepareCoversChecked()
        assertNull(store.image("jacket", "8", original = true))
        source.setCovers(11, jacket)
        assertNull(store.image("jacket", "8", original = true))
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", original = false))
        assertTrue(source.history.isEmpty())

        val image = store.originalCover("8", null, userInitiated = true)
        assertArrayEquals("orig-a".encodeToByteArray(), image)
        source.offline = true
        val saved = source.store(files).originalCover("8", null, userInitiated = true)
        assertArrayEquals(image, saved)
        assertEquals(listOf(original), source.history)
        assertEquals(listOf(false, true), source.checks)
    }

    @Test
    fun zoomRetriesMissingIndexAndAwaitsOriginalInFlight() = runBlocking {
        val jacket = Fixture()
        val original = jacket.rows.getValue("8").original
        source.setCovers(11, jacket, unavailable = setOf(jacket.index))
        val store = source.store(files)
        assertNull(store.image("jacket", "8", original = true))
        source.setCovers(11, jacket)
        source.hold = original
        val zoom = async { store.originalCover("8", null, userInitiated = true) }
        withTimeout(5_000) { source.started.await() }
        val second = async { store.originalCover("8", null, userInitiated = true) }
        source.resume.complete(Unit)
        val image = zoom.await()
        assertArrayEquals("orig-a".encodeToByteArray(), image)
        assertArrayEquals(image, second.await())
        assertEquals(listOf(jacket.index, original), source.history)
        assertEquals(listOf(false, true), source.checks)
    }

    @Test
    fun zoomRefreshAfterTransferFailureUsesTheNewMappingBeforeRetrying() = runBlocking {
        val jacket = Fixture(labels = listOf("new"))
        val old = Fixture("overseas", listOf("old"))
        val extra = Fixture("overseas", listOf("extra"))
        val foreign = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = extra)
        val failed = old.rows.getValue("JP-0.png").original
        source.set(1, jacket, old, unavailable = setOf(failed))
        val store = source.store(files)
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(old.index, failed), source.history)

        source.set(2, jacket, foreign)
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = false))
        assertArrayEquals("orig-new".encodeToByteArray(), store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(true, true), source.checks)
        assertEquals(listOf(foreign.index, jacket.index, jacket.rows.getValue("8").original), source.history)
    }

    @Test
    fun zoomNotifiesOnceWhenTheMappingChangesButTheOriginalFails() = runBlocking {
        val jacket = Fixture("jacket", listOf("domestic"))
        val old = Fixture("overseas", listOf("distinct"))
        val extra = Fixture("overseas", listOf("extra"))
        val shared = Fixture("overseas", listOf("shared", "extra"), jacket = jacket.index, subset = extra)
        val original = jacket.rows.getValue("8").original
        val store = source.store(files)
        source.set(1, jacket, old)
        store.updateCovers()
        val changes = CatalogAssetChanges
        val before = changes.coverRevision.value
        source.set(2, jacket, shared, unavailable = setOf(original))
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to shared.index)))
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(shared.index, files.loadState().singleBinding?.overseas)
        withTimeout(5_000) { changes.coverRevision.first { it > before } }
        assertEquals(before + 1, changes.coverRevision.value)
        assertFalse(store.needsOverseasCover("JP-0.png", "8", localOnly = true))

        // A new release with the same verified index pair needs no invalidation.
        val same = shared
        source.set(3, jacket, same, unavailable = setOf(original))
        store.observe(CatalogRelease(3, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to same.index)))
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(same.index, files.loadState().singleBinding?.overseas)
        delay(350)
        assertEquals(before + 1, changes.coverRevision.value)

        // A successful single publishes its own event and consumes the route change.
        val distinct = Fixture("overseas", listOf("new"))
        source.set(4, jacket, distinct)
        store.observe(CatalogRelease(4, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to distinct.index)))
        assertArrayEquals("orig-new".encodeToByteArray(), store.originalCover("8", "JP-0.png", userInitiated = true))
        delay(350)
        assertEquals(before + 2, changes.coverRevision.value)
    }

    @Test
    fun closingZoomWhileANewOverseasOriginalIsHeldStillNotifiesTheRoute() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val first = Fixture("overseas", listOf("shared", "extra"), jacket = jacket.index, subset = small)
        val distinct = Fixture("overseas", listOf("distinct"))
        val original = distinct.rows.getValue("JP-0.png").original
        source.set(1, jacket, first)
        val store = source.store(files)
        store.updateCovers()
        val changes = CatalogAssetChanges
        val before = changes.coverRevision.value
        source.set(2, jacket, distinct)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to distinct.index)))
        source.hold = original
        val zoom = async { store.originalCover("8", "JP-0.png", userInitiated = true) }
        try {
            withTimeout(5_000) { source.started.await() }
            assertEquals(distinct.index, files.loadState().singleBinding?.overseas)
            zoom.cancelAndJoin()
        } finally {
            source.resume.complete(Unit)
        }
        withTimeout(5_000) { changes.coverRevision.first { it > before } }
        assertEquals(before + 1, changes.coverRevision.value)
        assertNull(files.looseImage(original, true))
    }

    @Test
    fun zoomIgnoresPreviousOriginalAfterSameSongChangesArtwork() = runBlocking {
        val old = Fixture("jacket", listOf("old", "same"))
        val new = Fixture("jacket", listOf("new", "same"))
        source.set(1, old)
        val initial = source.store(files)
        for (id in listOf("8", "9")) initial.image("jacket", id, true)
        val original = new.rows.getValue("8").original
        source.set(2, new, unavailable = setOf(original))
        assertArrayEquals("thumb-new".encodeToByteArray(), source.store(files).image("jacket", "8", false))
        val cold = source.store(files)
        assertNull(cold.originalCover("8", null, userInitiated = true))
        assertArrayEquals("orig-same".encodeToByteArray(), cold.originalCover("9", null, userInitiated = true))
        source.set(2, new)
        assertArrayEquals("orig-new".encodeToByteArray(), cold.originalCover("8", null, userInitiated = true))
        assertEquals(listOf(original), source.history)
    }

    @Test
    fun zoomRevalidatesExpiredSharedCoverBeforeDownloadButWorksOfflineOnceSaved() = runBlocking {
        val jacket = Fixture()
        val extra = Fixture("overseas", listOf("extra"))
        val foreign = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = extra)
        source.set(1, jacket, foreign)
        source.store(files).updateCovers()
        val saved = files.loadState()
        val pin = saved.installed.getValue("overseas").copy(bindingExpiresAt = 1L)
        files.save(saved.copy(installed = saved.installed + ("overseas" to pin)))

        val fresh = Source()
        fresh.set(2, jacket, foreign)
        val result = fresh.store(files).originalCover("8", "JP-0.png", userInitiated = true)
        assertArrayEquals("orig-a".encodeToByteArray(), result)
        assertEquals(listOf(true), fresh.checks)
        assertEquals(listOf(jacket.rows.getValue("8").original), fresh.history)
        val offline = Source().apply { offline = true }
        assertArrayEquals(result, offline.store(files).originalCover("8", "JP-0.png", userInitiated = true))
        assertTrue(offline.checks.isEmpty())
    }

    @Test
    fun zoomRoutingFailureStopsTheAttemptAndRetapResolvesCorrectSource() = runBlocking {
        val offline = Source().apply { offline = true }
        assertNull(offline.store(files).originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(true), offline.checks)

        val jacket = Fixture()
        val foreign = Fixture("overseas", listOf("jp"))
        source.set(3, jacket, foreign, unavailable = setOf(foreign.index))
        val store = source.store(files)
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(foreign.index), source.history)
        source.set(3, jacket, foreign)
        assertNull(store.originalCover("8", "JP-0.png", userInitiated = false))
        assertArrayEquals("orig-jp".encodeToByteArray(), store.originalCover("8", "JP-0.png", userInitiated = true))
        assertEquals(listOf(foreign.index, foreign.rows.getValue("JP-0.png").original), source.history)
    }

    @Test
    fun zoomSharesInFlightDetailFailureAndNextTapCanRetry() = runBlocking {
        val jacket = Fixture()
        val original = jacket.rows.getValue("8").original
        source.setCovers(1, jacket, unavailable = setOf(original))
        val store = source.store(files)
        source.hold = original
        val owner = async { store.image("jacket", "8", original = true) }
        withTimeout(5_000) { source.started.await() }
        val joiner = async { store.originalCover("8", null, userInitiated = true) }
        delay(100)
        source.resume.complete(Unit)
        assertNull(owner.await())
        assertNull(joiner.await())
        assertEquals(listOf(jacket.index, original), source.history)
        source.setCovers(1, jacket)
        assertArrayEquals("orig-a".encodeToByteArray(), store.originalCover("8", null, userInitiated = true))
    }

    @Test
    fun regionsSharedOffsetLazyGroupsAndOfflineReopen() = runBlocking {
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("e"))
        val icon = Fixture("icon", listOf("i"))
        source.set(11, icon, overseas, jacket)
        val store = source.store(files)
        source.hold = overseas.index
        val prepare = async { store.prepareCoversChecked() }
        val first = listOf(jacket.index, jacket.pack, overseas.index)
        try {
            withTimeout(5_000) {
                source.started.await()
                val manual = async { store.updateCovers() }
                val status = store.status()
                assertTrue(status.busy)
                assertEquals(5, status.ready)
                assertEquals(6, status.total)
                assertEquals(0L, status.originalBytes)
                assertTrue(status.thumbnailBytes >= jacket.pack.bytes)
                val partial = source.store(files)
                val coldStatus = partial.status()
                assertEquals(6, coldStatus.total)
                assertEquals(5, coldStatus.ready)
                assertFalse(partial.hasCoverPacks())
                assertEquals(first, source.history)
                assertEquals(listOf(false), source.checks)
                source.resume.complete(Unit)
                prepare.await()
                manual.await()
            }
        } finally {
            source.resume.complete(Unit)
        }
        assertFalse(File(root, "ignored-0.webp").exists())

        store.prepareCoversChecked()
        store.repair()
        source.offline = true
        val cold = source.store(files)
        assertTrue(cold.hasCoverPacks())
        val finished = cold.status()
        assertEquals(6, finished.ready)
        assertEquals(6, finished.total)
        assertFalse(finished.busy)
        assertEquals(first + overseas.pack, source.history)
        assertEquals(listOf(false, true, false, true), source.checks)
        assertEquals(11L, cold.revision())
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("jacket", "12", false))
        assertArrayEquals("thumb-e".encodeToByteArray(), cold.image("overseas", "JP-0.png", false))
        assertNull(cold.image("overseas", "JP-0", false))
        assertNull(cold.image("jacket", "8", true))
    }

    @Test
    fun foreignVariantWinsEvenWhenSongHasDomesticIdentity() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("variant"))
        val overseas = Fixture("overseas", listOf("same", "variant"), jacket = jacket.index, subset = small)
        source.set(1, jacket, overseas)
        source.store(files).updateCovers()
        source.offline = true
        val store = source.store(files)
        val history = source.history.toList()
        val song = SongData(
            basicInfo = SongData.BasicInfo("", 100, "", "", false, "", ""),
            charts = emptyList(), ds = emptyList(), id = "10008", level = emptyList(), title = "Same title",
            type = "DX", remoteCoverName = "JP-1.png"
        )
        val selected = CatalogImageSource.artwork(song, { file, id, retry -> store.needsOverseasCover(file, id, retry) })
        val sources = CatalogImageSource.covers(selected)
        assertEquals(listOf(CatalogImageSource("overseas", "JP-1.png")), sources)
        assertTrue(selected.coverCandidateUrls.single().endsWith("/JP-1.png"))
        assertEquals(8, song.domesticJacketId)
        val thumb = CatalogImageSource.resolve(sources, quality = CatalogImageSource.Quality.THUMBNAIL,
            fetch = { item, full -> store.image(item.kind, item.id, full) }, legacy = { null })
        assertArrayEquals("thumb-variant".encodeToByteArray(), thumb)
        assertFalse(store.needsOverseasCover("JP-0.png", "8"))
        assertTrue(store.needsOverseasCover("JP-0.png", "9"))
        assertEquals(history, source.history)
    }

    @Test
    fun deferredArtworkSharesOneIndexAndOnlyDownloadsRequestedImages() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("different"))
        val foreign = Fixture("overseas", listOf("shared", "different"), jacket = jacket.index, subset = small)
        source.set(2, jacket, foreign)
        val store = source.store(files)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to foreign.index)))
        val song = SongData(
            basicInfo = SongData.BasicInfo("", 100, "", "", false, "", ""),
            charts = emptyList(), ds = emptyList(), id = "10008", level = emptyList(), title = "Same title",
            type = "DX", remoteCoverName = "JP-1.png"
        )
        val rows = List(24) { async { store.needsOverseasCover("JP-1.png", "8") } }
        assertTrue(rows.all { it.await() })
        assertTrue(source.checks.isEmpty())
        assertEquals(listOf(foreign.index), source.history)
        assertEquals(2L, files.loadState().singleBinding?.version)
        assertTrue(files.loadState().singles.isEmpty())
        val selected = CatalogImageSource.artwork(song, { file, id, retry -> store.needsOverseasCover(file, id, retry) })
        assertNull(selected.domesticJacketId)
        assertArrayEquals("thumb-different".encodeToByteArray(), store.image("overseas", "JP-1.png", false))
        val shared = CatalogImageSource.artwork(song.copy(remoteCoverName = "JP-0.png"),
            { file, id, retry -> store.needsOverseasCover(file, id, retry) })
        assertEquals(8, shared.domesticJacketId)
        assertArrayEquals("orig-a".encodeToByteArray(), store.image("jacket", "8", true, mappedFrom = shared.coverFileName))
        assertTrue(store.needsOverseasCover("unknown.png", "8"))
        assertEquals(listOf(foreign.index, foreign.rows.getValue("JP-1.png").thumb,
            jacket.index, jacket.rows.getValue("8").original), source.history)
        assertTrue(files.loadState().installed.isEmpty())
        val newer = Fixture("overseas", listOf("shared", "different"))
        source.set(3, jacket, newer, unavailable = setOf(newer.rows.getValue("JP-0.png").thumb))
        store.observe(CatalogRelease(3, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to newer.index)))
        assertNull(store.image("overseas", "JP-0.png", false))
        assertEquals(3L, files.loadState().singleBinding?.version)
        assertEquals(foreign.index, files.loadState().singles["overseas"]?.index)
        assertTrue(store.needsOverseasCover("JP-0.png", "8"))
        assertNull(store.image("jacket", "8", true, mappedFrom = "JP-0.png"))
        source.offline = true
        val cold = source.store(files)
        assertTrue(cold.needsOverseasCover("JP-0.png", "8"))
        assertNull(cold.image("jacket", "8", true, mappedFrom = "JP-0.png"))
    }

    @Test
    fun legacyForeignSingleDoesNotWaitForManifest() = runBlocking {
        val foreign = Fixture("overseas", listOf("different"))
        source.set(1, foreign)
        val cached = source.store(files).image("overseas", "JP-0.png", false)
        assertArrayEquals("thumb-different".encodeToByteArray(), cached)
        assertNull(files.loadState().singleBinding)
        val store = CatalogAssetStore(files, release = {
            source.started.complete(Unit)
            source.resume.await()
            throw IOException("Offline")
        }, fetch = { _, _, _ -> error("Unexpected object request") })
        try {
            withTimeout(5_000) {
                assertTrue(store.needsOverseasCover("JP-0.png", "8"))
                source.started.await()
                assertArrayEquals(cached, store.image("overseas", "JP-0.png", false))
            }
        } finally {
            source.resume.complete(Unit)
        }
    }

    @Test
    fun cachedPairDoesNotWaitForNewForeignIndex() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("different"))
        val foreign = Fixture("overseas", listOf("shared", "different"), jacket = jacket.index, subset = small)
        source.set(1, jacket, foreign)
        source.store(files).updateCovers()
        val newer = Fixture("overseas", listOf("changed", "different"))
        source.set(2, jacket, newer)
        val store = source.store(files)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to newer.index)))
        source.hold = newer.index
        try {
            withTimeout(5_000) {
                assertTrue(store.needsOverseasCover("JP-1.png", "8"))
                source.started.await()
                assertArrayEquals("thumb-different".encodeToByteArray(), store.image("overseas", "JP-1.png", false))
                assertFalse(store.needsOverseasCover("JP-0.png", "8"))
                assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false, "JP-0.png"))
            }
        } finally {
            source.resume.complete(Unit)
        }
        store.image("overseas", "JP-0.png", true)
        assertTrue(store.needsOverseasCover("JP-0.png", "8"))
    }

    @Test
    fun expiryWhileWaitingForIndexStopsBothRowAndPack() = runBlocking {
        val jacket = Fixture()
        val foreign = Fixture("overseas", listOf("extra"))
        val deadline = 100L
        val clock = AtomicLong(deadline - 1)
        val release = CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to foreign.index),
            expiresAt = deadline)
        val store = CatalogAssetStore(files, release = { release }, now = clock::get, fetch = { ref, cache, expires ->
            assertEquals(deadline, expires)
            assertTrue(cache)
            source.history.add(ref)
            source.started.complete(Unit)
            source.resume.await()
            jacket.objects.getValue(ref.sha256)
        })
        val install = async { expectDownloadFailure { store.updateCovers() } }
        try {
            withTimeout(5_000) { source.started.await() }
            val row = async { store.image("jacket", "8", false) }
            delay(100)
            clock.set(deadline)
            source.resume.complete(Unit)
            assertNull(row.await())
            install.await()
        } finally {
            source.resume.complete(Unit)
        }
        assertEquals(listOf(jacket.index), source.history)
        assertEquals(CatalogAssetState(), files.loadState())
    }

    @Test
    fun expiredWriterAndWaiterCannotPublishOrRedownload() = runBlocking {
        val jacket = Fixture()
        val deadline = 100L
        val clock = AtomicLong(deadline - 1)
        val release = CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index), expiresAt = deadline)
        val store = CatalogAssetStore(files, writeThumbnail = { _, _ ->
            source.started.complete(Unit)
            source.resume.await()
            throw IOException("Disk full")
        }, release = { release }, now = clock::get, fetch = { ref, _, expires ->
            assertEquals(deadline, expires)
            source.history.add(ref)
            jacket.objects.getValue(ref.sha256)
        })
        val owner = async { store.image("jacket", "8", false) }
        try {
            withTimeout(5_000) { source.started.await() }
            val waiter = async { store.image("jacket", "12", false) }
            delay(100)
            clock.set(deadline)
            source.resume.complete(Unit)
            assertNull(owner.await())
            assertNull(waiter.await())
        } finally {
            source.resume.complete(Unit)
        }
        assertEquals(listOf(jacket.index, jacket.rows.getValue("8").thumb), source.history)
        assertTrue(files.loadState().singles.isEmpty())
    }

    @Test
    fun concurrentRowsShareVerifiedBytesWhenThumbnailWriteFails() = runBlocking {
        val jacket = Fixture()
        source.set(1, jacket)
        source.holdWrite = true
        source.failWrite = true
        val store = source.store(files)
        val rows = List(12) { async { store.image("jacket", "8", false) } }
        try {
            withTimeout(5_000) { source.started.await() }
            delay(100)
        } finally {
            source.resume.complete(Unit)
        }
        for (row in rows) assertArrayEquals("thumb-a".encodeToByteArray(), row.await())
        assertEquals(listOf(jacket.index, jacket.rows.getValue("8").thumb), source.history)
        assertTrue(files.loadState().singles.isEmpty())
    }

    @Test
    fun pendingSupplementRoutesArtworkOfflineWithoutMoreDownloads() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("different"))
        val overseas = Fixture("overseas", listOf("shared", "different"), jacket = jacket.index, subset = small)
        source.set(1, jacket, overseas, unavailable = setOf(small.pack))
        expectDownloadFailure { source.store(files).updateCovers() }
        val offline = Source().apply { offline = true }
        val cold = offline.store(files)
        assertTrue(cold.needsOverseasCover("JP-1.png", "8"))
        assertFalse(cold.needsOverseasCover("JP-0.png", "8"))
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("jacket", "8", false, mappedFrom = "JP-0.png"))
        assertTrue(offline.checks.isEmpty())
        assertTrue(offline.history.isEmpty())
    }

    @Test
    fun observedOverseasSingleKeepsUnchangedPairAvailableAfterOfflineRestart() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        source.set(1, jacket, first)
        val store = source.store(files)
        store.updateCovers()
        val installed = files.loadState().installed

        val changed = Fixture("jacket", listOf("a", "new", "c", "d", "a"))
        val extra = Fixture("overseas", listOf("new-b", "new-c"))
        val next = Fixture("overseas", listOf("shared", "new-b", "new-c"), jacket = changed.index, subset = extra)
        source.set(2, changed, next)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to changed.index, "overseas" to next.index)))
        assertArrayEquals("orig-new-c".encodeToByteArray(), store.image("overseas", "JP-2.png", true))
        assertEquals(listOf(next.index, changed.index, next.rows.getValue("JP-2.png").original), source.history)
        val saved = files.loadState()
        assertEquals(installed, saved.installed)
        assertNull(saved.singles["jacket"])

        val offline = Source().apply { offline = true }
        val cold = offline.store(files)
        assertFalse(cold.needsOverseasCover("JP-0.png", "8"))
        val mapped = cold.image("jacket", "8", false, mappedFrom = "JP-0.png")
        assertArrayEquals("thumb-a".encodeToByteArray(), mapped)
        assertArrayEquals(mapped, cold.image("overseas", "JP-0.png", false))
        assertTrue(offline.checks.isEmpty())
        assertTrue(offline.history.isEmpty())
        assertEquals(saved, files.loadState())

        // A changed domestic original alone invalidates the fallback, even with the same thumbnail.
        val different = Fixture("jacket", listOf("a", "new", "c", "d", "a"), hd = "-v3")
        val third = Fixture("overseas", listOf("shared", "new-b", "new-c"), jacket = different.index, subset = extra)
        source.set(3, different, third)
        store.observe(CatalogRelease(3, emptyMap(), mapOf("jacket" to different.index, "overseas" to third.index)))
        assertArrayEquals("orig-new-b".encodeToByteArray(), store.image("overseas", "JP-1.png", true))
        val reader = offline.store(files)
        assertTrue(reader.needsOverseasCover("JP-0.png", "8"))
        assertNull(reader.image("overseas", "JP-0.png", false))

        // A missing companion index must neither block the single nor revive the old mapping.
        val missing = Fixture("jacket", listOf("a", "other"))
        val last = Fixture("overseas", listOf("shared", "new-b", "new-c"), jacket = missing.index, subset = extra)
        source.set(4, missing, last, unavailable = setOf(missing.index))
        store.observe(CatalogRelease(4, emptyMap(), mapOf("jacket" to missing.index, "overseas" to last.index)))
        assertArrayEquals("thumb-new-c".encodeToByteArray(), store.image("overseas", "JP-2.png", false))
        assertTrue(offline.store(files).needsOverseasCover("JP-0.png", "8"))
    }

    @Test
    fun unrelatedNewSinglePreservesOnlyUnchangedSharedArtAfterFailedPair() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        source.set(1, jacket, first)
        val store = source.store(files)
        store.updateCovers()
        assertEquals(listOf(jacket.index, jacket.pack, first.index, small.pack), source.history)
        val old = files.loadState().installed
        val changed = Fixture("jacket", listOf("a", "new", "c", "d", "a"))
        val extra = Fixture("overseas", listOf("new-b", "new-c"))
        val next = Fixture("overseas", listOf("shared", "new-b", "new-c"), jacket = changed.index, subset = extra)
        source.set(2, changed, next, unavailable = setOf(extra.pack))
        expectDownloadFailure { store.updateCovers() }
        assertArrayEquals("orig-new-c".encodeToByteArray(), store.image("overseas", "JP-2.png", true))
        assertEquals(old, files.loadState().installed)
        val offline = Source().apply { offline = true }
        val cold = offline.store(files)
        assertFalse(cold.needsOverseasCover("JP-0.png", "8"))
        val shared = cold.image("jacket", "8", false, mappedFrom = "JP-0.png")
        assertArrayEquals("thumb-a".encodeToByteArray(), shared)
        assertArrayEquals(shared, cold.image("overseas", "JP-0.png", false))
        assertTrue(offline.checks.isEmpty())
        assertTrue(offline.history.isEmpty())

        // A changed original invalidates the old shared fallback even if the thumbnail stayed identical.
        val changedHD = Fixture("overseas", listOf("shared", "new-b", "new-c"), hd = "-v3",
            jacket = changed.index, subset = extra)
        val remapped = Fixture("overseas", listOf("shared", "new-b", "new-c"), hd = "-v4",
            jacket = changed.index, subset = extra, shared = mapOf("JP-0.png" to "9"))
        for ((i, foreign) in listOf(changedHD, remapped).withIndex()) {
            store.clearOriginals()
            source.set(3L + i, changed, foreign, unavailable = setOf(extra.pack))
            expectDownloadFailure { store.updateCovers() }
            store.image("overseas", "JP-1.png", true)
            assertEquals(foreign.index, files.loadState().singles["overseas"]?.index)
            val reader = offline.store(files)
            assertTrue(reader.needsOverseasCover("JP-0.png", "8"))
            assertNull(reader.image("overseas", "JP-0.png", false))
        }
    }

    @Test
    fun manualCatalogAdvanceAllowsNewSingleWithoutAnyPacks() = runBlocking {
        val first = Fixture("jacket", listOf("a"))
        val second = Fixture("jacket", listOf("a", "new"))
        val store = source.store(files)
        source.set(1, first)
        store.image("jacket", "8", false)
        source.set(2, second)
        store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to second.index)))
        store.observe(CatalogRelease(1, emptyMap(), mapOf("jacket" to first.index)))
        assertArrayEquals("thumb-new".encodeToByteArray(), store.image("jacket", "9", false))
        assertEquals(listOf(second.index, second.rows.getValue("9").thumb), source.history)
        assertTrue(files.loadState().installed.isEmpty())
    }

    @Test
    fun supplementCountsOnlyRequiredImagesAndKeepsSinglesAndOriginalsSeparate() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra", "extra"))
        val overseas = Fixture("overseas", listOf("different", "extra", "extra"), jacket = jacket.index, subset = small)
        source.set(1, jacket, overseas)
        val store = source.store(files)
        source.hold = small.pack
        val preparation = async { store.prepareCoversChecked() }
        try {
            withTimeout(5_000) { source.started.await() }
            val pending = store.status()
            assertEquals(7, pending.total)
            assertEquals(5, pending.ready)
        } finally {
            source.resume.complete(Unit)
        }
        preparation.await()
        assertEquals(listOf(jacket.index, jacket.pack, overseas.index, small.pack), source.history)
        val pin = files.loadState().installed.getValue("overseas")
        assertEquals(overseas.index, pin.index)
        assertTrue(pin.baseSupplement)
        assertTrue(pin.supplement)
        val cold = Source().apply { offline = true }.store(files)
        val status = cold.status()
        assertEquals(7, status.total)
        assertEquals(7, status.ready)
        assertArrayEquals("thumb-extra".encodeToByteArray(), cold.image("overseas", "JP-2.png", false))
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("jacket", "8", false))
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("overseas", "JP-0.png", false))
        assertNull(cold.image("overseas", "JP-0.png", true))

        // A separately cached overseas object has priority over the display fallback.
        val row = overseas.rows.getValue("JP-0.png")
        files.file(row.thumb).writeBytes(overseas.objects.getValue(row.thumb.sha256))
        val thumb = store.image("overseas", "JP-0.png", false)
        val hd = store.image("overseas", "JP-0.png", true)
        assertArrayEquals("thumb-different".encodeToByteArray(), thumb)
        assertArrayEquals("orig-different".encodeToByteArray(), hd)
        assertEquals(pin, files.loadState().installed["overseas"])
        files.file(row.thumb).writeText("bad")
        files.file(row.original, true).writeText("bad")
        source.set(1, jacket, overseas)
        store.repair()
        assertEquals(setOf(row.thumb, row.original), source.history.toSet())
        source.offline = true
        val reopened = source.store(files)
        assertArrayEquals(thumb, reopened.image("overseas", "JP-0.png", false))
        assertArrayEquals(hd, reopened.image("overseas", "JP-0.png", true))
        assertEquals(7, reopened.status().ready)
    }

    @Test
    fun newDomesticSongStillServesOldOverseasIdOffline() = runBlocking {
        val original = Fixture("jacket", listOf("a", "b", "c", "d"))
        val exclusive = Fixture("overseas", listOf("jp", "old-1", "old-2"))
        source.set(1, original, exclusive)
        val store = source.store(files)
        store.updateCovers()
        assertArrayEquals("thumb-jp".encodeToByteArray(), store.image("overseas", "JP-0.png", false))

        // The new domestic ID only exists in the sparse overlay. An old song
        // catalog still asks for the full JP filename after the old ZIP retires.
        val jacket = Fixture("jacket", listOf("a", "b", "c", "d", "new-cn"))
        val small = Fixture("overseas", listOf("new-1", "new-2"))
        val shared = Fixture("overseas", listOf("jp", "new-1", "new-2"), jacket = jacket.index,
            subset = small, shared = mapOf("JP-0.png" to "12"))
        source.set(2, jacket, shared)
        store.updateCovers()
        val installed = files.loadState().installed
        assertEquals(original.index, installed["jacket"]?.base)
        assertFalse(files.file(exclusive.pack).exists())
        val offline = Source().apply { offline = true }
        val cold = offline.store(files)
        assertArrayEquals("thumb-new-cn".encodeToByteArray(), cold.image("overseas", "JP-0.png", false))
        assertTrue(offline.checks.isEmpty())
        assertTrue(offline.history.isEmpty())
        val row = shared.rows.getValue("JP-0.png")
        assertFalse(files.file(row.thumb).exists())
        assertNull(cold.image("overseas", "JP-0.png", true))
        source.set(2, jacket, shared)
        assertArrayEquals("orig-jp".encodeToByteArray(), store.image("overseas", "JP-0.png", true))
        assertEquals(listOf(row.original), source.history)
        assertEquals(installed, files.loadState().installed)
    }

    @Test
    fun expiredPairStillRequiresMatchingIndexesAndIntactDomesticBytes() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val shared = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = small)
        source.set(1, jacket, shared)
        val singles = source.store(files)
        singles.image("jacket", "8", false)
        singles.image("overseas", "JP-0.png", true)
        val offline = Source().apply { offline = true }
        assertNull(offline.store(files).image("overseas", "JP-0.png", false))
        singles.updateCovers()
        val valid = files.loadState()
        val other = Fixture("jacket", listOf("wrong"))
        for (ref in listOf(other.index, other.pack)) {
            writeBytesAtomically(files.file(ref), other.objects.getValue(ref.sha256))
        }
        val pins = valid.installed
        val pin = pins.getValue("overseas")
        val missing = pins - "jacket"
        val mismatched = pins + ("jacket" to CatalogAssetPin(1, other.index, other.index))
        val expired = pins + ("overseas" to pin.copy(bindingExpiresAt = 1L))
        val unbound = pins + ("overseas" to pin.copy(supplement = false))
        source.offline = true
        files.save(valid.copy(installed = expired))
        val cold = source.store(files)
        val checks = source.checks.toList()
        val history = source.history.toList()
        assertFalse(cold.needsOverseasCover("JP-0.png", "8"))
        val mapped = cold.image("jacket", "8", false, mappedFrom = "JP-0.png")
        assertArrayEquals("thumb-a".encodeToByteArray(), mapped)
        assertArrayEquals(mapped, cold.image("overseas", "JP-0.png", false))
        assertNull(cold.image("jacket", "8", true, mappedFrom = "JP-0.png"))
        assertEquals(checks, source.checks)
        assertEquals(history, source.history)
        assertEquals(valid.copy(installed = expired), files.loadState())
        for (invalid in listOf(missing, mismatched, unbound)) {
            files.save(valid.copy(installed = invalid))
            assertNull(source.store(files).image("overseas", "JP-0.png", false))
        }
        files.save(valid)
        files.file(jacket.pack).writeBytes(ByteArray(jacket.pack.bytes))
        assertNull(source.store(files).image("overseas", "JP-0.png", false))
        assertTrue(jacket.pack.sha256 in files.loadState().damagedPacks)
    }

    @Test
    fun newerOverseasSingleDoesNotInheritInstalledMapping() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val shared = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = small)
        source.set(1, jacket, shared)
        source.store(files).updateCovers()
        val changed = Fixture("overseas", listOf("changed", "extra"))
        source.set(2, jacket, changed)
        val store = source.store(files)
        assertArrayEquals("orig-changed".encodeToByteArray(), store.image("overseas", "JP-0.png", true))
        val offline = Source().apply { offline = true }
        assertNull(offline.store(files).image("overseas", "JP-0.png", false))
        assertArrayEquals("thumb-changed".encodeToByteArray(), store.image("overseas", "JP-0.png", false))
        assertEquals(shared.index, files.loadState().installed["overseas"]?.index)
    }

    @Test
    fun standaloneLegacyOverseasRepairDoesNotInstallJacket() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val full = Fixture("overseas", listOf("jp", "extra"), jacket = jacket.index, subset = small)
        writeBytesAtomically(files.file(full.index), full.objects.getValue(full.index.sha256))
        val pin = CatalogAssetPin(1, full.index, full.index)
        files.save(CatalogAssetState(installed = mapOf("overseas" to pin)))
        source.set(1, jacket, full)
        source.store(files).repair()
        assertEquals(listOf(full.pack), source.history)
        assertEquals(mapOf("overseas" to pin), files.loadState().installed)

        // A newer on-demand original must survive repair of the exact old full ZIP.
        val changed = Fixture("overseas", listOf("new", "new-extra"), jacket = jacket.index,
            subset = Fixture("overseas", listOf("new-extra")))
        source.set(2, jacket, changed)
        val store = source.store(files)
        assertArrayEquals("orig-new".encodeToByteArray(), store.image("overseas", "JP-0.png", true))
        source.set(2, jacket, changed)
        store.repair()
        assertTrue(source.history.isEmpty())
        assertEquals(mapOf("overseas" to pin), files.loadState().installed)
        assertEquals(changed.index, files.loadState().singles["overseas"]?.index)
        source.offline = true
        assertArrayEquals("thumb-jp".encodeToByteArray(), source.store(files).image("overseas", "JP-0.png", false))
    }

    @Test
    fun ordinaryFastPathRepairsDamagedAndMissingOverlays() = runBlocking {
        val jacket = Fixture()
        source.setCovers(1, jacket)
        val store = source.store(files)
        store.updateCovers()
        val patch = Fixture("jacket", listOf("x", "b", "c", "d", "x"))
        val thumb = patch.rows.getValue("8").thumb
        source.setCovers(2, patch)
        store.updateCovers()
        for (missing in listOf(false, true)) {
            if (missing) assertTrue(files.file(thumb).delete()) else files.file(thumb).writeBytes(ByteArray(thumb.bytes))
            source.setCovers(2, patch)
            source.store(files).prepareCoversChecked()
            assertEquals(listOf(thumb), source.history)
            assertArrayEquals("thumb-x".encodeToByteArray(), files.looseImage(thumb, false))
        }
    }

    @Test
    fun supplementSparseOverlayDamageRepairAndRollback() = runBlocking {
        val jacket = Fixture()
        val old = Fixture("overseas", listOf("e", "f", "g", "h"))
        val first = Fixture("overseas", listOf("shared", "e", "f", "g", "h"), jacket = jacket.index, subset = old)
        source.set(1, jacket, first)
        val store = source.store(files)
        store.updateCovers()
        val next = Fixture("overseas", listOf("f", "x", "g", "h"))
        val patch = Fixture("overseas", listOf("changed", "f", "x", "g", "h"), jacket = jacket.index, subset = next)
        val x = patch.rows.getValue("JP-2.png").thumb
        source.set(2, jacket, patch)
        store.prepareCoversChecked()
        assertEquals(listOf(patch.index, x), source.history)
        val pin = files.loadState().installed.getValue("overseas")
        assertEquals(first.index, pin.base)
        assertTrue(pin.baseSupplement)
        val cold = source.store(files)
        assertArrayEquals("thumb-f".encodeToByteArray(), cold.image("overseas", "JP-1.png", false))
        assertArrayEquals("thumb-x".encodeToByteArray(), cold.image("overseas", "JP-2.png", false))
        files.file(x).writeText("bad")
        source.set(2, jacket, patch)
        cold.repair()
        assertEquals(listOf(x), source.history)
        files.file(old.pack).writeBytes(ByteArray(old.pack.bytes))
        source.set(2, jacket, patch, unavailable = setOf(next.pack))
        expectDownloadFailure { cold.repair() }
        assertEquals(listOf(next.pack), source.history)
        assertTrue(old.pack.sha256 in files.loadState().damagedPacks)
        assertEquals(6, cold.status().ready)
        source.set(2, jacket, patch)
        cold.repair()
        assertEquals(listOf(next.pack), source.history)
        assertFalse(files.file(old.pack).exists())
        assertFalse(files.file(x).exists())

        val rollback = Fixture("overseas", listOf("one", "two", "three"))
        source.set(3, jacket, rollback)
        cold.updateCovers()
        assertEquals(listOf(rollback.index, rollback.pack), source.history)
        assertFalse(files.file(next.pack).exists())
        val status = source.store(files).status()
        assertEquals(8, status.total)
        assertEquals(8, status.ready)
    }

    @Test
    fun currentPairSkipsVerificationButChecksSparseFiles() = runBlocking {
        val jacket = Fixture()
        val old = Fixture("overseas", listOf("e", "f"))
        val first = Fixture("overseas", listOf("shared", "e", "f"), jacket = jacket.index, subset = old)
        source.set(1, jacket, first)
        source.store(files).updateCovers()
        val checks = AtomicInteger()
        val observed = CatalogAssetFiles(files.directory, files.originals) {
            checks.incrementAndGet()
        }
        val cold = source.store(observed)
        cold.prepareCoversChecked()
        assertEquals(0, checks.get())
        cold.repair()
        assertEquals(2, checks.get())

        val small = Fixture("overseas", listOf("x", "f"))
        val patch = Fixture("overseas", listOf("shared", "x", "f"), jacket = jacket.index, subset = small)
        val x = patch.rows.getValue("JP-1.png").thumb
        source.set(2, jacket, patch)
        cold.updateCovers()
        checks.set(0)
        val sparse = source.store(observed)
        sparse.prepareCoversChecked()
        assertEquals(0, checks.get())
        files.file(x).writeBytes(ByteArray(x.bytes))
        source.set(2, jacket, patch)
        sparse.prepareCoversChecked()
        assertTrue(checks.get() > 0)
        assertEquals(listOf(x), source.history)
        assertArrayEquals("thumb-x".encodeToByteArray(), files.looseImage(x, false))
    }

    @Test
    fun failedPairCleanupWaitsForReaderAndRetiresOlderCandidates() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        val store = source.store(files)
        source.set(1, jacket, first)
        store.updateCovers()
        val next = Fixture("jacket", listOf("new", "newer"))
        val subset = Fixture("overseas", listOf("e", "f"))
        val upgrade = Fixture("overseas", listOf("shared", "e", "f"), jacket = next.index, subset = subset)
        source.hold = jacket.rows.getValue("8").original
        val row = async { store.image("jacket", "8", true) }
        try {
            withTimeout(5_000) { source.started.await() }
            source.set(2, next, upgrade, unavailable = setOf(subset.pack))
            expectDownloadFailure { store.updateCovers() }
            assertTrue(files.file(next.pack).exists())
        } finally {
            source.resume.complete(Unit)
        }
        row.await()
        assertTrue(files.file(next.pack).exists())

        val sparse = Fixture("jacket", listOf("x", "b", "c", "d", "a"))
        val x = sparse.rows.getValue("8").thumb
        val newer = Fixture("overseas", listOf("shared", "e", "f"), jacket = sparse.index, subset = subset)
        source.set(3, sparse, newer, unavailable = setOf(subset.pack))
        expectDownloadFailure { store.updateCovers() }
        assertTrue(x in source.history)
        for (ref in listOf(next.index, upgrade.index, next.pack)) assertFalse(files.file(ref).exists())
        assertArrayEquals("thumb-x".encodeToByteArray(), files.looseImage(x, false))
        assertTrue(files.file(jacket.pack).exists())
        assertTrue(files.file(small.pack).exists())

        // A retry after restart must reuse the new overlay as well as the old ZIP.
        source.set(3, sparse, newer, unavailable = setOf(x, sparse.pack))
        source.store(files).updateCovers()
        assertEquals(listOf(subset.pack), source.history)
        val installed = files.loadState().installed
        assertEquals(sparse.index, installed["jacket"]?.index)
        assertEquals(jacket.index, installed["jacket"]?.base)
        assertEquals(newer.index, installed["overseas"]?.index)
    }

    @Test
    fun failedPairRetryReusesVerifiedJacketAndRechecksDamagedFiles() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        val store = source.store(files)
        source.set(1, jacket, first)
        store.updateCovers()
        val old = files.loadState().installed
        val next = Fixture("jacket", listOf("new", "newer"))
        val subset = Fixture("overseas", listOf("e", "f"))
        val upgrade = Fixture("overseas", listOf("new-shared", "e", "f"), jacket = next.index, subset = subset)
        source.set(2, next, upgrade, unavailable = setOf(subset.pack))
        expectDownloadFailure { store.updateCovers() }
        assertEquals(listOf(next.index, next.pack, upgrade.index, subset.pack), source.history)
        assertEquals(old, files.loadState().installed)
        assertTrue(files.file(next.pack).exists())
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false, localOnly = true))

        source.set(2, next, upgrade, unavailable = setOf(next.pack, subset.pack))
        expectDownloadFailure { store.updateCovers() }
        assertEquals(listOf(subset.pack), source.history)
        assertEquals(old, files.loadState().installed)

        files.file(next.pack).writeBytes(ByteArray(next.pack.bytes))
        source.set(2, next, upgrade, unavailable = setOf(subset.pack))
        expectDownloadFailure { store.updateCovers() }
        assertEquals(listOf(next.pack, subset.pack), source.history)
        assertEquals(old, files.loadState().installed)
        source.set(2, next, upgrade, unavailable = setOf(next.pack))
        store.updateCovers()
        assertEquals(listOf(subset.pack), source.history)
        val installed = files.loadState().installed
        assertEquals(next.index, installed["jacket"]?.index)
        assertEquals(upgrade.index, installed["overseas"]?.index)
        assertFalse(files.file(jacket.pack).exists())
        assertFalse(files.file(small.pack).exists())
    }

    @Test
    fun failedPairPublishesMappingAndSparseSuccessRetiresDamagedCandidate() = runBlocking {
        val jacket = Fixture()
        val old = Fixture("overseas", listOf("old"))
        val first = Fixture("overseas", listOf("shared", "old"), jacket = jacket.index, subset = old)
        val next = Fixture("jacket", listOf("x", "b", "c", "d", "a"))
        val x = next.rows.getValue("8").thumb
        val extra = Fixture("overseas", listOf("e", "f"))
        val second = Fixture("overseas", listOf("shared", "e", "f"), jacket = next.index, subset = extra)
        val store = source.store(files)
        source.set(1, jacket, first)
        store.updateCovers()
        val changes = CatalogAssetChanges
        val before = changes.coverRevision.value
        source.set(2, next, second, unavailable = setOf(x, extra.pack))
        expectDownloadFailure { store.updateCovers() }
        withTimeout(5_000) { changes.coverRevision.first { it > before } }
        assertTrue(files.file(next.pack).exists())
        assertEquals(jacket.index, files.loadState().installed["jacket"]?.index)
        assertTrue(store.needsOverseasCover("JP-0.png", "8", localOnly = true))
        files.file(next.pack).writeBytes(ByteArray(next.pack.bytes))
        source.set(2, next, second)
        store.updateCovers()
        assertEquals(listOf(x, extra.pack), source.history)
        assertEquals(jacket.index, files.loadState().installed["jacket"]?.base)
        assertFalse(files.file(next.pack).exists())
    }

    @Test
    fun repairPackFallbackDoesNotRetryCoveredOverlay() = runBlocking {
        val jacket = Fixture()
        val old = Fixture("overseas", listOf("e", "f"))
        val first = Fixture("overseas", listOf("shared", "e", "f"), jacket = jacket.index, subset = old)
        val store = source.store(files)
        source.set(1, jacket, first)
        store.updateCovers()
        val small = Fixture("overseas", listOf("x", "f"))
        val patch = Fixture("overseas", listOf("shared", "x", "f"), jacket = jacket.index, subset = small)
        val x = patch.rows.getValue("JP-1.png").thumb
        source.set(2, jacket, patch)
        store.updateCovers()
        files.file(x).writeText("bad")
        source.set(2, jacket, patch, unavailable = setOf(x))
        store.repair()
        assertEquals(listOf(x, small.pack), source.history)
        assertFalse(files.file(x).exists())
        source.offline = true
        assertArrayEquals("thumb-x".encodeToByteArray(), source.store(files).image("overseas", "JP-1.png", false))
    }

    @Test
    fun firstSupplementFailureKeepsTargetAcrossReopen() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("e", "f"))
        val overseas = Fixture("overseas", listOf("shared", "e", "f"), jacket = jacket.index, subset = small)
        source.set(1, jacket, overseas, unavailable = setOf(small.pack))
        val store = source.store(files)
        expectDownloadFailure { store.updateCovers() }
        assertEquals(overseas.index, files.loadState().supplementTarget)
        assertEquals(7, store.status().total)
        store.repair() // Only the jacket is installed.
        for (reader in listOf(store, source.store(files))) {
            val status = reader.status()
            assertEquals(5, status.ready)
            assertEquals(7, status.total)
            assertFalse(reader.hasCoverPacks())
        }
        source.set(1, jacket, overseas)
        store.updateCovers()
        assertNull(files.loadState().supplementTarget)
        val restored = source.store(files).status()
        assertEquals(7, restored.ready)
        assertEquals(7, restored.total)
    }

    @Test
    fun oldHandleCannotMarkRepairedPackDamaged() = runBlocking {
        val jacket = Fixture()
        source.setCovers(1, jacket)
        source.holdRangeFailure = true
        val store = source.store(files)
        store.updateCovers()
        files.file(jacket.pack).writeBytes(ByteArray(jacket.pack.bytes))
        val reader = async { store.image("jacket", "8", false) }
        try {
            withTimeout(5_000) { source.started.await() }
            store.repair()
            source.offline = true
        } finally {
            source.resume.complete(Unit)
        }
        assertArrayEquals("thumb-a".encodeToByteArray(), reader.await())
        assertFalse(jacket.pack.sha256 in files.loadState().damagedPacks)
        assertEquals(6, source.store(files).status().ready)
    }

    @Test
    fun supplementMigrationReusesLegacyFullZip() = runBlocking {
        val jacket = Fixture()
        val legacy = Fixture("overseas", listOf("old", "extra"))
        val small = Fixture("overseas", listOf("extra"))
        val upgraded = Fixture("overseas", listOf("old", "extra"), jacket = jacket.index, subset = small)
        source.set(1, jacket, legacy)
        source.store(files).updateCovers()
        source.set(2, jacket, upgraded)
        source.store(files).updateCovers()
        assertEquals(listOf(upgraded.index), source.history)
        val pin = files.loadState().installed.getValue("overseas")
        assertFalse(pin.baseSupplement)
        assertTrue(pin.supplement)
        source.offline = true
        val cold = source.store(files)
        assertArrayEquals("thumb-old".encodeToByteArray(), cold.image("overseas", "JP-0.png", false))
        assertArrayEquals("thumb-extra".encodeToByteArray(), cold.image("overseas", "JP-1.png", false))
        val status = cold.status()
        assertEquals(6, status.total)
        assertEquals(6, status.ready)
    }

    @Test
    fun failedPairUpdateProtectsBothPinsAndNeverRetriesFullZip() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        val store = source.store(files)
        source.set(1, jacket, first, unavailable = setOf(jacket.pack))
        expectDownloadFailure { store.prepareCoversChecked() }
        assertEquals(listOf(jacket.index, jacket.pack, first.index), source.history)
        assertTrue(files.loadState().installed.isEmpty())
        source.set(1, jacket, first)
        store.updateCovers()
        val old = files.loadState().installed
        val next = Fixture("jacket", listOf("new", "newer"))
        val subset = Fixture("overseas", listOf("e", "f"))
        val upgrade = Fixture("overseas", listOf("new-shared", "e", "f"), jacket = next.index, subset = subset)
        source.set(2, next, upgrade, unavailable = setOf(next.pack))
        expectDownloadFailure { store.updateCovers() }
        assertEquals(listOf(next.index, next.pack), source.history)
        assertEquals(old, files.loadState().installed)
        source.set(2, next, upgrade, unavailable = setOf(subset.pack))
        expectDownloadFailure { store.updateCovers() }
        assertEquals(listOf(next.pack, upgrade.index, subset.pack), source.history)
        assertEquals(old, files.loadState().installed)
        assertArrayEquals("orig-f".encodeToByteArray(), store.image("overseas", "JP-2.png", true))
        assertEquals(old, files.loadState().installed)
        source.offline = true
        val cold = source.store(files)
        assertArrayEquals("thumb-prior".encodeToByteArray(), cold.image("overseas", "JP-1.png", false))
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("jacket", "8", false))
        val status = cold.status()
        assertEquals(6, status.ready)
        assertEquals(6, status.total)
    }

    @Test
    fun invalidSupplementFallsBackButCorruptMemberDoesNot() = runBlocking {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val labels = listOf("shared", "extra")
        val wrong = Fixture("overseas", labels, jacket = small.index, subset = small)
        val absent = Fixture("overseas", labels, jacket = jacket.index, subset = small, shared = mapOf("JP-0.png" to "999"))
        val overlap = Fixture("overseas", labels, jacket = jacket.index, subset = small, shared = mapOf("JP-1.png" to "8"))
        val badRange = Fixture("overseas", listOf("extra"), firstOffset = -1)
        val invalid = Fixture("overseas", labels, jacket = jacket.index, subset = badRange)
        for (fixture in listOf(wrong, absent, overlap, invalid)) {
            source.set(1, jacket, fixture)
            source.store(files).updateCovers()
            assertFalse(small.pack in source.history)
            assertFalse(files.loadState().installed.getValue("overseas").supplement)
        }
        files.directory.deleteRecursively()
        val bad = Fixture("overseas", listOf("extra"), firstOffset = 0)
        val corrupt = Fixture("overseas", labels, jacket = jacket.index, subset = bad)
        source.set(2, jacket, corrupt)
        try {
            source.store(files).updateCovers()
            fail("Expected bad supplement member")
        } catch (_: IllegalArgumentException) {}
        assertEquals(listOf(jacket.index, jacket.pack, corrupt.index, bad.pack), source.history)
        assertNull(files.loadState().installed["overseas"])
    }

    @Test
    fun supplementRejectsAmbiguousKeysAndNonIntegerOffsets() {
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("extra"))
        val fixture = Fixture("overseas", listOf("shared", "extra"), jacket = jacket.index, subset = small)
        val text = fixture.objects.getValue(fixture.index.sha256).decodeToString()
        val offset = small.rows.getValue("JP-0.png").offset
        val range = "\"JP-1.png\":$offset"
        for (invalid in listOf("$range,\"JP-1\\u002epng\":$offset", "$range.0", "\"JP-1.png\":\"$offset\"")) {
            val bytes = text.replace(range, invalid).encodeToByteArray()
            val ref = CatalogObject(bytes.toByteString().sha256().hex(), bytes.size, "json", 2)
            val index = CatalogAssetIndex.decode(bytes, ref, "overseas")
            assertNull(index.supplement)
            assertEquals(2, index.items.size)
        }
    }

    @Test
    fun cancelledPreparationStopsBeforeTheNextRegion() = runBlocking {
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("foreign"))
        val store = CatalogAssetStore(files, release = { force ->
            assertFalse(force)
            CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to overseas.index))
        }, fetch = { ref, _, _ ->
            assertEquals(jacket.index, ref)
            throw CancellationException()
        })
        try {
            store.prepareCoversChecked()
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        assertFalse(store.status().busy)
        assertTrue(files.loadState().installed.isEmpty())
    }

    @Test
    fun transportCancellationIsNotAnArtworkMissAndAllowsImmediateRetry() = runBlocking {
        val jacket = Fixture("jacket", listOf("a"))
        val foreign = Fixture("overseas", listOf("b"))
        val row = jacket.rows.getValue("8")
        val release = CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to foreign.index))
        val cancelled = CopyOnWriteArrayList(listOf(foreign.index, row.thumb, row.original))
        val store = CatalogAssetStore(files, release = { release }, fetch = { ref, _, _ ->
            if (cancelled.remove(ref)) throw CancellationException("Canceled")
            (jacket.objects[ref.sha256] ?: foreign.objects.getValue(ref.sha256)).copyOf()
        })
        try {
            store.needsOverseasCover("JP-0.png", "8")
            fail("Cancellation must not select a different region")
        } catch (_: CancellationException) {}
        assertTrue(store.needsOverseasCover("JP-0.png", "8"))
        for (original in listOf(false, true)) {
            try {
                store.image("jacket", "8", original)
                fail("Cancellation must not trigger an alternate source")
            } catch (_: CancellationException) {}
            val retried = store.image("jacket", "8", original)
            assertArrayEquals((if (original) "orig-a" else "thumb-a").encodeToByteArray(), retried)
        }
        assertTrue(cancelled.isEmpty())
    }

    @Test
    fun repairCancellationOverridesEarlierFailuresAndStopsSingleRequests() = runBlocking {
        val icon = Fixture("icon", listOf("legacy"))
        val previous = Fixture("jacket", listOf("old"))
        val current = Fixture("jacket", listOf("new"))
        val thumb = current.rows.getValue("8").thumb
        val legacy = CatalogAssetPin(1, icon.index, icon.index)
        val single = CatalogAssetPin(2, current.index, previous = previous.index)
        files.save(CatalogAssetState(installed = mapOf("icon" to legacy), singles = mapOf("jacket" to single)))
        val release = CatalogRelease(2, emptyMap(), mapOf("icon" to icon.index, "jacket" to current.index))
        for (cancelled in listOf(current.index, thumb)) {
            if (cancelled == thumb) {
                writeBytesAtomically(files.file(current.index), current.objects.getValue(current.index.sha256))
                writeBytesAtomically(files.file(thumb), ByteArray(thumb.bytes))
            }
            val requests = CopyOnWriteArrayList<CatalogObject>()
            val store = CatalogAssetStore(files, release = { release }, fetch = { ref, _, _ ->
                requests.add(ref)
                if (ref == cancelled) throw CancellationException()
                throw IOException("Unavailable")
            })
            try {
                store.repair()
                fail("Expected cancellation")
            } catch (_: CancellationException) {}
            val expected = if (cancelled == thumb) listOf(icon.index, previous.index, thumb) else listOf(icon.index, current.index)
            assertEquals(expected, requests)
        }
    }

    @Test
    fun legacyPackDamageIsReportedLocallyAndOnlyRequestedMembersRecover() = runBlocking {
        val icon = Fixture("icon", listOf("damaged", "healthy"))
        val pin = CatalogAssetPin(1, icon.index, icon.index)
        val row = icon.rows.getValue("8")
        val pack = icon.objects.getValue(icon.pack.sha256).copyOf()
        writeBytesAtomically(files.file(icon.index), icon.objects.getValue(icon.index.sha256))
        writeBytesAtomically(files.file(icon.pack), pack)
        files.save(CatalogAssetState(installed = mapOf("icon" to pin)))
        source.set(1, icon)
        val store = source.store(files)
        store.repair()
        pack[row.offset] = (pack[row.offset].toInt() xor 1).toByte()
        writeBytesAtomically(files.file(icon.pack), pack)
        try {
            store.repair()
            fail("Expected damaged legacy ZIP")
        } catch (_: IOException) {}
        assertTrue(source.checks.isEmpty())
        assertTrue(source.history.isEmpty())
        assertEquals(pin, files.loadState().installed["icon"])
        assertTrue(icon.pack.sha256 in files.loadState().damagedPacks)
        assertArrayEquals("thumb-healthy".encodeToByteArray(), store.image("icon", "9", false))
        val recovered = store.image("icon", "8", false)
        assertArrayEquals("thumb-damaged".encodeToByteArray(), recovered)
        assertEquals(listOf(row.thumb), source.history)
        assertArrayEquals(pack, files.file(icon.pack).readBytes())
        source.offline = true
        assertArrayEquals(recovered, source.store(files).image("icon", "8", false))
    }

    @Test
    fun missingLegacyIndexProtectsExistingFilesButAllowsCoverCollection() = runBlocking {
        val icon = Fixture("icon", listOf("old"))
        val newer = Fixture("icon", listOf("new"))
        val pin = CatalogAssetPin(1, icon.index, icon.index)
        val unknown = Fixture("icon", listOf("unknown"))
        val loose = unknown.rows.getValue("8").thumb
        writeBytesAtomically(files.file(loose), unknown.objects.getValue(loose.sha256))
        for (group in listOf(icon, unknown)) {
            writeBytesAtomically(files.file(group.pack), group.objects.getValue(group.pack.sha256))
        }
        files.save(CatalogAssetState(installed = mapOf("icon" to pin)))
        val jacket = Fixture()
        val small = Fixture("overseas", listOf("prior"))
        val first = Fixture("overseas", listOf("shared", "prior"), jacket = jacket.index, subset = small)
        source.set(2, newer, jacket, first)
        source.store(files).prepareCoversChecked()
        val next = Fixture("jacket", listOf("next", "more"))
        val extra = Fixture("overseas", listOf("e", "f"))
        val second = Fixture("overseas", listOf("shared", "e", "f"), jacket = next.index, subset = extra)
        // An unresolved collectible must not protect superseded cover candidates.
        val abandoned = Fixture("jacket", listOf("obsolete", "discard"))
        val temporary = Fixture("overseas", listOf("shared", "e", "f"), jacket = abandoned.index, subset = extra)
        source.set(3, newer, abandoned, temporary, unavailable = setOf(extra.pack))
        expectDownloadFailure { source.store(files).prepareCoversChecked() }
        assertTrue(files.file(abandoned.pack).exists())
        source.set(4, newer, next, second, unavailable = setOf(extra.pack))
        expectDownloadFailure { source.store(files).prepareCoversChecked() }
        assertTrue(next.pack in source.history)
        assertFalse(files.file(abandoned.pack).exists())
        assertTrue(files.file(next.pack).exists())
        source.set(4, newer, next, second, unavailable = setOf(next.pack))
        source.store(files).prepareCoversChecked()
        assertEquals(listOf(extra.pack), source.history)
        for (ref in listOf(jacket.index, jacket.pack, small.pack)) assertFalse(files.file(ref).exists())
        source.set(4, newer, next, second)
        expectDownloadFailure { source.store(files).repair() }
        assertEquals(listOf(icon.index), source.history)
        for (ref in listOf(icon.pack, unknown.pack, loose)) assertTrue(files.file(ref).exists())
        val release = CatalogRelease(4, emptyMap(), mapOf(
            "icon" to newer.index, "jacket" to next.index, "overseas" to second.index
        ))
        val store = CatalogAssetStore(files, release = { release }, fetch = { ref, cache, _ ->
            assertTrue(cache)
            assertEquals(icon.index, ref)
            icon.objects.getValue(ref.sha256)
        })
        store.repair()
        assertEquals(pin, files.loadState().installed["icon"])
        assertFalse(files.file(unknown.pack).exists())
        assertFalse(files.file(loose).exists())
        source.offline = true
        assertArrayEquals("thumb-old".encodeToByteArray(), source.store(files).image("icon", "8", false))
    }

    @Test
    fun legacyRepairRestoresOnlyExactSparseIndexes() = runBlocking {
        val base = Fixture("icon", listOf("a", "b"))
        val patch = Fixture("icon", listOf("x", "b"))
        val thumb = patch.rows.getValue("8").thumb
        val pin = CatalogAssetPin(2, patch.index, base.index)
        writeBytesAtomically(files.file(base.pack), base.objects.getValue(base.pack.sha256))
        writeBytesAtomically(files.file(thumb), patch.objects.getValue(thumb.sha256))
        writeBytesAtomically(files.file(patch.index), ByteArray(patch.index.bytes))
        files.save(CatalogAssetState(installed = mapOf("icon" to pin)))
        val release = CatalogRelease(3, emptyMap(), mapOf("icon" to patch.index))
        val wrong = CatalogAssetStore(files, release = { release },
            fetch = { _, _, _ -> base.objects.getValue(base.index.sha256) })
        try {
            wrong.repair()
            fail("Expected digest mismatch")
        } catch (_: IllegalArgumentException) {}
        assertNull(files.localIndex(patch.index, "icon"))
        val store = CatalogAssetStore(files, release = { release }, fetch = { ref, cache, _ ->
            assertTrue(cache)
            assertTrue(ref == base.index || ref == patch.index)
            base.objects[ref.sha256] ?: patch.objects.getValue(ref.sha256)
        })
        store.repair()
        assertEquals(pin, files.loadState().installed["icon"])
        source.offline = true
        val cold = source.store(files)
        assertArrayEquals("thumb-x".encodeToByteArray(), cold.image("icon", "8", false))
        assertArrayEquals("thumb-b".encodeToByteArray(), cold.image("icon", "9", false))
    }

    @Test
    fun legacyPatchRequiresEachMissingDigestWithoutInvalidatingTheBase() = runBlocking {
        val base = Fixture("icon", listOf("a", "b", "c", "d"))
        val patch = Fixture("icon", listOf("new", "d", "b", "c", "new"))
        val thumb = patch.rows.getValue("8").thumb
        val pin = CatalogAssetPin(2, patch.index, base.index)
        for (ref in listOf(base.index, base.pack)) {
            writeBytesAtomically(files.file(ref), base.objects.getValue(ref.sha256))
        }
        writeBytesAtomically(files.file(patch.index), patch.objects.getValue(patch.index.sha256))
        files.save(CatalogAssetState(installed = mapOf("icon" to pin)))
        source.set(2, patch)
        val store = source.store(files)

        try {
            store.repair()
            fail("Expected missing patch thumbnail")
        } catch (_: IOException) {}
        files.file(thumb).writeBytes(ByteArray(thumb.bytes))
        try {
            store.repair()
            fail("Expected corrupt patch thumbnail")
        } catch (_: IOException) {}

        assertArrayEquals("thumb-d".encodeToByteArray(), store.image("icon", "9", false))
        assertTrue(source.checks.isEmpty())
        assertTrue(source.history.isEmpty())
        assertTrue(files.loadState().damagedPacks.isEmpty())
        assertEquals(pin, files.loadState().installed["icon"])

        val recovered = store.image("icon", "8", false)
        assertArrayEquals("thumb-new".encodeToByteArray(), recovered)
        source.offline = true
        val cold = source.store(files)
        cold.repair()
        assertArrayEquals(recovered, cold.image("icon", "12", false))
        assertEquals(listOf(thumb), source.history)
    }

    @Test
    fun repairNeverInstallsPacksOrFetchesCollectibleIndexes() = runBlocking {
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("foreign"))
        val icon = Fixture("icon", listOf("avatar", "unused"))
        val thumb = icon.rows.getValue("8").thumb
        source.set(1, jacket, overseas, icon)
        val store = source.store(files)
        store.repair()
        assertFalse(store.hasCoverPacks())
        assertTrue(source.checks.isEmpty())

        store.image("icon", "8", false)
        files.file(thumb).writeBytes(ByteArray(thumb.bytes))
        store.repair()
        val repaired = listOf(icon.index, thumb, thumb)
        assertEquals(repaired, source.history)
        assertArrayEquals("thumb-avatar".encodeToByteArray(), files.looseImage(thumb, false))
        files.file(icon.index).writeText("broken")
        try {
            store.repair()
            fail("Unreadable index")
        } catch (_: IOException) {}
        assertEquals(repaired, source.history)
        assertArrayEquals("thumb-avatar".encodeToByteArray(), store.image("icon", "8", false))
        assertEquals(repaired + icon.index, source.history)
        assertTrue(files.loadState().installed.isEmpty())
    }

    @Test
    fun manualUpdatePreservesLegacyCollectiblesAndRequiresBothCoverPins() = runBlocking {
        val icon = Fixture("icon", listOf("legacy"))
        val pin = CatalogAssetPin(1, icon.index, icon.index)
        for (ref in listOf(icon.index, icon.pack)) {
            writeBytesAtomically(files.file(ref), icon.objects.getValue(ref.sha256))
        }
        files.save(CatalogAssetState(installed = mapOf("icon" to pin)))
        val replacement = Fixture("icon", listOf("fresh"))
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("foreign"))
        source.set(2, replacement, overseas, jacket, unavailable = setOf(jacket.pack))
        val store = source.store(files)
        try {
            store.updateCovers()
            fail("Missing jacket pack")
        } catch (_: IOException) {}
        assertEquals(listOf(jacket.index, jacket.pack, overseas.index, overseas.pack), source.history)
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
        assertEquals(jacket.index, files.loadState().singles["jacket"]?.index)
        assertFalse(source.store(files).hasCoverPacks())
        source.set(2, replacement, overseas, jacket)
        store.repair()
        assertTrue(source.history.isEmpty())
        store.updateCovers()
        assertEquals(listOf(jacket.pack), source.history)
        assertEquals(pin, files.loadState().installed["icon"])
        source.offline = true
        val cold = source.store(files)
        assertTrue(cold.hasCoverPacks())
        val status = cold.status()
        assertEquals(6, status.ready)
        assertEquals(6, status.total)
        assertArrayEquals("thumb-legacy".encodeToByteArray(), cold.image("icon", "8", false))
    }

    @Test
    fun sparsePatchReordersOffsetsReplacesSameIDAndRetiresUnusedVersions() = runBlocking {
        val old = Fixture()
        val patch = Fixture(labels = listOf("x", "d", "b", "c", "x"))
        val store = source.store(files)
        source.setCovers(1, old)
        store.updateCovers()
        source.setCovers(2, patch)
        store.updateCovers()
        val changed = patch.rows.getValue("8").thumb
        assertEquals(listOf(patch.index, changed), source.history)
        assertTrue(files.file(old.pack).exists())
        val reloaded = source.store(files)
        assertArrayEquals("thumb-d".encodeToByteArray(), reloaded.image("jacket", "9", false))
        assertArrayEquals("thumb-x".encodeToByteArray(), reloaded.image("jacket", "8", false))
        files.file(changed).writeBytes(ByteArray(changed.bytes))
        source.setCovers(2, patch)
        reloaded.repair()
        assertEquals(listOf(changed), source.history)

        val dense = Fixture(labels = listOf("m", "n", "o", "p"))
        source.setCovers(3, dense)
        reloaded.updateCovers()
        assertEquals(listOf(dense.index, dense.pack), source.history)
        assertFalse(files.file(old.pack).exists())
        assertFalse(files.file(changed).exists())
        assertEquals(3L, reloaded.revision())
    }

    @Test
    fun cancelledRowLeavesOneVerifiedThumbnailForTheNextReader() = runBlocking {
        val fixture = Fixture()
        val thumb = fixture.rows.getValue("8").thumb
        source.set(1, fixture)
        val store = source.store(files)
        source.hold = thumb
        val reader = async { store.image("jacket", "8", false) }
        try {
            withTimeout(5_000) {
                source.started.await()
                reader.cancelAndJoin()
            }
        } finally {
            source.resume.complete(Unit)
        }
        assertTrue(reader.isCancelled)
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
        assertArrayEquals("thumb-a".encodeToByteArray(), files.looseImage(thumb, original = false))
        assertEquals(listOf(fixture.index, thumb), source.history)
    }

    @Test
    fun cancelledRowCannotCacheAResponseAfterItsReleaseIsSuperseded() = runBlocking {
        val old = Fixture(labels = listOf("old"))
        val next = Fixture(labels = listOf("new", "old"))
        val thumb = old.rows.getValue("8").thumb
        source.set(1, old)
        val store = source.store(files)
        source.hold = thumb
        val reader = async { store.image("jacket", "8", false) }
        try {
            withTimeout(5_000) {
                source.started.await()
                reader.cancelAndJoin()
            }
            source.set(2, next)
            store.observe(CatalogRelease(2, emptyMap(), mapOf("jacket" to next.index)))
        } finally {
            source.resume.complete(Unit)
        }
        assertTrue(reader.isCancelled)
        assertArrayEquals("thumb-old".encodeToByteArray(), store.image("jacket", "9", false))
        assertEquals(listOf(next.index, thumb), source.history)
        assertEquals(next.index, files.loadState().singles["jacket"]?.index)
    }

    @Test
    fun cancelledZoomDoesNotCacheOrThrottleAnImmediateRetry() = runBlocking {
        val fixture = Fixture()
        val original = fixture.rows.getValue("8").original
        source.set(1, fixture)
        val store = source.store(files)
        source.hold = original
        val reader = async { store.originalCover("8", null, userInitiated = true) }
        try {
            withTimeout(5_000) {
                source.started.await()
                reader.cancelAndJoin()
            }
        } finally {
            source.resume.complete(Unit)
        }
        assertTrue(reader.isCancelled)
        assertNull(files.looseImage(original, original = true))
        assertArrayEquals("orig-a".encodeToByteArray(), store.originalCover("8", null, userInitiated = false))
        assertEquals(listOf(fixture.index, original, original), source.history)
    }

    @Test
    fun sparsePatchSkipsNewThumbnailAlreadySavedByVisibleRow() = runBlocking {
        val labels = listOf("a", "b", "c", "d", "e", "f")
        val old = Fixture(labels = labels)
        val patch = Fixture(labels = labels + listOf("x", "y"))
        val x = patch.rows.getValue("14").thumb
        val y = patch.rows.getValue("15").thumb
        val store = source.store(files)
        source.setCovers(1, old)
        store.updateCovers()
        source.setCovers(2, patch)
        // Hold whichever changed digest is first, independently of index iteration order.
        source.holdFirst = setOf(x, y)
        val update = async { store.prepareCoversChecked() }
        val held = try {
            withTimeout(5_000) {
                source.started.await()
                val first = source.history.last()
                val (id, other) = if (first == x) "15" to y else "14" to x
                val visible = store.image("jacket", id, false)
                assertArrayEquals(patch.objects.getValue(other.sha256), visible)
                assertArrayEquals(visible, files.looseImage(other, original = false))
                first
            }
        } finally {
            source.resume.complete(Unit)
        }
        update.await()
        assertEquals(if (held == x) listOf(patch.index, x, y) else listOf(patch.index, y, x), source.history)
        val installed = files.loadState().installed["jacket"]
        assertEquals(patch.index, installed?.index)
        assertEquals(old.index, installed?.base)
    }

    @Test
    fun patchWaitsForVisibleRowAtomicWriteAndAnotherWaiterCanCancel() = runBlocking {
        val old = Fixture(labels = listOf("a", "b", "c", "d"))
        val next = Fixture(labels = listOf("a", "b", "c", "d", "x", "x"))
        val thumb = next.rows.getValue("12").thumb
        source.setCovers(1, old)
        source.store(files).updateCovers()
        source.setCovers(2, next)
        val store = source.store(files)
        source.holdWrite = true
        val row = async { store.image("jacket", "12", false) }
        try {
            withTimeout(5_000) {
                source.started.await() // Transport finished, atomic write pending.
                val patch = async { store.prepareCoversChecked() }
                val alias = async { store.image("jacket", "13", false) }
                delay(100)
                alias.cancelAndJoin()
                assertTrue(alias.isCancelled)
                assertTrue(store.status().busy)
                assertFalse(files.file(thumb).exists())
                source.resume.complete(Unit)
                val visible = row.await()
                patch.await()
                assertEquals(listOf(next.index, thumb), source.history)
                assertArrayEquals("thumb-x".encodeToByteArray(), visible)
                assertArrayEquals(visible, files.looseImage(thumb, original = false))
                assertEquals(next.index, files.loadState().installed["jacket"]?.index)
            }
        } finally {
            source.resume.complete(Unit)
        }
    }

    @Test
    fun prepareRestoresCorruptSparseIndexWithoutRevivingBaseIds() = runBlocking {
        val old = Fixture()
        val patch = Fixture(labels = listOf("x", "d", "b", "c"))
        val store = source.store(files)
        source.setCovers(1, old)
        store.updateCovers()
        source.setCovers(2, patch)
        store.updateCovers()
        assertEquals(old.index, files.loadState().installed["jacket"]?.base)
        val corrupt = ByteArray(patch.index.bytes)
        files.file(patch.index).writeBytes(corrupt)

        val disconnected = Source().apply { offline = true }
        val offline = disconnected.store(files)
        expectDownloadFailure { offline.prepareCoversChecked() }
        assertNull(offline.image("jacket", "9", false))
        assertNull(offline.image("jacket", "12", false))

        val cold = source.store(files)
        // Repeat in the same store to catch a memory hit hiding later disk damage.
        repeat(2) {
            files.file(patch.index).writeBytes(corrupt)
            source.setCovers(2, patch)
            val before = CatalogAssetChanges.revision.value
            cold.prepareCoversChecked()
            assertEquals(listOf(patch.index), source.history)
            assertTrue(CatalogAssetChanges.revision.value > before)
            assertNotNull(files.localIndex(patch.index, "jacket"))
        }
        val restored = disconnected.store(files)
        assertArrayEquals("thumb-x".encodeToByteArray(), restored.image("jacket", "8", false))
        assertArrayEquals("thumb-d".encodeToByteArray(), restored.image("jacket", "9", false))
        assertNull(restored.image("jacket", "12", false))
    }

    @Test
    fun brokenPackDoesNotFanOutOrPublishAndDiskDamageIsRepaired() = runBlocking {
        val old = Fixture()
        val next = Fixture(labels = List(80) { "new-$it" })
        val store = source.store(files)
        source.setCovers(7, old)
        store.updateCovers()
        // Omit the other region so no successful publication can advance the version.
        source.set(8, next, unavailable = setOf(next.pack))
        try {
            store.updateCovers()
            fail("Expected missing pack")
        } catch (_: IOException) {}
        assertEquals(listOf(next.index, next.pack), source.history)
        val reopened = source.store(files)
        assertEquals(7L, reopened.revision())
        val prior = reopened.image("jacket", "8", false)
        assertArrayEquals("thumb-a".encodeToByteArray(), prior)
        files.file(old.pack).writeBytes(ByteArray(old.pack.bytes))
        files.file(old.index).writeText("broken")
        source.setCovers(7, old)
        reopened.repair()
        assertEquals(listOf(old.index, old.pack), source.history)
        assertArrayEquals(prior, reopened.image("jacket", "8", false))
    }

    @Test
    fun rejectsWrongMemberDigestOffsetAndTruncatedPack() {
        for (offset in listOf(-1, Int.MAX_VALUE)) {
            val fixture = Fixture(firstOffset = offset)
            assertThrows(IllegalArgumentException::class.java) {
                CatalogAssetIndex.decode(fixture.objects.getValue(fixture.index.sha256), fixture.index, "jacket")
            }
        }
        val fixture = Fixture(firstOffset = 0)
        val bytes = fixture.objects.getValue(fixture.index.sha256)
        assertThrows(IllegalArgumentException::class.java) { CatalogAssetIndex.decode(bytes, fixture.index, "plate") }
        val index = CatalogAssetIndex.decode(bytes, fixture.index, "jacket")
        val pack = fixture.objects.getValue(fixture.pack.sha256)
        assertThrows(IllegalArgumentException::class.java) { index.verify(pack) }
        assertThrows(IllegalArgumentException::class.java) { index.verify(pack.copyOf(pack.size - 1)) }
    }

    @Test
    fun failedRepairKeepsTheOnlyVerifiedCopyOfASingle() = runBlocking {
        val jacket = Fixture()
        val other = Fixture("overseas", listOf("e"))
        val store = source.store(files)
        source.set(1, jacket, other)
        store.updateCovers()
        files.file(jacket.pack).writeBytes(ByteArray(jacket.pack.bytes))
        source.set(1, jacket, other, unavailable = setOf(jacket.pack))
        val single = store.image("jacket", "8", false)
        assertArrayEquals("thumb-a".encodeToByteArray(), single)
        try {
            store.repair()
            fail("Expected missing pack")
        } catch (_: IOException) {}
        assertEquals(listOf(jacket.rows.getValue("8").thumb, jacket.pack), source.history)
        val partial = store.status()
        assertEquals(3, partial.ready) // Two ids share the one loose digest, plus one overseas item.
        assertEquals(6, partial.total)
        source.offline = true
        val cold = source.store(files)
        assertEquals(3, cold.status().ready)
        assertArrayEquals(single, cold.image("jacket", "8", false))
        assertNull(cold.image("jacket", "9", false))
    }

    @Test
    fun manualRepairCanReplaceAnUnavailablePatchWithOnePack() = runBlocking {
        val old = Fixture()
        val patch = Fixture(labels = listOf("x", "b", "c", "d", "x"))
        val changed = patch.rows.getValue("8").thumb
        val store = source.store(files)
        source.setCovers(1, old)
        store.updateCovers()
        source.setCovers(2, patch, unavailable = setOf(changed))
        expectDownloadFailure { store.prepareCoversChecked() }
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
        store.repair()
        assertArrayEquals("thumb-x".encodeToByteArray(), store.image("jacket", "8", false))
        assertEquals(listOf(patch.index, changed, changed, patch.pack), source.history)
    }

    @Test
    fun lateOriginalCannotRepublishAnOlderManifest() = runBlocking {
        val old = Fixture()
        val new = Fixture(hd = "2")
        val store = source.store(files)
        source.setCovers(1, old)
        source.hold = old.rows.getValue("8").original
        val row = async { store.image("jacket", "8", true) }
        try {
            withTimeout(5_000) { source.started.await() }
            source.setCovers(2, new)
            store.updateCovers()
        } finally {
            source.resume.complete(Unit)
        }
        assertNull(row.await())
        assertEquals(0L, store.status().originalBytes)
        val cold = source.store(files)
        assertEquals(2L, cold.revision())
        assertArrayEquals("orig-a2".encodeToByteArray(), cold.image("jacket", "8", true))
    }

    @Test
    fun singleCompletesWhilePackIsHeldAndSurvivesFailedInstall() = runBlocking {
        val fixture = Fixture()
        source.set(9, fixture, unavailable = setOf(fixture.pack))
        val store = source.store(files)
        source.hold = fixture.pack
        val prepare = async { expectDownloadFailure { store.prepareCoversChecked() } }
        try {
            withTimeout(5_000) {
                source.started.await()
                val manual = async { expectDownloadFailure { store.updateCovers() } }
                assertTrue(store.status().busy)
                assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
                source.resume.complete(Unit)
                prepare.await()
                manual.await()
            }
        } finally {
            source.resume.complete(Unit)
        }
        assertEquals(listOf(false, true), source.checks)
        source.offline = true
        val cold = source.store(files)
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("jacket", "8", false))
        assertEquals(2, cold.status().ready)
        assertFalse(cold.status().busy)
    }

    @Test
    fun partialIndexDoesNotHideOrDelayInstalledImages() = runBlocking {
        val old = Fixture()
        val next = Fixture(labels = listOf("w", "x", "y", "z"))
        val held = next.rows.getValue("9").thumb
        val store = source.store(files)
        source.setCovers(1, old)
        store.updateCovers()
        source.setCovers(2, next, unavailable = setOf(next.pack, held))
        expectDownloadFailure { store.prepareCoversChecked() }
        assertArrayEquals("orig-w".encodeToByteArray(), store.image("jacket", "8", true))
        source.hold = held
        try {
            withTimeout(5_000) {
                assertArrayEquals("thumb-b".encodeToByteArray(), store.image("jacket", "9", false))
                source.started.await()
            }
        } finally {
            source.resume.complete(Unit)
        }
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "12", false))
    }

    @Test
    fun offlineSinglesSurviveOneIndexRotationPerVariantAndClear() = runBlocking {
        checkOfflineSingles("icon")
    }

    @Test
    fun offlineCoverCountsAcrossIndexRotation() = runBlocking {
        checkOfflineSingles("jacket")
    }

    private suspend fun checkOfflineSingles(kind: String) {
        val old = Fixture(kind, listOf("unused", "old", "replace", "shared", "none", "retired"))
        val new = Fixture(kind, listOf("fresh", "next", "fresh", "shared", "absent"))
        source.set(1, old)
        val first = source.store(files)
        for (id in listOf("9", "10", "11", "13")) first.image(kind, id, false)
        first.image(kind, "9", true)
        first.image(kind, "10", true)

        source.set(2, new)
        val fresh = source.store(files).image(kind, "8", false)
        assertArrayEquals("thumb-fresh".encodeToByteArray(), fresh)
        val thumb = new.rows.getValue("8").thumb
        assertEquals(listOf(new.index, thumb), source.history)
        source.offline = true
        val offline = source.store(files)
        val status = offline.status()
        assertEquals(if (kind == "jacket") 4 else 0, status.ready) // Shared IDs count once, retired IDs do not count.
        assertEquals(if (kind == "jacket") 5 else 0, status.total)
        assertEquals(("orig-old".length + "orig-replace".length).toLong(), status.originalBytes)
        val oldThumb = offline.image(kind, "9", false)
        assertArrayEquals("thumb-old".encodeToByteArray(), oldThumb)
        assertArrayEquals("orig-old".encodeToByteArray(), offline.image(kind, "9", true))
        // A current digest shared with ID 8 beats the old file, independently of its original.
        assertArrayEquals(fresh, offline.image(kind, "10", false))
        assertArrayEquals("orig-replace".encodeToByteArray(), offline.image(kind, "10", true))

        offline.clearOriginals()
        val cold = source.store(files)
        val cleared = cold.status()
        assertNull(cold.image(kind, "9", true))
        assertArrayEquals(oldThumb, cold.image(kind, "9", false))
        assertEquals(0L, cleared.originalBytes)
        assertEquals(status.thumbnailBytes, cleared.thumbnailBytes)
        assertEquals(status.ready, cleared.ready)

        files.file(thumb).writeBytes(ByteArray(thumb.bytes))
        assertArrayEquals("thumb-replace".encodeToByteArray(), cold.image(kind, "10", false))
    }

    @Test
    fun singleHistoryIsBoundedAndYieldsToACompleteInstallation() = runBlocking {
        val pack = Fixture("jacket", listOf("p0", "p1", "p2"))
        val first = Fixture("jacket", listOf("a0", "a1", "a2", "a1"))
        val prior = Fixture("jacket", listOf("b0", "b1", "b2", "b3", "b1"))
        val current = Fixture("jacket", listOf("c0", "c1", "c2", "c3", "c4", "c0"))
        source.setCovers(1, pack)
        source.store(files).updateCovers()
        for ((i, fixture) in listOf(first, prior, current).withIndex()) {
            source.setCovers(i + 2L, fixture)
            assertNotNull(source.store(files).image("jacket", (i + 11).toString(), false))
        }

        assertFalse(files.file(first.index).exists())
        assertFalse(files.file(first.rows.getValue("11").thumb).exists())
        assertTrue(files.file(prior.index).exists())
        assertTrue(files.file(pack.pack).exists())
        val cold = source.store(files)
        assertArrayEquals("thumb-c0".encodeToByteArray(), cold.image("jacket", "8", false))
        assertArrayEquals("thumb-b1".encodeToByteArray(), cold.image("jacket", "9", false))
        assertArrayEquals("thumb-p2".encodeToByteArray(), cold.image("jacket", "10", false))
        val partial = cold.status()
        assertEquals(6, partial.ready)
        assertEquals(7, partial.total)

        cold.updateCovers()
        assertFalse(files.file(pack.pack).exists())
        assertFalse(files.file(prior.index).exists())
        assertFalse(files.file(prior.rows.getValue("12").thumb).exists())
        assertFalse(files.file(current.rows.getValue("13").thumb).exists())
        source.offline = true
        assertArrayEquals("thumb-c1".encodeToByteArray(), source.store(files).image("jacket", "9", false))
    }

    @Test
    fun singlesShareOneOriginalBudgetAndOversizeResponsesDoNotRotatePins() = runBlocking {
        val old = Fixture("icon", listOf("a"))
        val current = Fixture("icon", listOf("b", "12345"))
        val next = Fixture("icon", listOf("c", "d", "oversize"))
        source.set(1, old)
        val store = source.store(files, limit = 10)
        store.image("icon", "8", false)
        store.image("icon", "8", true)
        source.set(2, current)
        source.store(files, limit = 10).image("icon", "9", true)
        source.set(3, next)
        val transient = source.store(files, limit = 10).image("icon", "10", true)
        assertArrayEquals("orig-oversize".encodeToByteArray(), transient)
        source.offline = true
        val cold = source.store(files, limit = 10)
        assertEquals(2L, cold.revision())
        assertEquals(10L, cold.status().originalBytes)
        assertNull(cold.image("icon", "8", true))
        assertArrayEquals("orig-12345".encodeToByteArray(), cold.image("icon", "9", true))
        assertArrayEquals("thumb-a".encodeToByteArray(), cold.image("icon", "8", false))
    }

    @Test
    fun deferredCleanupUsesTheVerifiedInstallAfterLastReaderFinishes() = runBlocking {
        val fixture = Fixture()
        val thumb = fixture.rows.getValue("8").thumb
        val store = source.store(files)
        source.setCovers(1, fixture)
        source.hold = thumb
        val reader = async { store.image("jacket", "8", false) }
        try {
            withTimeout(5_000) { source.started.await() }
            store.updateCovers()
        } finally {
            source.resume.complete(Unit)
        }
        assertArrayEquals("thumb-a".encodeToByteArray(), reader.await())
        assertFalse(files.file(thumb).exists())
        assertTrue(files.file(fixture.pack).exists())
    }

    @Test
    fun changesObserveIndexInstallAndSameVersionRepairWithoutPerRowEvents() = runBlocking {
        val fixture = Fixture()
        val store = source.store(files)
        source.setCovers(42, fixture)
        val initial = CatalogAssetChanges.revision.value
        store.image("jacket", "8", false)
        val indexed = CatalogAssetChanges.revision.value
        assertTrue(indexed > initial)
        store.image("jacket", "9", true)
        assertEquals(indexed, CatalogAssetChanges.revision.value)
        store.updateCovers()
        val installed = CatalogAssetChanges.revision.value
        assertTrue(installed > indexed)
        files.file(fixture.pack).writeBytes(ByteArray(fixture.pack.bytes))
        store.repair()
        assertTrue(CatalogAssetChanges.revision.value > installed)
        assertEquals(42L, store.revision())
        assertEquals(6, store.status().ready)
    }

    @Test
    fun coverAndIconRevisionsAreIndependent() = runBlocking {
        val jacket = Fixture()
        val icon = Fixture("icon", listOf("avatar"))
        val overseas = Fixture("overseas", listOf("foreign"))
        val changes = CatalogAssetChanges
        val covers = changes.coverRevision.value
        val icons = changes.iconRevision.value
        val store = source.store(files)
        source.set(1, jacket, icon, overseas)
        store.prepareCoversChecked()
        assertEquals(covers + 2, changes.coverRevision.value)
        assertEquals(icons, changes.iconRevision.value)
        store.image("icon", "8", false)
        assertEquals(covers + 2, changes.coverRevision.value)
        assertEquals(icons + 1, changes.iconRevision.value)
        store.image("overseas", "JP-0.png", false)
        assertEquals(covers + 2, changes.coverRevision.value)
        assertEquals(icons + 1, changes.iconRevision.value)

        // Repair visits both healthy cover packs and the cached icon.
        val thumb = icon.rows.getValue("8").thumb
        files.file(thumb).writeBytes(ByteArray(thumb.bytes))
        store.repair()
        assertEquals(covers + 2, changes.coverRevision.value)
        assertEquals(icons + 2, changes.iconRevision.value)

        store.updateCovers()
        val before = changes.coverRevision.value
        val iconBefore = changes.iconRevision.value
        val global = changes.revision.value
        val replacement = Fixture("icon", listOf("replacement", "second"))
        source.set(2, jacket, replacement, overseas)
        store.updateCovers()
        assertEquals(iconBefore, changes.iconRevision.value)
        assertEquals(global, changes.revision.value)
        assertArrayEquals("thumb-second".encodeToByteArray(), store.image("icon", "9", false))
        assertEquals(before, changes.coverRevision.value)
        assertEquals(iconBefore + 1, changes.iconRevision.value)
        assertEquals(global + 1, changes.revision.value)
    }

    @Test
    fun coverPublicationDoesNotSwallowQueuedIconReplacements() = runBlocking {
        val changes = CatalogAssetChanges
        val covers = changes.coverRevision.value
        val icons = changes.iconRevision.value
        val global = changes.revision.value
        changes.queueReplacement(this, "icon")
        changes.queueReplacement(this, "icon")
        changes.queueReplacement(this, "jacket")
        changes.advance(setOf("jacket"))
        assertEquals(icons, changes.iconRevision.value)
        withTimeout(5_000) { changes.revision.first { it >= global + 2 } }
        assertEquals(covers + 1, changes.coverRevision.value)
        assertEquals(icons + 1, changes.iconRevision.value)
        assertEquals(global + 2, changes.revision.value)
    }

    @Test
    fun displayedFallbacksTriggerOneRefreshWhenThePublishedIndexIsUnchanged() = runBlocking {
        val old = Fixture("icon", listOf("unused", "old9", "old10"))
        val next = Fixture("icon", listOf("first", "new9", "new10", "new11"))
        source.set(1, old)
        val first = source.store(files)
        first.image("icon", "9", false)
        first.image("icon", "10", true)
        source.set(2, next)
        val store = source.store(files)
        store.image("icon", "8", false) // Publishes the new index.
        val before = CatalogAssetChanges.revision.value
        assertArrayEquals("thumb-old9".encodeToByteArray(), store.image("icon", "9", false))
        assertArrayEquals("orig-old10".encodeToByteArray(), store.image("icon", "10", true))
        withTimeout(5_000) { CatalogAssetChanges.revision.first { it > before } }
        assertArrayEquals("thumb-new9".encodeToByteArray(), store.image("icon", "9", false))
        assertArrayEquals("orig-new10".encodeToByteArray(), store.image("icon", "10", true))
        store.image("icon", "11", false) // First fetch, no replacement.
        delay(350)
        assertEquals(before + 1, CatalogAssetChanges.revision.value)
        assertEquals(2L, store.revision())
    }

    @Test
    fun repairVerifiesOnlyHeldSinglesAndReportsUnavailableCorruption() = runBlocking {
        val overseas = Fixture("overseas")
        val jacket = Fixture("jacket", listOf("alias", "alias", "full", "untouched", "healthy"))
        val thumb = jacket.rows.getValue("8").thumb
        val hd = jacket.rows.getValue("10").original
        source.set(7, overseas, jacket, unavailable = setOf(jacket.pack))
        val store = source.store(files)
        expectDownloadFailure { store.prepareCoversChecked() }
        store.image("jacket", "8", false)
        store.image("jacket", "10", true)
        store.image("jacket", "12", false)
        files.file(thumb).writeBytes(ByteArray(thumb.bytes))
        val damaged = store.status()
        assertEquals(6, damaged.ready) // Overseas pack and one healthy jacket, excluding both aliases.
        assertEquals(10, damaged.total)
        source.set(7, overseas, jacket, unavailable = setOf(thumb))
        try {
            store.repair()
            fail("Corrupt single is still unavailable")
        } catch (_: IOException) {}
        assertEquals(listOf(thumb), source.history)
        assertEquals(6, store.status().ready)

        files.file(hd, true).writeBytes(ByteArray(hd.bytes))
        files.file(jacket.index).writeText("broken")
        source.set(7, overseas, jacket)
        store.repair()
        assertEquals(3, source.history.size)
        assertEquals(setOf(jacket.index, thumb, hd), source.history.toSet())
        assertFalse(files.file(jacket.pack).exists())
        source.offline = true
        val cold = source.store(files)
        assertEquals(8, cold.status().ready)
        assertArrayEquals("thumb-alias".encodeToByteArray(), cold.image("jacket", "9", false))
        assertArrayEquals("orig-full".encodeToByteArray(), cold.image("jacket", "10", true))
        assertNull(cold.image("jacket", "11", false))
    }

    @Test
    fun repairRestoresOnlyHeldOriginalsUnderInstalledPack() = runBlocking {
        val jacket = Fixture()
        val damaged = jacket.rows.getValue("8").original
        val healthy = jacket.rows.getValue("9").original
        val store = source.store(files, limit = 12)
        source.setCovers(1, jacket)
        store.updateCovers()
        store.image("jacket", "8", true)
        store.image("jacket", "9", true)
        assertNull(files.loadState().singles["jacket"])
        files.file(damaged, true).writeBytes(ByteArray(damaged.bytes))

        source.setCovers(1, jacket, unavailable = setOf(damaged))
        try {
            store.repair()
            fail("Unavailable original must fail repair")
        } catch (_: IOException) {}
        assertEquals(listOf(damaged), source.history)
        assertArrayEquals("orig-b".encodeToByteArray(), files.looseImage(healthy, true))
        assertTrue(files.file(damaged, true).exists())

        source.setCovers(1, jacket)
        val before = CatalogAssetChanges.coverRevision.value
        store.repair()
        assertEquals(before + 1, CatalogAssetChanges.coverRevision.value)
        assertEquals(listOf(damaged), source.history) // IDs 8 and 12 share one digest.
        source.offline = true
        val cold = source.store(files, limit = 12)
        val status = cold.status()
        assertEquals(12L, status.originalBytes)
        assertEquals(6, status.ready)
        assertArrayEquals("orig-a".encodeToByteArray(), cold.image("jacket", "12", true))
        assertNull(cold.image("jacket", "10", true))
    }

    @Test
    fun repairDoesNotResurrectAnEvictedPackOriginal() = runBlocking {
        val jacket = Fixture()
        val damaged = jacket.rows.getValue("8").original
        val newer = jacket.rows.getValue("9").original
        val store = source.store(files, limit = 10)
        source.setCovers(1, jacket)
        store.updateCovers()
        store.image("jacket", "8", true)
        files.file(damaged, true).writeBytes(ByteArray(damaged.bytes))
        source.setCovers(1, jacket)
        source.hold = damaged
        val repair = async { store.repair() }
        val visible = try {
            withTimeout(5_000) {
                source.started.await()
                store.image("jacket", "9", true)
            }
        } finally {
            source.resume.complete(Unit)
        }
        repair.await()
        assertEquals(listOf(damaged, newer), source.history)
        assertArrayEquals("orig-b".encodeToByteArray(), visible)
        assertArrayEquals(visible, files.looseImage(newer, true))
        assertFalse(files.file(damaged, true).exists())
    }

    @Test
    fun repairIncludesFallbackSinglesAndRespectsConcurrentOriginalClear() = runBlocking {
        val old = Fixture("icon", listOf("unused", "prior"))
        val next = Fixture("icon", listOf("current", "replacement"))
        // Another resource still hosts these immutable objects. Its index is never installed.
        val shared = Fixture("plate", listOf("prior"))
        val item = old.rows.getValue("9")
        source.set(1, old)
        val first = source.store(files)
        first.image("icon", "9", false)
        first.image("icon", "9", true)
        source.set(2, next, shared)
        val store = source.store(files)
        store.image("icon", "8", false)
        files.file(item.thumb).writeBytes(ByteArray(item.thumb.bytes))
        files.file(item.original, true).writeBytes(ByteArray(item.original.bytes))

        source.set(2, next, shared)
        source.hold = item.original
        val repair = async { store.repair() }
        try {
            withTimeout(5_000) { source.started.await() }
            store.clearOriginals()
        } finally {
            source.resume.complete(Unit)
        }
        repair.await()
        assertEquals(listOf(item.thumb, item.original), source.history)
        source.offline = true
        val cold = source.store(files)
        assertEquals(0L, cold.status().originalBytes)
        assertArrayEquals("thumb-prior".encodeToByteArray(), cold.image("icon", "9", false))
        assertNull(cold.image("icon", "9", true))
    }

    @Test
    fun hdReplacementBudgetAndClearRejectLateWrite() = runBlocking {
        val old = Fixture()
        val new = Fixture(hd = "2")
        val store = source.store(files, limit = 10)
        source.setCovers(1, old)
        store.updateCovers()
        assertArrayEquals("orig-a".encodeToByteArray(), store.image("jacket", "8", true))
        source.setCovers(2, new)
        store.updateCovers()
        assertArrayEquals("orig-a2".encodeToByteArray(), store.image("jacket", "8", true))
        store.image("jacket", "9", true)
        assertTrue(store.status().originalBytes in 1L..10L)
        source.hold = new.rows.getValue("10").original
        val pending = async { store.image("jacket", "10", true) }
        try {
            withTimeout(5_000) { source.started.await() }
            store.clearOriginals()
        } finally {
            source.resume.complete(Unit)
        }
        pending.await()
        val cleared = store.status()
        assertEquals(0L, cleared.originalBytes)
        assertEquals(6, cleared.ready)
        source.offline = true
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
        assertNull(store.image("jacket", "8", true))
    }
}
