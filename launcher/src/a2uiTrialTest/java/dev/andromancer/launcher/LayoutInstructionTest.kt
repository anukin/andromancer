package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LayoutInstructionTest {
    @Test fun noAppNameRequestOrNotesCrossTheSystemBoundary() {
        val name = "Cedar Studio"
        val request = "Build a custom appointment book for $name"
        val notes = "Put reports first and hide my private details"
        val host = CreationMenu(localDefinition(BOOK_EXAMPLE))
        val app = CreationMenu(localDefinition(BOOK_EXAMPLE).copy(title = name))
        val first = trustedInstructions(app.prompt(request, notes), host.prompt("Example", ""))
        assertTrue(first.contains("Schedule appointments"))
        assertTrue(first.endsWith("<|im_start|>user\n"))
        for (sensitive in listOf(request, name, "private details", notes)) assertFalse(first.contains(sensitive))
        val layout = trustedInstructions(layoutPrompt(LayoutKind.BOOK, notes), layoutPrompt(LayoutKind.BOOK, "Example"))
        assertTrue(layout.contains("daily agenda"))
        assertFalse(layout.contains("private details"))
        assertNotEquals(first, layout)
        assertEquals("", trustedInstructions(app.prompt(request, notes), layoutPrompt(LayoutKind.BOOK, "Example")))
    }
}
