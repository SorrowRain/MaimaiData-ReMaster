package dev.sorrowrain.maimaidata.views

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.R
import dev.sorrowrain.maimaidata.bridges.PhotoPreviewDialog
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppErrorDialog
import dev.sorrowrain.maimaidata.components.AppIconTile
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppNoticeBanner
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.DifficultyLevelBadge
import dev.sorrowrain.maimaidata.components.SongCoverBadgeView
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.PlayerIdentity
import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.models.bestRatingStatistics
import dev.sorrowrain.maimaidata.services.Best50Renderer
import dev.sorrowrain.maimaidata.services.Best50Summary
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.services.MaimaiAPIException
import dev.sorrowrain.maimaidata.theme.AppDenseFontScale
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalIsDarkTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RatingToolsScreen(
    onNavigateVersionCheck: () -> Unit,
    onNavigateLevelCheck: () -> Unit,
    onNavigateCalculator: () -> Unit,
    onNavigateCourseCheck: () -> Unit,
    onNavigateScoreRecommend: () -> Unit,
    onNavigateAccountManagement: () -> Unit,
    onNavigateIdentityDetail: (String) -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()
    var syncAlertTitle by remember { mutableStateOf("同步失败") }
    var syncErrorMessage by remember { mutableStateOf<String?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var isRenderingB50 by remember { mutableStateOf(false) }
    var b50PreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isPullRefreshing by remember { mutableStateOf(false) }
    val summary = store.best50Summary

    suspend fun syncRecords(showToastOnSuccess: Boolean = true) {
        try {
            val outcome = store.syncActiveIdentityDefault()
            if (outcome.warningMessage != null) {
                syncAlertTitle = "部分同步成功"
                syncErrorMessage = outcome.warningMessage
            } else if (showToastOnSuccess) {
                toastState.show("成绩已同步")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: MaimaiAPIException.SyncInProgress) {
            return
        } catch (error: MaimaiAPIException.BackendError) {
            if (error.errorCode != "SYNC_IN_PROGRESS") {
                syncAlertTitle = "同步失败"
                syncErrorMessage = error.recoveryMessage
            }
        } catch (error: MaimaiAPIException) {
            syncAlertTitle = "同步失败"
            syncErrorMessage = error.recoveryMessage
        } catch (error: Throwable) {
            syncAlertTitle = "同步失败"
            syncErrorMessage = error.message ?: "同步失败，请稍后重试。"
        }
    }

    LaunchedEffect(store.isLoadingLocalData, store.isRestoringCachedRecords, store.activeIdentityId) {
        if (!store.isLoadingLocalData &&
            !store.isRestoringCachedRecords &&
            store.records.isEmpty() &&
            store.activeIdentity?.hasAnyChannel == true
        ) {
            syncRecords(showToastOnSuccess = false)
        }
    }

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "Rating 与查分") },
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
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            horizontal = AppTheme.pagePadding,
                            vertical = AppTheme.Space.m
                        ),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                    ) {
                        store.syncAnnouncement?.let { announcement ->
                            item(key = "announcement") {
                                AppNoticeBanner(announcement) { store.dismissAnnouncement(announcement) }
                            }
                        }
                        item(key = "profile") {
                            val identity = store.activeIdentity
                            if (identity != null) {
                                RatingSummaryCard(
                                    identity = identity,
                                    summary = summary,
                                    onOpenProfile = {
                                        if (store.identities.size == 1) {
                                            onNavigateIdentityDetail(identity.id)
                                        } else {
                                            onNavigateAccountManagement()
                                        }
                                    },
                                    onSync = { scope.launch { syncRecords() } },
                                    onBind = { onNavigateIdentityDetail(identity.id) }
                                )
                            } else {
                                AddProfileCard(onAdd = { showAddSheet = true })
                            }
                        }
                        item(key = "tools") {
                            AppCard(padding = AppTheme.Space.m) {
                                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                        RatingToolTile(
                                            title = "生成 B50",
                                            drawableRes = R.drawable.tool_icon_b50,
                                            tint = AppTheme.accent,
                                            modifier = Modifier.weight(1f),
                                            isLoading = isRenderingB50,
                                            onClick = {
                                                isRenderingB50 = true
                                                scope.launch {
                                                    try {
                                                        // Freeze render inputs (mirrors iOS generateBest50Image).
                                                        val frozenDecoration = store.activeIdentity?.resolvedDecoration
                                                            ?: dev.sorrowrain.maimaidata.models.PlayerDecoration()
                                                        val frozenIdentityId = store.activeIdentityId
                                                        val rendered = Best50Renderer.render(
                                                            context = context,
                                                            playerName = store.activeB50PlayerName,
                                                            songsById = store.songsById,
                                                            b35 = summary.b35,
                                                            b15 = summary.b15,
                                                            region = store.serverRegion,
                                                            decoration = frozenDecoration
                                                        )
                                                        if (rendered != null) {
                                                            // The render may have fetched trophy metadata into the
                                                            // persistent cache; backfill it onto the frozen archive's
                                                            // binding (only when its trophy id is unchanged).
                                                            val trophyId = frozenDecoration.positiveTrophyId
                                                            if (frozenIdentityId != null && trophyId != null) {
                                                                dev.sorrowrain.maimaidata.services.TrophyMetadataCache.shared(context)
                                                                    .metadata(trophyId)?.let { metadata ->
                                                                        store.backfillTrophyMetadata(
                                                                            identityId = frozenIdentityId,
                                                                            trophyId = trophyId,
                                                                            name = metadata.name,
                                                                            color = metadata.color
                                                                        )
                                                                    }
                                                            }
                                                            b50PreviewBitmap = rendered
                                                        } else {
                                                            syncAlertTitle = "提示"
                                                            syncErrorMessage = "无法生成 Best50 图片，请先拉取成绩"
                                                        }
                                                    } catch (error: CancellationException) {
                                                        throw error
                                                    } catch (error: Throwable) {
                                                        syncAlertTitle = "提示"
                                                        syncErrorMessage = "生成 Best50 图片失败：${error.message ?: "未知错误"}"
                                                    } finally {
                                                        isRenderingB50 = false
                                                    }
                                                }
                                            }
                                        )
                                        RatingToolTile(
                                            title = "Ra 计算器",
                                            drawableRes = R.drawable.tool_icon_calculator,
                                            tint = AppTheme.Palette.ratingBlue,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateCalculator
                                        )
                                        RatingToolTile(
                                            title = "推分规划",
                                            drawableRes = R.drawable.tool_icon_plan,
                                            tint = AppTheme.Palette.noteSlide,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateScoreRecommend
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                        RatingToolTile(
                                            title = "牌子进度",
                                            drawableRes = R.drawable.tool_icon_plate,
                                            tint = AppTheme.Palette.ratingPurple,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateVersionCheck
                                        )
                                        RatingToolTile(
                                            title = "等级进度",
                                            drawableRes = R.drawable.tool_icon_level,
                                            tint = AppTheme.Palette.ratingOrange,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateLevelCheck
                                        )
                                        RatingToolTile(
                                            title = "段位认定",
                                            drawableRes = R.drawable.tool_icon_course,
                                            tint = AppTheme.Palette.noteBreak,
                                            modifier = Modifier.weight(1f),
                                            onClick = onNavigateCourseCheck
                                        )
                                    }
                                }
                            }
                        }
                        if (store.activeIdentity != null) {
                            if (summary.b35.isEmpty() && summary.b15.isEmpty()) {
                                item(key = "empty") {
                                    AppEmptyState(
                                        icon = Icons.Rounded.Inbox,
                                        title = "暂无成绩数据",
                                        description = "下拉刷新获取最新成绩"
                                    )
                                }
                            } else {
                                bestSection("旧版本 B35", summary.b35, store.songsById, onOpenSong)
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
            onCompleted = { toastState.show(it, durationMs = 2000L) },
            onWarningMessage = {
                syncAlertTitle = "提示"
                syncErrorMessage = it
            }
        )
    }
    b50PreviewBitmap?.let { bitmap ->
        PhotoPreviewDialog(
            title = "Best 50 预览",
            bitmap = bitmap,
            onDismiss = { b50PreviewBitmap = null },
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
    onSync: () -> Unit,
    onBind: () -> Unit
) {
    val store = LocalDataStore.current
    val hasRecords = summary.b35.isNotEmpty() || summary.b15.isNotEmpty()
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Row(
                        modifier = Modifier.clickable(onClick = onOpenProfile),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        Text(
                            text = store.displayPlayerName,
                            style = AppTheme.AppTypography.cardTitle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = identity.lastSyncText() ?: "尚未同步",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (identity.hasAnyChannel) {
                    AppInlineButton(
                        title = "同步成绩",
                        isLoading = store.isSyncingRecords,
                        enabled = !store.isLoadingLocalData,
                        onClick = onSync
                    )
                } else {
                    AppInlineButton(title = "绑定账号", onClick = onBind)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                    if (store.serverRegion != MaimaiConstants.ServerRegion.CN) {
                        AppCapsuleLabel(
                            text = "按${store.serverRegion.shortName}规则换算",
                            tint = AppTheme.warning,
                            style = CapsuleStyle.Compact
                        )
                    }
                    Text(
                        text = if (hasRecords) summary.totalRating.toString() else "—",
                        style = AppTheme.AppTypography.ratingDisplay,
                        color = if (hasRecords) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        SummaryLabel("B35")
                        SummaryLabel("B15")
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        SummaryValue(if (hasRecords) summary.b35Rating.toString() else "—")
                        SummaryValue(if (hasRecords) summary.b15Rating.toString() else "—")
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryLabel(title: String) {
    Text(
        text = title,
        style = AppTheme.AppTypography.caption,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}

@Composable
private fun SummaryValue(value: String) {
    Text(
        text = value,
        style = AppTheme.AppTypography.rowMetric,
        color = MaterialTheme.colorScheme.onSurface
    )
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
    tint: Color,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(AppTheme.Radius.inset)
    val bgColor = if (isDark) {
        AppTheme.Palette.insetDark
    } else {
        Color.Black.copy(alpha = 0.04f)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(bgColor, shape)
            .clickable(enabled = !isLoading, role = Role.Button, onClick = onClick)
            .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.Space.m),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (isLoading) {
            Box(modifier = Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = AppTheme.accentText,
                    strokeWidth = 2.dp
                )
            }
        } else {
            AppIconTile(drawableRes = drawableRes, tint = tint, size = 38.dp)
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
    onOpenSong: (String, Int?) -> Unit
) {
    val statistics = bestRatingStatistics(records) ?: return
    item(key = title) {
        AppSectionCard(
            title = title,
            subtitle = String.format(Locale.US, "最低 %d · 平均 %.1f", statistics.first, statistics.second),
            padding = AppTheme.compactCardPadding
        ) {
            AppDenseFontScale {
                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xl)) {
                    records.chunked(2).forEach { row ->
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
            sizeDp = 56.dp,
            cornerRadius = AppTheme.Radius.tile,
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
