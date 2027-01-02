import SwiftUI
import UIKit

private enum SettingsRoute: Hashable {
    case scoreProfiles
    case catalogData
    case help
    case about
    case acknowledgments
    case privacyPolicy
}

struct SettingsView: View {
    @Environment(DataStore.self) private var store
    @Binding var appIcon: AppIconChoice
    @Binding var selectedTab: Int
    @State private var path = NavigationPath()
    @State private var toast = ToastState()
    @State private var showAppIcons = false

    private var shortVersionText: String {
        let short = Bundle.appVersion
        return "v\(short)"
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(spacing: AppTheme.cardSpacing) {
                    profileCard
                    generalCard
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .appTabBar(.settings, hidden: !path.isEmpty)
            .appTabRootBackground()
            .navigationTitle("设置与数据")
            .navigationBarTitleDisplayMode(.inline)
            .sheet(isPresented: $showAppIcons) {
                AppIconPicker(selection: $appIcon)
            }
            .modifier(SettingsNoticesModifier(toast: toast, isActive: path.isEmpty, aboveTabBar: true))
            .navigationDestination(for: SettingsRoute.self) { route in
                switch route {
                case .scoreProfiles: AccountManagementView()
                case .catalogData: CatalogDataSettingsView()
                case .help: HelpFeedbackView()
                case .about: AboutView(appIcon: appIcon, versionText: shortVersionText, path: $path)
                case .acknowledgments: AcknowledgmentsView()
                case .privacyPolicy: PrivacyPolicyView()
                }
            }
            .navigationDestination(for: IdentityDetailRoute.self) { route in
                IdentityDetailView(identityId: route.identityId, opensSync: route.opensSync)
            }
        }
    }

    private var profileCard: some View {
        AppCard {
            AppInsetGroup {
                NavigationLink(value: SettingsRoute.scoreProfiles) { profileRow(identity: store.activeIdentity) }
                    .buttonStyle(.plain)
            }
        }
    }

    private func profileRow(identity: PlayerIdentity?) -> some View {
        let loadFailed = store.credentialStoreLoadFailed
        return AppInsetRowLayout(showsChevron: true) {
            PlayerAvatarView(identity: identity)
        } content: {
            VStack(alignment: .leading, spacing: AppTheme.Space.xs) {
                Text(identity?.primaryDisplayName ?? (loadFailed ? "成绩档案" : "添加成绩档案"))
                    .font(AppTheme.Typography.cardTitle)
                    .foregroundStyle(identity == nil && !loadFailed ? AppTheme.accentText : Color.primary)
                    .lineLimit(1)
                if identity != nil || loadFailed {
                    SyncHealthLine(identity: identity, credentialLoadFailed: loadFailed,
                                   isSyncing: store.isSyncingRecords,
                                   hasSyncFailure: store.lastSyncFailure.map { $0.identityId == identity?.id } ?? false)
                } else {
                    Text("绑定成绩档案后即可查看 Rating 与 Best 50")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            }
        } trailing: {
            EmptyView()
        }
    }

    private var generalCard: some View {
        AppCard {
            AppInsetGroup {
                VStack(spacing: 0) {
                    if AppIconChoice.supportsAlternates {
                        Button { showAppIcons = true } label: {
                            iconRow(assetIcon: "settings_icon_app", title: "应用图标") { EmptyView() }
                        }
                        .buttonStyle(.plain)
                        AppInsetDivider()
                    }
                    NavigationLink(value: SettingsRoute.catalogData) {
                        iconRow(assetIcon: "settings_icon_catalog", title: "曲库与数据") {
                            EmptyView()
                        }
                    }
                    .buttonStyle(.plain)
                    AppInsetDivider()
                    NavigationLink(value: SettingsRoute.help) {
                        iconRow(assetIcon: "settings_icon_feedback", title: "支持与反馈") {
                            EmptyView()
                        }
                    }
                    .buttonStyle(.plain)
                    AppInsetDivider()
                    NavigationLink(value: SettingsRoute.about) {
                        iconRow(assetIcon: "settings_icon_about", title: "关于与隐私") {
                            if let release = store.knownAppUpdate {
                                AppCapsuleLabel(text: "发现新版本 \(release.displayVersion)", style: .compact)
                            } else {
                                SettingsRowValue(value: shortVersionText)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func iconRow<Value: View>(assetIcon: String, title: String, @ViewBuilder value: @escaping () -> Value) -> some View {
        AppInsetRow(title: title, showsChevron: true, leading: {
            AppIconTile(assetIcon: assetIcon)
        }, trailing: value)
    }
}

private struct SettingsRowValue: View {
    let value: String

    var body: some View {
        Text(value)
            .font(AppTheme.Typography.body)
            .foregroundStyle(.secondary)
            .lineLimit(1)
    }
}

private struct SettingsNoticesModifier: ViewModifier {
    @Environment(DataStore.self) private var store
    let toast: ToastState
    let isActive: Bool
    var aboveTabBar = false

    func body(content: Content) -> some View {
        content
            .statusToast(toast, aboveTabBar: aboveTabBar)
            .onChange(of: store.catalogSyncToast, initial: true) { _, _ in deliver() }
            .onChange(of: store.appUpdateToast, initial: true) { _, _ in deliver() }
            .onChange(of: isActive) { _, _ in deliver() }
            .errorAlert("同步结果", message: catalogSyncMessage)
            .errorAlert("版本检查", message: appUpdateMessage)
    }

    private func deliver() {
        guard isActive else { return }
        if let notice = store.catalogSyncToast {
            toast.show(notice, duration: 2.0)
            store.catalogSyncToast = nil
        }
        if let notice = store.appUpdateToast {
            toast.show(notice, duration: 2.2)
            store.appUpdateToast = nil
        }
    }

    // A page going inactive must not discard the message it can no longer show.
    private var catalogSyncMessage: Binding<String?> {
        Binding(
            get: { isActive ? store.catalogSyncMessage : nil },
            set: { if isActive { store.catalogSyncMessage = $0 } }
        )
    }

    private var appUpdateMessage: Binding<String?> {
        Binding(
            get: { isActive ? store.appUpdateMessage : nil },
            set: { if isActive { store.appUpdateMessage = $0 } }
        )
    }
}

private struct CatalogDataSettingsView: View {
    @Environment(DataStore.self) private var store
    @State private var toast = ToastState()

    var body: some View {
        @Bindable var settings = store
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppCard {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppInsetRow(title: "当前区服", subtitle: "切换曲库与算分规则") {
                                RegionMenu(region: store.serverRegion) { region in
                                    Task { await store.switchServerRegion(region) }
                                }
                            }
                            AppInsetDivider()
                            AppInsetRow(title: "曲库数据", subtitle: store.lastCatalogSyncText ?? "包含曲目、定数与别名") {
                                AppInlineButton(title: "更新", isLoading: store.isSyncingSongs) {
                                    Task { await store.syncAllCatalogsAndRules(force: true, notifySettings: true) }
                                }
                            }
                            AppInsetDivider()
                            AppInsetRow(title: "水鱼拟合定数", subtitle: "用于详情页与难度参考") {
                                AppInlineButton(title: "刷新", isLoading: store.isSyncingStats) {
                                    Task { await store.refreshChartStatsIfStale(force: true, notifySettings: true) }
                                }
                            }
                        }
                    }
                }
                AppCard {
                    VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                        AppInsetGroup {
                            AppInsetToggleRow(title: "启用 DX分相关功能", isOn: $settings.dxFeaturesEnabled)
                        }
                        Text("在工具和小组件中查看距 DX 四星、五星还差多少分。成绩变化也会计入仅 DX分提升的谱面。")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                CatalogResourcesView(toast: toast)
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("曲库与数据")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(SettingsNoticesModifier(toast: toast, isActive: true))
    }
}

private struct HelpFeedbackView: View {
    @State private var toast = ToastState()
    @State private var showFeedback = false

    private static let qqGroupNumber = "1016143695"

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppCard {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            if EdgeServiceConfig.builtIn().isConfigured {
                                Button { showFeedback = true } label: {
                                    AppInsetRow(title: "发送反馈", subtitle: "提交问题或建议，可选诊断附件", showsChevron: true)
                                }
                                .buttonStyle(.plain)
                                AppInsetDivider()
                            }
                            Button {
                                copyQQGroupNumber()
                            } label: {
                                AppInsetRow(title: "QQ 交流群", subtitle: "点按或长按复制群号") {
                                    HStack(spacing: AppTheme.Space.s) {
                                        SettingsRowValue(value: Self.qqGroupNumber)
                                        Image(systemName: "doc.on.doc")
                                            .font(AppTheme.Typography.captionBold)
                                            .foregroundStyle(AppTheme.accentText)
                                            .accessibilityHidden(true)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("复制 QQ 群号 \(Self.qqGroupNumber)")
                            .modifier(CopyableContextModifier(value: Self.qqGroupNumber, label: "QQ 群号", onCopy: { _, _ in copyQQGroupNumber() }))
                            AppInsetDivider()
                            AppExternalLinkRow(title: "GitHub Issues", subtitle: "提交 Bug 或功能建议", url: ProjectLinks.issues)
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("支持与反馈")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .sheet(isPresented: $showFeedback) { FeedbackSheet() }
    }

    private func copyQQGroupNumber() {
        UIPasteboard.general.string = Self.qqGroupNumber
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        toast.show("已复制 QQ 群号")
    }
}

private struct AboutView: View {
    let appIcon: AppIconChoice
    @Environment(DataStore.self) private var store
    let versionText: String
    @Binding var path: NavigationPath
    @State private var toast = ToastState()

    private static let authorURL = URL(string: "https://github.com/SorrowRain")!

    var body: some View {
        let release = store.knownAppUpdate

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppCard(padding: AppTheme.cardPadding) {
                    VStack(spacing: AppTheme.Space.s) {
                        AppIconPreview(icon: appIcon, size: AppTheme.brandIconSize)

                        VStack(spacing: AppTheme.Space.xs) {
                            Text(Bundle.appDisplayName)
                                .font(AppTheme.Typography.heroTitle)
                                .foregroundStyle(.primary)

                            versionUpdateSection(release: release)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, AppTheme.Space.xs)
                }

                AppCard {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            NavigationLink(value: SettingsRoute.privacyPolicy) {
                                AppInsetRow(title: "隐私与统计", showsChevron: true) {
                                    SettingsRowValue(value: store.enableAnonymousTelemetry ? "统计已开启" : "统计已关闭")
                                }
                            }
                            .buttonStyle(.plain)
                            AppInsetDivider()
                            NavigationLink(value: SettingsRoute.acknowledgments) {
                                AppInsetRow(title: "致谢与参考", showsChevron: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                AppCard {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            if IOSInstallChannel.current != .appStore {
                                AppExternalLinkRow(title: "版本发布与下载", url: ProjectLinks.releases)
                                AppInsetDivider()
                            }
                            AppExternalLinkRow(title: "GitHub 开源仓库", url: ProjectLinks.repository)
                            AppInsetDivider()
                            AppExternalLinkRow(title: "开源协议", value: "Apache-2.0", url: ProjectLinks.license)
                            AppInsetDivider()
                            AppExternalLinkRow(title: "开发者", value: "SorrowRain", url: Self.authorURL)
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("关于与隐私")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(SettingsNoticesModifier(toast: toast, isActive: path.count == 1))
    }

    @ViewBuilder
    private func versionUpdateSection(release: AppReleaseInfo?) -> some View {
        if IOSInstallChannel.current == .appStore {
            VStack(spacing: AppTheme.Space.xs) {
                Text(versionText)
                    .font(AppTheme.Typography.captionMono)
                    .foregroundStyle(.secondary)
                Text("请前往 App Store 检查更新")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        } else {
            VStack(spacing: AppTheme.Space.s) {
                Text(release.map { "当前 \(versionText) · 发现新版本 \($0.displayVersion)" } ?? versionText)
                    .font(AppTheme.Typography.captionMono)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                if let release {
                    AppInlineButton(title: "查看更新", isSolidActive: true) {
                        store.availableAppUpdate = release
                    }
                } else {
                    AppInlineButton(
                        title: store.isCheckingAppUpdate ? "检查中…" : "检查更新",
                        isLoading: store.isCheckingAppUpdate
                    ) {
                        Task { await store.checkAppUpdateIfNeeded(manual: true) }
                    }
                }
            }
        }
    }
}

// MARK: - 致谢与参考

private struct AcknowledgmentsView: View {
    private struct ReferenceItem: Identifiable {
        var id: String { name }
        let name: String
        let tag: String
        let summary: String
        let urlString: String
        let displayHost: String
    }

    private static let proberReferences: [ReferenceItem] = [
        ReferenceItem(
            name: "LXNS（落雪咖啡屋）",
            tag: "查分与国服曲库",
            summary: "提供落雪账号成绩同步接口、国服曲库与别名公共数据、官方版本牌子曲目规则以及国内高速高清曲绘 CDN 镜像服务。",
            urlString: "https://maimai.lxns.net",
            displayHost: "maimai.lxns.net"
        ),
        ReferenceItem(
            name: "Diving-Fish（水鱼查分器）",
            tag: "查分与拟合统计",
            summary: "提供水鱼账号成绩同步接口、全服大数据拟合定数统计以及曲绘封面兜底服务。",
            urlString: "https://github.com/Diving-Fish/maimaidx-prober",
            displayHost: "diving-fish.com"
        )
    ]

    private static let multiRegionReferences: [ReferenceItem] = [
        ReferenceItem(
            name: "zetaraku / arcade-songs-fetch",
            tag: "多区服曲库",
            summary: "提供日服与国际服完整曲库、版本归属、区服定数覆写、外服曲绘镜像及宴会场谱面说明数据。",
            urlString: "https://github.com/zetaraku/arcade-songs-fetch",
            displayHost: "github.com/zetaraku/arcade-songs-fetch"
        ),
        ReferenceItem(
            name: "DXRating (gekichumai)",
            tag: "ID 与新规参考",
            summary: "提供日服与国际服曲目底层数字 ID 实时映射数据，以及 CiRCLE 起实行的两代 B15 与 AP+1 新规参考。",
            urlString: "https://github.com/gekichumai/dxrating",
            displayHost: "dxrating.net"
        ),
        ReferenceItem(
            name: "Yuri-YuzuChaN & 社区资源库",
            tag: "别名与贴图",
            summary: "提供社区共同维护的舞萌 DX 曲目中文别名库，以及各世代版本与评级贴图静态素材整理。",
            urlString: "https://github.com/Yuri-YuzuChaN/maimaiDX",
            displayHost: "github.com/Yuri-YuzuChaN/maimaiDX"
        )
    ]

    private static let circleB50References: [ReferenceItem] = [
        ReferenceItem(
            name: "CiRCLE B50 成绩图 — Yuri-YuzuChaN & BlueDeer233",
            tag: "竖版 B50 设计",
            summary: "竖版 CiRCLE B50 成绩图的版式与绘制代码参考上游 Yuri-YuzuChaN/maimaiDX（commit 2b2e932994a581fd7115385ba727554d8682b37e），设计出处为 Yuri-YuzuChaN & BlueDeer233。上游代码采用 MIT License（仅覆盖代码，不覆盖游戏美术素材）；底图、Logo 与评级、牌子、称号等美术素材版权归 SEGA 及华立科技所有，不属于 MIT 授权范围。",
            urlString: "https://github.com/Yuri-YuzuChaN/maimaiDX/commit/2b2e932994a581fd7115385ba727554d8682b37e",
            displayHost: "github.com/Yuri-YuzuChaN/maimaiDX"
        )
    ]

    private static let designReferences: [ReferenceItem] = [
        ReferenceItem(
            name: "PaperPig / MaimaiData",
            tag: "早期客户端参考",
            summary: "Android 端开源舞萌 DX 查询工具，为本项目早期提供了功能形态与部分静态贴图素材参考。",
            urlString: "https://github.com/PaperPig/MaimaiData",
            displayHost: "github.com/PaperPig/MaimaiData"
        )
    ]

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                referenceSection(title: "查分器与核心数据源", items: Self.proberReferences)
                referenceSection(title: "多区服数据与社区生态", items: Self.multiRegionReferences)
                referenceSection(title: "CiRCLE B50 成绩图", items: Self.circleB50References)
                referenceSection(title: "客户端形态参考", items: Self.designReferences)

                AppSectionCard(title: "版权与免责声明") {
                    Text("《maimai でらっくす》与《舞萌 DX》游戏本体及其曲绘封面、版本标识、评级贴图等相关美术与音乐素材版权均归 SEGA 及华立科技（Wahlap）所有。本应用为非商用开源工具，仅作玩家个人谱面查询与算分辅助使用。")
                        .font(AppTheme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("致谢与参考")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func referenceSection(title: String, items: [ReferenceItem]) -> some View {
        AppSectionCard(title: title) {
            VStack(spacing: AppTheme.Space.m) {
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    if index > 0 {
                        AppInsetDivider()
                    }
                    if let url = URL(string: item.urlString) {
                        Link(destination: url) {
                            referenceCardContent(item)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("\(item.name)，\(item.tag)，点击在浏览器中打开")
                    } else {
                        referenceCardContent(item)
                    }
                }
            }
        }
    }

    private func referenceCardContent(_ item: ReferenceItem) -> some View {
        VStack(alignment: .leading, spacing: AppTheme.Space.s) {
            HStack(alignment: .center, spacing: AppTheme.Space.s) {
                Text(item.name)
                    .font(AppTheme.Typography.songTitle)
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                Spacer(minLength: AppTheme.Space.xs)

                AppCapsuleLabel(text: item.tag, style: .compact)
            }

            Text(item.summary)
                .font(AppTheme.Typography.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack(spacing: AppTheme.Space.xs) {
                Image(systemName: "arrow.up.right.square")
                    .font(AppTheme.Typography.caption2Bold)
                Text(item.displayHost)
                    .font(AppTheme.Typography.captionMono)
                    .lineLimit(1)
            }
            .foregroundStyle(AppTheme.accentText)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

struct FeedbackSheet: View {
    private let chart: ChartTagIndex.Detail?
    @Environment(\.dismiss) private var dismiss
    @Environment(DataStore.self) private var store
    @State private var category: FeedbackCategory = .bug
    @State private var message = ""
    @State private var contact = ""
    @State private var attachDiagnostics = false
    @State private var attachCrashSummary = false
    @State private var attachmentPreview: String?
    @State private var isSubmitting = false
    @State private var receiptId: String?
    @State private var copiedReceipt = false
    @State private var errorMessage: String?
    @State private var toast = ToastState()

    @State private var diagnostics: String?
    @State private var crashSummary: String?

    init(chart: ChartTagIndex.Detail? = nil) {
        self.chart = chart
        let diagnostics = chart == nil ? FeedbackService.sanitizeDiagnosticsForUpload(SyncDiagnostics.shared.exportText()) : ""
        let crashSummary = chart == nil ? FeedbackService.sanitizeDiagnosticsForUpload(CrashReportStore.shared.loadSummary()) : ""
        _diagnostics = State(initialValue: diagnostics.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : diagnostics)
        _crashSummary = State(initialValue: crashSummary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : crashSummary)
    }

    private var selectedDiagnostics: String? { attachDiagnostics ? diagnostics : nil }
    private var selectedCrashSummary: String? { attachCrashSummary ? crashSummary : nil }

    var body: some View {
        let draft = FeedbackDraft(chart: chart, category: category, message: message, contact: contact,
                                  diagnostics: selectedDiagnostics, crashSummary: selectedCrashSummary)
        let submitButton = AppPrimaryButton(title: "提交反馈", isLoading: isSubmitting,
                                            isDisabled: isSubmitting || draft.message == nil) {
            Task { await submit(draft) }
        }
        NavigationStack {
            AppSheetScrollView {
                VStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
                    if let receiptId {
                        AppSectionCard(title: "提交成功") {
                            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                                Text("回执编号：\(receiptId)")
                                    .font(AppTheme.Typography.body.monospaced())
                                    .modifier(CopyableContextModifier(value: receiptId, label: "回执编号", onCopy: { value, _ in copyReceipt(value) }))
                                Text("如需跟进，可在交流群中提供此回执编号")
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            AppPrimaryButton(
                                title: copiedReceipt ? "已复制回执编号" : "复制回执编号",
                                icon: copiedReceipt ? "checkmark" : "doc.on.doc"
                            ) {
                                copyReceipt(receiptId)
                            }
                        }
                    } else {
                        if let chart {
                            AppSectionCard(title: "当前谱面", subtitle: "请核对以下谱面和标签，提交时会一并发送。") {
                                Text(chart.summary)
                                    .font(AppTheme.Typography.bodySecondary)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        } else {
                            AppSectionCard(title: "反馈类型") {
                                FlowLayout(spacing: AppTheme.Space.s) {
                                    ForEach(FeedbackCategory.allCases) { item in
                                        FilterCapsuleChip(title: item.title, isSelected: category == item) { category = item }
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                        AppSectionCard(title: chart == nil ? "问题描述" : "问题或建议") {
                            AppTextArea(placeholder: chart == nil ? "请描述遇到的问题或建议" : "请说明哪些标签需要补充或调整",
                                        text: $message)
                            if let remaining = draft.remaining, remaining <= 200 {
                                Text(remaining < 0 ? "超出 \(-remaining) 字，请精简" : "还可输入 \(remaining) 字")
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(remaining < 0 ? AppTheme.warningText : Color.secondary)
                                    .frame(maxWidth: .infinity, alignment: .trailing)
                            }
                        }
                        if chart == nil {
                            AppSectionCard(title: "联系方式") {
                                AppTextField(placeholder: "QQ / 邮箱（可选，便于跟进）", text: $contact)
                            }
                            attachmentCard
                        }
                        if chart == nil { submitButton }
                    }
                }
                .disabled(isSubmitting)
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if chart != nil, receiptId == nil {
                    submitButton
                        .padding(.horizontal, AppTheme.pagePadding)
                        .padding(.bottom, AppTheme.Space.m)
                        .background(AppTheme.Palette.sheetBackground)
                }
            }
            .statusToast(toast)
            .navigationTitle(chart == nil ? "提交问题反馈" : "反馈谱面标签")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                        .disabled(isSubmitting)
                }
            }
            .interactiveDismissDisabled(isSubmitting)
            .onAppear { store.beginAppUpdatePresentationBlock() }
            .onDisappear { store.endAppUpdatePresentationBlock() }
            .errorAlert("提交失败", message: $errorMessage)
        }
        .appSheetContainer()
    }

    private var attachmentCard: some View {
        let hasAttachments = diagnostics != nil || crashSummary != nil
        let canPreview = selectedDiagnostics != nil || selectedCrashSummary != nil
        return AppSectionCard(title: "诊断附件", subtitle: hasAttachments ? "默认不附带。提交前可预览已选的脱敏内容。" : nil) {
            if hasAttachments {
                AppInsetGroup {
                    VStack(spacing: 0) {
                        AppInsetToggleRow(title: diagnostics == nil ? "附带同步日志（暂无）" : "附带同步日志", isOn: $attachDiagnostics)
                            .disabled(isSubmitting || diagnostics == nil)
                        AppInsetDivider()
                        AppInsetToggleRow(title: crashSummary == nil ? "附带崩溃摘要（暂无）" : "附带崩溃摘要", isOn: $attachCrashSummary)
                            .disabled(isSubmitting || crashSummary == nil)
                        if let diagnostics {
                            AppInsetDivider()
                            AppInsetRow(title: "复制同步诊断日志", subtitle: "仅复制脱敏后的同步日志") {
                                AppInlineButton(title: "复制", icon: "doc.on.doc") { copyLog(diagnostics) }
                            }
                            .modifier(CopyableContextModifier(value: diagnostics, label: "同步日志", onCopy: { value, _ in copyLog(value) }))
                        }
                        AppInsetDivider()
                        Button {
                            attachmentPreview = attachmentPreview == nil
                                ? FeedbackService.buildAttachmentPreview(diagnostics: selectedDiagnostics, crashSummary: selectedCrashSummary)
                                : nil
                        } label: {
                            AppInsetRow(title: attachmentPreview == nil ? "预览已选附件" : "收起附件预览") {
                                Image(systemName: attachmentPreview == nil ? "chevron.right" : "chevron.down")
                                    .font(AppTheme.Typography.captionBold)
                                    .foregroundStyle(.secondary)
                                    .accessibilityHidden(true)
                            }
                        }
                        .buttonStyle(.plain)
                        .disabled(!canPreview)
                        .opacity(canPreview ? 1 : 0.45)
                    }
                }
                if let attachmentPreview {
                    AppInsetGroup(style: .filled, padding: AppTheme.Space.m) {
                        ScrollView {
                            Text(attachmentPreview)
                                .font(AppTheme.Typography.captionMono)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .modifier(CopyableContextModifier(value: attachmentPreview, label: "附件预览", onCopy: { value, _ in copyLog(value) }))
                        }
                        .frame(maxHeight: 180)
                    }
                    .padding(.top, AppTheme.itemSpacing)
                }
            } else {
                Text("暂无可附带的同步日志或崩溃摘要")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .onChange(of: attachDiagnostics) { attachmentPreview = nil }
        .onChange(of: attachCrashSummary) { attachmentPreview = nil }
    }

    private func copyReceipt(_ value: String) {
        UIPasteboard.general.string = value
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        copiedReceipt = true
        toast.show("已复制回执编号")
    }

    private func copyLog(_ value: String) {
        UIPasteboard.general.string = value
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        toast.show("已复制诊断内容")
    }

    private func submit(_ draft: FeedbackDraft) async {
        guard !isSubmitting, receiptId == nil, let body = draft.message else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            receiptId = try await FeedbackService.shared.submit(category: draft.category, message: body, contact: draft.contact,
                diagnostics: draft.diagnostics, crashSummary: draft.crashSummary)
        } catch { errorMessage = error.localizedDescription }
    }
}
