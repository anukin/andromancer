package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppointmentCalendarTest {
    private val visits = "Create a calendar for a quick look at my daily clinic visits"
    private val unlabeled = "Clinic Calendar|calendar|visit:date|count()|unique(visit)"
    private val labeled = "Clinic Calendar|calendar|visit:date,description:text|count()|-"

    @Test fun aDateAloneCannotIdentifyAnAppointment() {
        for (request in listOf(visits, "A calendar for checking appointments",
            "Create a calendar for logging the next booking between calls", "Make an event calendar")) {
            assertThrows(request, IllegalArgumentException::class.java) { checkFormRequest(request, unlabeled) }
            assertThrows(request, IllegalArgumentException::class.java) {
                checkFormRequest(request, labeled.dropLast(1) + "unique(visit)")
            }
            assertEquals(labeled, formLine(checkFormRequest(request, labeled)))
        }
    }

    @Test fun missingNamesGetOneCheckedRevisionBeforeLayout() = runBlocking {
        val requests = mutableListOf<String>()
        val proposal = proposeCheckedForm(visits) { message ->
            requests += message
            if (requests.size == 1) unlabeled else labeled
        }
        assertEquals(2, requests.size)
        assertTrue("text" in requests.last() && visits in requests.last())
        assertEquals(labeled, formLine(proposal.design))
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { proposeCheckedForm(visits) { calls++; unlabeled } }
        }
        assertEquals(2, calls)
    }

    @Test fun anExplicitDailyLimitWorksAcrossDifferentAppointmentNames() {
        val result = compileForm("Appointment calendar. Only one appointment per day.", labeled)
        val design = result.design
        val original = SavedApp(1, 1, design, AppData())
        val first = AppCall(1, 1, "insert", mapOf("visit" to "2028-02-29", "description" to "Checkup"))
        val saved = original.copy(data = executeAction(original, first).data)
        val second = first.copy(arguments = first.arguments + ("description" to "Review"))
        assertThrows(IllegalArgumentException::class.java) { executeAction(saved, second) }
        val tomorrow = second.copy(arguments = second.arguments + ("visit" to "2028-03-01"))
        assertEquals(2, executeAction(saved, tomorrow).data.records.size)
    }

    @Test fun dateOnlyCheckInsAndManualDesignsKeepTheirOriginalFields() {
        for (request in listOf("", "A check-in calendar. One entry per day.",
            "Calendar of clinic visits. Dates only, one entry per day.")) {
            assertEquals(unlabeled, formLine(checkFormRequest(request, unlabeled)))
            assertEquals(unlabeled, formLine(compileForm(request, unlabeled).design))
        }
    }

    @Test fun proposedCalendarsKeepBothLabelsThroughAnEditAndRejectTheSameEditUnderADailyLimit() {
        for (limit in listOf(false, true)) {
            val subject = if (limit) "$visits. One visit per day." else visits
            val design = compileForm(subject, labeled.dropLast(1) + "unique(visit)").design
            val original = SavedApp(1, 1, design, AppData())
            val first = mapOf("visit" to "2028-02-29", "description" to "Checkup")
            val second = mapOf("visit" to "2028-03-01", "description" to "Review")
            val saved = original.copy(data = AppData(records = listOf(first, second)))
            val moved = second + ("visit" to first.getValue("visit"))
            val update = moved + second.mapKeys { "old." + it.key } + ("position" to "2")
            val call = AppCall(1, 1, "update", update)
            if (limit) assertThrows(IllegalArgumentException::class.java) { executeAction(saved, call) }
            else assertEquals(listOf(first, moved), executeAction(saved, call).data.records)
            assertEquals(listOf(first, second), saved.data.records)
        }
    }

    @Test fun theWordNextDoesNotTurnABookingIntoAForecast() {
        val booking = "Create a calendar for logging the next booking between calls"
        for (request in listOf(booking, visits, "A calendar for checking appointments")) {
            assertEquals(CALENDAR_INSTRUCTIONS, phoneCatalogInstructions(request))
            val revision = correctionMessage(request, unlabeled, "Use a text field.")
            assertEquals(CALENDAR_INSTRUCTIONS, phoneCatalogInstructions(revision))
            assertEquals(formPrompt(request, PHONE_FORM_INSTRUCTIONS), PhoneModel.DROID.customDesignPrompt(request))
        }
        for (request in listOf("A calendar for meeting expenses grouped by vendor",
            "Calendar of appointments. Prevent double bookings on each date.",
            "Calendar. Only unique visits by customer and date.",
            "A timer and calendar of visits", "A calendar for the dates only",
            "A calendar to forecast the next visit", "Estimate my next period")) {
            assertNotEquals(CALENDAR_INSTRUCTIONS, phoneCatalogInstructions(request))
        }
    }
}
