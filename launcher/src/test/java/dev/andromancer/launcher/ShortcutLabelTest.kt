package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class ShortcutLabelTest {
    @Test fun truncationDoesNotPublishHalfAnEmojiOrAnEmptyLabel() {
        val start = "A".repeat(24)
        assertEquals(start, shortcutLabel(start + "🌙"))
        assertEquals("My app", shortcutLabel("  "))
        assertEquals("My app", shortcutLabel("One\nTwo"))
        assertEquals("My app", shortcutLabel("Example\u202efake"))
        assertEquals("Café", shortcutLabel("  Café  "))
    }

    @Test fun labelIncludesOnlyTheProvidedNameUpToTheLimit() {
        assertEquals("🌙", shortcutLabel("🌙"))
        val public = "A".repeat(25)
        val result = shortcutLabel(public + " Private suffix")
        assertEquals(public, result)
        assertFalse(result.contains("Private"))
    }
}
