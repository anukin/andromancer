package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BookLayoutStoreTest {
    @Test fun aSavedLayoutOrdersTheBookButCannotEditItsContentsOrLoadThePrivateNote() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        AppStore(context, null).use { db ->
            val design = localDefinition(BOOK_EXAMPLE)
            val menu = CreationMenu(design)
            val plan = menu.parse("people|compact|flat")
            val initial = db.createWithLayout(design, plan)
            val (client, id) = db.changeBook(initial, BookChange.Person(null, "Avery Example", "Internal note"))
            val day = LocalDate.of(2028, 2, 29)
            val booked = db.changeBook(client, BookChange.Slot(null, id, day, 660, 45, "Trim", 2800)).first
            val before = db.readLayout(booked.design())
            assertEquals(plan.code, before.code)
            assertEquals(BookPage.PEOPLE, bookStyle(design, before.plan).pages.first())
            val report = db.saveLayout(before, menu.parse("reports|roomy|cards"))
            assertEquals(BookPage.REPORTS, bookStyle(design, report.plan).pages.first())
            assertEquals(booked, db.get(booked.id))
            assertTrue(report.code!!.contains("reports"))
            assertFalse(report.code.contains("Internal note"))
            assertFalse(report.code.contains("Avery Example"))
            val reset = db.saveLayout(report, null)
            assertEquals(BookPage.DAY, bookStyle(design, reset.plan).pages.first())
            val visit = AppointmentStore(db, db.get(booked.id)).day(day, 0).visits.rows.single()
            assertEquals("Internal note", visit.person.note)
            assertEquals("Trim", visit.service)
            assertEquals(2800L, visit.cents)
        }
    }
}
