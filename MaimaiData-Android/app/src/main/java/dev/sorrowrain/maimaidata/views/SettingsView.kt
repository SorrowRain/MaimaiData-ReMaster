package dev.sorrowrain.maimaidata.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppErrorDialog
import dev.sorrowrain.maimaidata.components.AppExternalLinkRow
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppInsetRow
import dev.sorrowrain.maimaidata.components.AppInsetToggleRow
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSheetHeader
import dev.sorrowrain.maimaidata.components.AppTextArea
import dev.sorrowrain.maimaidata.components.AppTextField
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.FilterCapsuleChip
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.appInsetRowHighlight
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.models.MaimaiConstants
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    onNavigateAccounts: () -> Unit,
    onNavigateRegion: () -> Unit,
    onNavigatePreferences: () -> Unit,
    onNavigateDataStorage: () -> Unit,
    onNavigateAbout: () -> Unit,
    onNavigateFeedbackCommunity: () -> Unit,
    onNavigatePrivacyPolicy: () -> Unit
) {
    val store = LocalDataStore.current
    val toastState = rememberToastState()
    val activeProfileSummary = store.activeIdentity?.primaryDisplayName ?: "未添加"
    val shortVersionText = "v${BuildConfig.VERSION_NAME}"

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(title = "设置与数据")
            },
            containerColor = Color.Transparent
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
                    // 1. 账号与区服
                    AppSectionCard(title = "账号与区服") {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "成绩档案",
                                showsChevron = true,
                                onClick = onNavigateAccounts,
                                trailing = {
                                    Text(
                                        text = activeProfileSummary,
                                        style = AppTheme.AppTypography.body,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                            AppInsetDivider()
                            AppInsetRow(
                                title = "游戏区服",
                                showsChevron = true,
                                onClick = onNavigateRegion,
                                trailing = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                                    ) {
                                        if (store.isSyncingSongs &&
                                            store.serverRegion != MaimaiConstants.ServerRegion.CN
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = AppTheme.accentText
                                            )
                                        }
                                        Text(
                                            text = store.serverRegion.shortName,
                                            style = AppTheme.AppTypography.body,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            )
                        }
                    }

                    // 2. 偏好与数据
                    AppSectionCard(title = "偏好与数据") {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "检索与显示",
                                showsChevron = true,
                                onClick = onNavigatePreferences
                            )
                            AppInsetDivider()
                            AppInsetRow(
                                title = "数据与缓存",
                                showsChevron = true,
                                onClick = onNavigateDataStorage,
                                trailing = if (store.isSyncingSongs || store.isSyncingStats) {
                                    {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = AppTheme.accentText
                                        )
                                    }
                                } else {
                                    null
                                }
                            )
                            AppInsetDivider()
                            AppInsetRow(title = "隐私与统计", showsChevron = true, onClick = onNavigatePrivacyPolicy,
                                trailing = { Text(if (store.enableAnonymousTelemetry) "已开启" else "已关闭", style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant) })
                        }
                    }

                    AppSectionCard(title = "支持与关于") {
                        AppInsetGroup {
                            AppInsetRow(title = "反馈与交流", showsChevron = true, onClick = onNavigateFeedbackCommunity)
                            AppInsetDivider()
                            AppInsetRow(title = "关于 Re:MaiData", showsChevron = true, onClick = onNavigateAbout,
                                trailing = { Text("v${BuildConfig.VERSION_NAME}", style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant) })
                        }
                    }
                }

                StatusToastHost(
                    toastState = toastState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

}

@Composable
fun ServerRegionSettingsScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val regions = MaimaiConstants.ServerRegion.entries

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "游戏区服",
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
                AppSectionCard(title = "曲库区服") {
                    AppInsetGroup {
                        regions.forEachIndexed { idx, region ->
                            if (idx > 0) {
                                AppInsetDivider()
                            }
                            val isSelected = store.serverRegion == region
                            AppInsetRow(
                                title = region.displayName,
                                modifier = Modifier.appInsetRowHighlight(isSelected),
                                onClick = {
                                    if (!isSelected) {
                                        scope.launch {
                                            store.switchServerRegion(region)
                                        }
                                    }
                                },
                                trailing = {
                                    if (store.isSyncingSongs &&
                                        isSelected &&
                                        region != MaimaiConstants.ServerRegion.CN
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = AppTheme.accentText
                                        )
                                    } else if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已选中",
                                            tint = AppTheme.accentText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PreferencesSettingsScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "检索与显示",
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
                AppSectionCard(title = "曲库与搜索") {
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
                            title = "搜索时匹配谱师名称",
                            checked = store.enableCharterSearch,
                            onCheckedChange = { store.enableCharterSearch = it }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DataAndStorageSettingsScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toastState = rememberToastState()

    var cacheBytes by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(context) {
        cacheBytes = withContext(Dispatchers.IO) {
            CoverImageManager.cacheSizeBytes(context)
        }
    }

    LaunchedEffect(store.catalogSyncToast) {
        val notice = store.catalogSyncToast ?: return@LaunchedEffect
        toastState.show(notice, durationMs = 2000L)
        store.catalogSyncToast = null
    }

    val formattedCacheSize = remember(context, cacheBytes) {
        cacheBytes?.let { Formatter.formatFileSize(context, it) } ?: "计算中..."
    }

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "数据与缓存",
                    onBack = onBack
                )
            },
            containerColor = Color.Transparent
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
                    AppSectionCard(title = "曲库数据更新") {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "曲库与规则",
                                subtitle = store.lastCatalogSyncText,
                                trailing = {
                                    AppInlineButton(
                                        title = "检查更新",
                                        icon = Icons.Rounded.CloudDownload,
                                        isLoading = store.isSyncingSongs,
                                        onClick = {
                                            scope.launch {
                                                store.syncAllCatalogsAndRules(force = true)
                                            }
                                        }
                                    )
                                }
                            )
                            AppInsetDivider()
                            AppInsetRow(
                                title = "水鱼拟合定数",
                                subtitle = store.lastChartStatsSyncText,
                                trailing = {
                                    AppInlineButton(
                                        title = "立即刷新",
                                        icon = Icons.Rounded.Refresh,
                                        isLoading = store.isSyncingStats,
                                        onClick = {
                                            scope.launch {
                                                store.refreshChartStatsIfStale(force = true)
                                            }
                                        }
                                    )
                                }
                            )
                        }
                    }

                    AppSectionCard(title = "本地缓存") {
                        AppInsetGroup {
                            AppInsetRow(
                                title = "封面磁盘缓存",
                                subtitle = "当前占用 $formattedCacheSize",
                                monospacedSubtitle = true,
                                trailing = {
                                    AppInlineButton(
                                        title = "清除缓存",
                                        icon = Icons.Rounded.DeleteOutline,
                                        tint = AppTheme.destructive,
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    CoverImageManager.clearCache(context)
                                                    SyncDiagnostics.record(operation = "action", message = "清除封面磁盘缓存")
                                                }
                                                cacheBytes = withContext(Dispatchers.IO) {
                                                    CoverImageManager.cacheSizeBytes(context)
                                                }
                                                toastState.show("封面缓存已清除")
                                            }
                                        }
                                    )
                                }
                            )

                        }
                    }


                }

                StatusToastHost(
                    toastState = toastState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    AppErrorDialog(
        title = "同步结果",
        message = store.catalogSyncMessage,
        onDismiss = { store.catalogSyncMessage = null }
    )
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
fun FeedbackCommunityScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = LocalDataStore.current
    val toastState = rememberToastState()
    var feedbackPresented by remember { mutableStateOf(false) }
    AppPageBackground {
        Scaffold(topBar = { AppTopBar(title = "反馈与交流", onBack = onBack) }, containerColor = Color.Transparent) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m), verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
                    if (EdgeServiceConfig.builtIn().isConfigured) {
                        AppSectionCard(title = "向开发者反馈") {
                            AppInsetGroup {
                                AppInsetRow(title = "应用内反馈", subtitle = "提交问题或建议，可附带脱敏日志", showsChevron = true, onClick = { feedbackPresented = true })
                            }
                        }
                    }
                    AppSectionCard(title = "社区与公开渠道") {
                        AppInsetGroup {
                            AppInsetRow(title = "QQ 交流群", subtitle = "点按复制群号", trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s), verticalAlignment = Alignment.CenterVertically) {
                                    Text("1016143695", style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制 QQ 群号", tint = AppTheme.accentText, modifier = Modifier.size(16.dp))
                                }
                            }, onClick = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("QQ 群号", "1016143695"))
                                toastState.show("已复制 QQ 群号")
                            })
                            AppInsetDivider()
                            AppExternalLinkRow(title = "GitHub Issues", subtitle = "提交 Bug 或功能建议", onClick = { ExternalLinkLauncher.open(context, "https://github.com/SorrowRain/MaimaiData-ReMaster/issues") })
                        }
                    }
                    AppSectionCard(title = "排查工具") {
                        AppInsetGroup {
                            AppInsetRow(title = "同步诊断日志", subtitle = "已脱敏，排查问题时可复制发送", trailing = {
                                AppInlineButton(title = "复制日志", icon = Icons.Rounded.ContentCopy, onClick = {
                                    val text = store.exportSyncDiagnosticLog()
                                    if (text.isBlank()) toastState.show("暂无同步日志") else {
                                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("MaimaiData Sync Log", text))
                                        toastState.show("已复制诊断日志")
                                    }
                                })
                            })
                        }
                    }
                }
                StatusToastHost(toastState = toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    if (feedbackPresented) FeedbackSheet(onDismiss = { feedbackPresented = false })
}

@Composable
fun AboutScreen(onBack: () -> Unit, onNavigateAcknowledgments: () -> Unit) {
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toastState = rememberToastState()
    val versionText = "v${BuildConfig.VERSION_NAME}"
    val iconShape = RoundedCornerShape(AppTheme.Radius.card)

    LaunchedEffect(store.appUpdateToast) {
        val notice = store.appUpdateToast ?: return@LaunchedEffect
        toastState.show(notice, durationMs = 2200L)
        store.appUpdateToast = null
    }

    fun openExternalUrl(url: String) {
        ExternalLinkLauncher.open(context, url)
    }

    AppPageBackground {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = "关于 Re:MaiData",
                    onBack = onBack
                )
            },
            containerColor = Color.Transparent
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
                // 1. Minimalist App Identity Card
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

                AppSectionCard(title = "版本") {
                    AppInsetGroup {
                        AppInsetRow(title = "检查版本更新", trailing = {
                            AppInlineButton(title = "检查更新", icon = Icons.Rounded.Refresh,
                                isLoading = store.isCheckingAppUpdate,
                                onClick = { scope.launch { store.checkAppUpdateIfNeeded(manual = true) } })
                        })
                        AppInsetDivider()
                        AppExternalLinkRow(title = "版本发布与下载", subtitle = "GitHub Releases", monospacedSubtitle = true,
                            onClick = { openExternalUrl("https://github.com/SorrowRain/MaimaiData-ReMaster/releases") })
                    }
                }

                AppSectionCard(title = "开源与致谢") {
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

                StatusToastHost(
                    toastState = toastState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    AppErrorDialog(
        title = "版本检查",
        message = store.appUpdateMessage,
        onDismiss = { store.appUpdateMessage = null }
    )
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
                    title = "客户端形态参考",
                    items = designReferences,
                    onOpenUrl = ::openExternalUrl
                )

                AppSectionCard(title = "版权与免责声明") {
                    AppInsetGroup(padding = AppTheme.Space.m) {
                        Text(
                            text = "《maimai でらっくす》与《舞萌 DX》游戏本体及其曲绘封面、版本标识、评级贴图等相关美术与音乐素材版权均归 SEGA 及华立科技（Wahlap）所有。本应用为非商用开源工具，仅作玩家个人谱面查询与算分辅助使用。",
                            style = AppTheme.AppTypography.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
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
            verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
        ) {
            items.forEach { item ->
                AppInsetGroup(
                    modifier = Modifier
                        .semantics {
                            contentDescription = "${item.name}，${item.tag}，点击在浏览器中打开"
                        }
                        .clickable(role = Role.Button) {
                            onOpenUrl(item.urlString)
                        },
                    padding = AppTheme.Space.m
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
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
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FeedbackSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = LocalDataStore.current
    val scope = rememberCoroutineScope()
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    if (receiptId != null) {
                        AppSectionCard(title = "提交成功") {
                            AppInsetGroup(padding = AppTheme.Space.m) {
                                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                    Text(
                                        text = "回执编号：$receiptId",
                                        style = AppTheme.AppTypography.body,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = "如需跟进，可在交流群中提供此回执编号",
                                        style = AppTheme.AppTypography.caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            AppPrimaryButton(title = if (copiedReceipt) "已复制回执编号" else "复制回执编号", onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("反馈回执编号", receiptId))
                                copiedReceipt = true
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
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (showPreview && attach && preview.isNotEmpty()) {
                                AppInsetGroup(padding = AppTheme.Space.m) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 180.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        SelectionContainer {
                                            Text(preview, fontFamily = FontFamily.Monospace, style = AppTheme.AppTypography.caption)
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
            }
        }
    }
    AppErrorDialog(title = "提交失败", message = errorMessage, onDismiss = { errorMessage = null })
}
