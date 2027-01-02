package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChartStyle
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.withPractice
import dev.sorrowrain.starfold.services.AutomaticPractice
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.LevelCheckChartItem
import dev.sorrowrain.starfold.services.LevelCheckDSBucket
import dev.sorrowrain.starfold.services.PracticeChart
import dev.sorrowrain.starfold.services.PracticePage
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.RatingDeck
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.RatingLineup
import dev.sorrowrain.starfold.services.RatingModules
import dev.sorrowrain.starfold.services.ScoreRecommender
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticePickerTests {
    private fun song(
        id: Int, red: String = "12", purple: String = "13", genre: String = "Test",
        name: String? = null, artist: String = "Artist", isNew: Boolean = false, type: String = "SD"
    ): SongData {
        val title = name ?: "Song $id"
        val levels = listOf("3", "7", red, purple, "14")
        val notes = if (type == "DX") listOf(220, 24, 100, 6, 8) else listOf(220, 24, 100, 8)
        return SongData(
            basicInfo = SongData.BasicInfo(artist, 100, "", genre, isNew, title, ""),
            charts = List(levels.size) { SongData.RawChart("", notes) },
            ds = levels.map { it.replace("+", ".7").toDouble() },
            id = id.toString(), level = levels, title = title, type = type
        )
    }

    private fun records(ids: List<Int>, index: Int = 2, achievement: Double = 91.0): Map<String, ProberRecord> = ids.associate { id ->
        "${id}_$index" to ProberRecord(
            achievements = achievement, ds = 1.0, levelIndex = index, songId = id, title = "Old", type = "SD"
        )
    }

    private data class TrialSample(val heads: Int = 50, val inserted: Int = 1, val peak: Int = 14)

    private val lenientJson = Json { ignoreUnknownKeys = true }

    private fun legacyAutomatic(style: ChartStyle, pushOnly: Boolean = false, batch: Int = 0): PracticeQuery {
        val raw = """
            {"level":"7","index":1,"batch":$batch,"tryMaster":false,
             "automaticOptions":{"style":${Json.encodeToString(style)},"pushOnly":$pushOnly}}
        """.trimIndent()
        return lenientJson.decodeFromString<PracticeQuery>(raw)
    }

    private fun tags(
        songs: List<SongData>,
        labels: Map<Int, List<String>> = emptyMap(),
        trials: Map<Int, TrialSample> = emptyMap()
    ): ChartTagIndex {
        val pack = buildJsonObject {
            put("version", 1)
            putJsonObject("terms") { labels.values.flatten().distinct().forEach { put(it, it) } }
            putJsonArray("trials") {
                for (song in songs) {
                    val sample = trials[song.numericId] ?: continue
                    add(buildJsonObject {
                        put("id", song.numericId)
                        put("type", song.type)
                        put("title", song.title)
                        put("level", song.level[3])
                        put("notes", Json.encodeToJsonElement(song.charts[3].notes))
                        put("heads", sample.heads)
                        put("inserted", sample.inserted)
                        put("peak", sample.peak)
                    })
                }
            }
            putJsonArray("charts") {
                for (song in songs) {
                    val names = labels[song.numericId] ?: continue
                    add(buildJsonObject {
                        put("id", song.numericId)
                        put("type", song.type)
                        put("title", song.title)
                        put("index", 3)
                        put("level", song.level[3])
                        put("notes", Json.encodeToJsonElement(song.charts[3].notes))
                        put("tags", Json.encodeToJsonElement(names))
                    })
                }
            }
        }
        return ChartTagIndex.decode(pack.toString())
    }

    private fun candidates(page: PracticePage): List<PracticeChart> = page.groups.flatMap { it.rows }

    @Test
    fun badgePrefersTheConstantWithoutChangingPracticeCues() {
        val example = song(1, purple = "13+").copy(ds = listOf(3.0, 7.0, 12.0, 13.6, 14.0))
        val row = requireNotNull(PracticePicker.chart(example, 3, RatingInput(songs = listOf(example))))
        assertEquals("MAS 13.6", row.badge)
        assertNull(row.goalCue)
        val goal = row.copy(goalMode = CheckDisplayMode.SSS)
        assertEquals("目标 SSS", goal.goalCue)

        val invalid = listOf(listOf(3.0, 7.0, 12.0), listOf(3.0, 7.0, 12.0, 0.0), listOf(3.0, 7.0, 12.0, Double.NaN))
        for (constants in invalid) {
            val missing = song(2, purple = "13+").copy(ds = constants)
            assertEquals("MAS 13+", PracticePicker.badge(missing, 3))
            assertNull(PracticePicker.chart(missing, 3, RatingInput(songs = listOf(missing))))
        }
    }

    @Test
    fun practiceCursorsStayWithThePlayerAndRegion() {
        val cn = RatingModules.scope("Demo", MaimaiConstants.ServerRegion.CN)
        val jp = RatingModules.scope("Demo", MaimaiConstants.ServerRegion.JP)
        val guest = RatingModules.scope(null, MaimaiConstants.ServerRegion.CN)
        val other = RatingModules.scope("Other", MaimaiConstants.ServerRegion.CN)
        val held = ChartRef(song(7), 3)
        val suggested = PracticeQuery.automatic()
        val paged = suggested.nextBatch()
        val stepped = suggested.nextBatch(stride = 6)

        val original = RatingBoard(next = held)
        val state = RatingModules()
            .update(cn) { original.withPractice(paged) }
            .update(jp) { it.withPractice(stepped) }
            .update(guest) { it.withPractice(suggested) }
        val restored = requireNotNull(RatingModules.restore(Json.encodeToString(state)))
        assertEquals(paged, restored.board(cn).practice)
        assertEquals(held, restored.board(cn).next)
        val reset = restored.update(cn) { it.withPractice(null) }
        assertEquals(original, reset.board(cn))
        assertEquals(stepped, reset.board(jp).practice)
        assertEquals(suggested, reset.board(guest).practice)
        assertNull(reset.board(other).practice)
    }

    @Test
    fun chartValidationChecksOriginalScoreSlotExclusionsAndNormalizedTags() {
        val songs = (1..8).map { song(it, name = if (it == 5) "Song 4" else null) }
        val hints = tags(songs, mapOf(
            1 to listOf("错位"), 2 to listOf("错位"), 3 to listOf("轴三角"), 4 to listOf("轴交互", "错位"),
            5 to listOf("轴交互"), 6 to listOf("定拍"), 7 to listOf("错位"), 8 to listOf("定拍")
        ))
        fun conflict(id: Int, index: Int) = ProberRecord(
            achievements = 97.0, ds = 13.0, levelIndex = index, songId = id, title = "Song $id", type = "DX"
        )
        val raw = records(listOf(4), index = 3, achievement = 100.5) + mapOf(
            "1_3" to conflict(1, 3), "6_2" to conflict(6, 2)
        )
        val input = RatingInput(
            songs = songs, recordsByKey = raw, best50 = Best50Summary(listOf(conflict(2, 3)), emptyList()),
            tags = hints, excluded = setOf("7_3"), hasScores = true
        )
        for (conflictSong in songs.take(2)) {
            assertNull(PracticePicker.chart(conflictSong, 3, input))
        }
        val normalized = requireNotNull(PracticePicker.chart(songs[2], 3, input))
        assertEquals(listOf("轴交互"), normalized.labels)
        val played = requireNotNull(PracticePicker.chart(songs[3], 3, input))
        assertEquals("100.5000%", played.scoreText)
        assertNull(played.detail)
        val unplayed = requireNotNull(PracticePicker.chart(songs[5], 3, input))
        assertEquals("未游玩", unplayed.scoreText)
        assertNull(unplayed.detail)
        assertNull(PracticePicker.chart(songs[6], 3, input))
    }

    @Test
    fun missingScoresNeedFullCoverageToConfirmUnplayedInBothHandAndList() {
        val songs = (1..3).map { song(it) }
        val raw = records(listOf(1), achievement = 97.0)
        val cached = Best50Summary(records(listOf(2), achievement = 99.0).values.toList(), emptyList())
        fun scores(input: RatingInput): List<String> {
            val page = PracticePicker.page(null, input)
            val list = candidates(page)
            assertEquals(list.map { it.ref }, page.tileRows.map { it.ref })
            assertEquals(list.map { it.scoreText }, page.tileRows.map { it.scoreText })
            assertTrue(page.tileRows.all { it.scoreText in it.accessibilityLabel })
            return page.tileRows.sortedBy { it.song.numericId }.map { it.scoreText }
        }
        assertEquals(listOf("暂无成绩", "暂无成绩", "暂无成绩"), scores(RatingInput(songs = songs)))
        val partial = RatingInput(songs = songs, best50 = cached, hasScores = true)
        assertEquals(listOf("暂无成绩", "99.0000%", "暂无成绩"), scores(partial))
        val quick = RatingInput(songs = songs, recordsByKey = raw, best50 = cached, hasScores = true, isQuickSync = true)
        assertEquals(listOf("97.0000%", "99.0000%", "暂无成绩"), scores(quick))
        val full = RatingInput(songs = songs, recordsByKey = raw, best50 = cached, hasScores = true)
        assertEquals(listOf("97.0000%", "99.0000%", "未游玩"), scores(full))
    }

    @Test
    fun guestAndYellowDoNotPromptAndOneHighRedCannotRaiseTheLevel() {
        val songs = listOf(song(1, red = "11+"), song(2, red = "11+"), song(3, red = "11+"), song(4, red = "13"))
        val guest = RatingInput(songs = songs)
        val beginner = PracticePicker.page(null, guest)
        assertNull(beginner.preview.suggestion)
        assertEquals(listOf(0, 0, 0), beginner.rows.map { it.index })
        val yellow = RatingInput(songs = songs, recordsByKey = records(listOf(1, 2, 3), index = 1), hasScores = true)
        val gentle = PracticePicker.page(null, yellow)
        assertNull(gentle.preview.suggestion)
        assertEquals(listOf(1, 1, 1), gentle.rows.map { it.index })
        val input = RatingInput(songs = songs, recordsByKey = records(listOf(1, 2, 3, 4)), hasScores = true)
        val page = PracticePicker.page(null, input)
        assertTrue(page.query.isAutomatic)
        assertEquals("11+", page.query.level)
        assertEquals(2, page.query.index)
        assertTrue(page.rows.all { it.index == 2 && it.level == "11+" })
        val pending = RatingInput(songs = songs, catalogReady = false)
        assertTrue(PracticePicker.page(null, pending).rows.isEmpty())
    }

    @Test
    fun cachedColourMajorityOverridesOldYellowClears() {
        val songs = (1..36).map { song(it, purple = if (it <= 4) "14" else "13") }
        val scores = records((1..36).toList(), index = 1) +
            records((1..10).toList(), index = 3) + records((11..20).toList())
        val purple = (1..10).map { scores.getValue("${it}_3") }
        val red = (11..20).map { scores.getValue("${it}_2") }
        fun input(b35: List<ProberRecord>, b15: List<ProberRecord>) = RatingInput(
            songs = songs, recordsByKey = scores, best50 = Best50Summary(b35, b15), hasScores = true
        )
        val cache = input(purple.take(8), purple.takeLast(2) + red.take(5))
        val matched = PracticePicker.page(null, cache)
        assertTrue(matched.query.isAutomatic)
        assertEquals("13", matched.query.level)
        assertEquals(3, matched.query.index)
        assertEquals(2, PracticePicker.page(null, input(red, purple.take(5))).query.index)

        // Nine purple and five red clears are insufficient even with duplicate, failed or mismatched rows.
        val almost = purple.take(9) + red.take(5)
        val failed = purple.last().copy(achievements = 79.0)
        val wrong = purple.last().copy(type = "DX")
        val missing = purple.last().copy(levelIndex = 5)
        val insufficient = input(almost, listOf(purple.first(), failed, wrong, missing))
        assertEquals(1, PracticePicker.page(null, insufficient).query.index)
        val white = purple.last().copy(levelIndex = 4)
        assertEquals(1, PracticePicker.page(null, input(almost, listOf(white))).query.index)
    }

    @Test
    fun failedOutliersAndFiveMastersCannotOverrideAPlayersMainClearRange() {
        val songs = (1..12).map { song(it, red = if (it <= 9) "11+" else "13") }
        var scores = records((1..9).toList(), achievement = 80.0) +
            records(listOf(10, 11, 12), achievement = 79.9999) + records((1..5).toList(), index = 3)
        fun input() = RatingInput(songs = songs, recordsByKey = scores, hasScores = true)
        val red = PracticePicker.page(null, input())
        assertTrue(red.query.isAutomatic)
        assertEquals("11+", red.query.level)
        assertEquals(2, red.query.index)
        scores = scores + records((6..10).toList(), index = 3)
        assertEquals(3, PracticePicker.page(null, input()).query.index)
        scores = scores + records((1..11).toList(), index = 1)
        assertNull(PracticePicker.page(null, input()).preview.suggestion)
        scores = records(listOf(10, 11, 12), achievement = 79.0)
        assertNull(PracticePicker.page(null, input()).preview.suggestion)
    }

    @Test
    fun threeUpperRedsEnableOneMeasuredAutomaticTrial() {
        for (grade in listOf("12", "12+", "13")) {
            val bridge = if (grade == "13") (6..10).map { song(it, red = "12+") } else emptyList()
            val songs = (1..5).map { song(it, red = grade) } + bridge + song(30, red = "9", purple = "11+")
            val hints = tags(songs, trials = mapOf(30 to TrialSample()))
            for (clears in 1..3) {
                val input = RatingInput(
                    songs = songs, recordsByKey = records((1..clears).toList()), tags = hints, hasScores = true
                )
                val initial = PracticePicker.page(null, input)
                assertTrue(initial.query.isAutomatic)
                assertEquals(if (grade == "13") "12+" else grade, initial.query.level)
                assertTrue(initial.rows.all { it.ds < 13.0 })
                assertEquals(2, initial.query.index)
                assertTrue(initial.preview.hint.isEmpty())
                assertEquals(if (clears == 3) listOf(2, 2, 3) else listOf(2, 2, 2), initial.rows.map { it.index })
                assertEquals(initial.rows.map { it.ref }, initial.tileRows.map { it.ref })
                assertTrue(initial.rows.all { it.detail == null && it.goalCue == null })
            }
        }
    }

    @Test
    fun filterKeyIgnoresOnlyTheTwoCursors() {
        val saved = PracticeQuery("12", 2)
        val paged = PracticeQuery("12", 2, batch = 6, trialOffset = 4)
        assertTrue(paged.matchesFilters(saved))
        assertEquals(saved, paged.filterKey)
        assertTrue(PracticeQuery("12", 2, batch = 6, tryMaster = true, trialOffset = 4)
            .matchesFilters(PracticeQuery("12", 2, tryMaster = true)))
        assertFalse(paged.matchesFilters(null))
        assertFalse(paged.matchesFilters(PracticeQuery("12+", 2)))
        assertFalse(paged.matchesFilters(PracticeQuery("12", 3)))
        assertFalse(paged.matchesFilters(PracticeQuery("12", 2, tag = "定拍")))
        assertFalse(paged.matchesFilters(PracticeQuery("12", 2, tryMaster = true)))
    }

    @Test
    fun threeUpperRedClearsDoNotReplaceTheWholeRangeButACachedMajorityCan() {
        val low = (1..18).map { song(it, red = "10") }
        val high = (19..28).map { song(it) }
        val songs = low + high + song(30, red = "9", purple = "11+")
        val hints = tags(songs, trials = mapOf(30 to TrialSample()))
        val input = RatingInput(
            songs = songs, recordsByKey = records((1..8).toList() + listOf(19, 20, 21, 30)), tags = hints, hasScores = true
        )
        val mixed = PracticePicker.page(null, input)
        assertEquals("10", mixed.query.level)
        assertEquals(listOf(2, 2, 2), mixed.rows.map { it.index })
        assertTrue(candidates(mixed).all { it.index == 2 && it.ds == 10.0 })

        // The same colour's full history still has more low clears, but ten of fifteen best rows are high reds.
        val purple = records((1..5).toList(), index = 3)
        val withBest = RatingInput(
            songs = songs, recordsByKey = records((1..28).toList()) + purple,
            best50 = Best50Summary(records((19..28).toList()).values + purple.values, emptyList()),
            tags = hints, hasScores = true
        )
        val majority = PracticePicker.page(null, withBest)
        assertEquals("12", majority.query.level)
        assertEquals(listOf(2, 2, 3), majority.rows.map { it.index })
    }

    @Test
    fun duplicateEvidenceAndWrongTypeAreIgnored() {
        val songs = (1..6).map { song(it) } + song(30, red = "9", purple = "11")
        val hints = tags(songs, mapOf(30 to listOf("定拍")), trials = mapOf(30 to TrialSample()))
        val scores = records(listOf(1)) + ("30_2" to ProberRecord(
            achievements = 99.0, ds = 9.0, levelIndex = 2, songId = 30, title = "Song 30", type = "DX"
        ))
        val input = RatingInput(
            songs = songs + listOf(songs[0], songs[0]), recordsByKey = scores, tags = hints, hasScores = true
        )
        val original = PracticePicker.page(null, input)
        assertNull(original.preview.suggestion)
        assertFalse("紫谱入门" in original.preview.hint)
        assertEquals(listOf(2, 2, 2), original.rows.map { it.index })
        val trial = requireNotNull(PracticePicker.trial(songs[6], input))
        assertNull(trial.row.redLevel)
    }

    @Test
    fun noSubstitutionForUnknownRiskyOrExcludedTrialCharts() {
        val songs = listOf(731, 11135, 20, 21, 22, 23, 24).map { song(it, red = "9", purple = "11") }
        val hints = tags(songs, mapOf(
            731 to listOf("错位"), 11135 to listOf("定拍"), 20 to listOf("星星", "散点"), 21 to listOf("一笔画"),
            22 to listOf("双押接三角", "定拍"), 23 to listOf("定拍"), 24 to listOf("散点")
        ), trials = listOf(731, 11135, 20, 21, 22, 23).associateWith { TrialSample() })
        val input = RatingInput(songs = songs, tags = hints, excluded = setOf("23_3"))
        assertTrue(songs.all { PracticePicker.trial(it, input) == null })
    }

    @Test
    fun measuredUntaggedPurpleTwelveCanBeTriedButTagsAloneCannotAdmitAChart() {
        val songs = (4..8).map { song(it, red = "9", purple = if (it == 4) "12" else "11") }
        val hints = tags(songs, mapOf(5 to listOf("散点")), trials = mapOf(
            4 to TrialSample(), 6 to TrialSample(), 7 to TrialSample(inserted = 5), 8 to TrialSample()
        ))
        val input = RatingInput(
            songs = songs, recordsByKey = records(listOf(8), index = 3), tags = hints,
            excluded = setOf("6_3"), hasScores = true
        )
        val trials = songs.mapNotNull { PracticePicker.trial(it, input) }
        assertEquals(listOf(ChartRef(songs[0], 3)), trials.map { it.row.ref })
        assertEquals("12", trials.single().row.level)
        assertTrue(trials.single().row.labels.isEmpty())
        val queued = RatingInput(
            songs = songs, recordsByKey = records(listOf(8), index = 3), tags = hints,
            excluded = setOf("6_3"), hasScores = true, queued = setOf(ChartRef(songs[0], 3))
        )
        assertNull(PracticePicker.trial(songs[0], queued))
    }

    @Test
    fun trialOrderUsesFamiliarityThenInsertionSharePeakConstantAndStableID() {
        val songs = (30..35).map {
            song(it, red = "9", purple = if (it == 31 || it == 32) "11" else "12")
        }
        val hints = tags(songs, trials = mapOf(
            30 to TrialSample(heads = 100, inserted = 2, peak = 13), 31 to TrialSample(heads = 20, inserted = 1, peak = 5),
            32 to TrialSample(), 33 to TrialSample(), 34 to TrialSample(), 35 to TrialSample(inserted = 4, peak = 18)
        ))
        val input = RatingInput(songs = songs, recordsByKey = records(listOf(35)), tags = hints, hasScores = true)
        val ordered = songs.mapNotNull { PracticePicker.trial(it, input) }.sortedWith(PracticePicker.trialOrder)
        assertEquals(listOf(35, 30, 32, 34, 33, 31), ordered.map { it.row.song.numericId })
        assertEquals("9", ordered.first().row.redLevel)
        assertEquals("同曲红谱 9 有成绩 · 起滑前插键较少", ordered.first().row.detail)
        val zeroInserted = song(40, red = "9", purple = "11")
        val cleanHints = tags(listOf(zeroInserted), trials = mapOf(40 to TrialSample(inserted = 0)))
        val clean = requireNotNull(PracticePicker.trial(zeroInserted, RatingInput(songs = listOf(zeroInserted), tags = cleanHints)))
        assertNull(clean.row.redLevel)
        assertEquals("起滑前未见插键", clean.row.detail)
    }

    @Test
    fun legacyQueryAndOverflowingCursorsRemainUsable() {
        val old = Json.decodeFromString<PracticeQuery>("""{"level":"12","index":2,"batch":6,"tryMaster":true}""")
        assertNull(old.trialOffset)
        val next = old.nextBatch(stride = 2)
        assertEquals(1, next.trialOffset)
        assertEquals(next, Json.decodeFromString<PracticeQuery>(Json.encodeToString(next)))
        val wrapped = PracticeQuery("12", 2, batch = Int.MAX_VALUE, tryMaster = true, trialOffset = Int.MAX_VALUE).nextBatch()
        assertEquals(0, wrapped.batch)
        assertEquals(0, wrapped.trialOffset)
    }

    @Test
    fun masterPracticeStaysAtOneGrade() {
        val songs = (1..6).map { song(it) }
        val hints = tags(songs, mapOf(1 to listOf("轴三角"), 2 to listOf("轴交互"), 3 to listOf("错位")))
        val input = RatingInput(songs = songs, recordsByKey = records((1..5).toList(), index = 3), tags = hints, hasScores = true)
        val page = PracticePicker.page(null, input)
        assertTrue(page.query.isAutomatic)
        assertEquals("13", page.query.level)
        assertEquals(3, page.query.index)
        assertTrue(page.rows.all { it.index == 3 && it.level == "13" })
    }

    @Test
    fun sharedTitlesNeverTransferFamiliarity() {
        val held = song(1)
        val version = song(2, name = held.title)
        val namesake = song(3, name = held.title, artist = "Other")
        val input = RatingInput(songs = listOf(held, version, namesake), recordsByKey = records(listOf(1)), hasScores = true)
        assertEquals("12", requireNotNull(PracticePicker.chart(held, 3, input)).redLevel)
        assertNull(requireNotNull(PracticePicker.chart(version, 3, input)).redLevel)
        assertNull(requireNotNull(PracticePicker.chart(namesake, 3, input)).redLevel)
    }

    @Test
    fun automaticOptionsRoundTripWithoutPinningAnInferredGrade() {
        val original = PracticeQuery.automatic()
        val next = original.nextBatch()
        val decoded = Json.decodeFromString<PracticeQuery>(Json.encodeToString(next))
        assertEquals(next, decoded)
        assertTrue(decoded.matchesFilters(original))
        val old = legacyAutomatic(ChartStyle.STARS, pushOnly = true, batch = 3)
        assertEquals(1, setOf(decoded, old).size)
        assertTrue(old.matchesFilters(original))
        val songs = (1..6).map { song(it) }
        val input = RatingInput(songs = songs, recordsByKey = records(listOf(1, 2, 3)), hasScores = true)
        val initial = PracticePicker.page(null, input)
        assertEquals(PracticeQuery.automatic(), initial.tileFilters)
        val yellow = RatingInput(songs = songs, recordsByKey = records(listOf(1, 2, 3), index = 1), hasScores = true)
        val moved = PracticePicker.page(initial.nextBatch, yellow)
        assertEquals(1, moved.query.index)
        assertEquals(initial.tileFilters, moved.tileFilters)
    }

    @Test
    fun legacyStylesDoNotChangeDeckTrialsOrPaging() {
        val songs = (1..40).map { song(it) } + song(50, red = "9", purple = "11+")
        val input = RatingInput(
            songs = songs, recordsByKey = records(listOf(1, 2, 3)), tags = tags(songs, trials = mapOf(50 to TrialSample())),
            excluded = setOf("39_2"), hasScores = true, queued = setOf(ChartRef(songs[39], 2))
        )
        fun request(query: PracticeQuery) = RatingDeckQuery("test", 1, RatingBoard(practice = query), input)
        for (pushOnly in listOf(false, true)) {
            val base = request(PracticeQuery.automatic())
            val expected = requireNotNull(RatingDeck.project(base, input).practice)
            assertEquals(listOf(2, 2, 3), expected.rows.map { it.index })
            assertEquals(30, candidates(expected).size)
            assertTrue(expected.nextList != null)
            for (style in ChartStyle.entries) {
                val old = request(legacyAutomatic(style, pushOnly))
                assertEquals(base, old)
                val page = requireNotNull(RatingDeck.project(old, input).practice)
                assertEquals(candidates(expected).map { it.ref }, candidates(page).map { it.ref })
                assertEquals(expected.nextBatch, page.nextBatch)
                assertEquals(expected.nextList, page.nextList)
                assertFalse("\"style\"" in Json.encodeToString(page.nextBatch))
            }
        }
    }

    @Test
    fun goalRowsKeepOnlyStylesVerifiedAgainstTheExactChart() {
        val songs = (1..3).map { song(it) }
        val pack = tags(listOf(songs[0], songs[1], song(3, name = "Previous title")),
            mapOf(1 to listOf("星星"), 2 to listOf("星星", "键盘"), 3 to listOf("星星")))
        val items = songs.map { LevelCheckChartItem(it, it.resolvedCharts[3]) }
        val input = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId },
            levelBuckets = mapOf("13" to listOf(LevelCheckDSBucket(13.0, items))), tags = pack, hasScores = true
        )
        val board = RatingBoard(checklists = listOf(ChecklistGoal(false, "13", CheckDisplayMode.FC)))
        val query = RatingDeckQuery("test", 1, board, input)
        val rows = RatingLineup.make(RatingDeck.project(query, input), input)[0].rows
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.goalMode == CheckDisplayMode.FC })
        val tagged = rows.first { it.song.numericId == 1 }
        assertEquals(ChartStyle.STARS, tagged.style)
        assertTrue(ChartStyle.STARS.title in tagged.accessibilityLabel)
        assertTrue(rows.filter { it.song.numericId != 1 }.all { it.style == null })
    }

    @Test
    fun relativeStyleEvidenceNeedsSeveralIndependentComparableChartsOnBothSides() {
        fun sample(id: Int, style: ChartStyle?, score: Int, index: Int = 3, ds: Int = 130) =
            AutomaticPractice.Sample(id, index, "13", ds, score, style, inBest = false)
        val own = (1..3).map { sample(it, ChartStyle.STARS, 997_000) }
        val peers = (4..6).map { sample(it, ChartStyle.KEYBOARD, 987_000) }
        fun bias(values: List<AutomaticPractice.Sample>, style: ChartStyle = ChartStyle.STARS) =
            AutomaticPractice.affinity(style, 3, 130, values)
        assertEquals(1, bias(own + peers))
        assertEquals(-1, bias(own + peers, ChartStyle.KEYBOARD))
        assertEquals(0, bias(List(10) { own[0] } + peers))
        assertEquals(0, bias(own + peers[0]))
        assertEquals(0, bias(own + (4..6).map { sample(it, null, 987_000) }))
        assertEquals(0, bias(own + (4..6).map { sample(it, ChartStyle.KEYBOARD, 987_000, 2) }))
        assertEquals(0, bias(own + (4..6).map { sample(it, ChartStyle.KEYBOARD, 987_000, 3, 135) }))
        assertEquals(0, bias(own + (4..6).map { sample(it, ChartStyle.KEYBOARD, 987_000, 3, 133) }))
        assertEquals(0, bias(own + (4..6).map { sample(it, ChartStyle.KEYBOARD, 996_900) }))
        val oneHigh = listOf(
            sample(1, ChartStyle.STARS, 1_005_000), sample(2, ChartStyle.STARS, 987_000), sample(3, ChartStyle.STARS, 987_000)
        )
        assertEquals(0, bias(oneHigh + peers))
    }

    @Test
    fun automaticStyleVotesMoveUnplayedNeighboursWithoutInventingUnknownStyles() {
        val songs = (1..12).map { song(it) }
        val labels = mapOf(
            1 to listOf("星星"), 2 to listOf("星星"), 3 to listOf("星星"), 4 to listOf("错位", "散点"),
            5 to listOf("错位", "散点"), 6 to listOf("错位", "散点"), 7 to listOf("星星"), 8 to listOf("星星"),
            9 to listOf("错位", "散点"), 10 to listOf("错位", "散点"), 11 to listOf("星星", "键盘")
        )
        val hints = tags(songs, labels)
        fun input(star: Double, mixed: Double, known: Boolean = true): RatingInput {
            val scores = records(listOf(1, 2, 3), index = 3, achievement = star) +
                records(listOf(4, 5, 6), index = 3, achievement = mixed)
            return RatingInput(
                songs = songs, recordsByKey = scores, tags = if (known) hints else ChartTagIndex.empty, hasScores = true
            )
        }
        val strong = input(99.5, 98.0)
        val first = PracticePicker.page(null, strong)
        val firstList = candidates(first)
        assertEquals(listOf(8, 7), first.rows.take(2).map { it.song.numericId })
        assertEquals(12, firstList.size)
        assertTrue(first.rows.all { it.labels.isEmpty() && it.detail == null })
        val reversed = PracticePicker.page(null, input(98.0, 99.5))
        assertEquals(listOf(10, 9), reversed.rows.take(2).map { it.song.numericId })
        val restored = PracticePicker.page(legacyAutomatic(ChartStyle.STARS), strong)
        val restoredList = candidates(restored)
        assertEquals(firstList.map { it.ref }, restoredList.map { it.ref })
        assertEquals(setOf(1, 2, 3, 7, 8), restoredList.filter { it.style == ChartStyle.STARS }.map { it.song.numericId }.toSet())
        assertEquals(setOf(4, 5, 6, 9, 10), restoredList.filter { it.style == ChartStyle.MIXED }.map { it.song.numericId }.toSet())
        assertEquals(setOf(11, 12), restoredList.filter { it.style == null }.map { it.song.numericId }.toSet())
        val pushing = PracticePicker.page(legacyAutomatic(ChartStyle.KEYBOARD, pushOnly = true), strong)
        val pushingList = candidates(pushing)
        assertEquals(firstList.map { it.ref }, pushingList.map { it.ref })
        assertTrue(pushingList.all { it.gainTier != null })
        val unknown = input(99.5, 98.0, known = false)
        val unclassified = PracticePicker.page(legacyAutomatic(ChartStyle.STAMINA), unknown)
        assertEquals(3, unclassified.rows.size)
        assertTrue(candidates(unclassified).all { it.style == null })
    }

    @Test
    fun strongExpertClearsKeepExpertRecommendationsBelowThirteen() {
        val red = (1..5).map { song(it, red = "13") }
        val lower = (6..10).map { song(it, red = "12+") }
        for (ids in listOf(listOf(1, 2, 3), listOf(6, 7, 8))) {
            val input = RatingInput(songs = red + lower, recordsByKey = records(ids, achievement = 100.5), hasScores = true)
            val page = PracticePicker.page(null, input)
            val list = candidates(page)
            assertEquals(3, page.rows.size)
            assertEquals((6..10).toSet(), list.map { it.song.numericId }.toSet())
            assertTrue(list.all { it.index == 2 && it.ds < 13.0 })
        }
    }

    @Test
    fun moderateExplorationAndAutomaticExclusionsAreAppliedBeforePaging() {
        val songs = (1..5).map { song(it) } + listOf(
            song(6).copy(ds = listOf(3.0, 7.0, 12.2, 13.0, 14.0)), song(7, red = "12+"),
            song(8), song(9), song(10), song(11), song(12), song(13).copy(isDisabled = true),
            song(14, genre = MaimaiConstants.GENRE_UTAGE)
        )
        val scores = records(listOf(1, 2, 3), achievement = 98.0) + mapOf(
            "8_2" to ProberRecord(achievements = Double.NaN, ds = 12.0, levelIndex = 2, songId = 8, title = "", type = "SD"),
            "9_2" to ProberRecord(achievements = 91.0, ds = 12.0, levelIndex = 2, songId = 9, title = "", type = "DX")
        )
        val conflict = ProberRecord(achievements = 90.0, ds = 12.0, levelIndex = 2, songId = 10, title = "", type = "DX")
        val input = RatingInput(
            songs = songs, recordsByKey = scores, best50 = Best50Summary(listOf(conflict), emptyList()),
            excluded = setOf("11_2"), hasScores = true, queued = setOf(ChartRef(songs[11], 2))
        )
        val page = PracticePicker.page(null, input)
        val list = candidates(page)
        assertEquals(listOf(5, 4, 6), page.rows.map { it.song.numericId })
        assertEquals((1..6).toSet(), list.map { it.song.numericId }.toSet())
        assertTrue(list.all { it.index == 2 })
    }

    @Test
    fun automaticBatchOrderIsStableDistinctAndAnchoredBeforeQueueRemoval() {
        val songs = (1..10).map { song(it) } + listOf(song(11, name = "Song 10"), song(12, name = "Song 10", artist = "Other"))
        fun input(catalog: List<SongData>, queue: Set<ChartRef> = emptySet()) = RatingInput(
            songs = catalog, recordsByKey = records(listOf(1, 2, 3)), hasScores = true, queued = queue
        )
        var query = PracticeQuery.automatic()
        repeat(12) {
            val page = PracticePicker.page(query, input(songs))
            val list = candidates(page)
            val before = page.rows.map { it.ref }
            assertTrue(page.canRefresh)
            assertEquals(11, list.size)
            assertEquals(before, list.take(3).map { it.ref })
            assertEquals(before, PracticePicker.page(query, input(songs.reversed())).rows.map { it.ref })
            val queued = input(songs, setOf(before.first()))
            val held = PracticePicker.page(query, queued)
            val heldList = candidates(held)
            val names = songs.filter { ChartRef(it, 2) !in queued.queued }.map { it.title to it.basicInfo.artist }
            assertEquals(names.toSet().size, heldList.size)
            assertTrue(held.rows.map { it.ref }.containsAll(before.drop(1)))
            assertTrue(heldList.none { it.ref in queued.queued })
            val next = PracticePicker.page(held.nextBatch, queued)
            assertTrue(held.rows.map { it.ref }.intersect(next.rows.map { it.ref }.toSet()).isEmpty())
            query = page.nextBatch
        }
    }

    @Test
    fun queuedEditionFallsBackToTheOtherExactChartWithoutMovingItsSongSlot() {
        val constants = listOf(3.0, 7.0, 11.9, 13.0, 14.0)
        val sd = song(145, red = "11+", name = "Starlight Disco").copy(ds = constants)
        val dx = song(10145, red = "11+", name = sd.title, type = "DX").copy(ds = constants)
        val songs = (1..9).map { song(it, red = "11+").copy(ds = constants) } + listOf(sd, dx)
        val selected = ChartRef(dx, 2)
        val replacement = ChartRef(sd, 2)
        fun input(vararg queue: ChartRef) = RatingInput(
            songs = songs, recordsByKey = records(listOf(1, 2, 3)), hasScores = true, queued = queue.toSet()
        )
        val before = PracticePicker.page(null, input())
        assertEquals(selected, before.rows.first().ref)
        assertEquals(10, candidates(before).size)
        val after = PracticePicker.page(null, input(selected))
        assertEquals(replacement, after.rows.first().ref)
        assertEquals(candidates(before).drop(1).map { it.ref }, candidates(after).drop(1).map { it.ref })
        assertEquals(before.nextBatch, after.nextBatch)
        val following = PracticePicker.page(after.nextBatch, input(selected))
        assertTrue(after.rows.map { it.song.title }.intersect(following.rows.map { it.song.title }.toSet()).isEmpty())
        assertEquals(selected, PracticePicker.page(null, input(replacement, ChartRef(dx, 3))).rows.first().ref)
        val neither = PracticePicker.page(null, input(replacement, selected))
        val neitherList = candidates(neither)
        assertEquals(9, neitherList.size)
        assertFalse(neitherList.any { it.song.title == sd.title })
    }

    @Test
    fun queuedTrialAndRegularSlotsUseOnlyValidAlternativesAndKeepTwoExpertSongs() {
        val shared = song(30, purple = "11")
        val songs = (1..8).map { song(it) } + shared
        val hints = tags(songs, trials = mapOf(30 to TrialSample()))
        val red = ChartRef(shared, 2)
        val purple = ChartRef(shared, 3)
        fun input(playedRed: Boolean, queued: Set<ChartRef> = emptySet()) = RatingInput(
            songs = songs, recordsByKey = records(if (playedRed) listOf(1, 2, 3, 30) else listOf(1, 2, 3)),
            tags = hints, hasScores = true, queued = queued
        )
        val trial = PracticePicker.page(null, input(true))
        assertEquals(purple, trial.rows.last().ref)
        val fallback = PracticePicker.page(null, input(true, setOf(purple)))
        assertEquals(red, fallback.rows.last().ref)
        assertEquals(trial.rows.take(2).map { it.ref }, fallback.rows.take(2).map { it.ref })
        assertEquals(red, PracticePicker.page(null, input(false)).rows.first().ref)
        val bridge = PracticePicker.page(null, input(false, setOf(red)))
        assertEquals(listOf(2, 2, 3), bridge.rows.map { it.index })
        assertEquals(purple, bridge.rows.last().ref)
        assertEquals(1, candidates(bridge).count { it.song.id == shared.id })
        val queue = setOf(red) + songs.take(7).map { ChartRef(it, 2) }
        val scarce = PracticePicker.page(null, input(false, queue))
        assertEquals(listOf(ChartRef(songs[7], 2)), scarce.rows.map { it.ref })
    }

    @Test
    fun automaticTrialRequiresIndependentMeasurementsAndNeverStacksAfterQueueChanges() {
        val reds = (1..15).map { song(it, red = if (it <= 5) "13" else "12+") }
        val purple = (20..25).map { song(it, red = "9", purple = "11") }
        val stale = song(26, red = "9", purple = "11").copy(ds = listOf(3.0, 7.0, 9.0, 13.4, 14.0))
        val songs = reds + purple + stale
        val scores = records(listOf(1, 2, 3, 4, 5))
        fun input(hints: ChartTagIndex = ChartTagIndex.empty, queued: Set<ChartRef> = emptySet()) =
            RatingInput(songs = songs, recordsByKey = scores, tags = hints, hasScores = true, queued = queued)
        val plain = PracticePicker.page(null, input())
        assertTrue(candidates(plain).all { it.index == 2 })
        val hints = tags(songs, mapOf(20 to listOf("星星")), trials = (20..26).associateWith { TrialSample() })
        val first = PracticePicker.page(null, input(hints))
        val firstList = candidates(first)
        assertEquals(listOf(2, 2, 3), first.rows.map { it.index })
        assertFalse(firstList.any { it.song.numericId == 20 || it.song.numericId == 26 })
        val queued = input(hints, firstList.filter { it.index == 2 }.take(3).map { it.ref }.toSet())
        var query = first.query
        repeat(10) {
            val page = PracticePicker.page(query, queued)
            assertEquals(3, page.rows.size)
            assertEquals(listOf(2, 2), page.rows.take(2).map { it.index })
            assertFalse(page.rows.any { it.index == 3 && it.ds >= 12.6 })
            assertTrue(page.rows.none { it.ref in queued.queued })
            val next = PracticePicker.page(page.nextBatch, queued)
            assertTrue(page.rows.map { it.ref }.intersect(next.rows.map { it.ref }.toSet()).isEmpty())
            query = page.nextBatch
        }
    }

    @Test
    fun whiteOnlyHistoryStaysWhiteAndCachedPurpleScoresRemainIndependent() {
        val songs = (1..15).map { song(it) }
        val white = records((1..15).toList(), index = 4)
        val initial = RatingInput(songs = songs, recordsByKey = white, hasScores = true)
        val whitePage = PracticePicker.page(null, initial)
        assertEquals(listOf(4, 4, 4), whitePage.rows.map { it.index })
        assertEquals("14", whitePage.query.level)
        assertTrue(candidates(whitePage).all { it.index == 4 && it.achievement == 91.0 })
        val mixed = white + records(listOf(1))
        assertEquals(2, PracticePicker.page(null, RatingInput(songs = songs, recordsByKey = mixed, hasScores = true)).query.index)
        val best = records((1..15).toList(), index = 3, achievement = 99.0)
        val input = RatingInput(
            songs = songs, recordsByKey = mixed, best50 = Best50Summary(best.values.toList(), emptyList()), hasScores = true
        )
        val active = PracticePicker.page(null, input)
        assertEquals(listOf(3, 3, 3), active.rows.map { it.index })
        assertTrue(candidates(active).all { it.achievement == 99.0 })
    }

    @Test
    fun sparseWhiteClearsCannotRaiseTheRangeOrBorrowAnotherColour() {
        val songs = listOf(14.0, 14.5, 14.1, 14.0).mapIndexed { offset, ds ->
            song(offset + 1).copy(ds = listOf(3.0, 7.0, 12.0, 13.0, ds))
        }
        for (count in 1..2) {
            val catalog = songs + List(80) { songs[0] }
            val scores = records((1..count).toList(), index = 4, achievement = 100.5)
            val input = RatingInput(songs = catalog, recordsByKey = scores, hasScores = true)
            val page = PracticePicker.page(null, input)
            assertEquals(listOf(1, 4), candidates(page).map { it.song.numericId }.sorted())
            assertTrue(page.rows.all { it.index == 4 && it.ds == 14.0 })
            assertNull(page.preview.suggestion)
            val queued = RatingInput(
                songs = catalog, recordsByKey = scores, hasScores = true, queued = page.rows.map { it.ref }.toSet()
            )
            assertTrue(PracticePicker.page(null, queued).rows.isEmpty())
        }
    }

    @Test
    fun practiceGroupsShareTheCurrentHandAndRotateBeyondTheThirtyRowWindow() {
        val songs = (1..40).map { song(it) }
        val input = RatingInput(
            songs = songs, recordsByKey = records(listOf(1, 2, 3)), excluded = setOf("39_2"),
            hasScores = true, queued = setOf(ChartRef(songs[39], 2))
        )
        var cursor = PracticeQuery.automatic()
        val visited = mutableSetOf<ChartRef>()
        var previous = emptySet<ChartRef>()
        repeat(13) {
            val page = PracticePicker.page(cursor, input)
            assertEquals(listOf("优先推荐", "常规推荐", "备选"), page.groups.map { it.title })
            assertEquals(listOf(6, 9, 15), page.groups.map { it.rows.size })
            val ordered = page.groups.flatMap { it.rows }
            assertEquals(30, ordered.map { it.ref }.toSet().size)
            assertEquals(page.tileRows.map { it.ref }, ordered.take(3).map { it.ref })
            assertEquals(page.tileRows.map { it.gainTier }, ordered.take(3).map { it.gainTier })
            assertTrue(ordered.all { it.index == 2 && it.song.numericId <= 38 && it.goalMode == null })
            val hand = page.tileRows.map { it.ref }.toSet()
            assertTrue(previous.intersect(hand).isEmpty())
            visited += hand
            previous = hand
            cursor = page.nextBatch
        }
        assertEquals(38, visited.size)
    }

    @Test
    fun fullListRefreshSkipsShownSongsAndStopsWhenEverythingFits() {
        val songs = (1..72).map { song(it) }
        val blocked = listOf(2, 12, 18, 33).map { ChartRef(songs[it], 2) }.toSet()
        val input = RatingInput(songs = songs, recordsByKey = records(listOf(1, 2, 3)), hasScores = true, queued = blocked)
        val first = PracticePicker.page(PracticeQuery.automatic(), input)
        val second = PracticePicker.page(requireNotNull(first.nextList), input)
        val secondList = candidates(second)
        val old = candidates(first).map { it.ref }.toSet()
        val fresh = secondList.map { it.ref }.toSet()
        assertEquals(60, (old + fresh).size)
        assertTrue(blocked.intersect(fresh).isEmpty())
        assertEquals(second.tileRows.map { it.ref }, secondList.take(3).map { it.ref })
        val short = PracticePicker.page(PracticeQuery.automatic(), RatingInput(songs = songs.take(30)))
        assertNull(short.nextList)
        assertTrue(short.canRefresh)
    }

    @Test
    fun guestPracticeKeepsTheOldRankCutoffsWithoutEmptyBandsOrFictitiousGains() {
        for (size in 0..31) {
            val input = RatingInput(songs = (0 until size).map { song(it + 1) })
            val page = PracticePicker.page(null, input)
            val count = minOf(size, 30)
            val expected = (0 until count).map { ScoreRecommender.tier(it, count, 100.0).subtitle }
            assertEquals(expected, page.groups.flatMap { group -> List(group.rows.size) { group.title } })
            assertTrue(page.groups.all { it.rows.isNotEmpty() })
            assertEquals(minOf(3, size), page.rows.size)
            assertTrue(candidates(page).all { it.gainTier == null && it.goalMode == null })
        }
    }

    @Test
    fun gainTierIsTheFirstPositiveMilestoneForTheExactBucketAndRecord() {
        val songs = (1..7).map { song(it, isNew = it == 7) }
        fun score(id: Int, value: Double, ds: Double = 12.0) =
            ProberRecord(achievements = value, ds = ds, levelIndex = 2, songId = id, title = "Test", type = "SD")
        val scores = mapOf(
            "1_2" to score(1, 98.46), "2_2" to score(2, 99.0), "3_2" to score(3, 100.5),
            "4_2" to score(4, 97.0), "5_2" to score(5, 100.0)
        )
        val floor = (101..132).map { score(it, 97.0, 12.6) }
        val cache = Best50Summary(listOf(score(3, 100.5), score(5, 100.0), score(2, 99.0)) + floor, emptyList())
        val input = RatingInput(songs = songs, recordsByKey = scores, best50 = cache, hasScores = true)
        val page = PracticePicker.page(null, input)
        val list = candidates(page)
        assertEquals(7, list.size)
        for (row in list) {
            val charts = requireNotNull(ScoreRecommender.pushPotential(row.song, scores, cache)).charts
            val own = charts.first { it.chart.index == row.index }
            assertEquals(own.tiers.firstOrNull(), row.gainTier)
        }
        val byID = list.associateBy { it.song.numericId }
        assertEquals("SS+", byID.getValue(2).gainTier?.label)
        assertNull(byID.getValue(3).gainTier)
        assertEquals("SSS+", byID.getValue(5).gainTier?.label)
        assertEquals("SS", byID.getValue(6).gainTier?.label)
        assertEquals(3, byID.getValue(6).gainTier?.gain)
        assertEquals("S", byID.getValue(7).gainTier?.label)
        assertTrue(page.rows.all { it.gainTier != null })
        val guest = PracticePicker.page(null, RatingInput(songs = songs))
        assertTrue(candidates(guest).all { it.gainTier == null })
    }

    @Test
    fun gainPriorityUsesBasicAndAdvancedConstantsWithoutBorrowingStyles() {
        val songs = (1..6).map { song(it, isNew = it > 4) }
        val hints = tags(songs, mapOf(1 to listOf("星星"), 5 to listOf("星星")))
        val query = PracticeQuery.automatic()
        for (index in 0..1) {
            val ds = songs[0].ds[index]
            fun score(id: Int, achievement: Double) = ProberRecord(
                achievements = achievement, ds = ds, levelIndex = index, songId = id, title = "Test", type = "SD"
            )
            val scores = mapOf("1_$index" to score(1, 99.0), "2_$index" to score(2, 98.0), "4_$index" to score(4, 100.5))
            val floor = (101..135).map { score(it, 100.5) }
            fun input(old: List<ProberRecord>, fresh: List<ProberRecord>) = RatingInput(
                songs = songs, recordsByKey = scores, best50 = Best50Summary(old, fresh), tags = hints, hasScores = true
            )
            val first = input(listOf(score(1, 99.0)), floor.take(15))
            val old = PracticePicker.page(query, first)
            val oldList = candidates(old)
            assertEquals(setOf(1, 2, 3), old.rows.map { it.song.numericId }.toSet())
            assertTrue(oldList.all { it.index == index && it.ds == ds && it.style == null })
            assertEquals("SS+", oldList.first { it.song.numericId == 1 }.gainTier?.label)
            assertTrue(old.rows.all { (it.gainTier?.gain ?: 0) > 0 })
            val restored = PracticePicker.page(legacyAutomatic(ChartStyle.STARS, pushOnly = true), first)
            assertEquals(oldList.map { it.ref }, candidates(restored).map { it.ref })
            val fresh = PracticePicker.page(query, input(floor, floor.take(14)))
            assertEquals(setOf(5, 6), fresh.rows.take(2).map { it.song.numericId }.toSet())
            assertTrue(candidates(fresh).all { it.index == index && it.style == null })
        }
    }

    @Test
    fun gainPriorityUsesTheActualBucketAndAllowsMoreThanFivePoints() {
        val songs = (1..8).map { song(it, isNew = it > 6) }
        val scores = records(listOf(1, 2, 3, 4, 5), index = 3, achievement = 99.0) +
            records(listOf(6), index = 3, achievement = 100.5)
        fun bucket(size: Int, ds: Double) = (1..size).map {
            ProberRecord(achievements = 100.5, ds = ds, levelIndex = 3, songId = 100 + it, title = "Floor", type = "SD")
        }
        val query = PracticeQuery.automatic()
        fun input(b35: List<ProberRecord>, b15: List<ProberRecord>, hasScores: Boolean = true) =
            RatingInput(songs = songs, recordsByKey = scores, best50 = Best50Summary(b35, b15), hasScores = hasScores)
        val initial = input(bucket(35, 12.0), bucket(15, 14.0))
        val first = PracticePicker.page(query, initial)
        val firstList = candidates(first)
        assertEquals((1..5).toSet(), firstList.take(5).map { it.song.numericId }.toSet())
        for (row in firstList.take(5)) {
            val potential = requireNotNull(ScoreRecommender.pushPotential(row.song, scores, initial.best50))
            assertTrue(potential.charts.first { it.chart.index == row.index }.maxGain > 5)
        }
        val second = PracticePicker.page(query, input(bucket(35, 14.0), bucket(14, 14.0)))
        assertEquals(setOf(7, 8), second.rows.take(2).map { it.song.numericId }.toSet())
        assertTrue(PracticePicker.page(query, input(emptyList(), emptyList(), false)).rows.isNotEmpty())
    }
}
