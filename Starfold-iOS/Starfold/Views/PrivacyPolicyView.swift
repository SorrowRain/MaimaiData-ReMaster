import SwiftUI

enum TelemetryNotice {
    static let title = "隐私与统计"
    static let scope = "获取公告和更新时，仅附带应用版本、系统类型与主版本，以及日、周、月活跃标记。不含设备标识、账号、成绩或日志。"
    static let prompt = "愿意参与匿名统计，帮助我们了解各版本的使用人数吗？\n\n\(scope)\n\n可随时在「关于与隐私」中更改。"
}

struct PrivacyPolicyView: View {
    @Environment(DataStore.self) private var store

    var body: some View {
        @Bindable var storeBindable = store
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppSectionCard(title: "匿名使用统计") {
                    AppInsetGroup {
                        AppInsetToggleRow(title: "参与匿名版本与活跃统计", isOn: $storeBindable.enableAnonymousTelemetry)
                    }
                    Text("可随时在这里开启或关闭统计。开启后，\(TelemetryNotice.scope)")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                AppSectionCard(title: "隐私说明") {
                    VStack(alignment: .leading, spacing: AppTheme.Space.m) {
                        policyBlock("本地数据与凭据", "同步时，本机会按档案保存成绩、游玩次数、玩家资料、游戏内设置和历次变化，具体以各来源返回的内容为准。解绑后保留档案，删除档案会清除这些记录。收藏、推分偏好和区服由本机共用。账号凭据由系统安全存储单独保护。")
                        AppInsetDivider()
                        policyBlock("公开曲库与图片", "曲库、拟合定数和图片优先从 Starfold Edge 下载。服务异常时，设备可能直接访问落雪、水鱼、GitHub、Zetaraku 或 DXRating 等原始来源。首次使用可选择下载曲库和曲绘缩略图，之后会自动更新。浏览时也会按需加载图片，可能使用移动数据。")
                        AppInsetDivider()
                        policyBlock("个人成绩", "设备直接从已绑定的查分器或对应区服的官方接口获取成绩。向查分器回传成绩时，只发送目标平台所需的成绩数据。应用不会自动上传档案做云备份。")
                        AppInsetDivider()
                        policyBlock("主动问题反馈", "提交时会向 Cloudflare 边缘服务发送反馈内容、你填写的联系方式、平台、应用版本和系统主版本。同步日志和崩溃摘要默认关闭，可分别勾选并在发送前预览脱敏内容。反馈按 90 天保留策略清理，与上方统计开关无关。")
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding).padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle(TelemetryNotice.title)
        .navigationBarTitleDisplayMode(.inline)
    }

    private func policyBlock(_ title: String, _ description: String) -> some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
            Text(title)
                .font(AppTheme.Typography.rowTitle)
                .accessibilityAddTraits(.isHeader)
            Text(description)
                .font(AppTheme.Typography.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
