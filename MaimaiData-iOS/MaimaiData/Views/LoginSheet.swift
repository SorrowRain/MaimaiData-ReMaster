import AVFoundation
import PhotosUI
import VisionKit
import SwiftUI
import UIKit

private let playerQRCodeGuide = "从微信公众号获取玩家码，有效期 10 分钟。可扫码、从相册识码或长按输入框粘贴二维码文本。请勿在游玩时同步。"

private enum ChannelSecondaryAuthRoute: Hashable {
    case lxnsPersonalToken
    case divingFishImportToken
}

/// Sheet for creating a new profile: chooses the score source first, then pushes the single-channel form.
struct AddIdentitySheet: View {
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    var onCompleted: (String) -> Void = { _ in }

    @State private var isSubmitting = false

    private var availableChannels: [SyncChannelKind] {
        SyncChannelKind.allCases.filter {
            $0 != .selfHosted || store.isCNDirectAvailable
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: AppTheme.cardSpacing) {
                    AppSectionCard(
                        title: "选择成绩来源",
                        subtitle: "已有查分器成绩？选择对应平台，之后可在档案详情中绑定其他账号。"
                    ) {
                        AppInsetGroup {
                            VStack(spacing: 0) {
                                ForEach(Array(availableChannels.enumerated()), id: \.element) { idx, channel in
                                    if idx > 0 {
                                        AppInsetDivider()
                                    }
                                    NavigationLink(value: channel) {
                                        AppInsetRow(
                                            icon: channel.sourceIcon,
                                            title: channel.displayName,
                                            subtitle: channel.sourceSubtitle,
                                            showsChevron: true
                                        )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .navigationTitle("添加档案")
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
            .navigationDestination(for: SyncChannelKind.self) { channel in
                ChannelBindFormView(
                    channel: channel,
                    targetIdentityId: nil,
                    onSubmittingChange: { isSubmitting = $0 },
                    onCloseSheet: { dismiss() },
                    onCompleted: onCompleted
                )
            }
        }
        .appSheetContainer()
    }
}

/// Sheet opened from `IdentityDetailView` to bind or update a specific channel directly.
struct ChannelBindSheet: View {
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let channel: SyncChannelKind
    let targetIdentityId: String?
    var onCompleted: (String) -> Void = { _ in }

    @State private var isSubmitting = false

    var body: some View {
        NavigationStack {
            ChannelBindFormView(
                channel: channel,
                targetIdentityId: targetIdentityId,
                onSubmittingChange: { isSubmitting = $0 },
                onCloseSheet: { dismiss() },
                onCompleted: onCompleted
            )
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                        .disabled(isSubmitting)
                }
            }
            .interactiveDismissDisabled(isSubmitting)
            .onAppear { store.beginAppUpdatePresentationBlock() }
            .onDisappear { store.endAppUpdatePresentationBlock() }
        }
        .appSheetContainer()
    }
}

/// Modal sheet for entering or scanning a fresh QR code to perform an authoritative Full Sync.
struct FullSyncSheet: View {
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let identity: PlayerIdentity
    var onCompleted: (String) -> Void = { _ in }

    @State private var qrInput = PlayerQRInput()
    @State private var isSubmitting = false
    @State private var errorMessage: String?

    private var cardSubtitle: String {
        if store.identities.count > 1 {
            return "将覆盖 \(identity.primaryDisplayName) 的本地成绩标记。\(playerQRCodeGuide)"
        }
        return playerQRCodeGuide
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: AppTheme.cardSpacing) {
                    AppSectionCard(
                        title: "玩家二维码",
                        subtitle: cardSubtitle
                    ) {
                        VStack(spacing: AppTheme.Space.m) {
                            QRInputRow(input: $qrInput, isSubmitting: isSubmitting) {
                                guard !isSubmitting, qrInput.submittableText != nil else { return }
                                KeyboardDismiss.hide()
                                Task { await runFullSync() }
                            }

                            AppPrimaryButton(
                                title: isSubmitting ? "正在完整同步…" : "开始完整同步",
                                icon: "qrcode",
                                isLoading: isSubmitting,
                                isDisabled: isSubmitting || qrInput.submittableText == nil
                            ) {
                                KeyboardDismiss.hide()
                                Task { await runFullSync() }
                            }
                        }
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
                .dismissKeyboardOnTap()
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("完整同步")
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
            .errorAlert("完整同步提示", message: $errorMessage)
        }
        .appSheetContainer()
    }

    private func runFullSync() async {
        guard !isSubmitting, let trimmedQR = qrInput.submittableText else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            _ = try await store.fullSyncSelfHosted(
                identityId: identity.id,
                qrContent: trimmedQR,
                writeback: false
            )
            onCompleted("完整同步完成")
            dismiss()
        } catch let error as MaimaiAPIError {
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}

// MARK: - Single-Channel Form

private struct ChannelBindFormView: View {
    @Environment(DataStore.self) private var store

    let channel: SyncChannelKind
    let targetIdentityId: String?
    var onSubmittingChange: (Bool) -> Void = { _ in }
    var onCloseSheet: () -> Void = {}
    var onCompleted: (String) -> Void = { _ in }

    private enum DivingFishField: Hashable {
        case username
        case password
    }

    @State private var qrInput = PlayerQRInput()
    @State private var dfUsername: String = ""
    @State private var dfPassword: String = ""
    @FocusState private var focusedDivingFishField: DivingFishField?

    @State private var webAuthRunner = WebAuthSessionRunner()
    @State private var isSubmitting = false
    @State private var errorMessage: String?
    @State private var shouldDismissAfterAlert = false

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                switch channel {
                case .selfHosted:
                    cnDirectSection
                case .lxns:
                    lxnsSection
                case .divingFish:
                    divingFishSection
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
            .dismissKeyboardOnTap()
        }
        .scrollDismissesKeyboard(.interactively)
        .disabled(store.isLoadingLocalData || isSubmitting)
        .navigationTitle("绑定\(channel.displayName)")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(isSubmitting)
        .interactiveDismissDisabled(isSubmitting)
        .errorAlert("绑定或同步提示", message: $errorMessage)
        .onChange(of: isSubmitting) { _, newValue in
            onSubmittingChange(newValue)
        }
        .onChange(of: errorMessage) { oldVal, newVal in
            if oldVal != nil && newVal == nil && shouldDismissAfterAlert {
                shouldDismissAfterAlert = false
                onCloseSheet()
            }
        }
        .navigationDestination(for: ChannelSecondaryAuthRoute.self) { route in
            ChannelSecondaryAuthView(
                route: route,
                targetIdentityId: targetIdentityId,
                onSubmittingChange: onSubmittingChange,
                onCloseSheet: onCloseSheet,
                onCompleted: onCompleted
            )
        }
    }

    private var cnDirectSection: some View {
        AppSectionCard(
            title: "玩家二维码",
            subtitle: playerQRCodeGuide
        ) {
            VStack(spacing: AppTheme.Space.m) {
                QRInputRow(input: $qrInput, isSubmitting: isSubmitting) {
                    guard !isSubmitting, qrInput.submittableText != nil else { return }
                    KeyboardDismiss.hide()
                    Task { await submitCNDirectBind() }
                }

                AppPrimaryButton(
                    title: isSubmitting ? "正在绑定并同步…" : "绑定并同步成绩",
                    icon: "qrcode",
                    isLoading: isSubmitting,
                    isDisabled: isSubmitting || qrInput.submittableText == nil
                ) {
                    KeyboardDismiss.hide()
                    Task { await submitCNDirectBind() }
                }

                Text("首次绑定会完整同步。之后可免扫码快速同步达成率和 DX 分数。要更新 FC 和 FS 标记，请用新玩家码完整同步。")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    private var lxnsSection: some View {
        AppSectionCard(
            title: "连接落雪咖啡屋",
            subtitle: "凭据仅加密保存在本机"
        ) {
            VStack(spacing: AppTheme.Space.m) {
                Text("将跳转到落雪网页登录，并授权读取和上传成绩。")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)

                AppPrimaryButton(
                    title: isSubmitting ? "正在授权并同步…" : "前往落雪授权",
                    icon: "checkmark.shield.fill",
                    isLoading: isSubmitting,
                    isDisabled: isSubmitting
                ) {
                    KeyboardDismiss.hide()
                    Task { await submitLXNSOAuth() }
                }

                AppInsetDivider()

                AppInsetGroup {
                    NavigationLink(value: ChannelSecondaryAuthRoute.lxnsPersonalToken) {
                        AppInsetRow(
                            title: "使用个人 API 密钥",
                            showsChevron: true
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private var divingFishSection: some View {
        AppSectionCard(
            title: "连接水鱼查分器",
            subtitle: "凭据仅加密保存在本机"
        ) {
            VStack(spacing: AppTheme.Space.m) {
                AppTextField(
                    title: "用户名",
                    placeholder: "输入水鱼用户名",
                    text: $dfUsername
                )
                .focused($focusedDivingFishField, equals: .username)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.username)
                .submitLabel(.next)
                .onSubmit {
                    focusedDivingFishField = .password
                }

                AppSecureField(
                    title: "密码",
                    placeholder: "输入水鱼密码",
                    text: $dfPassword
                )
                .focused($focusedDivingFishField, equals: .password)
                .submitLabel(.done)
                .onSubmit {
                    if !isSubmitting
                        && !dfUsername.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        && !dfPassword.isEmpty {
                        KeyboardDismiss.hide()
                        Task { await submitDivingFishPassword() }
                    }
                }

                AppPrimaryButton(
                    title: isSubmitting ? "正在登录并同步…" : "登录并绑定",
                    icon: "arrow.right.circle.fill",
                    isLoading: isSubmitting,
                    isDisabled: isSubmitting
                        || dfUsername.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        || dfPassword.isEmpty
                ) {
                    KeyboardDismiss.hide()
                    Task { await submitDivingFishPassword() }
                }

                AppInsetDivider()

                AppInsetGroup {
                    NavigationLink(value: ChannelSecondaryAuthRoute.divingFishImportToken) {
                        AppInsetRow(
                            title: "使用成绩导入密钥",
                            showsChevron: true
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - Actions

    private func submitCNDirectBind() async {
        guard !isSubmitting, let trimmedQR = qrInput.submittableText else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            _ = try await store.bindSelfHosted(
                qrContent: trimmedQR,
                initialFullSync: true,
                targetIdentityId: targetIdentityId
            )
            onCompleted("已绑定 \(SyncChannelKind.selfHosted.displayName)")
            onCloseSheet()
        } catch let error as MaimaiAPIError {
            if case .recordSyncFailedAfterLogin = error { shouldDismissAfterAlert = true }
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func submitLXNSOAuth() async {
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            try await store.connectLXNSOAuth(using: webAuthRunner, targetIdentityId: targetIdentityId)
            onCompleted("已绑定 \(SyncChannelKind.lxns.displayName)")
            onCloseSheet()
        } catch WebAuthSessionError.cancelled {
            return
        } catch let error as MaimaiAPIError {
            if case .recordSyncFailedAfterLogin = error { shouldDismissAfterAlert = true }
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = "落雪授权失败：\(error.localizedDescription)"
        }
    }

    private func submitDivingFishPassword() async {
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            try await store.connectDivingFishPassword(
                username: dfUsername,
                password: dfPassword,
                targetIdentityId: targetIdentityId
            )
            onCompleted("已绑定 \(SyncChannelKind.divingFish.displayName)")
            onCloseSheet()
        } catch let error as MaimaiAPIError {
            if case .recordSyncFailedAfterLogin = error { shouldDismissAfterAlert = true }
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = "登录失败：\(error.localizedDescription)"
        }
    }
}

private struct ChannelSecondaryAuthView: View {
    @Environment(DataStore.self) private var store

    let route: ChannelSecondaryAuthRoute
    let targetIdentityId: String?
    var onSubmittingChange: (Bool) -> Void
    var onCloseSheet: () -> Void
    var onCompleted: (String) -> Void

    @State private var token: String = ""
    @State private var remarkName: String = ""
    @State private var isSubmitting = false
    @State private var errorMessage: String?
    @State private var shouldDismissAfterAlert = false

    private var navTitle: String {
        switch route {
        case .lxnsPersonalToken: return "使用个人 API 密钥"
        case .divingFishImportToken: return "使用成绩导入密钥"
        }
    }

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                switch route {
                case .lxnsPersonalToken:
                    AppSectionCard(
                        title: "连接落雪咖啡屋",
                        subtitle: "凭据仅加密保存在本机"
                    ) {
                        VStack(spacing: AppTheme.Space.m) {
                            AppSecureField(
                                title: "个人 API 密钥",
                                placeholder: "粘贴落雪「账号详情」生成的个人 API 密钥",
                                text: $token
                            )
                            .submitLabel(.done)
                            .onSubmit {
                                if !isSubmitting && !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    KeyboardDismiss.hide()
                                    Task { await submitLXNSPersonalToken() }
                                }
                            }

                            AppTextField(
                                title: "备注名称（选填）",
                                placeholder: "未同步过游戏数据时的备用名称",
                                text: $remarkName
                            )
                            .submitLabel(.done)

                            AppPrimaryButton(
                                title: isSubmitting ? "正在验证并同步…" : "验证并绑定",
                                icon: "arrow.down.circle.fill",
                                isLoading: isSubmitting,
                                isDisabled: isSubmitting || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ) {
                                KeyboardDismiss.hide()
                                Task { await submitLXNSPersonalToken() }
                            }
                        }
                    }

                case .divingFishImportToken:
                    AppSectionCard(
                        title: "连接水鱼查分器",
                        subtitle: "凭据仅加密保存在本机"
                    ) {
                        VStack(spacing: AppTheme.Space.m) {
                            AppSecureField(
                                title: "成绩导入密钥",
                                placeholder: "粘贴水鱼「编辑个人资料」生成的成绩导入密钥",
                                text: $token
                            )
                            .submitLabel(.done)
                            .onSubmit {
                                if !isSubmitting && !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    KeyboardDismiss.hide()
                                    Task { await submitDivingFishToken() }
                                }
                            }

                            Text("成绩导入密钥可同时用于获取和上传成绩。")
                                .font(AppTheme.Typography.caption)
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)

                            AppPrimaryButton(
                                title: isSubmitting ? "正在验证并同步…" : "验证并绑定",
                                icon: "arrow.down.circle.fill",
                                isLoading: isSubmitting,
                                isDisabled: isSubmitting || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ) {
                                KeyboardDismiss.hide()
                                Task { await submitDivingFishToken() }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
            .dismissKeyboardOnTap()
        }
        .scrollDismissesKeyboard(.interactively)
        .disabled(store.isLoadingLocalData || isSubmitting)
        .navigationTitle(navTitle)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(isSubmitting)
        .interactiveDismissDisabled(isSubmitting)
        .errorAlert("绑定或同步提示", message: $errorMessage)
        .onChange(of: isSubmitting) { _, newValue in
            onSubmittingChange(newValue)
        }
        .onChange(of: errorMessage) { oldValue, newValue in
            if oldValue != nil && newValue == nil && shouldDismissAfterAlert {
                shouldDismissAfterAlert = false
                onCloseSheet()
            }
        }
    }

    private func submitLXNSPersonalToken() async {
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            try await store.connectLXNSPersonalToken(
                token,
                remarkName: remarkName,
                targetIdentityId: targetIdentityId
            )
            onCompleted("已绑定 \(SyncChannelKind.lxns.displayName)")
            onCloseSheet()
        } catch let error as MaimaiAPIError {
            if case .recordSyncFailedAfterLogin = error { shouldDismissAfterAlert = true }
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = "验证失败：\(error.localizedDescription)"
        }
    }

    private func submitDivingFishToken() async {
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            try await store.connectDivingFishImportToken(
                token,
                targetIdentityId: targetIdentityId
            )
            onCompleted("已绑定 \(SyncChannelKind.divingFish.displayName)")
            onCloseSheet()
        } catch let error as MaimaiAPIError {
            if case .recordSyncFailedAfterLogin = error { shouldDismissAfterAlert = true }
            errorMessage = error.recoveryMessage
        } catch {
            errorMessage = "验证失败：\(error.localizedDescription)"
        }
    }
}

/// Replacing the entire value keeps text, submission eligibility and the diagnostic in sync.
struct PlayerQRInput {
    var text = ""
    var isReading = false
    var errorMessage: String?

    var submittableText: String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return isReading || trimmed.isEmpty ? nil : trimmed
    }

    // Called only for an actual scan or photo selection. nil means a failed image read.
    static func scanned(_ codes: [String]?) -> Self {
        guard let codes else { return Self(errorMessage: "无法读取图片，请重新选择或使用相机扫码") }
        do {
            return Self(text: try CNDirectSyncEngine.normalizedScannedQRCode(codes))
        } catch let error as MaimaiAPIError {
            return Self(errorMessage: error.recoveryMessage)
        } catch {
            return Self(errorMessage: "二维码格式无效，请重新扫码")
        }
    }
}

private struct QRInputRow: View {
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @Binding var input: PlayerQRInput
    let isSubmitting: Bool
    let onSubmit: () -> Void
    @State private var showScanner = false
    @State private var cameraAvailable: Bool?
    @State private var cameraPermissionDenied = false
    @State private var showPhotos = false
    @State private var photo: PhotosPickerItem?
    var body: some View {
        AppQRInputField(
            text: Binding(get: { input.text }, set: { input = PlayerQRInput(text: $0) }),
            isReading: input.isReading,
            errorMessage: input.errorMessage,
            onSubmit: onSubmit,
            onScan: { showScanner = true },
            onChoosePhoto: { showPhotos = true }
        )
        .disabled(isSubmitting)
        .photosPicker(isPresented: $showPhotos, selection: Binding(
            get: { photo },
            set: { selection in
                guard let selection else { return } // Cancelling keeps the previous input.
                input = PlayerQRInput(isReading: true)
                photo = selection
            }
        ), matching: .images)
        .task(id: photo) {
            guard let selection = photo else { return }
            let codes = try? await AlbumQRReader.payloads(from: selection)
            guard photo == selection else { return }
            photo = nil
            input = Task.isCancelled ? PlayerQRInput() : .scanned(codes)
        }
        .sheet(isPresented: $showScanner) {
            NavigationStack {
                ZStack {
                    if cameraAvailable == true {
                        QRScannerView(onScan: { result in
                            input = .scanned([result])
                            showScanner = false
                        }, onUnavailable: { cameraAvailable = false })
                    } else if cameraAvailable == false {
                        AppEmptyState(icon: "camera", title: "无法使用相机",
                                      description: cameraPermissionDenied ? "请在系统设置中允许 Re:MaiData 访问相机" : "此设备暂时无法扫描二维码") {
                            if cameraPermissionDenied, let url = URL(string: UIApplication.openSettingsURLString) {
                                AppPrimaryButton(title: "前往系统设置") { openURL(url) }
                            }
                        }
                    }
                }
                .navigationTitle("扫描玩家二维码")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("关闭") { showScanner = false }
                    }
                }
                .task {
                    guard DataScannerViewController.isSupported else {
                        cameraAvailable = false
                        return
                    }
                    let granted = await AVCaptureDevice.requestAccess(for: .video)
                    guard !Task.isCancelled else { return }
                    cameraPermissionDenied = !granted
                    cameraAvailable = granted && DataScannerViewController.isAvailable
                }
                .onChange(of: scenePhase) { _, phase in
                    guard phase == .active, cameraPermissionDenied,
                          AVCaptureDevice.authorizationStatus(for: .video) == .authorized else { return }
                    cameraPermissionDenied = false
                    cameraAvailable = DataScannerViewController.isAvailable
                }
                .onDisappear {
                    cameraAvailable = nil
                    cameraPermissionDenied = false
                }
            }
        }
    }
}

private extension SyncChannelKind {
    var sourceIcon: String {
        switch self {
        case .selfHosted: return "qrcode"
        case .lxns: return "person.crop.circle.badge.checkmark"
        case .divingFish: return "chart.bar.doc.horizontal"
        }
    }

    var sourceSubtitle: String {
        switch self {
        case .selfHosted: return "用微信玩家码同步国服成绩"
        case .lxns: return "网页授权或使用个人 API 密钥"
        case .divingFish: return "账号密码或成绩导入密钥"
        }
    }
}
