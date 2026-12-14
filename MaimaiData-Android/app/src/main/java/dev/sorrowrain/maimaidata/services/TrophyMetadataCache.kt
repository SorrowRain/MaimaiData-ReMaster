package dev.sorrowrain.maimaidata.services

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/// Trophy `name` / `color` metadata for one trophy id.
@Serializable
data class TrophyMetadata(
    val name: String,
    val color: String
)

/**
 * Thread-safe persistent cache of LXNS trophy metadata, keyed by trophy id.
 *
 * Trophy name/color are public catalog data that rarely changes, so they are
 * kept on disk (`cacheDir/trophy_metadata_cache.json`) instead of being
 * re-fetched on every B50 render. Reads are in-memory after launch; stores
 * update memory and persist atomically.
 */
class TrophyMetadataCache(private val file: File) {

    private val lock = ReentrantLock()
    private var entries: MutableMap<Int, TrophyMetadata> = mutableMapOf()

    init {
        loadFromDisk()
    }

    /// Cached metadata for `trophyId`, or `null` on a miss / non-positive id.
    fun metadata(trophyId: Int): TrophyMetadata? {
        if (trophyId <= 0) return null
        return lock.withLock { entries[trophyId] }
    }

    /**
     * Stores `name` / `color` for `trophyId` (trimmed) and persists the cache.
     * Blank names and non-positive ids are ignored so a failed fetch can
     * never overwrite a known-good entry with empty metadata.
     */
    fun store(name: String, color: String, trophyId: Int): Boolean {
        if (trophyId <= 0) return false
        val cleanedName = name.trim()
        if (cleanedName.isEmpty()) return false
        val cleanedColor = color.trim()
        lock.withLock {
            entries[trophyId] = TrophyMetadata(name = cleanedName, color = cleanedColor)
            persistLocked()
        }
        return true
    }

    /// Number of cached entries (diagnostics/tests).
    val count: Int
        get() = lock.withLock { entries.size }

    private fun loadFromDisk() {
        val data = try {
            if (!file.exists()) return
            file.readBytes()
        } catch (_: Exception) {
            return
        }
        val decoded = try {
            json.decodeFromString<Map<String, TrophyMetadata>>(String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            return
        }
        for ((key, metadata) in decoded) {
            val trophyId = key.toIntOrNull() ?: continue
            if (trophyId <= 0) continue
            if (metadata.name.trim().isEmpty()) continue
            entries[trophyId] = metadata
        }
    }

    /// Caller must hold `lock`.
    private fun persistLocked() {
        val snapshot = entries.mapKeys { (key, _) -> key.toString() }
        val data = try {
            json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        } catch (_: Exception) {
            return
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(file)) {
                file.writeBytes(data)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Persistence is best-effort; the in-memory entry still serves this session.
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var sharedInstance: TrophyMetadataCache? = null

        /// Process-wide cache backed by `cacheDir/trophy_metadata_cache.json`.
        fun shared(context: Context): TrophyMetadataCache {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: TrophyMetadataCache(
                    File(context.applicationContext.cacheDir, "trophy_metadata_cache.json")
                ).also { sharedInstance = it }
            }
        }
    }
}
