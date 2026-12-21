package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedChartTest {
    private val design = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val spec = requireNotNull(design.linked)
    private val chart = LinkedChart("Income | 🪴", LinkedLevel.CHILDREN, ChartMetric.SUM, "net",
        ChartGroup.FIELD, "service", RuleCondition("status", RuleComparison.EQ, "Done | reviewed"), ChartStyle.TABLE)

    @Test fun codecRequiresCanonicalSettingsAndNoExtraPermissions() {
        assertEquals(chart, LinkedChart.parse(chart.code()))
        val checked = design.editedLinkedDesign(LinkedEdit.Chart(0, chart))
        val json = encodeDefinition(checked)
        assertTrue(json.startsWith("{\"version\":9,"))
        assertEquals(checked, parseDefinition(json))
        for (tampered in listOf(
            json.replace("\"version\":9", "\"version\":8"),
            json.replace("|SUM|", "|EXPORT|"), json.replace("|service|", "|net|"),
            json.replace("|net|", "|status|"), json.replace("\"permissions\":[]", "\"permissions\":[\"internet\"]"),
            json.replace(chart.code(), chart.code() + "|"), json.replace("\"charts\":[", "\"charts\":[],\"charts\":["),
        )) {
            assertNotEquals(json, tampered)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(tampered) }
        }
    }

    @Test fun limitAndSingleStepArchiveProgressionIncludeEditMoveAndRemoval() {
        var app = design
        repeat(4) { index ->
            val next = app.editedLinkedDesign(LinkedEdit.Chart(index, chart.copy(name = "Chart $index")))
            checkLinkedProgression(app, next)
            app = next
        }
        val full = app
        assertThrows(IllegalArgumentException::class.java) { full.editedLinkedDesign(LinkedEdit.Chart(4, chart)) }
        assertThrows(IllegalArgumentException::class.java) { full.editedLinkedDesign(LinkedEdit.Chart(1, chart.copy(name = "chart 0"))) }
        assertThrows(IllegalArgumentException::class.java) { full.editedLinkedDesign(LinkedEdit.MoveChart(0, -1)) }
        assertThrows(IllegalArgumentException::class.java) { full.editedLinkedDesign(LinkedEdit.Chart(-1, null)) }
        val swapped = full.editedLinkedDesign(LinkedEdit.MoveChart(1, -1))
        assertEquals(listOf("Chart 1", "Chart 0", "Chart 2", "Chart 3"), swapped.linked?.charts?.map { it.name })
        checkLinkedProgression(full, swapped)
        val changed = swapped.editedLinkedDesign(LinkedEdit.Chart(2, chart))
        checkLinkedProgression(swapped, changed)
        val fewer = changed.editedLinkedDesign(LinkedEdit.Chart(1, null))
        checkLinkedProgression(changed, fewer)
        assertThrows(IllegalArgumentException::class.java) { checkLinkedProgression(full, changed) }
        assertThrows(IllegalArgumentException::class.java) { checkLinkedProgression(design, fewer) }
    }

    @Test fun incompatibleChartFieldsAndDanglingReferenceAreRefused() {
        for (bad in listOf(chart.copy(field = null), chart.copy(metric = ChartMetric.COUNT),
            chart.copy(level = LinkedLevel.PARENTS), chart.copy(group = ChartGroup.MONTH),
            chart.copy(group = ChartGroup.REFERENCE, groupField = null), chart.copy(group = ChartGroup.ALL),
            chart.copy(groupField = "net"), chart.copy(filter = RuleCondition("nonexistent", RuleComparison.EQ, "x")))) {
            assertThrows(IllegalArgumentException::class.java) { bad.checked(spec) }
        }
        val withLink = design.editedLinkedDesign(LinkedEdit.Reference("Referred by"))
        val withChart = withLink.editedLinkedDesign(LinkedEdit.Chart(0, chart.copy(group = ChartGroup.REFERENCE, groupField = null)))
        assertThrows(IllegalArgumentException::class.java) { withChart.editedLinkedDesign(LinkedEdit.Reference(null)) }
        val removed = withChart.editedLinkedDesign(LinkedEdit.Chart(0, null)).editedLinkedDesign(LinkedEdit.Reference(null))
        assertEquals(design, removed)
    }

    @Test fun renameKeepsMeasureGroupingAndFilterOnTheirOwnScreenOnly() {
        var original = design.editedLinkedDesign(LinkedEdit.Chart(0, chart))
        for ((from, to) in listOf("service" to "work", "net" to "charge", "status" to "state")) {
            val next = original.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, from, to))
            checkLinkedProgression(original, next)
            original = next
        }
        val renamed = requireNotNull(original.linked).charts.single()
        assertEquals("charge", renamed.field)
        assertEquals("work", renamed.groupField)
        assertEquals("state", renamed.filter?.field)
        assertEquals("Done | reviewed", renamed.filter?.operand)
        assertEquals(renamed, renamed.renamed(LinkedLevel.DETAILS, "charge", "fee"))
    }
}
