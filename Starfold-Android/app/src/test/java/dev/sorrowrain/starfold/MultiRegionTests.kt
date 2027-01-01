package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingCalculator
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.services.Best50Renderer
import dev.sorrowrain.starfold.services.DXDataIdMap
import dev.sorrowrain.starfold.services.DXDataRawCatalog
import dev.sorrowrain.starfold.services.MaimaiAPI
import dev.sorrowrain.starfold.services.SongFilter
import dev.sorrowrain.starfold.services.ZetarakuCatalog
import dev.sorrowrain.starfold.services.ZetarakuCatalogConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiRegionTests {

    @Test
    fun testAPPlusOneSingleSongRatingTierRowAndRecordProjection() {
        // Base 14.8 @ 100.5000% = 333
        assertEquals(
            333,
            RatingCalculator.singleSongRating(ds = 14.8, achievement = 100.5, isAP = true, apBonusEnabled = false)
        )
        assertEquals(
            334,
            RatingCalculator.singleSongRating(ds = 14.8, achievement = 100.5, isAP = true, apBonusEnabled = true)
        )
        assertEquals(
            333,
            RatingCalculator.singleSongRating(ds = 14.8, achievement = 100.5, isAP = false, apBonusEnabled = true)
        )

        // Top AP row in JP/INTL mode sits above SSS+ with +1 Ra and distinct id
        val nonAPRows = RatingCalculator.buildTierRows(
            ds = 14.8,
            currentAchievement = 100.6,
            currentIsAP = false,
            includeAPBonusRow = true
        )
        assertEquals("ap", nonAPRows[0].rate)
        assertEquals(334, nonAPRows[0].singleRating)
        assertEquals(false, nonAPRows[0].isCurrentTier)
        assertEquals("sssp", nonAPRows[1].rate)
        assertEquals(333, nonAPRows[1].singleRating)
        assertEquals(true, nonAPRows[1].isCurrentTier)
        assertNotEquals(nonAPRows[0].id, nonAPRows[1].id)

        val apRows = RatingCalculator.buildTierRows(
            ds = 14.8,
            currentAchievement = 100.6,
            currentIsAP = true,
            includeAPBonusRow = true
        )
        assertEquals(true, apRows[0].isCurrentTier)
        assertEquals(true, apRows[1].isPassed)

        val recordJson = """
            {
                "achievements": 100.5000,
                "ds": 14.7,
                "fc": "ap",
                "fs": "fsp",
                "level": "14+",
                "level_index": 3,
                "ra": 330,
                "rate": "sssp",
                "song_id": 11663,
                "title": "Test Song",
                "type": "DX"
            }
        """.trimIndent()
        val cnRecord = MaimaiAPI.json.decodeFromString<ProberRecord>(recordJson)
        assertEquals(330, cnRecord.computedRating)

        val jpSong = SongData(
            basicInfo = SongData.BasicInfo(
                artist = "Artist",
                bpm = 180,
                from = "MAGiCAL",
                genre = "舞萌",
                isNew = true,
                title = "Test Song",
                version = "MAGiCAL"
            ),
            charts = (0 until 4).map { SongData.RawChart(charter = "-", notes = listOf(100, 10, 10, 10, 10)) },
            ds = listOf(4.0, 8.0, 11.5, 14.8),
            oldDs = listOf(4.0, 8.0, 11.5, 14.7),
            id = "11663",
            level = listOf("4", "8", "11+", "14+"),
            title = "Test Song",
            type = "DX",
            alias = null
        )

        // Catalog constants are authoritative in every region (CN included):
        // the stale cached `ds` 14.7 is replaced by the song's 14.8, and CN
        // joins the AP+1 rule in 2027 (333 base + 1).
        val cnProjected = cnRecord.projected(onto = jpSong, region = MaimaiConstants.ServerRegion.CN)
        assertEquals(14.8, cnProjected.ds, 0.0001)
        assertEquals(334, cnProjected.computedRating)

        val jpProjected = cnRecord.projected(onto = jpSong, region = MaimaiConstants.ServerRegion.JP)
        assertEquals(14.8, jpProjected.ds, 0.0001)
        assertEquals(334, jpProjected.computedRating)
    }

    @Test
    fun testZetarakuConverterDXDataIdJoinUtageBPMCommentAndMigration() {
        val cnLink = SongData(
            basicInfo = SongData.BasicInfo(
                artist = "Clean Tears",
                bpm = 132,
                from = "maimai ORANGE",
                genre = "niconico & VOCALOID",
                isNew = false,
                title = "Link(CoF)",
                version = "14000"
            ),
            charts = (0 until 4).map { SongData.RawChart(charter = "-", notes = listOf(100, 20, 20, 10)) },
            ds = listOf(3.0, 6.0, 9.0, 12.4),
            oldDs = null,
            id = "383",
            level = listOf("3", "6", "9", "12"),
            title = "Link(CoF)",
            type = "SD",
            alias = listOf("cof", "link cof")
        )

        val rawDXDataJson = """
            {
              "updatedAt": "2026-11-17T16:00:00Z",
              "songs": [
                {
                  "category": "maimai",
                  "title": "魔法仕掛けのファンタジア",
                  "sheets": [
                    { "type": "dx", "internalId": 2025 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dxMap = DXDataIdMap.extract(MaimaiAPI.json.decodeFromString<DXDataRawCatalog>(rawDXDataJson))
        assertEquals(12025, dxMap.idsByKey["魔法仕掛けのファンタジア|舞萌|DX"])

        val rawCatalogJson = """
            {
              "updateTime": "2026-10-29",
              "songs": [
                {
                  "songId": "Link (2)",
                  "category": "niconico＆ボーカロイド",
                  "title": "Link",
                  "artist": "Clean Tears",
                  "bpm": 132.0,
                  "imageName": "link_cof.png",
                  "version": "ORANGE",
                  "releaseDate": "2014-09-18",
                  "sheets": [
                    { "type": "std", "difficulty": "basic", "level": "3", "internalLevelValue": 3.0, "noteDesigner": null, "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                    { "type": "std", "difficulty": "advanced", "level": "6", "internalLevelValue": 6.0, "noteDesigner": null, "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                    { "type": "std", "difficulty": "expert", "level": "9", "internalLevelValue": 9.0, "noteDesigner": "-", "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                    {
                      "type": "std",
                      "difficulty": "master",
                      "level": "12+",
                      "internalLevelValue": 12.6,
                      "noteDesigner": "Re-rated Charter",
                      "noteCounts": { "tap": 300, "hold": 40, "slide": 50, "touch": null, "break": 20, "total": 410 },
                      "regions": { "jp": true, "intl": true },
                      "regionOverrides": {
                        "intl": { "level": "12", "internalLevelValue": 12.5, "version": "ORANGE" }
                      },
                      "version": "ORANGE"
                    }
                  ]
                },
                {
                  "songId": "魔法仕掛けのファンタジア",
                  "category": "maimai",
                  "title": "魔法仕掛けのファンタジア",
                  "artist": "igel",
                  "bpm": 280.0,
                  "imageName": "fantasia.png",
                  "version": "MAGiCAL",
                  "releaseDate": "2026-10-29",
                  "sheets": [
                    { "type": "dx", "difficulty": "basic", "level": "5", "internalLevelValue": 5.0, "noteDesigner": "-", "noteCounts": { "tap": 80, "hold": 10, "slide": 10, "touch": 5, "break": 5, "total": 110 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                    { "type": "dx", "difficulty": "advanced", "level": "8", "internalLevelValue": 8.2, "noteDesigner": "-", "noteCounts": { "tap": 120, "hold": 15, "slide": 15, "touch": 10, "break": 8, "total": 168 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                    { "type": "dx", "difficulty": "expert", "level": "12", "internalLevelValue": 12.2, "noteDesigner": "Ex", "noteCounts": { "tap": 250, "hold": 30, "slide": 30, "touch": 20, "break": 15, "total": 345 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                    { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.8, "noteDesigner": "Mas", "noteCounts": { "tap": 450, "hold": 60, "slide": 70, "touch": 40, "break": 30, "total": 650 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" }
                  ]
                },
                {
                  "songId": "[魔]魔法仕掛けのファンタジア",
                  "category": "宴会場",
                  "title": "[魔]魔法仕掛けのファンタジア",
                  "artist": "igel",
                  "bpm": null,
                  "imageName": "utage_fantasia.png",
                  "version": "MAGiCAL",
                  "releaseDate": "2026-10-29",
                  "comment": "魔法の力でノンストップ！",
                  "sheets": [
                    { "type": "utage", "difficulty": "【魔】", "level": "14+?", "internalLevelValue": 14.8, "noteDesigner": null, "noteCounts": { "tap": null, "hold": null, "slide": null, "touch": null, "break": null, "total": null }, "regions": { "jp": true, "intl": false }, "version": null }
                  ]
                }
              ]
            }
        """.trimIndent()

        val catalog = MaimaiAPI.json.decodeFromString<ZetarakuCatalog>(rawCatalogJson)
        val conv = ZetarakuCatalogConverter.convertWithMigrations(
            catalog = catalog,
            region = MaimaiConstants.ServerRegion.JP,
            cnReference = listOf(cnLink),
            dxIdMap = dxMap
        )

        val jpFantasia = conv.songs.firstOrNull { it.title == "魔法仕掛けのファンタジア" }
        assertNotNull(jpFantasia)
        assertEquals("12025", jpFantasia!!.id)
        assertEquals(12025, jpFantasia.numericId)
        assertEquals(
            "https://dp4p6x0xfi5o9.cloudfront.net/maimai/img/cover/fantasia.png",
            jpFantasia.coverCandidateUrls.firstOrNull()
        )
        assertTrue(
            conv.migratedIdPairs.any {
                it.legacyId == "zeta_dx_魔法仕掛けのファンタジア" && it.resolvedId == "12025"
            }
        )

        val jpUtage = conv.songs.firstOrNull { it.isUtage }
        assertNotNull(jpUtage)
        assertEquals("112025", jpUtage!!.id)
        assertEquals(280, jpUtage.basicInfo.bpm)
        assertEquals("魔法の力でノンストップ！", jpUtage.comment)
        assertEquals("【魔】", jpUtage.resolvedCharts[0].kanji)

        val rawCNUtage = SongData(
            basicInfo = SongData.BasicInfo(
                artist = "igel",
                bpm = 280,
                from = "舞萌DX 2026",
                genre = "宴会場",
                isNew = false,
                title = "[魔]魔法仕掛けのファンタジア",
                version = "26000"
            ),
            charts = listOf(SongData.RawChart(charter = "-", notes = listOf(100, 10, 10, 10, 10))),
            ds = listOf(14.8),
            oldDs = null,
            id = "112025",
            level = listOf("14+?"),
            title = "[魔]魔法仕掛けのファンタジア",
            type = "DX",
            alias = null
        )
        val enrichedCN = ZetarakuCatalogConverter.enrichCNSongsWithUtageMetadata(listOf(rawCNUtage), catalog)
        assertEquals("魔法の力でノンストップ！", enrichedCN[0].comment)
        assertEquals("【魔】", enrichedCN[0].resolvedCharts[0].kanji)
    }

    private val utageZeta =
        """
        {"songId":"one","category":"宴会場","title":"[X]Test","artist":"Band","imageName":"cover.png",
         "version":"MAGiCAL","sheets":[{"type":"utage","difficulty":"【X】","level":"13?","internalLevelValue":13.4,
         "regions":{"jp":true,"intl":true},"regionOverrides":{"intl":{"level":"12+?","internalLevelValue":12.8,
         "version":"CiRCLE PLUS"}}}]}
        """.trimIndent()

    private val utageDX =
        """
        {"category":"宴会場","title":"[X]Test","artist":"Band","imageName":"cover",
         "sheets":[{"type":"utage2p","internalId":123,"difficulty":"【X】","level":"13?",
         "noteCounts":{"tap":7,"hold":9,"slide":11,"touch":13,"break":15,"total":55}}]}
        """.trimIndent()

    private val buddyCN = SongData(
        basicInfo = SongData.BasicInfo("Band", 120, "CN", "宴会場", false, "[X]Test", "25000"),
        charts = listOf(
            SongData.RawChart("L", listOf(1, 2, 3, 4, 5), "X"),
            SongData.RawChart("R", listOf(6, 7, 8, 9, 10), "X")
        ),
        ds = listOf(13.0, 13.0), id = "100123", level = listOf("13?", "13?"), title = "[X]Test", type = "DX"
    )

    private fun convertUtage(
        dx: String, cn: List<SongData> = emptyList(), zeta: String = utageZeta,
        region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.JP
    ): ZetarakuCatalogConverter.ConversionOutput {
        val json = MaimaiAPI.json
        val raw = json.decodeFromString<DXDataRawCatalog>("""{"songs":[$dx]}""")
        val cached = json.encodeToString(DXDataIdMap.serializer(), DXDataIdMap.extract(raw))
        val map = json.decodeFromString<DXDataIdMap>(cached)
        val catalog = json.decodeFromString<ZetarakuCatalog>("""{"songs":[$zeta]}""")
        return ZetarakuCatalogConverter.convertWithMigrations(catalog, region, cn, map)
    }

    @Test
    fun testDXDataIdMapLegacyJSONDecodesWithoutVersionConstants() {
        val legacy = MaimaiAPI.json.decodeFromString<DXDataIdMap>("""{"idsByKey":{"曲|舞萌|DX":10001}}""")
        assertEquals(10001, legacy.idsByKey["曲|舞萌|DX"])
        assertTrue(legacy.versionConstantsByKey == null)
        assertTrue(legacy.utageByTitle == null)
    }

    @Test
    fun testUtageRestoresVerifiedPlayersWithRegionalMetadata() {
        val song = convertUtage(utageDX, listOf(buddyCN), region = MaimaiConstants.ServerRegion.INTL).songs.single()
        assertEquals("100123", song.id)
        assertEquals(buddyCN.charts.map { it.notes }, song.charts.map { it.notes })
        assertEquals(listOf(10, 11), song.resolvedCharts.map { it.recordLevelIndex })
        assertEquals(listOf(12.8, 12.8), song.ds)
        assertEquals(listOf("12+?", "12+?"), song.level)
        assertEquals("CiRCLE PLUS", song.basicInfo.version)
        assertEquals(listOf(13.4, 13.4), convertUtage(utageDX, listOf(buddyCN)).songs.single().ds)
    }

    @Test
    fun testUtageNeverUsesTeamOrOnePlayerAsAnUnverifiedSide() {
        val wrongSplit = utageDX.replace("\"tap\":7,\"hold\":9", "\"tap\":8,\"hold\":8")
        for (dx in listOf(wrongSplit, utageDX.replace("123", "124"), "")) {
            val result = convertUtage(dx, listOf(buddyCN))
            assertTrue(result.migratedIdPairs.isEmpty())
            assertEquals(listOf(0), result.songs.single().resolvedCharts.map { it.totalNotes })
        }
        assertEquals(listOf(0), convertUtage(utageDX).songs.single().resolvedCharts.map { it.totalNotes })
    }

    @Test
    fun testUtageConflictHidesTeamTotalAndOnlyVerifiedRecoveryMovesFavorite() {
        val aggregate = utageZeta.replace(
            "\"regions\"", "\"noteCounts\":{\"tap\":7,\"hold\":9,\"slide\":11,\"touch\":13,\"break\":15,\"total\":55},\"regions\""
        )
        val mismatch = utageDX.replace("cover", "other")
        for (cn in listOf(listOf(buddyCN), emptyList())) {
            val conflict = convertUtage(mismatch, cn, aggregate)
            assertEquals(listOf("zeta_utage_one"), conflict.songs.map { it.id })
            assertEquals(listOf(0), conflict.songs.single().resolvedCharts.map { it.totalNotes })
            assertTrue(conflict.migratedIdPairs.isEmpty())
        }
        // The extra INTL sheet prevents a verified split, but JP still sees only the aggregate.
        val extra = """{"type":"utage","difficulty":"【X】","level":"13?","regions":{"jp":false,"intl":true}}"""
        val multiple = aggregate.replace("]}", ",$extra]}")
        val filtered = convertUtage(utageDX, listOf(buddyCN), multiple)
        assertEquals(listOf(0), filtered.songs.single().resolvedCharts.map { it.totalNotes })
        assertTrue(filtered.migratedIdPairs.isEmpty())
        val international = convertUtage(utageDX, listOf(buddyCN), multiple, MaimaiConstants.ServerRegion.INTL)
        assertEquals(listOf(0, 0), international.songs.single().resolvedCharts.map { it.totalNotes })
        assertTrue(international.migratedIdPairs.isEmpty())

        val sides = multiple.replace(
            """"tap":7,"hold":9,"slide":11,"touch":13,"break":15,"total":55""",
            """"tap":1,"hold":2,"slide":3,"touch":4,"break":5,"total":15"""
        ).replace(
            """"regions":{"jp":false""",
            """"noteCounts":{"tap":6,"hold":7,"slide":8,"touch":9,"break":10,"total":40},"regions":{"jp":false"""
        )
        val explicit = convertUtage(utageDX, listOf(buddyCN), sides, MaimaiConstants.ServerRegion.INTL)
        assertEquals(listOf(15, 40), explicit.songs.single().resolvedCharts.map { it.totalNotes })

        val restored = convertUtage(utageDX, listOf(buddyCN), aggregate)
        assertEquals(listOf(15, 40), restored.songs.single().resolvedCharts.map { it.totalNotes })
        assertEquals(listOf("zeta_utage_one"), restored.migratedIdPairs.map { it.legacyId })
        assertEquals(listOf("100123"), restored.migratedIdPairs.map { it.resolvedId })

        // A second title reusing the temporary key must not migrate that favorite.
        val reused = utageZeta.replace("Test", "Other")
        val collision = convertUtage(utageDX, listOf(buddyCN), "$aggregate,$reused")
        assertTrue(collision.migratedIdPairs.isEmpty())
        val retired = reused.replace("\"jp\":true,\"intl\":true", "\"jp\":false,\"intl\":false")
        val current = convertUtage(utageDX, listOf(buddyCN), "$aggregate,$retired")
        assertEquals(listOf("100123"), current.songs.map { it.id })
        assertTrue(current.migratedIdPairs.isEmpty())
    }

    @Test
    fun testUtageFavoriteDoesNotMergeWithDerivedSibling() {
        val base = SongData(
            basicInfo = SongData.BasicInfo("Band", 120, "CN", "舞萌", false, "Test", "25000"),
            charts = emptyList(), ds = emptyList(), id = "123", level = emptyList(), title = "Test", type = "SD"
        )
        val sibling = utageZeta.replace("one", "two").replace("X", "Y")
        val result = convertUtage(utageDX, listOf(buddyCN, base), "$utageZeta,$sibling")
        assertEquals(listOf("zeta_utage_one", "zeta_utage_two"), result.songs.map { it.id })
        assertTrue(result.migratedIdPairs.isEmpty())
        assertEquals(listOf(15, 40), result.songs.first().resolvedCharts.map { it.totalNotes })
        assertEquals("cover.png", result.songs.first().remoteCoverName)
        assertTrue(result.songs.first().preferRemoteCover == true)
        val criteria = SongFilterCriteria(selectedGenres = setOf("宴会場"), onlyFavorites = true)
        fun favorites(songs: List<SongData>, id: String) =
            SongFilter.apply(songs = songs, criteria = criteria, favoriteIds = setOf(id)).map { it.title }
        val first = result.songs.first()
        val second = result.songs.last()
        assertEquals(listOf("[X]Test"), favorites(result.songs, first.id))
        assertEquals(listOf("[Y]Test"), favorites(result.songs, second.id))
        assertTrue(favorites(result.songs, "100123").isEmpty())

        val jpOnly = utageZeta.replace("\"intl\":true", "\"intl\":false")
        val intlOnly = sibling.replace("\"jp\":true", "\"jp\":false")
        // The active sibling must not inherit a number that the reference catalogs still own.
        val inactive = jpOnly.replace("\"jp\":true", "\"jp\":false")
        val other = sibling.replace("Band", "Other Artist")
        for ((knownDX, refs) in listOf(utageDX to listOf(buddyCN, base), "" to listOf(buddyCN, base), utageDX to listOf(base))) {
            val remaining = convertUtage(knownDX, refs, "$inactive,$other")
            assertEquals(listOf(second.id), remaining.songs.map { it.id })
            assertTrue(favorites(remaining.songs, "100123").isEmpty())
            assertTrue(remaining.migratedIdPairs.isEmpty())
        }
        val unique = convertUtage(utageDX, listOf(buddyCN, base), jpOnly)
        assertEquals(listOf("100123"), unique.songs.map { it.id })
        assertTrue(unique.songs.single().preferRemoteCover == null)
        assertEquals(listOf("100123"), unique.migratedIdPairs.map { it.resolvedId })
        val mismatch = utageDX.replace("cover", "other")
        val duplicateDX = utageDX + "," + utageDX.replace("Test", "Other")
        for (dx in listOf(utageDX, mismatch, duplicateDX)) {
            for (cn in listOf(listOf(buddyCN, base), listOf(base))) {
                val both = convertUtage(dx, cn, "$utageZeta,$sibling")
                assertEquals(listOf(first.id, second.id), both.songs.map { it.id })
                assertTrue(favorites(both.songs, "100123").isEmpty())
                assertTrue(both.migratedIdPairs.isEmpty())
                for (catalog in listOf("$jpOnly,$intlOnly", "$intlOnly,$jpOnly")) {
                    val jp = convertUtage(dx, cn, catalog, MaimaiConstants.ServerRegion.JP)
                    val intl = convertUtage(dx, cn, catalog, MaimaiConstants.ServerRegion.INTL)
                    assertEquals(listOf(first.id), jp.songs.map { it.id })
                    assertEquals(listOf(second.id), intl.songs.map { it.id })
                    assertTrue(favorites(intl.songs, first.id).isEmpty())
                    assertTrue(favorites(jp.songs, second.id).isEmpty())
                    assertTrue(favorites(intl.songs, "100123").isEmpty())
                    assertTrue(jp.migratedIdPairs.isEmpty() && intl.migratedIdPairs.isEmpty())
                }
            }
        }
    }

    @Test
    fun testRetiredUtageDoesNotClaimCurrentNumericId() {
        for ((title, marker, number) in listOf(Triple("Love You", "協", 18), Triple("CYCLES", "宴", 230))) {
            val base = SongData(
                basicInfo = SongData.BasicInfo("Band", 120, "CN", "舞萌", false, title, "25000"),
                charts = emptyList(), ds = emptyList(), id = number.toString(), level = emptyList(), title = title, type = "SD"
            )
            val active = utageZeta.replace("[X]Test", "[$marker]$title").replace("【X】", "【$marker】")
            val old = utageZeta.replace("one", "old").replace("[X]Test", "$title (宴)")
            val retired = old.replace("\"jp\":true,\"intl\":true", "\"cn\":false,\"intl\":false,\"jp\":false,\"usa\":false")
            val id = (100_000 + number).toString()
            for (region in listOf(MaimaiConstants.ServerRegion.JP, MaimaiConstants.ServerRegion.INTL)) {
                val current = convertUtage("", listOf(base), "$retired,$active", region)
                assertEquals(listOf(id), current.songs.map { it.id })
                val intlOnly = old.replace("\"jp\":true,", "")
                val contested = convertUtage("", listOf(base), "$intlOnly,$active", region)
                assertTrue(contested.songs.none { it.id == id })
                assertEquals(if (region == MaimaiConstants.ServerRegion.JP) 1 else 2, contested.songs.size)
            }
        }
    }

    @Test
    fun testUtageReusedSourceIdCannotClaimLegacyFavorite() {
        val other = utageZeta.replace("X", "Y")
        val result = convertUtage("", zeta = "$utageZeta,$other")
        val reversed = convertUtage("", zeta = "$other,$utageZeta")
        val ids = result.songs.map { it.id }
        assertEquals(2, ids.toSet().size)
        assertEquals(ids, reversed.songs.reversed().map { it.id })
        assertTrue("zeta_utage_one" !in ids)
        assertTrue(result.migratedIdPairs.isEmpty())

        val jpOnly = utageZeta.replace("\"intl\":true", "\"intl\":false")
        val intlOnly = utageZeta.replace("\"jp\":true", "\"jp\":false")
        val catalog = "$jpOnly,$intlOnly"
        val jp = convertUtage("", zeta = catalog, region = MaimaiConstants.ServerRegion.JP)
        val intl = convertUtage("", zeta = catalog, region = MaimaiConstants.ServerRegion.INTL)
        assertNotEquals(jp.songs.single().id, intl.songs.single().id)
    }

    @Test
    fun testUtageVariantKeysOnlyRefineActualSourceCollisions() {
        val variants = listOf(
            utageZeta,
            utageZeta.replace("12+?", "13?"),
            utageZeta.replace("12.8", "12.9"),
            utageZeta.replace("12.8", "12.8,\"levelValue\":12.0"),
            utageZeta.replace("CiRCLE PLUS", "CiRCLE"),
            utageZeta.replace("13.4", "13.5"),
            utageZeta.replace("13.4", "13.4,\"levelValue\":13.0")
        )
        val jp = convertUtage("", zeta = variants.joinToString(","))
        val intl = convertUtage("", zeta = variants.reversed().joinToString(","), region = MaimaiConstants.ServerRegion.INTL)
        val ids = jp.songs.map { it.id }
        assertEquals(variants.size, ids.toSet().size)
        assertEquals(ids, intl.songs.reversed().map { it.id })
        assertTrue("zeta_utage_one" !in ids)
        assertTrue(jp.migratedIdPairs.isEmpty() && intl.migratedIdPairs.isEmpty())
        val decimal = variants.joinToString(",").replace("12.8", "12.80")
        assertEquals(ids, convertUtage("", zeta = decimal).songs.map { it.id })
        val zero = variants.joinToString(",").replace("12.8", "0.0")
        val negativeZero = zero.replace("0.0", "-0.0")
        assertEquals(convertUtage("", zeta = zero).songs.map { it.id },
            convertUtage("", zeta = negativeZero).songs.map { it.id })

        // A different title already disambiguates the source. An override update must not change its key.
        val other = utageZeta.replace("X", "Y")
        assertEquals(convertUtage("", zeta = "$utageZeta,$other").songs.map { it.id },
            convertUtage("", zeta = variants[1] + "," + other).songs.map { it.id })
    }

    @Test
    fun testUtageSingleNeedsExactCompleteEvidenceAndKeepsLocalNotes() {
        val single = utageDX.replace("utage2p", "utage")
        val renamed = SongData(
            basicInfo = SongData.BasicInfo("Band", 120, "CN", "宴会場", false, "[宴]Test", "25000"),
            charts = listOf(SongData.RawChart("CN", listOf(7, 9, 11, 13, 15), "X")),
            ds = listOf(13.0), id = "100123", level = listOf("13?"), title = "[宴]Test", type = "DX",
            alias = listOf("CN only")
        )
        val renamedResult = convertUtage(single, listOf(renamed))
        assertEquals("100123", renamedResult.migratedIdPairs.single().resolvedId)
        val song = renamedResult.songs.single()
        assertTrue(song.alias == null)
        assertEquals("-", song.charts.first().charter)
        assertEquals(listOf(listOf(7, 9, 11, 13, 15)), song.charts.map { it.notes })
        assertEquals("[X]Test", song.title)
        assertEquals("100123", song.id)
        val local = utageZeta.replace(
            "\"regions\"", "\"noteCounts\":{\"tap\":1,\"hold\":0,\"slide\":0,\"touch\":0,\"break\":0,\"total\":1},\"regions\""
        )
        assertEquals(listOf(1), convertUtage(single, zeta = local).songs.single().resolvedCharts.map { it.totalNotes })
        for ((old, new) in listOf(
            "Band" to "Other", "cover" to "other", "【X】" to "【Y】", "13?" to "14?",
            "[X]" to "[宴]", "\"touch\":13," to "", "55" to "54", "123" to "0"
        )) {
            val result = convertUtage(single.replace(old, new))
            assertEquals(old, listOf(0), result.songs.single().resolvedCharts.map { it.totalNotes })
            assertTrue(old, result.migratedIdPairs.isEmpty())
        }
    }

    @Test
    fun testUtageDuplicateTitlesStayIndependent() {
        val both = utageZeta + "," + utageZeta.replace("\"one\"", "\"two\"")
        val result = convertUtage(utageDX, listOf(buddyCN), both)
        assertEquals(listOf("zeta_utage_one", "zeta_utage_two"), result.songs.map { it.id })
        assertTrue(result.migratedIdPairs.isEmpty())
        assertTrue(result.songs.all { song -> song.resolvedCharts.map { it.totalNotes } == listOf(0) })
        val reused = utageDX.replace("Test", "Other")
        assertEquals("zeta_utage_one", convertUtage("$utageDX,$reused").songs.single().id)
        val other = utageDX.replace("123", "124")
        assertEquals("zeta_utage_one", convertUtage("$utageDX,$other").songs.single().id)
        assertEquals("zeta_utage_one", convertUtage(utageDX, listOf(buddyCN, buddyCN)).songs.single().id)
    }

    @Test
    fun testDynamicB15VersionWindowForINTLAndJP() {
        val json = """
            {
              "versions": [
                { "version": "CiRCLE", "abbr": "CiRCLE (丸)" },
                { "version": "CiRCLE PLUS", "abbr": "CiRCLE+ (廻)" },
                { "version": "MAGiCAL", "abbr": "MAGiCAL (魔)" },
                { "version": "MAGiCAL PLUS", "abbr": "MAGiCAL+" }
              ],
              "songs": [
                {
                  "songId": "s_circle",
                  "category": "maimai",
                  "title": "Circle Song",
                  "artist": "A",
                  "bpm": 150.0,
                  "imageName": "c.png",
                  "version": "CiRCLE",
                  "sheets": [
                    { "type": "dx", "difficulty": "master", "level": "14", "internalLevelValue": 14.0, "regions": { "jp": true, "intl": true }, "version": "CiRCLE" }
                  ]
                },
                {
                  "songId": "s_circle_plus",
                  "category": "maimai",
                  "title": "Circle Plus Song",
                  "artist": "A",
                  "bpm": 150.0,
                  "imageName": "cp.png",
                  "version": "CiRCLE PLUS",
                  "sheets": [
                    { "type": "dx", "difficulty": "master", "level": "14", "internalLevelValue": 14.2, "regions": { "jp": true, "intl": true }, "version": "CiRCLE PLUS" }
                  ]
                },
                {
                  "songId": "s_magical",
                  "category": "maimai",
                  "title": "Magical Song",
                  "artist": "A",
                  "bpm": 150.0,
                  "imageName": "m.png",
                  "version": "MAGiCAL",
                  "sheets": [
                    { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.7, "regions": { "jp": true, "intl": true }, "version": "MAGiCAL" }
                  ]
                },
                {
                  "songId": "s_magical_plus",
                  "category": "maimai",
                  "title": "Magical Plus Song",
                  "artist": "A",
                  "bpm": 150.0,
                  "imageName": "mp.png",
                  "version": "MAGiCAL PLUS",
                  "sheets": [
                    { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.9, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL PLUS" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val catalog = MaimaiAPI.json.decodeFromString<ZetarakuCatalog>(json)

        val intlSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog = catalog,
            region = MaimaiConstants.ServerRegion.INTL,
            cnReference = emptyList(),
            dxIdMap = null
        ).songs
        val intlByTitle = intlSongs.associateBy { it.title }
        assertEquals(false, intlByTitle["Circle Song"]?.basicInfo?.isNew)
        assertEquals(true, intlByTitle["Circle Plus Song"]?.basicInfo?.isNew)
        assertEquals(true, intlByTitle["Magical Song"]?.basicInfo?.isNew)

        // JP has MAGiCAL PLUS active -> B15 window advances to the latest 2 (MAGiCAL + MAGiCAL PLUS), NOT CiRCLE PLUS
        val jpSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog = catalog,
            region = MaimaiConstants.ServerRegion.JP,
            cnReference = emptyList(),
            dxIdMap = null
        ).songs
        val jpByTitle = jpSongs.associateBy { it.title }
        assertEquals(false, jpByTitle["Circle Plus Song"]?.basicInfo?.isNew)
        assertEquals(true, jpByTitle["Magical Song"]?.basicInfo?.isNew)
        assertEquals(true, jpByTitle["Magical Plus Song"]?.basicInfo?.isNew)
    }

    @Test
    fun testShortGenreAndAllVersionAndRankAssetsExist() {
        assertEquals("VOCALOID", MaimaiConstants.shortGenreDisplayName("niconico & VOCALOID"))
        assertEquals("流行&动漫", MaimaiConstants.shortGenreDisplayName("流行&动漫"))

        for (ver in MaimaiConstants.cnVersions) {
            assertNotNull("Missing CN version asset: ${ver.asset}", MaimaiConstants.drawableResId(ver.asset))
        }
        for (ver in MaimaiConstants.jpVersions) {
            assertNotNull("Missing JP version asset: ${ver.asset}", MaimaiConstants.drawableResId(ver.asset))
        }

        for (rate in MaimaiConstants.validRankKeys) {
            val cnAsset = MaimaiConstants.rankAssetName(rate, MaimaiConstants.ServerRegion.CN)
            val intlAsset = MaimaiConstants.rankAssetName(rate, MaimaiConstants.ServerRegion.INTL)
            val jpAsset = MaimaiConstants.rankAssetName(rate, MaimaiConstants.ServerRegion.JP)
            assertTrue(cnAsset.contains("_circle_"))
            assertTrue(intlAsset.contains("_circle_"))
            assertEquals(cnAsset, intlAsset)
            assertEquals(intlAsset, jpAsset)
            assertNotNull("Missing CiRCLE rank asset: $cnAsset", MaimaiConstants.drawableResId(cnAsset))
            assertNotNull("Missing CiRCLE rank asset: $jpAsset", MaimaiConstants.drawableResId(jpAsset))
        }
        assertNotNull(MaimaiConstants.drawableResId(MaimaiConstants.rankAssetName("ap", MaimaiConstants.ServerRegion.JP)))
        // CiRCLE header rating plate is a bundled WebP sprite name (no drawable).
        assertEquals("11", Best50Renderer.ratingPlateName(15_500))
    }
}
