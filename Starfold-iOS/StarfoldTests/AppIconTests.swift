import UIKit
import XCTest
@testable import Starfold

final class AppIconTests: XCTestCase {
    func testAppIconChoicesMatchCompiledBundle() throws {
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String, "Starfold")
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String, "Starfold")
        let version = try XCTUnwrap(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)
        XCTAssertEqual(MaimaiAPI.appUserAgent, "Starfold-iOS/\(version)")
        let choices = AppIconChoice.allCases
        XCTAssertEqual(choices.map(\.title), ["默认", "万花筒", "粉星", "晴空", "双押", "绝赞", "TestFlight", "相信彩虹"])
        XCTAssertNil(choices.first?.alternateName)
        let icons = try XCTUnwrap(Bundle.main.infoDictionary?["CFBundleIcons"] as? [String: Any])
        let primary = try XCTUnwrap(icons["CFBundlePrimaryIcon"] as? [String: Any])
        XCTAssertEqual(primary["CFBundleIconName"] as? String, "AppIcon")
        let alternates = try XCTUnwrap(icons["CFBundleAlternateIcons"] as? [String: Any])
        XCTAssertEqual(Set(alternates.keys), Set(choices.compactMap(\.alternateName)))
        XCTAssertEqual(alternates.count, 7)
        for (name, value) in alternates {
            let icon = try XCTUnwrap(value as? [String: Any])
            XCTAssertEqual(icon["CFBundleIconName"] as? String, name)
        }
    }

    func testInAppPreviewsKeepTheSameArtworkAcrossAppearances() throws {
        for icon in AppIconChoice.allCases {
            let artwork = try [UIUserInterfaceStyle.light, .dark].map { style in
                let traits = UITraitCollection(userInterfaceStyle: style)
                let image = UIImage(named: icon.previewName, in: .main, compatibleWith: traits)
                return try XCTUnwrap(image?.pngData(), icon.rawValue)
            }
            XCTAssertEqual(artwork[0], artwork[1], icon.rawValue)
        }
    }
}
