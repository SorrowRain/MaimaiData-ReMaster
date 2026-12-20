package dev.sorrowrain.maimaidata

import dev.sorrowrain.maimaidata.models.ConstantChangeFilter
import dev.sorrowrain.maimaidata.models.CNPlateRuleGroup
import dev.sorrowrain.maimaidata.models.LXNSPlate
import dev.sorrowrain.maimaidata.models.LXNSPlateListResponse
import dev.sorrowrain.maimaidata.models.LXNSPlateRequirement
import dev.sorrowrain.maimaidata.models.LXNSPlateRequiredSong
import dev.sorrowrain.maimaidata.models.LXNSScore
import dev.sorrowrain.maimaidata.models.LXNSSongListResponse
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.PlayerDecoration
import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.models.RatingCalculator
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.models.SongFilterCriteria
import dev.sorrowrain.maimaidata.services.Best50Renderer
import dev.sorrowrain.maimaidata.services.DataStore
import dev.sorrowrain.maimaidata.services.LXNSCatalogConverter
import dev.sorrowrain.maimaidata.services.MaimaiAPI
import dev.sorrowrain.maimaidata.services.ScoreSyncEngine
import dev.sorrowrain.maimaidata.services.SongFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CN2027Tests {

    private fun makeSong(
        id: String,
        title: String = "Song",
        from: String = "舞萌DX 2026",
        version: String = "25500",
        isNew: Boolean = false,
        ds: List<Double>,
        level: List<String>,
        oldDs: List<Double>? = null,
        type: String = "DX",
        genre: String = "舞萌",
        isDisabled: Boolean? = null
    ): SongData = SongData(
        basicInfo = SongData.BasicInfo(
            artist = "Artist", bpm = 150, from = from, genre = genre,
            isNew = isNew, title = title, version = version
        ),
        charts = ds.map {
            SongData.RawChart(
                charter = "-",
                notes = if (type == "DX") listOf(100, 10, 10, 10, 5) else listOf(100, 10, 10, 5)
            )
        },
        ds = ds,
        oldDs = oldDs,
        id = id,
        level = level,
        title = title,
        type = type,
        alias = null,
        isDisabled = isDisabled
    )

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

    private fun bundledFallback() = LXNSCatalogConverter.loadCN2027DSFallback(
        resolveAssetFile("cn_2027_ds_fallback.json").readText(Charsets.UTF_8)
    )

    // MARK: - Registry / AP bonus / rank theme / assets

    @Test
    fun testCN2027RegistryAPBonusAndCircleRankTheme() {
        val last = MaimaiConstants.cnVersionRegistry.last()
        assertEquals("舞萌DX 2027", last.name)
        assertEquals("maimaidx_2027", last.asset)
        assertFalse(last.isClassicEra)
        assertEquals("舞萌DX 2027", MaimaiConstants.latestCNVersion.name)
        assertTrue(MaimaiConstants.searchVersionChips(MaimaiConstants.ServerRegion.CN).contains("舞萌DX 2027"))

        // All three regions grant AP/AP+ +1 from CN 2027 onward.
        for (region in MaimaiConstants.ServerRegion.entries) {
            assertTrue("$region should grant the AP bonus", region.usesAPBonus)
            assertEquals(MaimaiConstants.RankIconTheme.CIRCLE, MaimaiConstants.rankIconTheme(region))
            assertTrue(MaimaiConstants.rankAssetName("sss", region).contains("_circle_"))
        }

        // 2027 version logo is bundled; the removed PRiSM rank art is gone.
        assertNotNull(MaimaiConstants.drawableResId("maimaidx_2027"))
        assertNull(MaimaiConstants.drawableResId("mmd_rank_prism_s"))
        assertNull(MaimaiConstants.drawableResId("mmd_rank_prism_sssp"))
        assertNotNull(MaimaiConstants.drawableResId(MaimaiConstants.rankAssetName("sssp", MaimaiConstants.ServerRegion.CN)))
        assertEquals(1, MaimaiConstants.cnVersionRegistry.count { it.name == "舞萌DX 2027" })
    }

    // MARK: - Bundled 2027 fallback table

    @Test
    fun testBundledCN2027FallbackDecodesWithExactKeyOverrides() {
        val fallback = bundledFallback()
        assertNotNull(fallback)
        fallback!!
        assertEquals(26000, fallback.targetVersion)
        assertEquals(34, fallback.overrides.size)

        fun ds(songId: String, index: Int): Double =
            fallback.overrides[songId]!!.ds[index]

        // Key CiRCLE PLUS adjustments (index 3 = MAS, 2 = EXP, 4 = Re:MAS).
        assertEquals(14.6, ds("11741", 3), 0.0001) // Cryptarithm MAS 14.7 -> 14.6
        assertEquals(14.6, ds("11752", 3), 0.0001) // 雨露霜雪 MAS 14.7 -> 14.6
        assertEquals(14.5, ds("11789", 3), 0.0001) // Abstruse Dilemma MAS 14.4 -> 14.5
        assertEquals(14.4, ds("11823", 3), 0.0001) // Zitronectar MAS 14.3 -> 14.4
        assertEquals(14.3, ds("11861", 3), 0.0001) // ∀ MAS 14.2 -> 14.3
        assertEquals(14.2, ds("11848", 3), 0.0001) // Overjoy ★ OVERDOSE!! MAS 14.1 -> 14.2
        assertEquals(14.2, ds("11754", 3), 0.0001) // Elemental Ethnic MAS 14.0 -> 14.2
        assertEquals(14.2, ds("239", 4), 0.0001)   // System “Z” Re:MAS 14.0 -> 14.2
        assertEquals(14.1, ds("11790", 3), 0.0001) // HYP3RTRIBE MAS 14.2 -> 14.1
        assertEquals(14.1, ds("11755", 3), 0.0001) // 美夜月鏡 MAS 14.2 -> 14.1
        assertEquals(14.0, ds("11739", 3), 0.0001) // 184億回のマルチトニック MAS 14.1 -> 14.0
        assertEquals(14.0, ds("11825", 3), 0.0001) // JIGOKU STATION CENTRAL GATE MAS 13.8 -> 14.0
        assertEquals(13.7, ds("11846", 3), 0.0001) // スナネコのうた MAS 13.4 -> 13.7
        assertEquals(13.2, ds("11773", 3), 0.0001) // 転生林檎 MAS 13.1 -> 13.2
        assertEquals(9.9, ds("11773", 2), 0.0001)  // 転生林檎 EXP 9.8 -> 9.9
        assertEquals(12.7, ds("11115", 3), 0.0001) // だから僕は音楽を辞めた MAS 12.5 -> 12.7
        assertEquals(9.9, ds("11851", 2), 0.0001)  // ハオ EXP 10.0 -> 9.9
        assertEquals(10.4, ds("11867", 2), 0.0001) // うぇいびー EXP 10.5 -> 10.4

        // Same-title songs must never be cross-matched: both Link entries
        // (maimai genre id 131 / niconico genre id 383) stay untouched.
        assertNull(fallback.overrides["131"])
        assertNull(fallback.overrides["383"])
    }

    @Test
    fun testCN2027FallbackAppliesBelow26000AndYieldsToLXNSAtOrAbove() {
        val fallback = bundledFallback()
        val cryptarithm2026 = makeSong(
            id = "11741", title = "Cryptarithm", from = "舞萌DX 2026", version = "25500",
            ds = listOf(6.0, 8.5, 13.0, 14.7), level = listOf("6", "8", "13", "14+")
        )

        // Below 26000: overlay applies and the 2026 constant becomes `oldDs`.
        val applied = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(listOf(cryptarithm2026), fallback)
        assertEquals(listOf(6.0, 8.5, 13.0, 14.6), applied[0].ds)
        assertEquals(listOf(6.0, 8.5, 13.0, 14.7), applied[0].oldDs)
        assertEquals(14.7, applied[0].resolvedCharts[3].oldDs)

        // Idempotent: re-applying keeps the 2026 `oldDs`, not the new `ds`.
        val reapplied = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(applied, fallback)
        assertEquals(applied[0].ds, reapplied[0].ds)
        assertEquals(applied[0].oldDs, reapplied[0].oldDs)

        // At/above 26000 LXNS itself carries 2027 constants: untouched.
        val cryptarithm2027 = makeSong(
            id = "11741", title = "Cryptarithm", from = "舞萌DX 2027", version = "26000", isNew = true,
            ds = listOf(6.0, 8.5, 13.0, 14.7), level = listOf("6", "8", "13", "14+")
        )
        val yielded = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(
            listOf(cryptarithm2026, cryptarithm2027), fallback
        )
        assertEquals(listOf(cryptarithm2026, cryptarithm2027), yielded)

        // Chart-count mismatch: override is skipped, song returned as-is.
        val shortSong = makeSong(
            id = "11741", title = "Cryptarithm", version = "25500",
            ds = listOf(6.0, 8.5, 14.7), level = listOf("6", "8", "14+")
        )
        assertEquals(
            listOf(shortSong),
            LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(listOf(shortSong), fallback)
        )

        // Nil fallback is a pass-through.
        assertEquals(
            listOf(cryptarithm2026),
            LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(listOf(cryptarithm2026), null)
        )
    }

    // MARK: - B15 two-generation rule

    private fun makeLXNSCatalogJSON(
        versions: List<Pair<String, Int>>,
        songVersions: List<Int>
    ): String {
        val versionItems = versions.mapIndexed { idx, entry ->
            """{"id": $idx, "title": "${entry.first}", "version": ${entry.second}}"""
        }.joinToString(",")
        val songItems = songVersions.mapIndexed { offset, cver ->
            val sid = 11001 + offset
            """{"id": $sid, "title": "Song $cver", "artist": "A", "genre": "maimai", "bpm": 150, "version": $cver, "difficulties": {"standard": [], "dx": [{"type": "dx", "difficulty": 3, "level": "14+", "level_value": 14.7, "note_designer": "-", "version": $cver, "notes": {"tap": 100, "hold": 10, "slide": 10, "touch": 10, "break": 5}}]}}"""
        }.joinToString(",")
        return """{"versions": [$versionItems], "songs": [$songItems]}"""
    }

    @Test
    fun testCNB15SpansTwoGenerationsFrom2027() {
        val json2027 = makeLXNSCatalogJSON(
            versions = listOf("舞萌DX 2025" to 25000, "舞萌DX 2026" to 25500, "舞萌DX 2027" to 26000),
            songVersions = listOf(25000, 25500, 26000)
        )
        val converted2027 = LXNSCatalogConverter.convertCatalog(
            songResponse = MaimaiAPI.json.decodeFromString<LXNSSongListResponse>(json2027),
            aliasResponse = null
        )
        assertEquals(26000, converted2027.latestMajorVersion)
        val newByVersion = converted2027.songs.associate { it.basicInfo.version to it.basicInfo.isNew }
        assertEquals(false, newByVersion["25000"])
        assertEquals(true, newByVersion["25500"]) // 2026 stays in B15
        assertEquals(true, newByVersion["26000"])
    }

    @Test
    fun testCNB15Pre2027Compatibility() {
        val json2026 = makeLXNSCatalogJSON(
            versions = listOf("舞萌DX 2025" to 25000, "舞萌DX 2026" to 25500),
            songVersions = listOf(25000, 25500)
        )
        val converted2026 = LXNSCatalogConverter.convertCatalog(
            songResponse = MaimaiAPI.json.decodeFromString<LXNSSongListResponse>(json2026),
            aliasResponse = null
        )
        assertEquals(25500, converted2026.latestMajorVersion)
        val newByVersion = converted2026.songs.associate { it.basicInfo.version to it.basicInfo.isNew }
        assertEquals(false, newByVersion["25000"])
        assertEquals(true, newByVersion["25500"])
    }

    @Test
    fun testStaleCachedCNCatalogRebuildsB15Flags() {
        // Pre-1.60 builds cached 2026 songs with isNew=false once LXNS listed 26000.
        val stale = listOf(
            makeSong(id = "11001", version = "25000", isNew = false, ds = listOf(14.0), level = listOf("14")),
            makeSong(id = "11002", version = "25500", isNew = false, ds = listOf(14.5), level = listOf("14+")),
            makeSong(id = "11003", version = "26000", isNew = true, ds = listOf(14.7), level = listOf("14+")),
            makeSong(id = "110121", version = "25500", isNew = false, ds = listOf(14.0), level = listOf("14"), genre = "宴会場")
        )
        val normalized = LXNSCatalogConverter.normalizedCNB15Flags(stale)
        val flags = normalized.associate { it.id to it.basicInfo.isNew }
        assertEquals(false, flags["11001"])
        assertEquals(true, flags["11002"])
        assertEquals(true, flags["11003"])
        assertEquals(false, flags["110121"])
    }

    // MARK: - Plate metadata & transitional current groups

    @Test
    fun testPlateExtractionCovers2026And2027Metadata() {
        fun requirement(songIds: List<Int>): List<LXNSPlateRequirement> = listOf(
            LXNSPlateRequirement(
                difficulties = listOf(0, 1, 2, 3), rate = null, fc = null, fs = null,
                songs = songIds.map { LXNSPlateRequiredSong(id = it, title = "S$it", type = "dx") }
            )
        )
        val response = LXNSPlateListResponse(
            plates = listOf(
                LXNSPlate(id = 1, name = "彩極", description = "舞萌DX 2026 全曲", genre = "実績", required = requirement(listOf(12001, 12002))),
                LXNSPlate(id = 2, name = "丸極", description = "舞萌DX 2027 全曲", genre = "実績", required = requirement(listOf(13001, 13002))),
                LXNSPlate(id = 3, name = "廻極", description = "舞萌DX 2027 全曲", genre = "実績", required = requirement(listOf(13001, 13002)))
            )
        )
        val catalog = LXNSCatalogConverter.extractPlateCatalog(response, updatedAt = "2027-01-01")
        assertEquals(2, catalog.groups.size)

        val cai = catalog.groups.first { it.id == "彩" }
        assertEquals("彩 · 舞萌DX 2026", cai.title)
        assertEquals("maimaidx_2026", cai.resolvedVersionAsset)

        val maruMawari = catalog.groups.first { it.id == "丸廻" }
        assertEquals("丸 / 廻 · 舞萌DX 2027", maruMawari.title)
        assertEquals("maimaidx_2027", maruMawari.resolvedVersionAsset)
        assertEquals(setOf("丸極", "廻極"), maruMawari.badges.toSet())

        // A lone 廻 draft resolves to the single-kanji 2027 metadata.
        val single = LXNSCatalogConverter.extractPlateCatalog(
            LXNSPlateListResponse(
                plates = listOf(
                    LXNSPlate(id = 4, name = "廻極", description = "舞萌DX 2027 全曲", genre = "実績", required = requirement(listOf(13001, 13002)))
                )
            ),
            updatedAt = "2027-01-01"
        )
        val mawari = single.groups.first()
        assertEquals("廻", mawari.id)
        assertEquals("廻 · 舞萌DX 2027", mawari.title)
    }

    @Test
    fun testCurrentPlateGroupsDecouple2026And2027WithoutIsNew() {
        val song2026 = makeSong(
            id = "12001", title = "Old By IsNew", from = "舞萌DX 2026", version = "25500", isNew = false,
            ds = listOf(13.0), level = listOf("13")
        )
        val song2027 = makeSong(
            id = "13001", title = "CurrentGen", from = "舞萌DX 2027", version = "26000", isNew = true,
            ds = listOf(14.0), level = listOf("14")
        )
        val song2027Disabled = makeSong(
            id = "13002", title = "Disabled", from = "舞萌DX 2027", version = "26000", isNew = true,
            ds = listOf(14.0), level = listOf("14"), isDisabled = true
        )
        val classicSong = makeSong(
            id = "9001", title = "Classic", from = "maimai FiNALE", version = "19900",
            ds = listOf(13.0), level = listOf("13"), genre = "舞萌"
        )
        val songs = listOf(song2027, song2026, song2027Disabled, classicSong)

        // Transitional period: official list has no 彩 / 丸廻 yet, so 2026 and
        // 2027 each get their own labeled preview group (never merged via `isNew`).
        val transitional = DataStore.appendingCurrentCNPlateGroups(officialGroups = emptyList(), songs = songs)
        assertEquals(listOf("current_舞萌DX 2026", "current_舞萌DX 2027"), transitional.map { it.id })
        assertEquals("彩 · 舞萌DX 2026", transitional[0].title)
        assertEquals(listOf("彩極", "彩将", "彩神", "彩舞舞"), transitional[0].badges)
        assertEquals(listOf(12001), transitional[0].basicToMasterSongIds)
        assertEquals("maimaidx_2026", transitional[0].resolvedVersionAsset)
        assertEquals("丸 / 廻 · 舞萌DX 2027", transitional[1].title)
        assertEquals(listOf("丸極", "丸将", "丸神", "丸舞舞", "廻極", "廻将", "廻神", "廻舞舞"), transitional[1].badges)
        assertEquals(listOf(13001), transitional[1].basicToMasterSongIds) // disabled song excluded
        assertEquals("maimaidx_2027", transitional[1].resolvedVersionAsset)
        assertTrue(transitional.all { it.remasterSongIds.isEmpty() })

        // Once LXNS publishes 彩, only the 2027 preview remains.
        val officialCai = CNPlateRuleGroup(
            id = "彩", title = "彩 · 舞萌DX 2026", versionAsset = "maimaidx_2026",
            badges = listOf("彩極"), basicToMasterSongIds = listOf(12001), remasterSongIds = emptyList()
        )
        val afterCai = DataStore.appendingCurrentCNPlateGroups(officialGroups = listOf(officialCai), songs = songs)
        assertEquals(listOf("彩", "current_舞萌DX 2027"), afterCai.map { it.id })

        // The CN scopes built from these groups keep 2026 / 2027 independent.
        val scopes = LXNSCatalogConverter.buildPlateScopes(
            region = MaimaiConstants.ServerRegion.CN, cnPlateGroups = transitional, activeSongs = emptyList()
        )
        assertTrue(scopes.any { it.id == "current_舞萌DX 2026" })
        assertTrue(scopes.any { it.id == "current_舞萌DX 2027" })
    }

    // MARK: - Catalog-authoritative projection & locally derived rate

    @Test
    fun testCNProjectionUsesCatalogConstantsAndLocalRateOverStaleCache() {
        val song2027 = makeSong(
            id = "11741", title = "Cryptarithm", from = "舞萌DX 2027", version = "26000", isNew = true,
            ds = listOf(6.0, 8.5, 13.0, 14.6), level = listOf("6", "8", "13", "14+")
        )
        // Stale cached record: pre-2027 ds 14.7, wrong title/level/rate strings.
        val stale = ProberRecord(
            achievements = 100.5, ds = 14.7, fc = "ap", fs = "fsp", level = "9",
            levelIndex = 3, ra = 330, rate = "d", songId = 11741,
            title = "Stale Title", type = "DX", dxScore = 0
        )
        val projected = stale.projected(song2027, MaimaiConstants.ServerRegion.CN)
        assertEquals(14.6, projected.ds, 0.0001) // catalog wins over stale cached 14.7
        assertEquals("14+", projected.level)
        assertEquals("Cryptarithm", projected.title)
        assertEquals("sssp", projected.rate) // derived from 100.5000%, not stored "d"
        assertEquals(
            RatingCalculator.singleSongRating(ds = 14.6, achievement = 100.5, isAP = true, apBonusEnabled = true),
            projected.computedRating
        )
        assertNotEquals(projected.computedRating, stale.computedRating)
    }

    @Test
    fun testLXNSConversionIgnoresProberRateAndDxRatingFallback() {
        // Unknown song (ds unavailable locally): the prober's dxRating must
        // not become `ra`, and its wrong rate string must be re-derived.
        val score = LXNSScore(
            id = 9999, songName = "Unknown", level = "14+", levelIndex = 3,
            achievements = 100.5, fc = "ap", fs = null, dxScore = 0,
            dxRating = 999.0, rate = "d", type = "dx"
        )
        val converted = LXNSCatalogConverter.convertScores(listOf(score), emptyMap())
        val record = converted.first()
        assertEquals(0.0, record.ds, 0.0001)
        assertEquals(0, record.ra)
        assertEquals(0, record.computedRating)
        assertEquals("sssp", record.rate)
    }

    @Test
    fun testFullSyncRederivesRateLocally() {
        val stale = ProberRecord(
            achievements = 100.5, ds = 14.7, fc = "ap", fs = "", level = "14+",
            levelIndex = 3, ra = 330, rate = "d", songId = 11741,
            title = "Cryptarithm", type = "DX", dxScore = 0
        )
        val applied = ScoreSyncEngine.applyFullSync(listOf(stale))
        assertEquals("sssp", applied.first().rate)
    }

    // MARK: - B50 header logo by region

    @Test
    fun testB50LogoSelectionAndAspectFit() {
        assertEquals("b50_logo_cn", Best50Renderer.b50LogoSpriteName(MaimaiConstants.ServerRegion.CN))
        assertEquals("b50_logo", Best50Renderer.b50LogoSpriteName(MaimaiConstants.ServerRegion.INTL))
        assertEquals("b50_logo", Best50Renderer.b50LogoSpriteName(MaimaiConstants.ServerRegion.JP))

        // Aspect-fit: the 4:3 CN logo is height-limited inside the wide
        // header box and horizontally centered (never stretched to fill).
        val headerBox = floatArrayOf(14f, 60f, 249f, 120f)
        val fitted = Best50Renderer.aspectFitRect(400f, 300f, headerBox)
        assertEquals(120.0, fitted[3].toDouble(), 0.001)
        assertTrue(fitted[2] < 249f)
        assertEquals((400f / 300f).toDouble(), (fitted[2] / fitted[3]).toDouble(), 0.001)
        assertEquals((headerBox[0] + headerBox[2] / 2f).toDouble(), (fitted[0] + fitted[2] / 2f).toDouble(), 0.001)
        assertEquals((headerBox[1] + headerBox[3] / 2f).toDouble(), (fitted[1] + fitted[3] / 2f).toDouble(), 0.001)

        // Trophy fallback resolution is region-independent pure logic.
        val trophy = Best50Renderer.resolveTrophy(PlayerDecoration(), null)
        assertTrue(trophy.usesFallbackText)
        assertEquals("rainbow", trophy.colorKey)
    }

    @Test
    fun testConstantChangedFilterSelectsOnlyModifiedSongs() {
        val changed = makeSong(
            id = "11741", title = "Cryptarithm", from = "舞萌DX 2026", version = "25500", isNew = true,
            ds = listOf(6.0, 8.5, 13.0, 14.6), level = listOf("6", "8", "13", "14+"),
            oldDs = listOf(6.0, 8.5, 13.0, 14.7)
        )
        val unchanged = makeSong(
            id = "11001", title = "Unchanged", from = "舞萌DX 2026", version = "25500", isNew = true,
            ds = listOf(6.0, 8.5, 13.0, 14.0), level = listOf("6", "8", "13", "14"),
            oldDs = listOf(6.0, 8.5, 13.0, 14.0)
        )
        val noOld = makeSong(
            id = "11002", title = "BrandNew", from = "舞萌DX 2027", version = "26000", isNew = true,
            ds = listOf(6.0, 8.5, 13.0, 14.2), level = listOf("6", "8", "13", "14"), oldDs = null
        )
        var criteria = SongFilterCriteria()
        assertFalse(criteria.isActive)
        criteria = criteria.copy(constantChangeFilters = setOf(ConstantChangeFilter.MASTER))
        assertTrue(criteria.isActive)

        val filtered = SongFilter.apply(
            songs = listOf(changed, unchanged, noOld),
            criteria = criteria,
            region = MaimaiConstants.ServerRegion.CN,
            favoriteIds = emptySet(),
            enableAliasSearch = false,
            enableCharterSearch = false
        )
        assertEquals(listOf("11741"), filtered.map { it.id })
    }

    @Test
    fun testConstantChangeFilterDifficultiesTitlesAndIndices() {
        assertEquals(
            listOf(ConstantChangeFilter.EXPERT, ConstantChangeFilter.MASTER, ConstantChangeFilter.REMASTER),
            ConstantChangeFilter.entries.toList()
        )
        assertEquals("Expert", ConstantChangeFilter.EXPERT.title)
        assertEquals("Master", ConstantChangeFilter.MASTER.title)
        assertEquals("Re:MASTER", ConstantChangeFilter.REMASTER.title)
        assertEquals(dev.sorrowrain.maimaidata.models.DifficultyType.EXPERT, ConstantChangeFilter.EXPERT.difficulty)
        assertEquals(dev.sorrowrain.maimaidata.models.DifficultyType.MASTER, ConstantChangeFilter.MASTER.difficulty)
        assertEquals(dev.sorrowrain.maimaidata.models.DifficultyType.REMASTER, ConstantChangeFilter.REMASTER.difficulty)
        assertEquals(setOf(2), ConstantChangeFilter.EXPERT.difficultyIndices)
        assertEquals(setOf(3), ConstantChangeFilter.MASTER.difficultyIndices)
        assertEquals(setOf(4), ConstantChangeFilter.REMASTER.difficultyIndices)
        assertEquals(
            "Basic (0) and Advanced (1) must never be inspected",
            setOf(2, 3, 4),
            ConstantChangeFilter.entries.flatMap { it.difficultyIndices }.toSet()
        )
    }

    @Test
    fun testConstantChangeFilterExpertMasterRemasterAndGreenYellowIgnored() {
        // Each song changes exactly one difficulty by >= 0.05 vs `oldDs`.
        fun changedSong(id: String, title: String, ds: List<Double>, oldDs: List<Double>) = makeSong(
            id = id, title = title, ds = ds,
            level = listOf("6", "8", "13", "14", "14+"), oldDs = oldDs
        )
        val expertChanged = changedSong(
            "20001", "ExpertChanged",
            ds = listOf(6.0, 8.5, 13.1, 14.0, 14.5), oldDs = listOf(6.0, 8.5, 13.0, 14.0, 14.5)
        )
        val masterChanged = changedSong(
            "20002", "MasterChanged",
            ds = listOf(6.0, 8.5, 13.0, 14.2, 14.5), oldDs = listOf(6.0, 8.5, 13.0, 14.0, 14.5)
        )
        val remasterChanged = changedSong(
            "20003", "RemasterChanged",
            ds = listOf(6.0, 8.5, 13.0, 14.0, 14.8), oldDs = listOf(6.0, 8.5, 13.0, 14.0, 14.5)
        )
        val greenYellowChanged = changedSong(
            "20004", "GreenYellowChanged",
            ds = listOf(6.4, 9.0, 13.0, 14.0, 14.5), oldDs = listOf(6.0, 8.5, 13.0, 14.0, 14.5)
        )
        val tinyExpertChange = changedSong(
            "20005", "TinyExpertChange",
            ds = listOf(6.0, 8.5, 13.04, 14.0, 14.5), oldDs = listOf(6.0, 8.5, 13.0, 14.0, 14.5)
        )
        val songs = listOf(expertChanged, masterChanged, remasterChanged, greenYellowChanged, tinyExpertChange)

        fun filteredIds(filters: Set<ConstantChangeFilter>): Set<String> =
            SongFilter.apply(
                songs = songs,
                criteria = SongFilterCriteria(constantChangeFilters = filters),
                region = MaimaiConstants.ServerRegion.CN,
                favoriteIds = emptySet(),
                enableAliasSearch = false,
                enableCharterSearch = false
            ).map { it.id }.toSet()

        // Single-select: only that difficulty's change matches.
        assertEquals(setOf("20001"), filteredIds(setOf(ConstantChangeFilter.EXPERT)))
        assertEquals(setOf("20002"), filteredIds(setOf(ConstantChangeFilter.MASTER)))
        assertEquals(setOf("20003"), filteredIds(setOf(ConstantChangeFilter.REMASTER)))
        // OR combinations: Master + Re:MASTER （紫白） and all three.
        assertEquals(
            setOf("20002", "20003"),
            filteredIds(setOf(ConstantChangeFilter.MASTER, ConstantChangeFilter.REMASTER))
        )
        assertEquals(
            setOf("20001", "20002"),
            filteredIds(setOf(ConstantChangeFilter.EXPERT, ConstantChangeFilter.MASTER))
        )
        assertEquals(
            setOf("20001", "20002", "20003"),
            filteredIds(ConstantChangeFilter.entries.toSet())
        )
        // No filter: everything passes (green/yellow song included).
        assertEquals(
            setOf("20001", "20002", "20003", "20004", "20005"),
            filteredIds(emptySet())
        )

        // Direct `hasConstantChange` semantics mirror the filter.
        assertTrue(greenYellowChanged.hasConstantChange)
        assertFalse(greenYellowChanged.hasConstantChange(setOf(2, 3, 4)))
        assertTrue(expertChanged.hasConstantChange(setOf(2)))
        assertFalse(expertChanged.hasConstantChange(setOf(3, 4)))
        assertFalse(tinyExpertChange.hasConstantChange(setOf(2, 3, 4)))
    }

    @Test
    fun testCN2027B50LogoRectMatchesPlayerPlateHeight() {
        val cnLogo = Best50Renderer.headerLogoRect(MaimaiConstants.ServerRegion.CN)
        // Player plate rect is (300, 60, 800, 130): top 60, height 130, bottom 190.
        assertEquals(60.0, cnLogo[1].toDouble(), 0.001)
        assertEquals(130.0, cnLogo[3].toDouble(), 0.001)
        assertEquals(190.0, (cnLogo[1] + cnLogo[3]).toDouble(), 0.001)
        assertEquals(listOf(14f, 60f, 272f, 130f), cnLogo.toList())
        // 4:3 CN logo aspect-fits to 173.3x130 inside that box.
        val fitted = Best50Renderer.aspectFitRect(400f, 300f, cnLogo)
        assertEquals(130.0, fitted[3].toDouble(), 0.001)
        assertEquals(130.0 * 4.0 / 3.0, fitted[2].toDouble(), 0.001)
        assertEquals(cnLogo[1].toDouble(), fitted[1].toDouble(), 0.001)
        assertEquals((cnLogo[1] + cnLogo[3]).toDouble(), (fitted[1] + fitted[3]).toDouble(), 0.001)
        // Overseas keeps the original shorter CiRCLE PLUS box.
        assertEquals(
            listOf(14f, 60f, 249f, 120f),
            Best50Renderer.headerLogoRect(MaimaiConstants.ServerRegion.JP).toList()
        )
        assertEquals(
            listOf(14f, 60f, 249f, 120f),
            Best50Renderer.headerLogoRect(MaimaiConstants.ServerRegion.INTL).toList()
        )
    }
}
