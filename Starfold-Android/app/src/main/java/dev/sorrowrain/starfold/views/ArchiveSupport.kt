package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ArchiveChartRow
import dev.sorrowrain.starfold.components.ArchiveChartValue
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.theme.AppPageBackground
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
internal fun ArchivePage(
    identityId: String, title: String, onBack: () -> Unit,
    content: @Composable (PlayerIdentity) -> Unit
) {
    val store = LocalDataStore.current
    val player = store.identities.firstOrNull { it.id == identityId }
    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = title, onBack = onBack) },
            containerColor = Color.Transparent
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) {
                if (player == null) {
                    LaunchedEffect(Unit) { onBack() }
                } else {
                    CompositionLocalProvider(LocalCatalogRegion provides MaimaiConstants.ServerRegion.CN) {
                        key(player, store.credentialStoreLoadFailed, store.archiveRevisions[identityId]) {
                            content(player)
                        }
                    }
                }
            }
        }
    }
}

private class ArchiveLoad<T>(val result: Result<T>?, val retry: () -> Unit)

@Composable
private fun <T> rememberArchiveLoad(load: suspend () -> T): ArchiveLoad<T> {
    var result by remember { mutableStateOf<Result<T>?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        result = null
        result = try {
            Result.success(load())
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(error)
        }
    }
    return ArchiveLoad(result) { retry++ }
}

@Composable
private fun ArchiveReadPlaceholder(read: ArchiveLoad<*>) {
    if (read.result == null) AppLoadingState(message = "正在读取档案")
    else AppEmptyState(Icons.Rounded.ErrorOutline, "暂时无法读取档案", "本地成绩已保留") {
        AppInlineButton(title = "重试", onClick = read.retry)
    }
}

/** Only invalidate the loader. The pager and account actions remain available during reads and failures. */
@Composable
internal fun PlayerArchiveSource(
    player: PlayerIdentity,
    content: @Composable (PlayerArchiveSnapshot?, @Composable () -> Unit) -> Unit
) {
    val store = LocalDataStore.current
    val read = key(player, store.credentialStoreLoadFailed, store.archiveRevisions[player.id]) {
        rememberArchiveLoad { store.playerArchive(player.id) }
    }
    content(read.result?.getOrNull()) { ArchiveReadPlaceholder(read) }
}

@Composable
internal fun <T> ArchiveRead(
    load: suspend () -> T,
    placeholder: @Composable (@Composable () -> Unit) -> Unit = { it() },
    content: @Composable (T) -> Unit
) {
    val read = rememberArchiveLoad(load)
    val loaded = read.result
    if (loaded != null && loaded.isSuccess) {
        content(loaded.getOrThrow())
    } else placeholder {
        ArchiveReadPlaceholder(read)
    }
}

internal typealias OpenArchiveChart = (songId: Int, levelIndex: Int, seq: Long, type: String?) -> Unit

@Composable
internal fun ArchiveRowLink(value: ArchiveChartValue, seq: Long, onChart: OpenArchiveChart) {
    val songs = LocalDataStore.current.archiveSongs
    when (value) {
        is ArchiveChartValue.Change -> with(value.score) {
            ArchiveChartRow(songs[songId], title, levelIndex, value) { onChart(songId, levelIndex, seq, type) }
        }
        is ArchiveChartValue.Plays -> with(value.entry) {
            ArchiveChartRow(songs[songId], title, levelIndex, value) { onChart(songId, levelIndex, seq, null) }
        }
    }
}
