package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZonedDateTime

class RoutineScheduleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val time = ZonedDateTime.parse("2028-02-28T17:58:03-08:00[America/Vancouver]")
    private val evening = RoutineTime(18 * 60)

    @Test fun restartAndCatchUpSkipMissedDaysOnlyAfterAReviewedRead() {
        val file = "routines-${System.nanoTime()}.db"
        val item = AppStore(context, file).use { db ->
            val source = db.create(localDefinition(BOOK_EXAMPLE)).design()
            val ledger = db.create(parseForm(PAYMENT_INVOICE)).design()
            val preview = planRoutine(evening, source, ledger, time)
            assertEquals(time.withHour(18).withMinute(0).withSecond(0).toInstant(), preview.next)
            assertThrows(IllegalArgumentException::class.java) { db.addRoutine(preview, time.plusMinutes(3)) }
            assertTrue(db.routines().isEmpty())
            val saved = db.addRoutine(preview, time)
            assertThrows(IllegalArgumentException::class.java) { db.addRoutine(preview, time) }
            assertFalse(saved.due(time.toInstant()))
            val early = db.runRoutine(saved, RoutinePermit(source, ledger, time.toLocalDate()), time.toInstant())
            assertFalse(early.advanced)
            assertEquals(saved, early.current)
            saved
        }
        AppStore(context, file).use { db ->
            assertEquals(listOf(item), db.routines())
            val now = time.plusDays(20)
            val date = now.toLocalDate()
            assertTrue(item.due(now.toInstant()))
            fun permit() = RoutinePermit(item.book, item.invoices, date)
            val revoked = permit().also { it.revoke() }
            assertThrows(IllegalArgumentException::class.java) { db.runRoutine(item, revoked, now.toInstant()) }
            assertEquals(item, db.routines().single())
            val one = permit()
            val result = db.runRoutine(item, one, now.toInstant())
            assertEquals(date.plusDays(1), result.answer.tomorrow)
            assertTrue(result.advanced)
            assertEquals(now.withHour(18).withMinute(0).withSecond(0).toInstant(), result.current.next)
            assertEquals(result.current, db.routines().single())
            assertThrows(IllegalArgumentException::class.java) { db.runRoutine(item, permit(), now.toInstant()) }
            assertThrows(IllegalArgumentException::class.java) { db.runRoutine(result.current, one, now.toInstant()) }
            assertThrows(IllegalArgumentException::class.java) { db.cancelRoutine(item) }
            db.cancelRoutine(result.current)
            assertTrue(db.routines().isEmpty())
            assertEquals(2, db.designs().size)
        }
    }

    @Test fun staleOrMissingSourcesDoNotAdvanceAPairedSchedule() {
        AppStore(context, null).use { db ->
            val book = db.create(localDefinition(BOOK_EXAMPLE))
            val ledger = db.create(parseForm(PAYMENT_INVOICE))
            val other = db.create(ledger.definition)
            val scheduled = db.addRoutine(planRoutine(evening, book.design(), ledger.design(), time), time)
            val permit = RoutinePermit(book.design(), other.design(), time.toLocalDate())
            assertThrows(IllegalArgumentException::class.java) { db.runRoutine(scheduled, permit, scheduled.next) }
            assertThrows(IllegalArgumentException::class.java) { permit.consume() }
            db.edit(ledger.id, 1, ledger.definition.copy(layout = "compact"))
            assertFalse(scheduled.current(db.designs()))
            assertThrows(IllegalArgumentException::class.java) {
                db.runRoutine(scheduled, RoutinePermit(book.design(), ledger.design(), time.toLocalDate()), scheduled.next)
            }
            assertEquals(listOf(scheduled), db.routines())
            db.deleteApp(book)
            assertTrue(db.routines().isEmpty())
            assertEquals(other, db.get(other.id))
        }
    }

    @Test fun weeklyTimesAtTheBoundaryAdvanceExactlyOnceAndAppRemovalNeedsAFreshReview() {
        AppStore(context, null).use { db ->
            val invoice = db.create(parseForm(PAYMENT_INVOICE))
            val removal = AppDeletion(db, PreferenceMemory(context), InvoiceReminders(context), null,
                { error("Unexpected timer") }, { error("Unexpected shortcut") })
            val stale = removal.review(invoice)
            val day = RoutineTime(18 * 60, DayOfWeek.MONDAY)
            val item = db.addRoutine(planRoutine(day, null, invoice.design(), time), time)
            val run = db.runRoutine(item, RoutinePermit(null, invoice.design(), time.toLocalDate()), item.next)
            assertTrue(run.advanced)
            assertEquals(item.next.atZone(time.zone).plusWeeks(1).toInstant(), run.current.next)
            assertThrows(IllegalArgumentException::class.java) { removal.confirm(stale) }
            val ready = removal.review(invoice)
            assertTrue(ready.related().any { it.contains("Routine") && it.contains("Unpaid invoices") })
            assertEquals(DeletedApp(invoice.id, emptyList()), removal.confirm(ready))
            assertTrue(db.routines().isEmpty())
        }
    }
    @Test fun routingIsLimitedToExplicitSourcesAndTwelveDistinctTimes() {
        AppStore(context, null).use { db ->
            val ledger = db.create(parseForm(PAYMENT_INVOICE)).design()
            val book = db.create(localDefinition(BOOK_EXAMPLE)).design()
            fun add(n: Int) = db.addRoutine(planRoutine(RoutineTime(n), book, null, time), time)
            assertThrows(IllegalArgumentException::class.java) { planRoutine(evening, ledger, null, time) }
            assertThrows(IllegalArgumentException::class.java) { planRoutine(evening, null, book, time) }
            assertThrows(IllegalArgumentException::class.java) { planRoutine(evening, null, null, time) }
            repeat(12) { add(it) }
            assertThrows(IllegalArgumentException::class.java) { add(12) }
            val current = db.routines()
            assertEquals((0..11).toList(), current.map { it.time.minute })
            db.deleteApp(db.get(ledger.id))
            assertEquals(current, db.routines())
        }
    }
}
