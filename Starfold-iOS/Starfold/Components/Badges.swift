import SwiftUI
import UIKit

/// Standardized tinted capsule label with semantic presets.
///
/// Do not add ad-hoc padding/opacity/font parameters here; use one of the defined `Style` cases
/// so all pills across the app share consistent sizing and dark-mode contrast.
struct AppCapsuleLabel: View {
    enum Style {
        /// Section header count pill (e.g. "24 首").
        case count
        /// Active filter summary pill with subtle border.
        case filter
        /// Compact inline status/rank badge (e.g. "#1", "当前", "4x").
        case compact
        /// Prominent metric pill with a prefix label (e.g. "Ra 333").
        case metric(prefix: String)
    }

    @Environment(\.colorScheme) private var colorScheme
    let text: String
    var tint: Color = AppTheme.accent
    var isNeutral: Bool? = nil
    var style: Style = .count
    var onRemove: (() -> Void)? = nil

    var body: some View {
        if let onRemove {
            Button(action: onRemove) {
                capsuleBody
            }
            .buttonStyle(.plain)
            .accessibilityLabel("移除筛选：\(text)")
        } else {
            capsuleBody
        }
    }

    private var capsuleBody: some View {
        let isDark = colorScheme == .dark
        let spec = resolvedSpec
        let useNeutral = isNeutral ?? (tint == .secondary || style.isCount)

        return HStack(spacing: AppTheme.Space.xs) {
            if let prefix = spec.prefix {
                Text(prefix)
                    .font(AppTheme.Typography.captionBold)
            }
            Text(text)
                .font(spec.font)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .contentTransition(.numericText())
            if onRemove != nil {
                Image(systemName: "xmark")
                    .font(AppTheme.Typography.caption2Bold)
                    .opacity(0.75)
            }
        }
        .fixedSize(horizontal: true, vertical: false)
        .padding(.horizontal, spec.hPadding)
        .padding(.vertical, spec.vPadding)
        .background(
            useNeutral
                ? Color.primary.opacity(isDark ? 0.10 : 0.06)
                : tint.opacity(isDark ? max(spec.bgOpacity, 0.22) : spec.bgOpacity),
            in: Capsule()
        )
        .overlay(
            Capsule().strokeBorder(
                useNeutral
                    ? Color.primary.opacity(spec.strokeOpacity > 0 ? 0.18 : 0)
                    : tint.opacity(isDark && spec.strokeOpacity > 0 ? max(spec.strokeOpacity, 0.42) : spec.strokeOpacity),
                lineWidth: spec.strokeOpacity > 0 ? 0.8 : 0
            )
        )
        .foregroundStyle(
            useNeutral
                ? Color.secondary
                : AppTheme.textOnTint(tint, isDark: isDark)
        )
        .contentShape(Capsule())
    }

    private struct Spec {
        let font: Font
        let hPadding: CGFloat
        let vPadding: CGFloat
        let bgOpacity: Double
        let strokeOpacity: Double
        var prefix: String? = nil
    }

    private var resolvedSpec: Spec {
        switch style {
        case .count:
            return Spec(font: AppTheme.Typography.captionMeta, hPadding: 8, vPadding: 3, bgOpacity: 0.12, strokeOpacity: 0)
        case .filter:
            return Spec(font: AppTheme.Typography.caption2Semibold, hPadding: 9, vPadding: 4, bgOpacity: 0.14, strokeOpacity: 0.28)
        case .compact:
            return Spec(font: AppTheme.Typography.caption2Bold, hPadding: 6, vPadding: 2, bgOpacity: 0.14, strokeOpacity: 0)
        case .metric(let prefix):
            return Spec(font: AppTheme.Typography.heroTitle, hPadding: 10, vPadding: 4, bgOpacity: 0.12, strokeOpacity: 0, prefix: prefix)
        }
    }
}

private extension AppCapsuleLabel.Style {
    var isCount: Bool {
        if case .count = self { return true }
        return false
    }
}

/// Fixed-width value badge paired with sliders (e.g. "ALL", "13+", ".8").
struct AppValueBadge: View {
    @Environment(\.colorScheme) private var colorScheme
    let text: String
    let isActive: Bool

    var body: some View {
        let isDark = colorScheme == .dark
        Text(text)
            .font(AppTheme.Typography.captionMetaBold)
            .foregroundStyle(isActive ? AppTheme.textOnTint(AppTheme.accent, isDark: isDark) : .secondary)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .padding(.horizontal, 6)
            .frame(minWidth: 44, minHeight: 24)
            .background(
                isActive
                    ? AppTheme.accent.opacity(isDark ? 0.22 : 0.13)
                    : Color.primary.opacity(isDark ? 0.10 : 0.06),
                in: RoundedRectangle(cornerRadius: AppTheme.Radius.badge, style: .continuous)
            )
    }
}

/// Shared difficulty chrome for informational badges and selectable difficulty chips.
struct DifficultyBadgeAppearance {
    let fill: Color
    let foreground: Color
    let border: Color?

    init(difficulty: DifficultyType, isDark: Bool, isSelected: Bool = false, isSwitcher: Bool = false) {
        if difficulty == .remaster {
            let subdued = isSwitcher && !isSelected
            fill = isDark
                ? (subdued ? AppTheme.Palette.remasterDarkSubtleFill : AppTheme.Palette.remasterDarkFill)
                : .white
            foreground = isDark
                ? (subdued ? AppTheme.Palette.remasterDarkSubtleText : AppTheme.Palette.remasterDarkText)
                : AppTheme.Palette.chartRemaster
            border = isDark && subdued ? nil : difficulty.color.opacity(isSelected ? 0.8 : 0.45)
        } else {
            fill = isSelected ? difficulty.color : difficulty.color.opacity(isDark ? 0.22 : 0.18)
            if isSelected {
                foreground = difficulty.readableForeground
            } else if isDark {
                foreground = difficulty == .unknown ? .primary : difficulty.boardMainColor
            } else {
                switch difficulty {
                case .advanced: foreground = AppTheme.Palette.diffAdvancedText
                case .utage, .utagePlayer2: foreground = AppTheme.Palette.genreUtageText
                case .unknown: foreground = .primary
                default: foreground = difficulty.boardDarkColor
                }
            }
            border = nil
        }
    }
}

struct DifficultyLevelBadge: View {
    @Environment(\.colorScheme) private var colorScheme
    let difficulty: DifficultyType
    let text: String

    var body: some View {
        let style = DifficultyBadgeAppearance(difficulty: difficulty, isDark: colorScheme == .dark)
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.badge, style: .continuous)
        let standard = difficulty.isStandard
        Text(text)
            .accessibilityLabel(standard && !text.hasPrefix(difficulty.shortName) ? "\(difficulty.shortName) \(text)" : text)
            .font(AppTheme.Typography.badge)
            .foregroundStyle(style.foreground)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .frame(minWidth: 36, minHeight: 22)
            .background(style.fill, in: shape)
            .overlay {
                if let border = style.border {
                    shape.strokeBorder(border, lineWidth: 1)
                }
            }
    }
}

struct GenreCapsuleTag: View {
    @Environment(\.colorScheme) private var colorScheme

    enum Style {
        /// Compact song-row genre label (11pt).
        case compact
        /// Regular detail-page alias capsule (12pt).
        case regular
    }

    let genre: String
    var text: String? = nil
    var style: Style = .compact

    var body: some View {
        let isRegular = style == .regular
        let isDark = colorScheme == .dark
        let tint = MaimaiConstants.genreColors(for: genre).bg
        let fillAlpha = isRegular ? (isDark ? 0.22 : 0.15) : (isDark ? 0.18 : 0.11)
        let displayText = text ?? MaimaiConstants.shortGenreDisplayName(for: genre)
        Text(displayText)
            .font(isRegular ? AppTheme.Typography.tag : AppTheme.Typography.caption2Semibold)
            .lineLimit(1)
            .padding(.horizontal, isRegular ? AppTheme.itemSpacing : AppTheme.Space.s)
            .padding(.vertical, isRegular ? 5 : 3)
            .foregroundStyle(MaimaiConstants.genreTextColor(for: genre))
            .background(tint.opacity(fillAlpha), in: Capsule())
            .overlay {
                if isRegular {
                    Capsule().strokeBorder(tint.opacity(isDark ? 0.45 : 0.30), lineWidth: 0.8)
                }
            }
    }
}

/// Rank + optional FC / FS asset badges with accessible VoiceOver labels.
struct RecordStatusBadges: View {
    enum Size {
        case compact
        case regular
    }

    let record: ProberRecord
    var size: Size = .compact
    var region: MaimaiConstants.ServerRegion = .cn

    var body: some View {
        let rankHeight: CGFloat = size == .regular ? 20 : 16
        let markHeight: CGFloat = size == .regular ? 22 : 18

        HStack(spacing: AppTheme.Space.xs) {
            Image(record.rankAssetName(for: region))
                .resizable()
                .scaledToFit()
                .frame(height: rankHeight)
                .accessibilityLabel(record.rankAccessibilityLabel)

            if let fc = record.fcAssetName {
                Image(fc)
                    .resizable()
                    .scaledToFit()
                    .frame(height: markHeight)
                    .accessibilityLabel(record.fcAccessibilityLabel)
            }

            if let fs = record.fsAssetName {
                Image(fs)
                    .resizable()
                    .scaledToFit()
                    .frame(height: markHeight)
                    .accessibilityLabel(record.fsAccessibilityLabel)
            }
        }
    }
}

private struct CatalogRegionKey: EnvironmentKey {
    static let defaultValue: MaimaiConstants.ServerRegion = .cn
}

extension EnvironmentValues {
    var catalogRegion: MaimaiConstants.ServerRegion {
        get { self[CatalogRegionKey.self] }
        set { self[CatalogRegionKey.self] = newValue }
    }
}

struct ChartTypeBadge: View {
    @Environment(\.catalogRegion) private var catalogRegion
    let isDX: Bool
    var compact: Bool = false

    var body: some View {
        Image(MaimaiConstants.chartTypeAsset(isDX: isDX, region: catalogRegion))
            .resizable()
            .scaledToFit()
            .frame(height: compact ? 13 : 15)
            .accessibilityLabel(isDX ? "DX 谱面" : "标准谱面")
    }
}

struct SongCoverBadgeView: View {
    @Environment(\.colorScheme) private var colorScheme

    enum Size {
        case compact // 56pt
        case list    // 64pt
        case hero    // 112pt

        var dimension: CGFloat {
            switch self {
            case .compact: return 56
            case .list: return 64
            case .hero: return 112
            }
        }

        var cornerRadius: CGFloat {
            switch self {
            case .compact: return AppTheme.Radius.tile
            case .list: return AppTheme.Radius.inset
            case .hero: return AppTheme.Radius.button
            }
        }
    }

    let song: SongData?
    var size: Size = .list
    var borderColor: Color? = nil
    var showCornerTypeBadge: Bool = false
    var onAmbientCover: ((UIImage?) -> Void)? = nil

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size.cornerRadius, style: .continuous)
        ZStack(alignment: .bottomTrailing) {
            CoverImageView(song: song, upgradeToOriginal: size == .hero, onAmbientCover: onAmbientCover)
                .frame(width: size.dimension, height: size.dimension)
                .clipShape(shape)
                .overlay(
                    shape.strokeBorder(borderColor ?? Color.primary.opacity(0.08), lineWidth: borderColor == nil ? 0.5 : 2)
                )
                .shadow(color: size == .hero && colorScheme == .light ? .black.opacity(0.14) : .clear, radius: 6, y: 3)

            if showCornerTypeBadge, let song {
                ChartTypeBadge(isDX: song.isDX, compact: size != .hero)
                    .padding(size == .hero ? 6 : AppTheme.Space.xs)
            }
        }
    }
}

/// 48×48 player avatar: real maimai icon once loaded, name initial while loading / without an icon,
/// `person.fill` when there is no active identity (or the display name yields no initial).
struct PlayerAvatarView: View {
    let identity: PlayerIdentity?

    @ObservedObject var assetChanges = CatalogAssetChanges.shared
    @State private var loadedIcon: (key: CatalogImageRequest<Int?>, image: UIImage)?

    var body: some View {
        let key = CatalogImageRequest(identity: identity?.resolvedIconId, revision: assetChanges.iconRevision)
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.inset, style: .continuous)
        ZStack {
            shape.fill(AppTheme.accent.opacity(0.12))

            if let identity, let initial = identity.avatarInitial {
                Text(initial)
                    .font(AppTheme.Typography.heroTitle)
                    .foregroundStyle(AppTheme.accentText)
            } else {
                Image(systemName: "person.fill")
                    .font(AppTheme.Typography.heroTitle)
                    .foregroundStyle(AppTheme.accentText)
            }

            if let loadedIcon, loadedIcon.key == key {
                Image(uiImage: loadedIcon.image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .frame(width: 48, height: 48)
                    .clipShape(shape)
                    .overlay(shape.strokeBorder(Color.primary.opacity(0.08), lineWidth: 1))
            }
        }
        .frame(width: 48, height: 48)
        .clipShape(shape)
        .accessibilityHidden(true)
        .task(id: key) {
            guard !Task.isCancelled else { return }
            guard let iconId = key.identity, iconId > 0 else {
                loadedIcon = nil
                return
            }
            let fetched = await CoverImageCache.shared.loadPlayerIcon(iconId: iconId)
            guard !Task.isCancelled else { return }
            loadedIcon = fetched.map { (key, $0) }
        }
    }
}

private struct InstantChipButtonStyle: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .onTapGesture {
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    configuration.trigger()
                }
            }
    }
}

struct FilterCapsuleChip: View {
    @Environment(\.colorScheme) private var colorScheme
    let title: String
    let isSelected: Bool
    var selectedColor: Color = AppTheme.accent
    let action: () -> Void

    var body: some View {
        let isDark = colorScheme == .dark
        let fillColor: Color = isSelected
            ? selectedColor
            : (isDark ? Color.white.opacity(0.08) : AppTheme.Palette.hairline.opacity(0.055))
        let strokeColor: Color = isSelected
            ? Color.clear
            : (isDark ? Color.white.opacity(0.14) : AppTheme.Palette.hairline.opacity(0.08))
        let textColor: Color = isSelected ? AppTheme.textOnSolid(selectedColor) : .primary

        Button(action: action) {
            Text(title)
                .font(AppTheme.Typography.tag)
                .foregroundStyle(textColor)
                .lineLimit(1)
                .padding(.horizontal, AppTheme.Space.m)
                .padding(.vertical, 7)
                .background(fillColor, in: Capsule())
                .overlay {
                    Capsule().strokeBorder(strokeColor, lineWidth: 1)
                }
                .contentShape(Capsule())
                .transaction { transaction in
                    transaction.animation = nil
                    transaction.disablesAnimations = true
                }
        }
        .buttonStyle(InstantChipButtonStyle())
        .accessibilityValue(isSelected ? "已选中" : "未选中")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}
