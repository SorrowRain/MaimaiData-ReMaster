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
    val previous: CatalogObject? = null,
    // An old full ZIP can supply a new subset, or the reverse after rollback.
    val baseSupplement: Boolean = false,
    val supplement: Boolean = false,
    val bindingExpiresAt: Long? = null
) {
    fun physical(index: CatalogAssetIndex?) = if (baseSupplement) index?.supplement?.subset else index

    val valid: Boolean get() = version > 0 && index.isValid && index.ext == "json" &&
        (base == null || base.isValid && base.ext == "json") &&
        (previous == null || base == null && previous.isValid && previous.ext == "json" && previous != index)
}

/** Signed references for single-image routing, never evidence that either ZIP is installed. */
@Serializable
internal data class CatalogCoverBinding(
    val jacket: CatalogObject, val overseas: CatalogObject, val expiresAt: Long?, val version: Long? = null
) {
    fun sameIndexes(other: CatalogCoverBinding?) = jacket == other?.jacket && overseas == other?.overseas

    companion object {
        fun from(release: CatalogRelease): CatalogCoverBinding? {
            val jacket = release.resources["jacket"] ?: return null
            val overseas = release.resources["overseas"] ?: return null
            return CatalogCoverBinding(jacket, overseas, release.expiresAt, release.configVersion)
        }
    }
}

@Serializable
internal data class CatalogAssetState(
    val installed: Map<String, CatalogAssetPin> = emptyMap(),
    // A single may become usable before a pack is ready. It cannot displace a full install.
    val singles: Map<String, CatalogAssetPin> = emptyMap(),
    // Preserve the denominator for unrequested groups when Settings is opened offline.
    val counts: Map<String, Int> = emptyMap(),
    val damagedPacks: Set<String> = emptySet(),
    // A first download can fail after validating the binding, before a ZIP is installed.
    val supplementTarget: CatalogObject? = null,
    val singleBinding: CatalogCoverBinding? = null
) {
    val version: Long
        get() = maxOf(installed.values.maxOfOrNull { it.version } ?: 0, singles.values.maxOfOrNull { it.version } ?: 0)
    fun pendingSupplement(release: CatalogRelease?): CatalogObject? {
        val target = supplementTarget ?: return null
        val jacket = installed["jacket"] ?: return null
        if (!target.isValid || target.ext != "json" || "overseas" in installed) return null
        if (release != null && (release.resources["jacket"] != jacket.index || release.resources["overseas"] != target))
            return null
        return target
    }

    fun coverBinding(): CatalogCoverBinding? {
        if (singleBinding?.version != null &&
            singleBinding.version >= maxOf(current("jacket")?.version ?: 0L, current("overseas")?.version ?: 0L))
            return singleBinding
        if ("overseas" in singles || ("jacket" in singles && singleBinding != null)) return singleBinding
        val jacket = installed["jacket"] ?: return null
        pendingSupplement(null)?.let { return CatalogCoverBinding(jacket.index, it, singleBinding?.expiresAt) }
        val overseas = installed["overseas"]?.takeIf { it.version == jacket.version } ?: return null
        return CatalogCoverBinding(jacket.index, overseas.index, overseas.bindingExpiresAt)
    }

    // The installed pair must be intact. Newer indexes are checked per image by the reader.
    fun sharedJacket(): CatalogAssetPin? {
        val overseas = installed["overseas"] ?: return null
        val jacket = installed["jacket"] ?: return null
        if (!overseas.supplement || jacket.version != overseas.version || jacket.supplement || jacket.baseSupplement) return null
        return jacket
    }

    fun current(kind: String) = singles[kind] ?: installed[kind]

    fun candidates(kind: String): List<CatalogObject> {
        val single = singles[kind]
        return listOfNotNull(single?.index, single?.previous, installed[kind]?.index)
    }
}

internal class CatalogAssetIndex private constructor(
    val kind: String, val pack: CatalogObject, val items: Map<String, Item>, val supplement: Supplement? = null
) {
    class Supplement(val jacketSha256: String, val shared: Map<String, String>, val subset: CatalogAssetIndex) {
        fun matches(ref: CatalogObject, jacket: CatalogAssetIndex) =
            jacket.kind == "jacket" && jacketSha256 == ref.sha256 && shared.values.all { it in jacket.items }
    }

    data class Item(val original: CatalogObject, val thumb: CatalogObject, val offset: Int) {
        fun sameArt(other: Item?) = other != null && thumb == other.thumb && original == other.original
    }

    val offsets = items.values.associate { it.thumb.sha256 to it.offset }

    fun shares(filename: String, jacketId: String, binding: CatalogCoverBinding) =
        supplement != null && supplement.jacketSha256 == binding.jacket.sha256 &&
            supplement.shared[filename] == jacketId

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
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val doc = assetJson.parseToJsonElement(text).jsonObject
            require(doc.integer("schemaVersion") == 1 && kind.isNotEmpty() && doc["kind"] == JsonPrimitive(kind))
            require(kind != "jacket" || unambiguous(text))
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
            // Optional metadata must not make the complete signed index unusable.
            val supplement = if (kind == "overseas" && "supplement" in doc) try {
                require(unambiguous(text))
                supplement(doc.getValue("supplement").jsonObject, items)
            } catch (_: Exception) { null } else null
            return CatalogAssetIndex(kind, pack, items, supplement)
        }

        private fun supplement(doc: JsonObject, items: Map<String, Item>): Supplement {
            require(doc.integer("schemaVersion") == 1)
            val jacket = doc.getValue("jacketSha256") as JsonPrimitive
            require(jacket.isString)
            val pack = doc.ref("pack")
            val offsets = doc.getValue("offsets").jsonObject
            val shared = doc.getValue("shared").jsonObject.mapValues { (id, value) ->
                require(id in items && id !in offsets && value is JsonPrimitive && value.isString)
                value.content
            }
            require(shared.isNotEmpty() && shared.values.toSet().size == shared.size)
            require(offsets.size + shared.size == items.size && (pack.count == null || pack.count == offsets.size))
            val rows = offsets.keys.associateWith { id ->
                val item = items.getValue(id)
                val offset = offsets.integer(id)
                require(offset in 0..pack.bytes - item.thumb.bytes)
                item.copy(offset = offset)
            }
            return Supplement(jacket.content, shared, CatalogAssetIndex("overseas", pack, rows))
        }

        // JsonObject coalesces duplicate keys. Scan already parsed JSON, decoding
        // escaped keys for comparison before opting into the extension.
        private fun unambiguous(text: String): Boolean {
            val keys = ArrayDeque<MutableSet<String>>()
            var i = 0
            while (i < text.length) {
                when (text[i++]) {
                    '{' -> keys.addLast(hashSetOf())
                    '}' -> keys.removeLast()
                    '"' -> {
                        val start = i
                        var escaped = false
                        while (text[i] != '"') {
                            if (text[i] == '\\') { escaped = true; i++ }
                            i++
                        }
                        val end = i++
                        while (i < text.length && text[i] <= ' ') i++
                        if (text.getOrNull(i) != ':') continue
                        val key = if (escaped) assetJson.decodeFromString<String>(text.substring(start - 1, end + 1))
                            else text.substring(start, end)
                        if (!keys.last().add(key)) return false
                    }
                }
            }
            return keys.isEmpty()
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

internal class CatalogAssetFiles(
    val directory: File, val originals: File, val observeVerification: () -> Unit = {}
) {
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
        state.copy(installed = installed, singles = singles, counts = state.counts.filterValues { it >= 0 })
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
    fun damagedSingles(
        partial: List<CatalogAssetIndex>, installed: List<CatalogAssetIndex>, covered: Map<String, CatalogAssetIndex>
    ): List<Pair<CatalogObject, Boolean>> {
        val present = inventory().files.keys.toMutableSet()
        val damaged = mutableListOf<Pair<CatalogObject, Boolean>>()
        fun check(ref: CatalogObject, original: Boolean) {
            if (!present.remove(file(ref, original))) return
            if (bytes(ref, original)?.let(ref::matches) != true) damaged.add(ref to original)
        }
        for (index in partial) {
            for (item in index.items.values) {
                if (covered[index.kind]?.offsets?.containsKey(item.thumb.sha256) != true) check(item.thumb, false)
                check(item.original, true)
            }
        }
        for (index in installed) {
            for (item in index.items.values) check(item.original, true)
        }
        return damaged
    }

    sealed interface Plan {
        data object UseFull : Plan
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
                observeVerification()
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

    fun present(pack: CatalogObject, damaged: Set<String>) =
        pack.sha256 !in damaged && file(pack).length() == pack.bytes.toLong()

    // The pin already verified all ZIP ranges. Sparse overlays live independently.
    fun available(target: CatalogAssetIndex, base: CatalogAssetIndex, damaged: Set<String>): Boolean {
        if (!present(base.pack, damaged)) return false
        return target.pack == base.pack || patchThumbnails(target, base).all { looseImage(it, false) != null }
    }

    fun patchThumbnails(index: CatalogAssetIndex, base: CatalogAssetIndex): List<CatalogObject> =
        index.items.values.map { it.thumb }.filter { it.sha256 !in base.offsets }.distinctBy { it.sha256 }

    private fun sparseOverlay(index: CatalogAssetIndex, base: CatalogAssetIndex): List<CatalogObject>? =
        patchThumbnails(index, base).takeIf { it.size <= maxOf(1, index.offsets.size / 4) }

    fun plan(index: CatalogAssetIndex, base: CatalogAssetIndex?): Plan {
        if (verifiedPack(index)) return Plan.UsePack
        if (base == null) return Plan.DownloadPack()
        if (base.pack.sha256 == index.pack.sha256 || !verifiedPack(base)) return Plan.DownloadPack(damaged = true)
        // Bound cumulative overlays as well as requests per refresh. Never fan out on a missing ZIP.
        val changed = sparseOverlay(index, base) ?: return Plan.DownloadPack()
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

    private fun legacyList(ref: CatalogObject) = File(directory, "unresolved-" + ref.sha256 + ".json")

    // Collectible installations are frozen. Only files already present when the
    // index disappeared can belong to that installation. Save those names before
    // staging new covers, and retire the list once the exact index is readable.
    fun legacyFiles(ref: CatalogObject): Set<String>? {
        val list = legacyList(ref)
        runCatching { assetJson.decodeFromString<Set<String>>(list.readText()) }.getOrNull()?.let { return it }
        val candidates = directory.list()?.filterNot { it.endsWith(".json") }?.toSet() ?: return null
        runCatching { writeBytesAtomically(list, assetJson.encodeToString(candidates).encodeToByteArray()) }
        return candidates
    }

    fun obsolete(
        state: CatalogAssetState, indexes: Map<CatalogObject, CatalogAssetIndex>,
        active: Set<CatalogObject>, verified: Map<String, CatalogAssetPin>, targets: Map<String, CatalogObject>
    ): List<File> {
        val keep = hashSetOf(stateFile)
        val legacy = mutableSetOf<String>()
        var keepOriginals = false
        var keepThumbnails = false
        fun protect(ref: CatalogObject): Boolean {
            val list = legacyList(ref)
            if (list in keep) return true
            legacy.addAll(legacyFiles(ref) ?: return false)
            keep.add(list)
            return true
        }
        for (ref in active) if (ref.isValid && ref.ext == "json") keep.add(file(ref))
        // A failed pair has no installation pins for its replacement. Derive the
        // bounded retry set from just the current signed indexes, even after restart.
        // plan() revalidates every file before it can participate in a publication.
        val jacket = targets["jacket"]
        if (state.sharedJacket() != null && jacket != null) {
            val domestic = indexes[jacket] ?: localIndex(jacket, "jacket")
            for (kind in listOf("jacket", "overseas")) {
                val ref = targets[kind] ?: continue
                val pin = state.installed[kind] ?: continue
                if (pin.index == ref && (pin.base == ref || verified[kind] == pin)) continue
                val base = pin.physical(pin.base?.let { indexes[it] }) ?: continue
                val full = indexes[ref] ?: localIndex(ref, kind) ?: continue
                if (full.kind != kind) continue
                val target = full.supplement?.takeIf { domestic != null && it.matches(jacket, domestic) }?.subset ?: full
                keep.add(file(target.pack))
                for (thumb in sparseOverlay(target, base).orEmpty()) keep.add(file(thumb))
            }
        }
        for ((kind, pin) in state.installed.toList() + state.singles.toList()) {
            val base = pin.base?.let {
                val previous = pin.physical(indexes[it])?.takeIf { old -> old.kind == kind }
                keep.add(file(it))
                if (previous != null) keep.add(file(previous.pack))
                else if (kind == "jacket" || kind == "overseas" || !protect(it)) return emptyList()
                previous
            }
            val covered = verified[kind] == pin && base != null && base.pack.sha256 !in state.damagedPacks
            for (ref in listOfNotNull(pin.index, pin.previous)) {
                keep.add(file(ref))
                val index = indexes[ref]?.takeIf { it.kind == kind }
                if (index == null) {
                    keepOriginals = true
                    if (pin.base == null || kind == "jacket" || kind == "overseas") keepThumbnails = true
                    else if (!protect(ref)) return emptyList()
                    continue
                }
                for (item in index.items.values) {
                    // A loose file may be the only usable copy after pack damage.
                    if (!covered || base?.offsets?.containsKey(item.thumb.sha256) != true) keep.add(file(item.thumb))
                    keep.add(file(item.original, true))
                }
            }
        }
        return inventory().files.keys.filter { candidate ->
            when {
                candidate in keep || candidate.name in legacy -> false
                candidate.parentFile == originals -> !keepOriginals
                else -> !keepThumbnails || candidate.extension == "zip" || candidate.extension == "json"
            }
        }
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
