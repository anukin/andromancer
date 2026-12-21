package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class BookingChangesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = localDefinition(BOOK_EXAMPLE)
    private val day = LocalDate.of(2028, 2, 29)
    private val now = day.atTime(9, 0)
    private val person = BookChange.Person(null, "Synthetic Client", "Private synthetic note")
    private val book = BookingRequest(BookingOperation.BOOK, person.name, "Synthetic service", day, 600, 1234)

    private fun AppStore.review(app: SavedApp, request: BookingRequest, clock: LocalDateTime = now) =
        reviewBooking(BookingLookupPermit(app.design(), request), clock)

    private fun AppStore.slot(
        app: SavedApp, profile: Long, start: Int, date: LocalDate = day, duration: Int = 45,
    ) = changeBook(app, BookChange.Slot(null, profile, date, start, duration, "Synthetic visit", 2499, true))

    @Test fun nameLookupUsesExplicitChoicesWithinOneBookAndNeverReadsNotes(): Unit = AppStore(context, null).use { db ->
        val (first, firstId) = db.changeBook(db.create(definition), person)
        val (both, secondId) = db.changeBook(first, person)
        val (_, foreignId) = db.changeBook(db.create(definition), person)

        val permit = BookingLookupPermit(both.design(), book)
        val review = db.reviewBooking(permit, now)
        assertEquals(listOf(firstId, secondId), review.choices.map { it.personId })
        assertTrue(review.choices.all { it.name == person.name && it.free })
        assertTrue(review.choices.all { it.toString().contains(person.name) })
        assertFalse(review.choices.toString().contains(person.note))
        assertEquals(0, db.get(first.id).bookCounts!!.visits)
        assertThrows(IllegalArgumentException::class.java) { db.reviewBooking(permit, now) }
        assertThrows(IllegalArgumentException::class.java) {
            review.confirm(review.choices.first().copy(personId = foreignId))
        }
        val selected = db.review(both, book)
        val confirmation = selected.confirm(selected.choices.last())
        val reference = db.confirmBooking(confirmation, now)
        val after = db.get(first.id)
        val visit = AppointmentStore(db, after).day(day, 0).visits.rows.single()
        assertEquals(secondId, visit.person.id)
        assertEquals(reference.visitId, visit.id)
        assertEquals(after.recordVersion, reference.version)
        assertEquals(BookCounts(2, 1), after.bookCounts)
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(confirmation, now) }
        assertThrows(IllegalArgumentException::class.java) { selected.confirm(selected.choices.first()) }
    }

    @Test fun movePreservesVisitDetailsAndCancellationPreservesHistory(): Unit = AppStore(context, null).use { db ->
        val (created, id) = db.changeBook(db.create(definition), person)
        val (first, visitId) = db.slot(created, id, 600, duration = 60)
        val (upcoming, _) = db.slot(first, id, 720)
        val yesterday = db.slot(upcoming, id, 600, day.minusDays(1)).first
        val (foreign, foreignId) = db.changeBook(db.create(definition), person)
        db.slot(foreign, foreignId, 540)

        val request = BookingRequest(BookingOperation.MOVE, name = person.name, day = day.plusDays(1))
        val review = db.review(yesterday, request)
        assertEquals(listOf(600, 720), review.choices.map { it.visit!!.start })
        val choice = review.choices.first()
        val original = choice.visit!!
        assertEquals(visitId, original.reference.visitId)
        assertEquals(person.name, original.name)
        assertEquals("Synthetic visit", original.service)
        assertEquals(2499L, original.cents)
        assertEquals(60, original.duration)
        assertTrue(original.remind)
        assertFalse(choice.toString().contains(person.note))
        assertEquals(600, choice.targetStart)
        val moved = db.confirmBooking(review.confirm(choice), now)
        val edited = db.get(first.id)
        val visit = AppointmentStore(db, edited).day(day.plusDays(1), 0).visits.rows.single()
        assertEquals(visitId, visit.id)
        assertEquals(original.start, visit.start)
        assertEquals(original.duration, visit.minutes)
        assertEquals(original.service, visit.service)
        assertEquals(original.cents, visit.cents)
        assertTrue(visit.remind)

        val cancel = db.review(edited, BookingRequest(BookingOperation.CANCEL, reference = moved))
        db.confirmBooking(cancel.confirm(cancel.choices.single()), now)
        val after = db.get(first.id)
        val cancelled = AppointmentStore(db, after).history(id, 0).rows.single { it.id == visitId }
        assertEquals(visit.copy(status = VisitStatus.CANCELLED), cancelled)
        assertEquals(true, AppointmentStore(db, after).available(day.plusDays(1)).free(600, 60))
        assertThrows(IllegalArgumentException::class.java) {
            db.review(after, BookingRequest(BookingOperation.CANCEL, reference = moved))
        }
    }

    @Test fun revokedStaleForeignAndElapsedApprovalsNeverMutate(): Unit = AppStore(context, null).use { db ->
        val (app, id) = db.changeBook(db.create(definition), person)
        val (booked, visitId) = db.slot(app, id, 600)
        val cancelRequest = BookingRequest(BookingOperation.CANCEL,
            reference = BookingReference(booked.design(), visitId, booked.recordVersion))
        val lookup = BookingLookupPermit(booked.design(), cancelRequest).apply { revoke() }
        assertThrows(IllegalArgumentException::class.java) { db.reviewBooking(lookup, now) }
        val other = db.create(definition)
        assertThrows(IllegalArgumentException::class.java) { db.review(other, cancelRequest) }
        val revokedReview = db.review(booked, cancelRequest).apply { revoke() }
        assertThrows(IllegalArgumentException::class.java) { revokedReview.confirm(revokedReview.choices.single()) }
        val revoked = db.review(booked, cancelRequest).let { it.confirm(it.choices.single()) }.apply { revoke() }
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(revoked, now) }
        val elapsed = db.review(booked, cancelRequest).let { it.confirm(it.choices.single()) }
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(elapsed, day.atTime(10, 0, 1)) }
        assertEquals(booked, db.get(app.id))
        val stale = db.review(booked, cancelRequest).let { it.confirm(it.choices.single()) }
        val changed = db.slot(booked, id, 720).first
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(stale, now) }
        assertEquals(changed, db.get(app.id))
        val revision = db.review(changed, book.copy(start = 645)).let { it.confirm(it.choices.single()) }
        val updated = db.edit(changed.id, changed.revision, localDefinition("Make it compact", definition))
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(revision, now) }
        val removed = db.review(updated, book.copy(start = 645)).let { it.confirm(it.choices.single()) }
        db.deleteApp(updated)
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(removed, now) }
    }

    @Test fun busyTargetsAreRejectedAndAVisitWriteFailureRollsBackItsNewProfile(): Unit = AppStore(context, null).use { db ->
        val (app, id) = db.changeBook(db.create(definition), person)
        val booked = db.slot(app, id, 600).first
        val newName = book.copy(name = "New Synthetic Client")
        val busy = db.review(booked, newName)
        assertFalse(busy.choices.single().free)
        val refused = busy.confirm(busy.choices.single())
        assertEquals(SLOT_BUSY, assertThrows(IllegalArgumentException::class.java) {
            db.confirmBooking(refused, now)
        }.message)
        assertEquals(booked, db.get(app.id))

        val pending = db.review(booked, newName.copy(start = 645))
        assertTrue(pending.choices.single().free)
        assertNull(pending.choices.single().personId)
        db.writableDatabase.execSQL(
            """CREATE TRIGGER block_visit BEFORE INSERT ON bookings
               BEGIN SELECT RAISE(ABORT,'synthetic failure'); END""",
        )
        val rejected = pending.confirm(pending.choices.single())
        assertThrows(IllegalStateException::class.java) { db.confirmBooking(rejected, now) }
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(rejected, now) }
        assertEquals(booked, db.get(app.id))
        assertTrue(AppointmentStore(db, booked).profiles("New Synthetic", 0).rows.isEmpty())
    }

    @Test fun oversizedLookupFailsWithoutReturningAPartialChoiceList(): Unit = AppStore(context, null).use { db ->
        val (created, profile) = db.changeBook(db.create(definition), person)
        var app = created
        repeat(21) { index -> app = db.slot(app, profile, 540 + index * 15, duration = 15).first }
        val cancel = BookingRequest(BookingOperation.CANCEL, name = person.name)
        val visits = BookingLookupPermit(app.design(), cancel)
        assertThrows(IllegalArgumentException::class.java) { db.reviewBooking(visits, now) }
        assertThrows(IllegalArgumentException::class.java) { db.reviewBooking(visits, now) }

        repeat(20) { app = db.changeBook(app, person).first }
        assertThrows(IllegalArgumentException::class.java) { db.review(app, book) }
        assertEquals(BookCounts(21, 21), db.get(app.id).bookCounts)
    }

    @Test fun registeredChangesCannotRunOutsideReview(): Unit = AppStore(context, null).use { db ->
        val original = db.create(definition)
        val design = original.design()
        val app = registerApp(design.id, design.revision, design.definition)
        val expected = mapOf(
            "book_appointment" to mapOf("name" to "Sarah", "service" to "Trim", "day" to day.toString(),
                "start" to "10:00", "cents" to "3000"),
            "move_appointment" to mapOf("name" to "Sarah", "day" to day.toString()),
            "cancel_appointment" to mapOf("name" to "Sarah"),
            "edit_appointment" to mapOf("name" to "Sarah", "cents" to "3550"),
        )
        assertEquals(expected.keys, app.reviewedActions.filter { it.writes }.map { it.name }.toSet())
        assertTrue(app.actions.isEmpty())
        for ((name, arguments) in expected) {
            val call = AppCall(design.id, design.revision, name, arguments)
            design.checkedReview(call, true)
            assertThrows(IllegalArgumentException::class.java) { design.checkedReview(call, false) }
            assertThrows(IllegalArgumentException::class.java) { db.invoke(call) }
            assertThrows(IllegalArgumentException::class.java) { db.act(call) }
        }
        for (request in listOf(book.copy(start = 610), book.copy(start = null), book.copy(cents = -1),
            book.copy(day = day.minusDays(1)), book.copy(name = " "), book.copy(day = LocalDate.MAX),
            BookingRequest(BookingOperation.CANCEL, name = person.name, day = day),
            BookingRequest(BookingOperation.MOVE, day = day), BookingRequest(BookingOperation.CANCEL),
            BookingRequest(BookingOperation.MOVE, name = person.name, day = day, service = "Other"),
            BookingRequest(BookingOperation.EDIT, name = person.name, cents = 500, service = "Other"),
            BookingRequest(BookingOperation.EDIT, name = person.name, cents = 500, start = 900),
            BookingRequest(BookingOperation.EDIT, name = person.name),
            BookingRequest(BookingOperation.CANCEL, name = person.name, reference = BookingReference(design, 1, 0)))) {
            assertThrows(IllegalArgumentException::class.java) { db.review(original, request) }
        }
        assertEquals(original, db.get(original.id))
    }

    @Test fun apostrophesAreLiteralAndAdjacentSlotsFollowTheSameRules(): Unit = AppStore(context, null).use { db ->
        val (app, id) = db.changeBook(db.create(definition), person.copy(name = "Jean O’Neil"))
        val (booked, row) = db.slot(app, id, 600)
        val exact = db.review(booked, book.copy(name = "jean o'neil", start = 645))
        assertEquals(id, exact.choices.single().personId)
        assertTrue(exact.choices.single().free)
        assertEquals("Jean O’Neil", exact.choices.single().name)
        val partial = BookingRequest(BookingOperation.CANCEL, name = "Jean")
        assertTrue(db.review(booked, partial).choices.isEmpty())
        assertTrue(db.review(booked, partial.copy(name = "%")).choices.isEmpty())
        val change = BookingRequest(BookingOperation.MOVE, name = "Jean O'Neil", day = day, start = 615)
        val same = db.review(booked, change.copy(start = null))
        assertTrue(same.choices.single().unchanged(same.request))
        assertThrows(IllegalArgumentException::class.java) {
            db.confirmBooking(same.confirm(same.choices.single()), now)
        }
        assertEquals(booked, db.get(app.id))
        val moving = db.review(booked, change)
        assertTrue(moving.choices.single().free)
        assertEquals(row, db.confirmBooking(moving.confirm(moving.choices.single()), now).visitId)
        val edited = db.get(app.id)
        val oldSlot = db.review(edited, book.copy(start = 645))
        assertFalse(oldSlot.choices.single().free)
        assertTrue(db.review(edited, book.copy(start = 660)).choices.single().free)
        assertEquals(BookCounts(1, 1), edited.bookCounts)
    }

    @Test fun correctionsChangeOneFieldAndNeverReopenACompletedVisit() = AppStore(context, null).use { db ->
        val (app, id) = db.changeBook(db.create(definition), person)
        val (booked, row) = db.slot(app, id, 600)
        val original = AppointmentStore(db, booked).day(day, 0).visits.rows.single()
        val update = BookingRequest(BookingOperation.EDIT, name = person.name, cents = 0)
        val correction = db.review(booked, update)
        val saved = db.confirmBooking(correction.confirm(correction.choices.single()), now)
        val first = db.get(app.id)
        assertEquals(original.copy(cents = 0), AppointmentStore(db, first).day(day, 0).visits.rows.single())
        val change = BookingRequest(BookingOperation.EDIT, reference = saved, service = "Cut and style")
        val details = db.review(first, change)
        val stale = db.review(first, change.copy(service = "Unrelated"))
        val reference = db.confirmBooking(details.confirm(details.choices.single()), now)
        assertEquals(row, reference.visitId)
        assertThrows(IllegalArgumentException::class.java) { db.confirmBooking(stale.confirm(stale.choices.single()), now) }
        val second = db.get(app.id)
        assertEquals(original.copy(cents = 0, service = "Cut and style"),
            AppointmentStore(db, second).day(day, 0).visits.rows.single())
        val complete = db.changeBook(second, BookChange.Finish(row, VisitStatus.COMPLETED)).first
        assertTrue(db.review(complete, update).choices.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { db.review(complete, change.copy(reference = reference)) }
        assertEquals(complete, db.get(app.id))
    }
}
