package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AppointmentSurfaceTest {
    private val day = LocalDate.of(2028, 1, 25)
    private val design = localDefinition(BOOK_EXAMPLE)
    private val menu = CreationMenu(design)

    @Test fun arrangeTheThreeScreensWithoutLeakingAnyRecordOrGeneratingActions() {
        val message = menu.prompt(BOOK_EXAMPLE, "Show reports first")
        assertTrue(message.contains("Show reports first"))
        assertFalse(message.contains("Private test name"))
        assertFalse(message.contains("Do not show this note"))
        val plan = menu.parse("reports|compact|flat")
        val style = bookStyle(design, plan)
        assertEquals(listOf(BookPage.REPORTS, BookPage.DAY, BookPage.PEOPLE), style.pages)
        assertTrue(style.compact)
        assertFalse(style.cards)
        val visit = Visit(1, Profile(2, "Private test name", "Do not show this note"), day,
            570, 30, "Cut", 1525, VisitStatus.BOOKED, true)
        val panel = BookPanel("Today", "One appointment", "Book appointment", listOf(visit.line()))
        val live = appointmentSurface(panel, style, false)
        val preview = appSurface(design, AppData(), true, day, layout = plan)
        assertEquals(listOf(0, 1), live.targets.values.map { it.index })
        assertTrue(live.targets.values.all { it.event == AppEvent.BookControl && it.fields.isEmpty() })
        assertTrue(live.messages[1].contains("Private test name"))
        assertFalse(live.messages.joinToString("").contains("Do not show this note"))
        assertFalse(preview.messages.joinToString("").contains("Private test name"))
        assertTrue(preview.messages[1].contains("Monthly reports"))
        assertTrue(preview.targets.isEmpty())
        assertTrue(appointmentSurface(panel, style, true).targets.isEmpty())
    }

    @Test fun customScreenCodesCannotSmuggleCommandsOrChangeABook() {
        for (invalid in listOf("clients|compact|flat", "people|compact|flat|send", "day|roomy|buttons",
            "reports|compact|flat\n", "day|tabs|typed|compact|flat")) {
            assertThrows(IllegalArgumentException::class.java) { menu.parse(invalid) }
        }
        val layout = menu.parse("people|roomy|cards")
        assertThrows(IllegalArgumentException::class.java) { layout.checkFor(expenseTracker()) }
        assertEquals(design, parseDefinition(encodeDefinition(design)))
    }
}
