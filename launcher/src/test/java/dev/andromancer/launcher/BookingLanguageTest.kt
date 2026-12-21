package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BookingLanguageTest {
    private val today = LocalDate.of(2026, 12, 16)

    @Test fun acceptsOnlySupportedNamedBookingForms() {
        val basic = parseBookingChange("Book a haircut for Sarah at 3 pm", today, null)
        assertEquals(BookingOperation.BOOK, basic.request.operation)
        assertEquals("Sarah", basic.request.name)
        assertEquals("haircut", basic.request.service)
        assertEquals(today, basic.request.day)
        assertEquals(900, basic.request.start)
        assertEquals(0L, basic.request.cents)
        assertNull(basic.title)

        val full = parseBookingChange("Book a haircut for Sarah tomorrow at 3 pm for 35.50 in Willow Studio", today, null)
        assertEquals(today.plusDays(1), full.request.day)
        assertEquals(3550L, full.request.cents)
        assertEquals("Sarah", full.request.name)
        assertEquals("Willow Studio", full.title)

        val dayAfterTime = parseBookingChange("Book a haircut for Jean O’Neil at 3 pm tomorrow", today, null)
        assertEquals("Jean O’Neil", dayAfterTime.request.name)
        assertEquals(today.plusDays(1), dayAfterTime.request.day)
        assertEquals(900, dayAfterTime.request.start)

        val move = parseBookingChange("Move Sarah’s appointment to Thursday at 4pm", today, null)
        assertEquals(BookingOperation.MOVE, move.request.operation)
        assertEquals("Sarah", move.request.name)
        assertEquals(960, move.request.start)
        assertEquals("James", parseBookingChange("Move James’ appointment to Thursday", today, null).request.name)
    }

    @Test fun malformedCompositesAndUnsupportedActionsAreRejected() {
        val rejected = listOf(
            "Book a haircut for Sarah and text her", "Book a haircut for Sarah at 3 pm and cancel it",
            "Book a haircut for Sarah at 3 pm in Willow Studio and email a reminder",
            "Move Sarah's appointment to Thursday and charge 20", "Cancel Sarah's appointment then book Alex",
            "Book 3 pm", "Book a haircut for Sarah at 25:90", "Book a haircut for Sarah at 3:05 pm",
            "Book a trim for Sarah tomorrow at 11 am Friday", "Book a trim for them at 3pm",
            "Book a haircut for Sarah and Jay at 15:30", "Book a trim for Sarah in Willow Studio",
            "Book Sarah for a haircut at 3 pm", "Book a haircut for Sarah at 3 pm and tell her",
            "Please book a trim for Sarah Friday at 3pm for -3.25", "Book a cut for Pat at 3pm for 1.456",
            "Book a cut for Pat at 3pm or 4pm", "Book a trim for Riley at 3pm\nthen notify her",
            "Move her appointment to Thursday", "Cancel it", "Move it to Friday at 3pm",
            "Cancel our appointment", "Please cancel all appointments", "Do not cancel Sarah's appointment",
            "Cancel Sarah's appointment in Willow Studio for tomorrow"
        )
        rejected.forEach { text ->
            assertTrue(text, looksLikeBookingChange(text))
            assertThrows(IllegalArgumentException::class.java) { parseBookingChange(text, today, null) }
        }
        for (text in listOf("Make a salon booking app", "List appointments", "3 pm", "Revenue this month", "Open Book Notes",
            "Build an appointment app for Sarah", "How much revenue did Sarah make?",
            "Search for Sarah", "Set service to haircut", "Add to Notes: item=book a cut for Sarah at 3pm",
            "Cancel reminder", "Cancel schedule 3", "Cancel", "Yes")) {
            assertFalse(text, looksLikeBookingChange(text))
            assertThrows(IllegalArgumentException::class.java) { parseBookingChange(text, today, null) }
        }
        assertTrue(looksLikeBookingChange("Book a flight for Sarah"))
        assertThrows(IllegalArgumentException::class.java) { parseBookingChange("Book a flight for Sarah", today, null) }
    }

    @Test fun aNamedSourceIsRestrictedToNamedRequests() {
        val parsed = parseBookingChange("Book a trim for Pat at 3pm in Willow Studio", today, null)
        assertEquals("Willow Studio", parsed.title)
        val ref = BookingReference(SavedDesign(9, 1, localDefinition(BOOK_EXAMPLE)), 42, 7)
        assertThrows(IllegalArgumentException::class.java) {
            parseBookingChange("Move her appointment to Thursday in Willow Studio", today, ref)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseBookingChange("Cancel it in Willow Studio", today, ref)
        }
        val move = parseBookingChange("Move her appointment to Thursday.", today, ref).request
        assertEquals(BookingRequest(BookingOperation.MOVE, day = today.plusDays(1), reference = ref), move)
        assertEquals(ref, parseBookingChange("Cancel it", today, ref).request.reference)
        val named = parseBookingChange("Cancel Jean O’Neil’s appointment in Willow Studio", today, ref)
        assertEquals("Jean O’Neil", named.request.name)
        assertEquals("Willow Studio", named.title)
        assertNull(named.request.reference)
        val variants = listOf(
            "Please book a cut and style for Jean O’Neil tomorrow at 3:15 pm for 45" to "Jean O’Neil",
            "Book a trim for Pat at 15:15 on Thursday for 45.00" to "Pat",
            "Book a cut for Ana María at 3:15pm tomorrow for $45.0" to "Ana María",
        )
        for ((text, name) in variants) {
            assertTrue(looksLikeBookingChange(text))
            val change = parseBookingChange(text, today, ref).request
            assertEquals(name, change.name)
            assertEquals(915, change.start)
            assertEquals(4500L, change.cents)
            assertEquals(today.plusDays(1), change.day)
            assertNull(change.reference)
        }
    }

    @Test fun editKeepsTheScopeToOneFieldAndOneTarget() {
        val ref = BookingReference(SavedDesign(9, 1, localDefinition(BOOK_EXAMPLE)), 42, 7)
        val fee = "Change Sarah’s appointment fee to 35.50 in Willow Studio"
        assertTrue(looksLikeBookingChange(fee))
        assertEquals(NamedBookingRequest(BookingRequest(BookingOperation.EDIT, name = "Sarah", cents = 3550),
            "Willow Studio"), parseBookingChange(fee, today, ref))
        for (words in listOf("Set its service to cut and style", "Change their appointment service to cut and style")) {
            assertTrue(looksLikeBookingChange(words))
            assertEquals(BookingRequest(BookingOperation.EDIT, reference = ref, service = "cut and style"),
                parseBookingChange(words, today, ref).request)
        }
        for (words in listOf("Change its fee to -2", "Change Sarah’s appointment fee to 10000000",
            "Update its fee to 2.999", "Change Sarah's appointment fee to 10 and charge her",
            "Set its service to trim at 15:00", "Change its fee to 25 tomorrow")) {
            assertTrue(words, looksLikeBookingChange(words))
            assertThrows(IllegalArgumentException::class.java) { parseBookingChange(words, today, ref) }
        }
        assertThrows(IllegalArgumentException::class.java) { parseBookingChange("Change its fee to 40", today, null) }
    }
}
