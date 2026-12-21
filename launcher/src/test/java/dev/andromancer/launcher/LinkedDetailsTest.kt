package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedDetailsTest {
    private val text = RecordField("name", ArgumentType.TEXT)
    private val price = RecordField("price", ArgumentType.DECIMAL)
    private val rate = RecordField("rate", ArgumentType.DECIMAL)
    private val invoices = LinkedDetails("Invoices", listOf(text, price), "price / 2")
    private val linked = LinkedSpec("Customers", listOf(text), "Appointments", listOf(text, price, rate), "price * rate")
    private val two = linkedDefinition("Studio", linked)
    private val three = two.editedLinkedDesign(LinkedEdit.Attach(invoices))
    private val parent = mapOf("name" to "Sample")
    private val appointment = parent + mapOf("price" to "2.00", "rate" to "3.00")
    private val invoice = parent + ("price" to "0.01")
    private val group = LinkedGroup(parent, listOf(appointment, appointment), listOf(emptyList(), listOf(invoice)))

    @Test fun sixRequiresAnExactThirdScreenAndAcceptsNoOtherCapabilities() {
        val v5 = encodeDefinition(two)
        val v6 = encodeDefinition(three)
        assertTrue(v5.startsWith("""{"version":5,"""))
        assertTrue(v6.startsWith("""{"version":6,"""))
        assertEquals(two, parseDefinition(v5))
        assertEquals(three, parseDefinition(v6))
        val window = requireNotNull(three.linked).detailSpec()
        assertEquals(linked.childFields, window.parentFields)
        assertEquals(invoices.fields, window.childFields)
        assertEquals("0.01", window.value(invoice))
        assertEquals("6.00", linked.value(appointment))
        for (bad in listOf(
            v6.replace("\"version\":6", "\"version\":5"),
            v5.replace("\"version\":5", "\"version\":6"),
            v5.replace("\"permissions\":", "\"detailFormula\":\"\",\"permissions\":"),
            v6.replace("\"details\":", "\"details\":\"Other\",\"details\":"),
            v6.replace("\"detailFields\":", "\"fields\":"),
            v6.replace("\"detailFormula\":", "\"actions\":[],\"detailFormula\":"),
            v6.replace("\"permissions\":[]", "\"permissions\":[\"contacts\"]"),
        )) assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        for (invalid in listOf(
            invoices.copy(label = "customers"), invoices.copy(label = "Appointments"),
            invoices.copy(fields = listOf(price)), invoices.copy(fields = listOf(text, text)),
            invoices.copy(formula = "price * rate"), invoices.copy(formula = "name"),
        )) assertThrows(IllegalArgumentException::class.java) { two.editedLinkedDesign(LinkedEdit.Attach(invalid)) }
        val mutable = invoices.fields.toMutableList()
        val frozen = two.editedLinkedDesign(LinkedEdit.Attach(invoices.copy(fields = mutable)))
        mutable.clear()
        assertEquals(three, frozen)
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(three, two) }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(two, three) }
    }

    @Test fun editsAreLocalToTheirScreenAndSingleStepHistoryCannotDetachOrReplaceAScreen() {
        val renamed = three.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.DETAILS, "price", "fee"))
        assertEquals("fee / 2", renamed.linked?.details?.formula)
        assertEquals("price * rate", renamed.linked?.formula)
        val child = renamed.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "price", "cost"))
        assertEquals("fee / 2", child.linked?.details?.formula)
        assertEquals("cost * rate", child.linked?.formula)
        val cleared = child.editedLinkedDesign(LinkedEdit.Formula(null, LinkedLevel.DETAILS))
        val added = cleared.editedLinkedDesign(LinkedEdit.Add(LinkedLevel.DETAILS, rate, "0"))
        val archive = archive(listOf(two, three, renamed, child, cleared, added))
        assertEquals(archive, decodeArchive(encodeArchive(archive)))
        for (bad in listOf(
            listOf(two, renamed.copy(layout = "compact")),
            listOf(three, child), listOf(three, two),
            listOf(three, linkedDefinition("Studio", linked.copy(details = invoices.copy(label = "Other")))),
            listOf(three, linkedDefinition("Studio", linked.copy(formula = "rate", details = invoices.copy(formula = "price")))),
            listOf(cleared, linkedDefinition("Studio", child.linked!!.copy(
                details = invoices.copy(fields = listOf(text), formula = null)))),
        )) assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive(bad)) }
        assertThrows(IllegalArgumentException::class.java) { three.editedLinkedDesign(LinkedEdit.Attach(invoices)) }
        assertThrows(IllegalArgumentException::class.java) {
            three.editedLinkedDesign(LinkedEdit.Formula("price", LinkedLevel.PARENTS))
        }
        assertThrows(IllegalArgumentException::class.java) {
            two.editedLinkedDesign(LinkedEdit.Formula("price", LinkedLevel.DETAILS))
        }
    }

    @Test fun onlyV4ContainsNestedRowsAndItChecksTheirExactValuesEvenForDuplicateChildren() {
        val snapshot = archive(listOf(two, three), listOf(group))
        val bytes = encodeArchive(snapshot)
        val json = bytes.decodeToString()
        assertTrue(json.startsWith("""{"format":"andromancer-app-backup","version":4,"""))
        assertEquals(snapshot, decodeArchive(bytes))
        val summary = inspectArchive(bytes)
        assertEquals(1, summary.linkedParents)
        assertEquals(2, summary.linkedChildren)
        assertEquals(1, summary.linkedDetails)
        for (bad in listOf(
            json.replaceFirst("\"version\":4", "\"version\":3"),
            json.replaceFirst("\"version\":4", "\"version\":2"),
            json.replaceFirst("\"details\":[]", "\"rows\":[]"),
            json.replaceFirst("\"details\":[]", "\"details\":[],\"details\":[]"),
            json.replace("\"price\":\"0.01\"", "\"price\":\"0.1\""),
            json.replace("\"price\":\"0.01\"", "\"price\":\"0.01\",\"extra\":\"x\""),
        )) {
            assertNotEquals(json, bad)
            assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad.toByteArray()) }
        }
        for (bad in listOf(group.copy(details = emptyList()), group.copy(details = listOf(emptyList())),
            group.copy(details = listOf(emptyList(), listOf(appointment))))) {
            assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive(listOf(three), listOf(bad))) }
        }
        assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive(listOf(two), listOf(group))) }
        val empty = archive(listOf(three))
        val emptyBytes = encodeArchive(empty)
        assertEquals(empty, decodeArchive(emptyBytes))
        assertThrows(IllegalArgumentException::class.java) {
            decodeArchive(emptyBytes.decodeToString().replaceFirst("\"version\":4", "\"version\":3").toByteArray())
        }
    }

    @Test fun perScreenAndSharedRowBudgetsIncludeEveryInvoice() {
        val limits = ArchiveLimits()
        repeat(4) { limits.rows(MAX_STORED_ROWS) }
        limits.linked(1, 1, MAX_LINKED_DETAILS - 2L)
        assertThrows(IllegalArgumentException::class.java) { limits.linked(0, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { ArchiveLimits().linked(1, 1, MAX_LINKED_DETAILS + 1L) }
        val huge = group.copy(details = listOf(List(MAX_LINKED_DETAILS) { invoice }, listOf(invoice)))
        assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive(listOf(three), listOf(huge))) }
    }

    private fun archive(revisions: List<Definition>, groups: List<LinkedGroup> = emptyList()) = AppArchive(listOf(
        ArchivedApp(1, revisions, 0, emptyList(), null, emptyList(), emptyList(), emptyList(), groups),
    ), emptyList())
}
