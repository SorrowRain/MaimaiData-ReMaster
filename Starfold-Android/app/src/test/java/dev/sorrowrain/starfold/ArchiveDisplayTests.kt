package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.details
import dev.sorrowrain.starfold.models.equipped
import dev.sorrowrain.starfold.services.ArchiveGameProfile
import dev.sorrowrain.starfold.services.ArchiveScoreDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveDisplayTests {
    @Test
    fun gameDayPreservesCalendarDayAndNormalizesSlashes() {
        assertEquals("2001-01-01", ArchiveDisplay.gameDay("2001-01-01"))
        assertEquals("2024-02-29", ArchiveDisplay.gameDay("2024/02/29 23:59:59"))
        assertEquals("2025-01-01", ArchiveDisplay.gameDay("2025-01-01T00:01:00+14:00"))
    }

    @Test
    fun gameDayRejectsPlaceholdersInvalidDatesAndNonDigits() {
        assertNull(ArchiveDisplay.gameDay(null))
        for (raw in listOf(
            "", "0000-00-00", "1970-01-01", "2000/01/01 00:00:00", "2023-02-29", "2100-02-29",
            "2024-13-01", "2024-04-31", "2024-2-09", "2024/0x/01", "2024-+1-01", "2024-01-+1"
        )) {
            assertNull(raw, ArchiveDisplay.gameDay(raw))
        }
    }

    @Test
    fun achievementAndSignedDeltaUseFourDecimals() {
        fun change(after: Double) = ArchiveScoreDelta(
            songId = 1, levelIndex = 3, title = "Song", before = 99.5, after = after
        )
        assertEquals("100.5000%", ArchiveDisplay.achievement(100.5))
        assertEquals("99.1235%", ArchiveDisplay.achievement(99.12346))
        assertEquals("+0.0001", ArchiveDisplay.delta(change(99.5001)))
        assertEquals("-0.2500", ArchiveDisplay.delta(change(99.25)))
        assertEquals("+0.0000", ArchiveDisplay.delta(change(99.5)))
    }

    @Test
    fun levelUsesRecordIndexAndOmitsUnavailableLevel() {
        val regular = song(listOf("3", "6", "", "13+"))
        assertEquals(DifficultyType.MASTER to "MAS 13+", ArchiveDisplay.level(regular, 3))
        assertEquals("EXP", ArchiveDisplay.level(regular, 2).second)
        assertEquals("Re:MAS", ArchiveDisplay.level(regular, 4).second)
        assertEquals("MAS", ArchiveDisplay.level(null, 3).second)
        assertEquals("?", ArchiveDisplay.level(null, 99).second)

        val utage = song(listOf("12", "13"), MaimaiConstants.GENRE_UTAGE)
        assertEquals("宴会場 12", ArchiveDisplay.level(utage, 10).second)
        assertEquals(DifficultyType.UTAGE_PLAYER2 to "2P 13", ArchiveDisplay.level(utage, 11))
    }

    @Test
    fun missingFieldsAndSentinelsDoNotCreateRows() {
        val missing = profile()
        assertTrue(missing.details.isEmpty())
        assertTrue(missing.equipped.isEmpty())
        val partial = profile(
            first = "2000-01-01", last = "2023-02-29", version = "", plate = -1, frame = 0, trophy = 7
        )
        assertTrue(partial.details.isEmpty())
        assertEquals(listOf("frame"), partial.equipped.map { it.id })
        assertEquals(listOf(0), partial.equipped.map { it.number })
    }

    @Test
    fun profileKeepsZeroValuesAndDisplayOrder() {
        val player = profile(
            highest = 0, first = "2024/02/29", last = "2025-01-01T01:02:03", version = "1.02",
            icon = 0, plate = 23, frame = 45, partner = 67
        )
        assertEquals(
            listOf("历史最高 Rating" to "0", "首次游玩" to "2024-02-29", "最近游玩" to "2025-01-01", "数据版本" to "1.02"),
            player.details
        )
        assertEquals(listOf("icon", "plate", "frame", "partner"), player.equipped.map { it.id })
        assertEquals(listOf("头像", "姓名框", "底板", "搭档"), player.equipped.map { it.name })
        assertEquals(listOf(0, 23, 45, 67), player.equipped.map { it.number })
    }

    private fun song(levels: List<String>, genre: String = "舞萌") = SongData(
        basicInfo = SongData.BasicInfo(
            artist = "Artist", bpm = 150, from = "", genre = genre, isNew = false, title = "Song", version = ""
        ),
        charts = emptyList(), ds = emptyList(), id = "1", level = levels, title = "Song", type = "DX"
    )

    private fun profile(
        highest: Int? = null, first: String? = null, last: String? = null, version: String? = null,
        icon: Int? = null, plate: Int? = null, frame: Int? = null, partner: Int? = null, trophy: Int? = null
    ) = ArchiveGameProfile(
        source = "cn.profile", observedAtMs = 0L, playCount = null, highestRating = highest,
        firstPlayDate = first, lastPlayDate = last, lastDataVersion = version,
        iconId = icon, nameplateId = plate, frameId = frame, partnerId = partner, trophyId = trophy
    )
}
