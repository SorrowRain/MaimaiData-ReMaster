import SwiftUI

struct RatingModulesView: View {
    @Environment(DataStore.self) private var store
    let exportProgress: () -> String?
    let editor: RatingPageEditor
    let onBeginEdit: (RatingWidgetKind?) -> Void
    let onReveal: (RatingWidgetKind) -> Void
    let open: (RatingWidgetAction) -> Void

    @State private var cache: RatingTileData?
    @State private var archive: (key: ArchiveKey, recap: RatingRecap?)?
    @State private var repair = false
    @State private var shuffled: (request: RatingTileRequest, page: PracticePage)?
    @State private var roll = 0
    @State private var appliedRoll = 0
    @State private var busy = false

    private struct ArchiveKey: Equatable {
        let id: String
        let identity: PlayerIdentity
        let revision: Int
        let plays: Bool
        let includeDXChanges: Bool
    }

    var body: some View {
        if store.needsRatingRepair {
            repairSection
        } else if store.ratingAvailable {
            let board = store.ratingBoard
            let draft = editor.draft
            let layout = draft?.layout ?? board.layout
            let input = store.ratingInput
            // Keep the card in place while a newer score snapshot for the same player is projected.
            let hasNear = cache?.request.base.scope == store.ratingScope && cache?.near != nil
            let context = draft?.context ?? RatingLayoutContext(
                active: board.activeWidgets(hasNear: hasNear), access: store.ratingAccess,
                groups: board.widgetGroups(input: input)
            )
            let kinds = context.visible(layout)
            let base = store.ratingQuery(input: input)
            let includesNear = context.access.allows(RatingWidgetKind.near) && !layout.isHidden(.near)
            let request = RatingTileRequest(base: base, kinds: kinds, includesNear: includesNear, reusing: cache?.request)
            let key = archiveKey(kinds)
            // Keep the page the player can see until its replacement has been projected.
            let practice = shuffled?.request == cache?.request ? shuffled?.page : cache?.deck.practice
            let current = cache?.request == request
            let canUpdate = current && base.catalogReady && !store.isRestoringCachedRecords
            let snapshot = archive?.key == key ? archive?.recap : nil
            VStack(spacing: AppTheme.cardSpacing) {
                if kinds.isEmpty {
                    AppEmptyState(icon: "square.grid.2x2", title: "这里还没有组件",
                                  description: "目标和待打谱面会保留，可以从全部工具打开。") {
                        AppInlineButton(title: "添加小组件", icon: "plus") {
                            if editor.editing { editor.library() } else { onBeginEdit(nil) }
                        }
                    }
                } else if let cache, cache.request.base.scope == base.scope {
                    RatingModuleDeck(
                        kinds: kinds, layout: layout, access: context.access, editor: editor, onBeginEdit: { onBeginEdit($0) },
                        data: cache, recap: snapshot, archivePending: key != nil && archive?.key != key,
                        archiveSongs: store.archiveSongs,
                        queued: input.queued,
                        onQueue: canUpdate ? { chart, selected in
                            if !editor.editing {
                                store.setQueued(selected, chart: chart.ref, scope: base.scope, intent: chart.queueIntent)
                            }
                        } : nil,
                        practice: practice,
                        rolling: busy, exportProgress: exportProgress,
                        selections: board.selections,
                        select: { id in
                            guard current, !editor.editing, store.ratingScope == base.scope else { return }
                            store.updateRatingBoard { $0.select(id) }
                        },
                        shuffle: { if !editor.editing && current && !busy { roll &+= 1 } },
                        open: { if current && store.ratingQuery(input: store.ratingInput) == base { open($0) } }
                    )
                    .disabled(draft == nil && !current)
                    .accessibilityHidden(draft == nil && !current)
                    .opacity(current || draft != nil ? 1 : 0.6)
                } else {
                    ProgressView().accessibilityLabel("正在读取小组件")
                        .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                }
                if !kinds.isEmpty {
                    Button { onBeginEdit(nil) } label: {
                        Label("编辑布局", systemImage: "slider.horizontal.3")
                            .font(AppTheme.Typography.rowTitle)
                            .frame(maxWidth: .infinity, minHeight: AppTheme.rowMinHeight)
                            .contentShape(Rectangle())
                    }
                    .accessibilityHint("也可以长按页面上的组件进入编辑")
                    .opacity(draft == nil ? 1 : 0)
                    .allowsHitTesting(draft == nil)
                    .accessibilityHidden(draft != nil)
                }
            }
            .onChange(of: hasNear ? base.scope : nil, initial: true) { _, scope in editor.nearScope = scope }
            .onChange(of: current ? editor.destination : nil, initial: true) { _, kind in
                guard let kind else { return }
                onReveal(kind)
                editor.located()
            }
            .task(id: request) {
                guard cache?.request != request else { return }
                busy = false
                // A new hold or score refresh must not send a shuffled practice batch back to page one.
                if shuffled?.request.base.scope != base.scope || shuffled?.request.base.practice != base.practice {
                    shuffled = nil
                }
                let draft = shuffled?.page.query
                let previous = cache
                let result = await Task.detached(priority: .userInitiated) {
                    RatingTileData.project(request, input: input, draft: draft, reusing: previous)
                }.value
                guard !Task.isCancelled, store.ratingScope == base.scope, store.ratingRevision == base.revision else { return }
                if draft != nil, let page = result.deck.practice { shuffled = (request, page) }
                cache = result
            }
            .task(id: key) {
                guard let key else { return }
                guard archive?.key != key else { return }
                let value = try? await RatingRecap.load(store: store, id: key.id, includePlays: key.plays)
                guard !Task.isCancelled, key == archiveKey(kinds) else { return }
                archive = (key, value)
            }
            .task(id: roll) {
                // The tile also requests a fresh page when the last goal has just been queued.
                guard roll != appliedRoll, current, let page = practice else { return }
                let token = roll
                appliedRoll = token
                busy = true
                defer {
                    if appliedRoll == token { busy = false }
                }
                let result = await Task.detached(priority: .userInitiated) {
                    PracticePicker.page(query: page.nextBatch, input: input)
                }.value
                guard !Task.isCancelled, appliedRoll == token, store.ratingScope == base.scope,
                      store.ratingRevision == base.revision, cache?.request == request else { return }
                if let saved = base.practice, result.query.matchesFilters(saved),
                   store.ratingBoard.practice == saved {
                    store.updateRatingBoard { $0.setPractice(result.query) }
                } else {
                    shuffled = (request, result)
                }
            }
        }
    }

    private func archiveKey(_ kinds: [RatingWidgetKind]) -> ArchiveKey? {
        guard kinds.contains(where: { [.history, .changes, .plays].contains($0) }),
              let player = store.activeIdentity, !store.credentialStoreLoadFailed else { return nil }
        let revision = store.archiveRevisions[player.id] ?? 0
        let previous = archive?.key
        let playsReady = previous?.identity == player && previous?.revision == revision && previous?.plays == true
        return ArchiveKey(id: player.id, identity: player, revision: revision, plays: kinds.contains(.plays) || playsReady,
                          includeDXChanges: store.dxFeaturesEnabled)
    }

    private var repairSection: some View {
        AppSectionCard(title: "无法读取本机目标", subtitle: "已有成绩和绑定不受影响。") {
            AppInlineButton(title: "备份并重置", isNeutral: true) { repair = true }
        } content: {
            Text("重置后可以重新添加目标和待打谱面。")
                .font(AppTheme.Typography.caption).foregroundStyle(.secondary)
        }
        .alert("重置本机目标？", isPresented: $repair) {
            Button("取消", role: .cancel) {}
            Button("备份并重置", role: .destructive) { store.resetUnreadableRatingModules() }
        } message: {
            Text("先在本机备份无法读取的数据，再重置所有档案的布局、目标、待打谱面与排除项。")
        }
    }
}

/// Resolve the most recent committed batch at navigation time, even from a custom shortcut.
struct RatingLatestView: View {
    let identity: String
    let plays: Bool
    @Environment(DataStore.self) private var store

    var body: some View {
        let title = plays ? RatingShortcut.plays.title : RatingShortcut.changes.title
        ArchiveRead(
            load: { try await store.playerArchive(for: identity) },
            placeholderPage: (identity, title)
        ) { archive in
            if let batch = archive.batches.last, !batch.isLegacy {
                if plays { ArchivePlaysView(identityId: identity, seq: batch.seq, time: batch.observedAtMs) }
                else { ArchiveChangesView(identityId: identity, seq: batch.seq, time: batch.observedAtMs) }
            } else {
                ArchivePage(identityId: identity, title: title) { _ in
                    AppNoticeText(archive.batches.isEmpty ? "同步国服成绩后可查看记录" : "旧版摘要没有保存单谱明细", style: .secondary)
                        .padding(AppTheme.pagePadding)
                }
            }
        }
        .id(identity)
        .id(store.archiveRevisions[identity])
        .id(store.credentialStoreLoadFailed)
    }
}
