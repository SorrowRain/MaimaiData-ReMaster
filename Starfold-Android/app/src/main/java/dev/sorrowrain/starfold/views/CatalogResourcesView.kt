package dev.sorrowrain.starfold.views

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.services.CatalogAssetStatus
import dev.sorrowrain.starfold.services.CatalogAssets
import dev.sorrowrain.starfold.services.CatalogDownloadException
import dev.sorrowrain.starfold.services.CatalogPolicy
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.SyncDiagnostics
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.views.CatalogResourceActions.Action
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Only the inventory reader belongs to the page. A download can outlive several visits.
internal class CatalogResourceActions {
    enum class Action(val label: String) {
        UPDATE("曲绘缩略图更新"), REPAIR("校验修复"), CLEAR("高清缓存清除")
    }

    var active by mutableStateOf<Action?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var notice: Pair<Action, String?>? = null

    suspend fun perform(action: Action, expected: Int, operation: suspend () -> Unit) {
        if (active != null || revision != expected) return
        active = action
        notice = null
        revision++
        try {
            operation()
            currentCoroutineContext().ensureActive()
            notice = action to null
        } catch (error: Exception) {
            CatalogPolicy.rethrowIfCancelled(error)
            currentCoroutineContext().ensureActive()
            notice = action to ((error as? CatalogDownloadException)?.feedback ?: action.label + "未完成，请重试")
        } finally {
            active = null
            revision++
        }
    }

    fun takeNotice(originalBytes: Long): Pair<String, Boolean>? {
        val (action, failure) = notice ?: return null
        notice = null
        if (failure != null) return failure to true
        val failed = action == Action.CLEAR && originalBytes > 0
        return (action.label + if (failed) "未完成，请重试" else "完成") to failed
    }
}

private val resourceActions = CatalogResourceActions()

@Composable
internal fun CatalogResourcesView(actionScope: CoroutineScope, toast: ToastState) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val store = LocalDataStore.current
    val region = store.serverRegion
    var status by remember { mutableStateOf<CatalogAssetStatus?>(null) }
    var originalBytes by remember { mutableLongStateOf(0L) }
    var loadedRevision by remember { mutableStateOf<Int?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val revision = resourceActions.revision
    val active = resourceActions.active
    val available = loadedRevision == revision && status?.busy == false && active == null
    val updating = active == Action.UPDATE || (active == null && status?.busy == true)
    val repairing = active == Action.REPAIR
    val clearing = active == Action.CLEAR

    LaunchedEffect(lifecycle, region, revision) {
        if (clearing) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var wasIdle = false
            while (isActive) {
                val (current, fallback) = withContext(Dispatchers.IO) {
                    // The fallback loader also stores full-resolution downloads on disk.
                    CatalogAssets.status() to CoverImageManager.cacheSizeBytes(app)
                }
                if (!isActive || resourceActions.revision != revision) break
                status = current
                originalBytes = current.originalBytes + fallback
                loadedRevision = revision
                resourceActions.takeNotice(originalBytes)?.let { (text, failed) -> toast.show(text, isError = failed) }
                // A background cover download can start just after the first inventory.
                val idle = !current.busy && active == null
                if (idle && wasIdle) break
                wasIdle = idle
                delay(2_000L)
            }
        }
    }

    fun start(action: Action) {
        if (!available) return
        actionScope.launch {
            resourceActions.perform(action, revision) {
                when (action) {
                    Action.UPDATE -> store.downloadCatalogResources()
                    Action.REPAIR -> withContext(Dispatchers.IO) { CatalogAssets.repair() }
                    Action.CLEAR -> withContext(Dispatchers.IO) {
                        CatalogAssets.clearOriginals()
                        CoverImageManager.clearCache(app)
                        SyncDiagnostics.record(operation = "action", message = "清除高清原图缓存")
                    }
                }
            }
        }
    }

    fun sizeText(bytes: Long?): String = when (bytes) {
        null -> "计算中…"
        0L -> "0 B"
        else -> Formatter.formatFileSize(context, bytes)
    }

    val thumbnailSummary = status?.let {
        if (it.total > 0) "已下载 ${it.ready} / ${it.total} 张" else "暂无下载记录"
    } ?: "计算中…"
    AppCard {
        AppInsetGroup {
            AppInsetRow(title = "曲绘缩略图", subtitle = thumbnailSummary, trailing = {
                AppInlineButton(title = if (updating) "更新中" else "检查并下载", isLoading = updating,
                    enabled = available || updating,
                    modifier = Modifier.semantics { contentDescription = if (updating) "正在更新曲绘缩略图" else "检查更新并下载曲绘缩略图" }
                ) { start(Action.UPDATE) }
            })
            AppInsetDivider()
            AppInsetRow(title = "本地图片占用", subtitle = sizeText(status?.let { it.thumbnailBytes + originalBytes }),
                monospacedSubtitle = true, trailing = {
                AppInlineButton(title = if (repairing) "校验中" else "校验修复", isLoading = repairing,
                    enabled = available || repairing,
                    modifier = Modifier.semantics { contentDescription = if (repairing) "正在校验和修复已下载的图片" else "校验和修复已下载的图片" }
                ) { start(Action.REPAIR) }
            })
            AppInsetDivider()
            AppInsetRow(title = "高清原图缓存", subtitle = sizeText(if (status == null) null else originalBytes),
                monospacedSubtitle = true, trailing = {
                    AppInlineButton(title = "清除", tint = AppTheme.destructive, isLoading = clearing,
                        enabled = clearing || (available && originalBytes > 0),
                        modifier = Modifier.semantics { contentDescription = if (clearing) "正在清除高清原图缓存" else "清除高清原图缓存" }
                    ) { confirmClear = true }
                })
        }
    }
    if (confirmClear) {
        AppConfirmDialog(
            title = "清除高清原图缓存？",
            message = "原图会在需要时重新下载。已下载的缩略图、成绩与收藏都会保留。",
            confirmText = "清除",
            isDestructive = true,
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                start(Action.CLEAR)
            }
        )
    }
}
