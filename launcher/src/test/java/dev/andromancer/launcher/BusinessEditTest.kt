package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessEditTest {
    private val initial = requireNotNull(BusinessBuilder("Build a business app called Inbox. Track clients and services " +
        "with a fee. Give 10% off every third visit. Create invoices automatically.").draft).design
    private val spec = initial.linked!!
    private fun change(text: String): LinkedEdit = LinkedEditConversation.begin(spec, text).edit!!

    @Test fun naturalLanguageCanAdjustOnlyTheDiscountAndKeepTheReviewedEvent() {
        val update = change("Could you set the discount to 12.5 percent?")
        val next = initial.editedLinkedDesign(update).linked!!
        assertEquals(spec.rule!!.copy(amount = "12.50"), next.rule)
        assertEquals(spec.automation, next.automation)
        assertEquals(spec.formula, next.formula)
        for (invalid in listOf("Set discount to 120%", "Change discount to -1%", "Set the discount to 0%",
            "Set discount to 15% then send invoices", "Set the discount to 30% for regular customers")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { change(invalid) }
        }
    }

    @Test fun naturalChartsReuseTheSavedNetAndDoNotAddUnrequestedRequirements() {
        val proposal = initial.editedLinkedDesign(change("Please show weekly earnings")).linked!!
        val chart = proposal.charts.single()
        assertEquals("net", chart.field)
        assertEquals("date", chart.groupField)
        assertEquals(ChartGroup.WEEK, chart.group)
        assertEquals(spec.rule!!.condition, chart.filter)
        assertEquals(spec, proposal.copy(charts = emptyList()))
        assertThrows(IllegalArgumentException::class.java) { change("Show weekly earnings and monthly invoices") }
        assertThrows(IllegalArgumentException::class.java) { change("Show weekly earnings by client") }
    }

    @Test fun exactTitleMatchingRejectsDuplicatesUnknownAndUnsafeCommandsWithoutSwallowingOtherRoutes() {
        for (request in listOf("Edit my dashboard", "Add notes", "Show weekly earnings", "Edit Inbox", "Edit Pine. Add notes\nthen send"))
            assertNull(linkedEditHome(request))
        val target = requireNotNull(linkedEditHome("Edit inbox. Add notes"))
        val entry = SavedDesign(50L, 3, initial)
        val similar = entry.copy(id = 70L, definition = initial.copy(title = "Inbox East"))
        assertEquals(entry, target.choose(listOf(similar, entry)))
        assertThrows(IllegalArgumentException::class.java) { target.choose(listOf(similar)) }
        assertThrows(IllegalArgumentException::class.java) { target.choose(listOf(entry, entry.copy(id = 7L))) }
        assertThrows(IllegalArgumentException::class.java) { target.choose(listOf(entry.copy(definition = initial.copy(linked = null)))) }
    }
}
