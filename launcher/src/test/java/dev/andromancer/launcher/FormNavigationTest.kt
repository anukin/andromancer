package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FormNavigationTest {
    @Test fun calendarFiltersTheFormWhileTheBrowserCanFindOtherDays() {
        val rows = listOf(
            mapOf("day" to "2024-02-29", "event" to "North tour"),
            mapOf("day" to "2024-03-01", "event" to "South tour"),
            mapOf("day" to "2024-02-29", "event" to "Coffee"),
        )
        val day = LocalDate.parse("2024-02-29")
        assertEquals(listOf(0, 2), formRows(rows, "", "day", day).map { it.index })
        assertEquals(listOf(1, 0, 2), formRows(rows, "", "day").map { it.index })
        assertEquals(listOf(1, 0), formRows(rows, " TOUR ", "day").map { it.index })
        assertEquals(2, formRows(rows, "cof", "day", day).single().index)
        assertTrue(formRows(rows, "South", "day", day).isEmpty())
    }

    @Test fun browsingAllRowsKeepsOriginalPositionsThroughSearchAndDeletion() {
        val rows = List(MAX_ITEMS) { mapOf("name" to "Item $it", "body" to if (it == 5) "Reserved" else "Free") }
        val shown = formRows(rows, "", null)
        assertEquals(MAX_ITEMS, shown.size)
        assertEquals(rows.last(), shown.first().value)
        assertEquals(rows.first(), shown.last().value)
        val hit = formRows(rows, "reserve", null).single()
        assertEquals(5, hit.index)
        assertEquals(rows[5], hit.value)
        assertEquals(4, formRows(rows.drop(1), "reserve", null).single().index)
        assertTrue(formRows(emptyList(), "", null).isEmpty())
        assertTrue(formRows(rows, "missing", null).isEmpty())
    }
}
