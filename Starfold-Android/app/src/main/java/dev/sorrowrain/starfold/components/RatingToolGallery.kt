package dev.sorrowrain.starfold.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Percent
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import dev.sorrowrain.starfold.R
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.RatingToolAccess
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
internal fun RatingToolGallery(
    access: RatingToolAccess, exportProgress: () -> String?, exportAvailable: Boolean = true,
    onSelect: (RatingShortcut) -> Unit, onClose: () -> Unit
) {
    AppBottomSheet(title = "全部工具", onClose = onClose) {
        if (!access.signedIn) {
            AppCard {
                AppInsetGroup {
                    RatingToolEntry(RatingShortcut.PROFILE, "添加或绑定成绩档案") { onSelect(RatingShortcut.PROFILE) }
                }
            }
        }
        for ((title, tools) in access.groups) {
            AppGroupedSection(title = title, padding = AppTheme.Space.s) {
                RatingShortcutGrid(tools, 3, exportProgress, onSelect, exportAvailable)
            }
        }
    }
}

@Composable
internal fun RatingToolEntry(tool: RatingShortcut, subtitle: String? = null, action: () -> Unit) {
    AppInsetRowLayout(showsChevron = true, onClick = action, leading = { ShortcutIcon(tool, AppTheme.IconTileSize.row) }) {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            Text(tool.title, style = AppTheme.AppTypography.rowTitle)
            if (subtitle != null) {
                Text(subtitle, style = AppTheme.AppTypography.cellTitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun RatingShortcutGrid(
    slots: List<RatingShortcut>, columns: Int, exportProgress: () -> String?, onSelect: (RatingShortcut) -> Unit,
    exportAvailable: Boolean = true
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
        slots.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                row.forEach { tool ->
                    ShortcutSlot(tool, exportProgress, onSelect, exportAvailable, Modifier.weight(1f))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ShortcutSlot(
    tool: RatingShortcut, exportProgress: () -> String?, onSelect: (RatingShortcut) -> Unit,
    exportAvailable: Boolean, modifier: Modifier
) {
    // Only the export slot reads the progress, so a render tick recomposes just this button.
    val progress = if (tool == RatingShortcut.EXPORT) exportProgress() else null
    val side = AppTheme.IconTileSize.grid
    val title = tool.title
    val enabled = tool != RatingShortcut.EXPORT || progress != null || exportAvailable
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(AppTheme.Radius.inset))
            .clickable(enabled = enabled, role = Role.Button, onClick = { onSelect(tool) })
            .alpha(if (enabled) 1f else 0.45f)
            .clearAndSetSemantics {
                contentDescription = if (progress != null) "取消生成 B50，进度 $progress" else title
                if (!enabled) stateDescription = "同步成绩后可生成 Best 50 图片"
            }
            .padding(vertical = AppTheme.Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        if (progress != null) AppIconTile(Icons.Rounded.Stop, tint = AppTheme.Palette.noteBreak, size = side)
        else ShortcutIcon(tool, side)
        Text(
            text = if (progress != null) "取消 B50 $progress" else title,
            style = AppTheme.AppTypography.cellTitle,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center, maxLines = 2
        )
    }
}

@Composable
internal fun ShortcutIcon(tool: RatingShortcut, size: Dp) {
    when (tool) {
        RatingShortcut.BEST -> AppIconTile(Icons.Rounded.Collections, tint = AppTheme.Palette.ratingPurple, size = size)
        RatingShortcut.EXPORT -> AppIconTile(R.drawable.tool_icon_b50, size = size)
        RatingShortcut.CALCULATOR -> AppIconTile(R.drawable.tool_icon_calculator, tint = AppTheme.Palette.statAP, size = size)
        RatingShortcut.COURSE -> AppIconTile(R.drawable.tool_icon_course, tint = AppTheme.Palette.deltaDown, size = size)
        RatingShortcut.PLAN ->
            AppIconTile(Icons.AutoMirrored.Rounded.QueueMusic, tint = AppTheme.Palette.noteBreak, size = size)
        RatingShortcut.PRACTICE -> AppIconTile(Icons.Rounded.Headphones, tint = AppTheme.Palette.statFSD, size = size)
        RatingShortcut.PLATE -> AppIconTile(R.drawable.tool_icon_plate, tint = AppTheme.Palette.statSSS, size = size)
        RatingShortcut.LEVEL -> AppIconTile(R.drawable.tool_icon_level, tint = AppTheme.Palette.ratingPurple, size = size)
        RatingShortcut.ARCHIVE -> AppIconTile(Icons.Rounded.Badge, size = size)
        RatingShortcut.PROFILE -> AppIconTile(Icons.Rounded.Group, tint = AppTheme.Palette.ratingPurple, size = size)
        RatingShortcut.HISTORY -> AppIconTile(Icons.AutoMirrored.Rounded.ShowChart, tint = AppTheme.Palette.statFSD, size = size)
        RatingShortcut.CHANGES -> AppIconTile(Icons.Rounded.Sync, tint = AppTheme.Palette.deltaDown, size = size)
        RatingShortcut.PLAYS -> AppIconTile(Icons.Rounded.MusicNote, tint = AppTheme.Palette.noteBreak, size = size)
        RatingShortcut.NEAR -> AppIconTile(Icons.Rounded.Percent, tint = AppTheme.Palette.deltaDown, size = size)
        RatingShortcut.STARS -> AppIconTile(Icons.Rounded.AutoAwesome, tint = AppTheme.Palette.statAP, size = size)
    }
}
