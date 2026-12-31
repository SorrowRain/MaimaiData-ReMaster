package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.services.AppIconChoice.Levels
import dev.sorrowrain.starfold.services.AppIconChoice.Sky
import dev.sorrowrain.starfold.services.AppIconSwitcher
import dev.sorrowrain.starfold.services.IconComponents
import dev.sorrowrain.starfold.services.MaimaiAPI
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class AppIconSwitcherTests {
    private class Components(
        override val supportsBatch: Boolean,
        vararg initial: AppIconChoice
    ) : IconComponents {
        val enabled = initial.toMutableSet()
        val writes = mutableListOf<Map<AppIconChoice, Boolean>>()
        var failWrite: Int? = null
        var ignoreWrite: Int? = null

        override fun isEnabled(choice: AppIconChoice) = choice in enabled

        override fun setEnabled(changes: Map<AppIconChoice, Boolean>) {
            writes.add(changes)
            if (writes.size == failWrite) throw SecurityException("Rejected")
            if (writes.size == ignoreWrite) return
            for ((choice, value) in changes) {
                if (value) enabled.add(choice) else enabled.remove(choice)
            }
            assertTrue("Lost all launcher entries", enabled.isNotEmpty())
        }
    }

    @Test
    fun allIconTransitionsKeepOneEntryAndSurviveReopening() {
        for (batch in listOf(false, true)) {
            for (old in AppIconChoice.entries) {
                for (next in AppIconChoice.entries) {
                    val components = Components(batch, old)
                    val switcher = AppIconSwitcher(components)
                    assertEquals(old, switcher.current())
                    assertEquals(next, switcher.select(next))
                    assertEquals(setOf(next), components.enabled)
                    assertEquals(next, AppIconSwitcher(components).current())
                    when {
                        old == next -> assertTrue(components.writes.isEmpty())
                        batch -> assertEquals(
                            listOf(AppIconChoice.entries.associateWith { it == next }),
                            components.writes
                        )
                        else -> assertEquals(
                            listOf(mapOf(next to true), mapOf(old to false)),
                            components.writes
                        )
                    }
                }
            }
        }
    }

    @Test
    fun interruptedChangesAreRepairedFromTheEnabledComponents() {
        for (batch in listOf(false, true)) {
            val missing = Components(batch)
            assertEquals(Levels, AppIconSwitcher(missing).current())
            assertEquals(setOf(Levels), missing.enabled)
            val duplicate = Components(batch, Levels, Sky)
            assertEquals(Sky, AppIconSwitcher(duplicate).current())
            assertEquals(setOf(Sky), duplicate.enabled)
        }
    }

    @Test
    fun rejectionOrSilentFailureLeavesThePreviousLauncherSelected() {
        for (batch in listOf(false, true)) {
            for (step in 1..(if (batch) 1 else 2)) {
                for (silent in listOf(false, true)) {
                    val components = Components(batch, Sky)
                    if (silent) components.ignoreWrite = step else components.failWrite = step
                    assertThrows(RuntimeException::class.java) { AppIconSwitcher(components).select(Levels) }
                    assertEquals(setOf(Sky), components.enabled)
                    if (step == 1) assertEquals(1, components.writes.size)
                }
            }
        }
    }

    @Test
    fun launcherComponentsKeepTheirInstalledNamesAcrossUpgrades() {
        assertEquals("Starfold-Android/${BuildConfig.VERSION_NAME}", MaimaiAPI.APP_USER_AGENT)
        assertEquals("dev.sorrowrain.maimaidata", BuildConfig.APPLICATION_ID)
        assertEquals(
            listOf(
                "dev.sorrowrain.maimaidata.MainActivity",
                "dev.sorrowrain.maimaidata.Kaleido",
                "dev.sorrowrain.maimaidata.PinkNote",
                "dev.sorrowrain.maimaidata.Sky",
                "dev.sorrowrain.maimaidata.Double",
                "dev.sorrowrain.maimaidata.Gold",
                "dev.sorrowrain.maimaidata.Blueprint",
                "dev.sorrowrain.maimaidata.Rainbow"
            ),
            AppIconChoice.entries.map { it.componentClassName }
        )
    }

    @Test
    fun manifestKeepsLegacyLauncherAndOAuthOnAnIndependentTask() {
        val source = listOf("src/main", "app/src/main", "Starfold-Android/app/src/main")
            .map { File(it, "AndroidManifest.xml") }.first(File::exists)
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source)
        fun elements(tag: String) = manifest.getElementsByTagName(tag).let { nodes ->
            List(nodes.length) { nodes.item(it) as Element }
        }
        fun Element.android(name: String) = getAttribute("android:$name")
        fun Element.filterName(tag: String) = (getElementsByTagName(tag).item(0) as Element).android("name")
        val aliases = elements("activity-alias").associateBy { it.android("name") }
        assertEquals(
            listOf("Levels", "Kaleido", "PinkNote", "Sky", "Double", "Gold", "Blueprint", "Rainbow"),
            AppIconChoice.entries.map { it.key }
        )
        assertEquals(
            listOf("默认", "万花筒", "粉星", "晴空", "双押", "绝赞", "TestFlight", "相信彩虹"),
            AppIconChoice.entries.map { it.title }
        )
        assertEquals(AppIconChoice.entries.size, aliases.size)
        assertEquals(aliases.size, aliases.values.map { it.android("icon") }.distinct().size)
        val launcherActivity = "dev.sorrowrain.starfold.LauncherActivity"
        for (choice in AppIconChoice.entries) {
            val alias = aliases.getValue(choice.componentClassName)
            assertEquals("@string/app_name", alias.android("label"))
            assertEquals((choice == Levels).toString(), alias.android("enabled"))
            assertEquals("true", alias.android("exported"))
            assertEquals(launcherActivity, alias.android("targetActivity"))
            assertEquals(alias.android("icon"), alias.android("roundIcon"))
            assertEquals("android.intent.action.MAIN", alias.filterName("action"))
            assertEquals("android.intent.category.LAUNCHER", alias.filterName("category"))
        }
        val activities = elements("activity").associateBy { it.android("name") }
        assertEquals("false", activities.getValue(launcherActivity).android("exported"))
        val app = activities.getValue("dev.sorrowrain.starfold.AppActivity")
        assertEquals("singleTask", app.android("launchMode"))
        assertEquals("true", app.android("exported"))
        assertEquals("android.intent.action.VIEW", app.filterName("action"))
        val callback = elements("data").single { it.android("scheme") == "maimaidata" }
        assertEquals(app, callback.parentNode.parentNode)
        assertEquals("oauth", callback.android("host"))
        assertEquals("/lxns", callback.android("pathPrefix"))
    }
}
