package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class AppDeletionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefix = "remove-${System.nanoTime()}"
    private fun prefs(label: String) = context.getSharedPreferences("$prefix-$label", Context.MODE_PRIVATE)
    private val memory = PreferenceMemory(prefs("memory"))
    private val reminders = InvoiceReminders(prefs("reminders"))
    private var next: Long? = null
    private val schedules = ScheduleStore(prefs("schedule"), { next = it }, {})
    private val disabled = mutableListOf<String>()
    private fun removal(db: AppStore, disable: (String) -> Unit = { disabled.add(it) }) =
        AppDeletion(db, memory, reminders, schedules, { prefs("timer-$it") }, disable)
    private val list = localDefinition("Shopping list")
    private val invoice = parseForm(PAYMENT_INVOICE)
    private val now = ZonedDateTime.parse("2026-05-08T12:00:00Z")
    private val weekly = parseInvoiceReminder("Remind me every Monday to follow up on unpaid invoices") as
        InvoiceReminderRequest.Weekly

    private fun AppStore.assertGone(app: SavedApp, key: String) {
        assertThrows(IllegalArgumentException::class.java) { get(app.id) }
        assertThrows(IllegalArgumentException::class.java) { history(app.id) }
        assertThrows(IllegalArgumentException::class.java) { openShortcut(key) }
        assertFalse(registry().any { it.id == app.id })
        for ((table, column) in listOf("apps" to "id", "app_identities" to "id",
            "record_rows" to "app_id", "revisions" to "app_id")) {
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $table WHERE $column = ?",
                arrayOf(app.id.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals(table, 0, it.getInt(0))
            }
        }
    }

    @Test fun pagedAppHistoryAndShortcutDisappearTogetherAcrossReopen() {
        val name = "$prefix.db"
        val design = localDefinition("Reading log")
        val (original, removed, key) = AppStore(context, name).use { db ->
            fun populate(): SavedApp {
                val app = db.create(design)
                repeat(51) { index ->
                    db.invoke(AppCall(app.id, 1, "insert", mapOf("book" to "Item $index", "date" to "2026-05-01")))
                }
                return db.edit(app.id, 1, design.copy(layout = "compact"))
            }
            val kept = populate()
            val retired = populate()
            val token = db.shortcutFor(retired.design())
            val actions = removal(db)
            val review = actions.review(retired)
            assertEquals("51 entries · 2 design versions", review.contents())
            assertTrue(review.related().isEmpty())
            assertEquals(DeletedApp(retired.id, emptyList()), actions.confirm(review))
            assertEquals(listOf(token), disabled)
            db.assertGone(retired, token)
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(review) }
            assertEquals(listOf(token), disabled)
            assertEquals(kept, db.get(kept.id))
            Triple(kept, retired, token)
        }
        AppStore(context, name).use { db ->
            db.assertGone(removed, key)
            assertEquals(51, db.get(original.id).entryCount)
            assertEquals(listOf(2, 1), db.history(original.id))
            val new = db.create(design)
            assertTrue(new.id > removed.id)
            assertNotEquals(key, db.shortcutFor(new.design()))
            db.assertGone(removed, key)
            assertEquals(new, db.get(new.id))
        }
    }

    @Test fun failureOnTheLastWriteRollsBackHistoryEntriesAndShortcutAndLeavesSettingsAlone() {
        AppStore(context, null).use { db ->
            val first = db.create(invoice)
            val values = mapOf("customer" to "Lane", "job" to "Print", "date" to "2026-02-14",
                "price" to "9.00", "quantity" to "3", "payment_status" to "Unpaid")
            db.act(AppCall(first.id, 1, "insert", values))
            val app = db.edit(first.id, 1, invoice.copy(layout = "compact"))
            val key = db.shortcutFor(app.design())
            reminders.remember(InvoiceTarget(app.design()))
            val plan = weekly.plan(app.design(), now)
            reminders.save(plan, now.toInstant())
            db.writableDatabase.execSQL("""CREATE TRIGGER blocked BEFORE DELETE ON apps
                BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END""")
            val actions = removal(db)
            val review = actions.review(app)
            assertThrows(IllegalStateException::class.java) { actions.confirm(review) }
            assertEquals(app, db.openShortcut(key))
            assertEquals(listOf(2, 1), db.history(app.id))
            assertEquals(InvoiceTarget(app.design()), reminders.preferred())
            assertEquals(plan, reminders.reminder())
            assertTrue(disabled.isEmpty())
        }
    }

    @Test fun anEditOrNewDataAfterReviewCannotBeDeleted() {
        AppStore(context, null).use { db ->
            val actions = removal(db)
            val app = db.create(list)
            val key = db.shortcutFor(app.design())
            val empty = actions.review(app)
            val filled = db.act(app.id, 1, "append", "Peaches")
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(empty) }
            assertEquals(filled, db.openShortcut(key))
            val one = actions.review(filled)
            val compact = db.edit(app.id, 1, list.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(one) }
            assertEquals(compact, db.get(app.id))
            val counter = db.create(localDefinition("Counter"))
            val zero = actions.review(counter)
            val incremented = db.act(counter.id, 1, "increment")
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(zero) }
            assertEquals(incremented, db.get(counter.id))
            assertTrue(disabled.isEmpty())
        }
    }

    @Test fun editOutsideTheVisiblePageWithTheSameCountNeedsAnotherReview() {
        AppStore(context, null).use { db ->
            val app = db.create(localDefinition("Reading log"))
            repeat(30) { index ->
                db.invoke(AppCall(app.id, 1, "insert", mapOf("book" to "Book $index", "date" to "2026-01-04")))
            }
            val actions = removal(db)
            val before = db.get(app.id)
            val review = actions.review(before)
            db.writableDatabase.execSQL("""UPDATE record_rows SET text_0 = 'New title', key_0 = ?, fold_0 = 'new title'
                WHERE id = (SELECT MIN(id) FROM record_rows)""", arrayOf(equalKey("New title")))
            val after = db.get(app.id)
            assertEquals(before.entryCount, after.entryCount)
            assertEquals(before.data, after.data)
            assertTrue(after.recordVersion > before.recordVersion)
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(review) }
            assertEquals(after, db.get(app.id))
            assertEquals("New title", db.recordPage(after, search = "New title").rows.single().value["book"])
        }
    }

    @Test fun onlySchedulesResultsAndDefaultsForThisListAreRemoved() {
        AppStore(context, null).use { db ->
            val first = db.create(list)
            val saved = db.act(first.id, 1, "append", "Peaches")
            val other = db.create(localDefinition("Grocery list"))
            val second = db.act(other.id, 1, "append", "Rice")
            memory.handle("Remember my week starts on Sunday", db.registry(), null)
            memory.handle("Remember my default list is Shopping List", db.registry(), null)
            fun plan(text: String) = planSchedule(text, db.registry(), DayOfWeek.SUNDAY, now)
                .also { schedules.add(it, db, now.toInstant().toEpochMilli()) }
            val due = plan("in 1 minute read my shopping list")
            plan("in 2 minutes read my shopping list")
            val kept = plan("in 5 minutes read my grocery list")
            schedules.deliver(db, due.due)
            assertTrue(schedules.describe().contains("Peaches"))
            val actions = removal(db)
            val review = actions.review(saved)
            assertEquals(listOf("Default list setting", "2 scheduled reports and their results"), review.related())
            actions.confirm(review)
            assertNull(memory.defaultList(db.registry()))
            assertEquals(DayOfWeek.SUNDAY, memory.weekStart)
            assertEquals(kept.due, next)
            assertFalse(schedules.describe().contains("Shopping List"))
            assertFalse(schedules.describe().contains("Peaches"))
            assertTrue(schedules.describe().contains("Grocery List"))
            schedules.deliver(db, kept.due)
            assertTrue(schedules.describe().contains("Rice"))
            assertEquals(second, db.get(second.id))
        }
    }

    @Test fun invoicePreferenceAndReminderFollowIdEvenAtDifferentRevisions() {
        AppStore(context, null).use { db ->
            val first = db.create(invoice)
            val other = db.create(invoice)
            reminders.remember(InvoiceTarget(first.design()))
            val plan = weekly.plan(other.design(), now)
            reminders.save(plan, now.toInstant())
            val changed = db.edit(first.id, 1, invoice.copy(layout = "compact"))
            val actions = removal(db)
            val review = actions.review(changed)
            assertEquals(listOf("Preferred invoice app setting"), review.related())
            actions.confirm(review)
            assertNull(reminders.preferred())
            assertEquals(plan, reminders.reminder())
            assertEquals(other, db.get(other.id))
            val next = db.create(invoice)
            reminders.remember(InvoiceTarget(next.design()))
            val remaining = actions.review(other)
            assertEquals(listOf("Weekly invoice reminder"), remaining.related())
            actions.confirm(remaining)
            assertNull(reminders.reminder())
            assertEquals(InvoiceTarget(next.design()), reminders.preferred())
            assertEquals(next, db.get(next.id))
        }
    }

    @Test fun changedLinksRequireReviewAndTimerChangesCannotAffectAnotherTimer() {
        AppStore(context, null).use { db ->
            val app = db.create(list)
            val actions = removal(db)
            val review = actions.review(app)
            memory.handle("Remember my default list is Shopping List", db.registry(), null)
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(review) }
            assertEquals(app, db.get(app.id))
            val first = db.create(parseForm("Focus|timer|1500,300"))
            val other = db.create(first.definition)
            val settings = prefs("timer-${first.id}")
            val kept = prefs("timer-${other.id}")
            assertTrue(settings.edit().putInt("work", 80).commit())
            assertTrue(kept.edit().putInt("work", 90).commit())
            val timerReview = actions.review(first)
            assertEquals(listOf("Saved timer settings and progress"), timerReview.related())
            assertTrue(settings.edit().putInt("work", 100).commit())
            assertThrows(IllegalArgumentException::class.java) { actions.confirm(timerReview) }
            actions.confirm(actions.review(first))
            assertTrue(settings.all.isEmpty())
            assertEquals(90, kept.getInt("work", -1))
            assertEquals(app.id, memory.defaultList(db.registry())?.id)
        }
    }

    @Test fun aLauncherFailureIsReportedAndCannotReopenOrRetargetTheDeletedApp() {
        AppStore(context, null).use { db ->
            val app = db.create(list)
            val key = db.shortcutFor(app.design())
            val actions = removal(db) { throw IllegalStateException("Launcher unavailable") }
            assertEquals(listOf("Home shortcut"), actions.confirm(actions.review(app)).issues)
            val next = db.create(list)
            assertNotEquals(app.id, next.id)
            db.assertGone(app, key)
            assertEquals(next, db.get(next.id))
        }
    }

    @Test fun aMalformedInvoiceSettingBlocksInvoiceDeletionButDoesNotAffectUnrelatedLists() {
        AppStore(context, null).use { db ->
            val source = db.create(invoice)
            val ordinary = db.create(list)
            val actions = removal(db)
            assertTrue(prefs("reminders").edit().putString("preferred", "invalid").commit())
            assertThrows(IllegalArgumentException::class.java) { actions.review(source) }
            actions.confirm(actions.review(ordinary))
            assertEquals(listOf(source), db.all())
            assertEquals("invalid", prefs("reminders").getString("preferred", null))
        }
    }
}
