import SwiftUI

enum AppIconChoice: String, CaseIterable {
    case levels = "Levels"
    case kaleido = "Kaleido"
    case porcelain = "Porcelain"
    case pinkNote = "PinkNote"
    case sky = "Sky"
    case double = "Double"
    case gold = "Gold"
    case blueprint = "Blueprint"
    case rainbow = "Rainbow"

    var title: String {
        switch self {
        case .levels: "默认"
        case .kaleido: "万花筒"
        case .porcelain: "白瓷"
        case .pinkNote: "粉星"
        case .sky: "晴空"
        case .double: "双押"
        case .gold: "绝赞"
        case .blueprint: "TestFlight"
        case .rainbow: "相信彩虹"
        }
    }

    var previewName: String { "app_icon_" + rawValue.lowercased() }
    var alternateName: String? { self == .levels ? nil : rawValue }

    init(alternateName: String?) {
        self = alternateName.flatMap(Self.init(rawValue:)) ?? .levels
    }
}

struct AppIconPreview: View {
    let icon: AppIconChoice
    let size: CGFloat
    var selected = false

    var body: some View {
        Image(icon.previewName)
            .renderingMode(.original)
            .resizable()
            .scaledToFit()
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.225, style: .continuous))
            .shadow(color: .black.opacity(0.09), radius: 2, y: 1)
            .overlay {
                if selected {
                    RoundedRectangle(cornerRadius: size * 0.225 + 4, style: .continuous)
                        .strokeBorder(AppTheme.accentText(for: .sheet), lineWidth: 2)
                        .padding(-4)
                }
            }
            .accessibilityLabel("应用图标，\(icon.title)")
    }
}

struct AppIconPicker: View {
    @Binding var selection: AppIconChoice
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var changing = false
    @State private var failure: String?

    private var columns: Int { typeSize >= .xxLarge ? 2 : 3 }

    var body: some View {
        NavigationStack {
            AppSheetScrollView {
                LazyVGrid(
                    columns: Array(repeating: GridItem(.flexible(), spacing: AppTheme.Space.xs), count: columns),
                    spacing: AppTheme.Space.l
                ) {
                    ForEach(AppIconChoice.allCases, id: \.self) { icon in
                        let selected = selection == icon
                        Button {
                            select(icon)
                        } label: {
                            VStack(spacing: AppTheme.itemSpacing) {
                                AppIconPreview(icon: icon, size: 60, selected: selected)
                                    .accessibilityHidden(true)
                                Text(icon.title)
                                    .font(selected ? AppTheme.Typography.inlineAction : AppTheme.Typography.tag)
                                    .foregroundStyle(selected ? AppTheme.accentText(for: .sheet) : Color.primary)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.85)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, AppTheme.Space.xs)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(changing)
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
                .padding(.horizontal, AppTheme.pagePadding)
                .padding(.vertical, AppTheme.Space.m)
            }
            .navigationTitle("应用图标")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                        .disabled(changing)
                }
            }
            .errorAlert("应用图标", message: $failure)
        }
        .presentationDetents(columns == 3 ? [.height(424), .large] : [.large])
        .presentationDragIndicator(.visible)
        .appSheetContainer()
        .interactiveDismissDisabled(changing)
    }

    private func select(_ icon: AppIconChoice) {
        guard !changing, selection != icon else { return }
        changing = true
        Task { @MainActor in
            defer {
                selection = .current
                changing = false
            }
            do {
                try await icon.activate()
            } catch {
                failure = "未能切换图标，请稍后重试。"
            }
        }
    }
}
