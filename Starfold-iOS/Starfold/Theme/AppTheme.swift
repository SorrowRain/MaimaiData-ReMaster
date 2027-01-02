import SwiftUI
import UIKit

/// Global design tokens for Starfold.
///
/// Architectural rules:
/// 1. All colors, corner radii, spacing scales, and font styles must come from `AppTheme`.
/// 2. Game-domain colors in `Palette` (difficulty, genre, note types, judgments) match the
///    maimai DX visual identity and must not be altered arbitrarily.
///    Neutral surfaces are a cool-slate family; domain hues stay locked.
/// 3. `Typography` defines semantic text roles rather than one-off view-specific font literals.
enum AppTheme {
    // MARK: - Brand & Accent Colors
    static let accent = Color(hex: 0x1668DC)
    static let accentBright = Color(hex: 0x2B88FF)
    /// Elevated dark-mode blue for text over sheetCard/raised surfaces (`#4EA1FF`).
    static let accentBrightElevated = Color(hex: 0x4EA1FF)
    /// High-contrast brand blue for foreground text (dark mode automatically uses `accentBright`).
    static let accentText = Color.adaptive(light: accent, dark: accentBright)
    static let accentTextElevated = Color.adaptive(light: accent, dark: accentBrightElevated)
    static let favoritePink = Palette.noteBreak
    static let destructive = Color(.systemRed)
    static let warning = Color(.systemOrange)
    static let warningText = Color.adaptive(light: Color(hex: 0x92400E), dark: Color(hex: 0xFBBF24))
    /// Secondary text over the Song Detail hero composition (artist, metadata labels).
    static let heroSecondaryText = Color.adaptive(light: Color(hex: 0x414753), dark: Color(hex: 0xE3E6ED))

    /// Choose the higher-contrast ink on an opaque sRGB domain color.
    static func textOnSolid(_ fill: Color) -> Color {
        let color = fill.resolve(in: EnvironmentValues())
        let luminance = 0.2126 * color.linearRed + 0.7152 * color.linearGreen + 0.0722 * color.linearBlue
        return luminance > 0.179 ? .black : .white
    }

    /// Keep the original hue, with enough contrast on a lightly tinted capsule.
    static func textOnTint(_ tint: Color, isDark: Bool) -> Color {
        if isDark { return tint.brightened(toAtLeast: 1, maxSaturation: 0.42) }
        let color = tint.resolve(in: EnvironmentValues())
        let scale = 0.42 / max(0.42, color.red, color.green, color.blue)
        return Color(red: Double(color.red * scale), green: Double(color.green * scale), blue: Double(color.blue * scale))
    }

    static func cardSurfaceColor(isDark: Bool, surfaceLevel: AppSurfaceLevel, useRaisedSurface: Bool = false) -> Color {
        if !isDark { return Palette.surfaceLight }
        if useRaisedSurface { return Palette.raisedDark }
        return surfaceLevel == .sheet ? Palette.sheetCardDark : Palette.surfaceDark
    }

    static func accentText(for surfaceLevel: AppSurfaceLevel) -> Color {
        surfaceLevel == .sheet ? accentTextElevated : accentText
    }

    // MARK: - Semantic Palette (domain hues are locked; neutral surfaces are cool-slate)
    enum Palette {
        // Notes
        static let noteTap = Color(hex: 0x12B4FF)
        static let noteHold = Color(hex: 0xFF9C24)
        static let noteSlide = Color(hex: 0x2FCA4C)
        static let noteBreak = Color(hex: 0xF43F7E)
        static let noteTouch = ratingPurple

        // Chart / delta
        static let chartRemaster = Color(hex: 0x762D8C)
        /// Solid lavender-white Re:MASTER surface & deep-purple text in dark mode (single source of truth).
        static let remasterDarkFill = Color(hex: 0xECE2F4)
        static let remasterDarkText = Color(hex: 0x43155F)
        static let remasterDarkSubtleFill = Color(hex: 0xECE2F4).opacity(0.20)
        static let remasterDarkSubtleText = Color(hex: 0xF0E8F7)
        static let deltaUp = Color(hex: 0xE53935)
        static let deltaDown = Color(hex: 0x1E8E3E)

        // Judgments
        static let judgePerfect = Color(hex: 0x854400)
        static let judgeGreat = Color(hex: 0xB72267)

        // Rating tool row icons (shared with note / difficulty colors)
        static let ratingPurple = Color(hex: 0x9F51DC)
        static let b35 = Color(hex: 0x7AEDD9)
        static let b15 = Color(hex: 0xF3B1DE)
        static let goalComplete = Color.adaptive(light: statFC, dark: noteSlide)
        static let scoreChange = Color.adaptive(light: chartRemaster, dark: remasterDarkFill)

        // Difficulty fills & readable text
        static let diffBasic = Color(hex: 0x6FD43D)
        static let diffAdvanced = Color(hex: 0xF8B709)
        static let diffExpert = Color(hex: 0xFF818D)
        static let diffMaster = ratingPurple
        static let diffRemaster = Color(hex: 0xCB5EEA)
        static let diffUtage = Color(hex: 0xB12876)
        static let diffBasicText = Color(hex: 0x183C12)
        static let diffAdvancedText = Color(hex: 0x4B3700)
        static let diffExpertText = Color(hex: 0x681B28)
        static let diffBasicDark = Color(hex: 0x025235)
        static let diffAdvancedDark = Color(hex: 0xC7450C)
        static let diffExpertDark = Color(hex: 0xC02138)
        static let diffMasterDark = Color(hex: 0x671B8D)
        static let diffRemasterDark = Color(hex: 0x8C2DD5)
        static let diffOtherDark = Color(hex: 0x053264)

        // Brightened difficulty colors for text/board on dark tinted backgrounds
        static let boardMainBasic = Color(hex: 0x6FE163)
        static let boardMainAdvanced = Color(hex: 0xF8DF3B)
        static let boardMainExpert = Color(hex: 0xFFA0AE)
        static let boardMainMaster = Color(hex: 0xC27FF4)
        static let boardMainRemaster = Color(hex: 0xE5DDEA)

        // Genres: (fill, stroke) and light-mode text
        static let genrePop: (bg: Color, stroke: Color) = (bg: Color(hex: 0xFF9C24), stroke: Color(hex: 0xFFD21F))
        static let genreNico: (bg: Color, stroke: Color) = (bg: Color(hex: 0x12B4FF), stroke: Color(hex: 0x7ED6FF))
        static let genreTouhou: (bg: Color, stroke: Color) = (bg: Color(hex: 0xCA6FEB), stroke: Color(hex: 0xE8A7FF))
        static let genreGame: (bg: Color, stroke: Color) = (bg: Color(hex: 0x287516), stroke: Color(hex: 0xBAFBA3))
        static let genreMaimai: (bg: Color, stroke: Color) = (bg: Color(hex: 0xFF4646), stroke: Color(hex: 0xFFA7A7))
        static let genreUtage: (bg: Color, stroke: Color) = (bg: Color(hex: 0xDC39B8), stroke: diffUtage)
        static let genreOther: (bg: Color, stroke: Color) = (bg: Color(hex: 0x319DF8), stroke: Color(hex: 0x99D1FF))
        static let genrePopText = Color(hex: 0x8A4800)
        static let genreNicoText = Color(hex: 0x055C84)
        static let genreTouhouText = chartRemaster
        static let genreGameText = Color(hex: 0x1C560C)
        static let genreMaimaiText = Color(hex: 0x9A1B1B)
        static let genreUtageText = Color(hex: 0x8F1863)
        static let genreOtherText = Color(hex: 0x125BB8)

        // Checklist stat segment title tints
        static let statSSS = Color(hex: 0xB46900)
        static let statFC = Color(hex: 0x237818)
        static let statAP = Color(hex: 0xC85A00)
        static let statFSD = Color(hex: 0x0A6BA1)

        // Neutral dark & light surfaces (cool-slate)
        static let pageDark = Color(hex: 0x0B0D12)
        static let surfaceDark = Color(hex: 0x171A21)
        static let insetDark = Color(hex: 0x21252E)
        static let sheetDark = Color(hex: 0x10131A)
        static let sheetCardDark = Color(hex: 0x181C24)
        static let sheetInsetDark = Color(hex: 0x222731)
        static let raisedDark = Color(hex: 0x2C313D)

        static let pageLight = Color(hex: 0xEEF0F5)
        static let surfaceLight = Color.white
        static let insetLight = Color(hex: 0xF4F5F9)
        static let sheetLight = Color(hex: 0xEEF0F5)
        static let sheetBackground = Color.adaptive(light: sheetLight, dark: sheetDark)

        static let cardBorderLight = Color.black.opacity(0.04)
        static let cardBorderDark = Color.white.opacity(0.05)

        static let hairline = Color.black
    }

    // MARK: - Spacing & Sizing
    static let pagePadding: CGFloat = 16
    static let cardPadding: CGFloat = 16
    static let compactCardPadding: CGFloat = 12
    static let cardSpacing: CGFloat = 12
    static let itemSpacing: CGFloat = 10
    static let rowMinHeight: CGFloat = 50
    static let controlHitSize: CGFloat = 44
    static let tabBarHeight: CGFloat = 62
    static let tabGroupWidth: CGFloat = 306
    static let tabBarInset: CGFloat = 20

    // MARK: - Corner Radii (Always use .continuous)
    static let brandIconSize: CGFloat = 72
    static let setupColumnWidth: CGFloat = 440
    static let coverGutter: CGFloat = 2
    /// Space each side keeps between neighbouring jackets on the showcase wall.
    static let wallInset: CGFloat = 1

    enum Stroke {
        static let thin: CGFloat = 1
        static let hairline: CGFloat = 1.5
        static let focus: CGFloat = 2
        static let outline: CGFloat = 3
    }

    enum Radius {
        static let micro: CGFloat = 4
        static let card: CGFloat = 16
        static let inset: CGFloat = 12
        static let button: CGFloat = 14
        static let input: CGFloat = 12
        static let badge: CGFloat = 6
        static let tile: CGFloat = 10
        static let chip: CGFloat = 12
    }

    enum IconTileSize {
        static let compact: CGFloat = 24
        static let row: CGFloat = 32
        static let grid: CGFloat = 40
    }

    // MARK: - Spacing Scale
    enum Space {
        static let xxs: CGFloat = 2
        static let xs: CGFloat = 4
        static let s: CGFloat = 8
        static let m: CGFloat = 12
        static let l: CGFloat = 16
        static let xl: CGFloat = 24
    }

    // MARK: - Semantic Typography Hierarchy
    // Visual hierarchy: 44pt Rating > 34pt Metric > 24pt Detail Title > 20pt Hero > 17pt Card Title > 16pt Song Row > 15pt Row / Input > 13pt Cell > 12pt Caption / Inline Action > 11pt Badge
    enum Typography {
        // 0. Screen Anchors (one per screen: 44pt / 34pt / 24pt / 16pt)
        static var ratingHero: Font {
            scaledSystem(size: 44, weight: .bold, relativeTo: .largeTitle).monospacedDigit()
        }
        static let metricHero = Font.largeTitle.weight(.bold).monospacedDigit()
        static var detailHeroTitle: Font {
            scaledSystem(size: 24, weight: .bold, relativeTo: .title2)
        }
        static let songRowTitle = Font.callout.weight(.semibold)
        static let tabSymbol = Font.title2.weight(.medium)

        /// Point sizes without a system text style, still scaled with Dynamic Type.
        private static func scaledSystem(size: CGFloat, weight: UIFont.Weight, relativeTo style: UIFont.TextStyle) -> Font {
            Font(UIFontMetrics(forTextStyle: style).scaledFont(for: .systemFont(ofSize: size, weight: weight)))
        }

        // 1. Hero & Section Headers (20pt / 17pt)
        static let heroTitle = Font.title3.weight(.bold).monospacedDigit()
        static let sectionMetric = Font.headline.weight(.bold).monospacedDigit()
        static let cardTitle = Font.headline.weight(.bold)

        // 2. Row, Button & Input Content (15pt)
        static let songTitle = Font.subheadline.weight(.semibold)
        static let subheadlineBold = Font.subheadline.weight(.bold)
        static let rowTitle = Font.subheadline.weight(.medium)
        static let input = Font.subheadline.weight(.medium).monospacedDigit()
        static let rowMetric = Font.subheadline.weight(.bold).monospacedDigit()
        static let body = Font.subheadline

        // 3. Compact Record Cells & Outside Section Headers (13pt)
        static let bodySecondary = Font.footnote
        static let sectionHeader = Font.footnote.weight(.semibold)
        static let cellTitle = Font.footnote.weight(.semibold)
        static let cellMetric = Font.footnote.weight(.medium).monospacedDigit()

        // 4. Captions, Tags & Inline Actions (12pt)
        static let inlineAction = Font.caption.weight(.semibold)
        static let captionBold = Font.caption.weight(.bold)
        static let tag = Font.caption.weight(.medium)
        static let caption = Font.caption
        static let captionMono = Font.caption.monospacedDigit()
        static let captionMeta = Font.caption.weight(.semibold).monospacedDigit()
        static let captionMetaBold = Font.caption.weight(.bold).monospacedDigit()

        // 5. Compact Badges & Micro Labels (11pt)
        static let badge = Font.caption2.weight(.bold).monospacedDigit()
        static let caption2Bold = Font.caption2.weight(.bold)
        static let caption2Semibold = Font.caption2.weight(.semibold)
        static let caption2 = Font.caption2
    }
}

enum AppSurfaceLevel: Equatable {
    case page
    case sheet
}

private struct AppSurfaceLevelKey: EnvironmentKey {
    static let defaultValue: AppSurfaceLevel = .page
}

extension EnvironmentValues {
    var appSurfaceLevel: AppSurfaceLevel {
        get { self[AppSurfaceLevelKey.self] }
        set { self[AppSurfaceLevelKey.self] = newValue }
    }
}

struct AppPageBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        (colorScheme == .dark ? AppTheme.Palette.pageDark : AppTheme.Palette.pageLight)
            .ignoresSafeArea()
    }
}

extension View {
    func appPageBackground() -> some View {
        background {
            AppPageBackground()
        }
    }

    func appSurfaceLevel(_ level: AppSurfaceLevel) -> some View {
        environment(\.appSurfaceLevel, level)
    }

    func appSheetContainer() -> some View {
        appSurfaceLevel(.sheet)
            .presentationBackground(AppTheme.Palette.sheetBackground)
    }

    /// Cap Dynamic Type size inside dense multi-column grids / badge rows so layout holds cleanly.
    func appDenseDynamicType() -> some View {
        dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }
}
