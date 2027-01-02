package dev.sorrowrain.starfold.services

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalAppIconState = staticCompositionLocalOf<AppIconState> { error("App icon state is unavailable") }

/** Application-owned view state for the enabled launcher alias. Called from the main thread. */
internal class AppIconState(
    private val switcher: AppIconSwitcher,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    var selection by mutableStateOf<AppIconChoice?>(null)
        private set
    var changing by mutableStateOf(false)
        private set
    var changeFailed by mutableStateOf(false)
        private set

    private var refreshJob: Job? = null

    // The launcher knows the tapped alias before onResume can finish its package-manager read.
    fun seedFromLauncher(componentClassName: String?) {
        if (selection != null || changing) return
        selection = AppIconChoice.fromLauncher(componentClassName)
    }

    fun refresh() {
        if (changing || refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            readSelection()?.let { selection = it }
        }
    }

    fun select(choice: AppIconChoice) {
        if (changing || selection == choice) return
        refreshJob?.cancel() // An earlier foreground read must not overwrite this switch.
        changing = true
        changeFailed = false
        scope.launch {
            try {
                selection = withContext(ioDispatcher) { switcher.select(choice) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: RuntimeException) {
                readSelection()?.let { selection = it }
                changeFailed = true
            } finally {
                changing = false
            }
        }
    }

    fun clearError() {
        changeFailed = false
    }

    private suspend fun readSelection(): AppIconChoice? = try {
        withContext(ioDispatcher) { switcher.current() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        null
    }
}
