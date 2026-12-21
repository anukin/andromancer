package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AppointmentStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun store() = AppStore(context, null)
    private val design = localDefinition(BOOK_EXAMPLE)
    private val day = LocalDate.of(2028, 2, 29)
    private val newPerson = BookChange.Person(null, "Alex Example", "Prefers late visits")
    private fun slot(id: Long, start: Int, duration: Int = 45, cents: Long = 2499, remind: Boolean = false) =
        BookChange.Slot(null, id, day, start, duration, "Cut", cents, remind)

    @Test fun profileRenamesFollowTheLinkAcrossPagesAndDesignRestores() = store().use { db ->
        val (app, profile) = db.changeBook(db.create(design), newPerson)
        val (booked, visit) = db.changeBook(app, slot(profile, 600))
        val (updated, _) = db.changeBook(booked, BookChange.Person(profile, "Avery Example", "Synthetic"))
        val compact = db.edit(app.id, 1, localDefinition("Make it compact", design))
        val restored = db.restore(app.id, 2, 1)
        assertEquals(3, restored.revision)
        for (stale in listOf(app, booked, updated, compact)) {
            assertThrows(IllegalArgumentException::class.java) { AppointmentStore(db, stale).day(day, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.changeBook(stale, slot(profile, 900)) }
        }
        val reader = AppointmentStore(db, db.get(app.id))
        val after = reader.day(day, 0).visits.rows.single()
        assertEquals(visit, after.id)
        assertEquals(Profile(profile, "Avery Example", "Synthetic"), after.person)
        assertEquals(after, reader.history(profile, 0).rows.single())
        assertEquals(listOf(after.person), reader.profiles("AVERY", 0).rows)
        assertTrue(reader.profiles("Alex", 0).rows.isEmpty())
        assertEquals(BookCounts(1, 1), restored.bookCounts)
    }

    @Test fun editsNeverOverwriteAnotherBookingAndCancellationReleasesOnlyItsOwnTime() = store().use { db ->
        val (first, who) = db.changeBook(db.create(design), newPerson)
        val (second, other) = db.changeBook(first, newPerson)
        assertNotEquals(who, other)
        val (booked, id) = db.changeBook(second, slot(who, 600))
        val (both, adjacent) = db.changeBook(booked, slot(other, 645))
        for (bad in listOf(slot(other, 570), slot(who, 600), slot(other, 630),
            slot(who, 615).copy(id = id), slot(other, 630).copy(id = adjacent))) {
            assertEquals(SLOT_BUSY, assertThrows(IllegalArgumentException::class.java) { db.changeBook(both, bad) }.message)
        }
        assertEquals(both, db.get(first.id))
        val movedDay = day.plusDays(1)
        val (moved, _) = db.changeBook(both, slot(who, 645, 60).copy(id = id, day = movedDay))
        val reader = AppointmentStore(db, moved)
        assertTrue(reader.available(day).free(600, 45))
        assertFalse(reader.available(day).free(645, 45))
        assertFalse(reader.available(movedDay).free(675, 15))
        assertEquals(setOf(movedDay.toString()), reader.day(movedDay, 0).marked)
        val (cancelled, _) = db.changeBook(moved, BookChange.Finish(id, VisitStatus.CANCELLED))
        val after = AppointmentStore(db, cancelled)
        assertTrue(after.available(movedDay).free(645, 60))
        assertTrue(after.day(movedDay, 0).marked.isEmpty())
        assertEquals(VisitStatus.CANCELLED, after.history(who, 0).rows.single().status)
        assertThrows(IllegalArgumentException::class.java) { db.changeBook(cancelled, slot(who, 900).copy(id = id)) }
        assertThrows(IllegalArgumentException::class.java) { db.changeBook(cancelled, BookChange.Finish(id, VisitStatus.COMPLETED)) }
        val (new, _) = db.changeBook(cancelled, slot(other, 645, 60).copy(day = movedDay))
        assertEquals(3, new.bookCounts!!.visits)
        assertEquals(1, AppointmentStore(db, new).day(movedDay, 0).booked)
    }

    @Test fun feesOutcomesAndInAppRemindersUseCurrentRowsAndTheCorrectMonth() = store().use { db ->
        val (created, who) = db.changeBook(db.create(design), newPerson)
        var state = created
        val clock = day.atTime(9, 59)
        for ((index, outcome) in listOf(VisitStatus.COMPLETED, VisitStatus.MISSED, VisitStatus.CANCELLED,
                VisitStatus.BOOKED).withIndex()) {
            val (app, id) = db.changeBook(state, slot(who, 600 + index * 60, cents = 2345L + index, remind = true))
            assertEquals(VisitReminder(day, 600 + index * 60), AppointmentStore(db, app).reminder(clock))
            state = if (outcome == VisitStatus.BOOKED) app else db.changeBook(app, BookChange.Finish(id, outcome)).first
        }
        val (future, _) = db.changeBook(state, slot(who, 540, remind = true).copy(day = day.plusDays(1)))
        val reader = AppointmentStore(db, future)
        val totals = reader.report(YearMonth.from(day))
        assertEquals(VisitTotals(1, 1, 1, 1, 2345), totals.total)
        assertEquals(totals.total, totals.days[29])
        assertEquals(VisitTotals(booked = 1), reader.report(YearMonth.from(day.plusDays(1))).total)
        assertEquals(VisitReminder(day, 780), reader.reminder(clock))
        assertEquals(VisitReminder(day.plusDays(1), 540), reader.reminder(day.atTime(13, 1)))
        assertNull(reader.reminder(day.plusDays(2).atStartOfDay()))
        assertEquals(1, reader.day(day, 0).completed)
    }

    @Test fun separateAppKeysAndEditVersionsGuardEveryPathIncludingDeletion() = store().use { db ->
        val (first, a) = db.changeBook(db.create(design), newPerson)
        val (second, b) = db.changeBook(db.create(design), newPerson)
        val (alice, id) = db.changeBook(first, slot(a, 540))
        val (bob, _) = db.changeBook(second, slot(b, 540))
        val read = AppointmentStore(db, bob)
        assertTrue(read.history(a, 0).rows.isEmpty())
        for (bad in listOf(slot(a, 900), slot(b, 900).copy(id = id), BookChange.Finish(id, VisitStatus.MISSED),
            newPerson.copy(id = a), newPerson.copy(name = "\n"), slot(b, 720).copy(cents = -1))) {
            assertThrows(IllegalArgumentException::class.java) { db.changeBook(bob, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { db.changeBook(first, slot(a, 645)) }
        val (renamed, _) = db.changeBook(alice, newPerson.copy(id = a, name = "Sky Example"))
        assertEquals(alice.bookCounts, renamed.bookCounts)
        assertThrows(IllegalArgumentException::class.java) { db.deleteApp(alice) }
        assertEquals("1 client · 1 appointment · 1 design version", DeleteReview(renamed,
            AppLinks(false, null, null, emptyList(), null)).contents())
        db.deleteApp(renamed)
        assertEquals(BookCounts(0, 0), db.readableDatabase.bookCounts(first.id))
        assertEquals(listOf(bob), db.all())
        assertEquals(b, read.day(day, 0).visits.rows.single().person.id)
        assertTrue(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { !it.moveToFirst() })
    }

    @Test fun directoryAndHistoryNeverMaterializeAnUnboundedBook() = store().use { db ->
        var app = db.create(design)
        var client = 0L
        repeat(BOOK_PAGE_SIZE + 1) { index ->
            val (updated, id) = db.changeBook(app, newPerson.copy(name = "Name $index"))
            client = id
            app = updated
        }
        repeat(BOOK_PAGE_SIZE + 1) { index ->
            app = db.changeBook(app, slot(client, 540 + index * 15, 15)).first
        }
        val read = AppointmentStore(db, app)
        val first = read.profiles("", 0)
        val next = read.profiles("", BOOK_PAGE_SIZE)
        assertEquals(BOOK_PAGE_SIZE, first.rows.size)
        assertTrue(first.more)
        assertFalse(next.more)
        assertEquals(client, next.rows.single().id)
        assertEquals(listOf(client), read.profiles("Name 8", 0).rows.map { it.id })
        assertTrue(read.profiles("%", 0).rows.isEmpty())
        assertTrue(read.day(day, 0).visits.more)
        assertEquals(660, read.day(day, BOOK_PAGE_SIZE).visits.rows.single().start)
        assertEquals(540, read.history(client, BOOK_PAGE_SIZE).rows.single().start)
        assertTrue(read.history(client, 0).more)
        assertThrows(IllegalArgumentException::class.java) { read.profiles("", -1) }
        assertThrows(IllegalArgumentException::class.java) { read.history(client, 1) }
        assertEquals(BOOK_PAGE_SIZE + 1, db.get(app.id).bookCounts!!.visits)
    }

    @Test fun twoSimultaneousRequestsOnlyCommitOneBooking() = store().use { db ->
        val (app, person) = db.changeBook(db.create(design), newPerson)
        val attempts = runBlocking {
            List(2) { async(Dispatchers.IO) { runCatching { db.changeBook(app, slot(person, 720)) } } }.awaitAll()
        }
        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(BOOK_CHANGED, attempts.single { it.isFailure }.exceptionOrNull()!!.message)
        assertEquals(BookCounts(1, 1), db.get(app.id).bookCounts)
    }
}
