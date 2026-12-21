package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FollowUpFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = context.getSharedPreferences("followup-" + System.nanoTime(), Context.MODE_PRIVATE)
    private val before = Clock.fixed(Instant.parse("2026-11-27T17:00:00Z"), ZoneId.of("America/Vancouver"))
    private val atDue = Clock.fixed(Instant.parse("2026-11-30T17:00:00Z"), before.zone)
    private val form = parseForm(PAYMENT_INVOICE)
    private val follow = "Remind me every Monday to follow up on unpaid invoices"
    private val data = mapOf("customer" to "Reed", "job" to "Private note", "date" to "2026-11-27",
        "quantity" to "3", "price" to "12.50", "payment_status" to "unpaid")

    private fun CoroutineScope.workspace(store: AppStore, clock: Clock = before) =
        Workspace(store, this, PreferenceMemory(settings), null, context, InvoiceReminders(settings), clock) { _, _ ->
            throw AssertionError("Local reminders must never run a model")
        }

    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    private suspend fun CoroutineScope.send(work: Workspace, request: String) {
        assertTrue(work.submitCommand(request))
        settled()
        assertNull(work.error)
    }

    @Test fun onePinnedSourceAcrossSessionsAndNoRecordReadsUntilAllowOnce() {
        AppStore(context, null).use { store ->
            val target = store.create(form)
            val other = store.create(form.copy(title = "Other"))
            store.invoke(AppCall(target.id, 1, "insert", data))
            store.invoke(AppCall(other.id, 1, "insert", data + mapOf("customer" to "Elsewhere", "price" to "900")))
            val prefs = InvoiceReminders(settings)
            runBlocking {
                val work = workspace(store)
                settled()
                send(work, "Remember Invoice status as my invoice app")
                assertNull(prefs.preferred())
                send(work, "yes")
                assertEquals(InvoiceTarget(target.design()), prefs.preferred())
                send(work, "Show memory")
                assertTrue(work.reply!!.contains(target.design().label()))
                send(work, follow)
                assertNull(prefs.reminder())
                val proposal = work.question as Prompt.InvoiceReview
                assertEquals(atDue.instant(), proposal.reminder!!.due)
                assertEquals(target.design(), proposal.source)
                send(work, "yes")
                assertEquals(proposal.reminder, prefs.reminder())
                assertTrue(work.millisUntil(work.reminderForHome()!!) > 0)
                assertFalse(work.reply!!.contains("Reed"))
                assertFalse(settings.all.toString().contains("Private note"))
                assertFalse(settings.all.toString().contains("Reed"))
                assertFalse(settings.all.toString().contains("12.50"))
                assertEquals(setOf("preferred", "weekly"), settings.all.keys)
            }
            runBlocking {
                val work = workspace(store, atDue)
                settled()
                val saved = requireNotNull(work.reminderForHome())
                assertEquals(0, work.millisUntil(saved))
                assertNull(work.questions.step)
                assertNull(work.current)
                assertNull(work.reply)
                work.phone = PhoneModel.QWEN3
                work.reviewReminder(saved)
                settled()
                val review = work.questions.step as QuestionStep.Review
                assertEquals(target.design(), review.selected!!.source)
                assertEquals(QuestionMeasure.UNPAID, review.selected.intent.measure)
                assertNull(work.questions.model)
                assertEquals(saved, prefs.reminder())
                // A new line after review appears only after this explicit read.
                store.invoke(AppCall(target.id, 1, "insert", data + ("customer" to "River")))
                work.questions.allowOnce(review)
                settled()
                val answer = work.questions.step as QuestionStep.Answer
                assertEquals("75.00", answer.result.value)
                assertEquals(listOf("Reed", "River"), answer.result.items.map { it.label })
                assertFalse(answer.result.toString().contains("Elsewhere"))
                assertFalse(answer.result.toString().contains("Private note"))
                assertEquals(saved, prefs.reminder())
                work.questions.close()
                work.acknowledgeReminder(saved)
                settled()
                assertEquals(Instant.parse("2026-12-07T17:00:00Z"), prefs.reminder()!!.due)
                send(work, "Forget my preferences")
                assertNull(prefs.preferred())
                assertNotNull(prefs.reminder())
                send(work, "Cancel reminder")
                assertNull(prefs.reminder())
            }
        }
    }

    @Test fun duplicateNamesRequireAChoiceAndEditsNeverRedirectToAnUnrelatedApp() {
        AppStore(context, null).use { store ->
            val app = store.create(form)
            val other = store.create(form)
            val settingsStore = InvoiceReminders(settings)
            runBlocking {
                val work = workspace(store)
                settled()
                send(work, "Remember Invoice status as my invoice app")
                assertEquals(2, (work.question as Prompt.InvoiceChoice).options.size)
                send(work, app.design().label())
                send(work, "yes")
                send(work, "Mark Reed's latest invoice as paid")
                assertEquals(app.design(), (work.entryStep as EntryStep.Choose).options.single().source)
                work.endConversation()
                send(work, "Show unpaid invoices")
                val review = work.questions.step as QuestionStep.Review
                assertEquals(app.design(), review.selected!!.source)
                work.questions.close()
                send(work, follow)
                send(work, "yes")
                val changed = store.edit(app.id, 1, form.copy(layout = "compact"))
                assertTrue(work.submitCommand("Mark Reed's latest invoice as paid"))
                settled()
                assertEquals(PREFERENCE_CHANGED, work.error)
                assertNull(work.entryStep)
                send(work, "Show unpaid invoices")
                assertSame(QuestionStep.Entry, work.questions.step)
                assertEquals(PREFERENCE_CHANGED, work.questions.issue)
                work.questions.close()
                val after = workspace(store, atDue)
                settled()
                after.reviewReminder(settingsStore.reminder()!!)
                settled()
                assertEquals(REMINDER_CHANGED, after.error)
                assertNull(after.questions.step)
                assertEquals(changed, store.get(app.id))
                assertEquals(other, store.get(other.id))
            }
        }
    }

    @Test fun followThemRefersOnlyToTheLastApprovedReportAndNeverSavesWithoutConfirmation() {
        AppStore(context, null).use { store ->
            val app = store.create(form)
            store.invoke(AppCall(app.id, 1, "insert", data))
            val command = "Remind me every Monday to follow up with them"
            runBlocking {
                val work = workspace(store)
                settled()
                assertTrue(work.submitCommand(command))
                assertNotNull(work.error)
                assertNull(work.question)
                send(work, "Show unpaid invoices")
                work.questions.close()
                assertTrue(work.submitCommand(command))
                assertNull(work.question)
                suspend fun answer() {
                    send(work, "Show unpaid invoices")
                    work.questions.allowOnce(work.questions.step as QuestionStep.Review)
                    settled()
                    assertTrue(work.questions.step is QuestionStep.Answer)
                }
                answer()
                work.questions.close()
                send(work, command)
                assertEquals(app.design(), (work.question as Prompt.InvoiceReview).source)
                send(work, "cancel")
                assertNull(work.reminderForHome())
                answer()
                work.suggestReminder()
                settled()
                assertEquals(app.design(), (work.question as Prompt.InvoiceReview).source)
                assertNull(work.reminderForHome())
                work.endConversation()
                assertTrue(work.submitCommand(command))
                assertNull(work.question)
            }
        }
    }

    @Test fun directSchedulesStillFailInPersonalAndChangedPreviewsCannotBeConfirmed() {
        AppStore(context, null).use { store ->
            val app = store.create(form)
            runBlocking {
                val work = workspace(store)
                settled()
                send(work, follow)
                store.edit(app.id, 1, form.copy(layout = "compact"))
                assertTrue(work.submitCommand("yes"))
                settled()
                assertNotNull(work.error)
                assertNull(work.reminderForHome())
                assertTrue(work.submitCommand("In 1 minute read my shopping list"))
                assertEquals("Scheduled reports are unavailable in Personal.", work.error)
                assertNull(work.reminderForHome())
            }
        }
    }
}
