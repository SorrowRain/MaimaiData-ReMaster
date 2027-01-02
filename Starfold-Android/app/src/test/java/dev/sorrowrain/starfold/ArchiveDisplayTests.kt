package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SelfHostedBinding
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.models.details
import dev.sorrowrain.starfold.models.earnedGrade
import dev.sorrowrain.starfold.models.equipment
import dev.sorrowrain.starfold.models.equipped
import dev.sorrowrain.starfold.models.rowText
import dev.sorrowrain.starfold.models.subtitle
import dev.sorrowrain.starfold.services.ArchiveChange
import dev.sorrowrain.starfold.services.ArchiveChangeKind
import dev.sorrowrain.starfold.services.ArchiveGameProfile
import dev.sorrowrain.starfold.services.ArchiveScoreValue
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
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
        assertEquals("100.5000%", ArchiveDisplay.achievement(100.5))
        assertEquals("99.1235%", ArchiveDisplay.achievement(99.12346))
        assertEquals("+0.0001", ArchiveDisplay.delta(99.5, 99.5001))
        assertEquals("-0.2500", ArchiveDisplay.delta(99.5, 99.25))
        assertEquals("+0.0000", ArchiveDisplay.delta(99.5, 99.5))
    }

    @Test
    fun changeRowsShowGradesGainsBadgesAndCorrections() {
        val plain = ArchiveScoreValue(99.5, 700, "", "")
        val sameGrade = plain.copy(achievements = 99.75)
        val higher = plain.copy(achievements = 100.0)
        val dx = plain.copy(dxScore = 712)
        val badges = plain.copy(fc = "fcp", fs = "fsp")
        val upgraded = plain.copy(fc = "app", fs = "fsdp")
        fun check(kind: ArchiveChangeKind, before: ArchiveScoreValue?, after: ArchiveScoreValue,
                  detail: String, tag: String, grade: String? = null) {
            val change = ArchiveChange(1, 3, "Song", before, after, kind, "SD")
            assertEquals(detail to tag, change.rowText)
            assertEquals(grade, change.earnedGrade)
        }
        assertEquals("DX 700", ArchiveDisplay.scoreLine(plain))
        assertEquals("DX 700 · FC+ · FS+", ArchiveDisplay.scoreLine(badges))
        check(ArchiveChangeKind.ACHIEVEMENT, plain, sameGrade, "99.5000% → 99.7500%", "+0.2500")
        check(ArchiveChangeKind.ACHIEVEMENT, plain, higher, "99.5000% → 100.0000%", "+0.5000", grade = "sss")
        check(ArchiveChangeKind.DX, plain, dx, "DX 700 → 712", "+12")
        check(ArchiveChangeKind.BADGE, plain, badges, "FC+ · FS+", "FC / FS 提升")
        check(ArchiveChangeKind.BADGE, badges, upgraded, "FC+ · FS+ → AP+ · FSD+", "FC / FS 提升")
        check(ArchiveChangeKind.NEW_CHART, null, higher, "100.0000%", "新收录")
        check(ArchiveChangeKind.RESTORED, null, higher, "100.0000%", "重新收录")
        check(ArchiveChangeKind.CORRECTION, higher, plain, "100.0000% → 99.5000%", "成绩修正")
        check(ArchiveChangeKind.CORRECTION, dx, plain, "DX 712 → 700", "成绩修正")
        check(ArchiveChangeKind.CORRECTION, badges, plain, "FC+ · FS+ → 未记录", "成绩修正")
    }

    @Test
    fun scoreLineKeepsBadgesAndOnlyPositiveNewDXValues() {
        val empty = ArchiveScoreValue(99.0, 0, "", "")
        val first = ArchiveScoreValue(99.0, 700, "", "")
        val unchanged = ArchiveScoreValue(100.0, 700, "fcp", "fsp")
        val gain = ArchiveScoreValue(100.0, 712, "app", "fsdp")
        assertEquals("", ArchiveDisplay.scoreLine(empty))
        assertEquals("DX 700", ArchiveDisplay.scoreLine(first, empty))
        assertEquals("", ArchiveDisplay.scoreLine(first, first))
        assertEquals("FC+ · FS+", ArchiveDisplay.scoreLine(unchanged, first))
        assertEquals("DX 712 · AP+ · FSD+", ArchiveDisplay.scoreLine(gain, unchanged))
        assertEquals("DX 700", ArchiveDisplay.scoreLine(first, gain))
    }

    @Test
    fun profileOverridesBindingWithoutFillingMissingEquipment() {
        val player = PlayerIdentity(selfHosted = SelfHostedBinding(
            externalUserId = 1, displayName = "A", boundAtEpochMs = 1, iconId = 8, frameId = 9))
        val snapshot = PlayerArchiveSnapshot.empty.copy(profile = profile(first = "2024/02/29", plate = 2))
        assertEquals(listOf(8, 9), PlayerArchiveSnapshot.empty.equipment(player).map { it.number })
        assertEquals(listOf(2), snapshot.equipment(player).map { it.number })
        assertEquals("2024.02.29 开始游玩", snapshot.subtitle(player))
        assertEquals("落雪咖啡屋", ArchiveDisplay.mode(SyncMode.LXNS))
        assertEquals("水鱼查分器", ArchiveDisplay.mode(SyncMode.DIVING_FISH))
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
            first = "2000-01-01", last = "2023-02-29", version = "", plate = -1, frame = 0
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
        icon: Int? = null, plate: Int? = null, frame: Int? = null, partner: Int? = null
    ) = ArchiveGameProfile(
        observedAtMs = 0L, playCount = null, highestRating = highest,
        firstPlayDate = first, lastPlayDate = last, lastDataVersion = version,
        iconId = icon, nameplateId = plate, frameId = frame, partnerId = partner
    )
}
