package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.SongData

internal data class DXProgress(
    val stars: Int,
    val maximum: Int,
    val current: Int,
    val gap: Int
) {
    companion object {
        private val rates = intArrayOf(85, 90, 93, 95, 97)

        fun threshold(maximum: Int, stars: Int): Int? {
            if (maximum <= 0 || stars !in 1..rates.size) return null
            return ((maximum.toLong() * rates[stars - 1] + 99) / 100).toInt()
        }

        fun earnedStars(score: Int, maximum: Int): Int? {
            if (score !in 1..maximum) return null
            return rates.indexOfLast { score * 100L >= maximum.toLong() * it }.takeIf { it >= 0 }?.plus(1)
        }

        /** A chart already at four stars approaches five; otherwise it approaches four. */
        fun project(song: SongData, index: Int, input: RatingInput): DXProgress? {
            if (!input.catalogReady || !input.hasScores) return null
            val maximum = song.maximumDXScore(index) ?: return null
            val four = threshold(maximum, 4) ?: return null
            if (ScoreRecommender.hasScoreConflict(song, index, input.recordsByKey, input.best50)) return null
            val record = input.record(song, index)?.takeIf {
                !it.isUtage && it.songId == song.numericId && it.type == song.type && it.levelIndex == index &&
                    it.dxScore in 1..maximum
            } ?: return null
            val target = if (record.dxScore >= four) 5 else 4
            val targetThreshold = threshold(maximum, target) ?: return null
            return DXProgress(
                stars = target,
                maximum = maximum,
                current = record.dxScore,
                gap = (targetThreshold - record.dxScore).coerceAtLeast(0)
            )
        }
    }
}
