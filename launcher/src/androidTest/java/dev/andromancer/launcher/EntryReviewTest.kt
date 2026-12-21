package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EntryReviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val studio = parseForm(PAYMENT_INVOICE)
    private val payment = "Mark Reed’s latest invoice as paid"
    private val issue = "Invoice Reed for 3 prints at 12.50 on 2026-02-14"
    private val job = mapOf("customer" to "Reed", "job" to "prints", "date" to "2026-02-14",
        "quantity" to "3.00", "price" to "12.50", "payment_status" to "Unknown")

    private fun AppStore.plan(text: String) = entryPlans(requireNotNull(parseEntryRequest(text)), designs()).single()
    private fun AppStore.review(text: String) = reviewEntry(plan(text))
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun createChooseCorrectAndPayAreLocalAndOnlyExplicitConfirmationWrites() {
        AppStore(context, null).use { store ->
            val app = store.create(studio)
            val other = store.create(studio.copy(title = "Other invoices"))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context) { _, _ ->
                    throw AssertionError("Do not send records or entry commands to a model")
                }
                work.phone = PhoneModel.QWEN3
                settled()
                assertTrue(work.submitCommand(issue))
                settled()
                val pick = work.entryStep as EntryStep.Choose
                assertEquals(2, pick.options.size)
                val plan = pick.options.single { it.source.id == app.id }
                work.reviewEntry(plan.copy())
                settled()
                assertSame(pick, work.entryStep)
                work.reviewEntry(plan)
                settled()
                val draft = (work.entryStep as EntryStep.Review).draft
                assertEquals(job, draft.changes.single().after)
                assertEquals(app, store.get(app.id))
                assertTrue(work.submitCommand("yes"))
                assertEquals(app, store.get(app.id))
                work.endConversation()
                work.saveEntry(draft)
                settled()
                assertEquals(app, store.get(app.id))
                suspend fun save(text: String) {
                    assertTrue(work.submitCommand(text))
                    settled()
                    work.reviewEntry((work.entryStep as EntryStep.Choose).options.single())
                    settled()
                    val valid = (work.entryStep as EntryStep.Review).draft
                    work.saveEntry(valid)
                    work.saveEntry(valid)
                    settled()
                    assertNull(work.entryStep)
                    assertNull(work.error)
                    assertFalse(requireNotNull(work.reply).contains("Reed"))
                }
                save("$issue in Invoice status")
                assertEquals(listOf(job), store.get(app.id).data.records)
                save("Change entry 1 in Invoice status: price=15,job=Cards")
                save("$payment in Invoice status")
                assertEquals(listOf(job + mapOf("price" to "15.00", "job" to "Cards", "payment_status" to "paid")),
                    store.get(app.id).data.records)
                assertEquals(other, store.get(other.id))
            }
        }
    }

    @Test fun aLaterCalendarDateWinsOverInsertionOrderAndTheUnpaidReportIncludesOnlyUnpaid() {
        AppStore(context, null).use { store ->
            val app = store.create(studio)
            val owed = job + ("payment_status" to "unpaid")
            val older = owed + ("date" to "2026-01-31")
            val distinct = owed + ("customer" to "reed")
            val unknown = job + ("customer" to "Other")
            for (line in listOf(owed, older, distinct, unknown)) store.invoke(AppCall(app.id, 1, "insert", line))
            val draft = store.review(payment)
            val change = draft.changes.single()
            assertEquals(1, change.position)
            assertEquals(owed, change.before)
            assertEquals(owed + ("payment_status" to "paid"), change.after)
            store.confirmEntry(draft)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(draft) }
            val saved = store.get(app.id)
            assertEquals(listOf(change.after, older, distinct, unknown), saved.data.records)
            val query = recordQueries(listOf(app.design()),
                RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL), LocalDate.parse("2026-03-01"),
                DayOfWeek.MONDAY).choices.single()
            val result = store.answer(RecordPermit(query))
            assertEquals(2, result.entries)
            assertEquals("75.00", result.value)
            assertEquals(listOf("Reed", "reed"), result.items.map { it.label })
            assertFalse(result.toString().contains("prints"))
            assertFalse(result.toString().contains("Other"))
            assertThrows(IllegalArgumentException::class.java) { store.review(payment.replace("Reed", "REED")) }
            store.invoke(AppCall(app.id, 1, "insert", owed))
            assertThrows(IllegalArgumentException::class.java) { store.review(payment) }
        }
    }

    @Test fun anOldReviewCannotWriteAfterAnotherEditANewerInvoiceOrARevision() {
        AppStore(context, null).use { store ->
            val app = store.create(studio)
            val create = store.review(issue)
            store.confirmEntry(create)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(create) }
            val first = store.review(payment)
            val correction = store.review("Change entry 1 in Invoice status: price=14")
            store.confirmEntry(correction)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(first) }
            val second = store.review(payment)
            store.invoke(AppCall(app.id, 1, "insert", job + ("date" to "2026-02-16")))
            val original = store.get(app.id)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(second) }
            assertEquals(original, store.get(app.id))
            val third = store.review(payment)
            val changed = store.edit(app.id, 1, studio.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(third) }
            assertEquals(changed, store.get(app.id))
        }
    }

    @Test fun correctionsUseAbsolutePositionsAndEnforceTheSameRulesAsTheForm() {
        AppStore(context, null).use { store ->
            val saved = store.create(studio)
            repeat(105) { store.invoke(AppCall(saved.id, 1, "insert", job + ("job" to "Job $it"))) }
            val before = store.get(saved.id)
            for (invalid in listOf("quantity=0", "quantity=1.50", "price=-1", "date=2026-02-29", "made_up=Yes")) {
                assertThrows(IllegalArgumentException::class.java) {
                    store.review("Change entry 101 in Invoice status: $invalid")
                }
            }
            assertEquals(before, store.get(saved.id))
            val change = store.review("Change entry 101 in Invoice status: price=1.50")
            assertEquals("Job 100", change.changes.single().before!!["job"])
            store.confirmEntry(change)
            val row = store.recordPage(store.get(saved.id), search = "Job 100").rows.single()
            assertEquals(100, row.index)
            assertEquals("1.50", row.value["price"])
        }
    }
}
