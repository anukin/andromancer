package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PaymentWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val start = "Build a business app called Maple. Track clients and visits with a fee. " +
        "Record partial payments and refunds."
    private val definition = BusinessBuilder(start).draft!!.design
    private suspend fun CoroutineScope.idle() {
        val children = coroutineContext.job.children.toList()
        withTimeout(5000) { children.joinAll() }
    }

    @Test fun samplePaymentAndRefundStayInMemoryWithAndWithoutAnAutomation() {
        for (suffix in listOf("", " Create invoices automatically. Show weekly earnings.",
            " Give 100 percent off every first completed visit. Create invoices automatically.")) {
            val design = BusinessBuilder(start + suffix).draft!!.design
            val proof = probeBusiness(context, design)
            val label = if ("100 percent" in suffix) "Zero balance checked" else "Payment, refund and balance checked"
            assertTrue(proof.checks.toString(), label in proof.checks)
            AppStore(context, null).use { db ->
                val app = db.create(design)
                assertEquals(0, app.linkedCounts!!.payments)
                assertTrue(db.invoiceLedgers(app).isEmpty())
            }
        }
    }

    @Test fun currentReviewIsSingleUseAndBackgroundOrDismissRevokesIt() {
        AppStore(context, null).use { db ->
            var a = db.putLinked(db.create(definition), null, null, mapOf("name" to "Alex"))
            val owner = db.linkedPage(a, null, 0).rows.single().id
            a = db.putLinked(a, owner, null, mapOf("description" to "Trim", "date" to "2024-02-29",
                "fee" to "63", "status" to "completed"))
            val visit = db.linkedPage(a, owner, 0).rows.single().id
            a = db.putLinkedDetail(a, owner, visit, null, mapOf("label" to "Trim", "date" to "2024-02-29", "amount" to "63"))
            val path = db.invoiceLedgers(a).single().path
            val payment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2024-03-10", "40")
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                idle()
                work.open(a.design())
                idle()
                val source = requireNotNull(work.current)
                for (dismiss in listOf(work::dismissPayment, work::endConversation)) {
                    work.reviewPayment(source, path, payment)
                    idle()
                    val abandoned = requireNotNull(work.paymentReview)
                    dismiss()
                    work.savePayment(abandoned) { fail("Accepted an expired preview") }
                    assertFalse(work.saving)
                    assertEquals(0, db.get(a.id).linkedCounts!!.payments)
                }
                work.reviewPayment(source, path, payment)
                work.endConversation()
                idle()
                assertNull(work.paymentReview)
                work.reviewPayment(source, path, payment)
                idle()
                val ready = requireNotNull(work.paymentReview)
                assertEquals("23.00", ready.after.due)
                work.savePayment(ready.copy()) { fail("Accepted a copied review") }
                assertFalse(work.saving)
                var accepted = 0
                work.savePayment(ready) { accepted++ }
                idle()
                work.savePayment(ready) { fail("Accepted the same review twice") }
                assertEquals(1, accepted)
                val saved = requireNotNull(work.current)
                assertEquals(1, saved.linkedCounts!!.payments)
                assertEquals("23.00", db.invoiceLedger(saved, path).balance.due)
                assertEquals("63.00", db.linkedPage(saved, owner, 0).total)
                assertEquals("63.00", db.linkedDetailPage(saved, owner, visit, 0).total)
            }
        }
    }
}
