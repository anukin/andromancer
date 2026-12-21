package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class RoutineAnswersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = LocalDate.of(2027, 4, 4)
    private val bookDefinition = localDefinition(BOOK_EXAMPLE)
    private val invoiceDefinition = parseForm(
        "Invoice|log|customer:text,status:text,invoice_date:date,quantity:decimal,unit_price:decimal|product(quantity,unit_price)|pdf(customer)")
    private val badInvoice = localDefinition("Make an expense tracker")

    private fun AppStore.addInvoice(app: SavedApp, status: String, price: String): SavedApp = act(AppCall(
        app.id, app.revision, "insert", mapOf("customer" to "Synthetic Customer", "status" to status,
            "invoice_date" to today.toString(), "quantity" to "1", "unit_price" to price)))

    @Test fun aggregatesBothApprovedSourcesAndExcludesCancelledVisitsAndPaidInvoices(): Unit =
        AppStore(context, null).use { db ->
            var book = db.create(bookDefinition)
            val (withPerson, person) = db.changeBook(book, BookChange.Person(null, "Synthetic Client", "Synthetic Note"))
            book = withPerson
            val (withVisit, cancelledId) = db.changeBook(book,
                BookChange.Slot(null, person, today.plusDays(1), 600, 30, "Synthetic Service", 2500))
            book = withVisit
            book = db.changeBook(book, BookChange.Finish(cancelledId, VisitStatus.CANCELLED)).first
            val (active, _) = db.changeBook(book,
                BookChange.Slot(null, person, today.plusDays(1), 630, 30, "Synthetic Service", 3500))
            var invoice = db.create(invoiceDefinition)
            invoice = db.addInvoice(invoice, "paid", "99.00")
            invoice = db.addInvoice(invoice, "unpaid", "35.50")

            assertTrue(invoice.design().acceptsUnpaidReview())
            val result = db.readRoutine(RoutinePermit(active.design(), invoice.design(), today), today.atTime(23, 59))
            assertEquals(today.plusDays(1), result.tomorrow)
            assertEquals(1L, result.visits)
            assertEquals(1L, result.unpaidCount)
            assertEquals("35.50", result.amount)
        }

    @Test fun supportsOneSourceAndReturnsExplicitZeroForEmptyAggregates(): Unit = AppStore(context, null).use { db ->
        val book = db.create(bookDefinition)
        val onlyVisits = db.readRoutine(RoutinePermit(book.design(), null, today), today.atTime(9, 0))
        assertEquals(0L, onlyVisits.visits)
        assertNull(onlyVisits.unpaidCount)
        assertNull(onlyVisits.amount)

        val invoice = db.create(invoiceDefinition)
        val onlyInvoices = db.readRoutine(RoutinePermit(null, invoice.design(), today), today.atTime(9, 0))
        assertNull(onlyInvoices.visits)
        assertEquals(0L, onlyInvoices.unpaidCount)
        assertEquals("0.00", onlyInvoices.amount)
    }

    @Test fun rejectsUnsupportedSourcesAndNoSourceBeforeReturningAnything(): Unit = AppStore(context, null).use { db ->
        val bad = db.create(badInvoice)
        assertFalse(bad.design().acceptsUnpaidReview())
        assertThrows(IllegalArgumentException::class.java) {
            db.readRoutine(RoutinePermit(null, bad.design(), today), today.atTime(9, 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            db.readRoutine(RoutinePermit(null, null, today), today.atTime(9, 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            db.readRoutine(RoutinePermit(bad.design(), null, today), today.atTime(9, 0))
        }
    }

    @Test fun staleRevokedReusedAndMidnightPermitsFailClosed(): Unit = AppStore(context, null).use { db ->
        val original = db.create(bookDefinition)
        val stale = RoutinePermit(original.design(), null, today)
        db.edit(original.id, original.revision, localDefinition("Make it compact", bookDefinition))
        assertThrows(IllegalArgumentException::class.java) { db.readRoutine(stale, today.atTime(10, 0)) }
        assertThrows(IllegalArgumentException::class.java) { stale.consume() }

        val current = db.get(original.id)
        val revoked = RoutinePermit(current.design(), null, today).apply { revoke() }
        assertThrows(IllegalArgumentException::class.java) { db.readRoutine(revoked, today.atTime(10, 0)) }
        val consumed = RoutinePermit(current.design(), null, today)
        db.readRoutine(consumed, today.atTime(10, 0))
        assertThrows(IllegalArgumentException::class.java) { db.readRoutine(consumed, today.atTime(10, 0)) }

        val crossing = RoutinePermit(current.design(), null, today)
        assertThrows(IllegalArgumentException::class.java) {
            db.readRoutine(crossing, LocalDateTime.of(2027, 4, 5, 0, 0))
        }
        assertThrows(IllegalArgumentException::class.java) { crossing.consume() }

        val invoice = db.create(invoiceDefinition)
        val staleInvoice = invoice.design()
        db.edit(invoice.id, invoice.revision, localDefinition("Make it compact", invoiceDefinition))
        assertThrows(IllegalArgumentException::class.java) {
            db.readRoutine(RoutinePermit(current.design(), staleInvoice, today), today.atTime(10, 0))
        }
    }
}
