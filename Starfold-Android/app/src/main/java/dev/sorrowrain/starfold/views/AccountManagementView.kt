package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.sorrowrain.starfold.models.RatingShortcut
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import dev.sorrowrain.starfold.components.ProfileSelectionPill
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
fun AccountManagementScreen(
    onBack: () -> Unit,
    onOpenPlayerArchive: (String) -> Unit
) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()
    val scope = rememberCoroutineScope()

    var showAddSheet by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    val isMultiProfile = store.identities.size > 1

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(title = RatingShortcut.PROFILE.title, onBack = onBack)
            },
            containerColor = androidx.compose.ui.graphics.Color.Transparent
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    if (store.credentialStoreLoadFailed) {
                        AppCard(
                            padding = AppTheme.cardPadding
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                            ) {
                                androidx.compose.foundation.layout.Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    Text(
                                        text = "安全存储读取受限",
                                        style = AppTheme.AppTypography.songTitle,
                                        color = AppTheme.warningText,
                                        modifier = Modifier.weight(1f)
                                    )
                                    AppInlineButton(
                                        title = "重置档案",
                                        tint = AppTheme.destructive,
                                        enabled = !store.isSyncingRecords,
                                        onClick = { showResetConfirm = true }
                                    )
                                }
                                Text(
                                    text = "暂时无法读取全部档案或凭据，已锁定修改操作。请解锁设备并重新回到应用重试。仍无法恢复时可重置档案。",
                                    style = AppTheme.AppTypography.caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    AppCard {
                        if (store.identities.isEmpty()) {
                            Text(
                                text = "还没有成绩档案，点击下方按钮添加",
                                style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            AppInsetGroup {
                                store.identities.forEachIndexed { idx, identity ->
                                    if (idx > 0) {
                                        AppInsetDivider()
                                    }
                                    val isCurrent = isMultiProfile && (identity.id == store.activeIdentityId)

                                    AppInsetRow(
                                        title = identity.primaryDisplayName,
                                        showsChevron = true,
                                        modifier = Modifier.semantics {
                                            if (isCurrent) {
                                                selected = true
                                            }
                                        },
                                        onClick = { onOpenPlayerArchive(identity.id) },
                                        trailing = if (isMultiProfile) {
                                            {
                                                ProfileSelectionPill(
                                                    isCurrent = isCurrent,
                                                    name = identity.primaryDisplayName,
                                                    enabled = !store.isSyncingRecords
                                                ) {
                                                    store.switchIdentity(identity.id)
                                                    toastState.show("已切换至 ${identity.primaryDisplayName}")
                                                }
                                            }
                                        } else null
                                    )
                                }
                            }
                        }
                    }

                    AppPrimaryButton(
                        title = "添加档案",
                        icon = Icons.Rounded.AddCircle,
                        enabled = !store.isSyncingRecords && !store.credentialStoreLoadFailed,
                        onClick = { showAddSheet = true }
                    )
                }

                StatusToastHost(
                    toastState = toastState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    if (showAddSheet) {
        AddIdentitySheet(
            onDismiss = { showAddSheet = false },
            onCompleted = { msg -> toastState.show(msg, durationMs = 2000L) }
        )
    }

    if (showResetConfirm) {
        AppConfirmDialog(
            title = "重置安全存储档案",
            message = "将清空所有成绩档案、游戏资料、同步历史和绑定凭据。收藏与应用设置会保留。此操作无法撤销。",
            confirmText = "重置档案",
            isDestructive = true,
            onConfirm = {
                showResetConfirm = false
                scope.launch {
                    val reset = store.resetCredentialStoreAfterLoadFailure()
                    toastState.show(if (reset) "已重置档案存储，请重新绑定账号" else "重置未完成，请解锁设备后重试", durationMs = 2200L)
                }
            },
            onDismiss = { showResetConfirm = false }
        )
    }
}
