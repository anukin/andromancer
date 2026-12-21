package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedLayoutTest {
    private val title = RecordField("name", ArgumentType.TEXT)
    private val price = RecordField("fee", ArgumentType.DECIMAL)
    private val date = RecordField("date", ArgumentType.DATE)
    private val base = LinkedSpec("Clients", listOf(title), "Jobs", listOf(title, date, price), "fee")
    private val original = linkedDefinition("Sample", base)
    private val request = "Screen order: Jobs, Clients. On Jobs show fee, date in two columns."
    private val design = original.editedLinkedDesign(linkedEditRequest(base, request))
    private val spec = requireNotNull(design.linked)

    @Test fun orderIsAnExactImmutablePermutationAndTheDefaultIsElided() {
        assertEquals(listOf(1, 0), spec.screens().map { it.screen })
        assertEquals(listOf(price, date, title), spec.displayFields(1))
        assertEquals(listOf(title, date, price), spec.childFields)
        assertEquals(base, spec.copy(presentation = emptyList()))
        assertEquals("1:2:210|0:1:0", spec.presentation.layoutCode())
        assertFalse("presentation" in encodeDefinition(original))
        val order = mutableListOf(2, 1, 0)
        val panels = mutableListOf(ScreenLayout(1, order, 2), spec.panel(0))
        val frozen = original.editedLinkedDesign(LinkedEdit.Layout(panels))
        order.reverse()
        panels.clear()
        assertEquals(design, frozen)
        assertThrows(UnsupportedOperationException::class.java) {
            (frozen.linked!!.presentation.first().fields as MutableList).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (frozen.linked!!.presentation as MutableList).clear()
        }
        assertEquals(original, design.editedLinkedDesign(LinkedEdit.Layout(spec.defaultScreens())))
    }

    @Test fun nonCanonicalPartialDuplicateAndOutOfRangeLayoutsAreRejected() {
        val encoded = encodeDefinition(design)
        val code = spec.presentation.layoutCode()
        for (bad in listOf("", "0:1:0|1:1:012", "1:2:210", "0:1:0|0:1:0", "1:2:210|0:2:0",
            "1:3:210|0:1:0", "2:2:210|0:1:0", "1:2:21|0:1:0", "1:2:220|0:1:0",
            "1:2:310|0:1:0", "1:2:210|0:1:0|", "1:2:٢10|0:1:0", "1:2:210|0:1:0 ".repeat(5))) {
            assertThrows(bad, IllegalArgumentException::class.java) { parseDefinition(encoded.replace(code, bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { parseDefinition(encoded.replace("\"version\":15", "\"version\":5")) }
        assertThrows(IllegalArgumentException::class.java) {
            parseDefinition(encodeDefinition(original).replace("\"version\":5", "\"version\":15"))
        }
    }

    @Test fun renamesKeepSlotsAndNewFieldsAndScreensAreAppended() {
        var current = design
        fun change(edit: LinkedEdit) {
            val next = current.editedLinkedDesign(edit)
            checkLinkedProgression(current, next)
            assertEquals(next, parseDefinition(encodeDefinition(next)))
            current = next
        }
        change(LinkedEdit.Rename(LinkedLevel.CHILDREN, "fee", "cost"))
        change(LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("work_type", ArgumentType.TEXT), "Sample"))
        change(LinkedEdit.Related(RelatedScreen("Parts", 1, listOf(title, price))))
        change(LinkedEdit.Attach(LinkedDetails("Invoices", listOf(title, price), "fee")))
        val updated = current.linked!!
        assertEquals(listOf(1, 0, 3, 2), updated.screens().map { it.screen })
        assertEquals(listOf("cost", "date", "name", "work_type"), updated.displayFields(1).map { it.name })
        assertEquals("cost", updated.formula)
        assertEquals(2, updated.panel(1).columns)
        change(linkedEditRequest(updated, "On Jobs show work type first. On Parts show fee first."))
        assertEquals(listOf("work_type", "cost", "date", "name"), current.linked!!.displayFields(1).map { it.name })
        assertEquals(listOf(price, title), current.linked!!.displayFields(3))
    }

    @Test fun aLayoutCannotSmuggleInASecondChangeDuringRestore() {
        for (other in listOf(spec.copy(formula = "fee * 2"), spec.copy(reference = "Agent"),
            spec.copy(children = "Other"), spec.copy(childFields = listOf(title, date, price.copy(name = "cost")), formula = "cost"))) {
            val changed = linkedDefinition("Sample", other)
            assertThrows(IllegalArgumentException::class.java) { checkLinkedProgression(original, changed) }
        }
        checkLinkedProgression(original, design)
    }

    @Test fun anOwnerPathCannotBeShortenedByPuttingANestedListFirst() {
        val lists = listOf(RelatedScreen("Tasks", 0, listOf(title)),
            RelatedScreen("Parts", 3, listOf(title, price)), RelatedScreen("Notes", 4, listOf(title)))
        val all = base.copy(related = lists, details = LinkedDetails("Invoices", listOf(title)))
        val ordered = all.arranged(all.screens().reversed()).checked()
        val rows = listOf("Owner", "Task", "Part").map { LinkedRow(1, mapOf("name" to it)) }
        assertEquals(listOf(0, 3, 4, 5), ordered.pathTo(5))
        val route = ordered.destination(5, rows)
        assertEquals(LinkedPath(), route.records)
        assertEquals(listOf(3, 4, 5), route.lists.map { it.screen })
        assertEquals(listOf(0, 3, 4), route.lists.map { it.owner.screen })
        assertEquals(listOf("Owner · #1", "Task · #1", "Part · #1"), route.lists.map { it.caption })
        assertThrows(IllegalArgumentException::class.java) { ordered.destination(5, rows.drop(1)) }
        assertEquals(LinkedPath(rows[0], rows[1]), ordered.destination(2, rows.take(2)).records)
        assertThrows(IllegalArgumentException::class.java) { ordered.destination(1, rows) }
        assertThrows(IllegalArgumentException::class.java) { spec.pathTo(2) }
    }

    @Test fun movesRespectBothEdgesAndNeverLoseAnItem() {
        assertEquals(listOf(2, 1, 0), listOf(1, 2, 0).moveItem(1, -1))
        assertEquals(listOf(2, 1, 0), listOf(2, 0, 1).moveItem(2, -1))
        assertEquals(listOf(2, 1, 0), listOf(1, 2, 0).moveItem(0, 1))
        for ((index, step) in listOf(0 to -1, 2 to 1, 1 to 0, 0 to 2, -1 to 1))
            assertThrows(IllegalArgumentException::class.java) { listOf(0, 1, 2).moveItem(index, step) }
    }

    @Test fun formsStackForNarrowWidthsLargeTextAndLongLabels() {
        val fields = listOf(title, price)
        assertTrue(pairLinkedFields(fields, 2, 371f, 1f))
        assertFalse(pairLinkedFields(fields, 2, 320f, 1f))
        assertFalse(pairLinkedFields(fields, 2, 371f, 1.3f))
        assertTrue(pairLinkedFields(fields, 2, 560f, 1.3f))
        assertFalse(pairLinkedFields(fields, 1, 560f, 1f))
        assertFalse(pairLinkedFields(fields + title.copy(name = "service_description"), 2, 560f, 1f))
    }

    @Test fun generatedInvoicesAndRelatedScreensResolveBeforeApplyingTheLayout() {
        val text = "Build a business app called Sample. Track customers and jobs. Total = fee. Keep invoices. " +
            "Add a list called Parts under Jobs with item, quantity and price. Total quantity times price per job. " +
            "Screen order: Parts, Invoices, Jobs, Customers. On Parts show price, quantity in two columns."
        val builder = BusinessBuilder(text)
        val built = requireNotNull(builder.draft?.design?.linked) { builder.issue.orEmpty() }
        assertEquals(listOf(3, 2, 1, 0), built.screens().map { it.screen })
        assertEquals(listOf("price", "quantity", "item"), built.displayFields(3).map { it.name })
        assertEquals(1, built.related.single().owner)
        assertEquals("quantity * price", built.related.single().formula)
        assertEquals("fee", built.formula)
    }

    @Test fun aScreenCalledColumnsIsStillARecordList() {
        val book = "Build a business app called Screen Order. Track projects and columns. Use a flat fee."
        val original = requireNotNull(BusinessBuilder(book).draft?.design)
        assertEquals("Screen Order", original.title)
        assertEquals("Columns", original.linked?.children)
        assertTrue(original.linked!!.presentation.isEmpty())
        val arranged = requireNotNull(BusinessBuilder("$book On Columns use two columns.").draft?.design)
        assertEquals(2, arranged.linked!!.panel(1).columns)
        assertEquals(original.linked, arranged.linked!!.copy(presentation = emptyList()))
    }
}
