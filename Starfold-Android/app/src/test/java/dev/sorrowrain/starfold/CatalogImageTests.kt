package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.CatalogImageRequest
import dev.sorrowrain.starfold.services.CatalogImageSource
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.LegacyImageLoaders
import dev.sorrowrain.starfold.services.LegacyImagePlan
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogImageTests {
    private val jacket = CatalogImageSource("jacket", "8")
    private val overseas = CatalogImageSource("overseas", "alt.v2.webp")

    private fun song(id: String, remote: String = "alt.v2.webp", preferRemote: Boolean = false) = SongData(
        basicInfo = SongData.BasicInfo("", 100, "", "", false, "", ""),
        charts = emptyList(), ds = emptyList(), id = id, level = emptyList(), title = "Test", type = "DX",
        remoteCoverName = remote, preferRemoteCover = preferRemote
    )

    @Test
    fun sourceOrderAndFullFileName() {
        assertEquals(listOf(jacket, overseas), CatalogImageSource.covers(song("10008")))
        assertEquals(listOf(overseas), CatalogImageSource.covers(song("10008", preferRemote = true)))
        assertEquals(listOf(overseas), CatalogImageSource.covers(song("jp-only")))
        val literal = song("jp-only", remote = "100% art.png")
        assertEquals("100% art.png", CatalogImageSource.covers(literal).single().id)
        assertTrue(literal.coverCandidateUrls.single().endsWith("/100%25%20art.png"))
        val unsafe = song("jp-only", remote = "../other.png")
        assertTrue(CatalogImageSource.covers(unsafe).isEmpty())
        assertTrue(unsafe.coverCandidateUrls.isEmpty())
    }

    @Test
    fun overseasOnlySongsNeverBorrowSameNumberedDomesticArtwork() = runTest {
        val files = listOf("12025" to "fantasia.png", "112025" to "utage_fantasia.png")
        for ((id, name) in files) {
            val track = song(id, remote = name, preferRemote = true)
            assertEquals(2025, track.baseJacketId)
            val sources = CatalogImageSource.covers(track)
            assertEquals(listOf(CatalogImageSource("overseas", name)), sources)
            assertTrue(track.coverCandidateUrls.single().endsWith("/$name"))
            val image = CatalogImageSource.resolve(
                sources, original = true,
                fetch = { source, _ -> if (source.kind == "jacket") "unrelated local cover" else null },
                legacy = { null }
            )
            assertNull(image)
        }
        val missing = song("12025", remote = "", preferRemote = true)
        assertTrue(CatalogImageSource.covers(missing).isEmpty())
        assertTrue(missing.coverCandidateUrls.isEmpty())
    }

    @Test
    fun sameManifestRepairInvalidatesVisibleRequest() {
        assertFalse(CatalogImageRequest(listOf(jacket), 1) == CatalogImageRequest(listOf(jacket), 2))
    }

    @Test
    fun clearDiscardsLateLegacyResponseAndAllowsFreshRequests() {
        assertEquals(64L * 1_048_576, CoverImageManager.MAX_DISK_CACHE_BYTES)
        val loaders = LegacyImageLoaders<Long>()
        val old = loaders.acquire { it }
        var closed = false
        val late = runCatching {
            loaders.request(old) {
                loaders.clear { assertEquals(old, it) }
                loaders.acquire { it }
                Closeable { closed = true }
            }
        }
        assertTrue(late.exceptionOrNull() is IOException)
        assertTrue(closed)
        val fresh = loaders.acquire { it }
        assertFalse(old == fresh)
        loaders.request(fresh) { Closeable { } }.close()
        val stale = runCatching { loaders.request<Closeable>(old) { error("Unexpected request") } }
        assertTrue(stale.exceptionOrNull() is IOException)
    }

    @Test
    fun legacyArtworkSurvivesUnrelatedRevisionAndTriesLocalAlternativesFirst() = runTest {
        val first = "https://one.example/8.png"
        val second = "https://two.example/8.png"
        val plan = LegacyImagePlan(jacket, listOf(first, second))
        val disk = mutableMapOf<String, String>()
        val fetched = plan.resolve(
            10,
            read = { key, _ -> disk[key] },
            download = { url, key -> if (url == second) "image".also { disk[key] = it } else null }
        )
        assertEquals("image", fetched)
        assertFalse(plan.diskKey(first) == plan.diskKey(second))
        disk[plan.diskKey(first)] = "corrupt"
        val offline = plan.resolve(
            11,
            read = { key, _ -> disk[key]?.takeUnless { it == "corrupt" } },
            download = { _, _ -> error("Unexpected origin request") }
        )
        assertEquals("image", offline)
        disk.clear()
        assertNull(plan.resolve<String>(11, read = { key, _ -> disk[key] }, download = { _, _ -> null }))
    }

    @Test
    fun legacyCompatibilityRequiresExactOverseasIdentity() = runTest {
        val remote = LegacyImagePlan(overseas, song("jp-only").coverCandidateUrls)
        val other = LegacyImagePlan(CatalogImageSource("overseas", "alt.v2.png"),
            song("jp-only", remote = "alt.v2.png").coverCandidateUrls)
        val domestic = LegacyImagePlan(jacket, song("8").coverCandidateUrls)
        val url = song("jp-only").coverCandidateUrls.single()
        assertFalse(remote.diskKey(url) == other.diskKey(url))
        val disk = mutableMapOf(
            "jacket_8|https://assets2.lxns.net/maimai/jacket/8.png" to "domestic",
            "jacket_remote_alt.v2|$url" to "overseas"
        )
        suspend fun local(plan: LegacyImagePlan, version: Long) = plan.resolve(
            version,
            read = { key, stable -> disk[key]?.also { disk[stable] = it } },
            download = { _, _ -> null }
        )
        assertEquals("domestic", local(domestic, 45))
        assertEquals("overseas", local(remote, 45))
        assertNull(local(other, 45))
        disk.clear()
        disk["legacy:45|$url"] = "interim"
        assertEquals("interim", local(remote, 45))
        assertEquals("interim", local(remote, 46))
        assertNull(local(other, 46))
    }

    @Test
    fun artworkKeysSeparateRevisionVariantKindAndExtension() {
        val keys = listOf(
            jacket.memoryKey(1, false, byteArrayOf(1)),
            jacket.memoryKey(2, false, byteArrayOf(1)),
            jacket.memoryKey(1, true, byteArrayOf(1)),
            CatalogImageSource("icon", "8").memoryKey(1, false, byteArrayOf(1)),
            CatalogImageSource("plate", "8").memoryKey(1, false, byteArrayOf(1)),
            overseas.memoryKey(1, false, byteArrayOf(1)),
            CatalogImageSource("overseas", "alt.v2.png").memoryKey(1, false, byteArrayOf(1)),
            jacket.memoryKey(1, false, byteArrayOf(2))
        )
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun thumbnailMissTriesNextCatalogSourceBeforeLegacy() = runTest {
        val requests = mutableListOf<String>()
        val result = CatalogImageSource.resolve(
            listOf(jacket, overseas), original = false,
            fetch = { source, full ->
                assertFalse(full)
                requests += source.kind
                if (source.kind == "overseas") "thumb" else null
            },
            legacy = { error("Unexpected legacy access") }
        )
        assertEquals(listOf("jacket", "overseas"), requests)
        assertEquals("thumb", result)
    }

    @Test
    fun detailPublishesPreviewBeforeUpgrade() = runTest {
        val events = mutableListOf<String>()
        val result = CatalogImageSource.resolve(
            listOf(jacket), original = true, preview = { events += "show $it" },
            fetch = { _, full ->
                val image = if (full) "original" else "thumb"
                events += image
                image
            },
            legacy = { error("Unexpected legacy access") }
        )
        assertEquals(listOf("thumb", "show thumb", "original"), events)
        assertEquals("original", result)
    }

    @Test
    fun originalHitSkipsPreviewAndOtherSources() = runTest {
        val result = CatalogImageSource.resolve(
            listOf(jacket, overseas), original = true,
            fetch = { source, full ->
                assertEquals(jacket, source)
                assertTrue(full)
                "original"
            },
            legacy = { error("Unexpected legacy access") }
        )
        assertEquals("original", result)
    }

    @Test
    fun exportPrefersSameArtworkOfflineAndOnlyThenUsesLegacy() = runTest {
        val variants = mutableListOf<Boolean>()
        val result = CatalogImageSource.resolve(
            CatalogImageSource.covers(song("12025", preferRemote = true)), original = true,
            fetch = { source, full ->
                assertEquals(overseas, source)
                variants += full
                if (full) null else "thumb"
            },
            legacy = { error("Unexpected legacy access") }
        )
        assertEquals(listOf(true, false), variants)
        assertEquals("thumb", result)
        val fallback = CatalogImageSource.resolve(
            listOf(jacket), original = true, fetch = { _, _ -> null }, legacy = { "legacy" }
        )
        assertEquals("legacy", fallback)
    }

    @Test
    fun cancellationDiscardsLateImageAndStopsFallback() = runTest {
        val job = launch {
            CatalogImageSource.resolve(
                listOf(jacket), original = true,
                preview = { error("Unexpected preview") },
                fetch = { _, full ->
                    assertFalse(full)
                    currentCoroutineContext().cancel()
                    "late"
                },
                legacy = { error("Unexpected legacy access") }
            )
            error("Cancelled image returned to the caller")
        }
        job.join()
        assertTrue(job.isCancelled)
    }
}
