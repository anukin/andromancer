package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CycleLogTest {
    private val empty = SavedApp(5, 1, periodTracker(), AppData())

    private fun row(start: String) = mapOf("period_start" to start)

    private fun run(app: SavedApp, action: String, args: Record = emptyMap()) =
        executeAction(app, AppCall(app.id, app.revision, action, args))

    private fun insert(app: SavedApp, start: String) =
        app.copy(data = run(app, "insert", row(start)).data)

    private fun rejects(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun estimatesFromDistinctCalendarStartsInAnyOrderAndRoundsHalfUp() {
        assertNull(nextPeriodEstimate(empty.data.records))
        val first = insert(empty, "2024-03-29")
        assertNull(nextPeriodEstimate(first.data.records))
        assertNull(nextPeriodEstimate(first.data.records + first.data.records))
        val app = listOf("2024-02-01", "2024-02-29").fold(first, ::insert)
        assertEquals(LocalDate.of(2024, 4, 27), nextPeriodEstimate(app.data.records))
        assertEquals(LocalDate.of(2024, 4, 27), nextPeriodEstimate(app.data.records + first.data.records))
        assertNull(nextPeriodEstimate(listOf(row("9999-12-30"), row("9999-12-31"))))
    }

    @Test fun rejectsInvalidFutureAndDuplicateInserts() {
        val app = insert(empty, "2024-02-29")
        for (start in listOf("2023-02-29", "2024-2-29", "0000-01-01", "9999-12-31", "2024-02-29")) {
            rejects { insert(app, start) }
        }
        assertEquals(ActionResult.Rows(listOf(row("2024-02-29"))), run(app, "query").result)
    }

    @Test fun removesExactlyOneMatchAndRequiresAnUnambiguousLoggedDate() {
        val app = listOf("2024-02-29", "2024-03-28").fold(empty, ::insert)
        val removed = row("2024-02-29")
        val remaining = row("2024-03-28")
        val execution = run(app, "remove_start", removed)
        assertTrue(execution.writes)
        assertEquals(ActionResult.Rows(listOf(removed)), execution.result)
        val corrected = app.copy(data = execution.data)
        assertEquals(ActionResult.Rows(listOf(remaining)), run(corrected, "query").result)
        assertNull(nextPeriodEstimate(corrected.data.records))
        rejects { run(corrected, "remove_start", removed) }
        rejects { run(app, "remove_start") }
        rejects { run(app, "remove_start", row("2023-02-29")) }
        rejects { run(app, "remove_start", removed + ("position" to "1")) }
        val ambiguous = app.copy(data = app.data.copy(records = app.data.records + listOf(removed)))
        rejects { run(ambiguous, "remove_start", removed) }
    }

    @Test fun keepsLegacyRecordActionsAndDateBehavior() {
        val legacy = recordDefinition("Period Tracker", "period_start" to ArgumentType.DATE)
        assertTrue(isPeriodTracker(legacy.fields))
        assertFalse(isPeriodTracker(legacy))
        val app = empty.copy(definition = legacy)
        val populated = insert(insert(app, "9999-12-31"), "9999-12-31")
        assertEquals(ActionResult.Count(2), run(populated, "count").result)
        rejects { run(populated, "remove_start", row("9999-12-31")) }
        val wrongSchema = recordDefinition("Dates", "date" to ArgumentType.DATE)
        assertFalse(isPeriodTracker(wrongSchema.fields))
        rejects { validateDefinition(wrongSchema.copy(actions = wrongSchema.actions + "remove_start")) }
    }

    @Test fun restoresStoredStartsWithoutConsultingTheCurrentDate() {
        val definition = parseDefinition(encodeDefinition(empty.definition))
        assertEquals(empty.definition, definition)
        val action = registerApp(empty.id, empty.revision, definition).actions.single { it.name == "remove_start" }
        assertEquals(ActionSpec("remove_start", true, mapOf("period_start" to ArgumentType.DATE)), action)
        val rows = listOf(row("2024-02-29"), row("9999-12-31"))
        val restored = empty.copy(definition = definition, data = AppData(records = decodeRecords(encodeRecords(rows))))
        assertEquals(ActionResult.Rows(rows), run(restored, "query").result)
        assertEquals(listOf(rows.first()), run(restored, "remove_start", rows.last()).data.records)
    }
}
