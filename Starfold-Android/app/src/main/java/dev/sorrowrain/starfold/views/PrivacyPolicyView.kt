package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetToggleRow
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme

internal object TelemetryNotice {
    const val title = "隐私与统计"
    const val scope = "获取公告和更新时，仅附带应用版本、系统类型与主版本，以及日、周、月活跃标记。不含设备标识、账号、成绩或日志。"
    const val prompt = "愿意参与匿名统计，帮助我们了解各版本的使用人数吗？\n\n$scope\n\n可随时在「关于与隐私」中更改。"
}

@Composable
fun PrivacyPolicyScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current
    AppPageBackground {
        Scaffold(topBar = { AppTopBar(title = TelemetryNotice.title, onBack = onBack) }, containerColor = Color.Transparent) { padding ->
            Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m), verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
                AppSectionCard(title = "匿名使用统计") {
                    AppInsetGroup {
                        AppInsetToggleRow(title = "参与匿名版本与活跃统计", checked = store.enableAnonymousTelemetry, onCheckedChange = store::setAnonymousTelemetryEnabled)
                    }
                    Text("可随时在这里开启或关闭统计。开启后，${TelemetryNotice.scope}",
                        style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AppSectionCard(title = "隐私说明") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                        PrivacyPolicyBlock("本地数据与凭据", "同步时，本机会按档案保存成绩、游玩次数、玩家资料、游戏内设置和历次变化，具体以各来源返回的内容为准。解绑后保留档案，删除档案会清除这些记录。收藏、推分偏好和区服由本机共用。账号凭据由系统安全存储单独保护。")
                        AppInsetDivider()
                        PrivacyPolicyBlock("公开曲库与图片", "曲库、拟合定数和图片优先从 Starfold Edge 下载。服务异常时，设备可能直接访问落雪、水鱼、GitHub、Zetaraku 或 DXRating 等原始来源。首次使用可选择下载曲库和曲绘缩略图，之后会自动更新。浏览时也会按需加载图片，可能使用移动数据。")
                        AppInsetDivider()
                        PrivacyPolicyBlock("个人成绩", "设备直接从已绑定的查分器或对应区服的官方接口获取成绩。向查分器回传成绩时，只发送目标平台所需的成绩数据。应用不会自动上传档案做云备份。")
                        AppInsetDivider()
                        PrivacyPolicyBlock("主动问题反馈", "提交时会向 Cloudflare 边缘服务发送反馈内容、你填写的联系方式、平台、应用版本和系统主版本。同步日志和崩溃摘要默认关闭，可分别勾选并在发送前预览脱敏内容。反馈按 90 天保留策略清理，与上方统计开关无关。")
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyPolicyBlock(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
        Text(title, style = AppTheme.AppTypography.rowTitle, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() })
        Text(description, style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
