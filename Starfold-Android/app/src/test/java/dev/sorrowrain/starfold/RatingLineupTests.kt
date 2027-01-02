package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.CheckDisplayMode
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlateCheckScope
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingWidgetKind
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.LevelCheckChartItem
import dev.sorrowrain.starfold.services.LevelCheckDSBucket
import dev.sorrowrain.starfold.services.RatingDeck
import dev.sorrowrain.starfold.services.RatingDistances
import dev.sorrowrain.starfold.services.widgetGroups
import dev.sorrowrain.starfold.services.RatingTileData
import dev.sorrowrain.starfold.services.RatingTileRequest
import dev.sorrowrain.starfold.services.activeWidgets
import dev.sorrowrain.starfold.services.RatingDeckQuery
import dev.sorrowrain.starfold.services.RatingLineup
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingLineupTests {
    private fun song(
        id: Int, title: String = "Track $id", artist: String = "Artist", type: String = "SD",
        master: Double = 14.8, disabled: Boolean = false, genre: String = "Test", hasRemaster: Boolean = true
    ): SongData {
        val notes = if (type == "SD") listOf(70, 10, 10, 10) else listOf(70, 10, 10, 7, 3)
        val count = if (hasRemaster) 5 else 4
        return SongData(
            basicInfo = SongData.BasicInfo(artist, 120, "A", genre, false, title, ""),
            charts = List(count) { SongData.RawChart("", notes) },
            ds = listOf(5.0, 8.0, 12.0, master, 14.9).take(count), id = id.toString(),
            level = listOf("5", "8", "12", "14+", "14+").take(count),
            title = title, type = type, isDisabled = disabled
        )
    }

    private fun score(
        id: Int, index: Int = 3, type: String = "SD", value: Double = 98.0, combo: String = "", dx: Int = 0
    ) = ProberRecord(achievements = value, ds = 14.8, fc = combo, levelIndex = index,
        songId = id, title = "Track $id", type = type, dxScore = dx)

    private fun plate(id: String, ids: Set<Int>, remaster: Set<Int> = emptySet()) = PlateCheckScope(
        id = id, title = "$id · Test", versionAsset = "maimaidx_2026",
        rule = PlateCheckScope.Rule.ExplicitIds(ids, remaster), goal = PlateCheckScope.Goal.STANDARD, hasJiangBadge = true
    )

    private fun query(input: RatingInput, board: RatingBoard = RatingBoard()) =
        RatingDeckQuery("test", 1, board, input)

    private fun levelLineup(songs: List<SongData>, queued: Set<ChartRef> = emptySet()): RatingLineup {
        val items = songs.map { LevelCheckChartItem(it, it.resolvedCharts[3]) }
        val data = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true, queued = queued,
            levelBuckets = mapOf("14+" to listOf(LevelCheckDSBucket(14.8, items)))
        )
        val board = RatingBoard(checklists = listOf(ChecklistGoal(false, "14+", CheckDisplayMode.FC)))
        return RatingLineup.make(RatingDeck.project(query(data, board), data), data)
    }

    @Test
    fun onlyArcadeProjectsOverlappingBadgesAndRotatesInALevel() {
        val songs = (1..4).map { song(it) }
        val item = LevelCheckChartItem(songs[2], songs[2].resolvedCharts[3])
        val data = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true,
            scopes = listOf(plate("橙", setOf(1, 2)), plate("舞", setOf(1, 4))),
            recordsByKey = mapOf("4_3" to score(4, combo = "fc")),
            levelBuckets = mapOf("14+" to listOf(LevelCheckDSBucket(14.8, listOf(item))))
        )
        val board = RatingBoard(checklists = listOf(
            ChecklistGoal(true, "橙", CheckDisplayMode.FC), ChecklistGoal(true, "舞", CheckDisplayMode.FC),
            ChecklistGoal(false, "14+", CheckDisplayMode.SSS)
        ))
        val hidden = RatingDeck.project(query(data, board), data, includePractice = false)
        assertTrue(hidden.cards.all { it.picks.isEmpty() })
        assertTrue(hidden.practice == null)
        val deck = RatingDeck.project(query(data, board), data)
        val lineup = RatingLineup.make(deck, data)
        val rows = lineup[0].rows
        assertEquals(listOf(1, 3, 2), rows.map { it.song.numericId })
        assertEquals(listOf(CheckDisplayMode.FC, CheckDisplayMode.SSS, CheckDisplayMode.FC), rows.map { it.goalMode })
        assertEquals(listOf("目标 FC", "目标 SSS", "目标 FC"), rows.map { it.goalCue })
        assertFalse(lineup.canReroll)
        val visible = board.layout.visible(board.activeWidgets(), signedIn = true)
        val request = RatingTileRequest(query(data, board), visible)
        val projected = RatingTileData.project(request, data)
        assertEquals(rows.map { it.ref }, projected.lineup[0].rows.map { it.ref })
    }

    @Test
    fun legacyStarsDoNotCreateGoalsOrExcludeQuickLookupCandidates() {
        val songs = (1..4).map { song(it) }
        val data = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true, queued = setOf(ChartRef(songs[3], 1)),
            recordsByKey = mapOf("1_3" to score(1, dx = 290), "2_3" to score(2, dx = 291), "3_3" to score(3, dx = 301))
        )
        val decoder = Json { ignoreUnknownKeys = true }
        val raw = """{"checklists":[],"stars":[{"chart":{"songID":"1","type":"SD","index":3,"title":"Track 1"},"stars":5}]}"""
        val stars = decoder.decodeFromString<RatingBoard>(raw)
        assertTrue(stars.activeWidgets().isEmpty())
        val board = stars.withWaiting(PlayQueue(charts = data.queued.toList()))
        val base = query(data, board)
        assertEquals(query(data), base)
        assertEquals(setOf(RatingWidgetKind.NEXT), board.activeWidgets())
        assertTrue(board.widgetGroups(data).isEmpty())
        val request = RatingTileRequest(base, listOf(RatingWidgetKind.STARS, RatingWidgetKind.PRACTICE, RatingWidgetKind.NEXT))
        val projected = RatingTileData.project(request, data)
        assertEquals(1, projected.dx?.song?.numericId)
        assertEquals(3, projected.dx?.index)
        assertEquals(RatingDistances.Target.FIVE, projected.dx?.distanceTarget)
        assertEquals("距五星还差 1 分", projected.dx?.note)
        assertTrue(projected.deck.cards.isEmpty())
        assertTrue(projected.lineup[0].rows.isEmpty())
    }

    @Test
    fun onlyIdenticalChartsShareGoalsAndTheQueueDoesNotHideAnotherEdition() {
        val sd = song(1, title = "Same")
        val dx = song(10001, title = "Same", type = "DX")
        val other = song(2, title = "Same", artist = "Other")
        val songs = listOf(sd, dx, other)
        val item = LevelCheckChartItem(dx, dx.resolvedCharts[4])
        fun input(queued: Set<ChartRef> = emptySet()) = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true, queued = queued,
            scopes = listOf(plate("橙", setOf(1, 2)), plate("舞", setOf(10001), remaster = setOf(10001))),
            levelBuckets = mapOf("14+" to listOf(LevelCheckDSBucket(14.9, listOf(item))))
        )
        val board = RatingBoard(checklists = listOf(
            ChecklistGoal(true, "橙", CheckDisplayMode.FC), ChecklistGoal(true, "舞", CheckDisplayMode.SSS),
            ChecklistGoal(false, "14+", CheckDisplayMode.FC)
        ))
        val data = input()
        val deck = RatingDeck.project(query(data, board), data)
        val sdPurple = ChartRef(sd, 3)
        val dxPurple = ChartRef(dx, 3)
        val dxWhite = ChartRef(dx, 4)
        val distinct = ChartRef(other, 3)
        val lineup = RatingLineup.make(deck, data)
        assertEquals(listOf(dxWhite, distinct), lineup[0].rows.map { it.ref })
        assertEquals(CheckDisplayMode.SSS, lineup[0].rows.first().goalMode)
        val differentEdition = RatingLineup.make(deck, input(setOf(dxWhite)))
        assertEquals(listOf(sdPurple, distinct), differentEdition[0].rows.map { it.ref })
        assertEquals(CheckDisplayMode.FC, differentEdition[0].rows.first().goalMode)
        val differentDifficulty = lineup.skipping(setOf(dxWhite, sdPurple))
        assertEquals(listOf(dxPurple, distinct), differentDifficulty[0].rows.map { it.ref })
        assertEquals(CheckDisplayMode.SSS, differentDifficulty[0].rows.first().goalMode)
        assertEquals(listOf(distinct), lineup.skipping(setOf(sdPurple, dxPurple, dxWhite))[0].rows.map { it.ref })
    }

    @Test
    fun invalidSlotsScoresAndExcludedOrRetiredChartsNeverEnterTheHand() {
        val previous = (1..12).map { song(it) }
        val snapshot = RatingInput(
            songs = previous, songsById = previous.associateBy { it.numericId }, hasScores = true,
            scopes = listOf(plate("橙", (1..10).toSet(), remaster = setOf(11)), plate("舞", setOf(12))),
            recordsByKey = mapOf("12_3" to score(12, combo = "fc"))
        )
        val board = RatingBoard(checklists = listOf(
            ChecklistGoal(true, "橙", CheckDisplayMode.FC), ChecklistGoal(true, "舞", CheckDisplayMode.FC)
        ))
        val deck = RatingDeck.project(query(snapshot, board), snapshot)
        assertEquals(11, deck.cards.first().picks.size)
        assertTrue(deck.cards.last().complete)
        val songs = (1..5).map { song(it) } + listOf(
            song(6, disabled = true), song(7, master = 0.0), song(8, title = "Replacement"),
            song(9, genre = MaimaiConstants.GENRE_UTAGE), song(10, type = "?"), song(11, hasRemaster = false), song(12)
        )
        val data = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true, excluded = setOf("5_3"),
            recordsByKey = mapOf("1_3" to score(1, type = "DX"), "2_3" to score(2, index = 2), "3_3" to score(3, value = Double.NaN)),
            best50 = Best50Summary(listOf(score(4, type = "DX")), emptyList())
        )
        assertTrue(RatingLineup.make(deck, data)[0].rows.isEmpty())
        val loading = RatingInput(songs = previous, catalogReady = false)
        assertTrue(RatingLineup.make(deck, loading)[0].rows.isEmpty())
    }

    @Test
    fun freePracticeFillsOnlyOpenSlotsAndCannotCreateGoals() {
        val songs = (1..4).map { song(it) }
        val catalog = songs.associateBy { it.numericId }
        val data = RatingInput(
            songs = songs, songsById = catalog, hasScores = true, scopes = listOf(plate("橙", setOf(4))),
            recordsByKey = mapOf("1_2" to score(1, index = 2, value = 91.0))
        )
        val board = RatingBoard(checklists = listOf(ChecklistGoal(true, "橙", CheckDisplayMode.FC)))
        val practice = PracticeQuery.automatic()
        val deck = RatingDeck.project(query(data, board), data, draft = practice)
        val lineup = RatingLineup.make(deck, data)
        val rows = lineup[0].rows
        assertEquals(listOf(4, 3, 2), rows.map { it.song.numericId })
        assertEquals(listOf(3, 2, 2), rows.map { it.index })
        assertEquals(listOf("目标 FC"), rows.mapNotNull { it.goalCue })
        assertTrue(rows.first().gainTier == null)
        assertTrue(rows.drop(1).all { it.goalMode == null && it.gainTier != null })
        assertFalse(lineup.canReroll)
        assertTrue(RatingLineup.empty[1].rows.isEmpty())
        val noGoals = RatingDeck.project(query(data), data, draft = practice)
        assertTrue(RatingLineup.make(noGoals, data)[0].rows.isEmpty())
        val queued = RatingInput(songs = songs, songsById = catalog, hasScores = true, queued = setOf(ChartRef(songs[2], 2)))
        assertEquals(listOf(4, 2), RatingLineup.make(deck, queued)[0].rows.map { it.song.numericId })
        assertEquals(listOf(4), lineup.skipping(rows.drop(1).map { it.ref }.toSet())[0].rows.map { it.song.numericId })
        assertTrue(lineup.skipping(setOf(ChartRef(songs[3], 3)))[0].rows.isEmpty())
    }

    @Test
    fun shufflingPracticeReusesChecklistCardsAndRefreshesOnlyPracticeAndFill() {
        val songs = (1..7).map { song(it) }
        val catalog = songs.associateBy { it.numericId }
        val data = RatingInput(
            songs = songs, songsById = catalog, hasScores = true, scopes = listOf(plate("橙", setOf(7))),
            recordsByKey = mapOf("1_2" to score(1, index = 2, value = 91.0))
        )
        val goal = ChecklistGoal(true, "橙", CheckDisplayMode.FC)
        val initialBoard = RatingBoard(checklists = listOf(goal), practice = PracticeQuery.automatic())
        val firstReq = RatingTileRequest(
            query(data, initialBoard),
            listOf(RatingWidgetKind.PRACTICE, RatingWidgetKind.PLATE, RatingWidgetKind.SHOWCASE)
        )
        val first = RatingTileData.project(firstReq, data)
        val nextCursor = requireNotNull(first.deck.practice?.nextBatch)
        assertNotEquals(PracticeQuery.automatic(), nextCursor)

        // Drop scopes in the second input while keeping the same snapshot key: reused checklist cards
        // keep their original projection while the practice page and lineup fill advance.
        val shifted = RatingInput(
            songs = songs, songsById = catalog, hasScores = true, scopes = emptyList(),
            recordsByKey = data.recordsByKey
        )
        val nextBoard = RatingBoard(checklists = listOf(goal), practice = nextCursor)
        val nextReq = RatingTileRequest(
            query(shifted, nextBoard), listOf(RatingWidgetKind.PRACTICE, RatingWidgetKind.PLATE)
        ).reusing(firstReq)
        assertTrue(nextReq.showcase)
        val next = RatingTileData.project(nextReq, shifted, reusing = first)
        assertEquals(first.deck.cards.map { it.id }, next.deck.cards.map { it.id })
        assertEquals(first.deck.cards.first().detail, next.deck.cards.first().detail)
        assertNotEquals(first.deck.practice?.rows?.map { it.ref }, next.deck.practice?.rows?.map { it.ref })
        assertEquals(7, next.lineup[0].rows.first().song.numericId)
        assertNotEquals(first.lineup[0].rows.drop(1).map { it.ref }, next.lineup[0].rows.drop(1).map { it.ref })
    }

    @Test
    fun crossGoalsFollowSavedPriorityAndOnlyPendingGoalsCanWin() {
        val songs = (1..2).map { song(it) }
        val item = LevelCheckChartItem(songs[0], songs[0].resolvedCharts[3])
        val data = RatingInput(
            songs = songs, songsById = songs.associateBy { it.numericId }, hasScores = true,
            scopes = listOf(plate("橙", setOf(1, 2))), recordsByKey = mapOf("1_3" to score(1, value = 99.4)),
            levelBuckets = mapOf("14+" to listOf(LevelCheckDSBucket(14.8, listOf(item))))
        )
        val board = RatingBoard(checklists = listOf(
            ChecklistGoal(true, "橙", CheckDisplayMode.FC), ChecklistGoal(false, "14+", CheckDisplayMode.SSS)
        ))
        val deck = RatingDeck.project(query(data, board), data)
        val rows = RatingLineup.make(deck, data)[0].rows
        assertEquals(listOf(CheckDisplayMode.FC, CheckDisplayMode.FC), rows.map { it.goalMode })
        val reversed = board.copy(checklists = board.checklists.reversed())
        val levelFirst = RatingDeck.project(query(data, reversed), data)
        val reordered = RatingLineup.make(levelFirst, data)[0].rows
        assertEquals(rows.map { it.ref }, reordered.map { it.ref })
        assertEquals(listOf(CheckDisplayMode.SSS, CheckDisplayMode.FC), reordered.map { it.goalMode })
        assertEquals(listOf("目标 SSS", "目标 FC"), reordered.map { it.goalCue })
        val updated = RatingInput(
            songs = songs, songsById = data.songsById, hasScores = true, scopes = data.scopes,
            recordsByKey = mapOf("1_3" to score(1, value = 99.4, combo = "fc")), levelBuckets = data.levelBuckets
        )
        val completed = RatingDeck.project(query(updated, board), updated)
        val pending = RatingLineup.make(completed, updated)[0].rows
        assertEquals(CheckDisplayMode.SSS, pending.first { it.song.numericId == 1 }.goalMode)
        assertEquals(CheckDisplayMode.FC, pending.first { it.song.numericId == 2 }.goalMode)
    }

    @Test
    fun goalCueNeverBorrowsNamesOrRequirementsFromOtherSources() {
        val song = song(1)
        val data = RatingInput(
            songs = listOf(song), songsById = mapOf(1 to song), hasScores = true,
            scopes = listOf(plate("current_Demo", setOf(1)), plate("测试 / 复合", setOf(1)), plate("橙", setOf(1)))
        )
        val board = RatingBoard(checklists = listOf(
            ChecklistGoal(true, "current_Demo", CheckDisplayMode.FC),
            ChecklistGoal(true, "测试 / 复合", CheckDisplayMode.AP),
            ChecklistGoal(true, "橙", CheckDisplayMode.FC),
            ChecklistGoal(true, "橙", CheckDisplayMode.FSD)
        ))
        val deck = RatingDeck.project(query(data, board), data)
        val lineup = RatingLineup.make(deck, data)
        assertEquals(CheckDisplayMode.FC, lineup[0].rows.first().goalMode)
        assertEquals("目标 FC", lineup[0].rows.first().goalCue)
        val reordered = board.copy(checklists = board.checklists.reversed())
        val reversed = RatingDeck.project(query(data, reordered), data)
        assertEquals("目标 FSD", RatingLineup.make(reversed, data)[0].rows.first().goalCue)
    }

    @Test
    fun queueChangesDoNotMutateTheVisibleHandAndCanRestoreRemovedEntries() {
        val songs = (1..9).map { song(it) }
        val refs = songs.map { ChartRef(it, 3) }
        val original = levelLineup(songs)
        val before = original[0]
        val queued = setOf(refs[0], refs[3], refs[5])
        val filtered = original.skipping(queued)
        assertEquals(before.rows.map { it.ref }, original[0].rows.map { it.ref })
        assertEquals(listOf(5, 7, 8), filtered[before.next].rows.map { it.song.numericId })
        assertEquals(filtered[0].rows.map { it.ref }, levelLineup(songs, queued)[0].rows.map { it.ref })
        for (offset in refs.indices) {
            val current = filtered[offset]
            val picked = current.rows.map { it.ref }.toSet()
            assertEquals(3, picked.size)
            assertTrue(picked.intersect(queued).isEmpty())
            assertTrue(filtered[current.next].rows.none { it.ref in picked })
        }
        val scarce = filtered.skipping(refs.dropLast(2).toSet())
        assertFalse(scarce.canReroll)
        assertEquals(refs.takeLast(2), scarce[0].rows.map { it.ref })
        assertTrue(scarce.skipping(refs.toSet())[0].rows.isEmpty())
        assertEquals(before.rows.map { it.ref }, scarce.skipping(emptySet())[0].rows.map { it.ref })
    }

    @Test
    fun queuedFirstSongPreservesTheCursorForTheFollowingHand() {
        val songs = (1..7).map { song(it) }
        val lineup = levelLineup(songs, setOf(ChartRef(songs[0], 3)))
        assertEquals(listOf(2, 3, 4), lineup[0].rows.map { it.song.numericId })
        val next = lineup[0].next
        assertEquals(4, next)
        assertEquals(listOf(5, 6, 7), lineup[next].rows.map { it.song.numericId })
        assertEquals(0, RatingLineup.empty[Int.MAX_VALUE].next)
    }

    @Test
    fun everyStartAndQueueRetainNeighboursAndMinimizeOverlap() {
        for (size in 1..11) {
            val songs = (1..size).map { song(it) }
            val refs = songs.map { ChartRef(it, 3) }
            val original = levelLineup(songs)
            val queues = listOf(emptySet<ChartRef>()) + refs.map { setOf(it) } + listOf(refs.take(3).toSet(), refs.takeLast(2).toSet())
            for (queued in queues) {
                val lineup = levelLineup(songs, queued)
                val eligible = refs.toSet() - queued
                val handSize = minOf(3, eligible.size)
                assertEquals(eligible.size > 3, lineup.canReroll)
                for (offset in (0 until size).toList() + listOf(47, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
                    val before = original[offset].rows.map { it.ref }.filterNot { it in queued }
                    val current = lineup[offset].rows.map { it.ref }
                    assertEquals(handSize, current.toSet().size)
                    assertTrue(eligible.containsAll(current))
                    assertEquals(before, current.take(before.size))
                    val cursor = lineup[offset].next
                    assertTrue(cursor in 0 until size)
                    val following = lineup[cursor].rows.map { it.ref }
                    assertEquals(maxOf(0, 2 * handSize - eligible.size), current.intersect(following.toSet()).size)
                    if (!lineup.canReroll) assertEquals(current, following)
                }
                var cursor = 47
                val visited = mutableSetOf<ChartRef>()
                repeat(size) {
                    visited += lineup[cursor].rows.map { it.ref }
                    cursor = lineup[cursor].next
                }
                assertEquals(eligible, visited)
            }
        }
    }
}
