package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.RatingBoard
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.SongData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

/** Exclusions follow the profile. Goals and the manual list belong to one server catalogue. */
@Serializable
data class RatingModules(
    private val inherited: Boolean = false,
    private val plans: Map<String, Plan> = emptyMap(),
    private val boards: Map<String, RatingBoard> = emptyMap(),
    private val pendingTransfer: GuestTransfer? = null
) {
    @Serializable
    data class GuestTransfer(val identity: String, val region: MaimaiConstants.ServerRegion)

    @Serializable
    data class Plan(val pinned: Set<String> = emptySet(), val excluded: Set<String> = emptySet()) {
        fun setting(status: RecommendPlanStatus, key: String) = Plan(
            if (status == RecommendPlanStatus.PINNED) pinned + key else pinned - key,
            if (status == RecommendPlanStatus.EXCLUDED) excluded + key else excluded - key
        )
    }

    /** Never claim a shared list for just the last active profile, or re-import after clearing it. */
    fun inherit(profiles: List<String>, pinned: Set<String>, excluded: Set<String>): RatingModules {
        if (inherited) return this
        val template = Plan(pinned, excluded - pinned)
        val initial = if (pinned.isEmpty() && excluded.isEmpty()) emptyMap()
            else profiles.associate { it.lowercase(Locale.ROOT) to template }
        return copy(inherited = true, plans = initial + plans)
    }

    fun plan(identity: String?): Plan = identity?.let { plans[it.lowercase(Locale.ROOT)] } ?: Plan()
    fun board(scope: String): RatingBoard = boards[scope] ?: RatingBoard()

    fun update(scope: String, change: (RatingBoard) -> RatingBoard): RatingModules {
        val value = change(board(scope))
        return copy(boards = if (value == RatingBoard()) boards - scope else boards + (scope to value))
    }

    fun updatePlan(identity: String, change: (Plan) -> Plan): RatingModules =
        copy(plans = plans + (identity.lowercase(Locale.ROOT) to change(plan(identity))))

    /** Legacy pins were global to a profile. Seed each region exactly once, keeping
     * the former single selection at the front of its own region's list. */
    fun upgradeQueues(region: MaimaiConstants.ServerRegion, songsById: Map<Int, SongData>): RatingModules {
        var result = this
        for ((identity, plan) in plans) {
            if (plan.pinned.isEmpty()) continue
            for (server in MaimaiConstants.ServerRegion.entries) {
                result = result.update(scope(identity, server)) { board ->
                    board.withWaiting(board.waiting.binding(plan.pinned, if (server == region) songsById else emptyMap()))
                }
            }
            result = result.updatePlan(identity) { it.copy(pinned = emptySet()) }
        }
        for ((key, board) in result.boards) {
            if (!key.endsWith("/" + region.rawValue)) continue
            if (board.next == null && board.waiting.unresolved.isEmpty()) continue
            result = result.update(key) { it.withWaiting(it.waiting.binding(emptySet(), songsById)) }
        }
        return result
    }

    /** Keep the source intact until the intended first profile is confirmed, even across a restart. */
    fun prepareGuestQueue(identity: String, region: MaimaiConstants.ServerRegion): RatingModules {
        val intent = if (board(scope(null, region)).waiting.isEmpty) null else GuestTransfer(identity.lowercase(Locale.ROOT), region)
        return copy(pendingTransfer = intent)
    }

    fun finishGuestQueue(profiles: List<String>): RatingModules {
        val transfer = pendingTransfer ?: return this
        val cleared = copy(pendingTransfer = null)
        if (profiles.none { it.lowercase(Locale.ROOT) == transfer.identity }) return cleared
        return cleared.adoptGuestQueue(transfer.identity, transfer.region)
    }

    /** Transfer the guest list after the first binding, never on ordinary profile switches. */
    fun adoptGuestQueue(identity: String, region: MaimaiConstants.ServerRegion): RatingModules {
        val source = scope(null, region)
        val target = scope(identity, region)
        val guest = board(source).waiting
        if (guest.isEmpty) return this
        return update(target) { it.withWaiting(it.waiting.merging(guest)) }
            .update(source) { it.withWaiting(PlayQueue()) }
    }

    fun forget(identity: String): RatingModules {
        val id = identity.lowercase(Locale.ROOT)
        return copy(plans = plans - id, boards = boards.filterKeys { !it.startsWith("$id/") },
            pendingTransfer = pendingTransfer?.takeUnless { it.identity == id })
    }

    fun resetProfiles(): RatingModules =
        copy(inherited = true, plans = emptyMap(), boards = boards.filterKeys { it.startsWith("guest/") }, pendingTransfer = null)

    companion object {
        private val decoder = Json { ignoreUnknownKeys = true }
        fun scope(identity: String?, region: MaimaiConstants.ServerRegion): String =
            (identity?.lowercase(Locale.ROOT) ?: "guest") + "/" + region.rawValue

        fun restore(raw: String?): RatingModules? {
            if (raw == null) return RatingModules()
            return try {
                decoder.decodeFromString<RatingModules>(raw)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
