package dev.sorrowrain.starfold.views

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.R
import dev.sorrowrain.starfold.bridges.PhotoPreviewDialog
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppErrorDialog
import dev.sorrowrain.starfold.components.AppIconTile
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppNoticeBanner
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.components.lazySectionItemCount
import dev.sorrowrain.starfold.components.AppTabRootBackground
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.DifficultyLevelBadge
import dev.sorrowrain.starfold.components.SongCoverBadgeView
import dev.sorrowrain.starfold.components.SongCoverSize
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.SyncHealthLine
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.bestRatingStatistics
import dev.sorrowrain.starfold.services.Best50Renderer
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.recordSyncFailureMessage
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RatingToolsScreen(
    isCurrentDestination: () -> Boolean,
    onNavigateVersionCheck: () -> Unit,
    onNavigateLevelCheck: () -> Unit,
    onNavigateCalculator: () -> Unit,
    onNavigateCourseCheck: () -> Unit,
    onNavigateScoreRecommend: () -> Unit,
    onNavigateAccountManagement: () -> Unit,
    onNavigateIdentityDetail: (String) -> Unit,
    onNavigatePlayerArchive: (String) -> Unit,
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
    val (completed, total) = store.b50RenderProgress
    val b50ProgressText = "$completed/$total"
    var isPullRefreshing by remember { mutableStateOf(false) }
    val summary = store.best50Summary
    val hasRecords = summary.b35.isNotEmpty() || summary.b15.isNotEmpty()
    val listState = rememberLazyListState()
    val announcement = store.syncAnnouncement
    // The announcement lives in the stable profile slot. The next item contains tools.
    val b35Index = 2
    val b15Index = b35Index + lazySectionItemCount(summary.b35.size, columns = 2)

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

    fun generateBest50Image(forceRefresh: Boolean) {
        if (store.isRenderingB50) return
        val epoch = ++b50PresentationEpoch
        scope.launch {
            try {
                val outcome = store.renderBest50(forceRefresh) ?: return@launch
                if (epoch != b50PresentationEpoch || !isCurrentDestination() || showAddSheet ||
                    store.availableAppUpdate != null || (forceRefresh && b50Preview == null)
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
                if (epoch == b50PresentationEpoch && isCurrentDestination()) {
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

    AppTabRootBackground {
        Scaffold(
            topBar = { AppTopBar(title = "Rating 与查分", showsTabRootBackground = true) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                PullToRefreshBox(
                    isRefreshing = isPullRefreshing,
                    onRefresh = {
                        if (store.activeIdentity != null && !isPullRefreshing) {
                            isPullRefreshing = true
                            scope.launch {
                                try {
                                    syncRecords()
                                } finally {
                                    isPullRefreshing = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            horizontal = AppTheme.pagePadding,
                            vertical = AppTheme.Space.m
                        )
                    ) {
                        item(key = "profile") {
                            Column(
                                modifier = Modifier.padding(bottom = AppTheme.cardSpacing),
                                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                            ) {
                                announcement?.let {
                                    AppNoticeBanner(it) { store.dismissAnnouncement(it) }
                                }
                                val identity = store.activeIdentity
                                if (identity != null) {
                                    RatingSummaryCard(
                                        identity = identity,
                                        summary = summary,
                                        onOpenProfile = { onNavigatePlayerArchive(identity.id) },
                                        onManageIdentity = { onNavigateIdentityDetail(identity.id) },
                                        onManageProfiles = onNavigateAccountManagement,
                                        onSync = { scope.launch { syncRecords() } },
                                        onB35 = if (summary.b35.isEmpty()) null else ({ scope.launch { listState.animateScrollToItem(b35Index) } }),
                                        onB15 = if (summary.b15.isEmpty()) null else ({
                                            scope.launch { listState.animateScrollToItem(b15Index) }
                                        })
                                    )
                                } else if (store.credentialStoreLoadFailed) {
                                    AppCard {
                                        SyncHealthLine(null, credentialLoadFailed = true, isSyncing = store.isSyncingRecords,
                                            hasSyncFailure = false, onOpenAccounts = onNavigateAccountManagement, showsProgress = false)
                                    }
                                } else if (!store.isLoadingLocalData) {
                                    AddProfileCard(onAdd = { showAddSheet = true })
                                }
                            }
                        }
                        item(key = "tools") {
                            AppCard(
                                modifier = Modifier.padding(bottom = AppTheme.cardSpacing),
                                padding = AppTheme.Space.l
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.l)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                        RatingToolTile(
                                            title = if (store.isRenderingB50) "取消 $b50ProgressText" else "生成 B50",
                                            drawableRes = R.drawable.tool_icon_b50,
                                            modifier = Modifier.weight(1f),
                                            isLoading = store.isRenderingB50,
                                            enabled = hasRecords || store.isRenderingB50,
                                            disabledHint = "同步成绩后可生成 Best 50 图片",
                                            onClick = {
                                                if (store.isRenderingB50) cancelBest50Render()
                                                else generateBest50Image(forceRefresh = false)
                                            }
                                        )
                                        RatingToolTile(
                                            title = "Ra 计算器",
                                            drawableRes = R.drawable.tool_icon_calculator,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateCalculator
                                        )
                                        RatingToolTile(
                                            title = "推分规划",
                                            drawableRes = R.drawable.tool_icon_plan,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateScoreRecommend
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                        RatingToolTile(
                                            title = "牌子进度",
                                            drawableRes = R.drawable.tool_icon_plate,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateVersionCheck
                                        )
                                        RatingToolTile(
                                            title = "等级进度",
                                            drawableRes = R.drawable.tool_icon_level,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateLevelCheck
                                        )
                                        RatingToolTile(
                                            title = "段位认定",
                                            drawableRes = R.drawable.tool_icon_course,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateCourseCheck
                                        )
                                    }
                                }
                            }
                        }
                        val identity = store.activeIdentity
                        if (!hasRecords && (store.isLoadingLocalData || store.isRestoringCachedRecords)) {
                            item(key = "loading") { AppLoadingState(message = "正在读取成绩…") }
                        } else if (identity != null) {
                            if (!hasRecords) {
                                item(key = "empty") {
                                    AppEmptyState(
                                        icon = Icons.Rounded.Inbox,
                                        title = "暂无成绩数据",
                                        description = if (identity.hasAnyChannel) "同步数据源以获取最新成绩" else "绑定数据源后即可查看成绩",
                                        action = {
                                            if (identity.hasAnyChannel) {
                                                AppPrimaryButton(title = "立即同步", isLoading = store.isSyncingRecords,
                                                    onClick = { scope.launch { syncRecords() } })
                                            } else {
                                                AppPrimaryButton(title = "绑定账号", onClick = { onNavigateIdentityDetail(identity.id) })
                                            }
                                        }
                                    )
                                }
                            } else {
                                bestSection("旧版本 B35", summary.b35, store.songsById, onOpenSong,
                                    hasNextSection = summary.b15.isNotEmpty())
                                bestSection("现行版本 B15", summary.b15, store.songsById, onOpenSong)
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
        val missing = result.missingCoverCount
        val rendering = store.isRenderingB50
        val regenerate = { generateBest50Image(forceRefresh = true) }
        PhotoPreviewDialog(
            title = "Best 50 预览",
            bitmap = result.image,
            onDismiss = {
                ++b50PresentationEpoch
                b50Preview = null
            },
            onRegenerate = if (missing > 0) null else regenerate,
            renderProgress = b50ProgressText.takeIf { rendering },
            onCancelRender = ::cancelBest50Render,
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
                            onClick = if (rendering) ::cancelBest50Render else regenerate
                        )
                    }
                }
            } else null,
            onSavedToast = { toastState.show(it) },
            onError = {
                syncAlertTitle = "提示"
                syncErrorMessage = it
            }
        )
    }
    AppErrorDialog(title = syncAlertTitle, message = syncErrorMessage, onDismiss = { syncErrorMessage = null })
}

// MARK: - Profile

@Composable
private fun RatingSummaryCard(
    identity: PlayerIdentity,
    summary: Best50Summary,
    onOpenProfile: () -> Unit,
    onManageIdentity: () -> Unit,
    onManageProfiles: () -> Unit,
    onSync: () -> Unit,
    onB35: (() -> Unit)?,
    onB15: (() -> Unit)?
) {
    val store = LocalDataStore.current
    val hasRecords = summary.b35.isNotEmpty() || summary.b15.isNotEmpty()
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    ProfileButton(identity, onOpenProfile)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        val hasFailure = store.lastSyncFailure?.identityId == identity.id
                        Box(Modifier.weight(1f, fill = false)) {
                            SyncHealthLine(identity, store.credentialStoreLoadFailed, store.isSyncingRecords, hasFailure,
                                onOpenIdentity = onManageIdentity, onOpenAccounts = onManageProfiles,
                                onRetry = onSync.takeIf { hasFailure && identity.hasAnyChannel },
                                showsProgress = false)
                        }
                        if (store.serverRegion != MaimaiConstants.ServerRegion.CN) {
                            Text(
                                text = "按${store.serverRegion.shortName}规则换算",
                                style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                if (identity.hasAnyChannel) {
                    AppInlineButton(
                        title = "同步成绩",
                        isLoading = store.isSyncingRecords,
                        enabled = !store.isLoadingLocalData && !store.isRestoringCachedRecords,
                        onClick = onSync
                    )
                } else {
                    AppInlineButton(title = "绑定账号", onClick = onManageIdentity)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
            ) {
                Text(
                    text = if (hasRecords) summary.totalRating.toString() else "—",
                    style = AppTheme.AppTypography.ratingHero,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.weight(1f))
                Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                    SummaryRow("B35", if (hasRecords) summary.b35Rating.toString() else "—", onB35)
                    SummaryRow("B15", if (hasRecords) summary.b15Rating.toString() else "—", onB15)
                }
            }
        }
    }
}

/** Always opens the active profile; switching and managing profiles live in Settings. */
@Composable
private fun ProfileButton(identity: PlayerIdentity, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "查看 ${identity.primaryDisplayName} 玩家档案" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(
            text = identity.primaryDisplayName,
            style = AppTheme.AppTypography.cardTitle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun SummaryRow(title: String, value: String, onTap: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(onTap?.let {
                Modifier.clickable(role = Role.Button, onClickLabel = "查看 $title 成绩", onClick = it)
            } ?: Modifier.semantics(mergeDescendants = true) {})
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, modifier = Modifier.alignByBaseline(), style = AppTheme.AppTypography.captionMono,
            color = if (onTap == null) MaterialTheme.colorScheme.onSurfaceVariant else AppTheme.accentText)
        Text(value, modifier = Modifier.alignByBaseline().padding(start = AppTheme.Space.m),
            style = AppTheme.AppTypography.rowMetric, color = MaterialTheme.colorScheme.onSurface)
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

// MARK: - Tools & Best Records

@Composable
private fun RatingToolTile(
    title: String,
    drawableRes: Int,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    disabledHint: String? = null,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(AppTheme.Radius.inset)
    Column(
        modifier = modifier
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .then(if (!enabled && disabledHint != null) Modifier.semantics { contentDescription = "$title，$disabledHint" } else Modifier)
            .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (isLoading) {
            Box(modifier = Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = AppTheme.accentText,
                    strokeWidth = 2.dp
                )
            }
        } else {
            AppIconTile(drawableRes = drawableRes, size = 42.dp)
        }
        Text(
            text = title,
            style = AppTheme.AppTypography.captionBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

private fun LazyListScope.bestSection(
    title: String,
    records: List<ProberRecord>,
    songsById: Map<Int, SongData>,
    onOpenSong: (String, Int?) -> Unit,
    hasNextSection: Boolean = false
) {
    val statistics = bestRatingStatistics(records) ?: return
    lazySectionCard(
        sectionKey = title,
        title = title,
        items = records,
        columns = 2,
        subtitle = String.format(Locale.US, "最低 %d · 平均 %.1f", statistics.first, statistics.second),
        padding = AppTheme.compactCardPadding,
        rowSpacing = AppTheme.Space.xl,
        spaceAfter = if (hasNextSection) AppTheme.cardSpacing else 0.dp
    ) { row ->
        AppDenseFontScale {
            Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.l)) {
                row.forEach { record ->
                    val song = songsById[record.songId]
                    BestRecordCell(
                        record = record,
                        song = song,
                        modifier = Modifier.weight(1f),
                        onClick = if (song != null) {
                            { onOpenSong(song.id, record.levelIndex) }
                        } else {
                            null
                        }
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BestRecordCell(
    record: ProberRecord,
    song: SongData?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?
) {
    val achievementText = String.format(Locale.US, "%.4f%%", record.achievements)
    val constantText = String.format(Locale.US, "%.1f", record.ds)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(AppTheme.Radius.tile))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .clearAndSetSemantics {
                contentDescription = "${record.title}，${record.difficulty.shortName}，定数 $constantText，达成率 $achievementText，Rating ${record.computedRating}"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        SongCoverBadgeView(
            song = song,
            size = SongCoverSize.Compact,
            borderColor = record.difficulty.boardDarkColor
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = record.title,
                style = AppTheme.AppTypography.cellTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // Optical spacing agreed for the compact three-line record cell.
            Text(
                text = achievementText,
                style = AppTheme.AppTypography.cellMetric,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(top = 3.dp)
            )
            Row(
                modifier = Modifier.padding(top = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                DifficultyLevelBadge(difficulty = record.difficulty, text = constantText)
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = record.computedRating.toString(),
                    style = AppTheme.AppTypography.captionMetaBold,
                    color = AppTheme.accentText
                )
            }
        }
    }
}
