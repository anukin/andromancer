package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise the same command, approval and write boundaries as the three-screen renderer. */
class LinkedChainWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val explicit = "Make an app called Ledger with customers, appointments and invoices. " +
        "Customers have name. Appointments have service, date and fee. Invoices have label and amount. " +
        "Total fee per customer. Total amount per appointment."
    private val request = "Make a salon app with clients, visits and invoices. Suggest fields. Total charge per client. Total amount per visit."
    private val third = "Add Invoices under Visits. Invoices have label and amount. Total amount per visit."

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private fun session(test: suspend CoroutineScope.(Workspace, AppStore) -> Unit) {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                work.phone = PhoneModel.QWEN3
                test(work, db)
            }
        }
    }

    @Test fun homeRequiresTheCurrentReviewedDesignForBothAutomaticAndExplicitFields() = session { work, db ->
        assertTrue(work.submitCommand(explicit))
        val local = work.tool as LinkedTool
        val design = requireNotNull(local.reviewed)
        assertEquals("Invoices", design.linked?.details?.label)
        assertTrue(db.all().isEmpty())
        work.createLinked(local, design.copy(title = "Another ledger"))
        assertFalse(work.saving)
        work.createLinked(local, design)
        settled()
        val first = requireNotNull(work.current)
        assertEquals(design, first.definition)
        assertEquals(LinkedCounts(0, 0, 0), first.linkedCounts)
        work.saveLinked(first, null, null, mapOf("name" to "Example Person")) {}
        settled()
        work.home()
        val before = db.exportArchive()
        assertTrue(work.submitCommand(request))
        (work.tool as LinkedModelTool).generate(work) { plan ->
            val sent = plan.prompt + plan.grammar + plan.example
            assertTrue("Clients > Visits > Invoices." in sent)
            assertTrue("\"reference\"" in sent)
            assertFalse("Example Person" in sent)
            assertFalse("Ledger" in sent)
            "name,phone|service,date|reference,date"
        }
        val next = work.tool as LinkedTool
        val proposed = requireNotNull(next.reviewed)
        assertEquals("amount", proposed.linked?.details?.formula)
        assertArrayEquals(before, db.exportArchive())
        work.home()
        work.createLinked(next, proposed)
        settled()
        assertArrayEquals(before, db.exportArchive())
    }

    @Test fun attachingPreservesThePathAndChecksBothOwnersOnEveryWrite() = session { work, db ->
        val pair = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)), "Visits",
            listOf(RecordField("service", ArgumentType.TEXT), RecordField("charge", ArgumentType.DECIMAL)), "charge")
        val base = db.create(linkedDefinition("Salon", pair))
        val client = db.putLinked(base, null, null, mapOf("name" to "Example Client"))
        val owner = db.linkedPage(client, null, 0).rows.single()
        val visit = db.putLinked(client, owner.id, null, mapOf("service" to "Trim", "charge" to "35"))
        val entry = db.linkedPage(visit, owner.id, 0).rows.single()
        val second = db.putLinked(visit, null, null, owner.values)
        val other = db.linkedPage(second, null, 0).rows.single { it != owner }
        work.open(second.design())
        settled()
        val saved = requireNotNull(work.current)
        work.startLinkedEdit(saved)
        work.reviewLinkedEdit(saved, linkedEditRequest(pair, third))
        settled()
        val review = requireNotNull(work.linkedReview)
        assertEquals(0, review.affected)
        assertNull(db.get(saved.id).definition?.linked?.details)
        work.applyLinkedEdit(review)
        settled()
        val updated = requireNotNull(work.current)
        assertEquals(2, updated.revision)
        assertEquals(LinkedCounts(2, 1, 0), updated.linkedCounts)
        assertEquals(owner, work.linkedPage(updated, null, 0).rows.single { it == owner })
        assertEquals(entry, work.linkedPage(updated, owner.id, 0).rows.single())
        val line = mapOf("label" to "Invoice A", "amount" to "27.50")
        var writes = 0
        work.saveLinked(updated, other.id, null, line, entry.id) { writes++ }
        settled()
        assertNotNull(work.error)
        assertEquals(0, writes)
        assertEquals(updated, db.get(saved.id))
        work.saveLinked(updated, owner.id, null, line, entry.id) { writes++ }
        settled()
        assertNull(work.error)
        assertEquals(1, writes)
        val full = requireNotNull(work.current)
        val leaf = work.linkedPage(full, owner.id, 0, entry.id)
        assertTrue(leaf.summaries.isEmpty())
        assertEquals("27.50", leaf.total)
        val invoice = leaf.rows.single()
        assertEquals(line, invoice.values)
        val middle = work.linkedPage(full, owner.id, 0)
        assertEquals("35.00", middle.total)
        assertEquals(LinkedSummary(1, "27.50"), middle.summaries[entry.id])
        assertEquals(LinkedSummary(1, "35.00"), work.linkedPage(full, null, 0).summaries[owner.id])
        val reviewText = DeleteReview(full, AppLinks(false, null, null, emptyList(), null)).contents()
        assertEquals("2 · Clients\n1 · Visits\n1 · Invoices · 2 design versions", reviewText)
        val day = LocalDate.of(2028, 2, 29)
        val card = HomeCard(full.design(), HomeTint.MINT)
        db.saveHomeCards(emptyList(), listOf(card))
        // The approved metric is second-screen rows only. Here two clients have one visit.
        assertEquals(HomeMetric.LINKED, card.source.homeMetric())
        assertEquals(HomeValue(card, 1), db.dashboard(day).single())
        work.deleteLinked(updated, owner.id, invoice, entry.id) { writes++ }
        assertFalse(work.saving)
        work.deleteLinked(full, other.id, invoice, entry.id) { writes++ }
        settled()
        assertNotNull(work.error)
        assertEquals(leaf, work.linkedPage(full, owner.id, 0, entry.id))
        assertEquals(1, writes)
        work.deleteLinked(full, owner.id, invoice, entry.id) { writes++ }
        settled()
        assertNull(work.error)
        assertEquals(2, writes)
        val remaining = requireNotNull(work.current)
        assertEquals(LinkedCounts(2, 1, 0), remaining.linkedCounts)
        assertEquals(HomeValue(card, 1), db.dashboard(day).single())
        assertEquals(entry, work.linkedPage(remaining, owner.id, 0).rows.single())
        assertEquals("0.00", work.linkedPage(remaining, owner.id, 0, entry.id).total)
    }
}
