package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import org.junit.Assert.*
import org.junit.Test

class PreferenceMemoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("memory-${System.nanoTime()}", Context.MODE_PRIVATE)
    private val memory = PreferenceMemory(prefs)
    private val first = registerApp(7, 1, localDefinition("Shopping list"))
    private val second = first.copy(id = 8)

    @Test fun onlyExplicitPreferencesPersistAndForgettingOneKeepsTheOther() {
        val apps = listOf(first)
        memory.handle("Remember my default list is Shopping List", apps, null)
        memory.handle("Remember my week starts on Sunday", apps, null)
        val reopened = PreferenceMemory(prefs)
        assertEquals(DayOfWeek.SUNDAY, reopened.weekStart)
        assertEquals(first, reopened.defaultList(apps))
        assertEquals(setOf("list", "revision", "week"), prefs.all.keys)
        val changed = reopened.handle("Remember my week starts on Monday", apps, null)
        assertTrue(changed.contains("Monday"))
        assertFalse(changed.contains("Sunday"))
        val remaining = reopened.handle("Forget my default list", apps, null)
        assertEquals("Week starts · Monday", remaining)
        assertNull(memory.defaultList(apps))
        assertEquals("No saved preferences.", reopened.handle("Forget my preferences", apps, null))
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun ambiguityAndStaleTargetsNeverRedirect() {
        val apps = listOf(first, second)
        assertThrows(IllegalArgumentException::class.java) {
            memory.handle("Remember my default list is Shopping List", apps, null)
        }
        memory.handle("Remember this list as my default", apps, second)
        assertEquals(second, memory.defaultList(apps))
        val changed = listOf(first, second.copy(revision = 2))
        assertThrows(IllegalArgumentException::class.java) { memory.defaultList(changed) }
        assertTrue(memory.handle("Show memory", changed, null).contains("Changed"))
        assertThrows(IllegalArgumentException::class.java) {
            memory.handle("Remember my secret passphrase", apps, null)
        }
        assertEquals(second, memory.defaultList(apps))
    }
}
