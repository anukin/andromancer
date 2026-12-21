package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class InvoiceRemindersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("invoice-test-" + System.nanoTime(), Context.MODE_PRIVATE)
    private val source = SavedDesign(17L, 4, parseForm(PAYMENT_INVOICE))
    private val now = ZonedDateTime.parse("2024-03-01T15:00:00-05:00[America/New_York]")
    private val request = parseInvoiceReminder("Remind me every Monday to follow up on unpaid invoices") as
        InvoiceReminderRequest.Weekly
    private val plan = request.plan(source, now)
    private fun reopen() = InvoiceReminders(prefs)

    @Test fun preferenceAndReminderPersistIndependentlyAndDoNotRetarget() {
        val first = reopen()
        assertNull(first.preferred())
        assertNull(first.reminder())
        first.remember(InvoiceTarget(source))
        first.save(plan, now.toInstant())
        val preferred = requireNotNull(reopen().preferred())
        assertTrue(preferred.matches(source))
        assertFalse(preferred.matches(source.copy(revision = 5)))
        assertFalse(preferred.matches(source.copy(id = 23L)))
        assertEquals(plan, reopen().reminder())
        assertEquals(setOf("preferred", "weekly"), prefs.all.keys)
        assertTrue(prefs.getString("weekly", null).orEmpty().contains("America/New_York"))
        assertFalse(prefs.all.values.any { it.toString().contains(source.definition.title) })
        assertFalse(prefs.all.values.any { it.toString().contains("unpaid") })
        val replacement = InvoiceTarget(23L, 1)
        first.remember(replacement)
        assertEquals(replacement, reopen().preferred())
        assertEquals(plan, reopen().reminder())
        first.forget()
        assertNull(reopen().preferred())
        assertEquals(plan, reopen().reminder())
        first.remember(replacement)
        first.cancel()
        assertNull(reopen().reminder())
        assertEquals(replacement, reopen().preferred())
    }

    @Test fun missedWeeksRemainDueUntilAcknowledgedAndAdvanceOnceAtThePinnedLocalHour() {
        assertEquals(Instant.parse("2024-03-04T14:00:00Z"), plan.due)
        val first = reopen()
        first.save(plan, now.toInstant())
        val early = plan.due.minusNanos(1)
        assertFalse(plan.isDue(early))
        assertThrows(IllegalArgumentException::class.java) { first.advance(plan, early) }
        assertTrue(plan.isDue(plan.due))
        val delayed = Instant.parse("2024-04-08T16:00:00Z")
        assertTrue(requireNotNull(reopen().reminder()).isDue(delayed))
        assertEquals(plan, reopen().reminder())
        val next = reopen().advance(plan, delayed)
        assertEquals(Instant.parse("2024-04-15T13:00:00Z"), next.due)
        assertEquals(plan.copy(due = next.due), next)
        assertThrows(IllegalArgumentException::class.java) { first.advance(plan, next.due) }
        assertEquals(next, reopen().reminder())
        reopen().cancel()
        assertThrows(IllegalArgumentException::class.java) { first.advance(next, next.due) }
        assertNull(reopen().reminder())
    }

    @Test fun expiredPlansCannotBeSavedAndPendingRemindersRequireExplicitCancellation() {
        val store = reopen()
        assertThrows(IllegalArgumentException::class.java) { store.save(plan, plan.due) }
        assertNull(store.reminder())
        store.save(plan, now.toInstant())
        val replacement = plan.copy(target = InvoiceTarget(42L, 3))
        assertThrows(IllegalArgumentException::class.java) { reopen().save(replacement, now.toInstant()) }
        assertEquals(plan, store.reminder())
        store.cancel()
        reopen().save(replacement, now.toInstant())
        assertThrows(IllegalArgumentException::class.java) { store.advance(plan, plan.due) }
        assertEquals(replacement, store.reminder())
    }

    @Test fun malformedSettingsDoNotRedirectOrRevealValuesAndCanBeExplicitlyCleared() {
        val store = reopen()
        check(prefs.edit().putString("legacy", "Keep me").putInt("preferred", 7).commit())
        assertThrows(IllegalArgumentException::class.java) { store.preferred() }
        for (bad in listOf("0|4", "17|-2", "017|4", "17|4|extra", "Invalid marker")) {
            check(prefs.edit().putString("preferred", bad).commit())
            val error = assertThrows(IllegalArgumentException::class.java) { store.preferred() }
            assertTrue(error.message.orEmpty().contains("Forget my invoice app"))
            assertFalse(error.message.orEmpty().contains(bad))
        }
        store.forget()
        store.remember(InvoiceTarget(source))
        for (bad in listOf("17|4|MONDAY|09:00|Unknown/Synthetic|2024-03-04T14:00:00Z",
            "17|4|SUNDAY|09:00|UTC|2024-03-04T09:00:00Z", "17|4|MONDAY|09:00|UTC|2024-03-04T08:00:00Z",
            "17|4|MONDAY|09:00|UTC|Invalid marker", "17|4|MONDAY|09:00|UTC|2024-03-04T09:00:00Z|extra")) {
            check(prefs.edit().putString("weekly", bad).commit())
            val error = assertThrows(IllegalArgumentException::class.java) { store.reminder() }
            assertTrue(error.message.orEmpty().contains("Cancel reminder"))
            assertFalse(error.message.orEmpty().contains(bad))
            assertThrows(IllegalArgumentException::class.java) { store.save(plan, now.toInstant()) }
            assertEquals(bad, prefs.getString("weekly", null))
            store.cancel()
            assertNull(store.reminder())
        }
        assertEquals(InvoiceTarget(source), reopen().preferred())
        assertEquals("Keep me", prefs.getString("legacy", null))
    }
}
