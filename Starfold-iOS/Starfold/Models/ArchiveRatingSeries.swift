import Foundation

/// The plot shows recent settlements. A parent selection may also be older or still pending.
struct ArchiveRatingSeries {
    struct Sample {
        let seq: Int64
        let observedAtMs: Int64
        let x: CGFloat
        let y: CGFloat

        var day: String { String(ArchiveDisplay.time(observedAtMs).dropFirst(5).prefix(5)) }
    }

    struct Delta: Equatable {
        let total: Int
        let b35: Int
        let b15: Int

        static func label(_ value: Int) -> String {
            if value == 0 { return "持平" }
            return (value > 0 ? "+" : "") + String(value)
        }
    }

    struct Selection: Equatable {
        let index: Int
        let batch: ArchiveBatch
        let delta: Delta?
        let note: String?

        var timestamp: String {
            ArchiveDisplay.time(batch.observedAtMs) + " · " + ArchiveDisplay.mode(batch.mode)
        }

        // ArchiveDisplay.time uses yyyy-MM-dd HH:mm. Keep the year in the spoken value.
        var shortTimestamp: String { String(timestamp.dropFirst(5)) }

        var value: String {
            func metric(_ name: String, _ value: Int, _ change: Int?) -> String {
                let result = "\(name) \(value)"
                guard let change else { return result }
                if change == 0 { return result + "，与上次持平" }
                return result + (change > 0 ? "，较上次增加 " : "，较上次减少 ") + String(abs(change))
            }
            let rating = batch.rating.map {
                [metric("总分", $0.cnRating, delta?.total), metric("B35", $0.b35Rating, delta?.b35),
                 metric("B15", $0.b15Rating, delta?.b15)].joined(separator: "，")
            }
            return [timestamp, rating ?? "Rating 待计算", note].compactMap { $0 }.joined(separator: "，")
        }
    }

    let batches: [ArchiveBatch]
    let samples: [Sample]
    /// Every history row looks itself up, including while the plot is scrubbed.
    private let positions: [Int64: Int]
    /// Sequences whose displayed predecessor had no missing, pending or invalid settlement in between.
    private let contiguous: Set<Int64>

    init(batches: [ArchiveBatch]) {
        var settled: [ArchiveBatch] = []
        var contiguous = Set<Int64>()
        var lastValidSeq: Int64?
        for batch in batches {
            guard let rating = batch.rating,
                  rating.cnRating >= 0, rating.b35Rating >= 0, rating.b15Rating >= 0 else {
                lastValidSeq = nil
                continue
            }
            let adjacent = lastValidSeq == batch.seq - 1
            // Skip consecutive saves where every score and rating component stayed identical.
            if let prev = settled.last, adjacent, !batch.hasScoreChange, !batch.isLegacy, !prev.isLegacy,
               let last = prev.rating,
               rating.cnRating == last.cnRating, rating.b35Rating == last.b35Rating, rating.b15Rating == last.b15Rating,
               batch.catalog == prev.catalog, batch.rules == prev.rules {
                lastValidSeq = batch.seq
                continue
            }
            if adjacent && !settled.isEmpty { contiguous.insert(batch.seq) }
            settled.append(batch)
            lastValidSeq = batch.seq
        }
        self.contiguous = contiguous
        if let latest = batches.last, latest.rating == nil {
            self.batches = settled + [latest]
        } else {
            self.batches = settled
        }
        positions = Dictionary(self.batches.enumerated().map { ($0.element.seq, $0.offset) },
                               uniquingKeysWith: { first, _ in first })
        let visible = settled.suffix(12)
        let ratings = visible.compactMap { $0.rating?.cnRating }
        let high = ratings.max() ?? 0
        let low = ratings.min() ?? 0
        samples = ratings.enumerated().map { index, rating in
            let batch = visible[visible.startIndex + index]
            return Sample(
                seq: batch.seq, observedAtMs: batch.observedAtMs,
                x: ratings.count == 1 ? 0.5 : CGFloat(index) / CGFloat(ratings.count - 1),
                y: high == low ? 0.5 : CGFloat(high - rating) / CGFloat(high - low)
            )
        }
    }

    func seq(at fraction: CGFloat) -> Int64? {
        guard !samples.isEmpty else { return nil }
        let index = Int((min(1, max(0, fraction)) * CGFloat(samples.count - 1)).rounded())
        return samples[index].seq
    }

    func selection(for seq: Int64) -> Selection? {
        guard !batches.isEmpty else { return nil }
        let index = positions[seq] ?? batches.count - 1
        let batch = batches[index]
        let previous = index > 0 ? batches[index - 1] : nil
        func result(delta: Delta? = nil, note: String? = nil) -> Selection {
            Selection(index: index, batch: batch, delta: delta, note: note)
        }
        guard let rating = batch.rating else {
            guard let previous, let last = previous.rating else { return result() }
            return result(note: "最近结算 \(ArchiveDisplay.time(previous.observedAtMs)) · \(last.cnRating)")
        }
        // The reader can omit pending or invalid rows between two displayed settlements.
        guard let previous, let last = previous.rating, batch.seq > 0, contiguous.contains(batch.seq) else {
            if batch.isLegacy { return result(note: "旧版摘要") }
            return result(note: batch.seq > 1 ? "缺少上次结算记录" : nil)
        }
        if !batch.isLegacy && !previous.isLegacy {
            guard let catalog = batch.catalog, !catalog.isEmpty, let rules = batch.rules, !rules.isEmpty,
                  previous.catalog?.isEmpty == false, previous.rules?.isEmpty == false else {
                return result(note: "缺少算分信息，无法比较增量")
            }
            guard catalog == previous.catalog, rules == previous.rules else {
                return result(note: "曲库或算分规则已变，无法比较增量")
            }
        }
        return result(delta: Delta(total: rating.cnRating - last.cnRating,
                                   b35: rating.b35Rating - last.b35Rating,
                                   b15: rating.b15Rating - last.b15Rating))
    }
}
