package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

internal class FakeWidgetInstances : WidgetInstances {
    override var boot = 1
    val tags = mutableMapOf<Int, String>()

    override fun assign(id: Int, marker: String) = tags.putIfAbsent(id, marker) == null
    override fun matches(id: Int, marker: String) = tags[id] == marker
}

class WidgetStoreTest {
    private val instances = FakeWidgetInstances()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = LocalDateTime.of(2028, 2, 29, 10, 30)
    private val day = now.toLocalDate()
    private val design = localDefinition(BOOK_EXAMPLE + " called Dawn Studio")
    private val person = BookChange.Person(null, "Dana Example", "Private note")
    private fun visit(client: Long, start: Int) =
        BookChange.Slot(null, client, day, start, 30, "Synthetic service", 3975, true)
    private val owned = setOf(8, 9)
    private val ms = 1_820_000_000_000L

    private fun bind(links: WidgetStore, app: SavedApp, id: Int = 8): WidgetBinding {
        val ticket = links.request(app.design(), ms)
        assertTrue(links.accept(ticket, id, owned, ms + 100))
        return requireNotNull(links.binding(id, now))
    }

    @Test fun currentDayCountsNonCancelledVisitsAndFindsNextBookedMinuteWithoutCrossingBooks() {
        AppStore(context, null).use { db ->
            val links = WidgetStore(db, instances)
            val (a, who) = db.changeBook(db.create(design), person)
            val (b, other) = db.changeBook(db.create(design), person)
            assertEquals(AgendaSummary(now, 0, null), bind(links, a).summary)
            db.changeBook(b, visit(other, 645))
            bind(links, db.get(b.id), 9)
            val (earlier, _) = db.changeBook(a, visit(who, 540))
            val (current, start) = db.changeBook(earlier, visit(who, 630))
            val (later, end) = db.changeBook(current, visit(who, 720))
            val (tomorrow, _) = db.changeBook(later, visit(who, 600).copy(day = day.plusDays(1)))
            fun summary(at: LocalDateTime = now, id: Int = 8) = requireNotNull(links.binding(id, at)).summary
            assertEquals(AgendaSummary(now, 3, 630), summary())
            assertEquals(AgendaSummary(now, 1, 645), summary(id = 9))
            assertEquals(720, summary(now.plusMinutes(1)).next)
            val (moved, _) = db.changeBook(tomorrow, visit(who, 690).copy(id = start))
            assertEquals(AgendaSummary(now, 3, 690), summary())
            val (cancelled, _) = db.changeBook(moved, BookChange.Finish(start, VisitStatus.CANCELLED))
            assertEquals(AgendaSummary(now, 2, 720), summary())
            val (done, _) = db.changeBook(cancelled, BookChange.Finish(end, VisitStatus.COMPLETED))
            assertEquals(AgendaSummary(now, 2, null), summary())
            val (newSlot, missed) = db.changeBook(done, visit(who, 810))
            db.changeBook(newSlot, BookChange.Finish(missed, VisitStatus.MISSED))
            assertEquals(AgendaSummary(now, 3, null), summary())
            val midnight = day.plusDays(1).atStartOfDay()
            assertEquals(AgendaSummary(midnight, 1, 600), summary(midnight))
            assertEquals(AgendaSummary(midnight.plusDays(1), 0, null), summary(midnight.plusDays(1)))
            assertEquals(AgendaSummary(now, 1, 645), summary(id = 9))
        }
    }

    @Test fun aPinRequiresTheReviewedBookARecentTicketAndAnUnusedOwnedId() {
        AppStore(context, null).use { db ->
            val links = WidgetStore(db, instances)
            val app = db.create(design)
            val book = app.design()
            val counter = db.create(localDefinition("Make a lap counter"))
            assertThrows(IllegalArgumentException::class.java) { links.request(counter.design(), ms) }
            assertNull(links.review(book, now).id)
            val old = links.request(book, ms)
            val fresh = links.request(book, ms)
            assertNull(links.binding(8, now))
            assertFalse(links.accept(old, 8, owned, ms))
            assertFalse(links.accept(UUID.randomUUID().toString(), 8, owned, ms))
            assertFalse(links.accept(fresh, 8, emptySet(), ms))
            assertFalse(links.accept(fresh, 0, setOf(0), ms))
            assertFalse(links.accept(fresh, 8, owned, ms - 1))
            assertFalse(links.accept(fresh, 8, owned, ms + PIN_WINDOW_MS))
            assertNull(links.binding(8, now))
            val accepted = links.request(book, ms + PIN_WINDOW_MS)
            assertTrue(links.accept(accepted, 8, owned, ms + PIN_WINDOW_MS + 10))
            assertFalse(links.accept(accepted, 9, owned, ms + PIN_WINDOW_MS + 11))
            assertThrows(IllegalArgumentException::class.java) { links.request(book, ms + PIN_WINDOW_MS + 50) }
            val second = db.create(design)
            val pending = links.request(second.design(), ms)
            assertFalse(links.accept(pending, 8, owned, ms))
            db.edit(second.id, 1, localDefinition("Make it compact", design))
            assertFalse(links.accept(pending, 9, owned, ms))
            assertThrows(IllegalArgumentException::class.java) { links.request(second.design(), ms) }
            assertEquals(8, links.review(book, now).id)
            assertNull(links.binding(9, now))
        }
    }

    @Test fun onlyTheConfirmedHomeInstanceCanPublishOrOpenEvenWithDelayedCallbacksAndIdReuse() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            val links = WidgetStore(db, instances)
            val stale = links.request(app.design(), ms)
            instances.boot++
            assertFalse(links.accept(stale, 8, owned, ms + 1))
            instances.tags[8] = "another-instance"
            val occupied = links.request(app.design(), ms)
            assertFalse(links.accept(occupied, 8, owned, ms + 1))
            assertEquals("another-instance", instances.tags.remove(8))
            val initial = bind(links, app)
            val marker = requireNotNull(instances.tags.remove(8))
            assertNotEquals(initial.key, marker)
            assertNull(links.binding(8, now))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(initial.key, owned) }
            instances.tags[8] = "a-different-widget"
            assertNull(links.binding(8, now))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(initial.key, owned) }
            links.removed(8)
            instances.tags.remove(8)
            val fresh = bind(links, app)
            assertNotEquals(marker, instances.tags[8])
            links.removed(8) // late notification about the previous widget
            assertEquals(fresh, links.binding(8, now))
            assertEquals(app.id, links.resolve(fresh.key, owned))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(initial.key, owned) }
            links.removed(8, restored = true)
            assertNull(links.binding(8, now))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(fresh.key, owned) }
            assertNull(links.review(app.design(), now).id)
        }
    }

    @Test fun publishFailureAndFailedBlankDoNotStrandTheNextWidget() {
        val seen = mutableListOf<Int>()
        val blanks = mutableListOf<Int>()
        val ok = publishEach(intArrayOf(8, 9, 10), {
            seen.add(it)
            if (it < 10) throw IllegalStateException()
        }, {
            blanks.add(it)
            if (it == 8) throw IllegalArgumentException()
        })
        assertFalse(ok)
        assertEquals(listOf(8, 9, 10), seen)
        assertEquals(listOf(8, 9), blanks)
    }

    @Test fun unlinkRemovalAndAppDeletionRevokeOnlyTheMatchingBookEvenIfAndroidReusesTheId() {
        AppStore(context, null).use { db ->
            val links = WidgetStore(db, instances)
            val (first, who) = db.changeBook(db.create(design), person)
            val app = db.changeBook(first, visit(who, 675)).first
            val other = db.create(design)
            val stale = bind(links, app)
            val second = bind(links, other, 9)
            assertEquals(app.id, links.resolve(stale.key, owned))
            val shortcut = db.shortcutFor(app.design())
            for (key in listOf(shortcut, UUID.randomUUID().toString(), app.id.toString(), null)) {
                assertThrows(IllegalArgumentException::class.java) { links.resolve(key, owned) }
            }
            assertThrows(IllegalArgumentException::class.java) { links.resolve(stale.key, setOf(9)) }
            val review = links.review(app.design(), now)
            links.hide(app.design(), review)
            assertNull(links.binding(8, now))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(stale.key, owned) }
            assertEquals(app, db.openShortcut(shortcut))
            instances.tags.remove(8)
            val replacement = bind(links, app)
            assertNotEquals(stale.key, replacement.key)
            assertThrows(IllegalArgumentException::class.java) { links.hide(app.design(), review) }
            assertEquals(app.id, links.resolve(replacement.key, owned))
            instances.tags.remove(8)
            links.removed(8)
            assertNull(links.binding(8, now))
            assertEquals(app, db.get(app.id))
            assertEquals(1, AppointmentStore(db, app).day(day, 0).visits.rows.size)
            val final = bind(links, app)
            db.deleteApp(app)
            assertNull(links.binding(8, now))
            assertThrows(IllegalArgumentException::class.java) { links.resolve(final.key, owned) }
            val next = db.create(design)
            val ticket = links.request(next.design(), ms)
            db.deleteApp(next)
            assertFalse(links.accept(ticket, 8, owned, ms))
            assertEquals(second, links.binding(9, now))
            assertEquals(other.id, links.resolve(second.key, owned))
        }
    }
}
