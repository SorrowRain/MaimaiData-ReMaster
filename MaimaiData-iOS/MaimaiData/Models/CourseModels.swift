import Foundation

/// Course (段位认定) category: ordinary dani grades vs. true/shin grades.
enum CourseCategory: String, Codable, Equatable, Hashable, Sendable {
    case normal
    case shin
}

/// A single fixed track inside a course, in machine order (Track 1→4).
struct CourseTrack: Codable, Equatable, Hashable, Identifiable, Sendable {
    let songId: Int
    let title: String
    /// Chart difficulty index: `0`=Basic / `1`=Advanced / `2`=Expert /
    /// `3`=Master / `4`=Re:MASTER (aligned with `DifficultyType.rawValue`).
    let difficulty: Int

    var id: String { "\(songId)_\(difficulty)" }
}

/// One dani course (初段 … 里皆传) with its LIFE gauge rules and fixed tracks.
struct CourseSpec: Codable, Equatable, Hashable, Identifiable, Sendable {
    /// Upstream course id, e.g. `601001` (初段) / `601112` (里皆传).
    let id: Int
    /// Player-facing rank aligned with `Best50Renderer.coursePlateAssetName(for:)`:
    /// `1...10` = 初段～十段, `11...20` = 真初段～真十段, `21` = 真皆传, `22` = 里皆传.
    let courseRank: Int
    let name: String
    let category: CourseCategory
    /// Bundled dani-plate WebP name (`b50_ui_dnm_daniplate_XX`).
    let plateAsset: String
    /// Initial LIFE gauge value.
    let life: Int
    /// LIFE recovered after clearing one track.
    let recover: Int
    let greatDamage: Int
    let goodDamage: Int
    let missDamage: Int
    /// Fixed tracks in machine order (Track 1→4).
    let tracks: [CourseTrack]

    var isShin: Bool { category == .shin }

    /// Default-selected course id for a player who already holds
    /// `currentCourseRank`: their next target grade
    /// (`min(courseRank + 1, 22)`; already `22` stays on `22`).
    /// Players without any course record (nil / `0`) default to 十段 (`courseRank == 10`)
    /// because most players aim for 十段 to unlock 真段位.
    static func defaultSelectedId(for currentCourseRank: Int?, in courses: [CourseSpec]) -> Int? {
        guard !courses.isEmpty else { return nil }
        let targetRank: Int
        if let currentCourseRank, (1...22).contains(currentCourseRank) {
            targetRank = min(currentCourseRank + 1, 22)
        } else {
            targetRank = 10
        }
        if let matched = courses.first(where: { $0.courseRank == targetRank }) {
            return matched.id
        }
        if let tenthDan = courses.first(where: { $0.courseRank == 10 }) {
            return tenthDan.id
        }
        return courses.first?.id
    }

    /// Default course when switching into a specific category:
    /// prefers the player's next target if it lives in `category`;
    /// otherwise `.normal` starts at 十段 (10) and `.shin` starts at 真初段 (11).
    static func defaultSelectedId(
        in category: CourseCategory,
        currentCourseRank: Int?,
        courses: [CourseSpec]
    ) -> Int? {
        let inCategory = courses.filter { $0.category == category }
        guard !inCategory.isEmpty else { return nil }

        if let currentCourseRank, (1...22).contains(currentCourseRank) {
            let nextRank = min(currentCourseRank + 1, 22)
            if let nextInCategory = inCategory.first(where: { $0.courseRank == nextRank }) {
                return nextInCategory.id
            }
            if let currentInCategory = inCategory.first(where: { $0.courseRank == currentCourseRank }) {
                return currentInCategory.id
            }
        }

        switch category {
        case .normal:
            return inCategory.first(where: { $0.courseRank == 10 })?.id ?? inCategory.last?.id
        case .shin:
            return inCategory.first(where: { $0.courseRank == 11 })?.id ?? inCategory.first?.id
        }
    }
}

/// The bundled 22-course catalog for 舞萌DX 2027 (Ver.CN1.60).
struct CourseCatalog: Codable, Equatable, Hashable, Identifiable, Sendable {
    let version: String
    let courses: [CourseSpec]

    var id: String { version }

    static let empty = CourseCatalog(version: "", courses: [])

    func courses(in category: CourseCategory) -> [CourseSpec] {
        courses.filter { $0.category == category }
    }

    func course(id: Int) -> CourseSpec? {
        courses.first(where: { $0.id == id })
    }

    func course(courseRank: Int) -> CourseSpec? {
        courses.first(where: { $0.courseRank == courseRank })
    }
}

/// Loads the bundled `courses_cn_2027.json` catalog, caching the main-bundle
/// decode in memory. Tests may decode from arbitrary `Data` or a custom
/// `Bundle` instead of the app bundle.
enum CourseCatalogLoader {
    static let resourceName = "courses_cn_2027"

    private static let lock = NSLock()
    private static var cachedCatalog: CourseCatalog?

    /// Shared catalog from `Bundle.main` (decoded once, then cached).
    /// Returns `.empty` if the bundled resource is missing or undecodable.
    static func loadDefault() -> CourseCatalog {
        load(bundle: .main)
    }

    /// Catalog from the given bundle; the main-bundle result is cached.
    /// Returns `.empty` if the resource is missing or undecodable.
    static func load(bundle: Bundle) -> CourseCatalog {
        let isMainBundle = bundle === Bundle.main
        if isMainBundle {
            lock.lock()
            let cached = cachedCatalog
            lock.unlock()
            if let cached { return cached }
        }

        let catalog: CourseCatalog
        if let url = bundle.url(forResource: resourceName, withExtension: "json"),
           let data = try? Data(contentsOf: url),
           let decoded = try? load(data: data) {
            catalog = decoded
        } else {
            catalog = .empty
        }

        if isMainBundle {
            lock.lock()
            cachedCatalog = catalog
            lock.unlock()
        }
        return catalog
    }

    /// Decodes a catalog from raw JSON data (used by tests / previews).
    static func load(data: Data) throws -> CourseCatalog {
        try JSONDecoder().decode(CourseCatalog.self, from: data)
    }
}
