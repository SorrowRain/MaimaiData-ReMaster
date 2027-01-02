import Foundation

struct DXProgress: Sendable, Equatable {
    let stars: Int
    let maximum: Int
    let current: Int
    let gap: Int

    private static let rates = [85, 90, 93, 95, 97]

    static func threshold(maximum: Int, stars: Int) -> Int? {
        guard (1...Int(Int32.max)).contains(maximum), (1...rates.count).contains(stars) else { return nil }
        return (maximum * rates[stars - 1] + 99) / 100
    }

    static func earnedStars(score: Int, maximum: Int) -> Int? {
        guard (1...Int(Int32.max)).contains(maximum), score > 0, score <= maximum else { return nil }
        return rates.lastIndex { score * 100 >= maximum * $0 }.map { $0 + 1 }
    }

    /// A chart already at four stars approaches five; otherwise it approaches four.
    static func project(song: SongData, index: Int, input: RatingInput) -> DXProgress? {
        guard input.catalogReady, input.hasScores,
              let maximum = song.maximumDXScore(index),
              let four = threshold(maximum: maximum, stars: 4),
              !ScoreRecommender.hasScoreConflict(song: song, index: index,
                                                 recordsByKey: input.recordsByKey, best50: input.best50),
              let record = input.record(song: song, index: index),
              !record.isUtage, record.songId == song.numericId, record.type == song.type,
              record.levelIndex == index, (1...maximum).contains(record.dxScore) else { return nil }
        let target = record.dxScore >= four ? 5 : 4
        guard let targetThreshold = threshold(maximum: maximum, stars: target) else { return nil }
        return DXProgress(stars: target, maximum: maximum, current: record.dxScore,
                          gap: max(0, targetThreshold - record.dxScore))
    }
}
