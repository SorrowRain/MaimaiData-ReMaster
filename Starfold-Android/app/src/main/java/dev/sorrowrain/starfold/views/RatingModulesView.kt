package dev.sorrowrain.starfold.views

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppNoticeStyle
import dev.sorrowrain.starfold.components.AppNoticeText
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.withPractice
import dev.sorrowrain.starfold.models.RatingLayoutContext
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayQueueEntry
import dev.sorrowrain.starfold.services.PracticePage
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.services.RatingLineup
import dev.sorrowrain.starfold.services.ratingQuery
import dev.sorrowrain.starfold.services.RatingRecap
import dev.sorrowrain.starfold.services.RatingTileData
import dev.sorrowrain.starfold.services.RatingTileRequest
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.services.activeWidgets
import dev.sorrowrain.starfold.services.widgetGroups
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Switching tabs disposes the Rating page. Its prepared results live here, so returning with unchanged inputs
 * shows them at once; the effects still compare every request and reload whatever is out of date.
 */
internal class RatingModulesSession {
    class Cache(val owner: String) {
        var tileData by mutableStateOf<RatingTileData?>(null)
        var shuffled by mutableStateOf<Pair<RatingTileRequest, PracticePage>?>(null)
        /** Player, archive revision and DX preference of [recap]. A failed read is cached as null. */
        var recapKey by mutableStateOf<Triple<PlayerIdentity, Int?, Boolean>?>(null)
        var recap by mutableStateOf<RatingRecap?>(null)
        var recapHasPlays by mutableStateOf(false)
        /** A rerolled lineup, paired with the projection it came from. */
        var rerolled by mutableStateOf<Pair<RatingLineup, RatingLineup>?>(null)
        val queue = mutableStateOf<Pair<QueueRequest, List<PlayQueueEntry>>?>(null)
    }

    private var cache = Cache("")

    /** A different profile or region starts empty. */
    fun cache(owner: String): Cache {
        if (cache.owner != owner) cache = Cache(owner)
        return cache
    }
}

@Composable
internal fun RatingModulesView(
    session: RatingModulesSession,
    exportProgress: () -> String?, editor: RatingPageEditor, scrollState: LazyListState,
    onBeginEdit: (RatingWidgetKind?) -> Unit, open: (RatingWidgetAction) -> Unit
) {
    val store = LocalDataStore.current
    if (store.needsRatingRepair) {
        RepairSection()
        return
    }
    if (!store.ratingAvailable) return
    val owner = store.ratingScope
    key(owner) {
        val board = store.ratingBoard
        val draftLayout = editor.draft?.takeIf { it.scope == owner }
        val layout = draftLayout?.layout ?: board.layout
        val input = store.ratingInput
        val groups = remember(board.checklists, store.ratingRevision, input.region) { board.widgetGroups(input) }
        val cached = session.cache(owner)
        // Keep the card in place while a newer score snapshot for the same player is projected.
        val hasNear = cached.tileData?.near != null
        val context = draftLayout?.context
            ?: RatingLayoutContext(board.activeWidgets(hasNear), store.ratingAccess, groups)
        val kinds = context.visible(layout)
        val base = store.ratingQuery(input)
        val includesNear = context.access.allows(RatingWidgetKind.NEAR) && !layout.isHidden(RatingWidgetKind.NEAR)
        val request = RatingTileRequest(base, kinds, includesNear).reusing(cached.tileData?.request)
        val player = store.activeIdentity
        val id = player?.id
        val revision = id?.let { store.archiveRevisions[it] }
        val wantsRecap = kinds.any {
            it == RatingWidgetKind.HISTORY || it == RatingWidgetKind.CHANGES || it == RatingWidgetKind.PLAYS
        }
        val includePlays = RatingWidgetKind.PLAYS in kinds
        val includeDXChanges = store.dxFeaturesEnabled
        val recapKey = if (wantsRecap && player != null && !store.credentialStoreLoadFailed) {
            Triple(player, revision, includeDXChanges)
        } else null
        val recapReady = cached.recapKey == recapKey && (!includePlays || cached.recapHasPlays)
        // The saved state is just the cursor. Rebuild candidates from the owner's current records.
        var draft by key(owner, board.practice) {
            rememberSaveable(stateSaver = practiceDraftSaver) { mutableStateOf<PracticeQuery?>(null) }
        }
        var roll by remember { mutableIntStateOf(0) }
        var appliedRoll by remember { mutableIntStateOf(0) }
        var busy by remember(request) { mutableStateOf(false) }
        LaunchedEffect(cached, request) {
            if (cached.tileData?.request == request) return@LaunchedEffect
            busy = false
            if (cached.shuffled?.first?.base?.scope != base.scope || cached.shuffled?.first?.base?.practice != base.practice) {
                cached.shuffled = null
            }
            val cursor = draft
            val previous = cached.tileData
            val result = withContext(Dispatchers.Default) { RatingTileData.project(request, input, cursor, previous) }
            if (store.ratingScope == owner && store.ratingRevision == base.revision) {
                if (cursor != null) result.deck.practice?.let { cached.shuffled = request to it }
                cached.tileData = result
            }
        }
        LaunchedEffect(request, roll) {
            val data = cached.tileData
            val isCurrent = data?.request == request
            // Tie the visible batch to the rendered snapshot, not to an in-flight request.
            val page = if (cached.shuffled?.first == data?.request) cached.shuffled?.second else data?.deck?.practice
            if (roll == appliedRoll || !isCurrent || page == null) return@LaunchedEffect
            val token = roll
            appliedRoll = token
            busy = true
            try {
                val next = withContext(Dispatchers.Default) {
                    PracticePicker.page(page.nextBatch, input)
                }
                if (appliedRoll == token && store.ratingScope == owner &&
                    store.ratingRevision == base.revision && cached.tileData?.request == request
                ) {
                    val saved = base.practice
                    if (saved != null && next.query.matchesFilters(saved) && store.ratingBoard.practice == saved) {
                        store.updateRatingBoard { it.withPractice(next.query) }
                    } else {
                        draft = next.query
                        cached.shuffled = request to next
                    }
                }
            } finally {
                if (appliedRoll == token) busy = false
            }
        }
        LaunchedEffect(cached, recapKey, includePlays) {
            if (recapKey == null || id == null || recapReady) return@LaunchedEffect
            val loaded = try {
                RatingRecap.load(store, id, includePlays)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            cached.recap = loaded
            cached.recapHasPlays = includePlays
            cached.recapKey = recapKey
        }
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
            val data = cached.tileData
            if (kinds.isEmpty()) {
                AppEmptyState(Icons.Rounded.GridView, "这里还没有组件", "目标和待打谱面会保留，可以从全部工具打开。") {
                    AppInlineButton(title = "添加小组件", icon = Icons.Rounded.Add) {
                        if (editor.editing) editor.library() else onBeginEdit(null)
                    }
                }
            } else if (data == null) {
                Box(Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.semantics { contentDescription = "正在读取小组件" })
                }
            } else {
                val current = data.request == request
                val canUpdate = current && base.catalogReady && !store.isRestoringCachedRecords
                val practice = if (cached.shuffled?.first == data.request) cached.shuffled?.second else data.deck.practice
                RatingModuleDeck(
                    kinds = kinds, layout = layout, access = context.access, data = data,
                    recap = cached.recap.takeIf { cached.recapKey == recapKey },
                    archivePending = recapKey != null && !recapReady, archiveSongs = store.archiveSongs,
                    session = session,
                    queued = input.queued,
                    onQueue = if (canUpdate) ({ chart, selected ->
                        if (!editor.editing) store.setQueued(selected, chart.ref, base.scope, chart.queueIntent)
                    }) else null,
                    practice = practice, rolling = busy, current = current, exportProgress = exportProgress,
                    selections = board.selections,
                    editor = editor, onBeginEdit = { onBeginEdit(it) }, scrollState = scrollState,
                    select = { page ->
                        if (!editor.editing && current && store.ratingScope == owner) store.updateRatingBoard { it.selecting(page) }
                    },
                    shuffle = {
                        // Also refresh when exhausting the remaining goals reveals free practice.
                        if (!editor.editing && current && !busy && practice != null) roll += 1
                    },
                    open = { action -> if (current && store.ratingQuery(store.ratingInput) == base) open(action) },
                    modifier = if (current || draftLayout != null) Modifier else Modifier.alpha(0.6f).clearAndSetSemantics {}
                )
            }
            if (draftLayout != null && kinds.isNotEmpty()) {
                Spacer(Modifier.heightIn(min = AppTheme.rowMinHeight))
            } else if (kinds.isNotEmpty()) {
                TextButton(onClick = { onBeginEdit(null) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight)) {
                    Icon(Icons.Rounded.Tune, null)
                    Text("编辑布局", Modifier.padding(start = AppTheme.Space.s), style = AppTheme.AppTypography.rowTitle)
                }
            }
        }
    }
}

@Composable
private fun RepairSection() {
    val store = LocalDataStore.current
    var confirm by remember { mutableStateOf(false) }
    AppSectionCard(
        title = "无法读取本机目标", subtitle = "已有成绩和绑定不受影响。",
        trailing = { AppInlineButton(title = "备份并重置", isNeutral = true) { confirm = true } }
    ) { Text("重置后可以重新添加目标和待打谱面。", style = AppTheme.AppTypography.caption) }
    if (confirm) {
        AppConfirmDialog(
            title = "重置本机目标？", message = "先在本机备份无法读取的数据，再重置所有档案的布局、目标、待打谱面与排除项。",
            confirmText = "备份并重置", isDestructive = true,
            onConfirm = { confirm = false; store.resetUnreadableRatingModules() }, onDismiss = { confirm = false }
        )
    }
}

@Composable
internal fun RatingLatestScreen(identity: String, plays: Boolean, onBack: () -> Unit,
                                onChart: OpenArchiveChart) {
    val store = LocalDataStore.current
    val title = if (plays) RatingShortcut.PLAYS.title else RatingShortcut.CHANGES.title
    key(identity, store.archiveRevisions[identity], store.credentialStoreLoadFailed) {
        ArchiveRead(load = { store.playerArchive(identity) }, placeholder = { message ->
            ArchivePage(identity, title, onBack) { message() }
        }) { archive ->
            val batch = archive.batches.lastOrNull()
            when {
                batch == null || batch.isLegacy -> ArchivePage(identity, title, onBack) {
                    Box(Modifier.padding(AppTheme.pagePadding)) {
                        AppNoticeText(if (batch == null) "同步国服成绩后可查看记录" else "旧版摘要没有保存单谱明细", style = AppNoticeStyle.Secondary)
                    }
                }
                plays -> ArchivePlaysScreen(identity, batch.seq, batch.observedAtMs, onBack, onChart)
                else -> ArchiveChangesScreen(identity, batch.seq, batch.observedAtMs, onBack, onChart)
            }
        }
    }
}
