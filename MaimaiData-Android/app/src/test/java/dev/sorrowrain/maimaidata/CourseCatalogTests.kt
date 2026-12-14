package dev.sorrowrain.maimaidata

import dev.sorrowrain.maimaidata.models.CourseCatalog
import dev.sorrowrain.maimaidata.models.CourseCatalogLoader
import dev.sorrowrain.maimaidata.models.CourseCategory
import dev.sorrowrain.maimaidata.models.CourseSpec
import dev.sorrowrain.maimaidata.models.CourseTrack
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.Best50Renderer
import dev.sorrowrain.maimaidata.services.MaimaiAPI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Offline catalog tests for the bundled 舞萌DX 2027 (Ver.CN1.60) course
 * table: 22 courses x 4 fixed tracks, dani-plate assets, LIFE gauge rules,
 * difficulty indices verified against the bundled seed catalog, and the
 * default-selected-course boundary behavior.
 */
class CourseCatalogTests {

    private fun resolveAssetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
            File("../app/src/main/assets/$name"),
            File("MaimaiData-Android/app/src/main/assets/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Unable to locate assets/$name from ${File(".").absolutePath}")
    }

    private fun loadCatalog(): CourseCatalog {
        val catalog = CourseCatalogLoader.load(resolveAssetFile("courses_cn_2027.json").readBytes())
        assertTrue("bundled courses_cn_2027.json must decode", catalog.courses.isNotEmpty())
        return catalog
    }

    private fun course(rank: Int, catalog: CourseCatalog): CourseSpec =
        catalog.courseByRank(rank) ?: error("courseRank $rank must exist")

    private fun track(songId: Int, course: CourseSpec): CourseTrack =
        course.tracks.firstOrNull { it.songId == songId }
            ?: error("${course.name} track $songId must exist")

    // MARK: - Structure

    @Test
    fun testCatalogDecodes22CoursesOf4Tracks() {
        val catalog = loadCatalog()
        assertEquals("舞萌DX 2027 (Ver.CN1.60)", catalog.version)
        assertEquals(22, catalog.courses.size)
        assertEquals(88, catalog.courses.sumOf { it.tracks.size })
        for (course in catalog.courses) {
            assertEquals("${course.name} must have exactly 4 tracks", 4, course.tracks.size)
        }
    }

    @Test
    fun testCourseIdsAndRanksAreUniqueAndComplete() {
        val catalog = loadCatalog()
        assertEquals(22, catalog.courses.map { it.id }.toSet().size)
        assertEquals((1..22).toSet(), catalog.courses.map { it.courseRank }.toSet())
        assertEquals((1..22).toList(), catalog.courses.map { it.courseRank })
        assertEquals(
            (601001..601010).toList() + (601101..601112).toList(),
            catalog.courses.map { it.id }
        )
    }

    @Test
    fun testCategorySplitAndNames() {
        val catalog = loadCatalog()
        val normal = catalog.courses(CourseCategory.NORMAL)
        val shin = catalog.courses(CourseCategory.SHIN)
        assertEquals((1..10).toList(), normal.map { it.courseRank })
        assertEquals((11..22).toList(), shin.map { it.courseRank })

        assertEquals("初段", course(1, catalog).name)
        assertEquals("十段", course(10, catalog).name)
        assertEquals("真初段", course(11, catalog).name)
        assertEquals("真十段", course(20, catalog).name)
        assertEquals("真皆传", course(21, catalog).name)
        assertEquals("里皆传", course(22, catalog).name)
    }

    // MARK: - Plates

    @Test
    fun testPlateAssetsMatchRendererMappingAndLoad() {
        val catalog = loadCatalog()
        val b50Dir = resolveAssetFile("b50/b50_ui_dnm_daniplate_01.webp").parentFile
        for (course in catalog.courses) {
            assertEquals(
                "rank ${course.courseRank} plate asset",
                Best50Renderer.coursePlateAssetName(course.courseRank),
                course.plateAsset
            )
            assertTrue(
                "plate sprite ${course.plateAsset} must ship under assets/b50/",
                File(b50Dir, "${course.plateAsset}.webp").exists()
            )
        }
        // Boundary spot-checks of the `<=10` / `+1` upstream mapping.
        assertEquals("b50_ui_dnm_daniplate_10", course(10, catalog).plateAsset)
        assertEquals("b50_ui_dnm_daniplate_12", course(11, catalog).plateAsset)
        assertEquals("b50_ui_dnm_daniplate_23", course(22, catalog).plateAsset)
    }

    // MARK: - LIFE gauge rules

    @Test
    fun testLifeRulesAreLegalAndMatchOfficialTable() {
        val catalog = loadCatalog()
        for (course in catalog.courses) {
            assertTrue(course.name, course.life > 0)
            assertTrue(course.name, course.recover >= 0)
            assertTrue(course.name, course.greatDamage >= 0)
            assertTrue(course.name, course.goodDamage >= 0)
            assertTrue(course.name, course.missDamage > 0)
        }

        fun assertRules(rank: Int, life: Int, recover: Int, great: Int, good: Int, miss: Int) {
            val course = course(rank, catalog)
            assertEquals(course.name, life, course.life)
            assertEquals(course.name, recover, course.recover)
            assertEquals(course.name, great, course.greatDamage)
            assertEquals(course.name, good, course.goodDamage)
            assertEquals(course.name, miss, course.missDamage)
        }

        assertRules(1, 350, 20, 0, 2, 5)   // 初段
        assertRules(2, 350, 20, 0, 2, 5)   // 二段
        assertRules(3, 600, 50, 1, 2, 5)   // 三段
        assertRules(4, 700, 50, 2, 2, 5)   // 四段
        assertRules(7, 700, 50, 2, 2, 5)   // 七段
        assertRules(8, 700, 20, 2, 2, 5)   // 八段
        assertRules(9, 800, 30, 2, 2, 5)   // 九段
        assertRules(10, 900, 30, 2, 2, 5)  // 十段
        assertRules(11, 50, 10, 2, 3, 5)   // 真初段
        assertRules(20, 50, 10, 2, 3, 5)   // 真十段
        assertRules(21, 50, 5, 2, 3, 5)    // 真皆传
        assertRules(22, 10, 0, 1, 3, 10)   // 里皆传
    }

    // MARK: - Difficulty indices (verified per-track, CiRCLE 1.60)

    @Test
    fun testAllDifficultiesInRangeAndWithinSeedCharts() {
        val catalog = loadCatalog()
        val seedSongs: List<SongData> = MaimaiAPI.json.decodeFromString(
            resolveAssetFile("songdata_seed.json").readText(Charsets.UTF_8)
        )
        val songsById = HashMap<Int, SongData>()
        for (song in seedSongs) {
            if (song.numericId !in songsById) songsById[song.numericId] = song
        }

        for (course in catalog.courses) {
            for (track in course.tracks) {
                assertTrue(
                    "${course.name} track ${track.songId} difficulty ${track.difficulty}",
                    track.difficulty in 0..4
                )
                val song = songsById[track.songId]
                    ?: error("${course.name} track ${track.songId} must exist in songdata_seed")
                assertEquals("track ${track.songId} title", song.title, track.title)
                assertTrue(
                    "${course.name} ${track.title} difficulty must be within the seed ds array",
                    track.difficulty < song.ds.size
                )
                assertTrue(
                    "${course.name} ${track.title} difficulty must be within the seed level array",
                    track.difficulty < song.level.size
                )
                assertTrue(
                    "${course.name} ${track.title} difficulty must be within the seed charts array",
                    track.difficulty < song.charts.size
                )
            }
        }
    }

    @Test
    fun testKeyDifficultyBoundaries() {
        val catalog = loadCatalog()

        // 初段～五段 all-Basic / Advanced / Expert blocks.
        assertEquals(listOf(0, 0, 0, 0), course(1, catalog).tracks.map { it.difficulty })
        assertEquals(listOf(1, 1, 1, 1), course(2, catalog).tracks.map { it.difficulty }) // 二段 ADV
        assertEquals(listOf(1, 1, 1, 1), course(3, catalog).tracks.map { it.difficulty }) // 三段 ADV
        assertEquals(listOf(2, 2, 2, 2), course(4, catalog).tracks.map { it.difficulty }) // 四段 EXP
        assertEquals(listOf(2, 2, 2, 2), course(5, catalog).tracks.map { it.difficulty }) // 五段 EXP
        assertEquals(listOf(2, 2, 2, 3), course(6, catalog).tracks.map { it.difficulty }) // 六段 EXP x3 + MAS
        assertEquals(listOf(3, 3, 3, 3), course(7, catalog).tracks.map { it.difficulty }) // 七段 MAS

        // 真初段： Streak (Track 4) is Expert, the other three Master.
        val shin1 = course(11, catalog)
        assertEquals(2, track(136, shin1).difficulty)
        assertEquals(3, track(11010, shin1).difficulty) // STARTLINER MAS, not Re:MASTER
        assertEquals(3, track(11603, shin1).difficulty)
        assertEquals(3, track(11839, shin1).difficulty)

        // 脳漿炸裂ガール： Expert in 真二段 (Track 3), Master in 真八段 (Track 4); no Re:MASTER chart exists.
        assertEquals(2, track(191, course(12, catalog)).difficulty)
        assertEquals(3, track(191, course(18, catalog)).difficulty)

        // System "Z" in 真三段 is Expert (12+), not its Master/Re:MASTER 14 charts.
        assertEquals(2, track(239, course(13, catalog)).difficulty)

        // ねぇ、壊れタ人形は… in 真四段 is Expert.
        assertEquals(2, track(581, course(14, catalog)).difficulty)

        // Re:MASTER tracks verified by chart combo counts.
        assertEquals(4, track(11763, course(16, catalog)).difficulty) // ダーリンダンス
        assertEquals(4, track(11177, course(16, catalog)).difficulty) // レーイレーイ
        assertEquals(4, track(11232, course(17, catalog)).difficulty) // Never Give Up!
        assertEquals(4, track(24, course(18, catalog)).difficulty)    // Sun Dance
        assertEquals(4, track(589, course(19, catalog)).difficulty)   // Panopticon
        assertEquals(4, track(365, course(20, catalog)).difficulty)   // ガラテアの螺旋

        // 里皆传： PANDORA PARADOXXX and 系ぎて are Re:MASTER (Lv15).
        val ura = course(22, catalog)
        assertEquals(4, track(834, ura).difficulty)
        assertEquals(4, track(11663, ura).difficulty)
        assertEquals(3, track(11818, ura).difficulty)
        assertEquals(3, track(11662, ura).difficulty)

        // 真皆传 is all-Master in this version.
        assertEquals(listOf(3, 3, 3, 3), course(21, catalog).tracks.map { it.difficulty })
    }

    // MARK: - Loader & default selection

    @Test
    fun testLoadFromRawData() {
        val json = """{"version":"test","courses":[{"id":601001,"courseRank":1,"name":"初段","category":"normal","plateAsset":"b50_ui_dnm_daniplate_01","life":350,"recover":20,"greatDamage":0,"goodDamage":2,"missDamage":5,"tracks":[{"songId":617,"title":"オトヒメモリー☆ウタゲーション","difficulty":0}]}]}"""
        val catalog = CourseCatalogLoader.load(json)
        assertEquals("test", catalog.version)
        assertEquals(601001, catalog.courses.first().id)
        assertEquals(0, catalog.courses.first().tracks.first().difficulty)
    }

    @Test
    fun testDefaultSelectedIdBoundaries() {
        val catalog = loadCatalog()
        val courses = catalog.courses

        // No course record: default to 十段 (courseRank 10).
        assertEquals(601010, CourseSpec.defaultSelectedId(null, courses))
        assertEquals(601010, CourseSpec.defaultSelectedId(0, courses))

        // Next target grade.
        assertEquals(601002, CourseSpec.defaultSelectedId(1, courses))   // -> 二段
        assertEquals(601010, CourseSpec.defaultSelectedId(9, courses))   // -> 十段
        assertEquals(601101, CourseSpec.defaultSelectedId(10, courses))  // -> 真初段
        assertEquals(601111, CourseSpec.defaultSelectedId(20, courses))  // -> 真皆传
        assertEquals(601112, CourseSpec.defaultSelectedId(21, courses))  // -> 里皆传

        // Already at the ceiling: stay on 里皆传.
        assertEquals(601112, CourseSpec.defaultSelectedId(22, courses))

        // Out-of-range rank behaves like no record: 十段 fallback.
        assertEquals(601010, CourseSpec.defaultSelectedId(99, courses))

        // Empty catalog.
        assertNull(CourseSpec.defaultSelectedId(null, emptyList()))
        assertNull(CourseSpec.defaultSelectedId(5, emptyList()))
    }

    @Test
    fun testCategoryDefaultSelectedIdBoundaries() {
        val catalog = loadCatalog()
        val courses = catalog.courses

        // No course record: normal defaults to 十段, shin to 真初段.
        assertEquals(
            601010,
            CourseSpec.defaultSelectedId(CourseCategory.NORMAL, null, courses)
        )
        assertEquals(
            601101,
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, null, courses)
        )
        assertEquals(
            601010,
            CourseSpec.defaultSelectedId(CourseCategory.NORMAL, 0, courses)
        )
        assertEquals(
            601101,
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, 0, courses)
        )

        // Next target living in the category wins.
        assertEquals(
            601010, // -> 十段
            CourseSpec.defaultSelectedId(CourseCategory.NORMAL, 9, courses)
        )
        assertEquals(
            601101, // -> 真初段
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, 10, courses)
        )
        assertEquals(
            601112, // -> 里皆传
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, 21, courses)
        )
        assertEquals(
            601112, // ceiling stays
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, 22, courses)
        )

        // Current rank inside the category is kept when the next rank is not.
        assertEquals(
            601010,
            CourseSpec.defaultSelectedId(CourseCategory.NORMAL, 10, courses)
        )

        // Rank outside the category falls back to the category default.
        assertEquals(
            601010,
            CourseSpec.defaultSelectedId(CourseCategory.NORMAL, 22, courses)
        )
        assertEquals(
            601101,
            CourseSpec.defaultSelectedId(CourseCategory.SHIN, 9, courses)
        )

        // Empty catalog.
        assertNull(CourseSpec.defaultSelectedId(CourseCategory.NORMAL, null, emptyList()))
        assertNull(CourseSpec.defaultSelectedId(CourseCategory.SHIN, 5, emptyList()))
        assertNotNull(catalog)
    }
}
