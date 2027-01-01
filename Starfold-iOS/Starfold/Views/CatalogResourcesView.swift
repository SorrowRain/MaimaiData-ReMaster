import SwiftUI

// Only the inventory reader belongs to the page. A download can outlive several visits.
@MainActor
@Observable
final class CatalogResourceActions {
    static let shared = CatalogResourceActions()

    enum Action: String {
        case update = "曲绘缩略图更新"
        case repair = "校验修复"
        case clear = "高清缓存清除"
    }

    private(set) var active: Action?
    private(set) var revision = 0
    private var notice: (action: Action, failure: String?)?

    func perform(_ action: Action, revision expected: Int, operation: () async throws -> Void) async {
        guard active == nil, revision == expected else { return }
        active = action
        notice = nil
        revision &+= 1
        defer {
            active = nil
            revision &+= 1
        }
        do {
            try await operation()
            try Task.checkCancellation()
            notice = (action, nil)
        } catch {
            guard !Task.isCancelled, !CatalogPolicy.isCancellation(error) else { return }
            notice = (action, (error as? CatalogDownloadError)?.message ?? action.rawValue + "未完成，请重试")
        }
    }

    func takeNotice(originalBytes: Int64) -> (text: String, failed: Bool)? {
        guard let notice else { return nil }
        self.notice = nil
        if let failure = notice.failure { return (failure, true) }
        let failed = notice.action == .clear && originalBytes > 0
        return (notice.action.rawValue + (failed ? "未完成，请重试" : "完成"), failed)
    }
}

struct CatalogResourcesView: View {
    let toast: ToastState
    @Environment(DataStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    @State private var status: CatalogAssetStatus?
    @State private var originalBytes: Int64 = 0
    @State private var loadedRevision: Int?
    @State private var confirmClear = false
    private let actions = CatalogResourceActions.shared

    private struct ReadKey: Equatable {
        let revision: Int
        let region: MaimaiConstants.ServerRegion
        let phase: ScenePhase
    }

    private var available: Bool {
        loadedRevision == actions.revision && status?.busy == false && actions.active == nil
    }

    private var thumbnailSummary: String {
        guard let status else { return "计算中…" }
        return status.total > 0 ? "已下载 \(status.ready) / \(status.total) 张" : "暂无下载记录"
    }

    private func sizeText(_ bytes: Int64?) -> String {
        guard let bytes else { return "计算中…" }
        return bytes == 0 ? "0 B" : ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    var body: some View {
        let key = ReadKey(revision: actions.revision, region: store.serverRegion, phase: scenePhase)
        let updating = actions.active == .update || (actions.active == nil && status?.busy == true)
        let repairing = actions.active == .repair
        let clearing = actions.active == .clear
        AppCard {
            AppInsetGroup {
                VStack(spacing: 0) {
                    AppInsetRow(title: "曲绘缩略图", subtitle: thumbnailSummary) {
                        AppInlineButton(title: updating ? "更新中" : "检查并下载", isLoading: updating,
                                        isDisabled: !available && !updating) {
                            start(.update)
                        }
                        .accessibilityLabel(updating ? "正在更新曲绘缩略图" : "检查更新并下载曲绘缩略图")
                    }
                    AppInsetDivider()
                    AppInsetRow(title: "本地图片占用", subtitle: sizeText(status.map { $0.thumbnailBytes + originalBytes }),
                                monospacedSubtitle: true) {
                        AppInlineButton(title: repairing ? "校验中" : "校验修复", isLoading: repairing,
                                        isDisabled: !available && !repairing) {
                            start(.repair)
                        }
                        .accessibilityLabel(repairing ? "正在校验和修复已下载的图片" : "校验和修复已下载的图片")
                    }
                    AppInsetDivider()
                    AppInsetRow(title: "高清原图缓存", subtitle: sizeText(status == nil ? nil : originalBytes), monospacedSubtitle: true) {
                        AppInlineButton(title: "清除", tint: AppTheme.destructive, isLoading: clearing,
                                        isDisabled: !clearing && (!available || originalBytes == 0)) {
                            confirmClear = true
                        }
                        .accessibilityLabel(clearing ? "正在清除高清原图缓存" : "清除高清原图缓存")
                    }
                }
            }
        }
        .alert("清除高清原图缓存？", isPresented: $confirmClear) {
            Button("取消", role: .cancel) {}
            Button("清除", role: .destructive) { start(.clear) }
        } message: {
            Text("原图会在需要时重新下载。已下载的缩略图、成绩与收藏都会保留。")
        }
        .task(id: key) {
            guard key.phase == .active, !clearing else { return }
            var wasIdle = false
            while !Task.isCancelled {
                let current = await CatalogAssets.shared.status()
                // The fallback loader also stores full-resolution downloads on disk.
                let fallback = await Task.detached(priority: .utility) { CoverImageCache.shared.cacheSizeBytes() }.value
                guard !Task.isCancelled, actions.revision == key.revision else { return }
                status = current
                originalBytes = current.originalBytes + fallback
                loadedRevision = key.revision
                if let notice = actions.takeNotice(originalBytes: originalBytes) {
                    toast.show(notice.text, isError: notice.failed)
                }
                // A background cover download can start just after the first inventory.
                let idle = !current.busy && actions.active == nil
                if idle && wasIdle { return }
                wasIdle = idle
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    private func start(_ action: CatalogResourceActions.Action) {
        guard available, let revision = loadedRevision else { return }
        Task { [actions, store] in
            await actions.perform(action, revision: revision) {
                switch action {
                case .update: try await store.downloadCatalogResources()
                case .repair: try await CatalogAssets.shared.repair()
                case .clear:
                    await CatalogAssets.shared.clearOriginals()
                    await Task.detached(priority: .utility) {
                        CoverImageCache.shared.clearCache()
                        SyncDiagnostics.shared.record(operation: "action", message: "清除高清原图缓存")
                    }.value
                }
            }
        }
    }
}
