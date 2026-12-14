import UIKit

/// Fonts used only by the CiRCLE Best50 renderer (never for the app UI).
///
/// - Rounded text (titles/names/footer) now uses the system bold rounded
///   font, an experiment replacing the former 13 MB bundled
///   `ResourceHanRoundedCN-Bold.ttf` (removed from the bundle and from
///   `UIAppFonts`).
/// - `Torus-SemiBold.otf` (PostScript `Torus-SemiBold`) stays bundled for
///   B50 number rendering and is registered through `UIAppFonts`.
enum Best50Fonts {
    static let torusPostScriptName = "Torus-SemiBold"
    static let torusFileName = "Torus-SemiBold.otf"

    /// File names registered in `UIAppFonts`, in registration order.
    static let bundledFontFileNames = [torusFileName]

    /// URL of a bundled font file in the main bundle.
    ///
    /// Fonts currently copy flat into the bundle root; the `Fonts`
    /// subdirectory is also probed so the lookup keeps working if the
    /// project ever switches to a folder reference for `Resources/Fonts`.
    static func bundleURL(forFileName fileName: String) -> URL? {
        let nsFileName = fileName as NSString
        let name = nsFileName.deletingPathExtension
        let ext = nsFileName.pathExtension
        if let url = Bundle.main.url(forResource: name, withExtension: ext) {
            return url
        }
        return Bundle.main.url(forResource: name, withExtension: ext, subdirectory: "Fonts")
    }

    static var torusBundleURL: URL? { bundleURL(forFileName: torusFileName) }

    /// The registered font for a PostScript name, or `nil` when UIKit has no
    /// such font (not bundled / not in `UIAppFonts`).
    static func font(postScriptName: String, size: CGFloat) -> UIFont? {
        UIFont(name: postScriptName, size: size)
    }

    static var isTorusAvailable: Bool {
        font(postScriptName: torusPostScriptName, size: 12) != nil
    }

    /// Rounded Hans-style text at `size`: system bold font with the rounded
    /// design applied, falling back to plain bold system font.
    static func roundedFont(size: CGFloat) -> UIFont {
        let descriptor = UIFont.systemFont(ofSize: size, weight: .bold).fontDescriptor
        if let rounded = descriptor.withDesign(.rounded) {
            return UIFont(descriptor: rounded, size: size)
        }
        return UIFont.boldSystemFont(ofSize: size)
    }

    /// Torus SemiBold at `size`, falling back to bold system font.
    static func torusFont(size: CGFloat) -> UIFont {
        font(postScriptName: torusPostScriptName, size: size)
            ?? UIFont.boldSystemFont(ofSize: size)
    }
}
