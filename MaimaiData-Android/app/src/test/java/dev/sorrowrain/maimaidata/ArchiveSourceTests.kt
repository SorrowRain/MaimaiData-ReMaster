package dev.sorrowrain.maimaidata

import dev.sorrowrain.maimaidata.models.*
import dev.sorrowrain.maimaidata.services.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ArchiveSourceTests {
    @Test fun profileFieldPolicyAndAccountCheck() {
        val file = listOf("../../", "../", "").map { File(it + "shared_archive/player_fields_v1.json") }.first { it.isFile }
        val rules = Json.decodeFromString<Map<String, Map<String, String>>>(file.readText())
        assertEquals(mapOf("cn.profile" to 72, "cn.preview" to 15, "cn.rival" to 1), rules.mapValues { it.value.size })
        val archive = DirectArchive(rules)
        val body = """{"userId":7,"userData":{"userId":7,"playerRating":0,"userName":null,"charaSlot":[1,null,3],"charaLockSlot":[{}],"unknownSecret":"secret"}}""".encodeToByteArray()
        archive.profile("cn.profile", body, 7)
        val profile = archive.finish(true).single { it.source == "cn.profile" }
        assertEquals("partial", profile.coverage)
        assertEquals(mapOf("playerRating" to "0", "userName" to "null", "charaSlot" to "[1,null,3]"), profile.fields)
        assertThrows(CNDirectSyncError::class.java) { archive.profile("cn.profile", body, 8) }
        archive.profile("cn.preview", """{"isInherit":false}""".encodeToByteArray(), 7)
        val first = archive.finish(true)
        assertEquals("false", first.single { it.source == "cn.preview" }.fields["isInherit"])
        assertEquals("failed", first.single { it.source == "cn.profile" }.coverage)
        assertFalse(archive.finish(false).any { it.source == "cn.preview" })
    }

    @Test fun invalidPagesNeverCompleteFullSync() {
        fun validate(json: String) = Json.decodeFromString<CNDirectSyncEngine.MusicPage>(json).validatedSongs(true, 7).size
        assertEquals(0, validate("""{"userMusicList":[],"nextIndex":0}"""))
        for (json in listOf(
            """{"userMusicList":[],"nextIndex":3}""", """{"userId":8,"userMusicList":[]}""",
            """{"userMusicList":[{}]}""", """{"userMusicList":[{"userMusicDetailList":null}]}""",
            """{"userMusicList":[{"length":1,"userMusicDetailList":[]}]}""", """{"userMusicList":[],"length":1}"""
        )) assertThrows(CNDirectSyncError::class.java) { validate(json) }
    }

    @Test fun fullAndQuickPreserveDifferentObservations() {
        fun chart(json: String, full: Boolean) =
            Json.decodeFromString<CNDirectSyncEngine.MusicPage.Detail>(json).archived(4, full)
        val zero = chart("""{"level":2,"playCount":0}""", true)
        assertEquals(0, zero.playCount)
        assertNull(zero.achievements)
        val quick = """{"level":2,"achievement":999000,"deluxscoreMax":10}"""
        assertNull(chart(quick, false).playCount)
        assertThrows(CNDirectSyncError::class.java) { chart(quick, true) }
        for (count in listOf(12, 15)) {
            val value = chart("""{"level":2,"achievement":999000,"deluxscoreMax":10,"playCount":$count,"extNum1":3}""", true)
            assertEquals(count, value.playCount)
            assertEquals("3", value.fields["extNum1"])
        }
    }

    @Test fun unbindAndRebindPersistsAccountBoundary() {
        val channel = SyncChannelKind.SELF_HOSTED
        val binding = SelfHostedBinding(externalUserId = 1, displayName = "A", boundAtEpochMs = 1)
        val first = PlayerIdentity(selfHosted = binding).recordBindingChange(channel, null)
        val removed = first.copy(selfHosted = null).recordBindingChange(channel, first)
        val stored = Json.decodeFromString<PlayerIdentity>(Json.encodeToString(removed))
        assertThrows(MaimaiAPIException.Unauthorized::class.java) {
            stored.copy(selfHosted = binding.copy(externalUserId = 2)).recordBindingChange(channel, stored)
        }
        val next = stored.copy(selfHosted = binding).recordBindingChange(channel, stored)
        assertEquals(first.archiveLink(channel).id, next.archiveLink(channel).id)
        assertEquals(3L, next.archiveLink(channel).version)
        assertEquals(0L, next.archiveLink(SyncChannelKind.LXNS).version)
    }

    @Test fun scoreAliasesAndDiagnosticRedaction() {
        val row = """{"song_id":1,"level_index":3,"achievements":98,"dx_score":321,"title":"A","type":"SD"}"""
        val missing = row.replace("\"dx_score\":321,", "")
        val response = MaimaiAPI.decodeDivingFishRecords(200, """{"records":[$row,$missing]}""".encodeToByteArray())
        val source = SourceSample.divingFish(response)
        assertEquals(321, source.charts[0].dxScore)
        assertNull(source.charts[1].dxScore)
        assertNull(source.charts[1].fields["ds"])
        assertNull(source.charts[1].rate)
        assertEquals(0, response.records[1].dxScore)
        val clean = SyncDiagnostics.redactSensitiveTokens("Basic QWxhZGRpbjp4 host=example.invalid")
        assertFalse(clean.contains("QWxhZGRpbjp4"))
        assertFalse(clean.contains("example.invalid"))
        assertEquals(clean, SyncDiagnostics.redactSensitiveTokens(clean))
    }

    @Test fun restoredOAuthCannotCrossBindingChanges() {
        val first = PlayerIdentity()
        val other = PlayerIdentity()
        val players = listOf(first, other)
        val now = 10_000_000L
        fun saved(id: String?) = AccountCredentialStore.PersistedPKCESession(
            "test", "test", id, now, AccountCredentialStore.oauthRevision(players, id)
        )
        val original = saved(first.id)
        val restored = Json.decodeFromString<AccountCredentialStore.PersistedPKCESession>(Json.encodeToString(original))
        val changed = first.recordBindingChange(SyncChannelKind.LXNS, first)
        assertTrue(restored.matches(players.reversed(), now + 1))
        assertTrue(restored.matches(listOf(first), now + 1))
        assertFalse(restored.matches(listOf(changed), now + 1))
        assertFalse(restored.matches(listOf(other), now + 1))
        assertFalse(restored.matches(players, now + 900_001))
        assertFalse(restored.matches(players, now - 1))
        assertFalse(restored.copy(bindingRevision = null).matches(players, now))
        assertTrue(saved(null).matches(players.reversed(), now))
        assertFalse(saved(null).matches(listOf(changed, other), now))
    }

    @Test fun catalogGenerationRollback() {
        assertEquals(25500, CatalogPolicy.cnB15Minimum(25506))
        assertEquals(25500, CatalogPolicy.cnB15Minimum(26006))
        assertEquals(26000, CatalogPolicy.cnB15Minimum(26501))
        assertFalse(CatalogPolicy.acceptsVersion(25506, 26000))
        assertTrue(CatalogPolicy.acceptsVersion(26000, 26006))
        assertTrue(CatalogPolicy.acceptsVersion(26000, 25506))
    }
}
