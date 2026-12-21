package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PhoneProposalTest {
    private val counter = localDefinition("lap counter")
    private fun propose(text: String, previous: Definition? = null, response: Definition? = null) =
        runBlocking { phoneProposal(text, previous) { checkNotNull(response) { "Unexpected native call" } } }

    @Test fun trackersUseLocalRecordsEvenInModelMode() {
        for (request in listOf(
            "Make a period tracker",
            "Make a period tracker with ability to mark period and then estimate next period based on that",
            "Create a cycle tracker that lets me log my period and predict the next one.",
        )) {
            assertEquals(periodTracker(), propose(request))
            assertEquals(periodTracker(), localDefinition(request))
        }
        for (request in listOf("Make a reading log", "Make an expense tracker", "Make a period tracker")) {
            val tracker = propose(request)
            assertEquals("records", tracker.kind)
            assertEquals(tracker.copy(layout = "compact"), propose("Make it compact", tracker))
        }
    }

    @Test fun unsupportedRequestsCannotBecomeCounters() {
        for (request in listOf("Make a calculator", "Make a period tracker and send SMS",
            "Make a shopping list with reminders", "do not make a counter")) {
            assertThrows(IllegalArgumentException::class.java) { propose(request) }
        }
        assertThrows(IllegalArgumentException::class.java) { propose("Turn this into a period tracker", counter) }
    }

    @Test fun modelCannotSubstituteAnUnrelatedDesignOrEdit() {
        val list = localDefinition("Make a packing list")
        assertEquals("Packing List", list.title)
        assertEquals(list, propose("Make a packing list", response = list))
        assertEquals(counter, propose("Make a lap counter", response = counter))
        for (bad in listOf(counter, list.copy(title = "Other"), list.copy(actions = listOf("append", "remove")))) {
            assertThrows(IllegalArgumentException::class.java) { propose("Make a packing list", response = bad) }
        }
        val undo = localDefinition("Add undo", counter)
        assertEquals(undo, propose("Add undo", counter, undo))
        for (bad in listOf(counter, undo.copy(title = "Steps"), undo.copy(layout = "compact"))) {
            assertThrows(IllegalArgumentException::class.java) { propose("Add undo", counter, bad) }
        }
    }
}
