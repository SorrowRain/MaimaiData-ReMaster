package dev.sorrowrain.maimaidata.views

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.sorrowrain.maimaidata.bridges.CustomTabOAuthLauncher
import dev.sorrowrain.maimaidata.bridges.QRScannerDialog
import dev.sorrowrain.maimaidata.components.AppErrorDialog
import dev.sorrowrain.maimaidata.components.AppFieldHintStyle
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppInsetRow
import dev.sorrowrain.maimaidata.bridges.rememberQRPhotoPicker
import dev.sorrowrain.maimaidata.components.AppQRInputField
import dev.sorrowrain.maimaidata.services.CNDirectSyncEngine
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSectionHeaderStyle
import dev.sorrowrain.maimaidata.components.AppSecureField
import dev.sorrowrain.maimaidata.components.AppSheetHeader
import dev.sorrowrain.maimaidata.components.AppSheetScrollColumn
import dev.sorrowrain.maimaidata.components.AppTextField
import dev.sorrowrain.maimaidata.models.PlayerIdentity
import dev.sorrowrain.maimaidata.models.SyncChannelKind
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.services.MaimaiAPIException
import dev.sorrowrain.maimaidata.theme.AppSurfaceLevel
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalSurfaceLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private object BindingGuide {
    const val playerCode = "从微信公众号获取玩家码，有效期 10 分钟。请勿在游玩时同步。"
    const val syncModes = "首次绑定会完整同步。之后可免扫码快速同步达成率和 DX 分数。更新游玩次数、FC 和 FS 需用新玩家码。"
}

private fun Modifier.multiPageSheetSize(): Modifier =
    statusBarsPadding()
        .padding(top = AppTheme.Space.s)
        .fillMaxHeight()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddIdentitySheet(
    onDismiss: () -> Unit,
    onCompleted: (String) -> Unit = {}
) {
    val store = LocalDataStore.current
    val navController = rememberNavController()
    var isSubmitting by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !(isSubmitting && it == SheetValue.Hidden) }
    )

    val availableChannels = remember(store.isCNDirectAvailable) {
        SyncChannelKind.entries.filter {
            it != SyncChannelKind.SELF_HOSTED || store.isCNDirectAvailable
        }
    }

    val requestClose = {
        if (!isSubmitting) {
            store.cancelPendingLXNSOAuth()
            onDismiss()
        }
    }

    val forceClose = {
        store.cancelPendingLXNSOAuth()
        onDismiss()
    }

    DisposableEffect(store) {
        store.beginAppUpdatePresentationBlock()
        onDispose { store.endAppUpdatePresentationBlock() }
    }

    ModalBottomSheet(
        onDismissRequest = requestClose,
        modifier = Modifier.multiPageSheetSize(),
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            NavHost(
                navController = navController,
                startDestination = "sources",
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                composable("sources") {
                    AppSheetScrollColumn(
                        modifier = Modifier.fillMaxSize(),
                        adjustForKeyboard = false
                    ) {
                        AppSheetHeader(
                            title = "添加档案",
                            onClose = requestClose
                        )

                        AppSectionCard(
                            title = "选择成绩来源",
                            headerStyle = AppSectionHeaderStyle.SheetSubordinate
                        ) {
                            AppInsetGroup {
                                availableChannels.forEachIndexed { idx, channel ->
                                    if (idx > 0) {
                                        AppInsetDivider()
                                    }
                                    AppInsetRow(
                                        title = channel.displayName,
                                        subtitle = channel.sourceSubtitle(),
                                        icon = channel.sourceIcon(),
                                        showsChevron = true,
                                        onClick = {
                                            navController.navigate(channel.name) { launchSingleTop = true }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                SyncChannelKind.entries.forEach { channel ->
                    composable(channel.name) {
                        ChannelBindFormContent(
                            channel = channel,
                            targetIdentityId = null,
                            onBack = { navController.popBackStack() },
                            onRequestClose = requestClose,
                            onDismiss = forceClose,
                            onSubmittingChange = { isSubmitting = it },
                            onCompleted = onCompleted,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelBindSheet(
    channel: SyncChannelKind,
    targetIdentityId: String?,
    onDismiss: () -> Unit,
    onCompleted: (String) -> Unit = {}
) {
    val store = LocalDataStore.current
    var isSubmitting by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !(isSubmitting && it == SheetValue.Hidden) }
    )

    val requestClose = {
        if (!isSubmitting) {
            store.cancelPendingLXNSOAuth()
            onDismiss()
        }
    }

    val forceClose = {
        store.cancelPendingLXNSOAuth()
        onDismiss()
    }

    DisposableEffect(store) {
        store.beginAppUpdatePresentationBlock()
        onDispose { store.endAppUpdatePresentationBlock() }
    }

    ModalBottomSheet(
        onDismissRequest = requestClose,
        modifier = Modifier.multiPageSheetSize(),
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            ChannelBindFormContent(
                channel = channel,
                targetIdentityId = targetIdentityId,
                onBack = null,
                onRequestClose = requestClose,
                onDismiss = forceClose,
                onSubmittingChange = { isSubmitting = it },
                onCompleted = onCompleted,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ChannelBindFormContent(
    channel: SyncChannelKind,
    targetIdentityId: String?,
    onBack: (() -> Unit)?,
    onRequestClose: () -> Unit,
    onDismiss: () -> Unit,
    onSubmittingChange: (Boolean) -> Unit,
    onCompleted: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var remarkName by rememberSaveable { mutableStateOf("") }
    var dfUsername by rememberSaveable { mutableStateOf("") }

    // Sensitive credentials/tokens/QR contents intentionally kept in volatile `remember`
    // so Android SavedState never serializes secrets into transaction bundles.
    var qrInput by remember { mutableStateOf(PlayerQRInput()) }
    var dfPassword by remember { mutableStateOf("") }
    var dfImportToken by remember { mutableStateOf("") }
    var lxnsPersonalToken by remember { mutableStateOf("") }

    var formSubmitting by remember { mutableStateOf(false) }
    val isSubmitting = formSubmitting || (channel == SyncChannelKind.LXNS && store.completingOAuth)
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var shouldDismissAfterAlert by remember { mutableStateOf(false) }

    LaunchedEffect(isSubmitting) {
        onSubmittingChange(isSubmitting)
    }

    fun handleRecordSyncFailureAfterLogin(err: MaimaiAPIException.RecordSyncFailedAfterLogin) {
        shouldDismissAfterAlert = true
        errorMessage = err.recoveryMessage
    }

    fun handleOAuthLaunchFailure() {
        store.cancelPendingLXNSOAuth()
        errorMessage = "无法打开授权页面，请检查系统浏览器设置"
    }

    LaunchedEffect(store, channel, targetIdentityId) {
        if (channel != SyncChannelKind.LXNS) return@LaunchedEffect
        store.oauthCompletions.collect { result ->
            if (result.target != targetIdentityId?.lowercase()) return@collect
            if (result.message == null) {
                onCompleted("已绑定 ${SyncChannelKind.LXNS.displayName}")
                onDismiss()
            } else {
                shouldDismissAfterAlert = result.bound
                errorMessage = result.message
            }
        }
    }

    fun submitCNDirectBind() {
        if (isSubmitting || store.isLoadingLocalData) return
        val trimmedQR = qrInput.submittableText ?: return
        focusManager.clearFocus()
        scope.launch {
            formSubmitting = true
            try {
                store.bindSelfHosted(
                    qrContent = trimmedQR,
                    initialFullSync = true,
                    targetIdentityId = targetIdentityId
                )
                onCompleted("已绑定 ${SyncChannelKind.SELF_HOSTED.displayName}")
                onDismiss()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException.RecordSyncFailedAfterLogin) {
                handleRecordSyncFailureAfterLogin(err)
            } catch (err: MaimaiAPIException) {
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                errorMessage = err.message ?: "国服直连绑定失败"
            } finally {
                formSubmitting = false
            }
        }
    }

    fun submitLXNSPersonalToken() {
        if (isSubmitting || lxnsPersonalToken.isBlank()) return
        focusManager.clearFocus()
        scope.launch {
            formSubmitting = true
            try {
                store.bindLXNSPersonalToken(
                    rawToken = lxnsPersonalToken,
                    remarkName = remarkName,
                    targetIdentityId = targetIdentityId
                )
                onCompleted("已绑定 ${SyncChannelKind.LXNS.displayName}")
                onDismiss()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException.RecordSyncFailedAfterLogin) {
                handleRecordSyncFailureAfterLogin(err)
            } catch (err: MaimaiAPIException) {
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                errorMessage = "验证失败：${err.message ?: "网络异常"}\n请检查网络连接或个人密钥是否正确。"
            } finally {
                formSubmitting = false
            }
        }
    }

    fun submitDivingFishPassword() {
        if (isSubmitting || dfUsername.isBlank() || dfPassword.isEmpty()) return
        focusManager.clearFocus()
        scope.launch {
            formSubmitting = true
            try {
                store.bindDivingFishPassword(
                    username = dfUsername,
                    password = dfPassword,
                    targetIdentityId = targetIdentityId
                )
                onCompleted("已绑定 ${SyncChannelKind.DIVING_FISH.displayName}")
                onDismiss()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException.RecordSyncFailedAfterLogin) {
                handleRecordSyncFailureAfterLogin(err)
            } catch (err: MaimaiAPIException) {
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                errorMessage = "登录失败：${err.message ?: "网络异常"}\n请检查网络连接后重试。"
            } finally {
                formSubmitting = false
            }
        }
    }

    fun submitDivingFishImportToken() {
        if (isSubmitting || dfImportToken.isBlank()) return
        focusManager.clearFocus()
        scope.launch {
            formSubmitting = true
            try {
                store.bindDivingFishImportToken(
                    rawToken = dfImportToken,
                    targetIdentityId = targetIdentityId
                )
                onCompleted("已绑定 ${SyncChannelKind.DIVING_FISH.displayName}")
                onDismiss()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException.RecordSyncFailedAfterLogin) {
                handleRecordSyncFailureAfterLogin(err)
            } catch (err: MaimaiAPIException) {
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                errorMessage = "验证失败：${err.message ?: "网络异常"}\n请检查成绩导入密钥是否正确。"
            } finally {
                formSubmitting = false
            }
        }
    }

    ChannelBindFormPages(
        isSubmitting = isSubmitting,
        onBack = onBack,
        modifier = modifier
    ) { secondaryStep, navigateBack, openTokenForm ->
        AppSheetHeader(
            title = when {
                !secondaryStep -> "绑定${channel.displayName}"
                channel == SyncChannelKind.LXNS -> "使用个人 API 密钥"
                else -> "使用成绩导入密钥"
            },
            onClose = onRequestClose,
            onBack = navigateBack,
            enabled = !isSubmitting
        )

        when (channel) {
            SyncChannelKind.SELF_HOSTED -> {
                AppSectionCard(
                    title = "玩家二维码",
                    subtitle = BindingGuide.playerCode,
                    headerStyle = AppSectionHeaderStyle.SheetSubordinate
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                    ) {
                        QRInputRow(
                            input = qrInput,
                            enabled = !isSubmitting && !store.isLoadingLocalData,
                            onChange = { qrInput = it },
                            onDone = { submitCNDirectBind() }
                        )

                        AppPrimaryButton(
                            title = if (isSubmitting) "正在绑定并同步…" else "绑定并同步成绩",
                            icon = Icons.Rounded.QrCode2,
                            isLoading = isSubmitting,
                            enabled = !isSubmitting && !store.isLoadingLocalData && qrInput.submittableText != null,
                            onClick = { submitCNDirectBind() }
                        )

                        Text(
                            text = BindingGuide.syncModes,
                            style = AppTheme.AppTypography.bodySecondary,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            SyncChannelKind.LXNS -> {
                if (!secondaryStep) {
                    AppSectionCard(
                        title = "网页授权",
                        subtitle = "凭据仅加密保存在本机",
                        headerStyle = AppSectionHeaderStyle.SheetSubordinate
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                        ) {
                            Text(
                                text = "登录落雪网页，授权读取和上传成绩。",
                                style = AppTheme.AppTypography.bodySecondary,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            )

                            AppPrimaryButton(
                                title = if (isSubmitting) "正在授权并同步…" else "前往落雪授权",
                                icon = Icons.Rounded.VerifiedUser,
                                isLoading = isSubmitting,
                                enabled = !isSubmitting && !store.isLoadingLocalData,
                                onClick = {
                                    focusManager.clearFocus()
                                    scope.launch {
                                        formSubmitting = true
                                        try {
                                            val authorizeUrl = store.beginLXNSOAuth(targetIdentityId)
                                            if (!CustomTabOAuthLauncher.launch(context, authorizeUrl)) {
                                                handleOAuthLaunchFailure()
                                            }
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (err: MaimaiAPIException) {
                                            errorMessage = err.recoveryMessage
                                        } catch (_: Exception) {
                                            handleOAuthLaunchFailure()
                                        } finally {
                                            formSubmitting = false
                                        }
                                    }
                                }
                            )

                            AppInsetDivider()

                            AppInsetGroup {
                                AppInsetRow(
                                    title = "使用个人 API 密钥",
                                    showsChevron = true,
                                    onClick = openTokenForm
                                )
                            }
                        }
                    }
                } else {
                    AppSectionCard(
                        title = "落雪咖啡屋",
                        subtitle = "凭据仅加密保存在本机",
                        headerStyle = AppSectionHeaderStyle.SheetSubordinate
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                        ) {
                            AppSecureField(
                                value = lxnsPersonalToken,
                                onValueChange = { lxnsPersonalToken = it },
                                label = "个人 API 密钥",
                                placeholder = "在「账号详情」中生成",
                                hintStyle = AppFieldHintStyle.Guidance,
                                keyboardActions = KeyboardActions(onDone = { submitLXNSPersonalToken() })
                            )

                            AppTextField(
                                value = remarkName,
                                onValueChange = { remarkName = it },
                                label = "备注名称（选填）",
                                placeholder = "没有游戏昵称时使用",
                                hintStyle = AppFieldHintStyle.Guidance,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submitLXNSPersonalToken() })
                            )

                            AppPrimaryButton(
                                title = if (isSubmitting) "正在验证并同步…" else "验证并绑定",
                                icon = Icons.Rounded.CloudDownload,
                                isLoading = isSubmitting,
                                enabled = !isSubmitting && !store.isLoadingLocalData && lxnsPersonalToken.isNotBlank(),
                                onClick = { submitLXNSPersonalToken() }
                            )
                        }
                    }
                }
            }

            SyncChannelKind.DIVING_FISH -> {
                if (!secondaryStep) {
                    AppSectionCard(
                        title = "账号登录",
                        subtitle = "凭据仅加密保存在本机",
                        headerStyle = AppSectionHeaderStyle.SheetSubordinate
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                        ) {
                            AppTextField(
                                value = dfUsername,
                                onValueChange = { dfUsername = it },
                                label = "用户名",
                                placeholder = "输入水鱼用户名",
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next
                                )
                            )

                            AppSecureField(
                                value = dfPassword,
                                onValueChange = { dfPassword = it },
                                label = "密码",
                                placeholder = "输入水鱼密码",
                                keyboardActions = KeyboardActions(onDone = { submitDivingFishPassword() })
                            )

                            AppPrimaryButton(
                                title = if (isSubmitting) "正在登录并同步…" else "登录并绑定",
                                icon = Icons.AutoMirrored.Rounded.Login,
                                isLoading = isSubmitting,
                                enabled = !isSubmitting &&
                                    !store.isLoadingLocalData &&
                                    dfUsername.isNotBlank() &&
                                    dfPassword.isNotEmpty(),
                                onClick = { submitDivingFishPassword() }
                            )

                            AppInsetDivider()

                            AppInsetGroup {
                                AppInsetRow(
                                    title = "使用成绩导入密钥",
                                    showsChevron = true,
                                    onClick = openTokenForm
                                )
                            }
                        }
                    }
                } else {
                    AppSectionCard(
                        title = "水鱼查分器",
                        subtitle = "凭据仅加密保存在本机",
                        headerStyle = AppSectionHeaderStyle.SheetSubordinate
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                        ) {
                            AppSecureField(
                                value = dfImportToken,
                                onValueChange = { dfImportToken = it },
                                label = "成绩导入密钥",
                                placeholder = "在「编辑个人资料」中生成",
                                hintStyle = AppFieldHintStyle.Guidance,
                                keyboardActions = KeyboardActions(onDone = { submitDivingFishImportToken() })
                            )

                            Text(
                                text = "此密钥可读取和上传成绩。",
                                style = AppTheme.AppTypography.bodySecondary,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            )

                            AppPrimaryButton(
                                title = if (isSubmitting) "正在验证并同步…" else "验证并绑定",
                                icon = Icons.Rounded.CloudDownload,
                                isLoading = isSubmitting,
                                enabled = !isSubmitting && !store.isLoadingLocalData && dfImportToken.isNotBlank(),
                                onClick = { submitDivingFishImportToken() }
                            )
                        }
                    }
                }
            }
        }
    }

    AppErrorDialog(
        title = "绑定或同步提示",
        message = errorMessage,
        onDismiss = {
            errorMessage = null
            if (shouldDismissAfterAlert) {
                shouldDismissAfterAlert = false
                onDismiss()
            }
        }
    )
}

@Composable
private fun ChannelBindFormPages(
    isSubmitting: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable (secondaryStep: Boolean, navigateBack: (() -> Unit)?, openTokenForm: () -> Unit) -> Unit
) {
    val navController = rememberNavController()
    val openTokenForm = {
        if (!isSubmitting) navController.navigate("token") { launchSingleTop = true }
    }
    val backToChannel: () -> Unit = { navController.popBackStack() }
    @Composable
    fun FormPage(secondaryStep: Boolean, navigateBack: (() -> Unit)?) {
        AppSheetScrollColumn(modifier = Modifier.fillMaxSize()) {
            content(secondaryStep, navigateBack, openTokenForm)
        }
    }

    NavHost(
        navController = navController,
        startDestination = "channel",
        modifier = modifier
    ) {
        composable("channel") { FormPage(secondaryStep = false, navigateBack = onBack) }
        composable("token") { FormPage(secondaryStep = true, navigateBack = backToChannel) }
    }
    // A committed back gesture must not interrupt an in-flight binding.
    BackHandler(enabled = isSubmitting) {}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullSyncSheet(
    identity: PlayerIdentity,
    onDismiss: () -> Unit,
    onCompleted: (String) -> Unit = {}
) {
    val store = LocalDataStore.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var qrInput by remember { mutableStateOf(PlayerQRInput()) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !(isSubmitting && it == SheetValue.Hidden) }
    )

    val subtitle = if (store.identities.size > 1) {
        "将覆盖 ${identity.primaryDisplayName} 的本地成绩标记。${BindingGuide.playerCode}"
    } else {
        BindingGuide.playerCode
    }

    fun runFullSync() {
        if (isSubmitting || store.isLoadingLocalData) return
        val trimmedQR = qrInput.submittableText ?: return
        focusManager.clearFocus()
        scope.launch {
            isSubmitting = true
            try {
                store.fullSyncSelfHosted(
                    identityId = identity.id,
                    qrContent = trimmedQR,
                    writeback = false
                )
                onCompleted("完整同步完成")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: MaimaiAPIException) {
                errorMessage = err.recoveryMessage
            } catch (err: Throwable) {
                errorMessage = err.message ?: "完整同步失败"
            } finally {
                isSubmitting = false
            }
        }
    }

    DisposableEffect(store) {
        store.beginAppUpdatePresentationBlock()
        onDispose { store.endAppUpdatePresentationBlock() }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            AppSheetScrollColumn {
                AppSheetHeader(
                    title = "完整同步",
                    onClose = { if (!isSubmitting) onDismiss() },
                    enabled = !isSubmitting
                )

                AppSectionCard(
                    title = "玩家二维码",
                    subtitle = subtitle
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                    ) {
                        QRInputRow(
                            input = qrInput,
                            enabled = !isSubmitting && !store.isLoadingLocalData,
                            onChange = { qrInput = it },
                            onDone = { runFullSync() }
                        )

                        AppPrimaryButton(
                            title = if (isSubmitting) "正在完整同步…" else "开始完整同步",
                            icon = Icons.Rounded.QrCode2,
                            isLoading = isSubmitting,
                            enabled = !isSubmitting && !store.isLoadingLocalData && qrInput.submittableText != null,
                            onClick = { runFullSync() }
                        )
                    }
                }
            }
        }
    }

    AppErrorDialog(
        title = "完整同步提示",
        message = errorMessage,
        onDismiss = { errorMessage = null }
    )
}

// Never saved across processes. A scan replaces both the old text and its diagnostic.
internal class PlayerQRInput(
    val text: String = "",
    val isReading: Boolean = false,
    val errorMessage: String? = null
) {
    val submittableText: String? get() = text.trim().takeIf { !isReading && it.isNotEmpty() }

    companion object {
        // null is a read failure. Cancelling the picker never invokes this callback.
        fun scanned(codes: List<String>?): PlayerQRInput {
            if (codes == null) return PlayerQRInput(errorMessage = "无法读取图片，请重新选择或使用相机扫码")
            return try {
                PlayerQRInput(text = CNDirectSyncEngine.normalizedScannedQRCode(codes))
            } catch (e: MaimaiAPIException) {
                PlayerQRInput(errorMessage = e.recoveryMessage)
            }
        }
    }
}

@Composable
private fun QRInputRow(
    input: PlayerQRInput,
    enabled: Boolean,
    onChange: (PlayerQRInput) -> Unit,
    onDone: () -> Unit
) {
    var showScanner by remember { mutableStateOf(false) }
    val pickPhoto = rememberQRPhotoPicker(
        onSelected = { onChange(PlayerQRInput(isReading = true)) },
        onScan = { onChange(PlayerQRInput.scanned(it)) },
        onLaunchError = { onChange(PlayerQRInput(text = input.text, errorMessage = "无法打开相册，请使用相机扫码")) }
    )
    AppQRInputField(
        value = input.text,
        onValueChange = { onChange(PlayerQRInput(text = it)) },
        enabled = enabled,
        isReading = input.isReading,
        errorMessage = input.errorMessage,
        onDone = onDone,
        onScan = { showScanner = true },
        onChoosePhoto = pickPhoto
    )
    if (showScanner) {
        QRScannerDialog(
            onDismiss = { showScanner = false },
            onScan = {
                onChange(PlayerQRInput.scanned(listOf(it)))
                showScanner = false
            }
        )
    }
}

private fun SyncChannelKind.sourceIcon(): ImageVector =
    when (this) {
        SyncChannelKind.SELF_HOSTED -> Icons.Rounded.QrCode2
        SyncChannelKind.LXNS -> Icons.Rounded.PersonAdd
        SyncChannelKind.DIVING_FISH -> Icons.Rounded.BarChart
    }

private fun SyncChannelKind.sourceSubtitle(): String =
    when (this) {
        SyncChannelKind.SELF_HOSTED -> "用微信玩家码同步国服成绩"
        SyncChannelKind.LXNS -> "网页授权或使用个人 API 密钥"
        SyncChannelKind.DIVING_FISH -> "账号密码或成绩导入密钥"
    }
