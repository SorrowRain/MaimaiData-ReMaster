package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.views.CatalogResourceActions
import dev.sorrowrain.starfold.views.CatalogResourceActions.Action
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CatalogResourcesViewTests {
    @Test
    fun actionExcludesOtherWorkAndInvalidatesEarlierReads() = runTest {
        val actions = CatalogResourceActions()
        val initial = actions.revision
        actions.perform(Action.UPDATE, initial) {
            assertEquals(Action.UPDATE, actions.active)
            val inProgress = actions.revision
            assertNotEquals(inProgress, initial)
            actions.perform(Action.REPAIR, inProgress) { throw AssertionError("Concurrent repair") }
        }
        assertNull(actions.active)
        actions.perform(Action.UPDATE, initial) { throw AssertionError("Repeated tap") }
        assertEquals("曲绘缩略图更新完成" to false, actions.takeNotice(42L))
        assertNull(actions.takeNotice(42L))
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
