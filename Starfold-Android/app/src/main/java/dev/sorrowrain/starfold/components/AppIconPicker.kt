package dev.sorrowrain.starfold.components

import android.graphics.drawable.AdaptiveIconDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.sorrowrain.starfold.bridges.PackageIconComponents
import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun appIconPickerColumns(availableWidth: Dp, fontScale: Float): Int =
    if (availableWidth >= 288.dp && fontScale <= 1.15f) 3 else 2

@Composable
internal fun AppIconPreview(icon: AppIconChoice?, size: Dp, selected: Boolean = false, decorative: Boolean = false) {
    val context = LocalContext.current
    var resolvedLaunchIcon by remember(context) { mutableStateOf<AppIconChoice?>(null) }
    LaunchedEffect(context, icon) {
        if (icon == null && resolvedLaunchIcon == null) {
            resolvedLaunchIcon = withContext(Dispatchers.IO) {
                PackageIconComponents.launchIcon(context)
            }
        }
    }
    val choice = icon ?: resolvedLaunchIcon ?: AppIconChoice.Levels
    // Resolve the bundled adaptive layers in the same frame, including after a night-mode change.
    val drawable = remember(context, choice, LocalConfiguration.current.uiMode) {
        requireNotNull(ContextCompat.getDrawable(context, choice.iconRes))
    }

    val border = if (selected) AppTheme.accentText else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val preview = Modifier.size(size).semantics {
        if (!decorative) contentDescription = "应用图标，${choice.title}"
    }
    Canvas(preview) {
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
internal fun AppIconPicker(
    selection: AppIconChoice?,
    changing: Boolean,
    changeFailed: Boolean,
    onSelect: (AppIconChoice) -> Unit,
    onClearError: () -> Unit,
    onDismiss: () -> Unit
) {
    AppSheetContainer(onDismissRequest = onDismiss, dismissEnabled = !changing) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = AppTheme.pagePadding)) {
            AppSheetHeader(title = "应用图标", onClose = onDismiss, enabled = !changing)
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                val columns = appIconPickerColumns(maxWidth, LocalDensity.current.fontScale)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    contentPadding = PaddingValues(top = AppTheme.Space.m, bottom = AppTheme.Space.l),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.l),
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    items(AppIconChoice.entries, key = { it.key }) { choice ->
                        val selected = selection == choice
                        Column(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(AppTheme.Radius.inset))
                                .selectable(
                                    selected = selected,
                                    enabled = !changing,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(choice) }
                                )
                                .padding(vertical = AppTheme.Space.xs),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
                        ) {
                            AppIconPreview(choice, size = 60.dp, selected = selected, decorative = true)
                            Text(
                                choice.title,
                                style = if (selected) AppTheme.AppTypography.inlineAction else AppTheme.AppTypography.tag,
                                color = if (selected) AppTheme.accentText else MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
        AppErrorDialog(
            title = "应用图标",
            message = if (changeFailed) "未能切换图标，请稍后重试。" else null,
            onDismiss = onClearError
        )
    }
}
