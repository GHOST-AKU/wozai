package dev.ghost.nearbyim.next

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.ghost.nearbyim.R

internal object LauncherIcon {
    const val INK = "INK"
    const val INVERSE = "INVERSE"
    const val FOLLOW = "FOLLOW"
    private const val KEY = "launcherIcon"
    private val aliases = listOf(INK, INVERSE, "WALLPAPER") + NextAccent.entries.flatMap { listOf(it.name, "VIVID" + it.name) }

    fun read(context: Context): String =
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).getString(KEY, INK)
            ?.takeIf { it == FOLLOW || it in aliases } ?: INK

    fun label(choice: String): Int = when (choice) {
        INK -> R.string.next_icon_ink
        INVERSE -> R.string.next_icon_inverse
        FOLLOW -> R.string.next_icon_follow
        else -> NextAccent.valueOf(choice).label
    }

    fun select(context: Context, choice: String, accent: NextAccent) {
        val target = when {
            choice != FOLLOW -> choice
            NextAccent.dynamic(context) -> "WALLPAPER"
            NextAccent.vividEnabled(context) -> "VIVID" + accent.name
            else -> accent.name
        }
        require(target in aliases)
        val pm = context.packageManager
        val changes = aliases.sortedBy { it != target }.mapNotNull { name ->
            val component = ComponentName(context, "dev.ghost.nearbyim.Launcher$name")
            val enabled = when (pm.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> name == INK
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                else -> false
            }
            if (enabled == (name == target)) null else component to
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        val flags = PackageManager.DONT_KILL_APP
        if (changes.isNotEmpty() && Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(changes.map { (component, state) ->
                PackageManager.ComponentEnabledSetting(component, state, flags)
            })
        } else {
            // On older launchers enable the replacement before retiring the old entry.
            changes.forEach { (component, state) -> pm.setComponentEnabledSetting(component, state, flags) }
        }
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString(KEY, choice).apply()
    }
}
