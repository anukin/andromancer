package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CheckoutFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun typedAndTouchReviewsNeverShareApprovalOrNotes() {
        AppStore(context, null).use { db ->
            val invoice = db.create(parseForm(DATED_INVOICE))
            val other = db.create(parseForm(DATED_INVOICE))
            val (profile, id) = db.changeBook(db.create(localDefinition(BOOK_EXAMPLE)),
                BookChange.Person(null, "Tess Grove", "Synthetic private note"))
            val day = LocalDate.now().plusDays(1)
            val (book, key) = db.changeBook(profile, BookChange.Slot(null, id, day, 660, 30, "Trim", 2001))
            val visit = AppointmentStore(db, book).day(day, 0).visits.rows.single()
            val before = db.all()
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                suspend fun settled() {
                    val jobs = coroutineContext.job.children.toList()
                    withTimeout(5_000) { jobs.joinAll() }
                }
                settled()
                assertTrue(work.submitCommand("Check out Tess Grove"))
                val first = work.tool as CheckoutTool
                first.review(work, invoice.design(), null)
                assertNull(first.draft)
                first.lookup(work, book.design())
                settled()
                first.review(work, invoice.design(), null)
                settled()
                val revoked = requireNotNull(first.draft)
                assertEquals("", revoked.visit.person.note)
                assertEquals("Tess Grove", revoked.line["customer"])
                work.endConversation()
                work.saveCheckout(first, revoked)
                assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(revoked) }
                assertEquals(before, db.all())

                work.open(book.design())
                settled()
                val touch = CheckoutTool.fromBook(work.current!!, visit)
                work.showTool(touch)
                touch.review(work, other.design(), day.plusWeeks(4))
                settled()
                val valid = requireNotNull(touch.draft)
                work.saveCheckout(touch, revoked)
                assertSame(valid, touch.draft)
                assertEquals(before, db.all())
                work.saveCheckout(touch, valid)
                work.saveCheckout(touch, valid)
                settled()
                assertEquals(1, db.get(other.id).entryCount)
                assertEquals(invoice, db.get(invoice.id))
                assertEquals(db.get(book.id), work.current)
                assertEquals(2001L, AppointmentStore(db, work.current!!).report(java.time.YearMonth.from(day)).total.revenue)
                assertEquals(key, valid.visit.id)
            }
        }
    }
}
