package dev.parallax.browser

import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test

class LauncherIconPolicyTest {
    @Test fun manifestDefaultIsOnePenumbraMarkAndAliasesAreStable() {
        val defaults = LauncherIcon.entries.associateWith {
            LauncherIconPolicy.effective(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, it)!!
        }
        assertEquals(LauncherIcon.Penumbra, LauncherIconPolicy.selected(defaults))
        assertEquals(1, defaults.values.count { it })
        assertEquals(listOf("Penumbra", "Rift", "Fold", "Beacon"), LauncherIcon.entries.map { it.name })
        assertEquals(4, LauncherIcon.entries.map { it.componentClass }.toSet().size)
        assertTrue(LauncherIcon.entries.none { it.componentClass.endsWith("MainActivity") })
    }

    @Test fun everySelectionIsOneCompleteBatchAndOnlyChosenAliasEnabled() {
        LauncherIcon.entries.forEach { choice ->
            val changes = LauncherIconPolicy.changes(choice)
            assertEquals(LauncherIcon.entries.toSet(), changes.keys)
            val result = changes.mapValues { LauncherIconPolicy.effective(it.value, it.key)!! }
            assertEquals(1, result.values.count { it })
            assertEquals(choice, LauncherIconPolicy.selected(result))
        }
    }

    @Test fun incompleteOrDuplicatedStateIsNeverMisreportedAsSelected() {
        assertNull(LauncherIconPolicy.selected(emptyMap()))
        assertNull(LauncherIconPolicy.selected(mapOf(LauncherIcon.Penumbra to true)))
        assertNull(LauncherIconPolicy.selected(LauncherIcon.entries.associateWith { true }))
        assertNull(LauncherIconPolicy.selected(LauncherIcon.entries.associateWith { false }))
        assertNull(LauncherIconPolicy.effective(-999, LauncherIcon.Penumbra))
        assertFalse(LauncherIconPolicy.effective(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, LauncherIcon.Penumbra)!!)
    }
}
