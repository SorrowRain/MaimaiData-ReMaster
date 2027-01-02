import SwiftUI

/// Keep the profile being viewed independent from the active player on the rating tab.
struct ArchivePage<Content: View>: View {
    let identityId: String
    let title: String
    @ViewBuilder let content: (PlayerIdentity) -> Content
    @Environment(DataStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let player = store.identities.first(where: { $0.id == identityId }) {
                content(player)
                    .id(player)
                    .id(store.credentialStoreLoadFailed)
                    .id(store.archiveRevisions[identityId])
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .environment(\.catalogRegion, .cn)
        .appPageBackground()
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Loading an archive must never replace the pager or block access to account recovery.
struct PlayerArchiveSource<Content: View>: View {
    let player: PlayerIdentity
    @ViewBuilder let content: (PlayerArchiveSnapshot?, AnyView) -> Content
    @Environment(DataStore.self) private var store

    private struct Request: Equatable {
        let player: PlayerIdentity
        let revision: Int?
        let credentialFailure: Bool
        let retry: Int
    }

    @State private var completed: (request: Request, archive: PlayerArchiveSnapshot?)?
    @State private var retry = 0

    var body: some View {
        let request = Request(player: player, revision: store.archiveRevisions[player.id],
                              credentialFailure: store.credentialStoreLoadFailed, retry: retry)
        let current = completed?.request == request
        let archive = current ? completed?.archive : nil
        content(archive, AnyView(ArchiveReadPlaceholder(failed: current && archive == nil) { retry += 1 }))
            .task(id: request) {
                guard !current else { return }
                let result = try? await store.playerArchive(for: player.id)
                guard !Task.isCancelled, store.identities.contains(player),
                      store.archiveRevisions[player.id] == request.revision,
                      store.credentialStoreLoadFailed == request.credentialFailure else { return }
                completed = (request, result)
            }
    }
}

struct ArchiveRead<Value: Sendable, Content: View>: View {
    let load: () async throws -> Value
    var placeholderPage: (identityId: String, title: String)? = nil
    @ViewBuilder let content: (Value) -> Content
    @State private var value: Value?
    @State private var failed = false
    @State private var retry = 0

    var body: some View {
        Group {
            if let value {
                content(value)
            } else if let page = placeholderPage {
                ArchivePage(identityId: page.identityId, title: page.title) { _ in placeholder }
            } else {
                placeholder
            }
        }
        .task(id: retry) {
            guard value == nil else { return }
            failed = false
            do {
                let result = try await load()
                if !Task.isCancelled { value = result }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }

    private var placeholder: some View {
        ArchiveReadPlaceholder(failed: failed) { retry += 1 }
    }
}

private struct ArchiveReadPlaceholder: View {
    let failed: Bool
    let retry: () -> Void

    var body: some View {
        if failed {
            AppEmptyState(icon: "exclamationmark.circle", title: "暂时无法读取档案",
                          description: "本地成绩已保留") {
                AppInlineButton(title: "重试", action: retry)
            }
        } else {
            AppLoadingState(message: "正在读取档案")
        }
    }
}

struct ArchiveRowLink: View {
    let identityId: String
    let through: Int64
    let value: ArchiveChartValue
    @Environment(DataStore.self) private var store

    var body: some View {
        switch value {
        case let .change(change): row(change.songId, change.levelIndex, change.title, type: change.type)
        case let .plays(_, entry, _): row(entry.songId, entry.levelIndex, entry.title, type: nil)
        }
    }

    private func row(_ songId: Int, _ levelIndex: Int, _ title: String, type: String?) -> some View {
        NavigationLink {
            ArchiveChartView(identityId: identityId, songId: songId, levelIndex: levelIndex, through: through, type: type)
        } label: {
            ArchiveChartRow(song: store.archiveSongs[songId], title: title, index: levelIndex, value: value)
        }
        .buttonStyle(.plain)
        .accessibilityHint("查看单谱记录")
    }
}
