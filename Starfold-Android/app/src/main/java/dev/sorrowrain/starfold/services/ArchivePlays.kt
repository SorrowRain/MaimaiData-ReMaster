package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveLink

internal data class ArchivePlayCount(val observedAtMs: Long, val playCount: Long)

internal object ArchivePlaysReader {
    private data class Observation(
        val seq: Long, val time: Long, val binding: String, val parser: Int, val scope: String
    )

    // Direct song IDs already distinguish SD and DX. Keep the raw key until
    // after resolving scope membership, then collapse aliases on each side.
    private data class Chart(val song: Int, val level: Int)

    private fun chart(song: Int, raw: Int, type: String? = null): Chart? {
        if (song <= 0 || raw < 0 || (song < 100_000 && raw > 4)) return null
        if (song < 100_000 && !type.isNullOrEmpty()) {
            val kind = type.lowercase()
            val matches = if (song >= 10_000) kind == "dx" || kind == "deluxe" else kind == "sd" || kind == "standard"
            if (!matches) return null
        }
        return Chart(song, CNDirectSyncEngine.canonicalizeLevelIndex(song, raw))
    }

    private data class Ranked(val chart: Chart, val count: Long, val previous: Long?) {
        val amount get() = count - (previous ?: 0L)
    }

    fun stamp(db: ArchiveDatabase, link: ArchiveLink, seq: Long?): Long? =
        observations(db, link, seq, 1).firstOrNull()?.time

    fun count(db: ArchiveDatabase, link: ArchiveLink, songId: Int, levelIndex: Int, seq: Long?, type: String? = null): ArchivePlayCount? {
        val chart = chart(songId, levelIndex, type) ?: return null
        val latest = observations(db, link, seq, 1).firstOrNull() ?: return null
        val value = counts(db, latest, link, songId)[chart] ?: return null
        return ArchivePlayCount(latest.time, value)
    }

    fun read(db: ArchiveDatabase, link: ArchiveLink, seq: Long?): ArchivePlayTable? {
        val samples = observations(db, link, seq, 2)
        val latest = samples.firstOrNull() ?: return null
        val current = counts(db, latest, link)
        val earlier = samples.getOrNull(1)?.takeIf { it.parser == latest.parser }
        val previous = earlier?.let { counts(db, it, link) }.orEmpty()
        var comparable = false
        val totals = mutableListOf<Ranked>()
        val gains = mutableListOf<Ranked>()
        for ((chart, value) in current) {
            if (value > 0) totals.add(Ranked(chart, value, null))
            val before = previous[chart] ?: continue
            if (value < before) continue
            comparable = true
            if (value > before) gains.add(Ranked(chart, value, before))
        }

        val total = top(totals)
        val increased = top(gains)
        val songs = (total + increased).mapTo(hashSetOf()) { it.chart.song }
        val names = titles(db, songs, seq)
        fun entry(item: Ranked): ArchivePlayEntry {
            val chart = item.chart
            return ArchivePlayEntry(chart.song, chart.level, item.count, names[chart] ?: "ID ${chart.song}", item.previous)
        }
        return ArchivePlayTable(latest.time, total.map(::entry),
            if (comparable) earlier?.time else null, increased.map(::entry))
    }

    private fun top(values: List<Ranked>) = values.sortedWith(compareByDescending<Ranked> { it.amount }
        .thenBy { it.chart.song }.thenBy { it.chart.level }).take(50)

    // The home page only needs this metadata. Do not load the scope JSON there.
    private fun observations(db: ArchiveDatabase, link: ArchiveLink, seq: Long?, limit: Int): List<Observation> =
        db.rows("""
            SELECT seq,observed_ms,binding,parser,scope FROM observations
            WHERE source='cn.full' AND binding=? COLLATE NOCASE AND version=? AND coverage='complete' AND seq<=?
            ORDER BY seq DESC LIMIT ?
        """, link.id, link.version.toString(), (seq ?: Long.MAX_VALUE).toString(), limit.toString()).map { row ->
            val parser = row[3]?.toIntOrNull()
            if (parser == null || parser <= 0) throw RecordRepository.Failure.Unreadable()
            Observation(row[0]!!.toLong(), row[1]!!.toLong(), row[2]!!, parser,
                row[4] ?: throw RecordRepository.Failure.Unreadable())
        }

    private fun counts(db: ArchiveDatabase, sample: Observation, link: ArchiveLink, songId: Int? = null): Map<Chart, Long> {
        val raw = db.scalar("SELECT ordered_keys FROM scopes WHERE digest=?", sample.scope)
            ?: throw RecordRepository.Failure.Unreadable()
        val keys = RecordRepository.json.decodeFromString<List<String>>(raw)
        val result = hashMapOf<Chart, Long>()
        // Limit bound variables for older SQLite. The writer stores changes only.
        // Check validity after the latest version lookup so a null cannot revive an older count.
        for (chunk in keys.asSequence().chunked(500)) {
            val scope = chunk.joinToString(",") { "(?)" }
            val args = chunk + listOfNotNull(sample.binding, link.version.toString(), sample.seq.toString(), songId?.toString())
            val rows = db.rows("""
                WITH scope(chart_key) AS (VALUES $scope)
                SELECT c.song_id,c.level_index,c.play_count,c.type
                FROM scope s JOIN chart_versions c ON c.rowid=(
                    SELECT v.rowid FROM chart_versions v
                    WHERE v.source='cn.full' AND v.binding=? AND v.version=? AND v.chart_key=s.chart_key AND v.seq<=?
                    ORDER BY v.seq DESC LIMIT 1
                )
                WHERE typeof(c.play_count)='integer' AND c.play_count>=0 ${if (songId == null) "" else "AND c.song_id=?"}
            """, *args.toTypedArray())
            for (row in rows) {
                val song = row[0]?.toIntOrNull() ?: continue
                val level = row[1]?.toIntOrNull() ?: continue
                val chart = chart(song, level, row[3]) ?: continue
                val count = row[2]?.toLongOrNull() ?: continue
                result[chart] = maxOf(result[chart] ?: 0L, count)
            }
        }
        return result
    }

    private fun titles(db: ArchiveDatabase, songs: Set<Int>, seq: Long?): Map<Chart, String> {
        if (songs.isEmpty()) return emptyMap()
        val ids = songs.joinToString(",") { "?" }
        val end = (seq ?: Long.MAX_VALUE).toString()
        val rows = db.rows("""
            SELECT song_id,level_index,title,type FROM display_scores
            WHERE first_seq<=? AND (end_seq IS NULL OR end_seq>?) AND song_id IN ($ids)
            ORDER BY song_id,level_index,title DESC
        """, end, end, *songs.map { it.toString() }.toTypedArray())
        val titles = hashMapOf<Chart, String>()
        for (row in rows) {
            val song = row[0]?.toIntOrNull() ?: continue
            val level = row[1]?.toIntOrNull() ?: continue
            val chart = chart(song, level, row[3]) ?: continue
            titles[chart] = row[2]?.takeIf { it.isNotBlank() } ?: continue
        }
        return titles
    }
}
