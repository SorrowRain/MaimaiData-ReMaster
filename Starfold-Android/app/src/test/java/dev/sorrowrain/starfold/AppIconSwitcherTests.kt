package dev.sorrowrain.starfold

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.appIconPickerColumns
import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.services.AppIconChoice.Levels
import dev.sorrowrain.starfold.services.AppIconChoice.Porcelain
import dev.sorrowrain.starfold.services.AppIconChoice.Sky
import dev.sorrowrain.starfold.services.AppIconState
import dev.sorrowrain.starfold.services.AppIconSwitcher
import dev.sorrowrain.starfold.services.CatalogSetup
import dev.sorrowrain.starfold.services.IconComponents
import dev.sorrowrain.starfold.services.MaimaiAPI
import dev.sorrowrain.starfold.services.launchDetail
import dev.sorrowrain.starfold.services.launchTitle
import dev.sorrowrain.starfold.theme.AppTheme
import java.io.DataInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        var reads = 0
        var failWrite: Int? = null
        var ignoreWrite: Int? = null

        override fun isEnabled(choice: AppIconChoice): Boolean {
            reads++
            return choice in enabled
        }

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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun firstFrameUsesTheLauncherAliasUntilTheSystemSelectionIsKnown() = runTest {
        for (choice in AppIconChoice.entries) {
            val components = Components(true, Sky)
            val state = AppIconState(AppIconSwitcher(components), backgroundScope, StandardTestDispatcher(testScheduler))
            state.seedFromLauncher("unknown")
            assertNull(state.selection)
            state.seedFromLauncher(choice.componentClassName)
            assertEquals(choice, state.selection)
            assertEquals(0, components.reads)
            state.refresh()
            runCurrent()
            state.seedFromLauncher(Porcelain.componentClassName)
            assertEquals(Sky, state.selection)
            assertTrue(components.writes.isEmpty())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun appIconStateLoadsTheRealSelectionAndPublishesOnlyCompletedSwitches() = runTest {
        val components = Components(true, Sky)
        val state = AppIconState(AppIconSwitcher(components), backgroundScope, StandardTestDispatcher(testScheduler))
        assertNull(state.selection)
        state.refresh()
        state.refresh()
        assertEquals(0, components.reads)
        assertNull(state.selection)
        runCurrent()
        assertEquals(AppIconChoice.entries.size, components.reads)
        assertEquals(Sky, state.selection)

        state.refresh()
        state.select(Porcelain)
        state.select(Levels)
        assertTrue(state.changing)
        assertEquals(Sky, state.selection)
        runCurrent()
        assertEquals(Porcelain, state.selection)
        assertEquals(setOf(Porcelain), components.enabled)
        assertEquals(1, components.writes.size)
        assertFalse(state.changing)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun appIconStateResolvesThePreviousIconOnFailureAndAllowsRetry() = runTest {
        val components = Components(false, Sky).apply { failWrite = 2 }
        val state = AppIconState(AppIconSwitcher(components), backgroundScope, StandardTestDispatcher(testScheduler))
        state.refresh()
        runCurrent()
        state.select(Porcelain)
        runCurrent()
        assertEquals(Sky, state.selection)
        assertEquals(setOf(Sky), components.enabled)
        assertTrue(state.changeFailed)
        assertFalse(state.changing)

        state.clearError()
        assertFalse(state.changeFailed)
        state.select(Porcelain)
        runCurrent()
        assertEquals(Porcelain, state.selection)
        assertFalse(state.changeFailed)
    }

    @Test
    fun pickerUsesThreeColumnsOnlyAtRegularWidthAndFontScale() {
        assertEquals(3, appIconPickerColumns(288.dp, 1f))
        assertEquals(2, appIconPickerColumns(287.dp, 1f))
        assertEquals(2, appIconPickerColumns(400.dp, 1.3f))
    }

    @Test
    fun launcherComponentsKeepTheirInstalledNamesAcrossUpgrades() {
        assertEquals("Starfold-Android/${BuildConfig.VERSION_NAME}", MaimaiAPI.APP_USER_AGENT)
        assertEquals("dev.sorrowrain.maimaidata", BuildConfig.APPLICATION_ID)
        assertEquals(
            listOf(
                "dev.sorrowrain.maimaidata.MainActivity",
                "dev.sorrowrain.maimaidata.Kaleido",
                "dev.sorrowrain.maimaidata.Porcelain",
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
        val manifest = parseMainXml("AndroidManifest.xml")
        fun elements(tag: String) = manifest.getElementsByTagName(tag).let { nodes ->
            List(nodes.length) { nodes.item(it) as Element }
        }
        fun Element.android(name: String) = getAttribute("android:$name")
        fun Element.filterName(tag: String) = (getElementsByTagName(tag).item(0) as Element).android("name")
        val aliases = elements("activity-alias").associateBy { it.android("name") }
        assertEquals(
            listOf("Levels", "Kaleido", "Porcelain", "PinkNote", "Sky", "Double", "Gold", "Blueprint", "Rainbow"),
            AppIconChoice.entries.map { it.key }
        )
        assertEquals(
            listOf("默认", "万花筒", "白瓷", "粉星", "晴空", "双押", "绝赞", "TestFlight", "相信彩虹"),
            AppIconChoice.entries.map { it.title }
        )
        assertEquals(AppIconChoice.entries.size, aliases.size)
        assertEquals(aliases.size, aliases.values.map { it.android("icon") }.distinct().size)
        assertEquals("@mipmap/ic_launcher", aliases.getValue(Levels.componentClassName).android("icon"))
        assertEquals("@mipmap/ic_launcher_porcelain", aliases.getValue(Porcelain.componentClassName).android("icon"))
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

    @Test
    fun everyLauncherAndPreviewUsesTheSameAdaptiveArtworkInBothAppearances() {
        val aliases = parseMainXml("AndroidManifest.xml").getElementsByTagName("activity-alias")
        val icons = List(aliases.length) { aliases.item(it) as Element }.associate {
            it.getAttribute("android:name") to it.getAttribute("android:icon").removePrefix("@mipmap/")
        }
        for (choice in AppIconChoice.entries) {
            val name = icons.getValue(choice.componentClassName)
            assertEquals(choice.iconRes, R.mipmap::class.java.getField(name).getInt(null))
            val icon = parseMainXml("res/mipmap-anydpi/$name.xml").documentElement
            assertEquals("adaptive-icon", icon.tagName)
            fun layer(tag: String) = (icon.getElementsByTagName(tag).item(0) as Element).getAttribute("android:drawable")
            assertEquals(layer("foreground"), layer("monochrome"))
            for (tag in listOf("background", "foreground")) {
                val resource = "${name}_$tag"
                assertEquals("@drawable/$resource", layer(tag))
                val light = layerPng("drawable-nodpi", resource)
                // These two designs use the same foreground artwork on both backgrounds.
                if (tag == "foreground" && (choice == AppIconChoice.Gold || choice == AppIconChoice.Blueprint)) continue
                val dark = layerPng("drawable-night-nodpi", resource)
                assertFalse(resource, light.contentEquals(dark))
            }
        }
    }

    private fun layerPng(directory: String, name: String): ByteArray {
        val data = mainFile("res/$directory/$name.png").readBytes()
        DataInputStream(data.inputStream()).use { png ->
            assertEquals(name, 0x89504e470d0a1a0aUL.toLong(), png.readLong())
            assertEquals(name, 13, png.readInt())
            assertEquals(name, 0x49484452, png.readInt()) // IHDR
            assertEquals(name, 432, png.readInt())
            assertEquals(name, 432, png.readInt())
            assertEquals(name, 8, png.readUnsignedByte())
            // The foreground needs RGBA for the adaptive mask. Backgrounds are opaque RGB.
            assertEquals(name, if (name.endsWith("_foreground")) 6 else 2, png.readUnsignedByte())
        }
        return data
    }

    @Test
    fun launchStatusFollowsTheDownloadDecisionAndBackgroundAction() = runTest {
        val setup = CatalogSetup(this) { }
        assertEquals("正在读取本地曲库", setup.phase.launchTitle)
        assertNull(setup.phase.launchDetail)
        setup.restore(saved = null, hasCoverPacks = false)
        assertEquals("下载曲库和曲绘？", setup.phase.launchTitle)
        assertTrue(setup.phase.launchDetail.orEmpty().contains("约 35 MB"))
        assertTrue(setup.choose(true))
        assertEquals("正在下载曲库和曲绘", setup.phase.launchTitle)
        assertTrue(setup.phase.launchDetail.orEmpty().contains("曲库页重试"))
        setup.continueInBackground()
        assertNull(setup.phase.launchTitle)
        assertNull(setup.phase.launchDetail)
        assertTrue(setup.enabled)
    }

    @Test
    fun systemSplashUsesATransparentIconInBothAppearances() {
        for (directory in listOf("values", "values-night")) {
            val xml = parseMainXml("res/$directory/themes.xml")
            val background = if (directory == "values") AppTheme.Palette.pageLight else AppTheme.Palette.pageDark
            val colors = xml.getElementsByTagName("color")
            val named = (0 until colors.length).map { colors.item(it) as Element }
                .single { it.getAttribute("name") == "launch_window_background" }
            assertEquals(background.toArgb(), (0xff000000L or named.textContent.removePrefix("#").toLong(16)).toInt())
            val styles = xml.getElementsByTagName("style")
            val theme = (0 until styles.length).map { styles.item(it) as Element }
                .single { it.getAttribute("name") == "Theme.Starfold" }
            val items = theme.getElementsByTagName("item")
            val attributes = (0 until items.length).map { items.item(it) as Element }
                .associate { it.getAttribute("name") to it.textContent }
            assertEquals("@color/launch_window_background", attributes["android:windowBackground"])
            assertEquals("@color/launch_window_background", attributes["android:windowSplashScreenBackground"])
            assertEquals("@android:color/transparent", attributes["android:windowSplashScreenAnimatedIcon"])
        }
    }

    private fun parseMainXml(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(mainFile(path))

    private fun mainFile(path: String) =
        listOf("src/main", "app/src/main", "Starfold-Android/app/src/main").map { File(it, path) }.first(File::exists)
}
