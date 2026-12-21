package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class AppointmentAnswersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = localDefinition(BOOK_EXAMPLE)
    private val day = LocalDate.of(2028, 2, 29)
    private val now = day.atTime(10, 0, 59)

    private fun AppStore.book() = changeBook(
        create(definition), BookChange.Person(null, "Synthetic Client", "Synthetic Note"),
    )

    private fun AppStore.visit(app: SavedApp, person: Long, start: Int, date: LocalDate = day) =
        changeBook(app, BookChange.Slot(null, person, date, start, 45, "Synthetic Service", 1234))

    private fun AppStore.answer(
        app: SavedApp, measure: AppointmentMeasure, date: LocalDate = day, minute: Int? = null,
        clock: LocalDateTime = now,
    ): AppointmentAnswer = readAppointments(AppointmentPermit(AppointmentQuery(app.design(), measure, date, minute)), clock)

    @Test fun answersUseOnlyTheApprovedBookAndDayWithoutWriting() = AppStore(context, null).use { db ->
        val (created, person) = db.book()
        val (other, otherPerson) = db.book()
        val (completed, completedId) = db.visit(created, person, 540)
        val finished = db.changeBook(completed, BookChange.Finish(completedId, VisitStatus.COMPLETED)).first
        val booked = db.visit(finished, person, 600).first
        val (cancelled, cancelledId) = db.visit(booked, person, 660)
        val afterCancel = db.changeBook(cancelled, BookChange.Finish(cancelledId, VisitStatus.CANCELLED)).first
        val (missed, missedId) = db.visit(afterCancel, person, 720)
        val afterMissed = db.changeBook(missed, BookChange.Finish(missedId, VisitStatus.MISSED)).first
        val app = db.visit(afterMissed, person, 540, day.plusDays(1)).first
        val competing = db.visit(other, otherPerson, 615).first

        for (table in listOf("apps", "revisions", "bookings", "booking_profiles")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
                db.writableDatabase.execSQL(
                    """CREATE TRIGGER guard_${table}_$operation BEFORE $operation ON $table
                       BEGIN SELECT RAISE(ABORT, 'unexpected write'); END""",
                )
            }
        }
        assertEquals(3, db.answer(app, AppointmentMeasure.COUNT).count)
        val fees = db.answer(app, AppointmentMeasure.FEES)
        assertEquals(1, fees.count)
        assertEquals(1234L, fees.cents)
        assertEquals(600, db.answer(app, AppointmentMeasure.NEXT).next)
        assertNull(db.answer(app, AppointmentMeasure.NEXT, clock = day.atTime(10, 1)).next)
        val upcoming = AppointmentQuery(app.design(), AppointmentMeasure.NEXT, day, upcoming = true)
        val first = db.readAppointments(AppointmentPermit(upcoming), now)
        assertEquals(day, first.nextDay)
        assertEquals(600, first.next)
        val tomorrow = db.readAppointments(AppointmentPermit(upcoming), day.atTime(10, 1))
        assertEquals(day.plusDays(1), tomorrow.nextDay)
        assertEquals(540, tomorrow.next)
        assertEquals(540, db.answer(app, AppointmentMeasure.NEXT, day.plusDays(1)).next)
        assertEquals(1, db.answer(competing, AppointmentMeasure.COUNT).count)
        assertEquals(0L, db.answer(competing, AppointmentMeasure.FEES).cents)
        assertEquals(app, db.get(app.id))
        assertEquals(competing, db.get(competing.id))
    }

    @Test fun freeUsesDefaultDurationQuarterHoursAndHalfOpenIntervals() = AppStore(context, null).use { db ->
        val (created, person) = db.book()
        val booked = db.visit(created, person, 645).first
        val (both, cancelledId) = db.visit(booked, person, 690)
        val app = db.changeBook(both, BookChange.Finish(cancelledId, VisitStatus.CANCELLED)).first
        val (other, otherPerson) = db.book()
        db.visit(other, otherPerson, 600)

        val exact = day.atTime(10, 0)
        assertEquals(true, db.answer(app, AppointmentMeasure.FREE, minute = 600, clock = exact).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 600, clock = exact.plusNanos(1)).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 600, clock = now).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 615).free)
        assertEquals(true, db.answer(app, AppointmentMeasure.FREE, minute = 690).free)
        assertEquals(true, db.answer(app, AppointmentMeasure.FREE, minute = 1035).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 1050).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 585).free)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, minute = 525, clock = day.atStartOfDay()).free)

        val current = db.answer(app, AppointmentMeasure.FREE, clock = exact)
        assertEquals(600, current.next)
        assertEquals(true, current.free)
        assertEquals(690, db.answer(app, AppointmentMeasure.FREE, clock = exact.plusNanos(1)).next)
        assertEquals(690, db.answer(app, AppointmentMeasure.FREE, clock = now).next)
        assertEquals(690, db.answer(app, AppointmentMeasure.FREE, clock = day.atTime(10, 1)).next)
        val closed = db.answer(app, AppointmentMeasure.FREE, clock = day.atTime(17, 16))
        assertEquals(false, closed.free)
        assertNull(closed.next)
        assertEquals(false, db.answer(app, AppointmentMeasure.FREE, day.minusDays(1)).free)
    }

    @Test fun approvalsAreConsumedAndRejectInvalidStaleDeletedAndForeignDesigns() = AppStore(context, null).use { db ->
        val app = db.create(definition)
        val query = AppointmentQuery(app.design(), AppointmentMeasure.COUNT, day)
        val permit = AppointmentPermit(query)
        assertEquals(0, db.readAppointments(permit, now).count)
        assertThrows(IllegalArgumentException::class.java) { db.readAppointments(permit, now) }
        val revoked = AppointmentPermit(query).apply { revoke() }
        assertThrows(IllegalArgumentException::class.java) { db.readAppointments(revoked, now) }
        val other = db.create(definition)
        val counter = db.create(localDefinition("Make a counter"))
        val foreign = other.design().copy(definition = definition.copy(title = "Foreign Book"))
        val invalid = listOf(
            query.copy(source = foreign),
            query.copy(source = counter.design()),
            query.copy(minute = 600),
            query.copy(upcoming = true),
            query.copy(measure = AppointmentMeasure.FREE, minute = 601),
            query.copy(measure = AppointmentMeasure.FREE, minute = 1440),
            query.copy(measure = AppointmentMeasure.NEXT, day = day.minusDays(1)),
            query.copy(day = LocalDate.MIN),
        )
        for (request in invalid) {
            val invalidPermit = AppointmentPermit(request)
            assertThrows(IllegalArgumentException::class.java) { db.readAppointments(invalidPermit, now) }
            assertThrows(IllegalArgumentException::class.java) { invalidPermit.consume() }
        }
        val updated = db.edit(app.id, app.revision, localDefinition("Make it compact", definition))
        assertThrows(IllegalArgumentException::class.java) { db.readAppointments(AppointmentPermit(query), now) }
        db.deleteApp(updated)
        val deleted = query.copy(source = updated.design())
        assertThrows(IllegalArgumentException::class.java) { db.readAppointments(AppointmentPermit(deleted), now) }
        assertEquals(setOf(other.id, counter.id), db.designs().map { it.id }.toSet())
    }

    @Test fun publicCallsCannotBypassReview() = AppStore(context, null).use { db ->
        val app = db.create(definition)
        val registered = registerApp(app.id, app.revision, app.definition)
        assertTrue(registered.actions.isEmpty())
        val reads = registered.reviewedActions.filterNot { it.writes }
        assertEquals(setOf("appointment_count", "appointment_next", "appointment_availability", "appointment_fees"),
            reads.map { it.name }.toSet())
        for (action in reads) {
            val call = AppCall(app.id, app.revision, action.name, mapOf("day" to day.toString()))
            app.design().checkedReview(call, writes = false)
            assertThrows(IllegalArgumentException::class.java) { app.design().checkedReview(call, writes = true) }
            assertThrows(IllegalArgumentException::class.java) { db.invoke(call) }
            assertThrows(IllegalArgumentException::class.java) { db.act(call) }
            assertThrows(IllegalArgumentException::class.java) { app.design().checkedReview(call.copy(
                arguments = call.arguments + ("person" to "Synthetic Client")), writes = false) }
        }
        assertEquals(app, db.get(app.id))
    }
}
