package dev.parallax.browser

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi

/** Stable alias names. Target MainActivity is intentionally never disabled. */
internal enum class LauncherIcon(val title: String, val preview: Int) {
    Penumbra("Penumbra", R.drawable.parallax_penumbra_preview),
    Rift("Rift", R.drawable.parallax_rift_preview),
    Fold("Fold", R.drawable.parallax_fold_preview),
    Beacon("Beacon", R.drawable.parallax_beacon_preview);

    val componentClass get() = "dev.parallax.browser.Launcher$name"
    val manifestEnabled get() = this == Penumbra
    companion object { val Default = Penumbra }
}

internal data class LauncherIconState(
    val selected: LauncherIcon?,
    val supportsChanging: Boolean,
    val message: String? = null
)

/** Pure helpers: explicit effective-state resolution and a complete batch, never a partial change. */
internal object LauncherIconPolicy {
    fun effective(raw: Int, icon: LauncherIcon): Boolean? = when (raw) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon.manifestEnabled
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
        else -> null
    }

    fun selected(states: Map<LauncherIcon, Boolean>): LauncherIcon? =
        if (states.keys == LauncherIcon.entries.toSet()) states.filterValues { it }.keys.singleOrNull() else null

    fun changes(selected: LauncherIcon): Map<LauncherIcon, Int> =
        LauncherIcon.entries.associateWith { if (it == selected) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED }
}

/** Android 13+ batch switching is atomic at PackageManager level.
 * Earlier releases keep one manifest default and cannot incur transient duplicate
 * launcher components from non-atomic sequential mutation. Launcher refresh and
 * previously pinned legacy shortcuts remain controlled by the OS/OEM.
 */
internal object LauncherIconController {
    private fun component(context: Context, icon: LauncherIcon) =
        ComponentName(context.packageName, icon.componentClass)

    private fun enabledStates(context: Context): Map<LauncherIcon, Boolean>? = runCatching {
        LauncherIcon.entries.associateWith {
            val raw = context.packageManager.getComponentEnabledSetting(component(context, it))
            LauncherIconPolicy.effective(raw, it) ?: error("Unexpected launcher state")
        }
    }.getOrNull()

    @Synchronized
    fun read(context: Context): LauncherIconState {
        val selected = enabledStates(context)?.let(LauncherIconPolicy::selected)
        val supported = Build.VERSION.SDK_INT >= 33
        val message = when {
            selected == null -> "Couldn't confirm the active launcher icon."
            !supported -> "Changing launcher icons requires Android 13 or later."
            else -> null
        }
        return LauncherIconState(selected, supported, message)
    }

    /** Explicit choice only; persist selection through actual OS component state,
     * then report verified effective state instead of an optimistic UI preference. */
    @Synchronized
    fun choose(context: Context, selected: LauncherIcon): LauncherIconState {
        if (Build.VERSION.SDK_INT < 33) return read(context)
        if (enabledStates(context)?.let(LauncherIconPolicy::selected) == selected) return read(context)
        val applied = runCatching {
            applyAtomic(context, selected)
        }.isSuccess
        val state = read(context)
        return if (applied && state.selected == selected) state
            else state.copy(message = "Couldn't confirm the icon change. Please try again.")
    }

    @RequiresApi(33)
    private fun applyAtomic(context: Context, selected: LauncherIcon) {
        val updates = LauncherIconPolicy.changes(selected).map { (icon, newState) ->
            PackageManager.ComponentEnabledSetting(component(context, icon), newState, PackageManager.DONT_KILL_APP)
        }
        context.packageManager.setComponentEnabledSettings(updates)
    }

    /** A normal app startup may repair *known* inconsistent alias state only.
     * Never change a valid choice or attempt a repair when state is unknown.
     * No retries or disabling the actual browsing activity. */
    @Synchronized
    fun reconcile(context: Context): LauncherIconState {
        val states = enabledStates(context) ?: return read(context)
        return if (Build.VERSION.SDK_INT >= 33 && LauncherIconPolicy.selected(states) == null)
            choose(context, LauncherIcon.Default) else read(context)
    }
}
