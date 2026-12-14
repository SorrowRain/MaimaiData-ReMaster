package dev.sorrowrain.maimaidata.models

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/// Course (段位认定) category: ordinary dani grades vs. true/shin grades.
@Serializable
enum class CourseCategory {
    @SerialName("normal") NORMAL,
    @SerialName("shin") SHIN
}

/// A single fixed track inside a course, in machine order (Track 1→4).
@Serializable
data class CourseTrack(
    val songId: Int,
    val title: String,
    /// Chart difficulty index: `0`=Basic / `1`=Advanced / `2`=Expert /
    /// `3`=Master / `4`=Re:MASTER (aligned with `DifficultyType.rawValue`).
    val difficulty: Int
) {
    val id: String get() = "${songId}_$difficulty"
}

/// One dani course (初段 … 里皆传) with its LIFE gauge rules and fixed tracks.
@Serializable
data class CourseSpec(
    /// Upstream course id, e.g. `601001` (初段) / `601112` (里皆传).
    val id: Int,
    /// Player-facing rank aligned with `Best50Renderer.coursePlateAssetName`:
    /// `1...10` = 初段～十段, `11...20` = 真初段～真十段, `21` = 真皆传, `22` = 里皆传.
    val courseRank: Int,
    val name: String,
    val category: CourseCategory,
    /// Bundled dani-plate WebP name (`b50_ui_dnm_daniplate_XX`).
    val plateAsset: String,
    /// Initial LIFE gauge value.
    val life: Int,
    /// LIFE recovered after clearing one track.
    val recover: Int,
    val greatDamage: Int,
    val goodDamage: Int,
    val missDamage: Int,
    /// Fixed tracks in machine order (Track 1→4).
    val tracks: List<CourseTrack>
) {
    val isShin: Boolean get() = category == CourseCategory.SHIN

    companion object {
        /**
         * Default-selected course id for a player who already holds
         * `currentCourseRank`: their next target grade
         * (`min(courseRank + 1, 22)`; already `22` stays on `22`).
         * Players without any course record (nil / `0`) default to 十段
         * (`courseRank == 10`) because most players aim for 十段 to unlock 真段位.
         */
        fun defaultSelectedId(currentCourseRank: Int?, courses: List<CourseSpec>): Int? {
            if (courses.isEmpty()) return null
            val targetRank: Int = if (currentCourseRank != null && currentCourseRank in 1..22) {
                minOf(currentCourseRank + 1, 22)
            } else {
                10
            }
            courses.firstOrNull { it.courseRank == targetRank }?.let { return it.id }
            courses.firstOrNull { it.courseRank == 10 }?.let { return it.id }
            return courses.first().id
        }

        /**
         * Default course when switching into a specific category:
         * prefers the player's next target if it lives in `category`;
         * otherwise `.normal` starts at 十段 (10) and `.shin` starts at 真初段 (11).
         */
        fun defaultSelectedId(
            category: CourseCategory,
            currentCourseRank: Int?,
            courses: List<CourseSpec>
        ): Int? {
            val inCategory = courses.filter { it.category == category }
            if (inCategory.isEmpty()) return null

            if (currentCourseRank != null && currentCourseRank in 1..22) {
                val nextRank = minOf(currentCourseRank + 1, 22)
                inCategory.firstOrNull { it.courseRank == nextRank }?.let { return it.id }
                inCategory.firstOrNull { it.courseRank == currentCourseRank }?.let { return it.id }
            }

            return when (category) {
                CourseCategory.NORMAL ->
                    inCategory.firstOrNull { it.courseRank == 10 }?.id ?: inCategory.last().id
                CourseCategory.SHIN ->
                    inCategory.firstOrNull { it.courseRank == 11 }?.id ?: inCategory.first().id
            }
        }
    }
}

/// The bundled 22-course catalog for 舞萌DX 2027 (Ver.CN1.60).
@Serializable
data class CourseCatalog(
    val version: String,
    val courses: List<CourseSpec>
) {
    val catalogId: String get() = version

    fun courses(category: CourseCategory): List<CourseSpec> =
        courses.filter { it.category == category }

    fun course(id: Int): CourseSpec? = courses.firstOrNull { it.id == id }

    fun courseByRank(courseRank: Int): CourseSpec? = courses.firstOrNull { it.courseRank == courseRank }

    companion object {
        val empty = CourseCatalog(version = "", courses = emptyList())
    }
}

/**
 * Loads the bundled `courses_cn_2027.json` catalog from Android `assets/`,
 * caching the decode in memory. Tests may decode from arbitrary bytes instead.
 */
object CourseCatalogLoader {
    const val RESOURCE_NAME = "courses_cn_2027"

    @Volatile
    private var cachedCatalog: CourseCatalog? = null

    /// Shared catalog from `assets/courses_cn_2027.json` (decoded once, then cached).
    /// Returns [CourseCatalog.empty] if the bundled resource is missing or undecodable.
    fun loadDefault(context: Context): CourseCatalog {
        cachedCatalog?.let { return it }
        val catalog = try {
            val bytes = context.applicationContext.assets.open("$RESOURCE_NAME.json").use { it.readBytes() }
            load(bytes)
        } catch (_: Exception) {
            CourseCatalog.empty
        }
        cachedCatalog = catalog
        return catalog
    }

    /// Decodes a catalog from raw JSON bytes (used by tests / previews).
    fun load(data: ByteArray): CourseCatalog =
        dev.sorrowrain.maimaidata.services.MaimaiAPI.json.decodeFromString(String(data, Charsets.UTF_8))

    /// Decodes a catalog from raw JSON text (used by tests / previews).
    fun load(text: String): CourseCatalog =
        dev.sorrowrain.maimaidata.services.MaimaiAPI.json.decodeFromString(text)
}
