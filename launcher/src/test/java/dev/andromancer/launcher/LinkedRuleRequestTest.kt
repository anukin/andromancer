package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedRuleRequestTest {
    private val design = linkedDefinition("Studio", LinkedSpec(
        "Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", listOf(RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
            RecordField("fee", ArgumentType.DECIMAL), RecordField("net", ArgumentType.DECIMAL)),
        "net",
    ))
    private val request = "For Visits when status is completed take 10% off fee into net every 5 matches"

    @Test fun conditionOnCompletedVisitsIsASavedChangeNotAFormulaReplacement() {
        val spec = requireNotNull(design.linked)
        val edit = linkedEditRequest(spec, request)
        val changed = design.editedLinkedDesign(edit)
        assertNotEquals(design, changed)
        assertEquals("net", changed.linked?.formula)
        assertEquals(changed, parseDefinition(encodeDefinition(changed)))
        val remove = linkedEditRequest(requireNotNull(changed.linked), "Remove rule for Visits")
        assertEquals(design, changed.editedLinkedDesign(remove))
    }

    @Test fun doNotGuessAnOwnerOrSilentlyAcceptAnotherAction() {
        for (invalid in listOf(request.replace("Visits", "Clients"), request.replace("status", "missing"),
            request.replace("into net", "into fee"), request.replace("10%", "110%"), request.replace("5 matches", "0 matches"),
            request + " and send a text", request + "\nRemove rule for Visits")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { linkedEditRequest(requireNotNull(design.linked), invalid) }
        }
    }
}
