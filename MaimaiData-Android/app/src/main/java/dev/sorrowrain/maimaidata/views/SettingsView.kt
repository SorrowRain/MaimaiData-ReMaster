package dev.sorrowrain.maimaidata.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.BuildConfig
import dev.sorrowrain.maimaidata.R
import dev.sorrowrain.maimaidata.bridges.ExternalLinkLauncher
import dev.sorrowrain.maimaidata.components.copyOnLongPress
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppConfirmDialog
import dev.sorrowrain.maimaidata.components.AppErrorDialog
import dev.sorrowrain.maimaidata.components.AppExternalLinkRow
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppInsetRow
import dev.sorrowrain.maimaidata.components.AppInsetRowLayout
import dev.sorrowrain.maimaidata.components.AppInsetStyle
import dev.sorrowrain.maimaidata.components.AppInsetToggleRow
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppGroupedSection
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSheetHeader
import dev.sorrowrain.maimaidata.components.AppTabRootBackground
import dev.sorrowrain.maimaidata.components.AppTextArea
import dev.sorrowrain.maimaidata.components.AppTextField
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.FilterCapsuleChip
import dev.sorrowrain.maimaidata.components.PlayerAvatarView
import dev.sorrowrain.maimaidata.components.RegionMenu
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.SyncHealthLine
import dev.sorrowrain.maimaidata.components.ToastState
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.services.CoverImageManager
import dev.sorrowrain.maimaidata.services.CrashReportStore
import dev.sorrowrain.maimaidata.services.EdgeServiceConfig
import dev.sorrowrain.maimaidata.services.FeedbackCategory
import dev.sorrowrain.maimaidata.services.FeedbackService
import dev.sorrowrain.maimaidata.services.FeedbackServiceException
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.services.SyncDiagnostics
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppSurfaceLevel
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalSurfaceLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    onNavigateAccounts: () -> Unit,
    onNavigateCatalogData: () -> Unit,
    onNavigatePreferences: () -> Unit,
    onNavigateHelp: () -> Unit,
    onNavigateAbout: () -> Unit
) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()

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
                            AppInsetRow(title = "曲库与数据", drawableRes = R.drawable.settings_icon_catalog, showsChevron = true,
                                onClick = onNavigateCatalogData, trailing = { SettingsRowValue(store.serverRegion.shortName) })
                            AppInsetDivider()
                            AppInsetRow(title = "搜索与别名", drawableRes = R.drawable.settings_icon_search, showsChevron = true,
                                onClick = onNavigatePreferences)
                        }
                    }
                    AppCard {
                        AppInsetGroup {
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
    val context = LocalContext.current
    val toastState = rememberToastState()
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var isClearingCache by remember { mutableStateOf(false) }
    var cacheReadRevision by remember { mutableIntStateOf(0) }
    var confirmClearCache by rememberSaveable { mutableStateOf(false) }
    val formattedCacheSize = remember(context, cacheBytes) {
        cacheBytes?.let { Formatter.formatFileSize(context, it) } ?: "计算中…"
    }

    LaunchedEffect(context) {
        val revision = cacheReadRevision
        val bytes = withContext(Dispatchers.IO) { CoverImageManager.cacheSizeBytes(context) }
        if (!isClearingCache && cacheReadRevision == revision) cacheBytes = bytes
    }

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
                                    actionScope.launch { store.syncAllCatalogsAndRules(force = true) }
                                })
                            })
                            AppInsetDivider()
                            AppInsetRow(title = "水鱼拟合定数", subtitle = "用于详情页与难度参考", trailing = {
                                AppInlineButton(title = "刷新", isLoading = store.isSyncingStats, onClick = {
                                    actionScope.launch { store.refreshChartStatsIfStale(force = true) }
                                })
                            })
                        }
                    }
                    AppCard {
                        AppInsetGroup {
                            AppInsetRow(title = "曲绘缓存", subtitle = "当前占用 $formattedCacheSize", monospacedSubtitle = true, trailing = {
                                AppInlineButton(title = "清除", tint = AppTheme.destructive, isLoading = isClearingCache,
                                    onClick = { confirmClearCache = true })
                            })
                        }
                    }
                }
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    SettingsNotices(toastState)

    if (confirmClearCache) {
        AppConfirmDialog(
            title = "清除曲绘缓存？",
            message = "已下载的曲绘将被移除，之后浏览时会重新下载。成绩与收藏不会受影响。",
            confirmText = "清除",
            isDestructive = true,
            onDismiss = { confirmClearCache = false },
            onConfirm = {
                confirmClearCache = false
                isClearingCache = true
                cacheReadRevision += 1
                actionScope.launch {
                    try {
                        cacheBytes = withContext(Dispatchers.IO) {
                            CoverImageManager.clearCache(context)
                            SyncDiagnostics.record(operation = "action", message = "清除封面磁盘缓存")
                            CoverImageManager.cacheSizeBytes(context)
                        }
                        toastState.show("封面缓存已清除")
                    } finally {
                        isClearingCache = false
                    }
                }
            }
        )
    }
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
                                AppInsetRow(title = "发送反馈", subtitle = "提交问题或建议，可附带脱敏日志",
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
                                onClick = { ExternalLinkLauncher.open(context, "https://github.com/SorrowRain/MaimaiData-ReMaster/issues") })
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

@Composable
fun PreferencesSettingsScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "搜索与别名",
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
                AppCard {
                    AppInsetGroup {
                        AppInsetToggleRow(
                            title = "曲目详情页显示别名",
                            checked = store.enableShowAlias,
                            onCheckedChange = { store.enableShowAlias = it }
                        )
                        AppInsetDivider()
                        AppInsetToggleRow(
                            title = "搜索时匹配曲目别名",
                            checked = store.enableAliasSearch,
                            onCheckedChange = { store.enableAliasSearch = it }
                        )
                        AppInsetDivider()
                        AppInsetToggleRow(
                            title = "搜索时匹配曲师与谱师名称",
                            checked = store.enableCharterSearch,
                            onCheckedChange = { store.enableCharterSearch = it }
                        )
                    }
                }
            }
        }
    }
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
    val iconShape = RoundedCornerShape(AppTheme.Radius.card)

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
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_foreground_art),
                                contentDescription = "Re:MaiData",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(iconShape)
                                    .border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                        shape = iconShape
                                    )
                            )

                            Text(
                                text = "Re:MaiData",
                                style = AppTheme.AppTypography.heroTitle,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            AppCapsuleLabel(
                                text = versionText,
                                style = CapsuleStyle.Count
                            )

                            Text(
                                text = "舞萌 DX 多区服曲库检索与成绩查询工具",
                                style = AppTheme.AppTypography.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }

                    AppGroupedSection(title = "版本") {
                        AppInsetGroup {
                            val release = store.knownAppUpdate
                            AppInsetRow(title = "应用更新",
                                subtitle = release?.let { "发现新版本 ${it.displayVersion}" } ?: "当前版本 $versionText",
                                trailing = {
                                    if (release != null) {
                                        AppInlineButton(title = "查看", onClick = { store.availableAppUpdate = release })
                                    } else {
                                        AppInlineButton(title = "检查", isLoading = store.isCheckingAppUpdate, onClick = {
                                            actionScope.launch { store.checkAppUpdateIfNeeded(manual = true) }
                                        })
                                    }
                                })
                            AppInsetDivider()
                            AppExternalLinkRow(title = "版本发布与下载", subtitle = "GitHub Releases", monospacedSubtitle = true,
                                onClick = { openExternalUrl("https://github.com/SorrowRain/MaimaiData-ReMaster/releases") })
                        }
                    }

                    AppCard {
                        AppInsetGroup {
                            AppInsetRow(title = "隐私与统计", subtitle = "了解数据用途与匿名统计", showsChevron = true,
                                onClick = onNavigatePrivacyPolicy, trailing = { SettingsRowValue(if (store.enableAnonymousTelemetry) "已开启" else "已关闭") })
                        }
                    }

                    AppGroupedSection(title = "开源与致谢") {
                        AppInsetGroup {
                            AppExternalLinkRow(title = "GitHub 开源仓库", subtitle = "github.com/SorrowRain/MaimaiData-ReMaster",
                                monospacedSubtitle = true, onClick = { openExternalUrl("https://github.com/SorrowRain/MaimaiData-ReMaster") })
                            AppInsetDivider()
                            AppExternalLinkRow(title = "开源协议", value = "Apache-2.0",
                                onClick = { openExternalUrl("https://github.com/SorrowRain/MaimaiData-ReMaster/blob/main/LICENSE") })
                            AppInsetDivider()
                            AppExternalLinkRow(title = "开发者", value = "SorrowRain",
                                onClick = { openExternalUrl("https://github.com/SorrowRain") })
                            AppInsetDivider()
                            AppInsetRow(title = "致谢与参考", showsChevron = true, onClick = onNavigateAcknowledgments)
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
fun FeedbackSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()
    val diagnostics = remember { FeedbackService.sanitizeDiagnosticsForUpload(SyncDiagnostics.exportText()) }
    val crashSummary = remember { FeedbackService.sanitizeDiagnosticsForUpload(CrashReportStore.loadSummary(context)) }
    val hasAttachments = diagnostics.isNotBlank() || crashSummary.isNotBlank()
    var category by rememberSaveable { mutableStateOf(FeedbackCategory.BUG) }
    var message by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var attach by rememberSaveable { mutableStateOf(hasAttachments) }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var receiptId by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedReceipt by rememberSaveable { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val preview = remember(attach, diagnostics, crashSummary) {
        FeedbackService.buildAttachmentPreview(diagnostics.takeIf { attach }, crashSummary.takeIf { attach })
    }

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
            ?.setPrimaryClip(ClipData.newPlainText("诊断日志", value))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        toastState.show("已复制诊断日志")
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !(isSubmitting && it == SheetValue.Hidden) }
    )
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
                    title = "提交问题反馈",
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
                            AppSectionCard(title = "反馈类型") {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                ) {
                                    FeedbackCategory.entries.forEach { item ->
                                        FilterCapsuleChip(
                                            title = item.title,
                                            isSelected = category == item,
                                            onClick = { category = item }
                                        )
                                    }
                                }
                            }
                            AppSectionCard(title = "问题描述") {
                                AppTextArea(message, { message = it }, "请描述遇到的问题或建议")
                            }
                            AppSectionCard(title = "联系方式") {
                                AppTextField(contact, { contact = it }, "QQ / 邮箱（可选，便于跟进）")
                            }
                            AppSectionCard(title = "诊断附件") {
                                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                                    AppInsetGroup {
                                        AppInsetToggleRow(
                                            title = "附带脱敏诊断日志",
                                            checked = attach,
                                            onCheckedChange = { enabled ->
                                                attach = enabled
                                                if (!enabled) showPreview = false
                                            },
                                            enabled = hasAttachments
                                        )
                                        AppInsetDivider()
                                        AppInsetRow(title = "复制同步诊断日志", subtitle = "仅复制脱敏后的同步日志",
                                            modifier = if (diagnostics.isBlank()) Modifier else Modifier.copyOnLongPress("诊断日志") { copyLog(diagnostics) },
                                            trailing = {
                                                AppInlineButton(title = "复制", icon = Icons.Rounded.ContentCopy, onClick = {
                                                    if (diagnostics.isBlank()) {
                                                        toastState.show("暂无同步日志")
                                                    } else {
                                                        copyLog(diagnostics)
                                                    }
                                                })
                                        })
                                        if (hasAttachments) {
                                            AppInsetDivider()
                                            AppInsetRow(
                                                title = "查看日志内容",
                                                modifier = Modifier.alpha(if (attach) 1f else 0.45f),
                                                onClick = if (attach) ({ showPreview = !showPreview }) else null,
                                                trailing = {
                                                    Icon(
                                                        imageVector = if (showPreview) {
                                                            Icons.Rounded.ExpandMore
                                                        } else {
                                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight
                                                        },
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            )
                                        }
                                    }
                                    if (!hasAttachments) {
                                        Text(
                                            text = "暂无可附带的诊断日志",
                                            style = AppTheme.AppTypography.caption,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            // Offsets the plain inset group's bottom trim.
                                            modifier = Modifier.fillMaxWidth().padding(top = AppTheme.itemSpacing)
                                        )
                                    }
                                    if (showPreview && attach && preview.isNotEmpty()) {
                                        AppInsetGroup(
                                            modifier = Modifier.padding(top = if (hasAttachments) AppTheme.itemSpacing else 0.dp),
                                            style = AppInsetStyle.Filled,
                                            padding = AppTheme.Space.m
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(max = 180.dp)
                                                    .verticalScroll(rememberScrollState())
                                            ) {
                                                Text(preview, fontFamily = FontFamily.Monospace, style = AppTheme.AppTypography.caption,
                                                    modifier = Modifier.fillMaxWidth().copyOnLongPress("诊断日志") { copyLog(preview) })
                                            }
                                        }
                                    }
                                }
                            }
                            AppPrimaryButton(
                                title = "提交反馈",
                                isLoading = isSubmitting,
                                enabled = !isSubmitting && message.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        isSubmitting = true
                                        try {
                                            receiptId = FeedbackService.submit(
                                                context, category, message, contact,
                                                diagnostics.takeIf { attach }, crashSummary.takeIf { attach }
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
                    }
                    StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }
    AppErrorDialog(title = "提交失败", message = errorMessage, onDismiss = { errorMessage = null })
}
