package dev.sorrowrain.starfold.models

import kotlinx.serialization.Serializable

@Serializable
enum class CheckDisplayMode(val title: String) {
    SSS("SSS"),
    FC("FC"),
    AP("AP"),
    FSD("FSD"),
    CLEAR("CLEAR");

    fun isCompleted(record: ProberRecord?): Boolean {
        if (record == null) return false
        return when (this) {
            SSS -> record.achievements >= 100.0
            FC -> record.fc.isNotEmpty()
            AP -> record.fc == "ap" || record.fc == "app"
            FSD -> record.fs == "fsd" || record.fs == "fsdp"
            CLEAR -> record.achievements >= 80.0
        }
    }

    companion object {
        val standardModes: List<CheckDisplayMode> = listOf(SSS, FC, AP, FSD)
    }
}

/** A projection choice, never a saved preference. Official chart requirements survive an incomplete catalog. */
enum class ChecklistRange(val label: String, val completionText: String) {
    LEVEL("本等级", "已全部达成"),
    MASTER("紫谱", "紫谱已清"),
    MASTER_AND_REMASTER("紫白谱", "紫白已清"),
    ALL("全部难度", "全部难度已清")
}

/** The containing board already isolates the player and server. Never persist a slider position or difficulty. */
@Serializable
data class ChecklistGoal(val isPlate: Boolean, val key: String, val mode: CheckDisplayMode) {
    val id: String get() = "${if (isPlate) "plate" else "level"}:$key:${mode.title}"

    /** The slider omits ALL. Never round a saved level such as 13+ or fall back to another level. */
    val levelIndex: Int?
        get() = if (isPlate || mode == CheckDisplayMode.CLEAR) null
            else MaimaiConstants.allLevels.indexOf(key).takeIf { it > 0 }?.minus(1)

    /** A missing saved goal must not use the default picker selection. */
    fun resolve(scopes: List<PlateCheckScope>, region: MaimaiConstants.ServerRegion): PlateCheckScope? {
        if (!isPlate || key.isEmpty() || key == PlateCheckScope.fallback.id) return null
        val exact = scopes.filter { it.id == key }
        if (exact.isNotEmpty()) return exact.singleOrNull()
        if (region != MaimaiConstants.ServerRegion.CN || !key.startsWith("current_")) return null
        val version = key.removePrefix("current_")
        val spec = MaimaiConstants.cnVersionRegistry.singleOrNull { !it.isClassicEra && it.name == version } ?: return null
        return scopes.singleOrNull {
            it.rule is PlateCheckScope.Rule.ExplicitIds && !it.id.startsWith("current_") &&
                it.versionAsset == spec.asset && it.goal == PlateCheckScope.Goal.STANDARD
        }
    }

    fun supports(scope: PlateCheckScope): Boolean {
        if (scope.goal == PlateCheckScope.Goal.CLEAR) return mode == CheckDisplayMode.CLEAR
        return mode != CheckDisplayMode.CLEAR && (mode != CheckDisplayMode.SSS || scope.hasJiangBadge)
    }

    fun primaryRange(hasRemaster: Boolean): ChecklistRange = when {
        !isPlate -> ChecklistRange.LEVEL
        hasRemaster -> ChecklistRange.MASTER_AND_REMASTER
        else -> ChecklistRange.MASTER
    }

    fun title(scope: PlateCheckScope?, range: ChecklistRange): String {
        val name = shortTitle(scope)
        return if (isPlate) "$name · ${range.label}" else name
    }

    fun actionTitle(scope: PlateCheckScope?): String {
        val name = shortTitle(scope)
        return if (isPlate) name else "等级 $name"
    }

    fun changeMessage(scope: PlateCheckScope?, isSaved: Boolean, layout: RatingWidgetLayout): String {
        val name = actionTitle(scope)
        if (!isSaved) return "已移除目标「$name」"
        val hidden = layout.isHidden(widget) || !layout.shows(id)
        val hint = if (hidden) "可在 Rating 页编辑布局以显示进度" else "可在 Rating 页查看进度"
        return "已将「$name」设为目标，$hint"
    }

    fun shortTitle(scope: PlateCheckScope?): String {
        if (!isPlate) return "$key · ${mode.title}"
        val name = scope?.title?.substringBefore(" · ") ?: key
        if (mode == CheckDisplayMode.CLEAR && scope?.goal == PlateCheckScope.Goal.CLEAR) return name
        if (scope == null || scope.id.startsWith("current_") || !supports(scope) || mode == CheckDisplayMode.CLEAR) {
            val preview = if (scope?.id?.startsWith("current_") == true) "（预览）" else ""
            return "${name.removePrefix("current_")}$preview · ${mode.title}"
        }
        val suffix = when (mode) {
            CheckDisplayMode.SSS -> "将"
            CheckDisplayMode.FC -> "極"
            CheckDisplayMode.AP -> "神"
            CheckDisplayMode.FSD -> "舞舞"
            CheckDisplayMode.CLEAR -> ""
        }
        return name.split(" / ").joinToString(" / ") { if (it.length == 1) it + suffix else "$it · ${mode.title}" }
    }
}

/** Keep a saved preview's original ID so its deck position and open detail remain valid. */
internal fun RatingBoard.trackedChecklist(
    goal: ChecklistGoal, scopes: List<PlateCheckScope>, region: MaimaiConstants.ServerRegion
): ChecklistGoal? = checklists.firstOrNull { saved ->
    saved == goal || (goal.isPlate && saved.mode == goal.mode && saved.resolve(scopes, region)?.id == goal.key)
}

internal fun RatingBoard.withChecklist(goal: ChecklistGoal, tracked: Boolean): RatingBoard {
    if (!tracked) return removingChecklist(goal)
    return (if (goal in checklists) this else copy(checklists = checklists + goal)).selecting(goal.id)
}
