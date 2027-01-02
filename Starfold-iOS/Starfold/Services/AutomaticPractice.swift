import Foundation

/// A fresh projection of the local catalog and score snapshot. Only the cursor travels
/// between batches. The colour, constant and style estimates never become player preferences.
enum AutomaticPractice {
    struct Sample {
        let id: Int
        let index: Int
        let level: String
        let tenths: Int
        let achievement: Int
        let style: ChartStyle?
        let inBest: Bool
    }

    private struct RangeEstimate {
        let index: Int
        let level: String
        let center: Int
        let upper: Int
        let allowTrial: Bool
        let personal: Bool
    }

    private struct Candidate {
        let row: PracticeChart
        let rank: Int
        let explorationRank: Int
    }

    static func page(query: PracticeQuery, input: RatingInput, available: [SongData]) -> PracticePage {
        let samples = observations(available, input)
        let focus = estimate(samples, available: available)
        let current = PracticeQuery(level: focus.level, index: focus.index, batch: query.batch,
                                    automaticOptions: .init())
        let pool = candidates(focus, samples, available, input, blocked: input.queued)
        // Remove bookmarks after placing the cursor. Reserving a song in a later hand
        // must not shift its neighbours or send the cursor back to the beginning.
        let start = pool.isEmpty ? 0 : max(0, current.batch) % pool.count
        var ordered: [PracticeChart] = []
        var stride = 0
        var nextList: PracticeQuery?
        for step in pool.indices {
            let offset = (start + step) % pool.count
            guard let row = pool[offset] else { continue }
            // A card advances three songs. A full list starts at the first unseen candidate.
            if ordered.count == PracticeGroup.limit {
                nextList = current.nextBatch(stride: step)
                break
            }
            if ordered.count < 3 { stride = step + 1 }
            ordered.append(PracticeChart(song: row.song, index: row.index, level: row.level, ds: row.ds,
                                         labels: [], achievement: row.achievement, redLevel: nil,
                                         hasScoreConflict: row.hasScoreConflict, canConfirmUnplayed: row.canConfirmUnplayed,
                                         style: row.style, gainTier: row.gainTier))
        }
        // Keep a measured MASTER trial last. Gains take precedence within the usual colour.
        func handOrder(_ row: PracticeChart) -> Int {
            if row.index != focus.index { return 4 }
            let exploring = Int((row.ds * 10).rounded()) >= focus.center + 2
            return (row.gainTier == nil ? 2 : 0) + (exploring ? 1 : 0)
        }
        let rows = ordered.prefix(3).sorted { handOrder($0) < handOrder($1) }
        let hint: String
        if !input.catalogReady { hint = "等待曲库加载" }
        else if !rows.isEmpty { hint = "" }
        else if !pool.isEmpty { hint = "匹配曲目已加入待打" }
        else { hint = "当前范围暂无匹配谱面" }
        let preview = PracticePreview(hint: hint, suggestion: focus.personal ? rows.first?.ref : nil)
        return PracticePage(query: current, rows: rows, canRefresh: ordered.count > 3,
                            nextBatch: current.nextBatch(stride: stride), preview: preview,
                            groups: PracticeGroup.partition(rows + ordered.dropFirst(rows.count)), nextList: nextList)
    }

    private static func observations(_ available: [SongData], _ input: RatingInput) -> [Sample] {
        guard input.hasScores else { return [] }
        let best = Dictionary((input.best50.b35 + input.best50.b15).filter {
            !$0.isUtage && $0.achievements <= 101 && CheckDisplayMode.clear.isCompleted($0)
        }.map { (ScoreRecommender.chartPlanKey(songId: $0.songId, difficultyIndex: $0.levelIndex), $0) },
                              uniquingKeysWith: { first, _ in first })
        var samples: [Sample] = []
        for song in available {
            for index in song.charts.indices where index <= 4 {
                let key = ScoreRecommender.chartPlanKey(songId: song.numericId, difficultyIndex: index)
                guard let score = input.recordsByKey[key] ?? best[key], score.type == song.type,
                      score.achievements <= 101, CheckDisplayMode.clear.isCompleted(score),
                      song.isStandardChart(index), song.ds[index] <= 15.9,
                      !ScoreRecommender.hasScoreConflict(song: song, index: index,
                          recordsByKey: input.recordsByKey, best50: input.best50) else { continue }
                let style = index >= 2 ? input.tags.lookup(song: song, index: index, expectedType: score.type)?.style : nil
                samples.append(Sample(id: song.numericId, index: index, level: song.level[index],
                                      tenths: Int((song.ds[index] * 10).rounded()),
                                      achievement: Int((score.achievements * 10_000).rounded()),
                                      style: style, inBest: best[key]?.type == song.type))
            }
        }
        return samples
    }

    private static func estimate(_ samples: [Sample], available: [SongData]) -> RangeEstimate {
        let groups = Dictionary(grouping: samples, by: \.index)
        let best = samples.filter(\.inBest)
        let majority = [2, 3].first { colour in
            best.count >= 15 && best.filter { $0.index == colour }.count * 3 >= best.count * 2
        }
        let green = groups[0]?.count ?? 0
        let yellow = groups[1]?.count ?? 0
        let red = groups[2]?.count ?? 0
        let purple = groups[3]?.count ?? 0
        let index: Int
        if let majority { index = majority }
        else if green > max(yellow, red, purple) { index = 0 }
        else if yellow > 0 && yellow >= max(red, purple) { index = 1 }
        else if purple >= 5 && purple > red { index = 3 }
        else if red > 0 { index = 2 }
        else if purple > 0 { index = 3 }
        else if groups[4] != nil { index = 4 }
        else {
            // A missing low-level catalog never licenses an EXPERT or MASTER jump.
            let beginner = available.contains { $0.isStandardChart(0) && $0.ds[0] <= 5 } ? 0 : 1
            let preferred = beginner == 0 ? 30 : 60
            let ceiling = beginner == 0 ? 50 : 70
            let nearest = available.filter { $0.isStandardChart(beginner) && $0.ds[beginner] <= Double(ceiling) / 10 }
                .min { left, right in
                    let first = abs(Int((left.ds[beginner] * 10).rounded()) - preferred)
                    let second = abs(Int((right.ds[beginner] * 10).rounded()) - preferred)
                    return first == second ? left.numericId < right.numericId : first < second
                }
            let center = nearest.map { Int(($0.ds[beginner] * 10).rounded()) } ?? preferred
            return RangeEstimate(index: beginner, level: nearest?.level[beginner] ?? "6", center: center,
                                 upper: min(ceiling, center + 10), allowTrial: false, personal: false)
        }
        let cleared = groups[index] ?? []
        // High EXPERT clears qualify a trial without displacing the rest of the player's range.
        let evidence = majority != nil ? best.filter { $0.index == index } : cleared
        // Lower median, with at least three clears at or above the chosen constant when possible.
        let ranked = evidence.sorted { $0.tenths != $1.tenths ? $0.tenths > $1.tenths : $0.id > $1.id }
        let anchor = ranked[min(ranked.count - 1, max(2, ranked.count / 2))]
        let nearby = cleared.filter { abs($0.tenths - anchor.tenths) <= 5 }.map(\.achievement).sorted()
        let typical = nearby.count >= 3 ? nearby[(nearby.count - 1) / 2] : 0
        let step = typical >= 995_000 ? 5 : (typical >= 970_000 ? 3 : (typical >= 900_000 ? 1 : 0))
        // EXPERT 13 clears can justify a gentle MASTER trial, not a stream of harder EXPERT charts.
        let ceiling = index == 2 ? 129 : 159
        let center = min(anchor.tenths, ceiling)
        let allowTrial = index == 2 && center >= 120 &&
            cleared.lazy.filter { PracticeQuery.trialLevels.contains($0.level) }.prefix(3).count == 3
        return RangeEstimate(index: index, level: center < anchor.tenths ? "12+" : anchor.level, center: center,
                             upper: min(ceiling, center + step), allowTrial: allowTrial,
                             personal: index == 2 && red >= 3 || index >= 3 && cleared.count >= 5)
    }

    /// Compare multiple independent charts to other known styles in a narrow band.
    /// A single exceptional result, or an easier sample for one style, cannot win the vote.
    static func affinity(_ style: ChartStyle, index: Int, tenths: Int, samples: [Sample]) -> Int {
        var seen = Set<Int>()
        let local = samples.filter {
            $0.index == index && $0.style != nil && abs($0.tenths - tenths) <= 3 && seen.insert($0.id).inserted
        }
        let own = local.filter { $0.style == style }
        let peers = local.filter { $0.style != style }
        guard own.count >= 3, peers.count >= 3 else { return 0 }
        func median(_ values: [Int]) -> Int { values.sorted()[(values.count - 1) / 2] }
        guard abs(median(own.map(\.tenths)) - median(peers.map(\.tenths))) <= 1 else { return 0 }
        let baseline = median(peers.map(\.achievement))
        if own.filter({ $0.achievement >= baseline + 3_000 }).count * 3 >= own.count * 2 { return 1 }
        if own.filter({ $0.achievement <= baseline - 3_000 }).count * 3 >= own.count * 2 { return -1 }
        return 0
    }

    private static func candidates(_ focus: RangeEstimate, _ samples: [Sample], _ available: [SongData],
                                   _ input: RatingInput, blocked: Set<ChartRef>) -> [PracticeChart?] {
        var weights: [ChartStyle: [Int: Int]] = [:]
        var regular: [Candidate] = []
        var trials: [PracticePicker.Trial] = []
        let lower = focus.center - (focus.index <= 1 ? 10 : 8)
        for song in available {
            if focus.allowTrial, let entry = PracticePicker.trial(song, input, includeQueued: true) {
                trials.append(entry)
            }
            guard song.isStandardChart(focus.index), song.ds[focus.index] <= 15.9 else { continue }
            let tenths = Int((song.ds[focus.index] * 10).rounded())
            guard (lower...focus.upper).contains(tenths),
                  let row = PracticePicker.chart(song, focus.index, input, includeQueued: true) else { continue }
            var weight = 0
            if let style = row.style {
                weight = weights[style]?[tenths] ?? affinity(style, index: focus.index, tenths: tenths, samples: samples)
                weights[style, default: [:]][tenths] = weight
            }
            let delta = tenths - focus.center
            // A style vote is weaker than even one tenth of a constant.
            let rank = abs(delta) * 4 + (row.achievement == nil ? 0 : 1) - weight * 2
            let exploration = abs(delta - 2) * 4 + (row.achievement == nil ? 0 : 2) + abs(weight)
            regular.append(Candidate(row: row, rank: rank, explorationRank: exploration))
        }
        return interleave(regular, trials, blocked: blocked)
    }

    private static func interleave(_ candidates: [Candidate], _ trials: [PracticePicker.Trial],
                                   blocked: Set<ChartRef>) -> [PracticeChart?] {
        // Prefer a real gain within each eligible pool, never a larger gain or a harder chart.
        func ranked(_ rank: KeyPath<Candidate, Int>) -> [PracticeChart] {
            candidates.sorted {
                if ($0.row.gainTier == nil) != ($1.row.gainTier == nil) { return $0.row.gainTier != nil }
                let left = $0[keyPath: rank], right = $1[keyPath: rank]
                return left != right ? left < right : $0.row.song.numericId > $1.row.song.numericId
            }.map(\.row)
        }
        let familiar = ranked(\.rank)
        let fresh = ranked(\.explorationRank)
        let exploration = trials.sorted {
            if ($0.row.gainTier == nil) != ($1.row.gainTier == nil) { return $0.row.gainTier != nil }
            return PracticePicker.trialOrder($0, $1)
        }.map(\.row) + fresh
        // Preserve the song's cursor position, but pick its edition only after checking the exact
        // chart. The two rankings may favour different editions, or a measured MASTER trial.
        typealias SongName = PracticePicker.SongName
        func options(_ rows: [PracticeChart]) -> [SongName: PracticeChart] {
            var result: [SongName: PracticeChart] = [:]
            for row in rows where !blocked.contains(row.ref) {
                let name = SongName(row.song)
                if result[name] == nil { result[name] = row }
            }
            return result
        }
        let regular = options(familiar)
        let alternate = options(exploration)
        var used = Set<SongName>()
        var ordinary = 0
        var other = 0
        var slots: [PracticeChart?] = []
        func take(_ rows: [PracticeChart], _ cursor: inout Int, exploring: Bool = false) -> Bool {
            while cursor < rows.count {
                let name = SongName(rows[cursor].song)
                cursor += 1
                guard used.insert(name).inserted else { continue }
                slots.append(exploring ? alternate[name] : regular[name] ?? alternate[name])
                return true
            }
            return false
        }
        while take(familiar, &ordinary) && take(familiar, &ordinary) {
            _ = take(exploration, &other, exploring: true)
        }
        if !trials.isEmpty { spaceTrials(&slots, fallback: regular) }
        return slots
    }

    /// Preserve two regular EXPERT songs between trials, including across the cursor wrap.
    /// If a trial no longer fits, use the same song's unqueued EXPERT version when available.
    private static func spaceTrials(_ slots: inout [PracticeChart?],
                                    fallback: [PracticePicker.SongName: PracticeChart]) {
        var regular = 2
        var firstTrial: Int?
        var lastTrial: Int?
        for offset in slots.indices {
            guard let row = slots[offset] else { continue }
            if row.trialCue == nil {
                regular += 1
            } else if regular < 2 {
                slots[offset] = fallback[PracticePicker.SongName(row.song)]
                if slots[offset] != nil { regular += 1 }
            } else {
                regular = 0
                firstTrial = firstTrial ?? offset
                lastTrial = offset
            }
        }
        if let firstTrial, let lastTrial, let row = slots[lastTrial],
           regular + slots.prefix(firstTrial).compactMap({ $0 }).count < 2 {
            slots[lastTrial] = fallback[PracticePicker.SongName(row.song)]
        }
    }
}
