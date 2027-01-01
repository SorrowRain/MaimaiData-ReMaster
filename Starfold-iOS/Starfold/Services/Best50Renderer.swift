import UIKit

/// CiRCLE-style Best 50 offscreen renderer.
///
/// Layout and asset placement mirror the upstream Yuri-YuzuChaN bot
/// (`up_img_best50.py` / `up_base.py` / `up_assets.py`, commit
/// 2b2e932994a581fd7115385ba727554d8682b37e) on a logical 1400x1600 canvas,
/// rendered at scale 2 (2800x3200 opaque PNG) for the existing preview /
/// save-to-album pipeline. Static CiRCLE art ships as WebP files under
/// `B50Assets/` in the bundle; the player's own icon / nameplate come from
/// the persistent `CoverImageCache`, and trophy metadata from the
/// persistent `TrophyMetadataCache` (network only on a cache miss).
enum Best50Renderer {
    // MARK: - Canvas geometry (upstream logical pixels)

    private static let canvasWidth: CGFloat = 1400
    private static let canvasHeight: CGFloat = 1600
    private static let b35StartY: CGFloat = 235
    private static let b15StartY: CGFloat = 1085
    private static let columnStep: CGFloat = 276
    private static let rowStep: CGFloat = 114
    private static let startX: CGFloat = 16

    // MARK: - Entry point

    struct RenderResult {
        let image: UIImage
        let missingCoverCount: Int
        let trophyBackfill: (name: String, color: String)?
    }

    private enum PrefetchedAsset: Sendable {
        case cover(Int, UIImage?, needsOrigin: Bool)
        case icon(UIImage?)
        case plate(UIImage?)
        case trophy((name: String, color: String)?)
        case deadline
    }

    /// Only an ordinary first-pass miss can enter the origin queue.
    static func prefetchCover<Image>(
        allowLegacyNetwork: Bool, load: () async throws -> Image?
    ) async -> (image: Image?, needsOrigin: Bool) {
        do {
            let image = try await load()
            try Task.checkCancellation()
            return (image, image == nil && !allowLegacyNetwork)
        } catch {
            return (nil, false)
        }
    }

    static func render(
        playerName: String,
        songsById: [Int: SongData],
        b35: [ProberRecord],
        b15: [ProberRecord],
        region: MaimaiConstants.ServerRegion = .cn,
        decoration: PlayerDecoration = PlayerDecoration(),
        onProgress: (Int, Int) async -> Void = { _, _ in }
    ) async -> RenderResult? {
        let b35 = Array(b35.prefix(35))
        let b15 = Array(b15.prefix(15))
        let records = b35 + b15
        guard !records.isEmpty, !Task.isCancelled else { return nil }

        let started = ContinuousClock.now
        let deadline = started + .seconds(12)
        let cdnBudget = CatalogImageBudget(deadline: started + .seconds(4))
        let localBudget = CatalogImageBudget(deadline: started)
        // All artwork in this render shares one retry per failed catalog resource.
        let retry = CatalogAssetRetry()
        let coverCounts = records.reduce(into: [Int: Int]()) { $0[$1.songId, default: 0] += 1 }
        var seenIds: Set<Int> = []
        let uniqueIds = records.map(\.songId).filter { seenIds.insert($0).inserted }
        var completed = 0
        var covers: [Int: UIImage] = [:]
        var iconImage: UIImage?
        var plateImage: UIImage?
        var fetchedTrophy: (name: String, color: String)?

        // One wall-clock budget for the entire prefetch, including queued covers and decorations.
        // B50 bypasses shared in-flight jobs so cancellation reaches its URLSession requests.
        await withTaskGroup(of: PrefetchedAsset.self) { group in
            defer { group.cancelAll() }
            group.addTask {
                try? await Task.sleep(until: deadline, clock: .continuous)
                return .deadline
            }
            group.addTask {
                let image = if let id = decoration.positiveIconId {
                    await CoverImageCache.shared.loadPlayerIcon(iconId: id, coalescing: false, retry: retry,
                                                               cdnBudget: cdnBudget)
                } else { nil as UIImage? }
                return .icon(image)
            }
            group.addTask {
                let image = if let id = decoration.positiveNameplateId {
                    await CoverImageCache.shared.loadPlayerPlate(plateId: id, coalescing: false, retry: retry,
                                                                cdnBudget: cdnBudget)
                } else { nil as UIImage? }
                return .plate(image)
            }
            let needsTrophy = cleaned(decoration.trophyName) == nil || validTrophyColorKey(decoration.trophyColor) == nil
            group.addTask { .trophy(await trophyMetadata(id: needsTrophy ? decoration.positiveTrophyId : nil)) }

            var waiting = uniqueIds.makeIterator()
            var misses: [Int] = []
            var nextMiss = 0
            func enqueueCover() -> Bool {
                guard !Task.isCancelled, ContinuousClock.now < deadline else { return false }
                let id: Int
                let tryOrigin: Bool
                if let firstPass = waiting.next() {
                    id = firstPass
                    tryOrigin = false
                } else if nextMiss < misses.count {
                    // Protect all queued local reads from a stalled legacy origin.
                    id = misses[nextMiss]
                    nextMiss += 1
                    tryOrigin = true
                } else {
                    return false
                }
                let song = songsById[id]
                return group.addTaskUnlessCancelled {
                    guard let song else { return .cover(id, nil, needsOrigin: false) }
                    let result = await prefetchCover(allowLegacyNetwork: tryOrigin) {
                        try await CoverImageCache.shared.loadCoverChecked(
                            song: song, coalescing: false, maxPixelSize: 200, retry: retry,
                            cdnBudget: tryOrigin ? localBudget : cdnBudget, allowLegacyNetwork: tryOrigin
                        )
                    }
                    return .cover(id, result.image, needsOrigin: result.needsOrigin)
                }
            }
            var pending = 3
            for _ in 0..<8 where enqueueCover() { pending += 1 }
            while pending > 0, !Task.isCancelled, let asset = await group.next() {
                pending -= 1
                switch asset {
                case let .cover(id, image, needsOrigin):
                    if needsOrigin {
                        misses.append(id)
                    } else {
                        covers[id] = image
                        completed += coverCounts[id, default: 0]
                        await onProgress(completed, records.count)
                    }
                    if enqueueCover() { pending += 1 }
                case let .icon(image): iconImage = image
                case let .plate(image): plateImage = image
                case let .trophy(metadata): fetchedTrophy = metadata
                case .deadline: return
                }
            }
        }
        guard !Task.isCancelled else { return nil }
        if completed < records.count { await onProgress(records.count, records.count) }
        guard !Task.isCancelled else { return nil }
        let trophy = resolveTrophy(decoration: decoration, fetched: fetchedTrophy)
        let trophyBackfill = if let fetchedTrophy, let name = trophy.name,
                                let color = validTrophyColorKey(decoration.trophyColor) ?? validTrophyColorKey(fetchedTrophy.color) {
            (name: name, color: color)
        } else { nil as (name: String, color: String)? }
        let frozenCovers = covers
        let frozenIcon = iconImage
        let frozenPlate = plateImage
        let image = await Task.detached(priority: .userInitiated) {
            drawBest50Canvas(
                playerName: playerName,
                covers: frozenCovers,
                songsById: songsById,
                b35: b35,
                b15: b15,
                decoration: decoration,
                iconImage: frozenIcon,
                plateImage: frozenPlate,
                trophy: trophy,
                region: region
            )
        }.value
        guard !Task.isCancelled else { return nil }
        return RenderResult(image: image, missingCoverCount: records.filter { covers[$0.songId] == nil }.count,
                            trophyBackfill: trophyBackfill)
    }

    /// Trophy resolution order: persistent cache (when complete) → network
    /// fetch via the shared session (which stores into the cache) → stale
    /// cached entry as a last resort before the rainbow fallback text.
    private static func trophyMetadata(id: Int?) async -> (name: String, color: String)? {
        guard let id else { return nil }
        let cached = TrophyMetadataCache.shared.metadata(for: id)
        if let cached, cleaned(cached.name) != nil, validTrophyColorKey(cached.color) != nil {
            return (name: cached.name, color: cached.color)
        }
        if let fetched = await PlayerDecoration.fetchTrophy(id: id) {
            return fetched
        }
        if let cached {
            return (name: cached.name, color: cached.color)
        }
        return nil
    }

    // MARK: - Trophy resolution

    /// Pure-offline draw input: callers (including XCTest screenshot tests)
    /// can supply a trophy directly instead of going through the network fetch.
    struct ResolvedTrophy {
        /// Real trophy name, or `nil` when only the rating decomposition fits.
        let name: String?
        /// Validated shougou color key (`normal`/`bronze`/`silver`/`gold`/`rainbow`).
        let colorKey: String
        var usesFallbackText: Bool { name == nil }
    }

    static func cleaned(_ value: String?) -> String? {
        guard let value else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    static func validTrophyColorKey(_ raw: String?) -> String? {
        guard let raw = cleaned(raw)?.lowercased() else { return nil }
        switch raw {
        case "normal", "bronze", "silver", "gold", "rainbow":
            return raw
        default:
            return nil
        }
    }

    static func resolveTrophy(
        decoration: PlayerDecoration,
        fetched: (name: String, color: String)?
    ) -> ResolvedTrophy {
        var name = cleaned(decoration.trophyName)
        var color = validTrophyColorKey(decoration.trophyColor)
        if let fetched {
            if name == nil {
                name = cleaned(fetched.name)
            }
            if color == nil {
                color = validTrophyColorKey(fetched.color)
            }
        }
        if let name {
            return ResolvedTrophy(name: name, colorKey: color ?? "rainbow")
        }
        // No trustworthy trophy metadata: Rainbow bar + B35/B15 decomposition.
        return ResolvedTrophy(name: nil, colorKey: "rainbow")
    }

    // MARK: - Bundled CiRCLE Sprites (WebP)

    /// URL of a bundled CiRCLE sprite, shipped as a standalone WebP file
    /// under `B50Assets/` (a folder reference, so `actool` never compiles
    /// it into `Assets.car`). Falls back to a bundle-root lookup in case
    /// the folder reference is ever flattened.
    static func webPBundleURL(for spriteName: String) -> URL? {
        Bundle.main.url(forResource: spriteName, withExtension: "webp", subdirectory: "B50Assets")
            ?? Bundle.main.url(forResource: spriteName, withExtension: "webp")
    }

    /// Loads a `b50_*` sprite from its bundled WebP file; non-CiRCLE names
    /// (retained asset-catalog digits/placeholders) return `nil` here and
    /// are served by `UIImage(named:)` at the call site.
    static func loadB50Sprite(named spriteName: String) -> UIImage? {
        guard spriteName.hasPrefix("b50_"),
              let url = webPBundleURL(for: spriteName) else { return nil }
        return UIImage(contentsOfFile: url.path)
    }

    // MARK: - Fonts

    // Fonts come from the shared `Best50Fonts` helper (`_sy` rounded Han for
    // titles/names/footer, `_tb` Torus for numbers), matching upstream.
    private struct CanvasFonts {
        let han14: UIFont
        let han20: UIFont
        let torus13: UIFont
        let torus14: UIFont
        let torus15: UIFont
        let torus30: UIFont

        init() {
            han14 = Best50Fonts.roundedFont(size: 14)
            han20 = Best50Fonts.roundedFont(size: 20)
            torus13 = Best50Fonts.torusFont(size: 13)
            torus14 = Best50Fonts.torusFont(size: 14)
            torus15 = Best50Fonts.torusFont(size: 15)
            torus30 = Best50Fonts.torusFont(size: 30)
        }

        func rounded(size: CGFloat) -> UIFont {
            Best50Fonts.roundedFont(size: size)
        }
    }

    // MARK: - Canvas

    /// Pure offline renderer: draws only from the supplied covers / icon /
    /// plate / trophy inputs (plus bundled `b50_*` sprites) and performs no
    /// network fetch, so device XCTest screenshot tests can call it directly.
    static func drawBest50Canvas(
        playerName: String,
        covers: [Int: UIImage],
        songsById: [Int: SongData],
        b35: [ProberRecord],
        b15: [ProberRecord],
        decoration: PlayerDecoration,
        iconImage: UIImage?,
        plateImage: UIImage?,
        trophy: ResolvedTrophy,
        region: MaimaiConstants.ServerRegion = .cn
    ) -> UIImage {
        let totalSize = CGSize(width: canvasWidth, height: canvasHeight)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2.0
        format.opaque = true
        // Pin the canvas to the standard 8-bit range: the automatic range
        // round-trips through a wide-gamut space and the exported PNG came
        // back with alpha 253...255 instead of fully opaque.
        format.preferredRange = .standard

        // Per-render sprite cache: sheet art (e.g. difficulty backgrounds,
        // dxrating plates) is drawn dozens of times per canvas, so each
        // WebP is decoded from disk at most once per render.
        var spriteCache: [String: UIImage] = [:]
        func sprite(_ name: String) -> UIImage? {
            if let cached = spriteCache[name] { return cached }
            let img = Self.loadB50Sprite(named: name) ?? UIImage(named: name)
            guard let img else { return nil }
            spriteCache[name] = img
            return img
        }
        func drawSprite(_ name: String, in rect: CGRect) {
            sprite(name)?.draw(in: rect)
        }

        let fonts = CanvasFonts()
        let placeholderCover = sprite("song_jacket_placeholder")

        // Public/offline callers may hand over more records than fit the
        // canvas; only the first 35 / 15 are drawn (and totalled), never sorted.
        let visibleB35 = Array(b35.prefix(35))
        let visibleB15 = Array(b15.prefix(15))
        let renderer = UIGraphicsImageRenderer(size: totalSize, format: format)
        return renderer.image { _ in
            // Opaque base first, then the background art over it: every
            // pixel starts at alpha 255, so no semi-transparent canvas edge
            // (or translucent background art) can leak into the PNG.
            UIColor(red: 36.0 / 255, green: 28.0 / 255, blue: 74.0 / 255, alpha: 1).setFill()
            UIRectFill(CGRect(origin: .zero, size: totalSize))
            // Background (bundled CiRCLE art, drawn full-canvas)
            if let bg = sprite("b50_b50") {
                bg.draw(in: CGRect(origin: .zero, size: totalSize))
            }

            let oldRating = visibleB35.reduce(0) { $0 + $1.computedRating }
            let newRating = visibleB15.reduce(0) { $0 + $1.computedRating }
            let totalRating = oldRating + newRating

            // ---- Header ----
            // Top logo by region (CN 2027 vs CiRCLE PLUS), aspect-fit centered.
            // The CN 2027 box is exactly as tall as the player plate
            // (y=60, height=130), so its top/bottom edges align flush with
            // the plate; overseas regions keep their shorter CiRCLE PLUS box.
            let logoRect = headerLogoRect(for: region)
            if let logoImage = sprite(b50LogoSpriteName(for: region)) {
                logoImage.draw(in: aspectFitRect(of: logoImage.size, in: logoRect))
            }

            if let plateImage {
                plateImage.draw(in: playerPlateRect)
            } else {
                drawSprite("b50_ui_plate_550101", in: playerPlateRect)
            }

            if let iconImage {
                iconImage.draw(in: CGRect(x: 305, y: 65, width: 120, height: 120))
            } else {
                drawSprite("b50_ui_icon_509506", in: CGRect(x: 305, y: 65, width: 120, height: 120))
            }

            let showsStar = totalRating >= 14000
            let ratingPlateSize = CGSize(width: showsStar ? 170 : 186, height: 35)
            drawSprite(
                "b50_ui_cmn_dxrating_\(ratingPlateName(for: totalRating))",
                in: CGRect(x: 435, y: 72, width: ratingPlateSize.width, height: ratingPlateSize.height)
            )
            if showsStar, let star = ratingStar(for: totalRating) {
                sprite("b50_ui_cmn_dxrating_star_\(star)")?.draw(in: CGRect(x: 590, y: 72, width: 21, height: 35))
            }

            let digitX: CGFloat = showsStar ? 515 : 520
            let digitY: CGFloat = showsStar ? 82 : 80
            let digitGap: CGFloat = showsStar ? 13 : 15
            let digitSize = CGSize(width: showsStar ? 14 : 17, height: showsStar ? 17 : 20)
            for (offset, character) in String(format: "%05d", max(totalRating, 0)).enumerated() {
                let digit = String(character)
                sprite("player_num_drating_\(digit)")?.draw(
                    in: CGRect(
                        x: digitX + digitGap * CGFloat(offset),
                        y: digitY,
                        width: digitSize.width,
                        height: digitSize.height
                    )
                )
            }

            // Fixed white name strip (435,115) 272x42, then course / class plates.
            // `nil` ranks are skipped; a legal 0 still draws the `_00` plate.
            drawSprite("b50_name", in: CGRect(x: 435, y: 115, width: 272, height: 42))
            let courseAssetName = decoration.courseRank.flatMap { coursePlateAssetName(for: $0) }
            if let courseAssetName {
                drawSprite(courseAssetName, in: CGRect(x: 625, y: 120, width: 80, height: 32))
            }
            if let classAssetName = decoration.classRank.flatMap({ classPlateAssetName(for: $0) }) {
                drawSprite(classAssetName, in: CGRect(x: 620, y: 60, width: 90, height: 54))
            }

            // Trophy bar + centered title.
            drawSprite(
                "b50_ui_cmn_shougou_\(trophy.colorKey)",
                in: CGRect(x: 435, y: 160, width: 270, height: 27)
            )
            let trophyFont = trophy.usesFallbackText ? fonts.torus14 : fonts.han14
            let trophyText = truncatedText(
                trophy.name ?? "B35: \(oldRating) + B15: \(newRating) = \(totalRating)",
                font: trophyFont,
                maxWidth: 270 - 20
            )
            drawAnchoredText(
                trophyText,
                at: CGPoint(x: 570, y: 172),
                anchorMiddle: true,
                font: trophyFont,
                color: .black
            )

            // Player name starts at x=445 inside the white strip; keep it clear
            // of the course plate when one is drawn, otherwise fit the strip.
            let nameMaxWidth: CGFloat = courseAssetName == nil ? 272 - 10 - 8 : 625 - 445 - 6
            let displayPlayerName = truncatedText(playerName, font: fonts.han20, maxWidth: nameMaxWidth)
            drawAnchoredText(displayPlayerName, at: CGPoint(x: 445, y: 135), anchorMiddle: false, font: fonts.han20, color: .black)

            drawFooter(fonts: fonts)

            // ---- Score cards ----
            drawScoreCards(
                visibleB35,
                startY: b35StartY,
                covers: covers,
                songsById: songsById,
                sprite: sprite,
                fonts: fonts,
                placeholderCover: placeholderCover
            )
            drawScoreCards(
                visibleB15,
                startY: b15StartY,
                covers: covers,
                songsById: songsById,
                sprite: sprite,
                fonts: fonts,
                placeholderCover: placeholderCover
            )
        }
    }

    private static func drawFooter(fonts: CanvasFonts) {
        let text = "Designed by Yuri-YuzuChaN & BlueDeer233. Generated by \(Bundle.appDisplayName)"
        let pink = UIColor(red: 249.0 / 255, green: 62.0 / 255, blue: 172.0 / 255, alpha: 1)
        let strokePixels: CGFloat = 5
        var fontSize: CGFloat = 22
        // Shrink only as far as needed so the centered line (stroke included)
        // is never clipped by the 1400-wide canvas.
        while fontSize > 12 {
            let font = fonts.rounded(size: fontSize)
            let measured = (text as NSString).size(withAttributes: [.font: font])
            if measured.width + strokePixels * 2 <= canvasWidth - 4 {
                break
            }
            fontSize -= 1
        }
        let font = fonts.rounded(size: fontSize)
        drawAnchoredText(
            text,
            at: CGPoint(x: 700, y: 1570),
            anchorMiddle: true,
            font: font,
            color: pink,
            strokeColor: .white,
            strokePixels: strokePixels
        )
    }

    /// PIL-style anchored text: `anchorMiddle` = "mm" (centered both axes),
    /// otherwise "lm" (left edge, vertically centered on the point).
    private static func drawAnchoredText(
        _ text: String,
        at point: CGPoint,
        anchorMiddle: Bool,
        font: UIFont,
        color: UIColor,
        strokeColor: UIColor? = nil,
        strokePixels: CGFloat = 0
    ) {
        let attrs: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: color,
        ]
        let size = (text as NSString).size(withAttributes: attrs)
        let origin = CGPoint(
            x: anchorMiddle ? point.x - size.width / 2 : point.x,
            y: point.y - size.height / 2
        )
        if let strokeColor {
            // PIL-style two passes at the same origin: first the stroke
            // alone, then the complete fill on top. A single negative
            // strokeWidth pass lets UIKit centre the stroke on the glyph
            // outline, so the inner half of the stroke paints over (and
            // for thin strokes entirely hides) the fill. UIKit centres
            // the stroke on the outline, so a total width of
            // 2 * strokePixels puts strokePixels outside the glyph,
            // matching PIL's absolute stroke_width.
            var strokeAttrs = attrs
            strokeAttrs[.foregroundColor] = strokeColor
            strokeAttrs[.strokeColor] = strokeColor
            strokeAttrs[.strokeWidth] = strokePixels * 2 / font.pointSize * 100
            (text as NSString).draw(at: origin, withAttributes: strokeAttrs)
        }
        (text as NSString).draw(at: origin, withAttributes: attrs)
    }

    // MARK: - Score cards

    private static let difficultyBackgroundNames = [
        "b50_b50_score_basic",
        "b50_b50_score_advanced",
        "b50_b50_score_expert",
        "b50_b50_score_master",
        "b50_b50_score_remaster",
    ]

    /// Upstream difficulty text colors (white, white, white, white, purple).
    private static let difficultyTextColors: [UIColor] = [
        .white, .white, .white, .white,
        UIColor(red: 138.0 / 255, green: 0, blue: 226.0 / 255, alpha: 1),
    ]

    /// Upstream song-id text colors per difficulty.
    private static let idTextColors: [UIColor] = [
        UIColor(red: 129.0 / 255, green: 217.0 / 255, blue: 85.0 / 255, alpha: 1),
        UIColor(red: 245.0 / 255, green: 189.0 / 255, blue: 21.0 / 255, alpha: 1),
        UIColor(red: 255.0 / 255, green: 129.0 / 255, blue: 141.0 / 255, alpha: 1),
        UIColor(red: 159.0 / 255, green: 81.0 / 255, blue: 220.0 / 255, alpha: 1),
        UIColor(red: 138.0 / 255, green: 0, blue: 226.0 / 255, alpha: 1),
    ]

    private static func drawScoreCards(
        _ records: [ProberRecord],
        startY: CGFloat,
        covers: [Int: UIImage],
        songsById: [Int: SongData],
        sprite: (String) -> UIImage?,
        fonts: CanvasFonts,
        placeholderCover: UIImage?
    ) {
        for (index, record) in records.enumerated() {
            let row = index / 5
            let col = index % 5
            let x = startX + CGFloat(col) * columnStep
            let y = startY + CGFloat(row) * rowStep
            let origin = CGPoint(x: x, y: y)
            let difficultyIndex = min(max(record.levelIndex, 0), 4)

            sprite(difficultyBackgroundNames[difficultyIndex])?
                .draw(in: CGRect(origin: origin, size: CGSize(width: 264, height: 109)))

            if let cover = covers[record.songId] ?? placeholderCover {
                drawCenterCropped(cover, in: CGRect(x: x + 12, y: y + 12, width: 75, height: 75))
            }

            let typeName = record.type.uppercased() == MaimaiConstants.chartTypeDX ? "b50_dx" : "b50_sd"
            sprite(typeName)?.draw(in: CGRect(x: x + 51, y: y + 91, width: 37, height: 14))

            if let rankName = circleRankAssetName(for: record.rate) {
                sprite(rankName)?.draw(in: CGRect(x: x + 92, y: y + 78, width: 63, height: 28))
            }

            if let fcName = comboIconAssetName(record.fc, kind: "combo") {
                sprite(fcName)?.draw(in: CGRect(x: x + 154, y: y + 77, width: 34, height: 34))
            }
            if let fsName = comboIconAssetName(record.fs, kind: "sync") {
                sprite(fsName)?.draw(in: CGRect(x: x + 185, y: y + 77, width: 34, height: 34))
            }

            // DX score text + star only when both the chart note count and a
            // recorded DX score are trustworthy; never fabricate either.
            if let maxDXScore = maxDXScore(for: record, songsById: songsById), record.dxScore > 0, record.dxScore <= maxDXScore {
                let percent = Double(record.dxScore) / Double(maxDXScore) * 100
                if let star = dxStar(forPercent: percent) {
                    sprite("b50_ui_gam_gauge_dxscoreicon_0\(star)")?
                        .draw(in: CGRect(x: x + 217, y: y + 80, width: 47, height: 26))
                }
                drawAnchoredText(
                    "\(record.dxScore)/\(maxDXScore)",
                    at: CGPoint(x: x + 219, y: y + 65),
                    anchorMiddle: true,
                    font: fonts.torus15,
                    color: difficultyTextColors[difficultyIndex]
                )
            }

            if record.songId > 0 {
                drawAnchoredText(
                    "\(record.songId)",
                    at: CGPoint(x: x + 26, y: y + 98),
                    anchorMiddle: true,
                    font: fonts.torus13,
                    color: idTextColors[difficultyIndex]
                )
            }

            drawAnchoredText(
                truncatedTitle(record.title, font: fonts.han14, maxWidth: 264 - 93 - 8),
                at: CGPoint(x: x + 93, y: y + 14),
                anchorMiddle: false,
                font: fonts.han14,
                color: difficultyTextColors[difficultyIndex]
            )
            drawAnchoredText(
                String(format: "%.4f%%", record.achievements),
                at: CGPoint(x: x + 93, y: y + 38),
                anchorMiddle: false,
                font: fonts.torus30,
                color: difficultyTextColors[difficultyIndex]
            )
            drawAnchoredText(
                "\(String(format: "%.1f", record.ds)) -> \(record.computedRating)",
                at: CGPoint(x: x + 93, y: y + 65),
                anchorMiddle: false,
                font: fonts.torus15,
                color: difficultyTextColors[difficultyIndex]
            )
        }
    }

    /// Theoretical DX maximum (`resolved chart.totalNotes * 3`).
    static func maxDXScore(for record: ProberRecord, songsById: [Int: SongData]) -> Int? {
        guard let song = songsById[record.songId],
              let chartIndex = song.chartArrayIndex(forRecordLevelIndex: record.levelIndex) else {
            return nil
        }
        let resolvedCharts = song.resolvedCharts
        guard chartIndex < resolvedCharts.count else { return nil }
        let totalNotes = resolvedCharts[chartIndex].totalNotes
        return totalNotes > 0 ? totalNotes * 3 : nil
    }

    /// DX Score star thresholds (85/90/93/95/97%), upstream `dx_score` mapping.
    static func dxStar(forPercent percent: Double) -> Int? {
        switch percent {
        case 97...:
            return 5
        case 95...:
            return 4
        case 93...:
            return 3
        case 90...:
            return 2
        case 85...:
            return 1
        default:
            return nil
        }
    }

    // MARK: - Header logo

    /// Bundled B50 header logo per region: CN uses the 2027 logo
    /// (`b50_logo_cn.webp`); JP/INTL keep the CiRCLE PLUS logo (`b50_logo.webp`).
    static func b50LogoSpriteName(for region: MaimaiConstants.ServerRegion) -> String {
        region == .cn ? "b50_logo_cn" : "b50_logo"
    }

    /// Player plate rect (top `y=60`, height `130`, bottom `y=190`).
    static let playerPlateRect = CGRect(x: 300, y: 60, width: 800, height: 130)

    /// Header logo box per region. The CN 2027 box shares the plate's exact
    /// top and height (`y=60`, height `130`), so the 4:3 CN logo aspect-fits
    /// flush between the plate's top and bottom edges; JP/INTL keep the
    /// original shorter CiRCLE PLUS box.
    static func headerLogoRect(for region: MaimaiConstants.ServerRegion) -> CGRect {
        region == .cn
            ? CGRect(x: 14, y: 60, width: 272, height: 130)
            : CGRect(x: 14, y: 60, width: 249, height: 120)
    }

    /// Largest rect with `imageSize`'s aspect ratio that fits `rect`, centered.
    static func aspectFitRect(of imageSize: CGSize, in rect: CGRect) -> CGRect {
        guard imageSize.width > 0, imageSize.height > 0 else { return rect }
        let scale = min(rect.width / imageSize.width, rect.height / imageSize.height)
        let size = CGSize(width: imageSize.width * scale, height: imageSize.height * scale)
        return CGRect(
            x: rect.midX - size.width / 2,
            y: rect.midY - size.height / 2,
            width: size.width,
            height: size.height
        )
    }

    // MARK: - Asset naming

    /// CiRCLE rank badge (`rank_circle_*`, 14 ratings) for a record rate.
    /// Accepts both the short keys (`sp`, `sssp`) and `+` spellings.
    static func circleRankAssetName(for rate: String) -> String? {
        let key = rate.lowercased().replacingOccurrences(of: "+", with: "p")
        let valid: Set<String> = [
            "d", "c", "b", "bb", "bbb", "a", "aa", "aaa",
            "s", "sp", "ss", "ssp", "sss", "sssp",
        ]
        guard valid.contains(key) else { return nil }
        return "rank_circle_\(key)"
    }

    /// FC (`fc`/`fcp`/`ap`/`app`) and sync (`fs`/`fsp`/`fsd`/`fsdp`/`sync`)
    /// status icons, normalizing `+` spellings and the `fdx` aliases.
    static func comboIconAssetName(_ raw: String, kind: String) -> String? {
        var key = raw.lowercased().replacingOccurrences(of: "+", with: "p")
        if key == "fdx" { key = "fsd" }
        if key == "fdxp" { key = "fsdp" }
        let valid: Set<String> = kind == "combo"
            ? ["fc", "fcp", "ap", "app"]
            : ["fs", "fsp", "fsd", "fsdp", "sync"]
        guard valid.contains(key) else { return nil }
        return "b50_ui_mss_mbase_icon_\(key)"
    }

    /// Header rating plate number. Rates >= 16000 saturate at plate 12
    /// (upstream CiRCLE falls back to 11 at >= 17000; deliberately not kept).
    static func ratingPlateName(for rating: Int) -> String {
        let thresholds: [(limit: Int, plate: String)] = [
            (1000, "01"), (2000, "02"), (4000, "03"), (7000, "04"),
            (10000, "05"), (12000, "06"), (13000, "07"), (14000, "08"),
            (14500, "09"), (15000, "10"),
        ]
        for threshold in thresholds where rating < threshold.limit {
            return threshold.plate
        }
        return rating < 16000 ? "11" : "12"
    }

    /// Header rating-plate star (only drawn at rating >= 14000).
    static func ratingStar(for rating: Int) -> String? {
        let thresholds = [14000, 14250, 14500, 14750, 15000, 15250, 15500, 15750, 16000, 16250, 16500, 16750]
        let starMap = [1, 2, 1, 2, 1, 2, 3, 4, 1, 2, 3, 4]
        var count = 0
        for threshold in thresholds where threshold <= rating {
            count += 1
        }
        let index = count - 1
        guard starMap.indices.contains(index) else { return nil }
        return String(format: "0%d", starMap[index])
    }

    /// Course (`daniplate`) asset for a raw course rank, applying the
    /// upstream `<=10` / `+1` mapping. `nil` ranks never reach here; a legal
    /// `0` maps to `_00`, out-of-art-range values yield `nil` (skip).
    static func coursePlateAssetName(for courseRank: Int) -> String? {
        // Range-check before the +1 shift so extreme ranks (e.g. Int.max)
        // return nil instead of trapping on overflow; 22 maps to _23.
        guard (0...22).contains(courseRank) else { return nil }
        let assetIndex = courseRank <= 10 ? courseRank : courseRank + 1
        return String(format: "b50_ui_dnm_daniplate_%02d", assetIndex)
    }

    /// Class (`FBR_Class`) asset; legal range is `0...25` (`_00` included).
    static func classPlateAssetName(for classRank: Int) -> String? {
        guard (0...25).contains(classRank) else { return nil }
        return String(format: "b50_ui_fbr_class_%02d", classRank)
    }

    // MARK: - Width-safe truncation (by Character, measured with the real font)

    /// Truncates `text` to `maxWidth` points in `font`, appending `ellipsis`
    /// when cut. Iterates grapheme clusters (`Character`) so multi-scalar
    /// emoji / combining sequences are never split.
    static func truncatedText(_ text: String, font: UIFont, maxWidth: CGFloat, ellipsis: String = "\u{2026}") -> String {
        guard maxWidth > 0 else { return "" }
        let attrs: [NSAttributedString.Key: Any] = [.font: font]
        if (text as NSString).size(withAttributes: attrs).width <= maxWidth {
            return text
        }
        let ellipsisWidth = (ellipsis as NSString).size(withAttributes: attrs).width
        guard ellipsisWidth <= maxWidth else { return "" }
        var prefix = ""
        for character in text {
            let candidate = prefix + String(character)
            let candidateWidth = (candidate as NSString).size(withAttributes: attrs).width
            if candidateWidth + ellipsisWidth > maxWidth { break }
            prefix = candidate
        }
        return prefix + ellipsis
    }

    /// Song title truncated by actual 14px Han width,
    /// kept grapheme-safe. The single-argument form uses the card text width.
    static func truncatedTitle(_ title: String, font: UIFont, maxWidth: CGFloat) -> String {
        truncatedText(title, font: font, maxWidth: maxWidth)
    }

    static func truncatedTitle(_ title: String) -> String {
        truncatedTitle(title, font: Best50Fonts.roundedFont(size: 14), maxWidth: 264 - 93 - 8)
    }

    // MARK: - Image helpers

    private static func drawCenterCropped(_ image: UIImage, in rect: CGRect) {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return }
        let scale = max(rect.width / size.width, rect.height / size.height)
        let drawSize = CGSize(width: size.width * scale, height: size.height * scale)
        let drawOrigin = CGPoint(
            x: rect.midX - drawSize.width / 2,
            y: rect.midY - drawSize.height / 2
        )
        let context = UIGraphicsGetCurrentContext()
        context?.saveGState()
        context?.clip(to: rect)
        image.draw(in: CGRect(origin: drawOrigin, size: drawSize))
        context?.restoreGState()
    }
}
