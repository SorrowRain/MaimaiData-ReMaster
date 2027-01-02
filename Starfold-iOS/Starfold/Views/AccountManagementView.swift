import SwiftUI

struct AccountManagementView: View {
    @Environment(DataStore.self) private var store

    @State private var showAddSheet = false
    @State private var showResetConfirm = false
    @State private var toast = ToastState()

    private var isMultiProfile: Bool {
        store.identities.count > 1
    }

    var body: some View {
        ScrollView {
            VStack(spacing: AppTheme.cardSpacing) {
                if store.credentialStoreLoadFailed {
                    credentialStoreWarningBanner
                }

                identitiesSection

                AppPrimaryButton(
                    title: "添加档案",
                    icon: "plus.circle.fill",
                    isDisabled: store.isSyncingRecords || store.credentialStoreLoadFailed
                ) {
                    showAddSheet = true
                }
            }
            .padding(.horizontal, AppTheme.pagePadding)
            .padding(.vertical, AppTheme.Space.m)
        }
        .appPageBackground()
        .sensoryFeedback(.selection, trigger: store.activeIdentityId)
        .navigationTitle(RatingShortcut.profile.title)
        .navigationBarTitleDisplayMode(.inline)
        .statusToast(toast)
        .sheet(isPresented: $showAddSheet) {
            AddIdentitySheet { summaryText in
                toast.show(summaryText, duration: 2.0)
            }
        }
        .alert("重置安全存储档案", isPresented: $showResetConfirm) {
            Button("重置档案", role: .destructive) {
                Task {
                    let reset = await store.resetCredentialStoreAfterLoadFailure()
                    toast.show(reset ? "已重置档案存储，请重新绑定账号" : "重置未完成，请解锁设备后重试", duration: 2.2)
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("将清空所有成绩档案、游戏资料、同步历史和绑定凭据。收藏与应用设置会保留。此操作无法撤销。")
        }
    }

    private var credentialStoreWarningBanner: some View {
        AppCard(padding: AppTheme.cardPadding) {
            VStack(alignment: .leading, spacing: AppTheme.Space.s) {
                HStack(alignment: .center, spacing: AppTheme.Space.s) {
                    Text("安全存储读取受限")
                        .font(AppTheme.Typography.songTitle)
                        .foregroundStyle(AppTheme.warningText)
                    Spacer(minLength: AppTheme.Space.xs)
                    AppInlineButton(
                        title: "重置档案",
                        tint: AppTheme.destructive,
                        isDisabled: store.isSyncingRecords
                    ) {
                        showResetConfirm = true
                    }
                }
                Text("暂时无法读取全部档案或凭据，已锁定修改操作。请解锁设备并重新回到应用重试。仍无法恢复时可重置档案。")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var identitiesSection: some View {
        AppCard {
            if store.identities.isEmpty {
                Text("还没有成绩档案，点击下方按钮添加")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                AppInsetGroup {
                    VStack(spacing: 0) {
                        ForEach(Array(store.identities.enumerated()), id: \.element.id) { idx, identity in
                            if idx > 0 {
                                AppInsetDivider()
                            }
                            identityRow(identity)
                        }
                    }
                }
            }
        }
    }

    private func identityRow(_ identity: PlayerIdentity) -> some View {
        let isCurrent = isMultiProfile && (identity.id == store.activeIdentityId)
        let showSwitchButton = isMultiProfile && (identity.id != store.activeIdentityId)

        return NavigationLink(value: IdentityDetailRoute(identityId: identity.id)) {
            AppInsetRow(
                title: identity.primaryDisplayName,
                showsChevron: true
            ) {
                if isCurrent {
                    ProfileSelectionPill(isCurrent: true)
                } else if showSwitchButton {
                    ProfileSelectionPill(isCurrent: false)
                        .hidden()
                        .accessibilityHidden(true)
                }
            }
        }
        .buttonStyle(.plain)
        .overlay(alignment: .trailing) {
            if showSwitchButton {
                HStack(spacing: AppTheme.Space.m) {
                    ProfileSelectionPill(isCurrent: false, isDisabled: store.isSyncingRecords) {
                        store.switchIdentity(to: identity.id)
                        toast.show("已切换至 \(identity.primaryDisplayName)", duration: 1.6)
                    }
                    .accessibilityLabel("将 \(identity.primaryDisplayName) 设为当前档案")

                    Image(systemName: "chevron.right")
                        .font(AppTheme.Typography.captionBold)
                        .opacity(0)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
        }
        .accessibilityAddTraits(isCurrent ? .isSelected : [])
    }
}
