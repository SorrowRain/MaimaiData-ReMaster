package dev.sorrowrain.starfold.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.models.ProjectLinks
import dev.sorrowrain.starfold.R
import dev.sorrowrain.starfold.bridges.ExternalLinkLauncher
import dev.sorrowrain.starfold.components.copyOnLongPress
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppErrorDialog
import dev.sorrowrain.starfold.components.AppIconPicker
import dev.sorrowrain.starfold.components.AppIconPreview
import dev.sorrowrain.starfold.components.AppExternalLinkRow
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppInsetRowLayout
import dev.sorrowrain.starfold.components.AppInsetStyle
import dev.sorrowrain.starfold.components.AppInsetToggleRow
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSheetHeader
import dev.sorrowrain.starfold.components.AppTabRootBackground
import dev.sorrowrain.starfold.components.AppTextArea
import dev.sorrowrain.starfold.components.AppTextField
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.CapsuleStyle
import dev.sorrowrain.starfold.components.FilterCapsuleChip
import dev.sorrowrain.starfold.components.PlayerAvatarView
import dev.sorrowrain.starfold.components.RegionMenu
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.SyncHealthLine
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ChartTagIndex
import dev.sorrowrain.starfold.services.CrashReportStore
import dev.sorrowrain.starfold.services.EdgeServiceConfig
import dev.sorrowrain.starfold.services.FeedbackCategory
import dev.sorrowrain.starfold.services.FeedbackDraft
import dev.sorrowrain.starfold.services.FeedbackService
import dev.sorrowrain.starfold.services.FeedbackServiceException
import dev.sorrowrain.starfold.services.LocalAppIconState
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.SyncDiagnostics
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppSurfaceLevel
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    onNavigateAccounts: () -> Unit,
    onNavigateCatalogData: () -> Unit,
    onNavigateHelp: () -> Unit,
    onNavigateAbout: () -> Unit
) {
    val store = LocalDataStore.current
    val appIcon = LocalAppIconState.current
    val toastState = rememberToastState()
    var showAppIcons by rememberSaveable { mutableStateOf(false) }

    AppTabRootBackground {
        Scaffold(
            topBar = { AppTopBar(title = "设置与数据", showsTabRootBackground = true) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    AppCard {
                        AppInsetGroup {
                            SettingsProfileRow(onClick = onNavigateAccounts)
                        }
                    }
                    AppCard {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "应用图标",
                                drawableRes = R.drawable.settings_icon_app,
                                showsChevron = true,
                                onClick = { showAppIcons = true }
                            )
                            AppInsetDivider()
                            AppInsetRow(title = "曲库与数据", drawableRes = R.drawable.settings_icon_catalog, showsChevron = true,
                                onClick = onNavigateCatalogData)
                            AppInsetDivider()
                            AppInsetRow(title = "支持与反馈", drawableRes = R.drawable.settings_icon_feedback, showsChevron = true,
                                onClick = onNavigateHelp)
                            AppInsetDivider()
                            val release = store.knownAppUpdate
                            AppInsetRow(title = "关于与隐私", drawableRes = R.drawable.settings_icon_about, showsChevron = true,
                                onClick = onNavigateAbout, trailing = {
                                    if (release != null) {
                                        AppCapsuleLabel(text = "发现新版本 ${release.displayVersion}", style = CapsuleStyle.Compact)
                                    } else {
                                        SettingsRowValue("v${BuildConfig.VERSION_NAME}")
                                    }
                                })
                        }
                    }
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    SettingsNotices(toastState)
    if (showAppIcons) {
        AppIconPicker(
            selection = appIcon.selection,
            changing = appIcon.changing,
            changeFailed = appIcon.changeFailed,
            onSelect = appIcon::select,
            onClearError = appIcon::clearError,
            onDismiss = { showAppIcons = false }
        )
    }
}

@Composable
private fun SettingsNotices(toastState: ToastState) {
    val store = LocalDataStore.current
    LaunchedEffect(store.catalogSyncToast) {
        val notice = store.catalogSyncToast ?: return@LaunchedEffect
        toastState.show(notice, durationMs = 2000L)
        store.catalogSyncToast = null
    }
    LaunchedEffect(store.appUpdateToast) {
        val notice = store.appUpdateToast ?: return@LaunchedEffect
        toastState.show(notice, durationMs = 2200L)
        store.appUpdateToast = null
    }
    AppErrorDialog(title = "同步结果", message = store.catalogSyncMessage, onDismiss = { store.catalogSyncMessage = null })
    AppErrorDialog(title = "版本检查", message = store.appUpdateMessage, onDismiss = { store.appUpdateMessage = null })
}

@Composable
fun CatalogDataSettingsScreen(onBack: () -> Unit, actionScope: CoroutineScope) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "曲库与数据", onBack = onBack) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    AppCard {
                        AppInsetGroup {
                            AppInsetRow(title = "当前区服", subtitle = "切换曲库与算分规则", trailing = {
                                RegionMenu(store.serverRegion) { region -> actionScope.launch { store.switchServerRegion(region) } }
                            })
                            AppInsetDivider()
                            AppInsetRow(title = "曲库数据", subtitle = store.lastCatalogSyncText ?: "包含曲目、定数与别名", trailing = {
                                AppInlineButton(title = "更新", isLoading = store.isSyncingSongs, onClick = {
                                    actionScope.launch { store.syncAllCatalogsAndRules(force = true, notifySettings = true) }
                                })
                            })
                            AppInsetDivider()
                            AppInsetRow(title = "水鱼拟合定数", subtitle = "用于详情页与难度参考", trailing = {
                                AppInlineButton(title = "刷新", isLoading = store.isSyncingStats, onClick = {
                                    actionScope.launch { store.refreshChartStatsIfStale(force = true, notifySettings = true) }
                                })
                            })
                        }
                    }
                    AppCard {
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                            AppInsetGroup {
                                AppInsetToggleRow("启用 DX分相关功能", store.dxFeaturesEnabled, { store.dxFeaturesEnabled = it })
                            }
                            Text("在工具和小组件中查看距 DX 四星、五星还差多少分。成绩变化也会计入仅 DX分提升的谱面。",
                                style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    CatalogResourcesView(actionScope, toastState)
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    SettingsNotices(toastState)
}

@Composable
fun HelpFeedbackScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val toastState = rememberToastState()
    val haptic = LocalHapticFeedback.current
    val copyQQGroupNumber = {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("QQ 群号", QQ_GROUP_NUMBER))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        toastState.show("已复制 QQ 群号")
    }
    var showFeedback by rememberSaveable { mutableStateOf(false) }

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "支持与反馈", onBack = onBack) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    AppCard {
                        AppInsetGroup {
                            if (EdgeServiceConfig.builtIn().isConfigured) {
                                AppInsetRow(title = "发送反馈", subtitle = "提交问题或建议，可选诊断附件",
                                    showsChevron = true, onClick = { showFeedback = true })
                                AppInsetDivider()
                            }
                            AppInsetRow(title = "QQ 交流群", subtitle = "点按或长按复制群号",
                                modifier = Modifier.combinedClickable(
                                    onClick = copyQQGroupNumber,
                                    onClickLabel = "复制 QQ 群号",
                                    onLongClick = copyQQGroupNumber,
                                    onLongClickLabel = "复制 QQ 群号",
                                    role = Role.Button,
                                    hapticFeedbackEnabled = false
                                ), trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s), verticalAlignment = Alignment.CenterVertically) {
                                    SettingsRowValue(QQ_GROUP_NUMBER)
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = AppTheme.accentText, modifier = Modifier.size(16.dp))
                                }
                            })
                            AppInsetDivider()
                            AppExternalLinkRow(title = "GitHub Issues", subtitle = "提交 Bug 或功能建议",
                                onClick = { ExternalLinkLauncher.open(context, ProjectLinks.ISSUES) })
                        }
                    }
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    if (showFeedback) FeedbackSheet(onDismiss = { showFeedback = false })
}

private const val QQ_GROUP_NUMBER = "1016143695"

@Composable
private fun SettingsProfileRow(onClick: () -> Unit) {
    val store = LocalDataStore.current
    val identity = store.activeIdentity
    val loadFailed = store.credentialStoreLoadFailed
    AppInsetRowLayout(showsChevron = true, onClick = onClick, leading = { PlayerAvatarView(identity) }) {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            Text(
                text = identity?.primaryDisplayName ?: if (loadFailed) "成绩档案" else "添加成绩档案",
                style = AppTheme.AppTypography.cardTitle,
                color = if (identity == null && !loadFailed) AppTheme.accentText else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (identity != null || loadFailed) {
                SyncHealthLine(identity, loadFailed, store.isSyncingRecords,
                    store.lastSyncFailure?.let { it.identityId == identity?.id } == true)
            } else {
                Text("绑定成绩档案后即可查看 Rating 与 Best 50", style = AppTheme.AppTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SettingsRowValue(value: String) {
    Text(value, style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

private data class ReferenceEntry(
    val name: String,
    val tag: String,
    val summary: String,
    val urlString: String,
    val displayHost: String
)

private val proberReferences = listOf(
    ReferenceEntry(
        name = "LXNS（落雪咖啡屋）",
        tag = "查分与国服曲库",
        summary = "提供落雪账号成绩同步接口、国服曲库与别名公共数据、官方版本牌子曲目规则以及国内高速高清曲绘 CDN 镜像服务。",
        urlString = "https://maimai.lxns.net",
        displayHost = "maimai.lxns.net"
    ),
    ReferenceEntry(
        name = "Diving-Fish（水鱼查分器）",
        tag = "查分与拟合统计",
        summary = "提供水鱼账号成绩同步接口、全服大数据拟合定数统计以及曲绘封面兜底服务。",
        urlString = "https://github.com/Diving-Fish/maimaidx-prober",
        displayHost = "diving-fish.com"
    )
)

private val multiRegionReferences = listOf(
    ReferenceEntry(
        name = "zetaraku / arcade-songs-fetch",
        tag = "多区服曲库",
        summary = "提供日服与国际服完整曲库、版本归属、区服定数覆写、外服曲绘镜像及宴会场谱面说明数据。",
        urlString = "https://github.com/zetaraku/arcade-songs-fetch",
        displayHost = "github.com/zetaraku/arcade-songs-fetch"
    ),
    ReferenceEntry(
        name = "DXRating (gekichumai)",
        tag = "ID 与新规参考",
        summary = "提供日服与国际服曲目底层数字 ID 实时映射数据，以及 CiRCLE 起实行的两代 B15 与 AP+1 新规参考。",
        urlString = "https://github.com/gekichumai/dxrating",
        displayHost = "dxrating.net"
    ),
    ReferenceEntry(
        name = "Yuri-YuzuChaN & 社区资源库",
        tag = "别名与贴图",
        summary = "提供社区共同维护的舞萌 DX 曲目中文别名库，以及各世代版本与评级贴图静态素材整理。",
        urlString = "https://github.com/Yuri-YuzuChaN/maimaiDX",
        displayHost = "github.com/Yuri-YuzuChaN/maimaiDX"
    )
)

private val circleB50References = listOf(
    ReferenceEntry(
        name = "CiRCLE B50 成绩图 — Yuri-YuzuChaN & BlueDeer233",
        tag = "竖版 B50 设计",
        summary = "竖版 CiRCLE B50 成绩图的版式与绘制代码参考上游 Yuri-YuzuChaN/maimaiDX（commit 2b2e932994a581fd7115385ba727554d8682b37e），设计出处为 Yuri-YuzuChaN & BlueDeer233。上游代码采用 MIT License（仅覆盖代码，不覆盖游戏美术素材）；底图、Logo 与评级、牌子、称号等美术素材版权归 SEGA 及华立科技所有，不属于 MIT 授权范围。",
        urlString = "https://github.com/Yuri-YuzuChaN/maimaiDX/commit/2b2e932994a581fd7115385ba727554d8682b37e",
        displayHost = "github.com/Yuri-YuzuChaN/maimaiDX"
    )
)

private val designReferences = listOf(
    ReferenceEntry(
        name = "PaperPig / MaimaiData",
        tag = "早期客户端参考",
        summary = "Android 端开源舞萌 DX 查询工具，为本项目早期提供了功能形态与部分静态贴图素材参考。",
        urlString = "https://github.com/PaperPig/MaimaiData",
        displayHost = "github.com/PaperPig/MaimaiData"
    )
)

@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onNavigateAcknowledgments: () -> Unit,
    onNavigatePrivacyPolicy: () -> Unit,
    actionScope: CoroutineScope
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val toastState = rememberToastState()
    val versionText = "v${BuildConfig.VERSION_NAME}"
    val appIcon = LocalAppIconState.current

    fun openExternalUrl(url: String) {
        ExternalLinkLauncher.open(context, url)
    }

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "关于与隐私", onBack = onBack) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    val release = store.knownAppUpdate
                    AppCard(
                        padding = AppTheme.cardPadding
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = AppTheme.Space.xs),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                        ) {
                            AppIconPreview(appIcon.selection, size = AppTheme.brandIconSize)

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                            ) {
                                Text(
                                    text = BuildConfig.APP_NAME,
                                    style = AppTheme.AppTypography.heroTitle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    Text(
                                        text = release?.let { "当前 $versionText · 发现新版本 ${it.displayVersion}" } ?: versionText,
                                        style = AppTheme.AppTypography.captionMono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    if (release != null) {
                                        AppInlineButton(
                                            title = "查看更新",
                                            isSolidActive = true,
                                            onClick = { store.availableAppUpdate = release }
                                        )
                                    } else {
                                        AppInlineButton(
                                            title = if (store.isCheckingAppUpdate) "检查中…" else "检查更新",
                                            isLoading = store.isCheckingAppUpdate,
                                            onClick = {
                                                actionScope.launch { store.checkAppUpdateIfNeeded(manual = true) }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    AppCard {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "隐私与统计",
                                showsChevron = true,
                                onClick = onNavigatePrivacyPolicy,
                                trailing = { SettingsRowValue(if (store.enableAnonymousTelemetry) "统计已开启" else "统计已关闭") }
                            )
                            AppInsetDivider()
                            AppInsetRow(title = "致谢与参考", showsChevron = true, onClick = onNavigateAcknowledgments)
                        }
                    }

                    AppCard {
                        AppInsetGroup {
                            AppExternalLinkRow(
                                title = "版本发布与下载",
                                onClick = { openExternalUrl(ProjectLinks.RELEASES) }
                            )
                            AppInsetDivider()
                            AppExternalLinkRow(
                                title = "GitHub 开源仓库",
                                onClick = { openExternalUrl(ProjectLinks.REPOSITORY) }
                            )
                            AppInsetDivider()
                            AppExternalLinkRow(
                                title = "开源协议",
                                value = "Apache-2.0",
                                onClick = { openExternalUrl(ProjectLinks.LICENSE) }
                            )
                            AppInsetDivider()
                            AppExternalLinkRow(
                                title = "开发者",
                                value = "SorrowRain",
                                onClick = { openExternalUrl("https://github.com/SorrowRain") }
                            )
                        }
                    }
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    SettingsNotices(toastState)
}

@Composable
fun AcknowledgmentsScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    fun openExternalUrl(url: String) {
        ExternalLinkLauncher.open(context, url)
    }

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "致谢与参考",
                    onBack = onBack
                )
            },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
            ) {
                ReferenceSectionCard(
                    title = "查分器与核心数据源",
                    items = proberReferences,
                    onOpenUrl = ::openExternalUrl
                )

                ReferenceSectionCard(
                    title = "多区服数据与社区生态",
                    items = multiRegionReferences,
                    onOpenUrl = ::openExternalUrl
                )

                ReferenceSectionCard(
                    title = "CiRCLE B50 成绩图",
                    items = circleB50References,
                    onOpenUrl = ::openExternalUrl
                )

                ReferenceSectionCard(
                    title = "客户端形态参考",
                    items = designReferences,
                    onOpenUrl = ::openExternalUrl
                )

                AppSectionCard(title = "版权与免责声明") {
                    Text(
                        text = "《maimai でらっくす》与《舞萌 DX》游戏本体及其曲绘封面、版本标识、评级贴图等相关美术与音乐素材版权均归 SEGA 及华立科技（Wahlap）所有。本应用为非商用开源工具，仅作玩家个人谱面查询与算分辅助使用。",
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun ReferenceSectionCard(
    title: String,
    items: List<ReferenceEntry>,
    onOpenUrl: (String) -> Unit
) {
    AppSectionCard(title = title) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
        ) {
            items.forEachIndexed { index, item ->
                if (index > 0) {
                    AppInsetDivider()
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "${item.name}，${item.tag}，点击在浏览器中打开"
                        }
                        .clickable(role = Role.Button) {
                            onOpenUrl(item.urlString)
                        },
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        Text(
                            text = item.name,
                            style = AppTheme.AppTypography.songTitle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        AppCapsuleLabel(
                            text = item.tag,
                            style = CapsuleStyle.Compact
                        )
                    }

                    Text(
                        text = item.summary,
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = AppTheme.accentText,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = item.displayHost,
                            style = AppTheme.AppTypography.captionMono,
                            color = AppTheme.accentText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FeedbackSheet(chart: ChartTagIndex.Detail? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()
    val diagnostics = remember(chart) {
        if (chart != null) null else FeedbackService.sanitizeDiagnosticsForUpload(SyncDiagnostics.exportText())
            .takeIf { it.isNotBlank() }
    }
    val crashSummary = remember(chart) {
        if (chart != null) null else FeedbackService.sanitizeDiagnosticsForUpload(CrashReportStore.loadSummary(context))
            .takeIf { it.isNotBlank() }
    }
    val hasAttachments = diagnostics != null || crashSummary != null
    var category by rememberSaveable { mutableStateOf(FeedbackCategory.BUG) }
    var message by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    // Consent applies only to the snapshot shown in this sheet, never to newly loaded logs.
    var attachDiagnostics by remember { mutableStateOf(false) }
    var attachCrashSummary by remember { mutableStateOf(false) }
    val selectedDiagnostics = if (attachDiagnostics) diagnostics else null
    val selectedCrashSummary = if (attachCrashSummary) crashSummary else null
    val draft = remember(chart, category, message, contact, selectedDiagnostics, selectedCrashSummary) {
        FeedbackDraft(chart, category, message, contact, selectedDiagnostics, selectedCrashSummary)
    }
    val canPreview = selectedDiagnostics != null || selectedCrashSummary != null
    var attachmentPreview by remember(attachDiagnostics, attachCrashSummary) { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
    var receiptId by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedReceipt by rememberSaveable { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val haptic = LocalHapticFeedback.current
    fun copyReceipt(value: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("反馈回执编号", value))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        copiedReceipt = true
        toastState.show("已复制回执编号")
    }
    fun copyLog(value: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("诊断附件", value))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        toastState.show("已复制诊断内容")
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !(isSubmitting && it == SheetValue.Hidden) }
    )
    val submitButton: @Composable () -> Unit = {
        AppPrimaryButton(
            title = "提交反馈",
            isLoading = isSubmitting,
            enabled = !isSubmitting && draft.message != null,
            onClick = {
                val body = draft.message ?: return@AppPrimaryButton
                if (isSubmitting || receiptId != null) return@AppPrimaryButton
                isSubmitting = true
                scope.launch {
                    try {
                        receiptId = FeedbackService.submit(
                            context, draft.category, body, draft.contact,
                            diagnostics = draft.diagnostics, crashSummary = draft.crashSummary
                        )
                    } catch (error: FeedbackServiceException) {
                        errorMessage = error.message
                    } finally {
                        isSubmitting = false
                    }
                }
            }
        )
    }
    val requestClose = { if (!isSubmitting) onDismiss() }
    DisposableEffect(store) {
        store.beginAppUpdatePresentationBlock()
        onDispose { store.endAppUpdatePresentationBlock() }
    }

    ModalBottomSheet(
        onDismissRequest = requestClose,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
                AppSheetHeader(
                    title = if (chart == null) "提交问题反馈" else "反馈谱面标签",
                    onClose = requestClose,
                    enabled = !isSubmitting,
                    modifier = Modifier.padding(horizontal = AppTheme.pagePadding)
                )
                AppInsetDivider()
                Box(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                    ) {
                        if (receiptId != null) {
                            AppSectionCard(title = "提交成功") {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    Text(
                                        text = "回执编号：$receiptId",
                                        style = AppTheme.AppTypography.body,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.copyOnLongPress("回执编号") { receiptId?.let(::copyReceipt) }
                                    )
                                    Text(
                                        text = "如需跟进，可在交流群中提供此回执编号",
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                AppPrimaryButton(title = if (copiedReceipt) "已复制回执编号" else "复制回执编号", onClick = {
                                    receiptId?.let(::copyReceipt)
                                })
                            }
                        } else {
                            if (chart != null) {
                                AppSectionCard(title = "当前谱面", subtitle = "请核对以下谱面和标签，提交时会一并发送。") {
                                    Text(chart.summary, style = AppTheme.AppTypography.bodySecondary,
                                        modifier = Modifier.fillMaxWidth())
                                }
                            } else AppSectionCard(title = "反馈类型") {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    FeedbackCategory.entries.forEach { item ->
                                        FilterCapsuleChip(
                                            title = item.title,
                                            isSelected = category == item,
                                            enabled = !isSubmitting,
                                            onClick = { category = item }
                                        )
                                    }
                                }
                            }
                            AppSectionCard(title = if (chart == null) "问题描述" else "问题或建议") {
                                AppTextArea(message, { message = it },
                                    if (chart == null) "请描述遇到的问题或建议" else "请说明哪些标签需要补充或调整",
                                    enabled = !isSubmitting)
                                draft.remaining?.takeIf { it <= 200 }?.let { remaining ->
                                    Text(
                                        text = if (remaining < 0) "超出 ${-remaining} 字，请精简" else "还可输入 $remaining 字",
                                        style = AppTheme.AppTypography.caption,
                                        color = if (remaining < 0) AppTheme.warningText else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.align(Alignment.End)
                                    )
                                }
                            }
                            if (chart == null) AppSectionCard(title = "联系方式") {
                                AppTextField(contact, { contact = it }, "QQ / 邮箱（可选，便于跟进）", enabled = !isSubmitting)
                            }
                            if (chart == null) AppSectionCard(
                                title = "诊断附件",
                                subtitle = if (hasAttachments) "默认不附带。提交前可预览已选的脱敏内容。" else null
                            ) {
                                if (hasAttachments) {
                                    AppInsetGroup {
                                        AppInsetToggleRow(
                                            title = if (diagnostics == null) "附带同步日志（暂无）" else "附带同步日志",
                                            checked = attachDiagnostics,
                                            onCheckedChange = { attachDiagnostics = it },
                                            enabled = !isSubmitting && diagnostics != null
                                        )
                                        AppInsetDivider()
                                        AppInsetToggleRow(
                                            title = if (crashSummary == null) "附带崩溃摘要（暂无）" else "附带崩溃摘要",
                                            checked = attachCrashSummary,
                                            onCheckedChange = { attachCrashSummary = it },
                                            enabled = !isSubmitting && crashSummary != null
                                        )
                                        if (diagnostics != null) {
                                            AppInsetDivider()
                                            AppInsetRow(
                                                title = "复制同步诊断日志",
                                                subtitle = "仅复制脱敏后的同步日志",
                                                modifier = Modifier.copyOnLongPress("同步日志") { copyLog(diagnostics) },
                                                trailing = {
                                                    AppInlineButton(title = "复制", icon = Icons.Rounded.ContentCopy) { copyLog(diagnostics) }
                                                }
                                            )
                                        }
                                        AppInsetDivider()
                                        AppInsetRow(
                                            title = if (attachmentPreview == null) "预览已选附件" else "收起附件预览",
                                            modifier = Modifier.alpha(if (canPreview) 1f else 0.45f),
                                            onClick = if (canPreview) ({
                                                attachmentPreview = if (attachmentPreview == null) {
                                                    FeedbackService.buildAttachmentPreview(selectedDiagnostics, selectedCrashSummary)
                                                } else null
                                            }) else null,
                                            trailing = {
                                                Icon(
                                                    imageVector = if (attachmentPreview == null) {
                                                        Icons.AutoMirrored.Rounded.KeyboardArrowRight
                                                    } else {
                                                        Icons.Rounded.ExpandMore
                                                    },
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        )
                                    }
                                    attachmentPreview?.let { preview ->
                                        AppInsetGroup(
                                            modifier = Modifier.padding(top = AppTheme.itemSpacing),
                                            style = AppInsetStyle.Filled,
                                            padding = AppTheme.Space.m
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(max = 180.dp)
                                                    .verticalScroll(rememberScrollState())
                                            ) {
                                                Text(preview, style = AppTheme.AppTypography.captionMono,
                                                    modifier = Modifier.fillMaxWidth().copyOnLongPress("附件预览") { copyLog(preview) })
                                            }
                                        }
                                    }
                                } else {
                                    Text(
                                        text = "暂无可附带的同步日志或崩溃摘要",
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (chart == null) submitButton()
                        }
                    }
                    StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
                }
                if (chart != null && receiptId == null) {
                    Box(Modifier.padding(horizontal = AppTheme.pagePadding).padding(bottom = AppTheme.Space.m)) {
                        submitButton()
                    }
                }
            }
        }
    }
    AppErrorDialog(title = "提交失败", message = errorMessage, onDismiss = { errorMessage = null })
}
