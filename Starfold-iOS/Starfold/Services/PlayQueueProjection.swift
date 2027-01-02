import Foundation

/// One note for the dashboard column, the full list and the spoken description.
struct PlayQueueNote: Equatable, Sendable {
    let title: String
    let detail: String?

    init(_ title: String, _ detail: String? = nil) {
        self.title = title
        self.detail = detail
    }

    var line: String { detail.map { "\(title)  \($0)" } ?? title }
}

/// The original reference stays removable even when the current catalog cannot open it.
struct PlayQueueEntry: Identifiable, Sendable {
    let id: String
    let chart: ChartRef?
    let unresolvedKey: String?
    let song: SongData?
    let title: String
    let badge: String
    let currentText: String?
    let note: PlayQueueNote?
    var context: String? { note?.line }
}

/// Render the saved order, never a recommendation ranking. The caller supplies a single board and score snapshot.
enum PlayQueueProjection {
    static func rows(waiting: PlayQueue, input: RatingInput, goals: [ChecklistGoal] = [],
                     dxEnabled: Bool = false) -> [PlayQueueEntry] {
        guard !waiting.isEmpty else { return [] }
        // An indexed miss must not scan the full catalog for every retired chart.
        var catalog = RatingInput(songsById: input.songsById, catalogReady: input.catalogReady)
        if input.catalogReady && catalog.songsById.isEmpty && !waiting.charts.isEmpty {
            catalog.songsById = Dictionary(grouping: input.songs, by: \.numericId)
                .compactMapValues { $0.count == 1 ? $0.first : nil }
        }
        let targets = goals.compactMap { Target($0, input: input) }
        var result = waiting.charts.map { ref -> PlayQueueEntry in
            let song = ref.resolve(in: catalog)
            let fallback = DifficultyType(rawValue: ref.index)?.shortName ?? "?"
            let badge = song.map { PracticePicker.badge(for: $0, index: ref.index) } ?? "\(ref.type) \(fallback)"
            func entry(_ currentText: String? = nil, _ hint: PlayQueueNote? = nil) -> PlayQueueEntry {
                PlayQueueEntry(id: "chart:\(ref.songID):\(ref.type):\(ref.index):\(ref.title)", chart: ref,
                               unresolvedKey: nil, song: song, title: ref.title, badge: badge,
                               currentText: currentText, note: hint)
            }
            guard let song else {
                return entry(nil, PlayQueueNote(input.catalogReady ? "当前区服暂无此谱" : "当前区服曲库未就绪"))
            }
            let saved = waiting.intent(for: ref)
            if input.hasScores && ScoreRecommender.hasScoreConflict(
                song: song, index: ref.index, recordsByKey: input.recordsByKey, best50: input.best50
            ) {
                return entry(nil, PlayQueueNote("成绩待核对"))
            }
            let bucket = song.basicInfo.isNew ? input.best50.b15 : input.best50.b35
            let record = input.hasScores ? input.record(song: song, index: ref.index) ?? bucket.first {
                $0.songId == song.numericId && $0.levelIndex == ref.index && $0.type == song.type
            } : nil
            if let record, !valid(record) {
                // A valid DX score does not require a reported achievement percentage.
                if case let .dx(stars) = saved {
                    return entry(nil, dxHint(stars, song: song, index: ref.index, record: dxEnabled ? record : nil))
                }
                return entry(nil, PlayQueueNote("成绩待核对"))
            }
            let full = input.hasScores && !input.isQuickSync && !input.recordsByKey.isEmpty
            let current = record.map { ArchiveDisplay.achievement($0.achievements) } ?? (full ? "未游玩" : nil)
            if saved == .pushGrade(CheckDisplayMode.ap.title) {
                return entry(current, apHint(song: song, index: ref.index, record: record, input: input))
            }
            let intent = saved ?? (input.hasScores ? inferredGoal(targets, song: song, index: ref.index,
                                                                   record: record, quick: input.isQuickSync) : nil)
            let hint = context(intent, song: song, index: ref.index, record: record,
                               quick: input.hasScores && input.isQuickSync, dxEnabled: dxEnabled) {
                // A quick sync cannot prove that a missing chart is unplayed. Its saved
                // grade still has a conditional gain against the current Best 50.
                if record == nil && !full {
                    guard case .pushGrade = saved, input.hasScores, !input.recordsByKey.isEmpty else { return [] }
                }
                return ScoreRecommender.chartGains(for: song, index: ref.index,
                                                   achievement: record?.achievements, best50: input.best50)
            }
            return entry(current, hint)
        }
        // The old set had no ordering or edition. Only the migration layer can bind it to a chart.
        result.append(contentsOf: waiting.unresolved.sorted().map(legacyEntry))
        return result
    }

    private static func valid(_ record: ProberRecord) -> Bool {
        record.achievements > 0 && record.achievements <= 101
    }

    /// Mirror the saved checklist's primary range, not an expanded detail filter or its ranked picks.
    private struct Target {
        let goal: ChecklistGoal
        let scope: PlateCheckScope?

        init?(_ goal: ChecklistGoal, input: RatingInput) {
            self.goal = goal
            if goal.isPlate {
                guard let plate = goal.resolve(in: input.scopes, region: input.region), goal.supports(plate) else { return nil }
                scope = plate
            } else {
                guard goal.levelIndex != nil else { return nil }
                scope = nil
            }
        }

        func includes(_ song: SongData, index: Int) -> Bool {
            guard let scope else { return song.level[safe: index] == goal.key }
            guard let difficulty = DifficultyType(rawValue: index),
                  difficulty == .master || difficulty == .remaster else { return false }
            return scope.contains(song, difficulty: difficulty)
        }
    }

    private static func inferredGoal(_ targets: [Target], song: SongData, index: Int,
                                     record: ProberRecord?, quick: Bool) -> PlayIntent? {
        var completed: PlayIntent?
        var unconfirmed: PlayIntent?
        for target in targets where target.includes(song, index: index) {
            let mode = target.goal.mode
            if mode.isCompleted(record) {
                if completed == nil { completed = .goal(mode) }
            } else if quick && mode != .sss && mode != .clear {
                if unconfirmed == nil { unconfirmed = .goal(mode) }
            } else {
                return .goal(mode)
            }
        }
        return unconfirmed ?? completed
    }

    private static func context(_ intent: PlayIntent?, song: SongData, index: Int, record: ProberRecord?,
                                quick: Bool, dxEnabled: Bool, tiers: () -> [RatingGainTier]) -> PlayQueueNote? {
        switch intent {
        case .goal(let mode):
            if mode.isCompleted(record) { return PlayQueueNote("已达成 \(mode.title)") }
            let pending = quick && mode != .sss && mode != .clear
            return PlayQueueNote("目标 \(mode.title)", pending ? "待完整同步" : nil)
        case .dx(let stars):
            // A saved goal is the player's note. Only its calculated gap is optional.
            return dxHint(stars, song: song, index: index, record: dxEnabled ? record : nil)
        case .grade(let label), .pushGrade(let label):
            let target = "目标 \(label)"
            guard let spec = ScoreRecommender.gainTiers.first(where: { $0.label == label }) else { return nil }
            if let record {
                let gap = spec.achiTenThousandths - Int((record.achievements * 10_000).rounded())
                if gap <= 0 { return PlayQueueNote("已达成 \(label)") }
                if case .grade = intent {
                    return PlayQueueNote(target, "还差 \(ArchiveDisplay.achievement(Double(gap) / 10_000))")
                }
            }
            if case .pushGrade = intent, let tier = tiers().first(where: { $0.label == label }) {
                return PlayQueueNote(target, "可加 \(tier.gain) 分")
            }
            return PlayQueueNote(target)
        case .practice, nil:
            if let tier = tiers().first { return PlayQueueNote("目标 \(tier.label)", "可加 \(tier.gain) 分") }
            return intent == .practice ? PlayQueueNote("练习") : nil
        }
    }

    private static func apHint(song: SongData, index: Int, record: ProberRecord?, input: RatingInput) -> PlayQueueNote {
        if CheckDisplayMode.ap.isCompleted(record) { return PlayQueueNote("已达成 AP") }
        let target = PlayQueueNote("目标 AP")
        if input.hasScores && input.isQuickSync { return PlayQueueNote(target.title, "待完整同步") }
        guard input.hasScores, input.region.usesAPBonus, record != nil || !input.recordsByKey.isEmpty,
              index >= 2, song.isStandardChart(index),
              ScoreRecommender.chartGains(for: song, index: index, achievement: record?.achievements,
                                          best50: input.best50, limit: 1).isEmpty else { return target }
        let baseline = ScoreRecommender.bucketBaselineRating(for: song, difficultyIndex: index, best50: input.best50)
        let table = RatingCalculator.buildTierRows(
            ds: song.ds[index], currentAchievement: record?.achievements, currentIsAP: record?.isAllPerfect == true,
            b50BaselineRating: baseline, includeAPBonusRow: true
        )
        // Do not attribute a missing bucket entry's full Rating to the AP bonus.
        guard let gain = table.first(where: \.isAPRow)?.b50Gain, gain == 1 else { return target }
        return PlayQueueNote(target.title, "可加 \(gain) 分")
    }

    private static func dxHint(_ stars: Int, song: SongData, index: Int, record: ProberRecord?) -> PlayQueueNote {
        let label = stars == 4 ? "DX 四星" : "DX 五星"
        guard let maximum = song.maximumDXScore(index), let current = record?.dxScore, current > 0, current <= maximum,
              let threshold = DXProgress.threshold(maximum: maximum, stars: stars) else { return PlayQueueNote("目标 \(label)") }
        if current >= threshold { return PlayQueueNote("已达成 \(label)") }
        return PlayQueueNote("目标 \(label)", "还差 \(threshold - current) 分")
    }

    private static func legacyEntry(_ key: String) -> PlayQueueEntry {
        let parts = key.split(separator: "_", omittingEmptySubsequences: false)
        var title = "旧规划谱面"
        var badge = "待确认"
        if parts.count == 2, let id = Int(parts[0]), id > 0, let index = Int(parts[1]), (0...4).contains(index),
           key == ScoreRecommender.chartPlanKey(songId: id, difficultyIndex: index) {
            title = "曲目 ID \(id)"
            badge = DifficultyType(rawValue: index)?.shortName ?? badge
        }
        return PlayQueueEntry(id: "legacy:\(key)", chart: nil, unresolvedKey: key, song: nil, title: title,
                              badge: badge, currentText: nil, note: PlayQueueNote("旧规划暂未匹配"))
    }
}
