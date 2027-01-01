package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.CatalogAssetFiles
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CatalogAssetIndex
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
        firstOffset: Int? = null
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
                writeBytesAtomically(file, bytes)
            },
            release = { force ->
                checks.add(force)
                if (offline) throw IOException("Offline")
                CatalogRelease(version, emptyMap(), groups.associate { it.kind to it.index })
            },
            fetch = { ref, cache ->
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
    fun cancelledPreparationStopsBeforeTheNextRegion() = runBlocking {
        val jacket = Fixture()
        val overseas = Fixture("overseas", listOf("foreign"))
        val store = CatalogAssetStore(files, release = { force ->
            assertFalse(force)
            CatalogRelease(1, emptyMap(), mapOf("jacket" to jacket.index, "overseas" to overseas.index))
        }, fetch = { ref, _ ->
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
    fun cancelledReaderDoesNotThrottleImmediateRetry() = runBlocking {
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
        assertFalse(files.file(thumb).exists())
        assertArrayEquals("thumb-a".encodeToByteArray(), store.image("jacket", "8", false))
        assertEquals(listOf(fixture.index, thumb, thumb), source.history)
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
