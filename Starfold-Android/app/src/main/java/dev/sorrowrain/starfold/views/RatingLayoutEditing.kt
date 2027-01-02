package dev.sorrowrain.starfold.views

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import dev.sorrowrain.starfold.components.AppBottomSheet
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppDropdownMenu
import dev.sorrowrain.starfold.components.AppGroupedSection
import dev.sorrowrain.starfold.components.AppIconTile
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.components.AppInsetRowLayout
import dev.sorrowrain.starfold.components.AppInsetStyle
import dev.sorrowrain.starfold.components.AppInsetToggleRow
import dev.sorrowrain.starfold.components.AppSegmentedControl
import dev.sorrowrain.starfold.components.ShortcutIcon
import dev.sorrowrain.starfold.models.RatingLayoutContext
import dev.sorrowrain.starfold.models.RatingLayoutDraft
import dev.sorrowrain.starfold.models.RatingDropSlots
import dev.sorrowrain.starfold.models.RatingDropTarget
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme

/** Interaction state shared by the inline canvas, toolbar and inspector. */
internal class RatingPageEditor {
    enum class Prompt { DISCARD, RESET }
    data class Panel(val kind: RatingWidgetKind?)

    var draft by mutableStateOf<RatingLayoutDraft?>(null)
        private set
    var focused by mutableStateOf<RatingWidgetKind?>(null)
        private set
    var destination by mutableStateOf<RatingWidgetKind?>(null)
        private set
    var panel by mutableStateOf<Panel?>(null)
        private set
    var prompt by mutableStateOf<Prompt?>(null)
    var removed by mutableStateOf<String?>(null)
        private set
    val editing get() = draft != null
    val acceptsCardGesture get() = panel == null && prompt == null

    fun start(value: RatingLayoutDraft, at: RatingWidgetKind?) {
        if (editing) return
        draft = value
        focused = at
        if (value.context.visible(value.layout).isEmpty()) library()
    }

    fun close() {
        panel = null
        prompt = null
        removed = null
        destination = null
        focused = null
        draft = null
    }

    fun cancel() {
        if (draft?.isDirty == true) prompt = Prompt.DISCARD else close()
    }

    fun library() { panel = Panel(null) }

    fun canConfigure(kind: RatingWidgetKind): Boolean {
        val value = draft ?: return false
        if (value.position(kind) == null) return false
        return kind == RatingWidgetKind.SHORTCUTS || value.context.groups[kind].orEmpty().size > 1
    }

    fun configure(kind: RatingWidgetKind) {
        if (!canConfigure(kind)) return
        focused = kind
        panel = Panel(kind)
    }

    fun dismissPanel() { panel = null }

    fun apply(next: RatingWidgetLayout) {
        val value = draft ?: return
        if (value.layout == next) return
        destination = null
        val updated = value.applying(next)
        removed = focused?.takeIf { updated.position(it) == null }?.title
        if (removed != null) focused = null
        draft = updated
    }

    fun undo() {
        draft = draft?.undoing()
        removed = null
        focused = null
        destination = null
    }

    fun hide(kind: RatingWidgetKind) {
        val value = draft ?: return
        apply(value.context.hiding(value.layout, kind))
        removed = kind.title
    }

    fun move(source: RatingWidgetKind, onto: RatingWidgetKind) {
        val value = draft ?: return
        val next = value.moving(source, onto)
        if (next == value.layout) return
        apply(next)
        locate(source)
    }

    fun drop(slots: RatingDropSlots, target: RatingDropTarget) {
        val value = draft ?: return
        if (!acceptsCardGesture) return
        val next = value.dropping(slots, target)
        if (next == value.layout) return
        apply(next)
        locate(slots.source)
    }

    fun moveBy(kind: RatingWidgetKind, delta: Int) {
        val value = draft ?: return
        val index = value.position(kind) ?: return
        val next = value.context.moved(value.layout, kind, index + delta)
        if (next == value.layout) return
        apply(next)
        locate(kind)
    }

    fun locate(kind: RatingWidgetKind) {
        if (draft?.position(kind) == null) return
        panel = null
        focused = kind
        destination = kind
    }

    fun located() { destination = null }
}

@Composable
internal fun RatingEditToolbar(editor: RatingPageEditor) {
    val draft = editor.draft ?: return
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            AppInsetDivider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight + AppTheme.Space.s)
                    .padding(horizontal = AppTheme.Space.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                TextButton(onClick = editor::library) {
                    Icon(Icons.Rounded.Add, null)
                    Text("添加小组件", style = AppTheme.AppTypography.songTitle)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = editor::undo, enabled = draft.canUndo,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                        editor.removed?.let { stateDescription = "已移出$it，可以撤销" }
                    }) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "撤销")
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreHoriz, "布局选项") }
                    AppDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("恢复自动排序", style = AppTheme.AppTypography.rowTitle) },
                            leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                            enabled = draft.layout.hasCustomOrder,
                            onClick = {
                                menu = false
                                editor.apply(draft.layout.automaticOrder())
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("恢复默认布局", style = AppTheme.AppTypography.rowTitle) },
                            leadingIcon = { Icon(Icons.Rounded.RestartAlt, null) },
                            colors = MenuDefaults.itemColors(
                                textColor = AppTheme.destructiveText,
                                leadingIconColor = AppTheme.destructiveText
                            ),
                            enabled = draft.layout != RatingWidgetLayout.standard,
                            onClick = {
                                menu = false
                                editor.prompt = RatingPageEditor.Prompt.RESET
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RatingEditPresentation(editor: RatingPageEditor) {
    val draft = editor.draft ?: return
    BackHandler(enabled = editor.panel == null && editor.prompt == null, onBack = editor::cancel)
    editor.panel?.let { panel ->
        RatingWidgetEditor(panel.kind, draft.layout, draft.context, editor::apply, editor::locate, editor::dismissPanel)
    }
    editor.prompt?.let { prompt ->
        val reset = prompt == RatingPageEditor.Prompt.RESET
        AppConfirmDialog(
            title = if (reset) "恢复默认布局？" else "放弃本次布局修改？",
            message = if (reset) "恢复所有可用组件、默认顺序和快捷工具。目标和待打谱面会保留。" else "页面会恢复到编辑前的样子。",
            confirmText = if (reset) "恢复默认布局" else "放弃修改",
            dismissText = if (reset) "取消" else "继续编辑",
            isDestructive = true,
            onConfirm = {
                editor.prompt = null
                if (reset) editor.apply(RatingWidgetLayout.standard) else editor.close()
            },
            onDismiss = { editor.prompt = null }
        )
    }
}

/** A sheet edits the page's current draft. The page owns undo, saving and navigation. */
@Composable
private fun RatingWidgetEditor(
    kind: RatingWidgetKind?,
    layout: RatingWidgetLayout,
    context: RatingLayoutContext,
    onApply: (RatingWidgetLayout) -> Unit,
    onLocate: (RatingWidgetKind) -> Unit,
    onClose: () -> Unit
) {
    AppBottomSheet(title = kind?.title ?: "添加小组件", onClose = onClose) {
        when (kind) {
            null -> WidgetLibrary(layout, context, onApply, onLocate)
            RatingWidgetKind.SHORTCUTS -> ShortcutSection(layout, context, onApply)
            else -> GoalSettings(kind, layout, context, onApply, onClose)
        }
    }
}

@Composable
private fun WidgetLibrary(
    layout: RatingWidgetLayout, context: RatingLayoutContext,
    onApply: (RatingWidgetLayout) -> Unit, onLocate: (RatingWidgetKind) -> Unit
) {
    val visible = context.visible(layout)
    val available = RatingWidgetKind.entries.filter { context.access.allows(it) && it !in visible }
    if (available.isEmpty()) {
        Text("所有可用小组件都已添加。", style = AppTheme.AppTypography.bodySecondary,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = AppTheme.Space.l))
        return
    }
    AppCard {
        AppInsetGroup {
            available.forEachIndexed { index, item ->
                if (index > 0) AppInsetDivider()
                AppInsetRowLayout(
                    onClick = {
                        onApply(context.adding(layout, item))
                        onLocate(item)
                    },
                    leading = { RatingWidgetIcon(item) },
                    trailing = { Icon(Icons.Rounded.AddCircle, null, tint = AppTheme.accentText) }
                ) {
                    Column(
                        Modifier.clearAndSetSemantics { contentDescription = "添加${item.title}，${item.detail}" },
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        Text(item.title, style = AppTheme.AppTypography.rowTitle, color = MaterialTheme.colorScheme.onSurface)
                        Text(item.detail, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun GoalSettings(
    item: RatingWidgetKind, layout: RatingWidgetLayout, context: RatingLayoutContext,
    onApply: (RatingWidgetLayout) -> Unit, onClose: () -> Unit
) {
    val members = context.groups[item].orEmpty()
    if (members.size > 1) {
        val count = layout.counts(context.groups)[item] ?: 0
        AppGroupedSection(title = "显示的目标 · $count/${members.size}", footer = "隐藏全部目标后，可从「添加小组件」恢复。") {
            AppInsetGroup {
                members.forEachIndexed { i, member ->
                    if (i > 0) AppInsetDivider()
                    AppInsetToggleRow(title = member.title, checked = layout.shows(member.id), onCheckedChange = {
                        val next = layout.togglingMember(member.id)
                        onApply(next)
                        if (item !in context.visible(next)) onClose()
                    })
                }
            }
        }
    }
}

@Composable
private fun ShortcutSection(layout: RatingWidgetLayout, context: RatingLayoutContext, onApply: (RatingWidgetLayout) -> Unit) {
    var editingSlot by remember { mutableStateOf<Int?>(null) }
    val tools = context.access.shortcuts(layout)
    val columns = if (shouldStackHeader(LocalDensity.current.fontScale)) 1 else 3
    AppGroupedSection(title = "工具格数", footer = "点选要更换的格子。选中已用工具会交换位置。") {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            AppDenseFontScale {
                AppSegmentedControl(listOf("三格", "六格"), if (tools.size == 3) 0 else 1,
                    onSelect = {
                        val count = if (it == 0) 3 else 6
                        if (tools.size != count) onApply(layout.resizeShortcuts(count))
                    })
            }
            tools.indices.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                    row.forEach { index ->
                        ShortcutSlot(tools[index], index, Modifier.weight(1f)) { editingSlot = index }
                    }
                }
            }
        }
    }
    editingSlot?.let { index ->
        ShortcutPicker(index, tools, layout, context, onClose = { editingSlot = null }) { choice ->
            editingSlot = null
            onApply(layout.setShortcut(choice, index, context.access))
        }
    }
}

@Composable
private fun ShortcutSlot(tool: RatingShortcut, index: Int, modifier: Modifier, open: () -> Unit) {
    AppInsetGroup(modifier = modifier, style = AppInsetStyle.Filled) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight)
                .clickable(role = Role.Button, onClickLabel = "更换快捷工具", onClick = open)
                .clearAndSetSemantics { contentDescription = "第 ${index + 1} 格，${tool.title}" }
                .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.Space.s),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
        ) {
            ShortcutIcon(tool, AppTheme.IconTileSize.row)
            Text(tool.title, style = AppTheme.AppTypography.cellTitle, textAlign = TextAlign.Center,
                color = AppTheme.accentText)
        }
    }
}

@Composable
private fun ShortcutPicker(
    index: Int, tools: List<RatingShortcut>, layout: RatingWidgetLayout, context: RatingLayoutContext,
    onClose: () -> Unit, onChoose: (RatingShortcut) -> Unit
) {
    AppBottomSheet(title = "更换第 ${index + 1} 格", onClose = onClose) {
        for ((title, choices) in context.access.shortcutGroups) {
            AppGroupedSection(title = title, padding = AppTheme.Space.s) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val scale = LocalDensity.current.fontScale
                    val gap = AppTheme.Space.xs
                    val width = (AppTheme.rowMinHeight + AppTheme.Space.xl * 2) * scale
                    val columns = if (scale >= 1.5f) 1 else ((maxWidth + gap) / (width + gap)).toInt().coerceIn(1, 5)
                    Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                        choices.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                                row.forEach { choice ->
                                    ShortcutChoice(choice, index, tools, layout, context, Modifier.weight(1f), onChoose)
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutChoice(
    choice: RatingShortcut, index: Int, tools: List<RatingShortcut>, layout: RatingWidgetLayout, context: RatingLayoutContext,
    modifier: Modifier, onChoose: (RatingShortcut) -> Unit
) {
    val current = tools.getOrNull(index) == choice
    val swap = context.access.shortcutSwapIndex(choice, index, layout)?.let { position ->
        if (position in tools.indices) "第 ${position + 1} 格" else "第 ${position + 1} 格已收起"
    }
    val status = if (current) "当前" else swap
    Column(
        modifier.heightIn(min = AppTheme.rowMinHeight)
            .clickable(enabled = !current && context.access.allows(choice), role = Role.Button, onClick = { onChoose(choice) })
            .clearAndSetSemantics {
                contentDescription = choice.title
                selected = current
                if (status != null) stateDescription = if (current) status else "交换位置，$status"
            }
            .padding(vertical = AppTheme.Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        ShortcutIcon(choice, AppTheme.IconTileSize.row)
        Text(choice.title, style = AppTheme.AppTypography.cellTitle, textAlign = TextAlign.Center,
            color = if (current) AppTheme.accentText else MaterialTheme.colorScheme.onSurface)
        if (status != null) {
            Text(status, style = AppTheme.AppTypography.caption2Semibold, textAlign = TextAlign.Center,
                color = if (current) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RatingWidgetIcon(item: RatingWidgetKind) {
    val side = AppTheme.IconTileSize.row
    val tool = item.shortcut
    if (tool != null) ShortcutIcon(tool, side)
    else AppIconTile(Icons.Rounded.Apps, size = side)
}
