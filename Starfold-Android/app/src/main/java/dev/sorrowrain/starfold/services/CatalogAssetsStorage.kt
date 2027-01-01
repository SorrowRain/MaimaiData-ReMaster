package dev.sorrowrain.starfold.services

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.toByteString

private val assetJson = Json { ignoreUnknownKeys = true }

/** The current index and the index which supplies ZIP offsets need not be the same. */
@Serializable
internal data class CatalogAssetPin(
    val version: Long,
    val index: CatalogObject,
    val base: CatalogObject? = null,
    // Partial installs keep one previous index, never a chain of older pins.
    val previous: CatalogObject? = null
) {
    val valid: Boolean get() = version > 0 && index.isValid && index.ext == "json" &&
        (base == null || base.isValid && base.ext == "json") &&
        (previous == null || base == null && previous.isValid && previous.ext == "json" && previous != index)
}

@Serializable
internal data class CatalogAssetState(
    val installed: Map<String, CatalogAssetPin> = emptyMap(),
    // A single may become usable before a pack is ready. It cannot displace a full install.
    val singles: Map<String, CatalogAssetPin> = emptyMap(),
    // Preserve the denominator for unrequested groups when Settings is opened offline.
    val counts: Map<String, Int> = emptyMap(),
    val damagedPacks: Set<String> = emptySet()
) {
    val version: Long
        get() = maxOf(installed.values.maxOfOrNull { it.version } ?: 0, singles.values.maxOfOrNull { it.version } ?: 0)
    fun current(kind: String) = singles[kind] ?: installed[kind]

    fun candidates(kind: String): List<CatalogObject> {
        val single = singles[kind]
        return listOfNotNull(single?.index, single?.previous, installed[kind]?.index)
    }
}

internal class CatalogAssetIndex private constructor(
    val kind: String, val pack: CatalogObject, val items: Map<String, Item>
) {
    data class Item(val original: CatalogObject, val thumb: CatalogObject, val offset: Int)

    val offsets = items.values.associate { it.thumb.sha256 to it.offset }

    companion object {
        private fun JsonObject.integer(name: String): Int {
            val field = this[name] as? JsonPrimitive
            require(field != null && !field.isString)
            return field.content.toInt()
        }

        private fun JsonObject.ref(name: String): CatalogObject {
            val json = getValue(name).jsonObject
            json.integer("bytes")
            if ("count" in json) json.integer("count")
            val ref = assetJson.decodeFromJsonElement<CatalogObject>(json)
            require(ref.isValid && when (name) {
                "pack" -> ref.ext == "zip"
                else -> ref.ext == "png" || ref.ext == "jpg" || ref.ext == "webp"
            })
            return ref
        }

        fun decode(bytes: ByteArray, ref: CatalogObject, kind: String): CatalogAssetIndex {
            require(ref.isValid && ref.ext == "json" && ref.matches(bytes))
            val doc = assetJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            require(doc.integer("schemaVersion") == 1 && kind.isNotEmpty() && doc["kind"] == JsonPrimitive(kind))
            val pack = doc.ref("pack")
            val raw = doc.getValue("items").jsonObject
            require(raw.isNotEmpty() && (ref.count == null || raw.size == ref.count))
            val items = raw.mapValues { (id, value) ->
                require(id.isNotEmpty() && (kind == "overseas" ||
                    id.all { it in '0'..'9' } && (id == "0" || !id.startsWith('0'))))
                val row = value.jsonObject
                val thumb = row.ref("thumb")
                val offset = row.integer("offset")
                require(offset in 0..pack.bytes - thumb.bytes)
                Item(row.ref("original"), thumb, offset)
            }
            return CatalogAssetIndex(kind, pack, items)
        }
    }

    /** ZIP_STORED. No member name or upstream id is ever interpreted as a path. */
    fun verify(bytes: ByteArray) {
        require(pack.matches(bytes))
        val digest = MessageDigest.getInstance("SHA-256")
        for (item in items.values) {
            digest.update(bytes, item.offset, item.thumb.bytes)
            require(digest.digest().toByteString().hex() == item.thumb.sha256)
        }
    }
}

internal class CatalogAssetFiles(val directory: File, val originals: File) {
    private val stateFile = File(directory, "installed.json")

    fun file(ref: CatalogObject, original: Boolean = false): File =
        File(if (original) originals else directory, ref.sha256 + "." + ref.ext)

    fun loadState(): CatalogAssetState = try {
        require(stateFile.length() in 1..1_048_576L)
        val state = assetJson.decodeFromString<CatalogAssetState>(stateFile.readText(Charsets.UTF_8))
        val installed = state.installed.filterValues { it.valid && it.base != null }
        val singles = state.singles.filter { (kind, pin) ->
            pin.valid && pin.base == null && pin.version > (installed[kind]?.version ?: 0L)
        }
        CatalogAssetState(installed, singles, state.counts.filterValues { it >= 0 }, state.damagedPacks)
    } catch (_: Exception) {
        CatalogAssetState()
    }

    fun save(state: CatalogAssetState) =
        writeBytesAtomically(stateFile, assetJson.encodeToString(state).encodeToByteArray())

    fun localIndex(ref: CatalogObject, kind: String): CatalogAssetIndex? {
        val data = bytes(ref) ?: return null
        return try {
            CatalogAssetIndex.decode(data, ref, kind)
        } catch (_: Exception) {
            null
        }
    }

    private fun bytes(ref: CatalogObject, original: Boolean = false): ByteArray? {
        if (!ref.isValid) return null
        val file = file(ref, original)
        if (file.length() != ref.bytes.toLong()) return null
        return try { file.readBytes() } catch (_: IOException) { null }
    }

    fun packedImage(ref: CatalogObject, pack: CatalogObject, offset: Int): ByteArray? {
        if (offset !in 0..pack.bytes - ref.bytes) return null
        return try {
            RandomAccessFile(file(pack), "r").use {
                it.seek(offset.toLong())
                val data = ByteArray(ref.bytes)
                it.readFully(data)
                data.takeIf(ref::matches)
            }
        } catch (_: IOException) {
            null
        }
    }

    fun looseImage(ref: CatalogObject, original: Boolean): ByteArray? {
        val data = bytes(ref, original)?.takeIf(ref::matches) ?: return null
        if (original) file(ref, true).setLastModified(System.currentTimeMillis())
        return data
    }

    /** Packs cover thumbnails only. Check existing originals without touching their LRU timestamps. */
    fun damagedSingles(partial: List<CatalogAssetIndex>, installed: List<CatalogAssetIndex>): List<Pair<CatalogObject, Boolean>> {
        val present = inventory().files.keys.toMutableSet()
        val damaged = mutableListOf<Pair<CatalogObject, Boolean>>()
        fun check(ref: CatalogObject, original: Boolean) {
            if (!present.remove(file(ref, original))) return
            if (bytes(ref, original)?.let(ref::matches) != true) damaged.add(ref to original)
        }
        for (index in partial) {
            for (item in index.items.values) {
                check(item.thumb, false)
                check(item.original, true)
            }
        }
        for (index in installed) {
            for (item in index.items.values) check(item.original, true)
        }
        return damaged
    }

    sealed interface Plan {
        data object UsePack : Plan
        data class Patch(val missing: List<CatalogObject>) : Plan
        data class DownloadPack(val damaged: Boolean = false) : Plan
    }

    // Verify an existing pack without allocating another whole archive in the app heap.
    fun verifiedPack(index: CatalogAssetIndex): Boolean {
        val file = file(index.pack)
        if (file.length() != index.pack.bytes.toLong()) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { input ->
                val buffer = ByteArray(64 * 1024)
                fun hash(length: Int): String {
                    var remaining = length
                    while (remaining > 0) {
                        val size = minOf(buffer.size, remaining)
                        input.readFully(buffer, 0, size)
                        digest.update(buffer, 0, size)
                        remaining -= size
                    }
                    return digest.digest().toByteString().hex()
                }
                if (hash(index.pack.bytes) != index.pack.sha256) return false
                for (item in index.items.values) {
                    input.seek(item.offset.toLong())
                    if (hash(item.thumb.bytes) != item.thumb.sha256) return false
                }
                true
            }
        } catch (_: IOException) {
            false
        }
    }

    fun patchThumbnails(index: CatalogAssetIndex, base: CatalogAssetIndex): List<CatalogObject> =
        index.items.values.map { it.thumb }.filter { it.sha256 !in base.offsets }.distinctBy { it.sha256 }

    fun plan(index: CatalogAssetIndex, base: CatalogAssetIndex?): Plan {
        if (verifiedPack(index)) return Plan.UsePack
        if (base == null) return Plan.DownloadPack()
        if (base.pack.sha256 == index.pack.sha256 || !verifiedPack(base)) return Plan.DownloadPack(damaged = true)
        val changed = patchThumbnails(index, base)
        // Bound cumulative overlays as well as requests per refresh. Never fan out on a missing ZIP.
        if (changed.size > maxOf(1, index.offsets.size / 4)) return Plan.DownloadPack()
        val missing = changed.filter { looseImage(it, original = false) == null }
        if (missing.size > 32 || missing.sumOf { it.bytes.toLong() } >= index.pack.bytes) return Plan.DownloadPack()
        return Plan.Patch(missing)
    }

    data class Inventory(val files: Map<File, Long>, val thumbnailBytes: Long, val originalBytes: Long)

    fun inventory(verifyLoose: Boolean = false): Inventory {
        fun sizes(dir: File) = dir.listFiles().orEmpty().filter { it.isFile }.associateWith { it.length() }
        val thumbs = sizes(directory)
        val hd = sizes(originals)
        val usable = if (!verifyLoose) thumbs else thumbs.filter { (file, size) ->
            when (file.extension) {
                "jpg", "png", "webp" -> size <= Int.MAX_VALUE &&
                    looseImage(CatalogObject(file.nameWithoutExtension, size.toInt(), file.extension), false) != null
                else -> true
            }
        }
        return Inventory(usable + hd, thumbs.values.sum(), hd.values.sum())
    }

    /** A missing index means we cannot prove that any previous file is obsolete. */
    fun obsolete(
        state: CatalogAssetState, indexes: Map<CatalogObject, CatalogAssetIndex>,
        active: Set<CatalogObject>, verified: Map<String, CatalogAssetPin>
    ): List<File> {
        val keep = hashSetOf(stateFile)
        for (ref in active) if (ref.isValid && ref.ext == "json") keep.add(file(ref))
        for ((kind, pin) in state.installed.toList() + state.singles.toList()) {
            val base = pin.base?.let {
                val previous = indexes[it]?.takeIf { old -> old.kind == kind } ?: return emptyList()
                keep.add(file(it))
                keep.add(file(previous.pack))
                previous
            }
            val covered = verified[kind] == pin && base != null && base.pack.sha256 !in state.damagedPacks
            for (ref in listOfNotNull(pin.index, pin.previous)) {
                val index = indexes[ref]?.takeIf { it.kind == kind } ?: return emptyList()
                keep.add(file(ref))
                for (item in index.items.values) {
                    // A loose file may be the only usable copy after pack damage.
                    if (!covered || base?.offsets?.containsKey(item.thumb.sha256) != true) keep.add(file(item.thumb))
                    keep.add(file(item.original, true))
                }
            }
        }
        return inventory().files.keys.filterNot(keep::contains)
    }

    fun trimOriginals(limit: Long, newest: File): Long {
        val files = originals.listFiles().orEmpty().filter { it.isFile }
        var total = files.sumOf { it.length() }
        if (total > limit) {
            for (file in files.sortedBy { it.lastModified() }) {
                if (total <= limit * 8 / 10) break
                if (file == newest) continue
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
        return total
    }
}
