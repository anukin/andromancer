package dev.andromancer.launcher

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BookingCommandFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = localDefinition(BOOK_EXAMPLE).copy(title = "Willow Studio")
    private val time = TestTimeSource()
    private val clock = Clock.fixed(Instant.parse("2028-02-28T08:30:00Z"), ZoneOffset.UTC)
    private val today = LocalDate.now(clock)
    private val order = "Book a haircut for Sarah at 3 pm for 35.50 in Willow Studio"

    private class Widget : AppointmentWidgets {
        var updates = 0
        var fail = false
        override fun launch(intent: Intent) = null
        override fun open(context: Context, store: AppStore, launch: WidgetLaunch): SavedApp = error("Unexpected open")
        override fun refresh(context: Context): Boolean {
            updates++
            if (fail) throw IllegalStateException("Synthetic publication failure")
            return true
        }
        @Composable
        override fun Review(activity: ComponentActivity, work: Workspace, source: SavedDesign, close: () -> Unit) = Unit
    }

    private suspend fun CoroutineScope.settle() {
        val requests = coroutineContext.job.children.toList()
        withTimeout(5_000) { requests.joinAll() }
    }

    private suspend fun CoroutineScope.workspace(db: AppStore, widget: Widget = Widget()): Workspace {
        val work = Workspace(db, this, PreferenceMemory(context), null, context, clock = clock,
            followUpTime = time, widgets = widget) { _, _ -> error("Unexpected model call") }
        work.phone = PhoneModel.QWEN3
        settle()
        return work
    }

    private suspend fun CoroutineScope.send(work: Workspace, message: String): BookingStep.Access {
        assertTrue(work.submitCommand(message))
        settle()
        assertNull(work.questions.issue)
        assertTrue(work.questions.localOnly)
        return work.questions.step as BookingStep.Access
    }

    private suspend fun CoroutineScope.inspect(q: RecordQuestions, access: BookingStep.Access): BookingStep.Preview {
        q.allowOnce(access)
        q.allowOnce(access)
        settle()
        assertNull(q.issue)
        return q.step as BookingStep.Preview
    }

    private suspend fun CoroutineScope.save(q: RecordQuestions, preview: BookingStep.Preview): BookingResult {
        val choice = requireNotNull(preview.selected)
        q.confirm(preview, choice.copy())
        assertSame(preview, q.step)
        q.confirm(preview, choice)
        q.confirm(preview, choice)
        settle()
        assertNull(q.issue)
        return q.step as BookingResult
    }

    @Test fun bookMoveAndCancelUseTheSameVisitAndRefreshOnlyAfterEachCommit() {
        AppStore(context, null).use { db ->
            val source = db.create(definition)
            val widget = Widget()
            runBlocking {
                val work = workspace(db, widget)
                val q = work.questions
                val access = send(work, order)
                assertEquals(source.design(), access.selected)
                val preview = inspect(q, access)
                assertNull(preview.selected?.personId)
                assertEquals(3550L, preview.review.request.cents)
                assertTrue(work.submitCommand("yes"))
                assertSame(preview, q.step)
                assertEquals(source, db.get(source.id))
                assertEquals(0, widget.updates)
                val booked = save(q, preview)
                val first = db.get(source.id)
                assertEquals(BookCounts(1, 1), first.bookCounts)
                val visit = AppointmentStore(db, first).day(today, 0).visits.rows.single()
                assertEquals("Sarah", visit.person.name)
                assertEquals("haircut", visit.service)
                assertEquals(3550L, visit.cents)
                assertEquals(900, visit.start)
                assertEquals(45, visit.minutes)
                assertEquals(visit.id, booked.receipt.result.visitId)
                assertEquals(1, widget.updates)
                q.close()
                val moving = send(work, "Move her appointment to Thursday")
                assertEquals(booked.receipt.result, moving.request.reference)
                assertNull(moving.request.name)
                assertEquals(first, db.get(source.id))
                val edit = inspect(q, moving)
                assertEquals(900, edit.selected?.targetStart)
                assertEquals(first, db.get(source.id))
                widget.fail = true
                val moved = save(q, edit)
                assertFalse(moved.receipt.widgetCurrent)
                assertEquals(2, widget.updates)
                val after = db.get(source.id)
                val thursday = today.plusDays(3)
                val rescheduled = AppointmentStore(db, after).day(thursday, 0).visits.rows.single()
                assertEquals(visit.copy(day = thursday), rescheduled)
                assertTrue(AppointmentStore(db, after).day(today, 0).visits.rows.isEmpty())
                q.askAnother(moved)
                q.edit("Cancel it")
                q.propose()
                settle()
                val cancellation = inspect(q, q.step as BookingStep.Access)
                assertEquals(moved.receipt.result, cancellation.selected?.visit?.reference)
                assertEquals(after, db.get(source.id))
                widget.fail = false
                val cancelled = save(q, cancellation)
                assertNull(cancelled.followUp)
                assertTrue(cancelled.receipt.widgetCurrent)
                assertEquals(3, widget.updates)
                val end = db.get(source.id)
                assertEquals(BookCounts(1, 1), end.bookCounts)
                assertEquals(rescheduled.copy(status = VisitStatus.CANCELLED),
                    AppointmentStore(db, end).history(visit.person.id, 0).rows.single())
                assertTrue(AppointmentStore(db, end).available(thursday).free(900, 45))
                q.close()
                assertNull(work.recentQuestion)
                assertTrue(work.submitCommand("Cancel it"))
                settle()
                assertEquals(NO_BOOKING_REFERENCE, q.issue)
                assertEquals(end, db.get(source.id))
                work.endConversation()
            }
        }
    }

    @Test fun duplicateClientsAndBooksNeedFreshExplicitSelection() {
        AppStore(context, null).use { db ->
            val other = db.create(definition)
            val (one, first) = db.changeBook(db.create(definition), BookChange.Person(null, "Sarah", "One note"))
            val (both, second) = db.changeBook(one, BookChange.Person(null, "SARAH", "Another note"))
            runBlocking {
                val work = workspace(db)
                val q = work.questions
                val books = send(work, order)
                assertNull(books.selected)
                q.allowOnce(books)
                q.select(books, both.design())
                assertSame(books, q.step)
                q.select(books, books.options.single { it.id == both.id })
                q.allowOnce(books)
                val preview = inspect(q, q.step as BookingStep.Access)
                assertNull(preview.selected)
                assertEquals(listOf(first, second), preview.review.choices.map { it.personId })
                val choice = preview.review.choices.last()
                q.confirm(preview, choice)
                assertSame(preview, q.step)
                q.select(preview, choice)
                q.confirm(preview, choice)
                assertEquals(both, db.get(both.id))
                val selected = q.step as BookingStep.Preview
                assertSame(choice, selected.selected)
                save(q, selected)
                val updated = db.get(both.id)
                assertEquals(BookCounts(2, 1), updated.bookCounts)
                assertEquals(second, AppointmentStore(db, updated).day(today, 0).visits.rows.single().person.id)
                assertEquals(other, db.get(other.id))
                work.endConversation()
            }
        }
    }

    @Test fun editUsesItsOwnPermissionAndOnlyOneExplicitVisit() {
        AppStore(context, null).use { db ->
            val (source, id) = db.changeBook(db.create(definition), BookChange.Person(null, "Sarah", "Private"))
            val (morning, first) = db.changeBook(source,
                BookChange.Slot(null, id, today, 600, 30, "Haircut", 2500, true))
            val (both, second) = db.changeBook(morning,
                BookChange.Slot(null, id, today, 900, 60, "Style", 3000))
            val widget = Widget()
            runBlocking {
                val work = workspace(db, widget)
                val q = work.questions
                val access = send(work, "Change Sarah's appointment fee to 35.50")
                val options = inspect(q, access)
                assertNull(options.selected)
                assertEquals(listOf(first, second), options.review.choices.map { it.visit?.reference?.visitId })
                val candidate = options.review.choices.first()
                q.select(options, candidate)
                assertEquals(both, db.get(source.id))
                val fee = save(q, q.step as BookingStep.Preview)
                assertEquals(first, fee.receipt.result.visitId)
                assertEquals(1, widget.updates)
                q.close()
                val edit = inspect(q, send(work, "Change its service to Cut and style"))
                assertEquals(3550L, edit.selected?.visit?.cents)
                val service = save(q, edit)
                assertEquals(first, service.receipt.result.visitId)
                assertEquals(2, widget.updates)
                q.close()
                val current = db.get(source.id)
                val noChange = inspect(q, send(work, "Move it to today at 10 am"))
                val selection = requireNotNull(noChange.selected)
                assertTrue(selection.unchanged(noChange.review.request))
                q.confirm(noChange, selection)
                assertSame(noChange, q.step)
                assertEquals(2, widget.updates)
                assertEquals(current, db.get(source.id))
                val visits = AppointmentStore(db, current).day(today, 0).visits.rows
                assertEquals(listOf("Cut and style", "Style"), visits.map { it.service })
                assertEquals(listOf(3550L, 3000L), visits.map { it.cents })
                assertEquals(listOf(true, false), visits.map { it.remind })
                assertEquals(listOf(600, 900), visits.map { it.start })
                work.endConversation()
            }
        }
    }

    @Test fun rejectionPauseAndInterveningEditsNeverReuseAReview() {
        AppStore(context, null).use { db ->
            val before = db.create(definition)
            val widget = Widget()
            runBlocking {
                val work = workspace(db, widget)
                val q = work.questions
                val first = inspect(q, send(work, order))
                val denied = requireNotNull(first.selected)
                q.revise()
                q.confirm(first, denied)
                assertThrows(IllegalArgumentException::class.java) { first.review.confirm(denied) }
                assertEquals(before, db.get(before.id))
                work.endConversation()
                val paused = inspect(q, send(work, order))
                work.endConversation()
                q.confirm(paused, requireNotNull(paused.selected))
                assertNull(q.step)
                assertEquals(before, db.get(before.id))
                val competing = inspect(q, send(work, order))
                val (person, id) = db.changeBook(before, BookChange.Person(null, "Jordan", ""))
                val modified = db.changeBook(person, BookChange.Slot(null, id, today, 900, 60, "Trim", 500)).first
                q.confirm(competing, requireNotNull(competing.selected))
                settle()
                assertEquals(BOOK_CHANGED, q.issue)
                work.endConversation()
                val busy = inspect(q, send(work, order))
                val choice = requireNotNull(busy.selected)
                assertFalse(choice.free)
                q.confirm(busy, choice)
                assertSame(busy, q.step)
                assertEquals(0, widget.updates)
                assertEquals(modified, db.get(before.id))
                work.endConversation()
            }
        }
    }

    @Test fun expiryAndUnrelatedChangesInvalidateEvenAnExplicitlyReviewedReference() {
        AppStore(context, null).use { db ->
            val source = db.create(definition)
            runBlocking {
                val work = workspace(db)
                val q = work.questions
                save(q, inspect(q, send(work, order)))
                val saved = db.get(source.id)
                q.close()
                val edit = inspect(q, send(work, "Move it to next Thursday"))
                time += 5.minutes
                q.confirm(edit, requireNotNull(edit.selected))
                assertSame(QuestionStep.Entry, q.step)
                assertEquals(NO_BOOKING_REFERENCE, q.issue)
                assertEquals(saved, db.get(source.id))
                work.endConversation()
                save(q, inspect(q, send(work, "Move Sarah’s appointment to Thursday")))
                q.close()
                val changed = db.changeBook(db.get(source.id), BookChange.Person(null, "Alex", "")).first
                val access = send(work, "Cancel it")
                q.allowOnce(access)
                settle()
                assertEquals(BOOK_CHANGED, q.issue)
                assertSame(QuestionStep.Entry, q.step)
                assertEquals(changed, db.get(source.id))
                work.endConversation()
            }
        }
    }
}
