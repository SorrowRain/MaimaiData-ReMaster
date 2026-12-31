import SwiftUI

extension Bundle {
    static let appVersion = main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0.0"
    static let appBuild = Int(main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "")
    static let appDisplayName = main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String ?? "Starfold"
}

extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}

extension Color {
    /// Appearance-adaptive color resolved by the trait collection.
    static func adaptive(light: Color, dark: Color) -> Color {
        Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(dark) : UIColor(light) })
    }

    /// Same hue with HSB brightness raised to at least `minimum`; saturation optionally capped so
    /// small text keeps >= 4.5:1 against a 22% tint of the base color on dark surfaces.
    func brightened(toAtLeast minimum: CGFloat = 0.85, maxSaturation: CGFloat = 1) -> Color {
        var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        guard UIColor(self).getHue(&h, saturation: &s, brightness: &b, alpha: &a) else { return self }
        return Color(UIColor(hue: h, saturation: min(s, maxSaturation), brightness: max(b, minimum), alpha: a))
    }
}

extension Collection {
    subscript(safe index: Index) -> Element? {
        indices.contains(index) ? self[index] : nil
    }
}

/// Compares dotted version strings component-wise so digit-count changes
/// (e.g. "2026113" vs "20261113") cannot invert the ordering.
enum VersionString {
    static func compare(_ lhs: String, _ rhs: String) -> Int {
        if isNewer(lhs, than: rhs) { return 1 }
        return isNewer(rhs, than: lhs) ? -1 : 0
    }

    static func isNewer(_ candidate: String, than current: String) -> Bool {
        let lhs = candidate.split(separator: ".").map(String.init)
        let rhs = current.split(separator: ".").map(String.init)
        for index in 0..<max(lhs.count, rhs.count) {
            let a = index < lhs.count ? lhs[index] : "0"
            let b = index < rhs.count ? rhs[index] : "0"
            if let ai = Int(a), let bi = Int(b) {
                if ai != bi { return ai > bi }
            } else if a != b {
                return a > b
            }
        }
        return false
    }
}
