import CoreImage
import UIKit

/// Offscreen renderer for shareable song info cards (`390pt × @3x = 1170px` mobile viewport width,
/// fixed light theme mirroring the App's `SongDetailView` 1:1 with exact `AppTheme` palette and art assets).
/// Mirrors Android `SongCardRenderer.kt` 1:1 on shared `390pt` logical coordinates:
/// - Hero card: 1:1 replica of `SongHeroHeaderCard` (matching ambient cover wash, genre gradient, white wash,
///   full-res cover + official `ic_deluxe`/`ic_standard` art, title/artist, and `BPM | 歌曲分类 | 歌曲 ID` strip)
/// - 5-Difficulty chip row: 1:1 replica of `DifficultySelectorRow` (`Re:MAS → BAS`, exact `DifficultyBadgeAppearance`)
/// - `谱面信息` card: 3-column strip (`谱面定数 | 水鱼拟合定数 | 收录版本 Logo`) + `谱面作者` row (or Utage description)
/// - `物量分布` card: `共 N Notes` + 5-color note distribution bars
/// - `容错参考` card: `Tap / Hold / Slide` + Break 2-3-2 grid + optional SD FiNALE max
/// - `分段 Rating` card: 3×2 official CiRCLE rank art (`SSS+`..`S`), uniform typography
/// - `歌曲别名` card: App `GenreCapsuleTag` style (up to 2 rows + `+N`)
/// - Minimal footer: `app_logo` + `Re:MaiData`
enum SongCardRenderer {
    static let logicalWidth: CGFloat = 390
    static let outputScale: CGFloat = 3
    static let topInset: CGFloat = 32
    static let footerInset: CGFloat = 24

    struct RenderResult {
        let image: UIImage
        let renderedChartIndex: Int
        let coverImage: UIImage?
        let usedFallbackCover: Bool
    }

    struct TierCell: Equatable {
        let rate: String
        let label: String
        let rating: Int
    }

    /// Resolves the active chart to feature on the card (defaults to highest difficulty if index not found).
    static func resolvedSelectedChart(for song: SongData, preferredIndex: Int) -> ResolvedChart? {
        song.resolvedCharts.first(where: { $0.index == preferredIndex }) ?? song.resolvedCharts.last
    }

    /// A pending selection must never name the pixels from the preceding render.
    static func exportFilePrefix(for song: SongData, selectedChartIndex: Int, renderedChartIndex: Int?) -> String? {
        guard let renderedChartIndex, renderedChartIndex == selectedChartIndex else { return nil }
        let chart = resolvedSelectedChart(for: song, preferredIndex: renderedChartIndex)
        return "ReMaiData_Song_\(song.id)" + (chart.map { "_\($0.difficulty.shortName)" } ?? "")
    }

    /// Six core Rating tiers (`SSS+` down to `S`) shown in the 3×2 grid.
    static func ratingTierGrid(for ds: Double) -> [TierCell] {
        let levelTenths = Int((ds * 10).rounded())
        guard levelTenths > 0 else { return [] }
        let specs: [(rate: String, label: String, achi: Int)] = [
            ("sssp", "SSS+", 1_005_000),
            ("sss", "SSS", 1_000_000),
            ("ssp", "SS+", 995_000),
            ("ss", "SS", 990_000),
            ("sp", "S+", 980_000),
            ("s", "S", 970_000)
        ]
        return specs.map { spec in
            TierCell(
                rate: spec.rate,
                label: spec.label,
                rating: RatingCalculator.achievementToRating(
                    levelTenths: levelTenths,
                    achievementTenThousandths: spec.achi
                )
            )
        }
    }

    /// Cleans community aliases for display on the share card (trimmed, non-empty, excluding exact title match).
    static func displayAliases(for song: SongData) -> [String] {
        let titleKey = song.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var seen = Set<String>()
        var result: [String] = []
        for raw in song.alias ?? [] {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let key = trimmed.lowercased()
            guard key != titleKey, seen.insert(key).inserted else { continue }
            result.append(trimmed)
        }
        return result
    }

    /// Async render entry point: fetches full-res cover (cache first, 4s timeout) then renders offscreen.
    static func render(
        song: SongData,
        selectedChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        fitDiffsByIndex: [Int: Double],
        preloadedCover: UIImage? = nil
    ) async -> RenderResult {
        var cover = preloadedCover ?? CoverImageCache.shared.cachedMemoryImage(for: song)
        var usedFallback = false

        if cover == nil {
            let fetched = await loadCoverWithTimeout(song: song, seconds: 4)
            if let fetched {
                cover = fetched
            } else {
                usedFallback = true
            }
        }

        let capturedCover = cover
        let image = await Task.detached(priority: .userInitiated) {
            drawSongCard(
                song: song,
                selectedChartIndex: selectedChartIndex,
                region: region,
                coverImage: capturedCover,
                fitDiffsByIndex: fitDiffsByIndex
            )
        }.value

        return RenderResult(
            image: image,
            renderedChartIndex: selectedChartIndex,
            coverImage: capturedCover,
            usedFallbackCover: usedFallback
        )
    }

    private static func loadCoverWithTimeout(song: SongData, seconds: Int) async -> UIImage? {
        await withTaskGroup(of: UIImage?.self) { group in
            group.addTask {
                await CoverImageCache.shared.loadCover(song: song, coalescing: false)
            }
            group.addTask {
                try? await Task.sleep(for: .seconds(seconds))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    // MARK: - Pure Offline Renderer (Mobile 390pt Logical Coordinates @3x = 1170px)

    static func drawSongCard(
        song: SongData,
        selectedChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        coverImage: UIImage?,
        fitDiffsByIndex: [Int: Double] = [:]
    ) -> UIImage {
        let pad: CGFloat = 16
        let contentW = logicalWidth - pad * 2 // 358pt
        let cardGap: CGFloat = 12
        let cardPad: CGFloat = 16

        // Fonts (matching AppTheme.Typography)
        let heroTitleFont = UIFont.systemFont(ofSize: 20, weight: .bold)
        let heroArtistFont = UIFont.systemFont(ofSize: 13.5, weight: .regular)
        let metaTitleFont = UIFont.systemFont(ofSize: 11, weight: .semibold)
        let metaNumFont = UIFont.monospacedDigitSystemFont(ofSize: 15, weight: .semibold)
        let metaTextFont = UIFont.systemFont(ofSize: 14.5, weight: .medium)
        let chipTitleFont = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        let chipValFont = UIFont.monospacedDigitSystemFont(ofSize: 12, weight: .bold)
        let sectionTitleFont = UIFont.systemFont(ofSize: 16.5, weight: .bold)
        let sectionMetricFont = UIFont.monospacedDigitSystemFont(ofSize: 17.5, weight: .bold)
        let captionMetaFont = UIFont.monospacedDigitSystemFont(ofSize: 12, weight: .medium)
        let rowLabelFont = UIFont.systemFont(ofSize: 13, weight: .medium)
        let rowValueFont = UIFont.systemFont(ofSize: 14.5, weight: .medium)
        let noteLabelFont = UIFont.systemFont(ofSize: 12, weight: .medium)
        let noteValueFont = UIFont.monospacedDigitSystemFont(ofSize: 12, weight: .semibold)
        let tableHeaderFont = UIFont.systemFont(ofSize: 11, weight: .bold)
        let tableMonoFont = UIFont.monospacedDigitSystemFont(ofSize: 11, weight: .medium)
        let breakLabelFont = UIFont.systemFont(ofSize: 10.5, weight: .bold)
        let breakBadgeFont = UIFont.systemFont(ofSize: 9.5, weight: .bold)
        let ratingValFont = UIFont.monospacedDigitSystemFont(ofSize: 16, weight: .bold)
        let aliasFont = UIFont.systemFont(ofSize: 12, weight: .medium)
        let footerFont = UIFont.systemFont(ofSize: 11.5, weight: .semibold)

        // Precompute content (descending Re:MAS -> BAS matching DifficultySelectorRow)
        let chartsDesc = Array(song.resolvedCharts.reversed())
        let selectedChart = resolvedSelectedChart(for: song, preferredIndex: selectedChartIndex)
        let fitDiff: Double? = {
            guard !song.isUtage, let chart = selectedChart else { return nil }
            return fitDiffsByIndex[chart.index]
        }()
        let tolerance = (!song.isUtage) ? selectedChart?.toleranceMetrics : nil
        let finaleMax = selectedChart?.finaleTheoreticalMax(isDX: song.isDX)
        let ratingTiers = (!song.isUtage && (selectedChart?.ds ?? 0) > 0)
            ? ratingTierGrid(for: selectedChart!.ds)
            : []
        let aliases = displayAliases(for: song)
        let versionDisplay = MaimaiConstants.activeServerVersionDisplay(for: song.basicInfo, region: region)
        let versionLogo: UIImage? = versionDisplay.asset.flatMap { UIImage(named: $0) }

        // Hero measurements (1:1 with SongHeroHeaderCard: 112×112 cover + 3-col BPM | 歌曲分类 | 歌曲 ID)
        let coverDim: CGFloat = 112
        let heroTextW = contentW - cardPad * 2 - coverDim - 12
        let titleLines = wrapText(song.title, font: heroTitleFont, maxWidth: heroTextW, maxLines: 3)
        let titleLineH: CGFloat = 25
        let artistMaxLines = titleLines.count >= 3 ? 1 : 2
        let artistLines = wrapText(
            song.basicInfo.artist.isEmpty ? "—" : song.basicInfo.artist,
            font: heroArtistFont,
            maxWidth: heroTextW,
            maxLines: artistMaxLines
        )
        let artistLineH: CGFloat = 18
        let heroTextBlockH = CGFloat(titleLines.count) * titleLineH + 4 + CGFloat(artistLines.count) * artistLineH
        let heroTopH = max(coverDim, heroTextBlockH)
        let metaStripH: CGFloat = 52
        let heroCardH: CGFloat = cardPad + heroTopH + 16 + metaStripH + cardPad

        // 5-Difficulty chip row directly on page background (matching DifficultySelectorRow)
        let diffRowH: CGFloat = chartsDesc.isEmpty ? 0 : 48

        // Card 3: 谱面信息 (matching SongDetailView overviewSection)
        let utageCommentLines: [String] = {
            guard song.isUtage, let chart = selectedChart,
                  chart.charter.isEmpty || chart.charter == "-" else { return [] }
            let comment = (song.comment ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return comment.isEmpty ? ["暂无说明"] : wrapText(comment, font: rowValueFont, maxWidth: contentW - cardPad * 2, maxLines: 3)
        }()
        let chartInfoCardH: CGFloat = {
            guard selectedChart != nil else { return 0 }
            if song.isUtage {
                let hasCharter = !(selectedChart?.charter.isEmpty ?? true) && selectedChart?.charter != "-"
                if hasCharter {
                    // Title(22) + gap(12) + 谱面作者 row(36)
                    return cardPad + 22 + 12 + 36 + cardPad
                }
                // Title(22) + gap(10) + comment lines
                return cardPad + 22 + 10 + CGFloat(max(1, utageCommentLines.count)) * 19 + cardPad
            }
            // Title(22) + gap(12) + 3-col strip(64) + gap(10) + 谱面作者 row(34)
            return cardPad + 22 + 12 + 64 + 10 + 34 + cardPad
        }()

        // Card 4: 物量分布 (non-Utage, matching ChartNotesBarCard)
        let notesCardH: CGFloat = (!song.isUtage && selectedChart != nil)
            ? (cardPad + 22 + 12 + 120 + cardPad)
            : 0

        // Card 5: 容错参考
        let hasBreakLoss = tolerance?.breakPerfect50 != nil && tolerance?.breakMiss != nil
        let toleranceCardH: CGFloat = {
            guard tolerance != nil else { return 0 }
            var h: CGFloat = cardPad + 22 + 12 + 112
            if hasBreakLoss {
                h += 10 + 16 + 6 + 126
            }
            if finaleMax != nil {
                h += 10 + 16
            }
            return h + cardPad
        }()

        // Card 6: 分段 Rating (3×2 grid, no AP+1 pill, uniform numbers)
        let ratingCardH: CGFloat = ratingTiers.isEmpty
            ? 0
            : (cardPad + 22 + 12 + 116 + cardPad)

        // Card 7: 歌曲别名
        let aliasRows = layoutAliasRows(aliases: aliases, font: aliasFont, maxWidth: contentW - cardPad * 2, maxRows: 2)
        let aliasCardH: CGFloat = aliasRows.isEmpty
            ? 0
            : (cardPad + 22 + 12 + CGFloat(aliasRows.count) * 26 + CGFloat(max(0, aliasRows.count - 1)) * 6 + cardPad)

        let footerH: CGFloat = 20

        var totalH: CGFloat = topInset + heroCardH
        if diffRowH > 0 { totalH += cardGap + diffRowH }
        if chartInfoCardH > 0 { totalH += cardGap + chartInfoCardH }
        if notesCardH > 0 { totalH += cardGap + notesCardH }
        if toleranceCardH > 0 { totalH += cardGap + toleranceCardH }
        if ratingCardH > 0 { totalH += cardGap + ratingCardH }
        if aliasCardH > 0 { totalH += cardGap + aliasCardH }
        totalH += cardGap + footerH + footerInset

        let canvasSize = CGSize(width: logicalWidth, height: ceil(totalH))
        let format = UIGraphicsImageRendererFormat()
        format.scale = outputScale
        format.opaque = true

        let (genreBg, genreText) = genrePalette(song.basicInfo.genre)
        let jacket = coverImage ?? UIImage(named: "mmd_song_jacket_placeholder")
        // Match SongHeroHeaderCard's exact ambient brightness: crop to hero aspect first, then gentle Gaussian blur
        let blurredAmbient = coverImage.flatMap {
            makeHeroAmbient(from: $0, targetAspect: contentW / heroCardH)
        }

        let renderer = UIGraphicsImageRenderer(size: canvasSize, format: format)
        return renderer.image { ctx in
            let cg = ctx.cgContext

            // 1. Exact AppTheme.Palette.pageLight (#EEF0F5)
            UIColor(hex: 0xEEF0F5).setFill()
            cg.fill(CGRect(origin: .zero, size: canvasSize))

            var cursorY = topInset

            // 2. Hero Card (1:1 pixel match with SongHeroHeaderCard)
            let heroRect = CGRect(x: pad, y: cursorY, width: contentW, height: heroCardH)
            let heroPath = UIBezierPath(roundedRect: heroRect, cornerRadius: 18)

            cg.saveGState()
            heroPath.addClip()

            // Surface base
            UIColor.white.setFill()
            cg.fill(heroRect)

            // Ambient cover wash (exact 0.35 alpha matching SongHeroHeaderCard)
            if let blurredAmbient {
                cg.saveGState()
                cg.setAlpha(0.35)
                cg.interpolationQuality = .high
                blurredAmbient.draw(in: heroRect)
                cg.restoreGState()
            }

            // Diagonal genre tint (exact 0.22 -> 0 matching SongHeroHeaderCard)
            let genreGradColors = [
                genreBg.withAlphaComponent(0.22).cgColor,
                genreBg.withAlphaComponent(0.0).cgColor
            ] as CFArray
            if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: genreGradColors, locations: [0, 1]) {
                cg.drawLinearGradient(
                    grad,
                    start: CGPoint(x: heroRect.minX, y: heroRect.minY),
                    end: CGPoint(x: heroRect.maxX, y: heroRect.maxY),
                    options: []
                )
            }

            // Horizontal white wash (exact 0.22 -> 0.70 matching SongHeroHeaderCard)
            let whiteWashColors = [
                UIColor.white.withAlphaComponent(0.22).cgColor,
                UIColor.white.withAlphaComponent(0.70).cgColor
            ] as CFArray
            if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: whiteWashColors, locations: [0, 1]) {
                cg.drawLinearGradient(
                    grad,
                    start: CGPoint(x: heroRect.minX, y: heroRect.midY),
                    end: CGPoint(x: heroRect.maxX, y: heroRect.midY),
                    options: []
                )
            }

            cg.restoreGState()

            // Exact AppTheme.Palette.cardBorderLight (black @ 0.04)
            UIColor.black.withAlphaComponent(0.04).setStroke()
            heroPath.lineWidth = 1
            heroPath.stroke()

            // 112×112 Cover with soft shadow
            let coverY = cursorY + cardPad + (heroTopH - coverDim) / 2
            let coverRect = CGRect(x: pad + cardPad, y: coverY, width: coverDim, height: coverDim)
            let coverPath = UIBezierPath(roundedRect: coverRect, cornerRadius: 14)
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: 3), blur: 6, color: UIColor.black.withAlphaComponent(0.14).cgColor)
            UIColor.white.setFill()
            coverPath.fill()
            cg.restoreGState()

            cg.saveGState()
            coverPath.addClip()
            if let jacket {
                cg.interpolationQuality = .high
                drawCenterCropped(jacket, in: coverRect, cg: cg)
            } else {
                UIColor(hex: 0xE2E7F0).setFill()
                cg.fill(coverRect)
            }
            cg.restoreGState()

            UIColor.black.withAlphaComponent(0.08).setStroke()
            coverPath.lineWidth = 0.5
            coverPath.stroke()

            // Official DX / Standard art asset at bottom-right of cover
            if !song.isUtage {
                let typeAssetName = MaimaiConstants.chartTypeAsset(isDX: song.isDX, region: region)
                if let typeImg = UIImage(named: typeAssetName), typeImg.size.height > 0 {
                    let targetH: CGFloat = 15
                    let targetW = targetH * (typeImg.size.width / typeImg.size.height)
                    let badgeRect = CGRect(
                        x: coverRect.maxX - targetW - 6,
                        y: coverRect.maxY - targetH - 6,
                        width: targetW,
                        height: targetH
                    )
                    typeImg.draw(in: badgeRect)
                }
            }

            // Title & Artist (matching AppTheme.heroSecondaryText = 0x414753)
            let textX = coverRect.maxX + 12
            var textY = cursorY + cardPad + (heroTopH - heroTextBlockH) / 2
            for line in titleLines {
                drawText(line, at: CGPoint(x: textX, y: textY), font: heroTitleFont, color: UIColor(hex: 0x121826))
                textY += titleLineH
            }
            textY += 4
            for line in artistLines {
                drawText(line, at: CGPoint(x: textX, y: textY), font: heroArtistFont, color: UIColor(hex: 0x414753))
                textY += artistLineH
            }

            // 3-Column Translucent Metadata Strip: BPM | 歌曲分类 | 歌曲 ID (1:1 with SongHeroHeaderCard!)
            let stripY = cursorY + cardPad + heroTopH + 16
            let metaRect = CGRect(x: pad + cardPad, y: stripY, width: contentW - cardPad * 2, height: metaStripH)
            drawPill(rect: metaRect, fill: UIColor.white.withAlphaComponent(0.58), border: nil, cornerRadius: 12, cg: cg)

            let metaColW = metaRect.width / 3
            let bpmVal = song.basicInfo.bpm > 0 ? "\(song.basicInfo.bpm)" : "—"
            let genreVal = MaimaiConstants.shortGenreDisplayName(for: song.basicInfo.genre)
            let idVal = song.numericId > 0 ? song.id : "—"

            for i in 1..<3 {
                let x = metaRect.minX + CGFloat(i) * metaColW
                UIColor.black.withAlphaComponent(0.08).setStroke()
                cg.setLineWidth(0.75)
                cg.move(to: CGPoint(x: x, y: metaRect.minY + 10))
                cg.addLine(to: CGPoint(x: x, y: metaRect.maxY - 10))
                cg.strokePath()
            }

            let heroCols: [(String, String, UIFont)] = [
                ("BPM", bpmVal, metaNumFont),
                ("歌曲分类", genreVal, metaTextFont),
                ("歌曲 ID", idVal, metaNumFont)
            ]
            for (idx, col) in heroCols.enumerated() {
                let colRect = CGRect(x: metaRect.minX + CGFloat(idx) * metaColW, y: metaRect.minY, width: metaColW, height: metaStripH)
                drawCenteredText(col.0, in: CGRect(x: colRect.minX + 4, y: colRect.minY + 7, width: colRect.width - 8, height: 14), font: metaTitleFont, color: UIColor(hex: 0x414753))
                let valStr = Best50Renderer.truncatedText(col.1, font: col.2, maxWidth: colRect.width - 10)
                drawCenteredText(valStr, in: CGRect(x: colRect.minX + 4, y: colRect.minY + 24, width: colRect.width - 8, height: 21), font: col.2, color: UIColor(hex: 0x121826))
            }

            cursorY += heroCardH

            // 3. 5-Difficulty Switcher Row (1:1 visual match with App's DifficultySelectorRow!)
            if diffRowH > 0 {
                cursorY += cardGap
                let chipGap: CGFloat = 8
                let count = chartsDesc.count
                let chipW = (contentW - chipGap * CGFloat(max(0, count - 1))) / CGFloat(count)

                for (idx, chart) in chartsDesc.enumerated() {
                    let isSelected = chart.index == selectedChart?.index
                    let chipX = pad + CGFloat(idx) * (chipW + chipGap)
                    let chipRect = CGRect(x: chipX, y: cursorY, width: chipW, height: diffRowH)
                    let (fill, fg, border) = switcherChipStyle(chart.difficulty, isSelected: isSelected)
                    drawPill(rect: chipRect, fill: fill, border: border, cornerRadius: 10, borderWidth: isSelected ? 1.25 : 1.0, cg: cg)

                    let labelText = song.isUtage
                        ? (chart.kanji ?? chart.difficulty.shortName)
                        : chart.difficulty.shortName
                    let valText = (!song.isUtage && chart.ds > 0)
                        ? String(format: "%.1f", chart.ds)
                        : chart.level

                    let truncLabel = Best50Renderer.truncatedText(labelText, font: chipTitleFont, maxWidth: chipW - 6)
                    drawCenteredText(truncLabel, in: CGRect(x: chipRect.minX + 3, y: chipRect.minY + 8, width: chipW - 6, height: 15), font: chipTitleFont, color: fg)
                    drawCenteredText(valText, in: CGRect(x: chipRect.minX + 3, y: chipRect.minY + 24, width: chipW - 6, height: 16), font: chipValFont, color: fg)
                }
                cursorY += diffRowH
            }

            // 4. `谱面信息` Card (1:1 match with SongDetailView overviewSection!)
            if chartInfoCardH > 0, let chart = selectedChart {
                cursorY += cardGap
                let cardRect = CGRect(x: pad, y: cursorY, width: contentW, height: chartInfoCardH)
                drawCard(rect: cardRect, radius: 18, cg: cg)

                let innerX = pad + cardPad
                let innerW = contentW - cardPad * 2
                var y = cursorY + cardPad

                if song.isUtage {
                    let hasCharter = !chart.charter.isEmpty && chart.charter != "-"
                    drawText(hasCharter ? "谱面信息" : "谱面说明", at: CGPoint(x: innerX, y: y), font: sectionTitleFont, color: UIColor(hex: 0x121826))
                    y += 22 + 10
                    if hasCharter {
                        drawText("谱面作者", at: CGPoint(x: innerX, y: y + 8), font: rowLabelFont, color: UIColor(hex: 0x5F6368))
                        let charterVal = Best50Renderer.truncatedText(chart.charter, font: rowValueFont, maxWidth: innerW - 76)
                        let cw = (charterVal as NSString).size(withAttributes: [.font: rowValueFont]).width
                        drawText(charterVal, at: CGPoint(x: innerX + innerW - cw, y: y + 7), font: rowValueFont, color: UIColor(hex: 0x121826))
                    } else {
                        for (lIdx, line) in utageCommentLines.enumerated() {
                            drawText(line, at: CGPoint(x: innerX, y: y + CGFloat(lIdx) * 19), font: rowValueFont, color: UIColor(hex: 0x121826))
                        }
                    }
                } else {
                    drawText("谱面信息", at: CGPoint(x: innerX, y: y), font: sectionTitleFont, color: UIColor(hex: 0x121826))
                    y += 22 + 12

                    // 3-Column Metric Strip: 谱面定数 | 水鱼拟合定数 | 收录版本 (Logo)
                    let metricRect = CGRect(x: innerX, y: y, width: innerW, height: 64)
                    drawPill(rect: metricRect, fill: UIColor(hex: 0xF4F5F9), border: nil, cornerRadius: 12, cg: cg)

                    let colW = innerW / 3
                    for i in 1..<3 {
                        let x = metricRect.minX + CGFloat(i) * colW
                        UIColor.black.withAlphaComponent(0.08).setStroke()
                        cg.setLineWidth(0.75)
                        cg.move(to: CGPoint(x: x, y: metricRect.minY + 12))
                        cg.addLine(to: CGPoint(x: x, y: metricRect.maxY - 12))
                        cg.strokePath()
                    }

                    // Col 0: 谱面定数 (accent blue #1668DC matching AppTheme.accent)
                    let c0 = CGRect(x: metricRect.minX, y: metricRect.minY, width: colW, height: 64)
                    let dsTitle: String = chart.oldDs.map { String(format: "定数 (旧%.1f)", $0) } ?? "谱面定数"
                    let dsColor: UIColor = {
                        guard let old = chart.oldDs else { return UIColor(hex: 0x1668DC) }
                        return old < chart.ds ? UIColor(hex: 0xE53935) : UIColor(hex: 0x1E8E3E)
                    }()
                    let dsText: String = {
                        let base = String(format: "%.1f", chart.ds)
                        guard let old = chart.oldDs else { return base }
                        return old < chart.ds ? "\(base)↑" : "\(base)↓"
                    }()
                    drawCenteredText(dsTitle, in: CGRect(x: c0.minX + 4, y: c0.minY + 10, width: c0.width - 8, height: 14), font: metaTitleFont, color: UIColor(hex: 0x1668DC))
                    drawCenteredText(dsText, in: CGRect(x: c0.minX + 4, y: c0.minY + 29, width: c0.width - 8, height: 24), font: sectionMetricFont, color: dsColor)

                    // Col 1: 水鱼拟合定数
                    let c1 = CGRect(x: metricRect.minX + colW, y: metricRect.minY, width: colW, height: 64)
                    let fitVal = fitDiff.map { String(format: "%.2f", $0) } ?? "—"
                    drawCenteredText("水鱼拟合定数", in: CGRect(x: c1.minX + 4, y: c1.minY + 10, width: c1.width - 8, height: 14), font: metaTitleFont, color: UIColor(hex: 0x6B7487))
                    drawCenteredText(fitVal, in: CGRect(x: c1.minX + 4, y: c1.minY + 29, width: c1.width - 8, height: 24), font: sectionMetricFont, color: UIColor(hex: 0x121826))

                    // Col 2: 收录版本 (Official Logo!)
                    let c2 = CGRect(x: metricRect.minX + colW * 2, y: metricRect.minY, width: colW, height: 64)
                    drawCenteredText("收录版本", in: CGRect(x: c2.minX + 4, y: c2.minY + 10, width: c2.width - 8, height: 14), font: metaTitleFont, color: UIColor(hex: 0x6B7487))
                    let verBox = CGRect(x: c2.minX + 8, y: c2.minY + 27, width: c2.width - 16, height: 26)
                    if let versionLogo {
                        let fit = Best50Renderer.aspectFitRect(of: versionLogo.size, in: verBox)
                        versionLogo.draw(in: fit)
                    } else {
                        let verFont = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
                        let truncVer = Best50Renderer.truncatedText(versionDisplay.fallback, font: verFont, maxWidth: verBox.width)
                        drawCenteredText(truncVer, in: verBox, font: verFont, color: UIColor(hex: 0x121826))
                    }

                    // 谱面作者 row (left title, right value — exact mirror of App!)
                    y += 64 + 10
                    let hasCharter = !chart.charter.isEmpty && chart.charter != "-"
                    let displayCharter = hasCharter ? chart.charter : "—"
                    drawText("谱面作者", at: CGPoint(x: innerX, y: y + 9), font: rowLabelFont, color: UIColor(hex: 0x6B7487))
                    let truncCharter = Best50Renderer.truncatedText(displayCharter, font: rowValueFont, maxWidth: innerW - 76)
                    let cw = (truncCharter as NSString).size(withAttributes: [.font: rowValueFont]).width
                    drawText(truncCharter, at: CGPoint(x: innerX + innerW - cw, y: y + 8), font: rowValueFont, color: UIColor(hex: 0x121826))
                }

                cursorY += chartInfoCardH
            }

            // 5. `物量分布` Card (1:1 match with ChartNotesBarCard — NO duplicate difficulty/ds badge!)
            if notesCardH > 0, let chart = selectedChart {
                cursorY += cardGap
                let cardRect = CGRect(x: pad, y: cursorY, width: contentW, height: notesCardH)
                drawCard(rect: cardRect, radius: 18, cg: cg)

                let innerX = pad + cardPad
                let innerRight = pad + contentW - cardPad
                var y = cursorY + cardPad

                drawText("物量分布", at: CGPoint(x: innerX, y: y), font: sectionTitleFont, color: UIColor(hex: 0x121826))
                let totalStr = "共 \(formatWithCommas(chart.totalNotes)) Notes"
                let totalW = (totalStr as NSString).size(withAttributes: [.font: captionMetaFont]).width
                drawText(totalStr, at: CGPoint(x: innerRight - totalW, y: y + 3), font: captionMetaFont, color: UIColor(hex: 0x6B7487))
                y += 22 + 12

                let noteRows: [(String, Int, UIColor)] = [
                    ("Tap", chart.tap, UIColor(hex: 0x12B4FF)),
                    ("Hold", chart.hold, UIColor(hex: 0xFF9C24)),
                    ("Slide", chart.slide, UIColor(hex: 0x2FCA4C)),
                    ("Touch", chart.touch, UIColor(hex: 0x9F51DC)),
                    ("Break", chart.breakCount, UIColor(hex: 0xF43F7E))
                ]
                let totalNotes = max(1, chart.totalNotes)
                let labelColW: CGFloat = 54
                let valColW: CGFloat = 46
                let barX = innerX + labelColW + 6
                let barW = innerRight - barX - valColW - 8

                for (nIdx, item) in noteRows.enumerated() {
                    let rowTop = y + CGFloat(nIdx) * 25
                    let dotRect = CGRect(x: innerX, y: rowTop + 6.5, width: 7, height: 7)
                    item.2.setFill()
                    UIBezierPath(ovalIn: dotRect).fill()

                    drawText(item.0, at: CGPoint(x: innerX + 13, y: rowTop + 2.5), font: noteLabelFont, color: UIColor(hex: 0x6B7487))

                    let trackRect = CGRect(x: barX, y: rowTop + 5, width: barW, height: 10)
                    drawPill(rect: trackRect, fill: UIColor.black.withAlphaComponent(0.06), border: nil, cornerRadius: 5, cg: cg)
                    if item.1 > 0 {
                        let ratio = min(max(CGFloat(item.1) / CGFloat(totalNotes), 0), 1)
                        let fillW = max(6, barW * ratio)
                        let fillRect = CGRect(x: barX, y: rowTop + 5, width: fillW, height: 10)
                        drawPill(rect: fillRect, fill: item.2, border: nil, cornerRadius: 5, cg: cg)
                    }

                    let valStr = formatWithCommas(item.1)
                    let valW = (valStr as NSString).size(withAttributes: [.font: noteValueFont]).width
                    drawText(valStr, at: CGPoint(x: innerRight - valW, y: rowTop + 2.5), font: noteValueFont, color: UIColor(hex: 0x121826))
                }

                cursorY += notesCardH
            }

            // 6. `容错参考` Card (Tap / Hold / Slide + Break 2-3-2)
            if toleranceCardH > 0, let m = tolerance {
                cursorY += cardGap
                let cardRect = CGRect(x: pad, y: cursorY, width: contentW, height: toleranceCardH)
                drawCard(rect: cardRect, radius: 18, cg: cg)

                let innerX = pad + cardPad
                let innerW = contentW - cardPad * 2
                var y = cursorY + cardPad

                drawText("容错参考", at: CGPoint(x: innerX, y: y), font: sectionTitleFont, color: UIColor(hex: 0x121826))
                y += 22 + 12

                let tableRect = CGRect(x: innerX, y: y, width: innerW, height: 112)
                drawPill(rect: tableRect, fill: UIColor(hex: 0xF4F5F9), border: nil, cornerRadius: 12, cg: cg)

                let tableRows: [(String, [String], Bool)] = [
                    ("音符", ["Great", "Good", "Miss"], true),
                    ("Tap", [pct(m.tapGreat), pct(m.tapGood), pct(m.tapMiss)], false),
                    ("Hold", [pct(m.holdGreat), pct(m.holdGood), pct(m.holdMiss)], false),
                    ("Slide", [pct(m.slideGreat), pct(m.slideGood), pct(m.slideMiss)], false)
                ]
                let noteW: CGFloat = 46
                let valColW = (innerW - noteW - 16) / 3
                for (rIdx, row) in tableRows.enumerated() {
                    let rowY = tableRect.minY + CGFloat(rIdx) * 28
                    if rIdx > 0 {
                        UIColor.black.withAlphaComponent(0.07).setStroke()
                        cg.setLineWidth(0.75)
                        cg.move(to: CGPoint(x: tableRect.minX, y: rowY))
                        cg.addLine(to: CGPoint(x: tableRect.maxX, y: rowY))
                        cg.strokePath()
                    }
                    let font = row.2 ? tableHeaderFont : tableMonoFont
                    let color = row.2 ? UIColor(hex: 0x6B7487) : UIColor(hex: 0x121826)
                    drawCenteredText(row.0, in: CGRect(x: tableRect.minX + 8, y: rowY, width: noteW, height: 28), font: font, color: color)
                    for (cIdx, val) in row.1.enumerated() {
                        let cellX = tableRect.minX + 8 + noteW + CGFloat(cIdx) * valColW
                        drawCenteredText(row.2 ? val : "-\(val)", in: CGRect(x: cellX, y: rowY, width: valColW, height: 28), font: font, color: color)
                    }
                }
                y += 112

                if hasBreakLoss,
                   let p50 = m.breakPerfect50,
                   let p100 = m.breakPerfect100,
                   let g4x = m.breakGreat4x,
                   let g3x = m.breakGreat3x,
                   let g25x = m.breakGreat25x,
                   let bGood = m.breakGood,
                   let bMiss = m.breakMiss {
                    y += 10
                    drawText("Break（绝赞）单项扣分", at: CGPoint(x: innerX, y: y), font: captionMetaFont, color: UIColor(hex: 0x6B7487))
                    y += 16 + 6

                    let breakRect = CGRect(x: innerX, y: y, width: innerW, height: 126)
                    drawPill(rect: breakRect, fill: UIColor(hex: 0xF4F5F9), border: nil, cornerRadius: 12, cg: cg)

                    let perfectTint = UIColor(hex: 0x854400)
                    let greatTint = UIColor(hex: 0xB72267)

                    let breakRows: [[(String, String?, String, UIColor)]] = [
                        [("Perfect", "-50", "-\(pct(p50))", perfectTint), ("Perfect", "-100", "-\(pct(p100))", perfectTint)],
                        [("Great", "4x", "-\(pct(g4x))", greatTint), ("Great", "3x", "-\(pct(g3x))", greatTint), ("Great", "2.5x", "-\(pct(g25x))", greatTint)],
                        [("Good", nil, "-\(pct(bGood))", UIColor(hex: 0x6B7487)), ("Miss", nil, "-\(pct(bMiss))", UIColor(hex: 0x6B7487))]
                    ]

                    for (rIdx, row) in breakRows.enumerated() {
                        let rowY = breakRect.minY + CGFloat(rIdx) * 42
                        if rIdx > 0 {
                            UIColor.black.withAlphaComponent(0.07).setStroke()
                            cg.setLineWidth(0.75)
                            cg.move(to: CGPoint(x: breakRect.minX, y: rowY))
                            cg.addLine(to: CGPoint(x: breakRect.maxX, y: rowY))
                            cg.strokePath()
                        }
                        let cellW = innerW / CGFloat(row.count)
                        for (cIdx, cell) in row.enumerated() {
                            let cellX = breakRect.minX + CGFloat(cIdx) * cellW
                            if cIdx > 0 {
                                UIColor.black.withAlphaComponent(0.07).setStroke()
                                cg.setLineWidth(0.75)
                                cg.move(to: CGPoint(x: cellX, y: rowY + 6))
                                cg.addLine(to: CGPoint(x: cellX, y: rowY + 36))
                                cg.strokePath()
                            }
                            let labelW = (cell.0 as NSString).size(withAttributes: [.font: breakLabelFont]).width
                            if let badge = cell.1 {
                                let badgeW = ceil((badge as NSString).size(withAttributes: [.font: breakBadgeFont]).width) + 8
                                let totalW = labelW + 4 + badgeW
                                let sx = cellX + (cellW - totalW) / 2
                                drawText(cell.0, at: CGPoint(x: sx, y: rowY + 6), font: breakLabelFont, color: UIColor(hex: 0x6B7487))
                                let bRect = CGRect(x: sx + labelW + 4, y: rowY + 5.5, width: badgeW, height: 14)
                                drawPill(rect: bRect, fill: cell.3.withAlphaComponent(0.14), border: nil, cornerRadius: 7, cg: cg)
                                drawCenteredText(badge, in: bRect, font: breakBadgeFont, color: cell.3)
                            } else {
                                drawCenteredText(cell.0, in: CGRect(x: cellX, y: rowY + 5, width: cellW, height: 15), font: breakLabelFont, color: UIColor(hex: 0x6B7487))
                            }
                            drawCenteredText(cell.2, in: CGRect(x: cellX + 2, y: rowY + 21, width: cellW - 4, height: 16), font: tableMonoFont, color: UIColor(hex: 0x121826))
                        }
                    }
                    y += 126
                }

                if let finaleMax {
                    y += 10
                    let fText = String(format: "FiNALE 旧框理论值（全 2600）：%.2f%%", finaleMax)
                    drawText(fText, at: CGPoint(x: innerX, y: y), font: captionMetaFont, color: genreText)
                }

                cursorY += toleranceCardH
            }

            // 7. `分段 Rating` Card (3×2 Official CiRCLE Rank Art — NO AP+1 pill, uniform primary numbers!)
            if ratingCardH > 0 {
                cursorY += cardGap
                let cardRect = CGRect(x: pad, y: cursorY, width: contentW, height: ratingCardH)
                drawCard(rect: cardRect, radius: 18, cg: cg)

                let innerX = pad + cardPad
                let innerW = contentW - cardPad * 2
                var y = cursorY + cardPad

                drawText("分段 Rating", at: CGPoint(x: innerX, y: y), font: sectionTitleFont, color: UIColor(hex: 0x121826))
                y += 22 + 12

                let gridRect = CGRect(x: innerX, y: y, width: innerW, height: 116)
                drawPill(rect: gridRect, fill: UIColor(hex: 0xF4F5F9), border: nil, cornerRadius: 12, cg: cg)

                let colW = innerW / 3
                let rowH: CGFloat = 58
                for r in 0..<2 {
                    let rowY = gridRect.minY + CGFloat(r) * rowH
                    if r > 0 {
                        UIColor.black.withAlphaComponent(0.07).setStroke()
                        cg.setLineWidth(0.75)
                        cg.move(to: CGPoint(x: gridRect.minX, y: rowY))
                        cg.addLine(to: CGPoint(x: gridRect.maxX, y: rowY))
                        cg.strokePath()
                    }
                    for c in 0..<3 {
                        let idx = r * 3 + c
                        guard ratingTiers.indices.contains(idx) else { continue }
                        let tier = ratingTiers[idx]
                        let cellX = gridRect.minX + CGFloat(c) * colW
                        if c > 0 {
                            UIColor.black.withAlphaComponent(0.07).setStroke()
                            cg.setLineWidth(0.75)
                            cg.move(to: CGPoint(x: cellX, y: rowY + 8))
                            cg.addLine(to: CGPoint(x: cellX, y: rowY + rowH - 8))
                            cg.strokePath()
                        }

                        let rankAsset = MaimaiConstants.rankAssetName(for: tier.rate, region: region)
                        let badgeBox = CGRect(x: cellX + 10, y: rowY + 9, width: colW - 20, height: 18)
                        if let img = UIImage(named: rankAsset), img.size.height > 0 {
                            let fit = Best50Renderer.aspectFitRect(of: img.size, in: badgeBox)
                            img.draw(in: fit)
                        } else {
                            drawCenteredText(tier.label, in: badgeBox, font: chipTitleFont, color: UIColor(hex: 0x6B7487))
                        }

                        drawCenteredText("\(tier.rating)", in: CGRect(x: cellX + 4, y: rowY + 30, width: colW - 8, height: 22), font: ratingValFont, color: UIColor(hex: 0x121826))
                    }
                }

                cursorY += ratingCardH
            }

            // 8. `歌曲别名` Card (App GenreCapsuleTag colors)
            if aliasCardH > 0 {
                cursorY += cardGap
                let aliasRect = CGRect(x: pad, y: cursorY, width: contentW, height: aliasCardH)
                drawCard(rect: aliasRect, radius: 18, cg: cg)

                drawText("歌曲别名", at: CGPoint(x: pad + cardPad, y: cursorY + cardPad), font: sectionTitleFont, color: UIColor(hex: 0x121826))

                var rowY = cursorY + cardPad + 22 + 12
                let tagFill = genreBg.withAlphaComponent(0.15)
                let tagBorder = genreBg.withAlphaComponent(0.30)

                for row in aliasRows {
                    var x = pad + cardPad
                    for tag in row {
                        let w = ceil((tag as NSString).size(withAttributes: [.font: aliasFont]).width) + 20
                        let r = CGRect(x: x, y: rowY, width: w, height: 26)
                        drawPill(rect: r, fill: tagFill, border: tagBorder, cornerRadius: 13, borderWidth: 0.8, cg: cg)
                        drawCenteredText(tag, in: r, font: aliasFont, color: genreText)
                        x += w + 6
                    }
                    rowY += 26 + 6
                }
                cursorY += aliasCardH
            }

            // 9. Minimal Footer: [app_logo] Re:MaiData
            cursorY += cardGap
            let brandStr = "Re:MaiData"
            let brandW = (brandStr as NSString).size(withAttributes: [.font: footerFont]).width
            let logoDim: CGFloat = 16
            let logoGap: CGFloat = 6
            let logo = UIImage(named: "app_logo")
            let groupW = (logo != nil ? (logoDim + logoGap) : 0) + brandW
            let startX = (logicalWidth - groupW) / 2
            let centerY = cursorY + footerH / 2

            if let logo {
                let logoRect = CGRect(x: startX, y: centerY - logoDim / 2, width: logoDim, height: logoDim)
                let logoClip = UIBezierPath(roundedRect: logoRect, cornerRadius: 4)
                cg.saveGState()
                logoClip.addClip()
                logo.draw(in: logoRect)
                cg.restoreGState()
                drawText(brandStr, at: CGPoint(x: logoRect.maxX + logoGap, y: centerY - 7), font: footerFont, color: UIColor(hex: 0x7A8396))
            } else {
                drawText(brandStr, at: CGPoint(x: startX, y: centerY - 7), font: footerFont, color: UIColor(hex: 0x7A8396))
            }
        }
    }

    // MARK: - Ambient Wash Matching SongHeroHeaderCard (Center Band Crop + Gentle Gaussian Blur)

    private static let sharedCIContext = CIContext(options: [.useSoftwareRenderer: false])

    /// Crops the jacket to the Hero card's horizontal aspect ratio first (matching `scaledToFill` in
    /// `SongHeroHeaderCard` so bright center colors stay luminous and dark outer jacket edges never muddy
    /// the card), then applies a gentle `CIGaussianBlur` with clamped edges.
    private static func makeHeroAmbient(from image: UIImage, targetAspect: CGFloat) -> UIImage? {
        let w: CGFloat = 144
        let h: CGFloat = max(48, (w / max(0.5, targetAspect)).rounded())
        let size = CGSize(width: w, height: h)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let cropped = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            ctx.cgContext.interpolationQuality = .high
            drawCenterCropped(image, in: CGRect(origin: .zero, size: size), cg: ctx.cgContext)
        }
        guard let cgSrc = cropped.cgImage else { return cropped }
        let ciInput = CIImage(cgImage: cgSrc)
        let clamped = ciInput.clampedToExtent()
        guard let blur = CIFilter(name: "CIGaussianBlur") else { return cropped }
        blur.setValue(clamped, forKey: kCIInputImageKey)
        blur.setValue(8.5, forKey: kCIInputRadiusKey)
        guard let output = blur.outputImage?.cropped(to: ciInput.extent),
              let rendered = sharedCIContext.createCGImage(output, from: ciInput.extent) else {
            return cropped
        }
        return UIImage(cgImage: rendered, scale: 1, orientation: .up)
    }

    // MARK: - Layout & Drawing Helpers

    private static func pct(_ ratio: Double) -> String {
        String(format: "%.4f%%", ratio * 100)
    }

    private static func formatWithCommas(_ value: Int) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .decimal
        formatter.locale = Locale(identifier: "en_US")
        return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
    }

    private static func wrapText(_ text: String, font: UIFont, maxWidth: CGFloat, maxLines: Int) -> [String] {
        guard !text.isEmpty, maxWidth > 0, maxLines > 0 else { return [] }
        let attrs: [NSAttributedString.Key: Any] = [.font: font]
        if (text as NSString).size(withAttributes: attrs).width <= maxWidth {
            return [text]
        }
        var lines: [String] = []
        var remaining = text[...]

        for lineIdx in 0..<maxLines {
            if remaining.isEmpty { break }
            let isLast = lineIdx == maxLines - 1
            if isLast {
                let tail = String(remaining).trimmingCharacters(in: .whitespaces)
                lines.append(Best50Renderer.truncatedText(tail, font: font, maxWidth: maxWidth))
                break
            }
            var current = ""
            var consumedEnd = remaining.startIndex
            var idx = remaining.startIndex
            while idx < remaining.endIndex {
                let nextIdx = remaining.index(after: idx)
                let candidate = current + String(remaining[idx])
                if (candidate as NSString).size(withAttributes: attrs).width > maxWidth, !current.isEmpty {
                    break
                }
                current = candidate
                consumedEnd = nextIdx
                idx = nextIdx
            }
            lines.append(current)
            remaining = remaining[consumedEnd...]
            while remaining.first == " " {
                remaining = remaining.dropFirst()
            }
        }
        return lines
    }

    private static func layoutAliasRows(aliases: [String], font: UIFont, maxWidth: CGFloat, maxRows: Int) -> [[String]] {
        guard !aliases.isEmpty, maxWidth > 0, maxRows > 0 else { return [] }
        let attrs: [NSAttributedString.Key: Any] = [.font: font]
        let gap: CGFloat = 6
        var rows: [[String]] = [[]]
        var curW: CGFloat = 0
        var placed = 0

        for alias in aliases {
            let clipped = Best50Renderer.truncatedText(alias, font: font, maxWidth: maxWidth - 24)
            let chipW = ceil((clipped as NSString).size(withAttributes: attrs).width) + 20
            let needed = rows[rows.count - 1].isEmpty ? chipW : (gap + chipW)
            if curW + needed <= maxWidth {
                rows[rows.count - 1].append(clipped)
                curW += needed
                placed += 1
            } else if rows.count < maxRows {
                rows.append([clipped])
                curW = chipW
                placed += 1
            } else {
                break
            }
        }

        let overflow = aliases.count - placed
        if overflow > 0 {
            var lastRow = rows[rows.count - 1]
            var remainingOverflow = overflow
            while true {
                let badge = "+\(remainingOverflow)"
                let badgeW = ceil((badge as NSString).size(withAttributes: attrs).width) + 20
                let usedW = lastRow.reduce(CGFloat(0)) { acc, item in
                    acc + ceil((item as NSString).size(withAttributes: attrs).width) + 20
                } + CGFloat(max(0, lastRow.count - 1)) * gap
                let totalWithBadge = lastRow.isEmpty ? badgeW : (usedW + gap + badgeW)
                if totalWithBadge <= maxWidth || lastRow.isEmpty {
                    lastRow.append(badge)
                    break
                }
                lastRow.removeLast()
                remainingOverflow += 1
            }
            rows[rows.count - 1] = lastRow
        }

        return rows.filter { !$0.isEmpty }
    }

    private static func drawCard(rect: CGRect, radius: CGFloat, cg: CGContext) {
        let path = UIBezierPath(roundedRect: rect, cornerRadius: radius)
        UIColor.white.setFill()
        path.fill()
        UIColor.black.withAlphaComponent(0.04).setStroke()
        path.lineWidth = 1
        path.stroke()
    }

    private static func drawPill(
        rect: CGRect,
        fill: UIColor,
        border: UIColor?,
        cornerRadius: CGFloat,
        borderWidth: CGFloat = 1,
        cg: CGContext
    ) {
        let path = UIBezierPath(roundedRect: rect, cornerRadius: cornerRadius)
        fill.setFill()
        path.fill()
        if let border {
            border.setStroke()
            path.lineWidth = borderWidth
            path.stroke()
        }
    }

    private static func drawText(_ text: String, at point: CGPoint, font: UIFont, color: UIColor) {
        (text as NSString).draw(at: point, withAttributes: [.font: font, .foregroundColor: color])
    }

    private static func drawCenteredText(_ text: String, in rect: CGRect, font: UIFont, color: UIColor) {
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let size = (text as NSString).size(withAttributes: attrs)
        let origin = CGPoint(
            x: rect.minX + (rect.width - size.width) / 2,
            y: rect.minY + (rect.height - size.height) / 2
        )
        (text as NSString).draw(at: origin, withAttributes: attrs)
    }

    private static func drawCenterCropped(_ image: UIImage, in rect: CGRect, cg: CGContext) {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return }
        let scale = max(rect.width / size.width, rect.height / size.height)
        let drawSize = CGSize(width: size.width * scale, height: size.height * scale)
        let drawOrigin = CGPoint(
            x: rect.midX - drawSize.width / 2,
            y: rect.midY - drawSize.height / 2
        )
        cg.saveGState()
        cg.clip(to: rect)
        image.draw(in: CGRect(origin: drawOrigin, size: drawSize))
        cg.restoreGState()
    }

    /// Exact light-mode mirror of `DifficultyBadgeAppearance(difficulty:isDark:false, isSelected:isSelected, isSwitcher:true)`.
    private static func switcherChipStyle(
        _ difficulty: DifficultyType,
        isSelected: Bool
    ) -> (fill: UIColor, fg: UIColor, border: UIColor?) {
        if difficulty == .remaster {
            return (
                .white,
                UIColor(hex: 0x762D8C),
                UIColor(hex: 0xCB5EEA).withAlphaComponent(isSelected ? 0.80 : 0.45)
            )
        }
        let base: UIColor
        switch difficulty {
        case .basic: base = UIColor(hex: 0x6FD43D)
        case .advanced: base = UIColor(hex: 0xF8B709)
        case .expert: base = UIColor(hex: 0xFF818D)
        case .master: base = UIColor(hex: 0x9F51DC)
        case .utage, .utagePlayer2: base = UIColor(hex: 0xB12876)
        default: base = UIColor(hex: 0x94A3B8)
        }
        if isSelected {
            let fg: UIColor
            switch difficulty {
            case .basic: fg = UIColor(hex: 0x183C12)
            case .advanced: fg = UIColor(hex: 0x4B3700)
            case .expert: fg = UIColor(hex: 0x681B28)
            case .master: fg = .black
            default: fg = .white
            }
            return (base, fg, nil)
        } else {
            let fg: UIColor
            switch difficulty {
            case .basic: fg = UIColor(hex: 0x025235)
            case .advanced: fg = UIColor(hex: 0x4B3700)
            case .expert: fg = UIColor(hex: 0xC02138)
            case .master: fg = UIColor(hex: 0x671B8D)
            case .utage, .utagePlayer2: fg = UIColor(hex: 0x8F1863)
            default: fg = UIColor(hex: 0x121826)
            }
            return (base.withAlphaComponent(0.18), fg, nil)
        }
    }

    /// Exact mirror of `AppTheme.Palette.genre*` & `MaimaiConstants.genreTextColor`.
    private static func genrePalette(_ genre: String) -> (bg: UIColor, text: UIColor) {
        switch genre {
        case "流行&动漫": return (UIColor(hex: 0xFF9C24), UIColor(hex: 0x8A4800))
        case "niconico & VOCALOID": return (UIColor(hex: 0x12B4FF), UIColor(hex: 0x055C84))
        case "东方Project": return (UIColor(hex: 0xCA6FEB), UIColor(hex: 0x762D8C))
        case "其他游戏": return (UIColor(hex: 0x287516), UIColor(hex: 0x1C560C))
        case "舞萌": return (UIColor(hex: 0xFF4646), UIColor(hex: 0x9A1B1B))
        case "音击&中二节奏": return (UIColor(hex: 0x319DF8), UIColor(hex: 0x125BB8))
        case "宴会場": return (UIColor(hex: 0xDC39B8), UIColor(hex: 0x8F1863))
        default: return (UIColor(hex: 0x319DF8), UIColor(hex: 0x125BB8))
        }
    }
}

private extension UIColor {
    convenience init(hex: UInt32, alpha: CGFloat = 1) {
        let r = CGFloat((hex >> 16) & 0xFF) / 255
        let g = CGFloat((hex >> 8) & 0xFF) / 255
        let b = CGFloat(hex & 0xFF) / 255
        self.init(red: r, green: g, blue: b, alpha: alpha)
    }
}
