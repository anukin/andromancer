package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class CheckoutPricingStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = LocalDate.of(2099, 8, 3)
    private val name = "Synthetic Client"
    private val client = BookChange.Person(null, name, "Private synthetic note")

    private fun AppStore.newBook() = changeBook(create(localDefinition(BOOK_EXAMPLE)), client)

    private fun AppStore.addVisit(book: SavedApp, profile: Long, date: LocalDate, service: String = "Trim",
        status: VisitStatus = VisitStatus.BOOKED): Pair<SavedApp, Long> {
        val (booked, id) = changeBook(book, BookChange.Slot(null, profile, date, 600, 30, service, 3555))
        return if (status == VisitStatus.BOOKED) booked to id
        else changeBook(booked, BookChange.Finish(id, status)).first to id
    }

    private fun AppStore.reviewPricing(book: SavedApp, policy: CheckoutPricingPolicy?) =
        reviewCheckoutPricing(book.design(), checkoutPricing(book.design()), policy)

    @Test fun onlyCompletedMatchingVisitsOfTheSelectedProfileDiscountTheInvoice() {
        AppStore(context, null).use { db ->
            val (initial, profile) = db.newBook()
            val (withTwin, twin) = db.changeBook(initial, client.copy(note = "Second profile with the same name"))
            var book = withTwin
            repeat(4) { book = db.addVisit(book, profile, day.minusDays(it + 1L), status = VisitStatus.COMPLETED).first }
            book = db.addVisit(book, profile, day.minusDays(5), "Color", VisitStatus.COMPLETED).first
            book = db.addVisit(book, profile, day.minusDays(6), status = VisitStatus.CANCELLED).first
            book = db.addVisit(book, profile, day.minusDays(7), status = VisitStatus.MISSED).first
            book = db.addVisit(book, profile, day.minusDays(8)).first
            book = db.addVisit(book, twin, day.minusDays(9), status = VisitStatus.COMPLETED).first
            val (other, otherProfile) = db.newBook()
            val otherBook = db.addVisit(other, otherProfile, day, status = VisitStatus.COMPLETED).first
            val (withTarget, visitId) = db.addVisit(book, profile, day)
            val invoice = db.create(parseForm(PAYMENT_INVOICE))
            val policy = CheckoutPricingPolicy(5, 1000, "Trim")
            val settings = db.reviewPricing(withTarget, policy).save(db)
            assertEquals(policy, db.checkoutPricing(withTarget.design()).policy)
            assertNull(db.checkoutPricing(otherBook.design()).policy)
            assertEquals(withTarget, db.get(withTarget.id))

            val followUp = day.plusWeeks(4)
            val review = db.reviewCheckout(withTarget, visitId, invoice.design(), followUp)
            assertEquals(CheckoutPrice(settings, 4, 3555, 356), review.pricing)
            assertEquals("31.99", review.line["price"])
            assertEquals(name, review.line["customer"])
            assertFalse(review.line.values.contains(client.note))
            val finished = db.confirmCheckout(review)
            val appointments = AppointmentStore(db, finished)
            val completed = appointments.day(day, 0).visits.rows.single()
            assertEquals(VisitStatus.COMPLETED, completed.status)
            assertEquals(3555L, completed.cents)
            assertEquals(3555L * 3, appointments.report(YearMonth.from(day)).total.revenue)
            assertEquals(3555L * 4, appointments.report(YearMonth.from(day.minusDays(9))).total.revenue)
            val next = appointments.day(followUp, 0).visits.rows.single()
            assertEquals(3555L, next.cents)
            assertTrue(next.remind)
            assertEquals(review.line, db.recordPage(db.get(invoice.id)).rows.single().value)
            assertEquals(otherBook, db.get(otherBook.id))
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(review) }
            assertEquals(1, db.get(invoice.id).entryCount)
        }
    }

    @Test fun reviewIsReadOnlyAndRemovalAndReapprovalInvalidateEvenAnIdenticalQuote() {
        AppStore(context, null).use { db ->
            val (initial, profile) = db.newBook()
            val (book, visit) = db.addVisit(initial, profile, day)
            val invoice = db.create(parseForm(DATED_INVOICE))
            val policy = CheckoutPricingPolicy(1, 1000)
            val approval = db.reviewPricing(book, policy)
            val otherApproval = db.reviewPricing(book, policy.copy(basisPoints = 2000))
            val without = db.reviewCheckout(book, visit, invoice.design(), null)
            assertEquals(CheckoutPricingSettings(), db.checkoutPricing(book.design()))
            assertEquals("35.55", without.line["price"])
            approval.save(db)
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(without) }
            assertThrows(IllegalArgumentException::class.java) { approval.save(db) }
            assertThrows(IllegalArgumentException::class.java) { otherApproval.save(db) }

            val first = db.reviewCheckout(book, visit, invoice.design(), null)
            val removed = db.reviewPricing(book, null).save(db)
            assertNull(removed.policy)
            val whileOff = db.reviewCheckout(book, visit, invoice.design(), null)
            db.reviewPricing(book, policy).save(db)
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(first) }
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(whileOff) }
            val fresh = db.reviewCheckout(book, visit, invoice.design(), null)
            assertEquals(first.line, fresh.line)
            assertEquals(book, db.get(book.id))
            assertEquals(invoice, db.get(invoice.id))
            db.confirmCheckout(fresh)
            assertEquals(1, db.get(invoice.id).entryCount)
        }
    }

    @Test fun failedInvoiceWriteRollsBackTheVisitAndLeavesPricingAvailable() {
        AppStore(context, null).use { db ->
            val (initial, profile) = db.newBook()
            val (book, visit) = db.addVisit(initial, profile, day)
            val invoice = db.create(parseForm(DATED_INVOICE))
            val settings = db.reviewPricing(book, CheckoutPricingPolicy(1, 1000)).save(db)
            val review = db.reviewCheckout(book, visit, invoice.design(), day.plusWeeks(4))
            db.writableDatabase.execSQL("""CREATE TRIGGER synthetic_block_invoice BEFORE INSERT ON record_rows
                BEGIN SELECT RAISE(ABORT,'synthetic invoice failure'); END""")
            assertThrows(IllegalStateException::class.java) { db.confirmCheckout(review) }
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(review) }
            assertEquals(book, db.get(book.id))
            assertEquals(invoice, db.get(invoice.id))
            assertEquals(settings, db.checkoutPricing(book.design()))
            val reopened = db.reviewCheckout(book, visit, invoice.design(), null)
            assertEquals(VisitStatus.BOOKED, reopened.visit.status)
            assertEquals(review.pricing, reopened.pricing)
        }
    }

    @Test fun restoredBookHasItsOwnPricingAndRetainsStandardFeeHistory() {
        AppStore(context, null).use { db ->
            val (initial, profile) = db.newBook()
            val (book, _) = db.addVisit(initial, profile, day, status = VisitStatus.COMPLETED)
            val policy = CheckoutPricingPolicy(2, 1200)
            val original = db.reviewPricing(book, policy).save(db)
            db.restoreArchive(db.exportArchive())
            val copy = db.all().single { it.id != book.id }
            assertNull(db.checkoutPricing(copy.design()).policy)
            assertEquals(original, db.checkoutPricing(book.design()))
            assertEquals(3555L, AppointmentStore(db, copy).report(YearMonth.from(day)).total.revenue)
        }
    }
}
