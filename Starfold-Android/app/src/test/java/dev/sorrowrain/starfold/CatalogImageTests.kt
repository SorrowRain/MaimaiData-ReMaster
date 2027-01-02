package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Renderer
import dev.sorrowrain.starfold.services.CatalogAssetRetry
import dev.sorrowrain.starfold.services.CatalogImageBudget
import dev.sorrowrain.starfold.services.CatalogImageRequest
import dev.sorrowrain.starfold.services.CatalogImageSource
import dev.sorrowrain.starfold.services.CoverDisplayIdentity
import dev.sorrowrain.starfold.services.CoverDisplayState
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.LegacyImageLoaders
import dev.sorrowrain.starfold.services.LegacyImagePlan
import dev.sorrowrain.starfold.services.OriginalCoverRequest
import dev.sorrowrain.starfold.services.VerifiedCoverIndex
import dev.sorrowrain.starfold.services.VerifiedCoverKey
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
                sources, quality = CatalogImageSource.Quality.PREFER_ORIGINAL,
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
    fun revisionRefreshKeepsCurrentArtworkOnlyForTheSameCoverIdentity() {
        val track = song("10008")
        fun identity(
            song: SongData,
            region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
            original: Boolean = false
        ) = CoverDisplayIdentity(OriginalCoverRequest(song), region, original)
        val old = CatalogImageRequest(identity(track), 1)
        val refresh = CatalogImageRequest(identity(track), 2)
        assertFalse(old == refresh)
        assertEquals(old.identity, refresh.identity)
        assertFalse(old.identity == identity(song("8")))
        assertFalse(old.identity == identity(song("10008", remote = "other.webp")))
        assertFalse(old.identity == identity(song("10008", preferRemote = true)))
        assertFalse(old.identity == identity(track, region = MaimaiConstants.ServerRegion.JP))
        assertFalse(old.identity == identity(track, original = true))
    }

    @Test
    fun artworkSelectionForwardsTheRenderRetryOnlyWhenProvided() = runTest {
        val track = song("10008")
        val retry = CatalogAssetRetry()
        val selected = CatalogImageSource.artwork(track, preferOverseas = { file, id, received ->
            assertEquals("alt.v2.webp", file)
            assertEquals("8", id)
            assertSame(retry, received)
            true
        }, retry = retry)
        assertEquals(true, selected.preferRemoteCover)
        val automatic = CatalogImageSource.artwork(track, preferOverseas = { _, _, received ->
            assertNull(received)
            false
        })
        assertEquals(8, automatic.domesticJacketId)
    }

    @Test
    fun transportCancellationStopsArtworkSelection() = runTest {
        val result = runCatching {
            CatalogImageSource.artwork(song("10008"), preferOverseas = { _, _, _ -> throw CancellationException() })
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(currentCoroutineContext().isActive)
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
    fun legacyCancellationStopsBeforeTheSecondOriginButOfflineFailureCanAdvance() = runTest {
        val first = "https://one.example/8.png"
        val second = "https://two.example/8.png"
        val plan = LegacyImagePlan(jacket, listOf(first, second))
        val requests = mutableListOf<String>()
        suspend fun read(failure: IOException) = plan.resolve<String>(
            1, read = { _, _ -> null }, download = { url, _ ->
                requests += url
                if (url == first) CoverImageManager.imageFailure(failure) else "image"
            }
        )
        val result = runCatching { read(IOException("Canceled")) }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(listOf(first), requests)
        assertTrue(currentCoroutineContext().isActive)
        requests.clear()
        assertEquals("image", read(IOException("Offline")))
        assertEquals(listOf(first, second), requests)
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
            listOf(jacket, overseas), quality = CatalogImageSource.Quality.THUMBNAIL,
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
            listOf(jacket), quality = CatalogImageSource.Quality.PREFER_ORIGINAL, preview = { events += "show $it" },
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
    fun detailRefreshKeepsOriginalAndBackgroundUntilAReplacementIsReady() = runTest {
        val identity = CoverDisplayIdentity(OriginalCoverRequest(song("10008")), MaimaiConstants.ServerRegion.CN, true)
        val display = CoverDisplayState<String>()
        val backgrounds = mutableListOf<String?>()
        val update: (String) -> Unit = { backgrounds += it }
        val sources = listOf(jacket, overseas)
        assertEquals(CatalogImageSource.Quality.PREFER_ORIGINAL, display.select(identity, sources) { backgrounds += null })
        display.show("thumb", false, update)
        display.show("old", true, update)
        val requests = mutableListOf<CatalogImageSource>()
        for (response in listOf(null, "replacement")) {
            val quality = display.select(identity, sources) { backgrounds += null }
            assertEquals(CatalogImageSource.Quality.REFRESH_ORIGINAL, quality)
            val next = CatalogImageSource.resolve(
                sources, quality = quality,
                preview = { error("A preview would overwrite the visible original") },
                fetch = { source, full ->
                    assertTrue(full)
                    requests += source
                    response
                },
                legacy = { error("Keep the visible cover") }
            )
            display.show(next, true, update)
            display.show("late thumbnail", false, update)
            assertEquals(response ?: "old", display.image)
        }
        assertEquals(listOf(jacket, jacket), requests)
        assertEquals(listOf("thumb", "old", "replacement"), backgrounds)

        val remapped = display.select(identity, listOf(overseas)) { backgrounds += null }
        assertEquals(CatalogImageSource.Quality.PREFER_ORIGINAL, remapped)
        assertNull(display.image)
        assertEquals(listOf("thumb", "old", "replacement", null), backgrounds)
        display.show("new thumb", false, update)
        val retry = display.select(identity, listOf(overseas)) { error("Same artwork") }
        assertEquals(CatalogImageSource.Quality.PREFER_ORIGINAL, retry)
        assertEquals("new thumb", display.image)
    }

    @Test
    fun detailPreviewIsNotReportedAsAnOriginalWhenUpgradeFails() = runTest {
        val shown = mutableListOf<String>()
        val result = CatalogImageSource.resolve(
            listOf(jacket, overseas), quality = CatalogImageSource.Quality.PREFER_ORIGINAL, preview = { shown += it },
            fetch = { source, full ->
                assertEquals(jacket, source)
                if (full) null else "thumb"
            },
            legacy = { error("A matching preview is already visible") }
        )
        assertNull(result)
        assertEquals(listOf("thumb"), shown)
    }

    @Test
    fun zoomTracksOnlySongAndArtworkMapping() {
        val request = OriginalCoverRequest(song("10008"))
        assertEquals(request, OriginalCoverRequest(song("10008").copy(alias = listOf("New alias"))))
        assertFalse(request == OriginalCoverRequest(song("8")))
        assertFalse(request == OriginalCoverRequest(song("10008", remote = "other.webp")))
        assertFalse(request == OriginalCoverRequest(song("10008", preferRemote = true)))
    }

    @Test
    fun zoomAsksForOneOriginalAndForwardsOnlyTheRequestedRetryIntent() = runTest {
        val request = OriginalCoverRequest(song("10008"))
        val attempts = listOf(true to null, false to null, true to byteArrayOf(8))
        val intents = mutableListOf<Boolean>()
        for ((manual, expected) in attempts) {
            val result = request.read(manual) { id, filename, userInitiated ->
                assertEquals(jacket.id, id)
                assertEquals(overseas.id, filename)
                intents += userInitiated
                expected
            }
            assertArrayEquals(expected, result?.second)
        }
        assertEquals(listOf(true, false, true), intents)
    }

    @Test
    fun zoomPreservesDomesticAndOverseasOnlyArtwork() = runTest {
        val domestic = OriginalCoverRequest(song("10008", remote = ""))
        val remote = OriginalCoverRequest(song("12025", preferRemote = true))
        val unsafe = OriginalCoverRequest(song("jp-only", remote = "../other.png"))
        val cn = domestic.read(true) { id, filename, _ ->
            assertEquals(jacket.id, id)
            assertNull(filename)
            byteArrayOf(1)
        }
        val jp = remote.read(true) { id, filename, _ ->
            assertNull(id)
            assertEquals(overseas.id, filename)
            byteArrayOf(2)
        }
        val missing = unsafe.read(true) { _, _, _ -> error("An empty source list must not access the network") }
        assertEquals(jacket, cn?.first)
        assertEquals(overseas, jp?.first)
        assertNull(missing)
    }

    @Test
    fun zoomDiscardsOriginalAfterDismissal() = runTest {
        val job = launch {
            OriginalCoverRequest(song("jp-only")).read(true) { _, _, _ ->
                currentCoroutineContext().cancel()
                byteArrayOf(8)
            }
            error("Late original must be discarded")
        }
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test
    fun originalHitSkipsPreviewAndOtherSources() = runTest {
        val result = CatalogImageSource.resolve(
            listOf(jacket, overseas), quality = CatalogImageSource.Quality.PREFER_ORIGINAL,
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
            CatalogImageSource.covers(song("12025", preferRemote = true)), quality = CatalogImageSource.Quality.PREFER_ORIGINAL,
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
            listOf(jacket), quality = CatalogImageSource.Quality.PREFER_ORIGINAL, fetch = { _, _ -> null }, legacy = { "legacy" }
        )
        assertEquals("legacy", fallback)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sharedExportDeadlinePreservesLocalFallbacksAndSkipsQueuedCDNReads() = runTest {
        val budget = CatalogImageBudget(TimeUnit.MILLISECONDS.toNanos(50)) {
            TimeUnit.MILLISECONDS.toNanos(testScheduler.currentTime)
        }
        val image = budget.resolve(catalog = {
            delay(2_000)
            "late original"
        }, fallback = {
            CatalogImageSource.resolve(
                listOf(overseas), quality = CatalogImageSource.Quality.PREFER_ORIGINAL,
                fetch = { _, original -> if (original) null else "cached thumbnail" },
                legacy = { error("The local thumbnail should win") }
            )
        })
        assertEquals("cached thumbnail", image)
        val queued = budget.resolve(
            catalog = { error("A queued image must keep the same CDN deadline") },
            fallback = {
                CatalogImageSource.resolve(
                    listOf(overseas), quality = CatalogImageSource.Quality.THUMBNAIL,
                    fetch = { _, _ -> null }, legacy = { "cached legacy artwork" }
                )
            }
        )
        assertEquals("cached legacy artwork", queued)
    }

    @Test
    fun cancelledTransportStopsOnlyThatCoverAndSkipsTheOriginQueue() = runTest {
        val budget = CatalogImageBudget(TimeUnit.SECONDS.toNanos(30)) { 0L }
        for (quality in listOf(CatalogImageSource.Quality.THUMBNAIL, CatalogImageSource.Quality.PREFER_ORIGINAL)) {
            val cancelled = Best50Renderer.prefetchImage<String>(allowLegacyNetwork = false) {
                budget.resolve(catalog = {
                    CatalogImageSource.resolve<String>(listOf(jacket, overseas), quality, fetch = { source, full ->
                        assertEquals(jacket, source)
                        assertEquals(quality == CatalogImageSource.Quality.PREFER_ORIGINAL, full)
                        throw CancellationException()
                    }, legacy = { error("Unexpected origin request") })
                }, fallback = { error("Cancellation is not a deadline") })
            }
            assertNull(cancelled.image)
            assertFalse(cancelled.needsOrigin)
            assertTrue(currentCoroutineContext().isActive)
        }
        val missing = Best50Renderer.prefetchImage<String>(allowLegacyNetwork = false) { null }
        assertTrue(missing.needsOrigin)
        val sibling = Best50Renderer.prefetchImage(allowLegacyNetwork = false) {
            budget.resolve(catalog = { "another cover" }, fallback = { null })
        }
        assertEquals("another cover", sibling.image)
        assertFalse(sibling.needsOrigin)
    }

    @Test
    fun cancelledRenderStillStopsItsImageWorkers() = runTest {
        for (throws in listOf(false, true)) {
            val job = launch {
                Best50Renderer.prefetchImage {
                    currentCoroutineContext().cancel()
                    if (throws) throw CancellationException()
                    "late"
                }
                error("The cancelled render must stop")
            }
            job.join()
            assertTrue(job.isCancelled)
        }
    }

    @Test
    fun verifiedCoverIndexSeparatesRequestsAndDropsOlderRevisions() {
        fun key(revision: Long, region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
                original: Boolean = false, source: CatalogImageSource = jacket) =
            VerifiedCoverKey(revision, region, listOf(source), original)
        val index = VerifiedCoverIndex<String>()
        index.record(key(1), "thumb", listOf(jacket))
        assertEquals("thumb", index.find(key(1))?.image)
        assertEquals(listOf(jacket), index.find(key(1))?.sources)
        assertNull(index.find(key(1, region = MaimaiConstants.ServerRegion.JP)))
        assertNull(index.find(key(1, original = true)))
        assertNull(index.find(key(1, source = overseas)))
        assertNull(index.find(key(2)))

        index.record(key(2, source = overseas), "new", listOf(overseas))
        assertNull(index.find(key(1)))
        index.record(key(1), "late", listOf(jacket))
        assertNull(index.find(key(1)))
        assertEquals("new", index.find(key(2, source = overseas))?.image)
        index.clear()
        assertNull(index.find(key(2, source = overseas)))
    }

    @Test
    fun cancellationDiscardsLateImageAndStopsFallback() = runTest {
        val job = launch {
            CatalogImageSource.resolve(
                listOf(jacket), quality = CatalogImageSource.Quality.PREFER_ORIGINAL,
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
