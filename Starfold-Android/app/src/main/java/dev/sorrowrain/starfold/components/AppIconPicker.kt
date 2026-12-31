package dev.sorrowrain.starfold.components

import android.graphics.drawable.AdaptiveIconDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.services.AppIconSwitcher
import dev.sorrowrain.starfold.theme.AppSurfaceLevel
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AppIconState(private val switcher: AppIconSwitcher) {
    var selection by mutableStateOf<AppIconChoice?>(null)
        private set
    var changing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    suspend fun refresh() {
        if (changing) return
        val previous = selection
        val current = try {
            withContext(Dispatchers.IO) { switcher.current() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            return
        }
        if (!changing && selection == previous) selection = current
    }

    suspend fun select(choice: AppIconChoice) {
        if (changing || selection == choice) return
        changing = true
        try {
            selection = withContext(Dispatchers.IO) { switcher.select(choice) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            error = "未能切换图标，请稍后重试。"
        } finally {
            changing = false
        }
        if (error != null) refresh()
    }
}

@Composable
internal fun rememberAppIconState(): AppIconState {
    val context = LocalContext.current.applicationContext
    val state = remember(context) { AppIconState(AppIconSwitcher(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { state.refresh() }
    }
    return state
}

@Composable
internal fun AppIconPreview(icon: AppIconChoice, size: Dp, selected: Boolean = false) {
    val context = LocalContext.current
    val drawable = remember(context, icon) { requireNotNull(ContextCompat.getDrawable(context, icon.iconRes)) }
    val border = if (selected) AppTheme.accentText else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Canvas(Modifier.size(size)) {
        val px = size.roundToPx()
        drawable.setBounds(0, 0, px, px)
        drawIntoCanvas { drawable.draw(it.nativeCanvas) }
        // Follow the device's actual launcher mask, including on round launchers.
        if (drawable is AdaptiveIconDrawable) {
            val stroke = if (selected) 2.dp.toPx() else 1.dp.toPx()
            scale(if (selected) 1f + 6.dp.toPx() / px else 1f) {
                drawPath(drawable.iconMask.asComposePath(), border, style = Stroke(width = stroke))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconPicker(onDismiss: () -> Unit) {
    val state = rememberAppIconState()
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !state.changing }),
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = AppTheme.pagePadding)) {
                AppSheetHeader(title = "应用图标", onClose = onDismiss, enabled = !state.changing)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = if (maxWidth >= 288.dp && LocalDensity.current.fontScale <= 1.15f) 4 else 2
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).selectableGroup()
                            .padding(top = AppTheme.Space.m, bottom = AppTheme.Space.l),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.l)
                    ) {
                        AppIconChoice.entries.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                                row.forEach { choice ->
                                    val selected = state.selection == choice
                                    Column(
                                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(AppTheme.Radius.inset))
                                            .selectable(selected, role = Role.RadioButton) {
                                                scope.launch { state.select(choice) }
                                            }
                                            .padding(vertical = AppTheme.Space.xs),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
                                    ) {
                                        AppIconPreview(choice, size = 60.dp, selected = selected)
                                        Text(
                                            choice.title,
                                            style = if (selected) AppTheme.AppTypography.inlineAction else AppTheme.AppTypography.tag,
                                            color = if (selected) AppTheme.accentText else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        AppErrorDialog(title = "应用图标", message = state.error, onDismiss = { state.error = null })
    }
}
