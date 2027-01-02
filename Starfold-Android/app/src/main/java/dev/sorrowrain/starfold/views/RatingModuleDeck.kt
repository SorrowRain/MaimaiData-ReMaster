package dev.sorrowrain.starfold.views

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.RatingArchiveTile
import dev.sorrowrain.starfold.components.RatingGoalPager
import dev.sorrowrain.starfold.components.RatingGoalTile
import dev.sorrowrain.starfold.components.RatingPracticeTile
import dev.sorrowrain.starfold.components.RatingShortcutGrid
import dev.sorrowrain.starfold.components.RatingShowcaseTile
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.RatingToolAccess
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.RatingWidgetLayout
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.PracticeChart
import dev.sorrowrain.starfold.services.PracticePage
import dev.sorrowrain.starfold.services.RatingModules
import dev.sorrowrain.starfold.services.RatingRecap
import dev.sorrowrain.starfold.services.RatingTileData
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
internal fun RatingModuleDeck(
    kinds: List<RatingWidgetKind>, layout: RatingWidgetLayout, access: RatingToolAccess,
    data: RatingTileData, recap: RatingRecap?, archivePending: Boolean,
    archiveSongs: Map<Int, SongData>, queued: Set<ChartRef>, onQueue: ((PracticeChart, Boolean) -> Unit)?,
    practice: PracticePage?, rolling: Boolean, current: Boolean,
    exportProgress: () -> String?,
    selections: Map<RatingWidgetKind, String>, select: (String) -> Unit, shuffle: () -> Unit, open: (RatingWidgetAction) -> Unit,
    editor: RatingPageEditor, onBeginEdit: (RatingWidgetKind) -> Unit, scrollState: LazyListState,
    session: RatingModulesSession, modifier: Modifier = Modifier
) {
    var lineupPage by rememberSaveable(data.request.base) { mutableIntStateOf(0) }
    val cached = session.cache(data.request.base.scope)
    val anchor = remember(scrollState, data.request.base) { RatingRowAnchor() }
    val choices = cached.rerolled?.takeIf { it.first === data.lineup }?.second ?: data.lineup
    val lineup = choices[lineupPage]
    val navigate: (RatingWidgetAction) -> Unit = { if (!editor.editing) open(it) }
    RatingEditCanvas(kinds, data.deck.cards, layout, editor, scrollState, current, onBeginEdit, modifier, anchor) { tile, wide, control ->
        when (tile.kind) {
            RatingWidgetKind.SHOWCASE -> data.showcase?.let { showcase ->
                RatingShowcaseTile(showcase, onBrowse = { navigate(RatingWidgetAction.Best(0)) },
                    onChart = { navigate(RatingWidgetAction.Song(it)) }, isEditing = { editor.editing },
                    exportProgress = exportProgress, onExport = { navigate(RatingWidgetAction.Tool(RatingShortcut.EXPORT)) })
            }
            RatingWidgetKind.SHORTCUTS -> AppCard(padding = AppTheme.Space.s) {
                RatingShortcutGrid(access.shortcuts(layout), 3, exportProgress, exportAvailable = data.request.base.hasScores,
                    onSelect = { navigate(RatingWidgetAction.Tool(it)) })
            }
            RatingWidgetKind.NEXT -> PlayQueueTile(data.request.base.scope, current && !editor.editing, session, navigate)
            RatingWidgetKind.PRACTICE -> RatingPracticeTile(practice, rolling, shuffle, navigate, queued,
                onQueue = onQueue?.let { change ->
                    { chart, selected ->
                        anchor.capture()
                        change(chart, selected)
                    }
                }, current = current && !editor.editing, lineup = lineup.rows,
                onReroll = {
                    if (current && !editor.editing) {
                        lineupPage = lineup.next
                        val next = data.lineup.skipping(queued)
                        cached.rerolled = data.lineup to next
                        if (next[0].rows.isEmpty()) shuffle()
                    }
                }, canReroll = choices.canReroll)
            RatingWidgetKind.HISTORY, RatingWidgetKind.CHANGES, RatingWidgetKind.PLAYS ->
                tile.kind.shortcut?.let { RatingArchiveTile(it, recap, archivePending, wide, archiveSongs, navigate) }
            RatingWidgetKind.PLATE, RatingWidgetKind.LEVEL, RatingWidgetKind.STARS, RatingWidgetKind.NEAR -> tile.kind.shortcut?.let { tool ->
                if (tile.pagesGoals) {
                    RatingGoalPager(tile, tool, wide, selections[tile.kind], select, navigate, control)
                } else {
                    val suggested = if (tile.kind == RatingWidgetKind.NEAR) data.near else data.dx
                    RatingGoalTile(tool, tile.cards.firstOrNull(), suggested, wide, navigate)
                }
            }
        }
    }
}
