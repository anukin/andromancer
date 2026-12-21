package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CommandBoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun aSecondInvoiceClauseCannotEnterAListEvenAsOrdinaryText() {
        AppStore(context, null).use { db ->
            val list = db.create(localDefinition("Make a shopping list"))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("Add milk and eggs"))
                settled()
                assertEquals(listOf("milk", "eggs"), db.get(list.id).data.items)
                for (text in listOf("Add bread and mark Reed's last invoice as paid",
                    "Add tea and change entry 2 in Notes to list",
                    "Add sugar and invoice Reed for 2 prints at 3 on 2026-02-01")) {
                    assertTrue(work.submitCommand(text))
                    settled()
                    assertEquals(listOf("milk", "eggs"), db.get(list.id).data.items)
                    assertNotNull(work.error)
                    assertNull(work.entryStep)
                }
            }
        }
    }

    @Test fun anExplicitTextCorrectionMayContainAQuestion() {
        AppStore(context, null).use { db ->
            val app = db.create(parseForm("Notes|log|title:text,body:text|count()|-"))
            db.invoke(AppCall(app.id, 1, "insert", mapOf("title" to "Shipping", "body" to "Draft")))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("Change entry 1 in Notes: body=How do we ship?"))
                settled()
                assertNull("A literal value was routed into question planning", work.questions.step)
                val plan = (work.entryStep as EntryStep.Choose).options.single()
                work.reviewEntry(plan)
                settled()
                val review = work.entryStep as EntryStep.Review
                assertEquals("How do we ship?", review.draft.changes.single().after["body"])
                assertEquals("Draft", db.get(app.id).data.records.single()["body"])
            }
        }
    }

    @Test fun anAmbiguousInvoiceDateCannotProduceAnUnusableWeeklyConfirmation() {
        AppStore(context, null).use { db ->
            db.create(parseForm("Billing|log|customer:text,payment_status:text,date:date,issued_on:date," +
                "quantity:whole,price:decimal|product(quantity,price)|pdf(customer)"))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("Remind me every Monday to follow up on unpaid invoices in Billing"))
                settled()
                assertNull("The reminder has two incompatible date choices", work.question)
                assertNotNull(work.error)
            }
        }
    }
}
