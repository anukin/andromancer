package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FormStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val period = parseForm("Period Tracker|log|start:date|forecast(start) meanDays(start)|unique(start)")

    @Test fun notesSurviveReopenAndLayoutRestoreWithoutCrossingAppBoundaries() {
        val name = "form-notes-${System.nanoTime()}.db"
        val notes = parseForm("Notes|log|title:text,body:text|count()|-")
        val first = mapOf("title" to "Fruit, red; green", "body" to "Pear, apple; buy both")
        val second = mapOf("title" to "Next", "body" to "Check the list")
        val (saved, other) = AppStore(context, name).use { db ->
            val app = db.create(notes)
            val other = db.create(notes)
            db.act(AppCall(app.id, 1, "insert", first)) to other
        }
        val restored = AppStore(context, name).use { db ->
            assertEquals(saved, db.get(saved.id))
            assertEquals(listOf(first), saved.data.records)
            assertEquals(other, db.get(other.id))
            val compact = db.edit(saved.id, 1, notes.copy(layout = "compact"))
            assertEquals("compact", db.get(saved.id).definition.layout)
            assertEquals(saved.data, compact.data)
            val stale = AppCall(saved.id, 1, "insert", second)
            assertThrows(IllegalArgumentException::class.java) { db.act(stale) }
            assertEquals(compact, db.get(saved.id))
            db.act(stale.copy(revision = 2))
            db.restore(saved.id, 2, 1)
        }
        AppStore(context, name).use { db ->
            assertEquals(restored, db.get(saved.id))
            assertEquals(notes, restored.definition)
            assertEquals(listOf(first, second), restored.data.records)
            assertEquals(listOf(3, 2, 1), db.history(saved.id))
            assertEquals(other, db.get(other.id))
        }
    }

    private fun date(value: String) = mapOf("start" to value)
    private fun target(position: Int, old: String) = mapOf("position" to position.toString(), "old.start" to old)

    private fun assertForecast(db: AppStore, app: SavedApp, next: String, days: String) {
        val expected = listOf(
            "Entries · ${app.data.records.size}",
            "Next estimated date · $next",
            "Average interval (days) · $days",
        )
        assertEquals(ActionResult.Items(expected), db.invoke(AppCall(app.id, app.revision, "summary")))
        assertEquals(app, db.get(app.id))
    }

    @Test fun forecastUsesStoredDatesAndRecomputesAfterUpdateAndDelete() {
        val name = "form-forecast-${System.nanoTime()}.db"
        val saved = AppStore(context, name).use { db ->
            val app = db.create(period)
            db.act(AppCall(app.id, 1, "insert", date("2026-01-01")))
            db.act(AppCall(app.id, 1, "insert", date("2026-01-29")))
            db.act(AppCall(app.id, 1, "insert", date("2026-02-28")))
        }
        val edited = AppStore(context, name).use { db ->
            assertEquals(saved, db.get(saved.id))
            assertForecast(db, saved, "2026-03-29", "29")
            db.act(AppCall(saved.id, 1, "update", target(3, "2026-02-28") + date("2026-02-26")))
        }
        val remaining = AppStore(context, name).use { db ->
            assertForecast(db, edited, "2026-03-26", "28")
            db.act(AppCall(saved.id, 1, "delete", target(3, "2026-02-26")))
        }
        AppStore(context, name).use { db ->
            assertEquals(listOf(date("2026-01-01"), date("2026-01-29")), remaining.data.records)
            assertForecast(db, remaining, "2026-02-26", "28")
        }
    }

    @Test fun impossibleDuplicateAndStaleDateActionsLeaveSavedStateUnchanged() {
        val name = "form-validation-${System.nanoTime()}.db"
        val saved = AppStore(context, name).use { db ->
            val id = db.create(period).id
            db.act(AppCall(id, 1, "insert", date("2026-01-01")))
            db.act(AppCall(id, 1, "insert", date("2026-01-28")))
            val stale = target(2, "2026-01-28")
            val current = db.act(AppCall(id, 1, "update", stale + date("2026-01-29")))
            val latest = target(2, "2026-01-29")
            for (call in listOf(
                AppCall(id, 1, "insert", date("2026-02-29")),
                AppCall(id, 1, "insert", date("2026-01-29")),
                AppCall(id, 1, "update", latest + date("2026-02-29")),
                AppCall(id, 1, "update", latest + date("2026-01-01")),
                AppCall(id, 1, "update", stale + date("2026-01-30")),
                AppCall(id, 1, "delete", stale),
            )) {
                assertThrows(IllegalArgumentException::class.java) { db.act(call) }
                assertEquals(current, db.get(id))
                assertEquals(listOf(1), db.history(id))
            }
            current
        }
        AppStore(context, name).use { db ->
            assertEquals(saved, db.get(saved.id))
            assertForecast(db, saved, "2026-02-26", "28")
        }
    }
}
