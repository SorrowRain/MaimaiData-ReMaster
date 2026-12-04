import SwiftUI

struct PrivacyPolicyView: View {
    @Environment(DataStore.self) private var store

    var body: some View {
        @Bindable var storeBindable = store
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppSectionCard(title: "匿名使用统计") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppInsetToggleRow(title: "参与匿名版本与活跃统计", isOn: $storeBindable.enableAnonymousTelemetry)
                            AppInsetDivider()
                            Text("仅在拉取公告与更新时附带系统、App 版本及本机计算的日/周/月活跃标记，用于了解各版本大致使用人数。不含任何设备标识、账号、成绩或日志，关闭后不影响正常使用。")
                                .font(AppTheme.Typography.caption)
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(AppTheme.Space.m)
                        }
                    }
                }
                AppSectionCard(title: "本地数据与凭据") {
                    AppInsetGroup(padding: AppTheme.Space.m) {
                        Text("成绩缓存、收藏、历史记录及账号凭据均仅保存在本机（凭据经系统安全存储加密），开发者无法访问。")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                AppSectionCard(title: "第三方服务直连") {
                    AppInsetGroup(padding: AppTheme.Space.m) {
                        Text("曲库与查分数据由设备直接请求落雪（LXNS）、水鱼（Diving-Fish）、GitHub、Zetaraku、DXRating、Cloudflare 及对应区服官方成绩接口。")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                AppSectionCard(title: "主动问题反馈") {
                    AppInsetGroup(padding: AppTheme.Space.m) {
                        Text("仅在你主动提交反馈时，上传填写的内容及勾选的脱敏日志至 Cloudflare 边缘服务，90 天后自动清理，与上方统计开关无关。")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding).padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("隐私与统计")
        .navigationBarTitleDisplayMode(.inline)
    }
}
