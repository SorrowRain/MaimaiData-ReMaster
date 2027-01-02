package dev.sorrowrain.starfold.bridges

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.services.IconComponents

internal class PackageIconComponents(context: Context) : IconComponents {
    companion object {
        // Recents and deep links can start AppActivity without going through an icon alias.
        // Resolve only the launch intent here. Full validation and repairs stay on the IO dispatcher.
        fun launchIcon(context: Context): AppIconChoice {
            val component = try {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
            } catch (_: RuntimeException) {
                null
            }
            return AppIconChoice.fromLauncher(component?.className) ?: AppIconChoice.Levels
        }
    }

    private val manager = context.packageManager

    private val aliases = AppIconChoice.entries.associateWith { choice ->
        ComponentName(context.packageName, choice.componentClassName)
    }

    override val supportsBatch: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    override fun isEnabled(choice: AppIconChoice): Boolean =
        when (manager.getComponentEnabledSetting(aliases.getValue(choice))) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> choice == AppIconChoice.Levels
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }

    override fun setEnabled(changes: Map<AppIconChoice, Boolean>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.setComponentEnabledSettings(changes.map { (choice, enabled) ->
                PackageManager.ComponentEnabledSetting(
                    aliases.getValue(choice), state(enabled), PackageManager.DONT_KILL_APP
                )
            })
        } else {
            val (choice, enabled) = changes.entries.single()
            manager.setComponentEnabledSetting(
                aliases.getValue(choice), state(enabled), PackageManager.DONT_KILL_APP
            )
        }
    }

    private fun state(enabled: Boolean) = if (enabled) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } else {
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }
}
