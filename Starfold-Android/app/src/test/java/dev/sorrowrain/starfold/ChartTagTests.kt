package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartStyle
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongChartSelection
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.FeedbackCategory
import dev.sorrowrain.starfold.services.FeedbackDraft
import dev.sorrowrain.starfold.services.FeedbackService
import dev.sorrowrain.starfold.services.MaimaiAPI
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.ScoreRecommender
import dev.sorrowrain.starfold.services.SongFilter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChartTagTests {
    private val root = generateSequence(File(".").canonicalFile) { it.parentFile }
        .first { it.resolve("shared_test_vectors").isDirectory }
    private val tags = ChartTagIndex.decode(root.resolve("shared_test_vectors/chart_tags_v1_sample.json").readText())

    private fun song(
        id: Int = 1, type: String = "SD", title: String = "Fixture", level: String = "13+",
        notes: List<Int> = listOf(1, 2, 3, 4), genre: String = "Test", constant: Double = 13.8
    ) = SongData(
        basicInfo = SongData.BasicInfo("", 120, "", genre, false, title, ""),
        charts = List(5) { SongData.RawChart("", notes) },
        ds = listOf(5.0, 11.0, 11.0, constant, 14.0), id = id.toString(),
        level = listOf("5", "11", "11", level, "14"), title = title, type = type
    )

    @Serializable
    private data class Sample(
        val id: Int, val type: String, val notes: List<Int>, val style: ChartStyle?,
        val configurations: List<String>, val invalid: Boolean = false
    )

    @Serializable
    private data class Pack(val charts: List<Sample>)

    @Test
    fun styleRangeIncludesOnlyMasterElevenPlusThroughThirteenPlus() {
        val bands = listOf("11" to 11.5, "11+" to 11.6, "12" to 12.0, "12+" to 12.6,
            "13" to 13.0, "13+" to 13.9, "14" to 14.0)
        for ((level, constant) in bands) {
            val fixture = """
                {"version":1,"terms":{"star":"星星","off":"错位"},"charts":[
                    {"id":1,"type":"SD","index":3,"title":"Fixture","level":"$level",
                     "notes":[100,5,30,5],"tags":["star","off"],"reference":true}
                ]}
            """
            val hints = ChartTagIndex.decode(fixture)
            val chart = song(level = level, notes = listOf(100, 5, 30, 5), constant = constant)
            val match = requireNotNull(hints.lookup(chart, 3))
            val expected = if (level == "11" || level == "14") null else ChartStyle.STARS
            assertEquals(level, expected, match.style)
            assertEquals(level, listOf("错位"), match.configurations)
            val input = RatingInput(songs = listOf(chart), tags = hints)
            assertEquals(level, expected, requireNotNull(PracticePicker.chart(chart, 3, input)).style)
            val detail = requireNotNull(hints.detail(chart, 3, null, conflict = false))
            assertEquals(level, if (expected == null) listOf("错位") else listOf("星星谱", "错位"), detail.displayTags)
        }
    }

    @Test
    fun stylesUseIndependentEvidenceAndOnlySpeakVisibleTags() {
        val text = root.resolve("shared_test_vectors/chart_style_v1_sample.json").readText()
        val index = ChartTagIndex.decode(text)
        assertEquals(listOf("星星谱", "键盘谱", "底力谱", "综合谱"), ChartStyle.entries.map { it.title })
        for (sample in MaimaiAPI.json.decodeFromString<Pack>(text).charts) {
            val chart = song(sample.id, type = sample.type, notes = sample.notes)
            val result = index.lookup(chart, 3)
            if (sample.invalid) {
                assertNull(chart.id, result)
                continue
            }
            val match = requireNotNull(result) { chart.id }
            assertEquals(chart.id, sample.style, match.style)
            assertEquals(chart.id, sample.configurations, match.configurations)
            val visible = listOfNotNull(sample.style?.title) + sample.configurations
            assertEquals(chart.id, visible, match.displayTags)
            assertEquals(chart.id, visible.isNotEmpty(), match.hasVisibleTags)
            val detail = requireNotNull(index.detail(chart, 3, null, conflict = false))
            assertEquals(chart.id, visible, detail.displayTags)
            assertEquals(chart.id, if (visible.isEmpty()) "暂无标签" else visible.joinToString("、"), detail.tagText)
            if (sample.id == 5) {
                assertEquals(listOf("体力", "双押接三角", "疑似错位"), match.labels)
                assertEquals("", match.accessibilityLabel)
            }
        }
    }

    @Test
    fun detailSpeaksStyleFirstAndShowsEveryLabelOnlyOnce() {
        val match = ChartTagIndex.Match(listOf("星星", "转圈"), "紫 13+", "自动识别",
            ChartStyle.STARS, listOf("转圈", "星星谱", "转圈", "扫键"))
        assertEquals(listOf("星星谱", "转圈", "扫键"), match.displayTags)
        assertEquals("紫 13+ 谱面标签，星星谱、转圈、扫键", match.accessibilityLabel)
        val styleOnly = ChartTagIndex.Match(listOf("键盘"), "紫 12+", "参考谱例", ChartStyle.KEYBOARD, emptyList())
        assertTrue(styleOnly.hasVisibleTags)
        assertEquals(listOf("键盘谱"), styleOnly.displayTags)
        assertEquals("紫 12+ 谱面标签，键盘谱", styleOnly.accessibilityLabel)
    }

    @Test
    fun sameTitleAndCoverDoNotShareSlots() {
        val sd = song()
        assertEquals(listOf("扫键"), tags.lookup(sd, 2)?.labels)
        val master = requireNotNull(tags.lookup(sd, 3, expectedType = "SD"))
        assertEquals(listOf("转圈", "错位", "扫键"), master.labels)
        assertEquals("紫 13+ 谱面标签，转圈、错位、扫键", master.accessibilityLabel)
        assertEquals(listOf("错位"), tags.lookup(sd, 4)?.labels)
        val dx = song(10001, type = "DX", notes = listOf(1, 2, 3, 0, 4))
        assertEquals(listOf("扫键", "错位"), tags.lookup(dx, 3)?.labels)
        assertEquals("自动识别", tags.lookup(dx, 3)?.sourceLabel)
        assertNull(tags.lookup(dx, 4))
    }

    @Test
    fun filteredDetailFollowsTheSelectedDifficultyAndEdition() {
        val sd = song()
        val dx = song(10001, type = "DX", notes = listOf(1, 2, 3, 0, 4))
        val query = SongFilter.Query(1, SongFilterCriteria(selectedLevel = "13+"), MaimaiConstants.ServerRegion.CN, emptySet())
        val results = SongFilter.Snapshot(query, listOf(sd))
        val selection = SongChartSelection(sd, results.preferredChartIndex(sd))
        val chart = requireNotNull(selection.chart(sd))
        assertEquals(3, chart.index)
        assertNull(ChartTagIndex.empty.lookup(sd, chart.index))

        assertEquals("参考谱例", tags.lookup(sd, chart.index)?.sourceLabel)
        val switched = requireNotNull(selection.switching(dx))
        val master = requireNotNull(switched.chart(dx))
        assertEquals(listOf("扫键", "错位"), tags.lookup(dx, master.index)?.labels)
        val white = requireNotNull(switched.selecting(4, dx))
        val remaster = requireNotNull(white.chart(dx))
        assertNull(tags.lookup(dx, remaster.index))
        val restored = requireNotNull(white.switching(sd)?.chart(sd))
        assertEquals(listOf("错位"), tags.lookup(sd, restored.index)?.labels)
    }

    @Test
    fun detailTagsDistinguishAnEmptySlotFromAFilteredOrProjectedConflict() {
        val sd = song()
        val valid = ProberRecord(achievements = 99.0, ds = 13.8, levelIndex = 3, songId = 1, title = sd.title, type = "SD")
        val other = valid.copy(type = "DX")
        assertNotNull(tags.lookup(sd, 3, rawRecord = null, conflict = false))
        assertNotNull(tags.lookup(sd, 3, rawRecord = valid, conflict = false))
        assertNull(tags.lookup(sd, 3, rawRecord = other, conflict = false))
        val conflict = ScoreRecommender.hasScoreConflict(
            sd, 3, mapOf("1_3" to valid), Best50Summary(listOf(other), emptyList())
        )
        assertTrue(conflict)
        assertNull(tags.lookup(sd, 3, rawRecord = valid, conflict = conflict))
        assertNull(tags.lookup(sd, 3, rawRecord = null, conflict = conflict))
    }

    @Test
    fun feedbackUsesOnlyTheSelectedStandardChartEvenWhenTagsAreMissing() {
        val sd = song()
        val dx = song(10001, type = "DX", notes = listOf(1, 2, 3, 0, 4))
        fun detail(song: SongData, index: Int) = tags.detail(song, index, null, conflict = false)
        assertEquals("《Fixture》\nSD MAS 13+（ID 1）\n转圈、错位、扫键", detail(sd, 3)?.summary)
        assertEquals("《Fixture》\nDX MAS 13+（ID 10001）\n扫键、错位", detail(dx, 3)?.summary)
        assertEquals("《Fixture》\nDX Re:MAS 14（ID 10001）\n暂无标签", detail(dx, 4)?.summary)
        assertEquals("暂无标签", detail(sd, 0)?.tagText)
        assertEquals("暂无标签", detail(song(5, level = "14+", constant = 14.8), 3)?.tagText)
        assertEquals("暂无标签", detail(song(constant = 0.0), 3)?.tagText)
        assertNull(detail(sd, 5))
        assertNull(detail(song(level = "ALL"), 3))
        assertNull(detail(song(genre = MaimaiConstants.GENRE_UTAGE), 3))
        assertNull(tags.detail(sd, 3, null, conflict = true))
        val wrong = ProberRecord(achievements = 99.0, ds = 13.8, levelIndex = 3, songId = 1, title = sd.title, type = "DX")
        assertNull(tags.detail(sd, 3, wrong, conflict = false))
    }

    @Test
    fun tagFeedbackRequiresACommentAndOnlySendsReviewedContext() {
        val record = ProberRecord(achievements = 98.7654, ds = 13.8, levelIndex = 3, songId = 1, title = "Old", type = "SD")
        val chart = requireNotNull(tags.detail(song(), 3, record, conflict = false))
        fun draft(text: String, detail: ChartTagIndex.Detail?) =
            FeedbackDraft(detail, FeedbackCategory.BUG, text, "contact", "sync log", "crash")
        val empty = draft(" \n ", chart)
        assertNull(empty.message)
        val boundary = "文".repeat(requireNotNull(empty.remaining) - 2) + "🌟"
        assertEquals(4000, draft(boundary, chart).message?.length)
        assertNull(draft(boundary + "字", chart).message)
        val redacted = "code:1 " + "文".repeat(requireNotNull(empty.remaining) - 7)
        assertNull(draft(redacted, chart).message)
        assertEquals(-9, draft(redacted, chart).remaining)
        assertEquals(0, draft(redacted.dropLast(9), chart).remaining)
        val ready = draft("  建议补充标签  ", chart)
        val body = FeedbackService.buildRequestBody(ready.category, requireNotNull(ready.message), ready.contact,
            "1", "17", ready.diagnostics, ready.crashSummary)
        val payload = Json.parseToJsonElement(body.decodeToString()).jsonObject
        assertEquals("suggestion", payload.getValue("category").jsonPrimitive.content)
        assertEquals("【谱面标签反馈】\n${chart.summary}\n\n建议补充标签", payload.getValue("message").jsonPrimitive.content)
        for (key in listOf("contact", "diagnosticsText", "crashSummary")) assertNull(payload[key])
        val standard = draft("设置入口", null)
        assertEquals(FeedbackCategory.BUG, standard.category)
        assertEquals("设置入口", standard.message)
        assertEquals("contact", standard.contact)
        assertEquals("sync log", standard.diagnostics)
        assertEquals("crash", standard.crashSummary)
    }

    @Test
    fun hideAmbiguousStaleOrOutOfScopeEntries() {
        for (candidate in listOf(
            song().copy(isDisabled = true), song(2), song(3), song(4), song(5, level = "14+"),
            song(6, level = "15"), song(7, level = "10+"), song(level = "13"), song(title = "Changed"),
            song(type = "DX"), song(notes = listOf(1, 2, 4, 3)), song(genre = MaimaiConstants.GENRE_UTAGE)
        )) {
            assertNull(candidate.id, tags.lookup(candidate, 3))
        }
        assertNull(tags.lookup(song(8), 1))
        for (constant in listOf(0.0, 13.5, 14.0, Double.NaN)) {
            assertNull(tags.lookup(song(constant = constant), 3))
        }
        assertNotNull(tags.lookup(song(constant = 13.6), 3))
        assertNull(tags.lookup(song(), 3, expectedType = "DX"))
        assertNull(tags.lookup(null, 3))
        assertNull(tags.lookup(song(), -1))
        assertNull(ChartTagIndex.empty.lookup(song(), 3))
    }

    @Test
    fun trialEvidenceIsIndependentAndBoundToOneMasterChart() {
        val notes = listOf(50, 2, 25, 4)
        val sample = song(11, level = "12", notes = notes)
        assertNull(tags.lookup(sample, 3))
        val evidence = requireNotNull(tags.trial(sample))
        assertEquals(listOf(25, 2, 18), listOf(evidence.heads, evidence.inserted, evidence.peak))
        for (changed in listOf(
            sample.copy(isDisabled = true), song(11, level = "12", notes = listOf(50, 3, 25, 4)),
            song(11, level = "11+", notes = notes), sample.copy(type = "DX"), sample.copy(title = "Changed"),
            song(16, level = "12+", notes = notes)
        )) {
            assertNull(tags.trial(changed))
        }
        for (id in 12..15) assertNull(tags.trial(song(id, level = "12", notes = notes)))
    }

    @Test
    fun bundledPackMatchesSeedCharts() {
        val hints = ChartTagIndex.decode(root.resolve("shared_archive/chart_tags_v1.json").readText())
        val seed = root.resolve("Starfold-Android/app/src/main/assets/songdata_seed.json")
        val songs = MaimaiAPI.json.decodeFromString<List<SongData>>(seed.readText())
        val styleLevels = setOf("11+", "12", "12+", "13", "13+")
        for (sample in songs) {
            for (index in 2..4) {
                val match = hints.lookup(sample, index) ?: continue
                val style = match.style ?: continue
                assertEquals(sample.id, 3, index)
                assertTrue(sample.id, sample.level[index] in styleLevels)
                assertEquals(sample.id, style.title, match.displayTags.firstOrNull())
            }
        }
        fun master(id: Int) = requireNotNull(hints.lookup(songs.first { it.numericId == id }, 3))
        assertNull(master(820).style)
        assertTrue(master(820).displayTags.isEmpty())
        assertEquals(ChartStyle.KEYBOARD, master(80).style)
        assertNull(master(11176).style)
        assertEquals(listOf("转圈", "双押接扫"), master(11176).displayTags)
        assertEquals(ChartStyle.MIXED, master(11188).style)
        assertNull(master(11429).style)
        assertNull(master(11135).style)
        val milk = master(10363)
        assertEquals(ChartStyle.STAMINA, milk.style)
        assertEquals(listOf("扫键", "体力"), milk.labels)
        assertEquals(listOf("扫键"), milk.configurations)
        assertEquals("紫 13+ 谱面标签，底力谱、扫键", milk.accessibilityLabel)
        val drink = songs.first { it.alias?.contains("能量饮料") == true }
        assertEquals(11502, drink.numericId)
        assertEquals("DX", drink.type)
        val purple = requireNotNull(hints.lookup(drink, 3))
        assertEquals("参考谱例", purple.sourceLabel)
        assertEquals(ChartStyle.STAMINA, purple.style)
        assertEquals(listOf("底力谱", "转圈"), purple.displayTags)
        assertEquals("紫 13+ 谱面标签，底力谱、转圈", purple.accessibilityLabel)
        assertEquals(listOf("连续双押"), hints.lookup(drink, 2)?.displayTags)
        val input = RatingInput(songs = listOf(drink), tags = hints)
        val recommendation = requireNotNull(PracticePicker.chart(drink, 3, input))
        assertEquals(ChartStyle.STAMINA, recommendation.style)
        assertEquals(listOf("转圈", "底力"), recommendation.labels)
        assertNull(PracticePicker.chart(drink, 2, input)?.style)
        assertNotEquals(ChartStyle.STAMINA, master(672).style)
        val song = songs.first { it.numericId == 731 }
        assertEquals(listOf("错位"), hints.lookup(song, 3)?.labels)
        assertEquals(listOf("错位", "星星"), hints.lookup(song, 4)?.labels)
        assertEquals(listOf("错位"), hints.lookup(song, 4)?.displayTags)
        val expected = mapOf(
            670 to listOf("轴交互"), 11308 to listOf("转圈"), 11734 to listOf("往返扫", "单双押"),
            11677 to listOf("轴交互", "定拍"), 11087 to listOf("体力", "子弹")
        )
        for ((id, labels) in expected) {
            val sample = songs.first { it.numericId == id }
            assertEquals(labels, hints.lookup(sample, 3)?.labels)
        }
        val trials = songs.filter { hints.trial(it) != null }.map { it.numericId }.toSet()
        assertTrue(trials.containsAll(setOf(11410, 11080)))
        assertTrue(trials.intersect(setOf(731, 11763, 11135)).isEmpty())
    }
}
