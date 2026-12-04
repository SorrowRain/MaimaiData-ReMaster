import SwiftUI
import UIKit

private enum SettingsRoute: Hashable {
    case scoreProfiles
    case serverRegion
    case preferences
    case dataAndStorage
    case feedbackCommunity
    case about
    case acknowledgments
    case privacyPolicy
}

struct SettingsView: View {
    @Environment(DataStore.self) private var store

    private var shortVersionText: String {
        let short = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        return "v\(short)"
    }

    private var activeProfileSummary: String {
        guard let identity = store.activeIdentity else { return "未添加" }
        return identity.primaryDisplayName
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: AppTheme.cardSpacing) {
                    // 1. 账号与区服
                    AppSectionCard(title: "账号与区服") {
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                NavigationLink(value: SettingsRoute.scoreProfiles) {
                                    directoryRow(title: "成绩档案", value: activeProfileSummary)
                                }
                                .buttonStyle(.plain)

                                AppInsetDivider()

                                NavigationLink(value: SettingsRoute.serverRegion) {
                                    AppInsetRow(title: "游戏区服", showsChevron: true) {
                                        HStack(spacing: AppTheme.Space.s) {
                                            if store.isSyncingSongs && store.serverRegion != .cn {
                                                ProgressView().controlSize(.small)
                                            }
                                            Text(store.serverRegion.shortName)
                                                .font(AppTheme.Typography.body)
                                                .foregroundStyle(.secondary)
                                        }
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    // 2. 偏好与数据
                    AppSectionCard(title: "偏好与数据") {
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                NavigationLink(value: SettingsRoute.preferences) {
                                    directoryRow(title: "检索与显示")
                                }
                                .buttonStyle(.plain)

                                AppInsetDivider()

                                NavigationLink(value: SettingsRoute.dataAndStorage) {
                                    AppInsetRow(title: "数据与缓存", showsChevron: true) {
                                        if store.isSyncingSongs || store.isSyncingStats {
                                            ProgressView().controlSize(.small)
                                        }
                                    }
                                }
                                .buttonStyle(.plain)

                                AppInsetDivider()

                                NavigationLink(value: SettingsRoute.privacyPolicy) {
                                    directoryRow(title: "隐私与统计", value: store.enableAnonymousTelemetry ? "已开启" : "已关闭")
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    AppSectionCard(title: "支持与关于") {
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                NavigationLink(value: SettingsRoute.feedbackCommunity) {
                                    directoryRow(title: "反馈与交流")
                                }
                                .buttonStyle(.plain)

                                AppInsetDivider()

                                NavigationLink(value: SettingsRoute.about) {
                                    directoryRow(title: "关于 Re:MaiData", value: shortVersionText)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .appPageBackground()
            .navigationTitle("设置与数据")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: SettingsRoute.self) { route in
                switch route {
                case .scoreProfiles:
                    AccountManagementView()
                case .serverRegion:
                    ServerRegionSettingsView()
                case .preferences:
                    PreferencesSettingsView()
                case .dataAndStorage:
                    DataAndStorageSettingsView()
                case .feedbackCommunity:
                    FeedbackAndCommunityView()
                case .about:
                    AboutView(versionText: shortVersionText)
                case .acknowledgments:
                    AcknowledgmentsView()
                case .privacyPolicy:
                    PrivacyPolicyView()
                }
            }
            .navigationDestination(for: IdentityDetailRoute.self) { route in
                IdentityDetailView(identityId: route.identityId)
            }
        }
    }

    private func directoryRow(title: String, value: String? = nil) -> some View {
        AppInsetRow(title: title, showsChevron: true) {
            if let value {
                Text(value)
                    .font(AppTheme.Typography.body)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
    }
}

// MARK: - Secondary Page 1: 游戏区服选择

private struct ServerRegionSettingsView: View {
    @Environment(DataStore.self) private var store

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppSectionCard(title: "曲库区服") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            ForEach(Array(MaimaiConstants.ServerRegion.allCases.enumerated()), id: \.element.id) { idx, region in
                                if idx > 0 {
                                    AppInsetDivider()
                                }
                                regionRow(region)
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .sensoryFeedback(.selection, trigger: store.serverRegion)
        .navigationTitle("游戏区服")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func regionRow(_ region: MaimaiConstants.ServerRegion) -> some View {
        let isSelected = (store.serverRegion == region)

        return Button {
            guard !isSelected else { return }
            Task { await store.switchServerRegion(region) }
        } label: {
            AppInsetRow(title: region.displayName) {
                if store.isSyncingSongs && isSelected && region != .cn {
                    ProgressView().controlSize(.small)
                } else if isSelected {
                    Image(systemName: "checkmark")
                        .font(AppTheme.Typography.subheadlineBold)
                        .foregroundStyle(AppTheme.accentText)
                        .accessibilityLabel("已选中")
                }
            }
        }
        .buttonStyle(.plain)
        .appInsetRowHighlight(isSelected)
    }
}

// MARK: - Secondary Page 2: 检索与显示

private struct PreferencesSettingsView: View {
    @Environment(DataStore.self) private var store

    var body: some View {
        @Bindable var storeBindable = store

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppSectionCard(title: "曲库与搜索") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppInsetToggleRow(
                                title: "曲目详情页显示别名",
                                isOn: $storeBindable.enableShowAlias
                            )
                            AppInsetDivider()
                            AppInsetToggleRow(
                                title: "搜索时匹配曲目别名",
                                isOn: $storeBindable.enableAliasSearch
                            )
                            AppInsetDivider()
                            AppInsetToggleRow(
                                title: "搜索时匹配谱师名称",
                                isOn: $storeBindable.enableCharterSearch
                            )
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("检索与显示")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Secondary Page 3: 数据与缓存

private struct DataAndStorageSettingsView: View {
    @Environment(DataStore.self) private var store
    @State private var cacheSizeText: String = "计算中..."
    @State private var toast = ToastState()

    var body: some View {
        @Bindable var storeBindable = store

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppSectionCard(title: "曲库数据更新") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppInsetRow(
                                title: "曲库与规则",
                                subtitle: store.lastCatalogSyncText
                            ) {
                                AppInlineButton(
                                    title: "检查更新",
                                    icon: "arrow.down.circle",
                                    isLoading: store.isSyncingSongs
                                ) {
                                    Task { await store.syncAllCatalogsAndRules(force: true) }
                                }
                            }

                            AppInsetDivider()

                            AppInsetRow(
                                title: "水鱼拟合定数",
                                subtitle: store.lastChartStatsSync?.formatted(date: .abbreviated, time: .shortened) ?? "尚未同步"
                            ) {
                                AppInlineButton(
                                    title: "立即刷新",
                                    icon: "arrow.clockwise",
                                    isLoading: store.isSyncingStats
                                ) {
                                    Task { await store.refreshChartStatsIfStale(force: true) }
                                }
                            }
                        }
                    }
                }

                AppSectionCard(title: "本地缓存") {
                    AppInsetGroup {
                        AppInsetRow(
                            title: "封面磁盘缓存",
                            subtitle: "当前占用 \(cacheSizeText)",
                            monospacedSubtitle: true
                        ) {
                            AppInlineButton(
                                title: "清除缓存",
                                icon: "trash",
                                tint: AppTheme.destructive
                            ) {
                                Task {
                                    await Task.detached(priority: .utility) {
                                        CoverImageCache.shared.clearCache()
                                        SyncDiagnostics.shared.record(operation: "action", message: "清除封面磁盘缓存")
                                    }.value
                                    await refreshCacheSize()
                                    toast.show("封面缓存已清除", duration: 1.8)
                                }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("数据与缓存")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .task {
            await refreshCacheSize()
        }
        .onAppear {
            if let notice = store.catalogSyncToast {
                toast.show(notice, duration: 2.0)
                store.catalogSyncToast = nil
            }
        }
        .onChange(of: store.catalogSyncToast) { _, notice in
            if let notice {
                toast.show(notice, duration: 2.0)
                store.catalogSyncToast = nil
            }
        }
        .errorAlert("同步结果", message: $storeBindable.catalogSyncMessage)
    }

    private func refreshCacheSize() async {
        let bytes = await Task.detached(priority: .utility) {
            CoverImageCache.shared.cacheSizeBytes()
        }.value
        cacheSizeText = ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }
}

// MARK: - 反馈与交流

private struct FeedbackAndCommunityView: View {
    @Environment(DataStore.self) private var store
    @State private var toast = ToastState()
    @State private var feedbackPresented = false

    private static let qqGroupNumber = "1016143695"
    private static let issuesURL = URL(string: "https://github.com/SorrowRain/MaimaiData-ReMaster/issues")!

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                if EdgeServiceConfig.builtIn().isConfigured {
                    AppSectionCard(title: "向开发者反馈") {
                        AppInsetGroup {
                            Button { feedbackPresented = true } label: {
                                AppInsetRow(title: "应用内反馈", subtitle: "提交问题或建议，可附带脱敏日志",
                                            showsChevron: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                AppSectionCard(title: "社区与公开渠道") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            Button {
                                UIPasteboard.general.string = Self.qqGroupNumber
                                toast.show("已复制 QQ 群号", duration: 1.8)
                            } label: {
                                AppInsetRow(title: "QQ 交流群", subtitle: "点按复制群号") {
                                    HStack(spacing: AppTheme.Space.s) {
                                        Text(Self.qqGroupNumber)
                                            .font(AppTheme.Typography.body)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                        Image(systemName: "doc.on.doc")
                                            .font(AppTheme.Typography.captionBold)
                                            .foregroundStyle(AppTheme.accentText)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("复制 QQ 群号 \(Self.qqGroupNumber)")

                            AppInsetDivider()

                            AppExternalLinkRow(title: "GitHub Issues", subtitle: "提交 Bug 或功能建议", url: Self.issuesURL)
                        }
                    }
                }

                AppSectionCard(title: "排查工具") {
                    AppInsetGroup {
                        AppInsetRow(title: "同步诊断日志", subtitle: "已脱敏，排查问题时可复制发送") {
                            AppInlineButton(title: "复制日志", icon: "doc.on.doc") {
                                let logText = store.exportSyncDiagnosticLog()
                                if logText.isEmpty {
                                    toast.show("暂无同步日志", duration: 1.6)
                                } else {
                                    UIPasteboard.general.string = logText
                                    toast.show("已复制诊断日志", duration: 1.8)
                                }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("反馈与交流")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .sheet(isPresented: $feedbackPresented) { FeedbackSheet() }
    }
}

// MARK: - Secondary Page 4: 关于 Re:MaiData

private struct AboutView: View {
    @Environment(DataStore.self) private var store
    @State private var toast = ToastState()
    let versionText: String

    private static let repoURL = URL(string: "https://github.com/SorrowRain/MaimaiData-ReMaster")!
    private static let releasesURL = URL(string: "https://github.com/SorrowRain/MaimaiData-ReMaster/releases")!
    private static let licenseURL = URL(string: "https://github.com/SorrowRain/MaimaiData-ReMaster/blob/main/LICENSE")!
    private static let authorURL = URL(string: "https://github.com/SorrowRain")!

    var body: some View {
        @Bindable var storeBindable = store
        let iconShape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)

        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                AppCard(padding: AppTheme.cardPadding) {
                    VStack(spacing: AppTheme.Space.s) {
                        Image("app_logo")
                            .resizable()
                            .scaledToFit()
                            .frame(width: 72, height: 72)
                            .clipShape(iconShape)
                            .overlay(
                                iconShape.strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
                            )

                        Text("Re:MaiData")
                            .font(AppTheme.Typography.heroTitle)
                            .foregroundStyle(.primary)

                        AppCapsuleLabel(text: versionText, style: .count)

                        Text("舞萌 DX 多区服曲库检索与成绩查询工具")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.top, 2)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, AppTheme.Space.xs)
                }

                AppSectionCard(title: "版本") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppInsetRow(title: "检查版本更新") {
                                AppInlineButton(title: "检查更新", icon: "arrow.clockwise", isLoading: store.isCheckingAppUpdate) {
                                    Task { await store.checkAppUpdateIfNeeded(manual: true) }
                                }
                            }
                            if IOSInstallChannel.current != .appStore {
                                AppInsetDivider()
                                AppExternalLinkRow(title: "版本发布与下载", subtitle: "GitHub Releases",
                                                   monospacedSubtitle: true, url: Self.releasesURL)
                            }
                        }
                    }
                }

                AppSectionCard(title: "开源与致谢") {
                    AppInsetGroup {
                        VStack(spacing: 0) {
                            AppExternalLinkRow(title: "GitHub 开源仓库", subtitle: "github.com/SorrowRain/MaimaiData-ReMaster",
                                               monospacedSubtitle: true, url: Self.repoURL)
                            AppInsetDivider()
                            AppExternalLinkRow(title: "开源协议", value: "Apache-2.0", url: Self.licenseURL)
                            AppInsetDivider()
                            AppExternalLinkRow(title: "开发者", value: "SorrowRain", url: Self.authorURL)
                            AppInsetDivider()
                            NavigationLink(value: SettingsRoute.acknowledgments) {
                                AppInsetRow(title: "致谢与参考", showsChevron: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .navigationTitle("关于 Re:MaiData")
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .onAppear {
            if let notice = store.appUpdateToast {
                toast.show(notice, duration: 2.2)
                store.appUpdateToast = nil
            }
        }
        .onChange(of: store.appUpdateToast) { _, notice in
            if let notice {
                toast.show(notice, duration: 2.2)
                store.appUpdateToast = nil
            }
        }
        .errorAlert("版本检查", message: $storeBindable.appUpdateMessage)
    }
}

// MARK: - Secondary Page 5: 致谢与参考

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
                referenceSection(title: "客户端形态参考", items: Self.designReferences)

                AppSectionCard(title: "版权与免责声明") {
                    AppInsetGroup(padding: AppTheme.Space.m) {
                        Text("《maimai でらっくす》与《舞萌 DX》游戏本体及其曲绘封面、版本标识、评级贴图等相关美术与音乐素材版权均归 SEGA 及华立科技（Wahlap）所有。本应用为非商用开源工具，仅作玩家个人谱面查询与算分辅助使用。")
                            .font(AppTheme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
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
            VStack(spacing: AppTheme.itemSpacing) {
                ForEach(items) { item in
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
        AppInsetGroup(padding: AppTheme.Space.m) {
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
        }
    }
}

struct FeedbackSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(DataStore.self) private var store
    @State private var category: FeedbackCategory = .bug
    @State private var message = ""
    @State private var contact = ""
    @State private var attach = true
    @State private var showPreview = false
    @State private var isSubmitting = false
    @State private var receiptId: String?
    @State private var copiedReceipt = false
    @State private var errorMessage: String?

    @State private var diagnostics: String
    @State private var crashSummary: String

    init() {
        let diagnostics = FeedbackService.sanitizeDiagnosticsForUpload(SyncDiagnostics.shared.exportText())
        let crashSummary = FeedbackService.sanitizeDiagnosticsForUpload(CrashReportStore.shared.loadSummary())
        _diagnostics = State(initialValue: diagnostics)
        _crashSummary = State(initialValue: crashSummary)
        _attach = State(initialValue: !diagnostics.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
            !crashSummary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    private var preview: String {
        FeedbackService.buildAttachmentPreview(diagnostics: attach ? diagnostics : nil,
                                               crashSummary: attach ? crashSummary : nil)
    }
    private var hasAttachments: Bool {
        !diagnostics.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
            !crashSummary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppTheme.cardSpacing) {
                    if let receiptId {
                        AppSectionCard(title: "提交成功") {
                            AppInsetGroup(padding: AppTheme.Space.m) {
                                VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                                    Text("回执编号：\(receiptId)")
                                        .font(AppTheme.Typography.body.monospaced())
                                    Text("如需跟进，可在交流群中提供此回执编号")
                                        .font(AppTheme.Typography.caption)
                                        .foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            AppPrimaryButton(
                                title: copiedReceipt ? "已复制回执编号" : "复制回执编号",
                                icon: copiedReceipt ? "checkmark" : "doc.on.doc"
                            ) {
                                UIPasteboard.general.string = receiptId
                                copiedReceipt = true
                            }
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
                        AppSectionCard(title: "问题描述") {
                            AppTextArea(placeholder: "请描述遇到的问题或建议", text: $message)
                        }
                        AppSectionCard(title: "联系方式") {
                            AppTextField(placeholder: "QQ / 邮箱（可选，便于跟进）", text: $contact)
                        }
                        AppSectionCard(title: "诊断附件") {
                            AppInsetGroup {
                                VStack(spacing: 0) {
                                    AppInsetToggleRow(title: "附带脱敏诊断日志", isOn: $attach)
                                        .disabled(!hasAttachments)
                                        .onChange(of: attach) { _, enabled in
                                            if !enabled { showPreview = false }
                                        }
                                    if hasAttachments {
                                        AppInsetDivider()
                                        Button { showPreview.toggle() } label: {
                                            AppInsetRow(title: "查看日志内容") {
                                                Image(systemName: showPreview ? "chevron.down" : "chevron.right")
                                                    .font(AppTheme.Typography.captionBold)
                                                    .foregroundStyle(.secondary)
                                            }
                                        }
                                        .buttonStyle(.plain)
                                        .disabled(!attach)
                                        .opacity(attach ? 1 : 0.45)
                                    }
                                }
                            }
                            if !hasAttachments {
                                Text("暂无可附带的诊断日志")
                                    .font(AppTheme.Typography.caption)
                                    .foregroundStyle(.secondary)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            if showPreview && attach && !preview.isEmpty {
                                AppInsetGroup(padding: AppTheme.Space.m) {
                                    ScrollView {
                                        Text(preview)
                                            .font(AppTheme.Typography.caption.monospaced())
                                            .textSelection(.enabled)
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                    .frame(maxHeight: 180)
                                }
                            }
                        }
                        AppPrimaryButton(title: "提交反馈", isLoading: isSubmitting, isDisabled: isSubmitting || message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                            Task { await submit() }
                        }
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .appPageBackground()
            .navigationTitle("提交问题反馈")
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

    private func submit() async {
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            receiptId = try await FeedbackService.shared.submit(category: category, message: message, contact: contact,
                diagnostics: attach ? diagnostics : nil, crashSummary: attach ? crashSummary : nil)
        } catch { errorMessage = error.localizedDescription }
    }
}
