package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.CatalogSetup
import dev.sorrowrain.starfold.services.DataSyncNotice
import dev.sorrowrain.starfold.views.CatalogResourceActions
import dev.sorrowrain.starfold.views.CatalogResourceActions.Action
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogResourcesViewTests {
    @Test
    fun settingsAfterLaterImmediatelyRetriesOnlyMissingMetadata() = runTest {
        supervisorScope {
            var saved: Boolean? = null
            val setup = CatalogSetup(this) { saved = it }
            setup.restore(saved = null, hasCoverPacks = false)
            assertTrue(setup.choose(false))
            assertFalse(setup.allowsRefresh(manual = false))
            val actions = CatalogResourceActions()
            var banner: DataSyncNotice? = null
            var covers = 0
            var metadata = 0
            suspend fun tap(): Pair<String, Boolean>? {
                actions.perform(Action.UPDATE, actions.revision) {
                    requireNotNull(setup.download(manual = true, covers = { covers++ }, metadata = {
                        assertTrue(setup.retrying)
                        metadata++
                    }, missingMetadata = { metadata < 2 }, notice = { banner = it })).await()
                }
                return actions.takeNotice(0L)
            }

            assertEquals("曲库数据未全部下载，请重试。" to true, tap())
            assertEquals(true, saved)
            assertEquals(DataSyncNotice.Kind.RESOURCES, banner?.kind)
            assertEquals(1, covers)
            assertEquals(1, metadata)
            assertEquals(false, tap()?.second)
            assertNull(banner)
            assertEquals(1, covers)
            assertEquals(2, metadata)
            assertEquals(false, tap()?.second)
            assertEquals(2, covers)
            assertEquals(2, metadata)
        }
    }

    @Test
    fun actionExcludesOtherWorkAndInvalidatesEarlierReads() = runTest {
        val actions = CatalogResourceActions()
        val initial = actions.revision
        actions.perform(Action.UPDATE, initial) {
            assertEquals(Action.UPDATE, actions.active)
            val inProgress = actions.revision
            assertNotEquals(inProgress, initial)
            actions.perform(Action.UPDATE, inProgress) { throw AssertionError("Duplicate download") }
            actions.perform(Action.REPAIR, inProgress) { throw AssertionError("Concurrent repair") }
        }
        assertNull(actions.active)
        actions.perform(Action.UPDATE, initial) { throw AssertionError("Repeated tap") }
        assertEquals("曲绘缩略图更新完成" to false, actions.takeNotice(42L))
        assertNull(actions.takeNotice(42L))
    }

    @Test
    fun cancellationIsSilentAndDoesNotPreventNextResourceAction() = runTest {
        val actions = CatalogResourceActions()
        for (action in listOf(Action.UPDATE, Action.REPAIR)) {
            for (cause in listOf(CancellationException(), IOException("Canceled"))) {
                val cancelled = runCatching { actions.perform(action, actions.revision) { throw cause } }
                assertTrue(cancelled.exceptionOrNull() is CancellationException)
                assertNull(actions.active)
                assertNull(actions.takeNotice(0L))
                actions.perform(action, actions.revision) {}
                assertEquals(false, actions.takeNotice(0L)?.second)
            }
        }
    }

    @Test
    fun failureReleasesControlsAndClearUsesFreshDiskSize() = runTest {
        val actions = CatalogResourceActions()
        actions.perform(Action.UPDATE, actions.revision) { throw IOException() }
        assertEquals("曲绘缩略图更新未完成，请重试" to true, actions.takeNotice(0L))
        assertNull(actions.active)

        actions.perform(Action.REPAIR, actions.revision) { throw IOException() }
        assertNull(actions.active)
        assertEquals(true, actions.takeNotice(0L)?.second)

        actions.perform(Action.CLEAR, actions.revision) {}
        assertEquals(true, actions.takeNotice(42L)?.second)
        actions.perform(Action.CLEAR, actions.revision) {}
        assertEquals(false, actions.takeNotice(0L)?.second)
    }
}
