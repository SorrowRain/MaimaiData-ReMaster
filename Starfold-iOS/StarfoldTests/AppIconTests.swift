import SwiftUI
import UIKit
import XCTest
@testable import Starfold

final class AppIconTests: XCTestCase {
    @MainActor
    func testSystemLaunchBackgroundMatchesTheFirstPageInBothModes() throws {
        let config = try XCTUnwrap(Bundle.main.object(forInfoDictionaryKey: "UILaunchScreen") as? [String: Any])
        let color = try XCTUnwrap(UIColor(named: try XCTUnwrap(config["UIColorName"] as? String)))
        func components(of color: UIColor) -> [CGFloat] {
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
            XCTAssertTrue(color.getRed(&r, green: &g, blue: &b, alpha: &a))
            return [r, g, b, a]
        }
        for style in [UIUserInterfaceStyle.light, .dark] {
            let traits = UITraitCollection(userInterfaceStyle: style)
            let expected = UIColor(style == .dark ? AppTheme.Palette.pageDark : AppTheme.Palette.pageLight)
            let actual = color.resolvedColor(with: traits)
            for (a, b) in zip(components(of: actual), components(of: expected)) {
                XCTAssertEqual(a, b, accuracy: 0.001)
            }
        }
    }

    func testAppIconChoicesMatchCompiledBundle() throws {
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String, "Starfold")
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String, "Starfold")
        let version = try XCTUnwrap(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)
        XCTAssertEqual(MaimaiAPI.appUserAgent, "Starfold-iOS/\(version)")
        let choices = AppIconChoice.allCases
        XCTAssertEqual(choices.map(\.title), ["默认", "万花筒", "白瓷", "粉星", "晴空", "双押", "绝赞", "TestFlight", "相信彩虹"])
        XCTAssertNil(choices.first?.alternateName)
        let icons = try XCTUnwrap(Bundle.main.infoDictionary?["CFBundleIcons"] as? [String: Any])
        let primary = try XCTUnwrap(icons["CFBundlePrimaryIcon"] as? [String: Any])
        XCTAssertEqual(primary["CFBundleIconName"] as? String, "AppIcon")
        let alternates = try XCTUnwrap(icons["CFBundleAlternateIcons"] as? [String: Any])
        XCTAssertEqual(Set(alternates.keys), Set(choices.compactMap(\.alternateName)))
        XCTAssertEqual(alternates.count, 8)
        for (name, value) in alternates {
            let icon = try XCTUnwrap(value as? [String: Any])
            XCTAssertEqual(icon["CFBundleIconName"] as? String, name)
        }
    }

    func testStartupRestoresTheSelectedIconFromUIKit() {
        XCTAssertEqual(AppIconChoice(alternateName: nil), .levels)
        XCTAssertEqual(AppIconChoice(alternateName: "Unknown"), .levels)
        XCTAssertEqual(AppIconChoice(alternateName: "Porcelain"), .porcelain)
        for icon in AppIconChoice.allCases {
            XCTAssertEqual(AppIconChoice(alternateName: icon.alternateName), icon)
        }
    }

    func testEveryIconHasDistinctLightAndDarkPreviewAssets() throws {
        var previews = Set<Data>()
        for icon in AppIconChoice.allCases {
            for style in [UIUserInterfaceStyle.light, .dark] {
                let traits = UITraitCollection(userInterfaceStyle: style)
                let image = UIImage(named: icon.previewName, in: .main, compatibleWith: traits)
                let data = try XCTUnwrap(image?.pngData(), icon.rawValue)
                XCTAssertTrue(previews.insert(data).inserted, "\(icon.rawValue) \(style)")
            }
        }
    }

    @MainActor
    func testPorcelainPreviewFollowsTheSurroundingColorScheme() throws {
        func rendered(_ scheme: ColorScheme) throws -> Data {
            let preview = AppIconPreview(icon: .porcelain, size: 72).environment(\.colorScheme, scheme)
            return try XCTUnwrap(ImageRenderer(content: preview).uiImage?.pngData())
        }
        XCTAssertNotEqual(try rendered(.light), try rendered(.dark))
    }

    @MainActor
    func testLaunchStatusFollowsTheDownloadDecisionAndBackgroundAction() {
        let setup = CatalogSetup { _ in }
        XCTAssertEqual(setup.phase.launchTitle, "正在读取本地曲库")
        XCTAssertNil(setup.phase.launchDetail)
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertEqual(setup.phase.launchTitle, "下载曲库和曲绘？")
        XCTAssertTrue(setup.phase.launchDetail?.contains("约 35 MB") == true)
        XCTAssertTrue(setup.choose(true))
        XCTAssertEqual(setup.phase.launchTitle, "正在下载曲库和曲绘")
        XCTAssertTrue(setup.phase.launchDetail?.contains("曲库页重试") == true)
        setup.continueInBackground()
        XCTAssertNil(setup.phase.launchTitle)
        XCTAssertNil(setup.phase.launchDetail)
        XCTAssertTrue(setup.enabled)
    }
}
