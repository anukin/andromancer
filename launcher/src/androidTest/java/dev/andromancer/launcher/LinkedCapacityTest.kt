package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedCapacityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val text = RecordField("name", ArgumentType.TEXT)
    private val price = RecordField("price", ArgumentType.DECIMAL)
    private val nested = linkedDefinition("Studio", LinkedSpec("Clients", listOf(text),
        "Visits", listOf(text, price), "price", LinkedDetails("Invoices", listOf(text, price), "price / 2")))
    private val payment = mapOf("name" to "Deposit", "price" to "0.01")

    @Test fun atCapacityAllowCorrectionsRecalculateEveryPageAndKeepOtherVisitsEmptyAfterRestore() {
        val source = AppStore(context, null).use { db ->
            val start = db.create(nested)
            val visit = mapOf("name" to "Same visit", "price" to "35.00")
            val lines = List(10_000) { index -> payment + ("name" to "Line ${index + 1}") }
            val group = LinkedGroup(mapOf("name" to "Example"), listOf(visit, visit), listOf(lines, emptyList()))
            db.transaction(true) {
                insertLinkedArchive(start.id, requireNotNull(nested.linked), listOf(group))
            }
            val full = db.get(start.id)
            val owner = db.linkedPage(full, null, 0).rows.single().id
            val (a, b) = db.linkedPage(full, owner, 0).rows
            val first = db.linkedDetailPage(full, owner, a.id, 0)
            val last = db.linkedDetailPage(full, owner, a.id, 9_975)
            assertEquals(10_000, first.count)
            assertEquals(25, first.rows.size)
            assertEquals("Line 1", first.rows.first().values["name"])
            assertEquals(25, last.rows.size)
            assertEquals("Line 10000", last.rows.last().values["name"])
            // The half-cent result is rounded independently for every line.
            assertEquals("100.00", first.total)
            assertEquals(first.total, last.total)
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinkedDetail(full, owner, b.id, null, payment)
            }
            assertEquals(full, db.get(full.id))
            val row = last.rows.last()
            val changed = db.putLinkedDetail(full, owner, a.id, row, row.values + ("price" to "0.05"))
            val review = db.reviewLinkedEdit(changed, LinkedEdit.Formula("price * 2", LinkedLevel.DETAILS))
            assertEquals(10_000, review.affected)
            assertEquals("100.02", review.oldTotal)
            assertEquals("200.08", review.newTotal)
            val revised = db.applyLinkedEdit(review)
            assertEquals("200.08", db.linkedDetailPage(revised, owner, a.id, 0).total)
            assertEquals(row.id, db.linkedDetailPage(revised, owner, a.id, 9_975).rows.last().id)
            db.exportArchive()
        }
        AppStore(context, null).use { target ->
            assertEquals(10_000, target.restoreArchive(source).linkedDetails)
            val copy = target.all().single()
            assertEquals(LinkedCounts(1, 2, 10_000), copy.linkedCounts)
            val owner = target.linkedPage(copy, null, 0).rows.single().id
            val visits = target.linkedPage(copy, owner, 0)
            val (a, b) = visits.rows
            assertEquals("70.00", visits.total)
            assertEquals(LinkedSummary(10_000, "200.08"), visits.summaries[a.id])
            assertEquals(LinkedSummary(0, "0.00"), visits.summaries[b.id])
            val restored = target.linkedDetailPage(copy, owner, a.id, 9_975)
            assertEquals("200.08", restored.total)
            assertEquals(mapOf("name" to "Line 10000", "price" to "0.05"), restored.rows.last().values)
            assertTrue(target.linkedDetailPage(copy, owner, b.id, 0).rows.isEmpty())
        }
    }
}
