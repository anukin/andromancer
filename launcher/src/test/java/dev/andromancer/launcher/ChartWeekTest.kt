package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class ChartWeekTest {
    private val spec = LinkedSpec("Customers",
        listOf(RecordField("name", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE)),
        "Orders", listOf(RecordField("label", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
            RecordField("quantity", ArgumentType.DECIMAL), RecordField("price", ArgumentType.DECIMAL)),
        "quantity * price", LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
            RecordField("date", ArgumentType.DATE), RecordField("amount", ArgumentType.DECIMAL)), "amount * 2"))

    private fun Definition.edit(command: String) =
        editedLinkedDesign(linkedEditRequest(requireNotNull(linked), command))

    @Test fun weeklyCalculatedChartsRoundTripAndSurviveFieldRenames() {
        val initial = linkedDefinition("Sales", spec)
        val weekly = initial.edit("Chart Sales as sum Orders.@total by week date where quantity above 1")
        val chart = requireNotNull(weekly.linked).charts.single()
        assertEquals("WEEK", chart.group.name)
        assertEquals("@total", chart.field)
        assertEquals("date", chart.groupField)
        assertEquals(RuleCondition("quantity", RuleComparison.GT, "1.00"), chart.filter)
        assertTrue(chart.describe(requireNotNull(weekly.linked)).contains("Calculated total by week (Date)"))
        assertEquals(weekly, parseDefinition(encodeDefinition(weekly)))
        val dateRenamed = weekly.edit("Rename date to placed in Orders")
        val priceRenamed = dateRenamed.edit("Rename price to rate in Orders")
        val renamed = requireNotNull(priceRenamed.linked)
        checkLinkedProgression(weekly, dateRenamed)
        checkLinkedProgression(dateRenamed, priceRenamed)
        assertEquals("placed", renamed.charts.single().groupField)
        assertEquals("@total", renamed.charts.single().field)
        assertEquals("quantity * rate", renamed.formula)
        assertEquals(priceRenamed, parseDefinition(encodeDefinition(priceRenamed)))
    }

    @Test fun weeklyGroupingRequiresDatesAndCalculatedMeasuresRequireTheSelectedScreensFormula() {
        val initial = linkedDefinition("Sales", spec)
        val details = initial.edit("Chart Invoices as average Invoices.@total by week date")
        assertEquals(LinkedLevel.DETAILS, details.linked?.charts?.single()?.level)
        for (invalid in listOf("Chart Text as count Orders by week label",
            "Chart Decimal as sum Orders.price by week quantity",
            "Chart Parent as sum Customers.@total by week date",
            "Chart Count as count Orders.@total by week date",
            "Chart Extra as sum Orders.@total by week date then share")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { initial.edit(invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            linkedDefinition("No formula", spec.copy(formula = null)).edit("Chart Sales as sum Orders.@total by week date")
        }
        assertThrows(IllegalArgumentException::class.java) {
            details.editedLinkedDesign(LinkedEdit.Formula(null, LinkedLevel.DETAILS))
        }
    }
}
