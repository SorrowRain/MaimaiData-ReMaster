package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingShowcase
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.ChecklistProgress
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.RatingCheckTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RatingShowcaseTests {
    private fun fixture(): RatingInput {
        val root = generateSequence(File(".").canonicalFile) { it.parentFile }
            .first { it.resolve("shared_test_vectors").isDirectory }
        val tags = ChartTagIndex.decode(root.resolve("shared_test_vectors/chart_tags_v1_sample.json").readText())
        val old = listOf(record(1, index = 2), record(1, combo = "fc"), record(1, index = 4, combo = "app"),
            record(72, combo = "fcp"))
        val current = listOf(record(10001, type = "DX", combo = "ap"))
        return RatingInput(
            songsById = mapOf(1 to song(1), 10001 to song(10001, type = "DX", notes = listOf(1, 2, 3, 0, 4))),
            best50 = Best50Summary(old, current), tags = tags, hasScores = true
        )
    }

    private fun song(id: Int, type: String = "SD", notes: List<Int> = listOf(1, 2, 3, 4)) = SongData(
        basicInfo = SongData.BasicInfo("", 120, "", "Test", false, "Fixture", ""),
        charts = List(5) { SongData.RawChart("", notes) },
        ds = listOf(5.0, 11.0, 11.0, 13.8, 14.0), id = id.toString(),
        level = listOf("5", "11", "11", "13+", "14"), title = "Fixture", type = type
    )

    private fun record(id: Int, index: Int = 3, type: String = "SD", combo: String = "", title: String = "Fixture") =
        ProberRecord(achievements = 100.0, ds = 13.8, fc = combo, levelIndex = index, songId = id, title = title, type = type)

    @Test
    fun wallReadsBothCachedGroupsWithoutReorderingOrFiltering() {
        val input = fixture()
        val board = RatingShowcase(input)
        assertEquals(input.best50.b35 + input.best50.b15, board.items.map { it.entry.record })
        assertEquals(listOf(1, 2, 3, 4, 1), board.items.map { it.entry.rank })
        assertEquals(listOf(0, 0, 0, 0, 1), board.items.map { it.bucket })
        val first = requireNotNull(board.selection(null))
        assertEquals("B35，${first.entry.accessibilityLabel}", first.accessibilityLabel)
        assertEquals(first.id, board.selection("removed")?.id)
        assertEquals(first.id, board.selection(first.id)?.id)
        assertEquals(input.region, board.region)
    }

    @Test
    fun cardBadgeKeepsTheValueAndHandlesMissingLevels() {
        val chart = song(1)
        assertEquals("13.8", DifficultyType.MASTER.ratingLevel(PracticePicker.badge(chart, 3)))
        val (difficulty, level) = ArchiveDisplay.level(chart, 3)
        assertEquals("MAS 13+", level)
        assertEquals("13+", difficulty.ratingLevel(level))
        assertEquals("14.0", DifficultyType.REMASTER.ratingLevel("Re:MAS 14.0"))
        assertEquals("13", DifficultyType.UTAGE_PLAYER2.ratingLevel("2P 13"))
        assertEquals("—", DifficultyType.UTAGE_PLAYER2.ratingLevel("2P"))
        assertEquals("—", DifficultyType.EXPERT.ratingLevel("EXP"))
        assertEquals("1", DifficultyType.BASIC.ratingLevel("1"))
    }

    @Test
    fun levelCardKeepsTheExactLevelSeparateFromItsCondition() {
        val input = RatingInput()
        for (level in listOf("1", "13+")) {
            val goal = ChecklistGoal(false, level, CheckDisplayMode.FC)
            val tile = RatingCheckTile(goal, ChecklistProgress.project(goal, input), input)
            assertEquals("LV $level", tile.headline)
            assertEquals("FC", tile.subtitle)
        }
    }

    @Test
    fun hitTestingAndAccessibleTraversalSkipUnfilledSlots() {
        assertFalse(RatingShowcase.isSweep(2f, 30f))
        assertFalse(RatingShowcase.isSweep(-12f, -12f))
        assertTrue(RatingShowcase.isSweep(-24f, 6f))
        val board = RatingShowcase(fixture())
        val first = requireNotNull(board.hit(0.05, 0.5))
        val last = requireNotNull(board.hit(0.75, 0.5))
        assertEquals("B35", first.group)
        assertEquals("B15", last.group)
        assertEquals(1, first.entry.rank)
        assertEquals(1, last.entry.rank)
        assertTrue(last.accessibilityLabel.startsWith("B15，第 1 名，"))
        assertNull(board.hit(0.5, 0.5))
        assertNull(board.hit(1.0, 0.0))
        assertNull(board.hit(-0.01, 1.0))
        assertNull(board.hit(Double.NaN, 0.5))
        assertEquals(first.id, board.selection(last.id, 1)?.id)
        assertEquals(last.id, board.selection(first.id, -1)?.id)
    }

    @Test
    fun fullGridAndSingleBucketHaveNoInventedCovers() {
        val old = (1..35).map { record(it) }
        val current = (36..50).map { record(it) }
        fun wall(oldGroup: List<ProberRecord>, newGroup: List<ProberRecord>) =
            RatingShowcase(RatingInput(best50 = Best50Summary(oldGroup, newGroup), hasScores = true))
        val board = wall(old, current)
        assertEquals(5, board.lines)
        assertEquals(50, board.wall.size)
        assertEquals(29, board.wall[40]?.entry?.rank)
        assertEquals(35, board.wall[46]?.entry?.rank)
        assertEquals(15, board.wall[49]?.entry?.rank)
        val legacy = wall(old, emptyList())
        assertEquals(7, legacy.columns)
        assertEquals(1, legacy.selection(null)?.entry?.rank)
        assertEquals(35, legacy.selection(null, -1)?.entry?.rank)
        assertEquals("B35", legacy.selection(null)?.group)
        val recent = wall(emptyList(), current)
        assertEquals(5, recent.columns)
        assertEquals(3, recent.lines)
        assertEquals(1, recent.selection(null)?.entry?.rank)
        assertEquals(15, recent.selection(null, -1)?.entry?.rank)
        assertEquals("B15", recent.selection(null)?.group)
        assertEquals(current, recent.items.map { it.entry.record })
    }

    @Test
    fun catalogConflictAndMissingSnapshotNeverBorrowNavigation() {
        val input = fixture()
        val songs = input.songsById + (1 to song(1, notes = listOf(1, 2, 4, 3)))
        val summary = Best50Summary(listOf(record(1), record(1, index = 4, title = "Old name")),
            listOf(record(10001, type = "SD")))
        val board = RatingShowcase(RatingInput(songsById = songs, best50 = summary, tags = input.tags, hasScores = true))
        assertEquals(listOf("1"), board.items.mapNotNull { it.entry.song?.id })
        assertTrue(RatingShowcase(RatingInput(best50 = summary, catalogReady = false, hasScores = true)).wall.isEmpty())
        val empty = RatingShowcase(RatingInput(best50 = summary, hasScores = false))
        assertTrue(empty.items.isEmpty())
        assertNull(empty.hit(0.0, 0.0))
    }
}
