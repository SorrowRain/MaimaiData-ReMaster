package dev.sorrowrain.starfold.views

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.bridges.PhotoPreviewDialog
import dev.sorrowrain.starfold.components.AppAutoShrinkText
import dev.sorrowrain.starfold.components.AppBottomSheet
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRowLayout
import dev.sorrowrain.starfold.components.AppPullSync
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppErrorDialog
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppNoticeBanner
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppTabRootBackground
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.PlayerAvatarView
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.components.RatingToolGallery
import dev.sorrowrain.starfold.models.RatingLayoutContext
import dev.sorrowrain.starfold.models.RatingLayoutDraft
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.SyncHealthLine
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.initialBestPage
import dev.sorrowrain.starfold.services.Best50Renderer
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.services.activeWidgets
import dev.sorrowrain.starfold.services.widgetGroups
import dev.sorrowrain.starfold.services.recordSyncFailureMessage
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RatingToolsScreen(
    editor: RatingPageEditor,
    modulesSession: RatingModulesSession,
    onPractice: (String, PracticeQuery?) -> Unit,
    onBest: (Int) -> Unit,
    onReport: (RatingShortcut, Boolean) -> Unit,
    onChecklist: (String, String) -> Unit,
    isCurrentDestination: () -> Boolean,
    onNavigateVersionCheck: () -> Unit,
    onNavigateLevelCheck: () -> Unit,
    onNavigateCalculator: () -> Unit,
    onNavigateCourseCheck: () -> Unit,
    onNavigateScoreRecommend: () -> Unit,
    onNavigateAccountManagement: () -> Unit,
    onNavigateIdentityDetail: (String, Boolean) -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()
    var syncAlertTitle by remember { mutableStateOf("同步失败") }
    var syncErrorMessage by remember { mutableStateOf<String?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var b50Preview by remember { mutableStateOf<Best50Renderer.RenderResult?>(null) }
    var b50PresentationEpoch by remember { mutableIntStateOf(0) }
    // Handed down unread: the export buttons read it, so this screen doesn't recompose on each tick.
    val exportProgress: () -> String? = { store.b50ExportProgress }
    val input = store.ratingInput
    val summary = input.best50
    val hasRecords = input.hasScores
    val listState = key(store.ratingScope) { rememberLazyListState() }
    val announcement = store.syncAnnouncement
    val owner = store.ratingScope
    val editing = editor.editing
    LaunchedEffect(owner) {
        if (editor.draft?.scope != owner) editor.close()
    }
    var showingTools by remember(owner) { mutableStateOf(false) }
    var showingProfiles by remember(owner) { mutableStateOf(false) }

    suspend fun syncRecords(isAutomatic: Boolean = false) {
        val identityId = store.activeIdentityId
        try {
            val outcome = store.syncActiveIdentityDefault()
            if (isAutomatic || store.activeIdentityId != identityId) return
            if (outcome.warningMessage != null) {
                syncAlertTitle = "部分同步成功"
                syncErrorMessage = outcome.warningMessage
            } else {
                toastState.show("成绩已同步")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (isAutomatic || store.activeIdentityId != identityId) return
            val message = recordSyncFailureMessage(error) ?: return
            syncAlertTitle = "同步失败"
            syncErrorMessage = message
        }
    }

    suspend fun syncManually() {
        if (!editor.editing && store.ratingScope == owner && store.canSyncRating) syncRecords()
    }

    fun generateBest50Image(forceRefresh: Boolean) {
        if (store.isRenderingB50) return
        val epoch = ++b50PresentationEpoch
        scope.launch {
            try {
                val outcome = store.renderBest50(forceRefresh) ?: return@launch
                if (epoch != b50PresentationEpoch || owner != store.ratingScope || !isCurrentDestination() ||
                    showAddSheet || showingProfiles || store.availableAppUpdate != null || (forceRefresh && b50Preview == null)
                ) return@launch
                when (outcome) {
                    is DataStore.B50RenderOutcome.Ready -> b50Preview = outcome.result
                    DataStore.B50RenderOutcome.Stale -> {
                        syncAlertTitle = "提示"
                        syncErrorMessage = "生成期间成绩已变更，请重新生成"
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (epoch == b50PresentationEpoch && isCurrentDestination() && !showingProfiles && owner == store.ratingScope) {
                    syncAlertTitle = "提示"
                    syncErrorMessage = "生成 Best50 图片失败：${error.message ?: "未知错误"}"
                }
            }
        }
    }

    fun cancelBest50Render() {
        ++b50PresentationEpoch
        store.cancelBest50Render()
    }

    LaunchedEffect(showAddSheet) {
        if (showAddSheet) ++b50PresentationEpoch
    }

    LaunchedEffect(store.isLoadingLocalData, store.isRestoringCachedRecords, store.activeIdentityId) {
        if (!store.isLoadingLocalData &&
            !store.isRestoringCachedRecords &&
            store.records.isEmpty() &&
            store.activeIdentity?.hasAnyChannel == true &&
            store.lastSyncFailure?.identityId != store.activeIdentityId
        ) {
            syncRecords(isAutomatic = true)
        }
    }

    fun beginEditing(kind: RatingWidgetKind?) {
        if (!store.ratingAvailable || store.needsRatingRepair ||
            owner != store.ratingScope || !isCurrentDestination() || editor.editing) return
        ++b50PresentationEpoch
        val board = store.ratingBoard
        val hasNear = modulesSession.cache(owner).tileData?.near != null
        val context = RatingLayoutContext(board.activeWidgets(hasNear),
            store.ratingAccess, board.widgetGroups(store.ratingInput))
        editor.start(RatingLayoutDraft(owner, context, board.layout), kind)
    }

    fun saveEditing() {
        if (store.ratingAvailable && !store.needsRatingRepair) {
            editor.draft?.commit(store.ratingScope)?.let { layout ->
                store.updateRatingBoard { it.withLayout(layout) }
            }
        }
        editor.close()
    }

    fun openWidget(action: RatingWidgetAction) {
        if (editor.editing || owner != store.ratingScope || !isCurrentDestination()) return
        if (action is RatingWidgetAction.Tool && !store.ratingAccess.allows(action.tool)) {
            if (store.activeIdentity == null) onNavigateAccountManagement()
            return
        }
        when (action) {
            is RatingWidgetAction.Song -> action.chart.resolve(store.ratingInput)?.let { onOpenSong(it.id, action.chart.index) }
            is RatingWidgetAction.Goal -> onChecklist(action.id, owner)
            is RatingWidgetAction.Best -> onBest(action.bucket)
            is RatingWidgetAction.Distance -> {
                val tool = if (action.target.stars != null) RatingShortcut.STARS else RatingShortcut.NEAR
                if (store.ratingAccess.allows(tool)) onReport(tool, action.target.isHigher)
            }
            is RatingWidgetAction.Practice -> onPractice(owner, action.query)
            is RatingWidgetAction.Tool -> when (action.tool) {
                RatingShortcut.BEST -> onBest(summary.initialBestPage)
                RatingShortcut.EXPORT -> when {
                    store.isRenderingB50 -> cancelBest50Render()
                    !store.ratingInput.hasScores -> toastState.show("同步成绩后可生成 Best 50 图片")
                    else -> generateBest50Image(forceRefresh = false)
                }
                RatingShortcut.CALCULATOR -> onNavigateCalculator()
                RatingShortcut.COURSE -> onNavigateCourseCheck()
                RatingShortcut.PLAN -> onNavigateScoreRecommend()
                RatingShortcut.PRACTICE -> onPractice(owner, null)
                RatingShortcut.PLATE -> onNavigateVersionCheck()
                RatingShortcut.LEVEL -> onNavigateLevelCheck()
                RatingShortcut.PROFILE -> onNavigateAccountManagement()
                RatingShortcut.ARCHIVE -> store.activeIdentityId?.let { onNavigateIdentityDetail(it, false) } ?: onNavigateAccountManagement()
                else -> onReport(action.tool, false)
            }
        }
    }

    if (editing) RatingEditPresentation(editor)
    if (showingTools) {
        RatingToolGallery(store.ratingAccess, exportProgress, exportAvailable = hasRecords,
            onSelect = { showingTools = false; openWidget(RatingWidgetAction.Tool(it)) },
            onClose = { showingTools = false })
    }
    if (showingProfiles && !editing) {
        store.activeIdentity?.let { identity ->
            RatingProfileSheet(
                current = identity, players = store.identities,
                canSwitch = !store.isSyncingRecords && !store.credentialStoreLoadFailed,
                onClose = { showingProfiles = false },
                onManage = {
                    showingProfiles = false
                    if (!editor.editing) onNavigateAccountManagement()
                },
                onSwitch = { player ->
                    showingProfiles = false
                    if (!editor.editing && store.activeIdentityId == identity.id &&
                        !store.isSyncingRecords && !store.credentialStoreLoadFailed) {
                        store.switchIdentity(player.id)
                        if (store.activeIdentityId == player.id) toastState.show("已切换至 ${player.primaryDisplayName}")
                    }
                }
            )
        }
    }
    val profile: @Composable (PlayerIdentity) -> Unit = { identity ->
        RatingSummaryCard(
            identity = identity,
            summary = summary,
            onOpenPlayer = { if (!editor.editing) onNavigateIdentityDetail(identity.id, false) },
            onOpenSync = { if (!editor.editing) onNavigateIdentityDetail(identity.id, true) },
            onManageProfiles = { if (!editor.editing) onNavigateAccountManagement() },
            onSync = { scope.launch { syncManually() } },
            onChooseProfile = { if (!editor.editing) showingProfiles = true },
            onTotal = if (hasRecords) ({ openWidget(RatingWidgetAction.Best(summary.initialBestPage)) }) else null,
            onB35 = if (hasRecords) ({ openWidget(RatingWidgetAction.Best(0)) }) else null,
            onB15 = if (hasRecords) ({ openWidget(RatingWidgetAction.Best(1)) }) else null
        )
    }
    AppTabRootBackground {
        Scaffold(
            topBar = {
                AppTopBar(title = if (editing) "编辑布局" else "Rating 与查分", showsTabRootBackground = true,
                    leading = if (!editing) null else ({
                        TextButton(onClick = editor::cancel) { Text("取消", style = AppTheme.AppTypography.rowTitle) }
                    })
                ) {
                    if (editing) {
                        TextButton(onClick = ::saveEditing) { Text("完成", style = AppTheme.AppTypography.songTitle) }
                    } else {
                        IconButton(onClick = { showingTools = true }) {
                            Icon(Icons.Rounded.GridView, contentDescription = "全部工具", tint = AppTheme.accentText)
                        }
                    }
                }
            },
            bottomBar = { if (editing) RatingEditToolbar(editor) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                AppPullSync(
                    action = store.ratingSyncTitle, gestureKey = owner,
                    enabled = !editing && store.canSyncRating,
                    onRefresh = { syncManually() }
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = AppTheme.pagePadding, end = AppTheme.pagePadding,
                            top = AppTheme.Space.m,
                            bottom = AppTheme.Space.m
                        )
                    ) {
                        item(key = "profile") {
                            Column(
                                modifier = Modifier.padding(bottom = AppTheme.cardSpacing)
                                    .then(if (editing) Modifier.alpha(0.5f).clearAndSetSemantics {}
                                        .focusProperties { canFocus = false }
                                        .pointerInput(Unit) {
                                            // Suppress child taps while keeping list scrolling.
                                            awaitEachGesture { awaitFirstDown(pass = PointerEventPass.Initial).consume() }
                                        } else Modifier),
                                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                            ) {
                                announcement?.let {
                                    AppNoticeBanner(it) { if (!editor.editing) store.dismissAnnouncement(it) }
                                }
                                val identity = store.activeIdentity
                                if (identity != null) {
                                    profile(identity)
                                } else if (store.credentialStoreLoadFailed) {
                                    AppCard {
                                        SyncHealthLine(null, credentialLoadFailed = true, isSyncing = store.isSyncingRecords,
                                            hasSyncFailure = false, onOpenAccounts = { if (!editor.editing) onNavigateAccountManagement() },
                                            showsProgress = false)
                                    }
                                } else if (!store.isLoadingLocalData) {
                                    AddProfileCard(onAdd = { if (!editor.editing) showAddSheet = true })
                                }
                            }
                        }
                        val identity = store.activeIdentity
                        val emptyProfile = identity != null && !hasRecords && !editing && !store.needsRatingRepair
                        if (!emptyProfile) {
                            item(key = "widgets") {
                                RatingModulesView(modulesSession, exportProgress, editor, listState, ::beginEditing, ::openWidget)
                            }
                        } else if (store.isLoadingLocalData || store.isRestoringCachedRecords) {
                            item(key = "loading") { AppLoadingState(message = "正在读取成绩…") }
                        } else {
                            item(key = "empty") {
                                AppEmptyState(
                                    icon = Icons.Rounded.Inbox,
                                    title = "暂无成绩数据",
                                    description = if (identity.hasAnyChannel) "同步数据源以获取最新成绩" else "绑定数据源后即可查看成绩",
                                    action = {
                                        if (identity.hasAnyChannel) {
                                            AppPrimaryButton(title = "立即同步", isLoading = store.isSyncingRecords,
                                                onClick = { scope.launch { syncManually() } })
                                        } else {
                                            AppPrimaryButton(title = "绑定账号", onClick = { onNavigateIdentityDetail(identity.id, true) })
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    if (showAddSheet) {
        AddIdentitySheet(
            onDismiss = { showAddSheet = false },
            onCompleted = { toastState.show(it, durationMs = 2000L) }
        )
    }
    b50Preview?.let { result ->
        B50Preview(
            result = result,
            onDismiss = {
                ++b50PresentationEpoch
                b50Preview = null
            },
            onRegenerate = { generateBest50Image(forceRefresh = true) },
            onCancelRender = ::cancelBest50Render,
            onSavedToast = { toastState.show(it) },
            onError = {
                syncAlertTitle = "提示"
                syncErrorMessage = it
            }
        )
    }
    AppErrorDialog(title = syncAlertTitle, message = syncErrorMessage, onDismiss = { syncErrorMessage = null })
}

/** Reads the render progress in its own scope, so a re-render never recomposes the Rating screen. */
@Composable
private fun B50Preview(
    result: Best50Renderer.RenderResult, onDismiss: () -> Unit, onRegenerate: () -> Unit, onCancelRender: () -> Unit,
    onSavedToast: (String) -> Unit, onError: (String) -> Unit
) {
    val progress = LocalDataStore.current.b50ExportProgress
    val rendering = progress != null
    val missing = result.missingCoverCount
    PhotoPreviewDialog(
        title = "Best 50 预览",
        bitmap = result.image,
        onDismiss = onDismiss,
        onRegenerate = if (missing > 0) null else onRegenerate,
        renderProgress = progress,
        onCancelRender = onCancelRender,
        bottomAccessory = if (missing > 0) {
            {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "有 $missing 处曲绘未加载",
                        style = AppTheme.AppTypography.caption,
                        color = Color.White,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    AppInlineButton(
                        title = if (rendering) "取消补图" else "重试补图",
                        tint = Color.White,
                        onClick = if (rendering) onCancelRender else onRegenerate
                    )
                }
            }
        } else null,
        onSavedToast = onSavedToast,
        onError = onError
    )
}

// MARK: - Profile

@Composable
private fun RatingProfileButton(current: PlayerIdentity, multiple: Boolean, onClick: () -> Unit) {
    Box(Modifier.clickable(role = Role.Button, onClick = onClick)
        .clearAndSetSemantics { contentDescription = if (multiple) "切换档案，当前 ${current.primaryDisplayName}" else RatingShortcut.ARCHIVE.title }) {
        PlayerAvatarView(current)
        if (multiple) {
            Icon(Icons.Rounded.SwapHoriz, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd)
                .offset(AppTheme.Space.xxs, AppTheme.Space.xxs).size(AppTheme.IconTileSize.badge)
                .background(AppTheme.accent, CircleShape)
                .border(AppTheme.Stroke.hairline, MaterialTheme.colorScheme.surface, CircleShape)
                .padding(AppTheme.Space.xs))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RatingSummaryCard(
    identity: PlayerIdentity,
    summary: Best50Summary,
    onOpenPlayer: () -> Unit,
    onOpenSync: () -> Unit,
    onManageProfiles: () -> Unit,
    onSync: () -> Unit,
    onChooseProfile: () -> Unit,
    onTotal: (() -> Unit)?,
    onB35: (() -> Unit)?,
    onB15: (() -> Unit)?
) {
    val store = LocalDataStore.current
    val hasFailure = store.lastSyncFailure?.identityId == identity.id
    val action: @Composable () -> Unit = {
        val title = store.ratingSyncTitle
        if (title != null) {
            AppInlineButton(
                title = title,
                icon = Icons.Rounded.Sync,
                isLoading = store.isSyncingRecords,
                enabled = store.canSyncRating,
                modifier = Modifier.semantics { if (store.isSyncingRecords) stateDescription = "正在同步" },
                widthReference = title,
                onClick = onSync
            )
        } else {
            AppInlineButton(title = "绑定账号", icon = Icons.Rounded.Link, onClick = onOpenSync)
        }
    }
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Let a long status use the entire line without giving the button its own row.
                val scale = LocalDensity.current.fontScale
                val besideName = shouldStackHeader(scale) || maxWidth < 300.dp * scale ||
                    hasFailure || identity.needsLXNSReauthForWrite
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                    val multiple = store.identities.size > 1
                    RatingProfileButton(identity, multiple, if (multiple) onChooseProfile else onOpenPlayer)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                        if (besideName) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                Box(Modifier.weight(1f)) { ProfileButton(identity, onOpenPlayer) }
                                action()
                            }
                        } else {
                            ProfileButton(identity, onOpenPlayer)
                        }
                        FlowRow(
                            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                        ) {
                            SyncHealthLine(identity, store.credentialStoreLoadFailed, store.isSyncingRecords, hasFailure,
                                onOpenIdentity = onOpenSync, onOpenAccounts = onManageProfiles,
                                onRetry = onSync.takeIf { hasFailure && identity.hasAnyChannel },
                                showsProgress = false)
                            if (store.serverRegion != MaimaiConstants.ServerRegion.CN) {
                                Text(
                                    text = "按${store.serverRegion.shortName}规则换算",
                                    style = AppTheme.AppTypography.caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (!besideName) action()
                }
            }
            RatingScoreSummary(summary, onB35 = onB35, onB15 = onB15, onTotal = onTotal)
        }
    }
}

/** The name always opens the active archive, even when the avatar can switch profiles. */
@Composable
private fun ProfileButton(identity: PlayerIdentity, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "查看 ${identity.primaryDisplayName} 的玩家详情" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(
            text = identity.primaryDisplayName,
            style = AppTheme.AppTypography.cardTitle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(AppTheme.Space.l)
        )
    }
}

@Composable
private fun AddProfileCard(onAdd: () -> Unit) {
    AppCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = AppTheme.Space.s),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(AppTheme.accent.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PersonAdd,
                    contentDescription = null,
                    tint = AppTheme.accentText,
                    modifier = Modifier.size(28.dp)
                )
            }
            Text(
                text = "添加成绩档案",
                style = AppTheme.AppTypography.cardTitle,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "绑定成绩档案后即可查看 Rating 与 Best 50",
                style = AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            AppPrimaryButton(title = "添加档案", onClick = onAdd)
        }
    }
}

// MARK: - Rating Summary

/** The summary reads the cached lists. Each destination owns one full-height tap target. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RatingScoreSummary(
    summary: Best50Summary, onB35: (() -> Unit)?, onB15: (() -> Unit)?,
    onTotal: (() -> Unit)? = null
) {
    val scored = summary.b35.isNotEmpty() || summary.b15.isNotEmpty()
    val value = if (scored) summary.totalRating.toString() else "—"
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
        Box(
            Modifier.align(Alignment.CenterVertically).heightIn(min = AppTheme.controlHitSize)
                .then(if (onTotal == null) Modifier else
                    Modifier.clickable(role = Role.Button, onClickLabel = "查看 B50 榜单", onClick = onTotal))
                .clearAndSetSemantics { contentDescription = if (scored) "总 Rating $value" else "总 Rating 待同步" },
            contentAlignment = Alignment.CenterStart
        ) {
            AppAutoShrinkText(
                text = value, style = AppTheme.AppTypography.ratingHero, color = MaterialTheme.colorScheme.onSurface,
                minScale = 0.65f
            )
        }
        // The groups keep to the trailing edge, including when they wrap below the total.
        Row(Modifier.weight(1f).align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.l, Alignment.End)) {
            AppDenseFontScale {
                SummaryGroup("B35", summary.b35Rating, scored, onB35)
                SummaryGroup("B15", summary.b15Rating, scored, onB15)
            }
        }
    }
}

@Composable
private fun SummaryGroup(title: String, subtotal: Int, scored: Boolean, onTap: (() -> Unit)?) {
    val value = if (scored) subtotal.toString() else "—"
    val action = onTap?.let { Modifier.clickable(role = Role.Button, onClickLabel = "查看 $title 成绩", onClick = it) }
        ?: Modifier
    val target = AppTheme.controlHitSize
    Column(
        Modifier.widthIn(min = target).heightIn(min = target)
            .then(action).clearAndSetSemantics { contentDescription = if (scored) "$title，$value 分" else "$title，待同步" },
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
    ) {
        Text(title, style = AppTheme.AppTypography.captionBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = AppTheme.AppTypography.rowMetric, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun RatingProfileSheet(
    current: PlayerIdentity, players: List<PlayerIdentity>, canSwitch: Boolean,
    onClose: () -> Unit, onManage: () -> Unit, onSwitch: (PlayerIdentity) -> Unit
) {
    AppBottomSheet(
        title = "切换档案",
        onClose = onClose,
        trailing = {
            TextButton(onClick = onManage) {
                Text(RatingShortcut.PROFILE.title, style = AppTheme.AppTypography.rowTitle, color = AppTheme.accentText)
            }
        }
    ) {
        AppCard {
            AppInsetGroup {
                players.forEachIndexed { index, player ->
                    if (index > 0) AppInsetDivider()
                    val active = current.id == player.id
                    val enabled = active || canSwitch
                    AppInsetRowLayout(
                        modifier = Modifier.alpha(if (enabled) 1f else 0.5f).semantics {
                            selected = active
                            if (!enabled) disabled()
                        },
                        leading = { PlayerAvatarView(player, Modifier.clearAndSetSemantics {}) },
                        trailing = {
                            if (active) Icon(Icons.Rounded.Check, null, tint = AppTheme.accentText)
                        },
                        onClick = if (!enabled) null else ({ if (active) onClose() else onSwitch(player) })
                    ) {
                        Text(player.primaryDisplayName, style = AppTheme.AppTypography.rowTitle,
                            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
