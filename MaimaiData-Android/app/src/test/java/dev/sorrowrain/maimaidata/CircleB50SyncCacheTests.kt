package dev.sorrowrain.maimaidata

import dev.sorrowrain.maimaidata.models.LXNSBinding
import dev.sorrowrain.maimaidata.models.PlayerDecoration
import dev.sorrowrain.maimaidata.models.PlayerIdentity
import dev.sorrowrain.maimaidata.models.ScoreAuthMethod
import dev.sorrowrain.maimaidata.models.SelfHostedBinding
import dev.sorrowrain.maimaidata.models.SyncBackendProfileDTO
import dev.sorrowrain.maimaidata.services.CNDirectSyncEngine
import dev.sorrowrain.maimaidata.services.CoverImageManager
import dev.sorrowrain.maimaidata.services.MaimaiAPI
import dev.sorrowrain.maimaidata.services.TrophyMetadataCache
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regression tests for the CiRCLE B50 follow-up: CN full-profile
 * (`GetUserDataApi`) decoding/merging and degradation, LXNS player-profile
 * upload payload hygiene, persistent decoration/trophy caches. No network.
 */
class CircleB50SyncCacheTests {

    // MARK: - GetUserDataApi decoding & preview merge

    @Test
    fun testUserDataDecodingToleratesMissingFields() {
        // Partial object: only a few fields present, the rest must decode null.
        val partial = """{"userData":{"userName":"Tester","plateId":550101,"totalAwake":12}}"""
        val decoded = MaimaiAPI.json.decodeFromString<CNDirectSyncEngine.UserDataResponse>(partial)
        assertEquals("Tester", decoded.userData?.userName)
        assertEquals(550101, decoded.userData?.plateId)
        assertEquals(12, decoded.userData?.totalAwake)
        assertNull(decoded.userData?.frameId)
        assertNull(decoded.userData?.partnerId)
        assertNull(decoded.userData?.courseRank)
        assertNull(decoded.userData?.lastDataVersion)

        // Missing `userData` entirely also decodes (degrade-to-preview path).
        val empty = MaimaiAPI.json.decodeFromString<CNDirectSyncEngine.UserDataResponse>("""{"returnCode":1}""")
        assertNull(empty.userData)
    }

    @Test
    fun testMergedFullProfilePrefersUserDataAndFallsBackToPreview() {
        val payload = """{"userData":{"userName":"Full","iconId":101,"plateId":202,"titleId":303,"frameId":404,"partnerId":505,"courseRank":7,"classRank":9,"playerRating":16000,"highestRating":16500,"playCount":321,"totalAwake":42,"lastDataVersion":"1.60","lastPlayDate":"2026-01-01 10:00:00"}}"""
        val userData = MaimaiAPI.json.decodeFromString<CNDirectSyncEngine.UserDataResponse>(payload).userData
        val merged = CNDirectSyncEngine.mergedFullProfile(
            userId = 1001, userName = "Tester",
            previewPlayerRating = 15000, previewIconId = 1, previewNameplateId = 2, previewTrophyId = 3,
            previewLastDataVersion = "preview-v", previewLastPlayDate = "preview-date",
            userData = userData
        )
        assertEquals("Tester", merged.userName)
        assertEquals(16000, merged.playerRating)
        assertEquals(101, merged.iconId)
        assertEquals(202, merged.nameplateId) // plateId -> nameplateId
        assertEquals(303, merged.trophyId)    // titleId -> trophyId
        assertEquals(404, merged.frameId)
        assertEquals(505, merged.partnerId)
        assertEquals(7, merged.courseRank)
        assertEquals(9, merged.classRank)
        assertEquals(16500, merged.highestRating)
        assertEquals(321, merged.playCount)
        assertEquals(42, merged.totalAwake)
        assertEquals("1.60", merged.lastDataVersion)
        assertEquals("2026-01-01 10:00:00", merged.lastPlayDate)

        // Sparse UserData: preview fills the gaps it does not cover.
        val sparse = CNDirectSyncEngine.UserData(frameId = 9)
        val sparseMerged = CNDirectSyncEngine.mergedFullProfile(
            userId = 1001, userName = "Tester",
            previewPlayerRating = 15000, previewIconId = 1, previewNameplateId = 2, previewTrophyId = 3,
            previewLastDataVersion = "preview-v", previewLastPlayDate = "preview-date",
            userData = sparse
        )
        assertEquals(15000, sparseMerged.playerRating)
        assertEquals(1, sparseMerged.iconId)
        assertEquals(2, sparseMerged.nameplateId)
        assertEquals(3, sparseMerged.trophyId)
        assertEquals(9, sparseMerged.frameId)
        assertEquals("preview-v", sparseMerged.lastDataVersion)
    }

    @Test
    fun testMergedFullProfileWithNilUserDataIsExactlyPreview() {
        // GetUserDataApi failure path: profile must equal the preview values.
        val merged = CNDirectSyncEngine.mergedFullProfile(
            userId = 1001, userName = "Tester",
            previewPlayerRating = 15000, previewIconId = 1, previewNameplateId = 2, previewTrophyId = 3,
            previewLastDataVersion = "preview-v", previewLastPlayDate = "preview-date",
            userData = null
        )
        assertEquals(15000, merged.playerRating)
        assertEquals(1, merged.iconId)
        assertEquals(2, merged.nameplateId)
        assertEquals(3, merged.trophyId)
        assertEquals("preview-v", merged.lastDataVersion)
        assertEquals("preview-date", merged.lastPlayDate)
        assertNull(merged.frameId)
        assertNull(merged.partnerId)
        assertNull(merged.courseRank)
        assertNull(merged.highestRating)
        assertNull(merged.playCount)
        assertNull(merged.totalAwake)
    }

    @Test
    fun testSyncBackendProfileDTOLegacyJSONDecodesWithNilNewFields() {
        val legacy = """{"userId":1001,"userName":"Tester","playerRating":15000,"iconId":1,"nameplateId":2,"trophyId":3}"""
        val decoded = MaimaiAPI.json.decodeFromString<SyncBackendProfileDTO>(legacy)
        assertEquals(1001L, decoded.userId)
        assertEquals(3, decoded.trophyId)
        assertNull(decoded.frameId)
        assertNull(decoded.partnerId)
        assertNull(decoded.courseRank)
        assertNull(decoded.classRank)
        assertNull(decoded.highestRating)
        assertNull(decoded.playCount)
        assertNull(decoded.totalAwake)
        assertNull(decoded.lastDataVersion)

        val full = """{"userId":1001,"frameId":404,"partnerId":505,"courseRank":7,"classRank":9,"highestRating":16500,"playCount":321,"totalAwake":42}"""
        val decodedFull = MaimaiAPI.json.decodeFromString<SyncBackendProfileDTO>(full)
        assertEquals(404, decodedFull.frameId)
        assertEquals(505, decodedFull.partnerId)
        assertEquals(7, decodedFull.courseRank)
        assertEquals(9, decodedFull.classRank)
        assertEquals(16500, decodedFull.highestRating)
        assertEquals(321, decodedFull.playCount)
        assertEquals(42, decodedFull.totalAwake)
    }

    // MARK: - Binding application (retain-on-absent, trophy reset)

    @Test
    fun testSelfHostedApplyCNProfileRetainsAndResetsTrophyGroup() {
        var binding = SelfHostedBinding(
            externalUserId = 1001, displayName = "Tester", playerRating = 15000, boundAtEpochMs = 1000,
            iconId = 11, nameplateId = 22, trophyId = 33, courseRank = 3, classRank = 4,
            trophyName = "Old", trophyColor = "gold",
            frameId = 44, partnerId = 55, highestRating = 16000, playCount = 100, totalAwake = 10,
            lastDataVersion = "v1", lastPlayDate = "d1"
        )

        // Quick-sync style all-null/zero profile must not erase known values.
        binding = binding.applyCNProfile(iconId = 0, nameplateId = null, trophyId = null, frameId = 0)
        assertEquals(11, binding.iconId)
        assertEquals(22, binding.nameplateId)
        assertEquals(44, binding.frameId)
        assertEquals("Old", binding.trophyName)
        assertEquals(10, binding.totalAwake)

        // Full profile overwrites; a changed trophy id drops name/color.
        binding = binding.applyCNProfile(
            trophyId = 99, frameId = 66, partnerId = 77, courseRank = 8,
            highestRating = 17000, playCount = 200, totalAwake = 20,
            lastDataVersion = "v2", lastPlayDate = "d2"
        )
        assertEquals(99, binding.trophyId)
        assertNull(binding.trophyName)
        assertNull(binding.trophyColor)
        assertEquals(66, binding.frameId)
        assertEquals(77, binding.partnerId)
        assertEquals(8, binding.courseRank)
        assertEquals(17000, binding.highestRating)
        assertEquals(200, binding.playCount)
        assertEquals(20, binding.totalAwake)
        assertEquals("v2", binding.lastDataVersion)
        assertEquals("d2", binding.lastPlayDate)
        assertEquals(66, binding.decoration.frameId)
        assertEquals(20, binding.decoration.totalAwake)
        assertEquals(66, binding.decoration.positiveFrameId)
    }

    @Test
    fun testLXNSBindingApplyDecorationFrameStarAndTrophyGroup() {
        val binding = LXNSBinding(
            authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "oidc_1", displayName = "LX", friendCode = null,
            hasWriteScope = true, boundAtEpochMs = 1000,
            iconId = 1, trophyId = 5, trophyName = "Old", trophyColor = "gold"
        ).applyLXNSDecoration(
            PlayerDecoration(iconId = 2, trophyId = 6, frameId = 7, totalAwake = 33)
        )
        assertEquals(2, binding.iconId)
        assertEquals(7, binding.frameId)
        assertEquals(33, binding.star)
        assertEquals(6, binding.trophyId)
        assertNull(binding.trophyName) // new trophy id: old metadata dropped
        assertNull(binding.trophyColor)
        assertEquals(7, binding.decoration.frameId)
        assertEquals(33, binding.decoration.star)
    }

    @Test
    fun testResolvedDecorationFrameAndStarPriority() {
        val direct = SelfHostedBinding(
            externalUserId = 1001, displayName = "CN", playerRating = null, boundAtEpochMs = 0,
            frameId = 10, totalAwake = 11
        )
        val lxns = LXNSBinding(
            authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "k", displayName = "LX", friendCode = null,
            hasWriteScope = false, boundAtEpochMs = 0,
            frameId = 20, star = 22
        )
        assertEquals(10, PlayerIdentity(selfHosted = direct, lxns = lxns).resolvedDecoration.frameId)
        assertEquals(11, PlayerIdentity(selfHosted = direct, lxns = lxns).resolvedDecoration.totalAwake)

        val lxnsOnly = PlayerIdentity(lxns = lxns).resolvedDecoration
        assertEquals(20, lxnsOnly.frameId)
        assertEquals(22, lxnsOnly.totalAwake)
    }

    @Test
    fun testApplyTrophyMetadataOnlyOnMatchingTrophyId() {
        val identity = PlayerIdentity(
            selfHosted = SelfHostedBinding(
                externalUserId = 1001, displayName = "CN", playerRating = null, boundAtEpochMs = 0, trophyId = 5
            ),
            lxns = LXNSBinding(
                authMethod = ScoreAuthMethod.LXNS_OAUTH, accountKey = "k", displayName = "LX", friendCode = null,
                hasWriteScope = false, boundAtEpochMs = 0, trophyId = 6
            )
        )
        // CN carries trophy 5, LXNS trophy 6: each gets only its own metadata.
        val afterFive = identity.applyTrophyMetadata(trophyId = 5, name = "Five", color = "gold")
        assertEquals("Five", afterFive?.selfHosted?.trophyName)
        assertNull(afterFive?.lxns?.trophyName)
        val afterSix = afterFive!!.applyTrophyMetadata(trophyId = 6, name = "Six", color = "silver")
        assertEquals("Six", afterSix?.lxns?.trophyName)
        assertEquals("gold", afterSix?.selfHosted?.trophyColor)
        // Unknown id / blank name never attaches.
        assertNull(afterSix!!.applyTrophyMetadata(trophyId = 999, name = "Nope", color = "gold"))
        assertNull(afterSix.applyTrophyMetadata(trophyId = 5, name = "   ", color = "gold"))
        assertEquals("Five", afterSix.selfHosted?.trophyName)
    }

    // MARK: - LXNS player-profile upload payload

    @Test
    fun testLXNSPlayerProfilePayloadOmitsZeroAndBlankFields() {
        val payload = MaimaiAPI.makeLXNSPlayerProfilePayload(
            name = "  Tester  ", rating = 16000, courseRank = 7, classRank = 9, star = 42,
            iconId = 101, nameplateId = 202, frameId = 303, trophyId = 404
        )
        val objectJson = MaimaiAPI.json.parseToJsonElement(
            MaimaiAPI.json.encodeToString(payload)
        ).jsonObject
        assertEquals("Tester", objectJson["name"]?.jsonPrimitive?.content)
        assertEquals(16000, objectJson["rating"]?.jsonPrimitive?.int)
        assertEquals(7, objectJson["course_rank"]?.jsonPrimitive?.int)
        assertEquals(9, objectJson["class_rank"]?.jsonPrimitive?.int)
        assertEquals(42, objectJson["star"]?.jsonPrimitive?.int)
        assertEquals(101, (objectJson["icon"] as JsonObject)["id"]?.jsonPrimitive?.int)
        assertEquals(202, (objectJson["name_plate"] as JsonObject)["id"]?.jsonPrimitive?.int)
        assertEquals(303, (objectJson["frame"] as JsonObject)["id"]?.jsonPrimitive?.int)
        assertEquals(404, (objectJson["trophy"] as JsonObject)["id"]?.jsonPrimitive?.int)

        // Zero/blank inputs produce an empty payload (upload becomes a no-op),
        // never a request that would clear cloud fields.
        val empty = MaimaiAPI.makeLXNSPlayerProfilePayload(
            name = "   ", rating = 0, courseRank = 0, classRank = null, star = 0,
            iconId = 0, nameplateId = -1, frameId = null, trophyId = 0
        )
        assertTrue(empty.isEmpty)
        val emptyObject = MaimaiAPI.json.parseToJsonElement(
            MaimaiAPI.json.encodeToString(empty)
        ).jsonObject
        assertTrue(emptyObject.isEmpty())
    }

    // MARK: - CoverImageManager decoration keys/URLs

    @Test
    fun testCoverThumbnailsKeepExportCacheKeysSeparate() {
        val key = "jacket_remote_sample"
        assertEquals(key, CoverImageManager.coverMemoryKey(key, 0))
        assertFalse(CoverImageManager.coverMemoryKey(key, null) == key)
        assertFalse(CoverImageManager.coverMemoryKey(key, 200) == key)
        assertFalse(CoverImageManager.coverMemoryKey(key, 200) == CoverImageManager.coverMemoryKey(key, 336))
    }

    @Test
    fun testCoverImageManagerPlateAndFrameKeysAndURLs() {
        assertEquals("player_plate_550101", CoverImageManager.playerPlateCacheKey(550101))
        assertEquals("player_frame_123", CoverImageManager.playerFrameCacheKey(123))
        assertEquals("player_icon_42", CoverImageManager.playerIconCacheKey(42))
        assertEquals(
            listOf("https://assets2.lxns.net/maimai/plate/550101.png"),
            CoverImageManager.playerPlateURLs(550101)
        )
        assertEquals(
            listOf("https://assets2.lxns.net/maimai/frame/123.png"),
            CoverImageManager.playerFrameURLs(123)
        )
        assertEquals(
            listOf("https://assets2.lxns.net/maimai/icon/42.png"),
            CoverImageManager.playerIconURLs(42)
        )
        // Keys must stay isolated from each other and from song covers.
        assertFalse(CoverImageManager.playerPlateCacheKey(42) == CoverImageManager.playerIconCacheKey(42))
        assertFalse(CoverImageManager.playerFrameCacheKey(42) == CoverImageManager.playerIconCacheKey(42))
    }

    // MARK: - TrophyMetadataCache persistence

    @Test
    fun testTrophyMetadataCachePersistsAcrossInstances() {
        val dir = Files.createTempDirectory("trophy-cache-tests").toFile()
        try {
            val file = File(dir, "trophy_metadata_cache.json")
            val cache = TrophyMetadataCache(file)
            assertNull(cache.metadata(5))
            assertTrue(cache.store("  Champion  ", " rainbow ", 5))
            assertEquals("Champion", cache.metadata(5)?.name)
            assertEquals("rainbow", cache.metadata(5)?.color)
            assertEquals(1, cache.count)

            // Blank names and non-positive ids never overwrite/store.
            assertFalse(cache.store("   ", "gold", 5))
            assertFalse(cache.store("Ghost", "gold", 0))
            assertEquals("Champion", cache.metadata(5)?.name)
            assertNull(cache.metadata(0))
            assertNull(cache.metadata(-3))

            // A fresh instance over the same file sees the persisted entry.
            val reloaded = TrophyMetadataCache(file)
            assertEquals("Champion", reloaded.metadata(5)?.name)
            assertEquals("rainbow", reloaded.metadata(5)?.color)
            assertEquals(1, reloaded.count)
        } finally {
            dir.deleteRecursively()
        }
    }
}
