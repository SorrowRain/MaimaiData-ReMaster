package dev.sorrowrain.starfold.services

import android.content.Context
import androidx.annotation.DrawableRes
import dev.sorrowrain.starfold.R
import dev.sorrowrain.starfold.bridges.PackageIconComponents

private const val LAUNCHER_ALIAS_PACKAGE = "dev.sorrowrain.maimaidata"

enum class AppIconChoice(
    val key: String,
    val title: String,
    @DrawableRes val iconRes: Int,
    private val alias: String = key
) {
    // Existing home-screen shortcuts refer to this component from before aliases were introduced.
    Levels("Levels", "默认", R.mipmap.ic_launcher, "MainActivity"),
    Kaleido("Kaleido", "万花筒", R.mipmap.ic_launcher_kaleido),
    Porcelain("Porcelain", "白瓷", R.mipmap.ic_launcher_porcelain),
    PinkNote("PinkNote", "粉星", R.mipmap.ic_launcher_pink_note),
    Sky("Sky", "晴空", R.mipmap.ic_launcher_sky),
    Double("Double", "双押", R.mipmap.ic_launcher_double),
    Gold("Gold", "绝赞", R.mipmap.ic_launcher_gold),
    Blueprint("Blueprint", "TestFlight", R.mipmap.ic_launcher_blueprint),
    Rainbow("Rainbow", "相信彩虹", R.mipmap.ic_launcher_rainbow);

    // Android stores enabled states and shortcuts against the declared component class name.
    internal val componentClassName: String
        get() = "$LAUNCHER_ALIAS_PACKAGE.$alias"

    internal companion object {
        fun fromLauncher(className: String?): AppIconChoice? = entries.firstOrNull { it.componentClassName == className }
    }
}

internal interface IconComponents {
    val supportsBatch: Boolean
    fun isEnabled(choice: AppIconChoice): Boolean
    fun setEnabled(changes: Map<AppIconChoice, Boolean>)
}

/** The enabled component is the selection. No parallel preference needs backing up or migrating. */
class AppIconSwitcher internal constructor(private val components: IconComponents) {
    constructor(context: Context) : this(PackageIconComponents(context))

    // Serialize repairs with switches on devices that update aliases one at a time.
    private companion object {
        val lock = Any()
    }

    fun current(): AppIconChoice = synchronized(lock) {
        val active = enabled()
        // A legacy switch interrupted after enabling a second icon can leave the default enabled.
        val choice = active.firstOrNull { it != AppIconChoice.Levels } ?: AppIconChoice.Levels
        applySelection(choice, active)
    }

    fun select(choice: AppIconChoice): AppIconChoice = synchronized(lock) {
        val active = enabled()
        try {
            applySelection(choice, active)
        } catch (error: RuntimeException) {
            // A legacy switch can fail after the new alias was published. Keep the old one if possible.
            try {
                val remaining = enabled()
                if (remaining.size != 1) {
                    val previous = active.firstOrNull { it in remaining } ?: active.firstOrNull()
                    applySelection(previous ?: AppIconChoice.Levels, remaining)
                }
            } catch (repairError: RuntimeException) {
                error.addSuppressed(repairError)
            }
            throw error
        }
    }

    private fun enabled() = AppIconChoice.entries.filter(components::isEnabled)

    private fun applySelection(choice: AppIconChoice, active: List<AppIconChoice>): AppIconChoice {
        if (active.singleOrNull() == choice) return choice
        if (components.supportsBatch) {
            components.setEnabled(AppIconChoice.entries.associateWith { it == choice })
        } else {
            // On API 26–32 never retire the last launcher until its replacement is actually visible.
            if (choice !in active) {
                components.setEnabled(mapOf(choice to true))
                check(components.isEnabled(choice)) { "Launcher did not enable ${choice.key}" }
            }
            for (other in active) {
                if (other != choice) components.setEnabled(mapOf(other to false))
            }
        }
        check(enabled().singleOrNull() == choice) { "Launcher selection did not persist" }
        return choice
    }
}
