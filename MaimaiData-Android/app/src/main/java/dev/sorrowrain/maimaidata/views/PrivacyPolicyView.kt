package dev.sorrowrain.maimaidata.views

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
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppInsetToggleRow
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme

@Composable
fun PrivacyPolicyScreen(onBack: () -> Unit) {
    val store = LocalDataStore.current
    AppPageBackground {
        Scaffold(topBar = { AppTopBar(title = "隐私与统计", onBack = onBack) }, containerColor = Color.Transparent) { padding ->
            Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m), verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
                AppSectionCard(title = "匿名使用统计") {
                    AppInsetGroup {
                        AppInsetToggleRow(title = "参与匿名版本与活跃统计", checked = store.enableAnonymousTelemetry, onCheckedChange = store::setAnonymousTelemetryEnabled)
                    }
                    Text("仅在拉取公告与更新时附带系统、App 版本及本机计算的日/周/月活跃标记，用于了解各版本大致使用人数。不含任何设备标识、账号、成绩或日志，关闭后不影响正常使用。",
                        style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AppSectionCard(title = "隐私说明") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                        PrivacyPolicyBlock("本地数据与凭据", "成绩缓存、收藏、历史记录及账号凭据均仅保存在本机（凭据经系统安全存储加密），开发者无法访问。")
                        AppInsetDivider()
                        PrivacyPolicyBlock("第三方服务直连", "曲库与查分数据由设备直接请求落雪（LXNS）、水鱼（Diving-Fish）、GitHub、Zetaraku、DXRating、Cloudflare 及对应区服官方成绩接口。")
                        AppInsetDivider()
                        PrivacyPolicyBlock("主动问题反馈", "仅在你主动提交反馈时，上传填写的内容及勾选的脱敏日志至 Cloudflare 边缘服务，90 天后自动清理，与上方统计开关无关。")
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
