package dev.andromancer.launcher

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BusinessDefaultsTest {
    private val today = LocalDate.of(2028, 2, 28)
    private val defaults = BusinessHours(600, 1200, 60)
    private val first = SavedDesign(1, 2, appointmentDefinition(BOOK_EXAMPLE).copy(title = "Birch"))
    private val second = SavedDesign(2, 1, first.definition.copy(title = "Willow"))
    private val options = listOf(first, second)
    private val preferred = PreferredBook(first.id, first.revision)
    private val settings = BusinessSettings(defaults, preferred, listOf(ServiceRate("Haircut", 3599)))

    @Test fun explicitNewBookValuesWinIndependentlyAndOldBooksStayUnchanged() {
        fun spec(words: String) = requireNotNull(appointmentDefinition("Make a salon booking app " + words, defaults).appointments)
        assertEquals(AppointmentSpec(BookingType.SALON, 60, 600, 1200), spec(""))
        assertEquals(AppointmentSpec(BookingType.SALON, 15, 600, 1200), spec("with 15 minute visits"))
        assertEquals(AppointmentSpec(BookingType.SALON, 60, 540, 960), spec("open 9am to 4pm"))
        assertEquals(AppointmentSpec(BookingType.SALON, 30, 480, 1020), spec("open 8am to 5pm with 30 minute visits"))
        assertEquals(AppointmentSpec(BookingType.SALON), first.definition.appointments)
        assertThrows(IllegalArgumentException::class.java) { spec("open 9am to 9:30am") }
    }

    @Test fun onlyMissingFeesOnANewBookingCanUseTheSavedRate() {
        fun parse(words: String) = parseBookingChange(words, today, null, settings).request
        val command = "Book a haircut for Sarah tomorrow at 3 pm"
        assertEquals(3599L, parse(command).cents)
        assertTrue(parse(command).rememberedPrice)
        assertEquals(0L, parse(command + " for 0").cents)
        assertFalse(parse(command + " for 0").rememberedPrice)
        assertEquals(1900L, parse(command + " for 19").cents)
        assertEquals(0L, parse(command.replace("haircut", "short haircut")).cents)
        assertNull(parse("Change Sarah's appointment service to Haircut").cents)
    }

    @Test fun directReferenceAndExplicitBookBeatPreferencesAndStaleDefaultsFailClosed() {
        val reference = BookingReference(second, 4, 10)
        fun chosen(command: String, book: PreferredBook = preferred) =
            parseBookingChange(command, today, reference, settings).access(options, today, book).selected
        assertEquals(first, chosen("Book a haircut for Sarah at 3 pm"))
        assertEquals(second, chosen("Book a haircut for Sarah at 3 pm in Willow"))
        assertEquals(second, chosen("Cancel it"))
        val stale = preferred.copy(revision = 1)
        assertThrows(IllegalArgumentException::class.java) { chosen("Book a haircut for Sarah at 3 pm", stale) }
        assertEquals(second, chosen("Book a haircut for Sarah at 3 pm in Willow", stale))
        assertEquals(listOf(first, second), appointmentBooks(options, null))
    }

    @Test fun questionsHonorTheSelectedBookWithoutPuttingPreferencesInTheClassifier() {
        runBlocking {
            val q = "How many appointments do I have tomorrow?"
            val selected = planBookQuestion(q, today, options, preferred) { prompt ->
                assertFalse(listOf("Birch", "Willow", "3599", "Haircut").any { it in prompt })
                assertTrue(prompt.contains("how many appointments", true))
                AppointmentMeasure.COUNT.wire
            }
            assertEquals(first, selected.single().source)
            assertEquals(second, planBookQuestion(q.dropLast(1) + " in Willow?", today, options, preferred, null).single().source)
        }
    }

    @Test fun proposedChangesDoNotMutateAnyUnrelatedSettings() {
        val edited = settings.propose(BusinessCommand.Rate(ServiceRate("haircut", 3200)), options)!!
        assertEquals(3200L, edited.feeFor("HAIRCUT"))
        assertEquals(3599L, settings.feeFor("haircut"))
        assertEquals(1, edited.rates.size)
        assertEquals(defaults, edited.hours)
        assertEquals(preferred, edited.book)
        assertEquals(settings.copy(book = null), settings.propose(BusinessCommand.ForgetBook, options))
        assertEquals(settings.copy(rates = emptyList()), settings.propose(BusinessCommand.ForgetRate("haircut"), options))
        assertEquals(BusinessSettings(), settings.propose(BusinessCommand.ForgetAll, options))
        assertThrows(IllegalArgumentException::class.java) {
            settings.propose(BusinessCommand.Book("Birch"), options + first.copy(id = 3))
        }
    }
}
