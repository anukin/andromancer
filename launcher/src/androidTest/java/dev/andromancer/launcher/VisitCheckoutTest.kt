package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class VisitCheckoutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = localDefinition(BOOK_EXAMPLE)
    private val person = BookChange.Person(null, "Synthetic Client", "Private synthetic note")
    private val day = LocalDate.of(2099, 8, 3)
    private val followUp = day.plusWeeks(3)

    private fun AppStore.booking(): Pair<SavedApp, Long> {
        val (book, profile) = changeBook(create(definition), person)
        return changeBook(book, BookChange.Slot(null, profile, day, 600, 60, "Synthetic haircut", 3550))
    }

    @Test fun checkoutCompletesOneVisitPostsOneExactLineAndCreatesOneReminder() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val invoice = db.create(parseForm(PAYMENT_INVOICE))
            val unrelated = db.create(parseForm(PAYMENT_INVOICE))
            assertTrue(invoice.design().acceptsVisitInvoice())
            val original = AppointmentStore(db, book).day(day, 0).visits.rows.single()

            val draft = db.reviewCheckout(book, id, invoice.design(), followUp)
            val expected = mapOf(
                "customer" to person.name, "job" to original.service, "date" to day.toString(),
                "quantity" to "1.00", "price" to "35.50", "payment_status" to "Unknown",
            )
            assertEquals(expected, draft.line)
            assertEquals(original.copy(person = original.person.copy(note = "")), draft.visit)
            assertEquals(person.name, draft.visit.person.name)
            assertEquals(original.service, draft.line["job"])
            assertFalse(draft.line.values.contains(person.note))
            assertEquals(book, db.get(book.id))
            assertEquals(invoice, db.get(invoice.id))

            val result = db.confirmCheckout(draft)
            assertEquals(result, db.get(book.id))
            val reader = AppointmentStore(db, result)
            assertEquals(original.copy(status = VisitStatus.COMPLETED), reader.day(day, 0).visits.rows.single())
            val next = reader.day(followUp, 0).visits.rows.single()
            assertNotEquals(id, next.id)
            assertEquals(original.copy(id = next.id, day = followUp, remind = true), next)
            assertEquals(VisitReminder(followUp, original.start), reader.reminder(followUp.atStartOfDay()))
            val posted = db.get(invoice.id)
            assertEquals(1, posted.entryCount)
            assertEquals(expected, db.recordPage(posted).rows.single().value)
            assertEquals(unrelated, db.get(unrelated.id))

            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(draft) }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewCheckout(result, id, unrelated.design(), null)
            }
            assertEquals(posted, db.get(invoice.id))
            assertEquals(unrelated, db.get(unrelated.id))
        }
    }

    @Test fun checkoutWithoutFollowUpAndPlainCompleteRemainIndependent() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val invoice = db.create(parseForm(DATED_INVOICE))
            val draft = db.reviewCheckout(book, id, invoice.design(), null)
            assertNull(draft.followUp)
            val result = db.confirmCheckout(draft)
            assertEquals(BookCounts(1, 1), result.bookCounts)
            assertNull(AppointmentStore(db, result).reminder(day.atStartOfDay()))
            val posted = db.get(invoice.id)
            assertEquals(1, posted.entryCount)

            val (other, otherId) = db.booking()
            val completed = db.changeBook(other, BookChange.Finish(otherId, VisitStatus.COMPLETED)).first
            assertEquals(VisitStatus.COMPLETED, AppointmentStore(db, completed).day(day, 0).visits.rows.single().status)
            assertEquals(posted, db.get(invoice.id))
        }
    }

    @Test fun invalidDestinationsForeignVisitsAndInvalidFollowUpsAreRefused() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val (other, foreignId) = db.booking()
            val invoice = db.create(parseForm(DATED_INVOICE))
            val nonInvoice = db.create(localDefinition("Make a lap counter"))
            val undated = db.create(parseForm(DATED_INVOICE.replace("date:date,", "")))
            assertFalse(undated.design().acceptsVisitInvoice())
            for (destination in listOf(book.design(), nonInvoice.design(), undated.design(),
                invoice.design().copy(definition = invoice.definition.copy(title = "Foreign invoice")))) {
                assertThrows(IllegalArgumentException::class.java) {
                    db.reviewCheckout(book, id, destination, null)
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewCheckout(book, foreignId, invoice.design(), null)
            }
            for (invalid in listOf(day.minusDays(1), day, LocalDate.MAX)) {
                assertThrows(IllegalArgumentException::class.java) {
                    db.reviewCheckout(book, id, invoice.design(), invalid)
                }
            }
            assertEquals(book, db.get(book.id))
            assertEquals(other, db.get(other.id))
            assertEquals(invoice, db.get(invoice.id))
        }
    }

    @Test fun revokedDraftsAndChangedRecordsOrDesignsCannotBeReused() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val invoice = db.create(parseForm(DATED_INVOICE))
            val revoked = db.reviewCheckout(book, id, invoice.design(), null).apply { revoke() }
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(revoked) }
            val staleInvoice = db.reviewCheckout(book, id, invoice.design(), null)
            val newInvoice = db.act(AppCall(invoice.id, invoice.revision, "insert", staleInvoice.line))
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(staleInvoice) }
            val staleBook = db.reviewCheckout(book, id, invoice.design(), null)
            val (changedBook, _) = db.changeBook(book, person.copy(name = "Another synthetic client"))
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(staleBook) }
            val staleDesign = db.reviewCheckout(changedBook, id, invoice.design(), null)
            val updated = db.edit(invoice.id, invoice.revision, invoice.definition.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(staleDesign) }
            assertEquals(changedBook, db.get(book.id))
            assertEquals(newInvoice.entryCount, updated.entryCount)
            assertEquals(updated, db.get(invoice.id))
        }
    }

    @Test fun failureOfTheFollowUpWriteRollsBackCompletionInvoiceAndBothVersions() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val invoice = db.create(parseForm(DATED_INVOICE))
            val draft = db.reviewCheckout(book, id, invoice.design(), followUp)
            db.writableDatabase.execSQL(
                """CREATE TRIGGER block_checkout_followup BEFORE INSERT ON bookings
                   BEGIN SELECT RAISE(ABORT,'synthetic follow-up failure'); END""",
            )
            assertThrows(IllegalStateException::class.java) { db.confirmCheckout(draft) }
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(draft) }
            assertEquals(book, db.get(book.id))
            assertEquals(invoice, db.get(invoice.id))
            val reader = AppointmentStore(db, book)
            assertEquals(VisitStatus.BOOKED, reader.day(day, 0).visits.rows.single().status)
            assertTrue(reader.day(followUp, 0).visits.rows.isEmpty())
        }
    }

    @Test fun aConflictingFollowUpCannotCompleteTheVisitOrPostAnInvoice() {
        AppStore(context, null).use { db ->
            val (book, id) = db.booking()
            val invoice = db.create(parseForm(DATED_INVOICE))
            val draft = db.reviewCheckout(book, id, invoice.design(), followUp)
            val profile = draft.visit.person.id
            val occupied = db.changeBook(book,
                BookChange.Slot(null, profile, followUp, 645, 30, "Synthetic overlap", 0)).first
            assertThrows(IllegalArgumentException::class.java) { db.confirmCheckout(draft) }
            assertEquals(SLOT_BUSY, assertThrows(IllegalArgumentException::class.java) {
                db.reviewCheckout(occupied, id, invoice.design(), followUp)
            }.message)
            assertEquals(occupied, db.get(book.id))
            assertEquals(invoice, db.get(invoice.id))
        }
    }
}
