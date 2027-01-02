package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppErrorDialog
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppMetric
import dev.sorrowrain.starfold.components.AppMetricStrip
import dev.sorrowrain.starfold.components.AppSecondaryButton
import dev.sorrowrain.starfold.components.AppSegmentedPager
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.components.PlayerAvatarView
import dev.sorrowrain.starfold.components.ProfileSelectionPill
import dev.sorrowrain.starfold.components.AppGroupedSection
import dev.sorrowrain.starfold.components.AppTextField
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ChannelBindingStatus
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.SyncOperationKind
import dev.sorrowrain.starfold.models.SyncPlan
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.MaimaiAPIException
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun IdentityDetailScreen(
    identityId: String,
    onBack: () -> Unit,
    opensSync: Boolean = false
) {
    val normalizedId = identityId.lowercase(Locale.ROOT)
    key(normalizedId) { IdentityDetailContent(normalizedId, onBack, opensSync) }
}

@Composable
private fun IdentityDetailContent(
    normalizedId: String,
    onBack: () -> Unit,
    opensSync: Boolean
) {
    val store = LocalDataStore.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()

    val identity = store.identities.firstOrNull { it.id == normalizedId }

    var rebindChannel by remember { mutableStateOf<SyncChannelKind?>(null) }
    var showFullSyncSheet by remember { mutableStateOf(false) }
    var pendingUnbindChannel by remember { mutableStateOf<SyncChannelKind?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var alertTitle by remember { mutableStateOf("操作提示") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var b50NameDraft by remember(normalizedId) { mutableStateOf<String?>(null) }
    val latestDraft by rememberUpdatedState(b50NameDraft)

    DisposableEffect(normalizedId) {
        onDispose {
            latestDraft?.let { store.updateCustomNickname(it, normalizedId) }
        }
    }

    LaunchedEffect(identity == null) {
        if (identity == null) {
            onBack()
        }
    }

    fun runAction(failureTitle: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException) {
                alertTitle = failureTitle
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                alertTitle = failureTitle
                errorMessage = err.message ?: "操作失败，请稍后重试。"
            }
        }
    }

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = RatingShortcut.ARCHIVE.title, onBack = onBack) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (identity != null) {
                    IdentityTabs(identity, opensSync, onMakeCurrent = {
                        store.switchIdentity(identity.id)
                        toastState.show("已切换至 ${identity.primaryDisplayName}")
                    }) {
                        AppGroupedSection(title = "数据源与同步") {
                            if (!identity.hasAnyChannel) {
                                Text(
                                    text = "先在下方绑定一个账号",
                                    style = AppTheme.AppTypography.caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                AppInsetGroup {
                                    when (val plan = identity.syncPlan) {
                                        SyncPlan.CNDirectQuick -> {
                                            val quickLoading = store.isSyncing(identity.id, SyncOperationKind.QUICK_SYNC)
                                            val fullLoading = store.isSyncing(identity.id, SyncOperationKind.FULL_SYNC)
                                            AppInsetRow(
                                                title = "快速同步",
                                                subtitle = "仅更新达成率与 DX 分数",
                                                trailing = {
                                                    AppInlineButton(
                                                        title = "同步",
                                                        isLoading = quickLoading,
                                                        enabled = !store.isSyncingRecords && !store.isLoadingLocalData && store.isCNDirectAvailable,
                                                        modifier = Modifier.semantics {
                                                            contentDescription = if (quickLoading) "正在同步" else "快速同步"
                                                        },
                                                        onClick = {
                                                            runAction("同步失败") {
                                                                store.quickSyncSelfHosted(identityId = identity.id, writeback = false)
                                                                toastState.show("成绩已同步")
                                                            }
                                                        }
                                                    )
                                                }
                                            )
                                            AppInsetDivider()
                                            AppInsetRow(
                                                title = "完整同步",
                                                subtitle = "更新全量数据，需获取玩家二维码",
                                                trailing = {
                                                    AppInlineButton(
                                                        title = "同步",
                                                        isLoading = fullLoading,
                                                        enabled = !store.isSyncingRecords && !store.isLoadingLocalData && store.isCNDirectAvailable,
                                                        modifier = Modifier.semantics {
                                                            contentDescription = if (fullLoading) "正在同步" else "完整同步"
                                                        },
                                                        onClick = { showFullSyncSheet = true }
                                                    )
                                                }
                                            )
                                        }

                                        is SyncPlan.SingleProber -> when (plan.channel) {
                                            SyncChannelKind.LXNS -> {
                                                val loading = store.isSyncing(identity.id, SyncOperationKind.PULL_LXNS)
                                                AppInsetRow(
                                                    title = "同步成绩",
                                                    subtitle = "从落雪咖啡屋获取",
                                                    trailing = {
                                                        AppInlineButton(
                                                            title = "同步",
                                                            isLoading = loading,
                                                            enabled = !store.isSyncingRecords && !store.isLoadingLocalData,
                                                            modifier = Modifier.semantics {
                                                                contentDescription = if (loading) "正在同步" else "同步成绩"
                                                            },
                                                            onClick = {
                                                                runAction("同步失败") {
                                                                    store.pullFromLXNS(identityId = identity.id)
                                                                    toastState.show("成绩已同步")
                                                                }
                                                            }
                                                        )
                                                    }
                                                )
                                            }

                                            SyncChannelKind.DIVING_FISH -> {
                                                val loading = store.isSyncing(identity.id, SyncOperationKind.PULL_DIVING_FISH)
                                                AppInsetRow(
                                                    title = "同步成绩",
                                                    subtitle = "从水鱼查分器获取",
                                                    trailing = {
                                                        AppInlineButton(
                                                            title = "同步",
                                                            isLoading = loading,
                                                            enabled = !store.isSyncingRecords && !store.isLoadingLocalData,
                                                            modifier = Modifier.semantics {
                                                                contentDescription = if (loading) "正在同步" else "同步成绩"
                                                            },
                                                            onClick = {
                                                                runAction("同步失败") {
                                                                    store.pullFromDivingFish(identityId = identity.id)
                                                                    toastState.show("成绩已同步")
                                                                }
                                                            }
                                                        )
                                                    }
                                                )
                                            }

                                            SyncChannelKind.SELF_HOSTED -> Unit
                                        }

                                        SyncPlan.MergedProbers -> {
                                            val loading = store.isSyncing(identity.id, SyncOperationKind.PULL_MERGED)
                                            AppInsetRow(
                                                title = "同步成绩",
                                                subtitle = "拉取并合并落雪与水鱼的最佳成绩",
                                                trailing = {
                                                    AppInlineButton(
                                                        title = "同步",
                                                        isLoading = loading,
                                                        enabled = !store.isSyncingRecords && !store.isLoadingLocalData,
                                                        modifier = Modifier.semantics {
                                                            contentDescription = if (loading) "正在同步" else "合并同步成绩"
                                                        },
                                                        onClick = {
                                                            runAction("同步失败") {
                                                                val outcome = store.pullMergedProbers(identityId = identity.id)
                                                                if (outcome.warningMessage != null) {
                                                                    alertTitle = "部分同步成功"
                                                                    errorMessage = outcome.warningMessage
                                                                } else {
                                                                    toastState.show("成绩已同步")
                                                                }
                                                            }
                                                        }
                                                    )
                                                }
                                            )
                                        }

                                        SyncPlan.None -> Unit
                                    }

                                    if (identity.canUploadToProbers) {
                                        val uploadLoading = store.isSyncing(identity.id, SyncOperationKind.WRITEBACK)
                                        AppInsetDivider()
                                        AppInsetRow(
                                            title = "上传到查分器",
                                            subtitle = "将本地成绩同步至查分器",
                                            trailing = {
                                                AppInlineButton(
                                                    title = "上传",
                                                    tint = AppTheme.Palette.statFC,
                                                    isLoading = uploadLoading,
                                                    enabled = !store.isSyncingRecords && !store.isLoadingLocalData,
                                                    modifier = Modifier.semantics {
                                                        contentDescription = if (uploadLoading) "正在上传" else "上传到查分器"
                                                    },
                                                    onClick = {
                                                        runAction("上传失败") {
                                                            val summary = store.writebackToBoundProbers(identityId = identity.id)
                                                            when {
                                                                summary.results.isEmpty() -> toastState.show("未绑定可上传的查分器")
                                                                summary.isAllSucceeded -> toastState.show("上传成功")
                                                                else -> {
                                                                    alertTitle = if (summary.hasAnySucceeded) "部分上传失败" else "上传失败"
                                                                    errorMessage = summary.summaryText
                                                                }
                                                            }
                                                        }
                                                    }
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        AppGroupedSection(title = "账号绑定") {
                            AppInsetGroup {
                                SyncChannelKind.entries.forEachIndexed { idx, channel ->
                                    if (idx > 0) {
                                        AppInsetDivider()
                                    }
                                    ChannelBindingRow(
                                        channel = channel,
                                        identity = identity,
                                        cnDirectAvailable = store.isCNDirectAvailable,
                                        controlsDisabled = store.isSyncingRecords || store.credentialStoreLoadFailed,
                                        onBind = { rebindChannel = channel },
                                        onRequestUnbind = { pendingUnbindChannel = channel }
                                    )
                                }
                            }
                        }

                        AppGroupedSection(title = "B50 图片玩家名称") {
                            AppTextField(
                                value = b50NameDraft ?: identity.customNickname,
                                onValueChange = { if (!store.credentialStoreLoadFailed) b50NameDraft = it },
                                placeholder = identity.primaryDisplayName,
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !store.credentialStoreLoadFailed,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        b50NameDraft?.let { store.updateCustomNickname(it, identity.id) }
                                        focusManager.clearFocus()
                                    }
                                )
                            )
                        }

                        AppSecondaryButton(
                            title = "移除此档案",
                            tint = AppTheme.destructive,
                            enabled = !store.isSyncingRecords && !store.credentialStoreLoadFailed,
                            onClick = { showDeleteConfirm = true }
                        )
                    }
                }

                StatusToastHost(
                    toastState = toastState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    rebindChannel?.let { channel ->
        ChannelBindSheet(
            channel = channel,
            targetIdentityId = normalizedId,
            onDismiss = { rebindChannel = null },
            onCompleted = { msg -> toastState.show(msg, durationMs = 2000L) }
        )
    }

    if (showFullSyncSheet && identity != null) {
        FullSyncSheet(
            identity = identity,
            onDismiss = { showFullSyncSheet = false },
            onCompleted = { msg ->
                showFullSyncSheet = false
                toastState.show(msg, durationMs = 2200L)
            }
        )
    }

    pendingUnbindChannel?.let { channel ->
        val message = if (channel == SyncChannelKind.SELF_HOSTED) {
            "解除后，本地缓存成绩会保留；再次绑定需要重新获取微信玩家二维码。"
        } else {
            "确定要解除此档案的 ${channel.displayName} 绑定吗？本地缓存成绩会保留。"
        }
        AppConfirmDialog(
            title = "解除 ${channel.displayName} 绑定",
            message = message,
            confirmText = "解除绑定",
            isDestructive = true,
            onConfirm = {
                pendingUnbindChannel = null
                val target = identity ?: return@AppConfirmDialog
                runAction("解除绑定失败") {
                    store.unbindChannel(channel, target.id)
                    toastState.show("已解绑 ${channel.displayName}")
                }
            },
            onDismiss = { pendingUnbindChannel = null }
        )
    }

    if (showDeleteConfirm && identity != null) {
        AppConfirmDialog(
            title = "移除此档案",
            message = "确定要移除玩家档案「${identity.primaryDisplayName}」、游戏资料、成绩、同步历史和绑定凭据吗？",
            confirmText = "移除",
            isDestructive = true,
            onConfirm = {
                showDeleteConfirm = false
                runAction("移除档案失败") { store.removeIdentity(identity.id) }
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }

    AppErrorDialog(
        title = alertTitle,
        message = errorMessage,
        onDismiss = { errorMessage = null }
    )
}

private enum class IdentityTab(val title: String) { PROFILE("资料"), SYNC("同步") }

@Composable
private fun IdentityTabs(
    player: PlayerIdentity, opensSync: Boolean, onMakeCurrent: () -> Unit, syncContent: @Composable () -> Unit
) {
    val store = LocalDataStore.current
    val focusManager = LocalFocusManager.current
    var selected by rememberSaveable(player.id, opensSync) {
        mutableIntStateOf(if (opensSync) IdentityTab.SYNC.ordinal else IdentityTab.PROFILE.ordinal)
    }
    val profileScroll = rememberScrollState()
    val syncScroll = rememberScrollState()

    CompositionLocalProvider(LocalCatalogRegion provides MaimaiConstants.ServerRegion.CN) {
        PlayerArchiveSource(player) { archive, placeholder ->
            Column(
                modifier = Modifier.fillMaxSize().padding(top = AppTheme.Space.m),
                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = AppTheme.pagePadding)) {
                    ArchivePlayerHeader(player, archive) {
                        if (store.identities.size > 1) {
                            ProfileSelectionPill(
                                isCurrent = store.activeIdentityId == player.id,
                                name = player.primaryDisplayName,
                                enabled = !store.isSyncingRecords,
                                onSelect = onMakeCurrent
                            )
                        }
                    }
                }
                AppSegmentedPager(
                    pages = IdentityTab.entries, selectedIndex = selected,
                    onSelect = { page ->
                        if (page == IdentityTab.PROFILE.ordinal) focusManager.clearFocus()
                        selected = page
                    },
                    title = { it.title }, horizontalPadding = AppTheme.pagePadding,
                    modifier = Modifier.weight(1f)
                ) { tab ->
                    val profile = tab == IdentityTab.PROFILE
                    Column(
                        modifier = Modifier.fillMaxSize()
                            .then(if (profile) Modifier else Modifier.imePadding())
                            .verticalScroll(if (profile) profileScroll else syncScroll)
                            .padding(bottom = AppTheme.Space.m),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                    ) {
                        if (profile) {
                            if (archive != null) ArchiveProfileDetails(player, archive) else placeholder()
                        } else {
                            syncContent()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelBindingRow(
    channel: SyncChannelKind,
    identity: PlayerIdentity,
    cnDirectAvailable: Boolean,
    controlsDisabled: Boolean,
    onBind: () -> Unit,
    onRequestUnbind: () -> Unit
) {
    val status = identity.bindingStatus(channel, cnDirectAvailable)
    val subtitle = when (status) {
        ChannelBindingStatus.UNAVAILABLE -> "此版本暂不可用"
        ChannelBindingStatus.UNBOUND -> "未绑定"
        ChannelBindingStatus.BOUND -> "已绑定"
        ChannelBindingStatus.NEEDS_REAUTH -> "仅读取权限，无法上传"
    }

    AppInsetRow(
        title = channel.displayName,
        subtitle = subtitle,
        trailing = {
            when (status) {
                ChannelBindingStatus.UNAVAILABLE -> Unit
                ChannelBindingStatus.UNBOUND -> {
                    AppInlineButton(
                        title = "绑定",
                        enabled = !controlsDisabled,
                        modifier = Modifier.semantics {
                            contentDescription = "绑定 ${channel.displayName}"
                        },
                        onClick = onBind
                    )
                }

                ChannelBindingStatus.BOUND -> {
                    AppInlineButton(
                        title = "解绑",
                        tint = AppTheme.destructive,
                        enabled = !controlsDisabled,
                        modifier = Modifier.semantics {
                            contentDescription = "解绑 ${channel.displayName}"
                        },
                        onClick = onRequestUnbind
                    )
                }

                ChannelBindingStatus.NEEDS_REAUTH -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        AppInlineButton(
                            title = "重新授权",
                            tint = AppTheme.warningText,
                            enabled = !controlsDisabled,
                            modifier = Modifier.semantics {
                                contentDescription = "重新授权 ${channel.displayName}"
                            },
                            onClick = onBind
                        )
                        AppInlineButton(
                            title = "解绑",
                            tint = AppTheme.destructive,
                            enabled = !controlsDisabled,
                            modifier = Modifier.semantics {
                                contentDescription = "解绑 ${channel.displayName}"
                            },
                            onClick = onRequestUnbind
                        )
                    }
                }
            }
        }
    )
}

/** One fixed identity card serves both tabs. A missing reading is distinct from an observed zero. */
@Composable
private fun ArchivePlayerHeader(player: PlayerIdentity, archive: PlayerArchiveSnapshot?, accessory: @Composable () -> Unit) {
    val songs = archive?.currentSongs?.toString()
    val charts = archive?.currentCharts?.toString()
    val plays = archive?.profile?.playCount?.toString()
    AppCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
            ) {
                PlayerAvatarView(player)
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                    Text(player.primaryDisplayName, style = AppTheme.AppTypography.cardTitle,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(player.lastSyncText() ?: "尚未同步", style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                accessory()
            }
            AppDenseFontScale {
                AppMetricStrip(
                    metrics = listOf(
                        AppMetric("收录曲目", songs ?: "—"),
                        AppMetric("收录谱面", charts ?: "—"),
                        AppMetric("游玩次数", plays ?: "—")
                    ),
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "收录曲目 ${songs ?: "暂无数据"}，收录谱面 ${charts ?: "暂无数据"}，游玩次数 ${plays ?: "暂无数据"}"
                    }
                )
            }
        }
    }
}
