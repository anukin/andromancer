package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class MetricWidgetTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = LocalDateTime.of(2028, 2, 29, 10, 30)
    private val instances = FakeWidgetInstances()
    private val owned = setOf(8, 9)
    private val ms = 1_820_000_000_000L

    @Test fun metricWidgetUsesConsentLifecycleAndReadsTheCurrentValueWithoutLeakingAppData() =
        AppStore(context, null).use { db ->
            val links = WidgetStore(db, instances)
            val counter = db.create(localDefinition("Make a lap counter"))
            val source = counter.design()
            assertThrows(IllegalArgumentException::class.java) { links.request(source, ms) }
            val ticket = links.requestMetric(source, ms)
            assertTrue(links.accept(ticket, 8, owned, ms + 1))
            val first = requireNotNull(links.metricBinding(8, now))
            assertTrue(widgetKey.matches(first.key))
            assertEquals(source.homeMetric(), first.summary.metric)
            assertEquals(0, first.summary.value)
            assertNull(links.binding(8, now))
            assertEquals(counter.id, links.resolve(first.key, owned))

            val changed = db.act(counter.id, counter.revision, "increment")
            val updated = requireNotNull(links.metricBinding(8, now.plusMinutes(1)))
            assertEquals(1, updated.summary.value)
            assertEquals(now.plusMinutes(1), updated.summary.observed)
            assertTrue(widgetKey.matches(updated.key))
            assertEquals(changed, db.get(counter.id))
        }

    @Test fun staleMetricBindingReturnsNoValueOrKeyButCanBeHidden() = AppStore(context, null).use { db ->
        val links = WidgetStore(db, instances)
        val counter = db.create(localDefinition("Make a lap counter"))
        val ticket = links.requestMetric(counter.design(), ms)
        assertTrue(links.accept(ticket, 8, owned, ms + 1))
        val oldKey = requireNotNull(links.metricBinding(8, now)).key
        db.act(counter.id, counter.revision, "increment")
        val edited = db.edit(counter.id, counter.revision, localDefinition("Make it compact", counter.definition))
        assertNull(links.metricBinding(8, now))
        assertThrows(IllegalArgumentException::class.java) { links.resolve(oldKey, owned) }
        assertThrows(IllegalArgumentException::class.java) { links.requestMetric(counter.design(), ms + 2) }
        val review = links.reviewMetric(edited.design(), now)
        assertEquals(8, review.id)
        assertNotNull(review.key)
        assertEquals(1, review.summary.value)
        links.hide(edited.design(), review)
        assertNull(links.metricBinding(8, now))
        assertEquals(1, db.get(counter.id).data.count)
    }

    @Test fun hidingOneMetricWidgetLeavesOtherInstancesAndAppsUntouched() = AppStore(context, null).use { db ->
        val links = WidgetStore(db, instances)
        val one = db.create(localDefinition("Make a lap counter"))
        val two = db.create(localDefinition("Make a game counter"))
        db.act(one.id, one.revision, "increment")
        db.act(two.id, two.revision, "increment")
        db.act(two.id, two.revision, "increment")
        val t1 = links.requestMetric(one.design(), ms)
        assertTrue(links.accept(t1, 8, owned, ms + 1))
        val t2 = links.requestMetric(two.design(), ms)
        assertTrue(links.accept(t2, 9, owned, ms + 1))
        val review = links.reviewMetric(one.design(), now)
        assertEquals(1, review.summary.value)
        assertEquals(2, requireNotNull(links.metricBinding(9, now)).summary.value)
        links.hide(one.design(), review)
        assertNull(links.metricBinding(8, now))
        assertEquals(2, requireNotNull(links.metricBinding(9, now)).summary.value)
        assertEquals(1, db.get(one.id).data.count)
        assertEquals(2, db.get(two.id).data.count)
    }

    @Test fun listsAndFormsAreEligibleButAppointmentsAreNotOnMetricRoute(): Unit = AppStore(context, null).use { db ->
        val links = WidgetStore(db, instances)
        val list = db.create(localDefinition("Make a reading list"))
        val ticket = links.requestMetric(list.design(), ms)
        assertTrue(links.accept(ticket, 8, owned, ms + 1))
        assertEquals(0, requireNotNull(links.metricBinding(8, now)).summary.value)
        val form = db.create(parseForm(DATED_INVOICE))
        val other = links.requestMetric(form.design(), ms)
        assertTrue(links.accept(other, 9, owned, ms + 1))
        db.invoke(AppCall(form.id, 1, "insert", mapOf("customer" to "Hidden name", "date" to "2028-02-29",
            "job" to "Private item", "quantity" to "1.00", "price" to "49.50")))
        val data = requireNotNull(links.metricBinding(9, now)).summary
        assertEquals(HomeMetric.ENTRIES, data.metric)
        assertEquals(1, data.value)
        assertFalse(data.toString().contains("Hidden name"))
        assertFalse(data.toString().contains("49.50"))
        val book = db.create(localDefinition(BOOK_EXAMPLE))
        assertThrows(IllegalArgumentException::class.java) { links.requestMetric(book.design(), ms) }
        assertThrows(IllegalArgumentException::class.java) { links.reviewMetric(book.design(), now) }
    }

    @Test fun linkedCountsShareOnlyTheNumberOfChildRowsAndNeverTransferConsent() = AppStore(context, null).use { db ->
        val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
            "Receipts", listOf(RecordField("service", ArgumentType.TEXT), RecordField("price", ArgumentType.DECIMAL)),
            "price")
        val source = db.create(linkedDefinition("Private studio", spec))
        val parentApp = db.putLinked(source, null, null, mapOf("name" to "Synthetic profile"))
        val parent = db.linkedPage(parentApp, null, 0).rows.single()
        val links = WidgetStore(db, instances)
        assertTrue(db.homeCards().isEmpty())
        assertNull(links.metricBinding(8, now))
        db.saveHomeCards(emptyList(), listOf(HomeCard(source.design(), HomeTint.MINT)))
        assertEquals(0, db.dashboard(now.toLocalDate()).single().value)
        assertNull(links.metricBinding(8, now))
        assertTrue(links.accept(links.requestMetric(source.design(), ms), 8, owned, ms + 1))
        val latest = db.putLinked(parentApp, parent.id, null, mapOf("service" to "Synthetic work", "price" to "77.55"))
        val active = requireNotNull(links.metricBinding(8, now))
        assertEquals(MetricSummary(now, HomeMetric.LINKED, 1), active.summary)
        assertEquals(1, db.dashboard(now.toLocalDate()).single().value)
        for (privateValue in listOf("Private", "studio", "Synthetic", "profile", "work", "77.55", "Clients", "Receipts")) {
            assertFalse(active.summary.toString().contains(privateValue))
        }
        db.restoreArchive(db.exportArchive())
        val copy = db.designs().single { it.id != source.id }
        assertNull(links.reviewMetric(copy, now).id)
        assertEquals(source.id, db.homeCards().single().source.id)
        assertEquals(source.id, links.resolve(active.key, owned))
        val child = db.linkedPage(latest, parent.id, 0).rows.single()
        db.removeLinked(latest, parent.id, child)
        assertEquals(0, requireNotNull(links.metricBinding(8, now)).summary.value)
        assertEquals(0, db.dashboard(now.toLocalDate()).single().value)
    }

    @Test fun linkedEditsSuspendTheOldWidgetAndDashboardUntilReviewed() = AppStore(context, null).use { db ->
        val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
            "Visits", listOf(RecordField("service", ArgumentType.TEXT), RecordField("charge", ArgumentType.DECIMAL)),
            "charge")
        val original = db.create(linkedDefinition("Private studio", spec))
        val withClient = db.putLinked(original, null, null, mapOf("name" to "Example Client"))
        val client = db.linkedPage(withClient, null, 0).rows.single()
        val app = db.putLinked(withClient, client.id, null, mapOf("service" to "Trim", "charge" to "35"))
        val cards = db.saveHomeCards(emptyList(), listOf(HomeCard(app.design(), HomeTint.MINT)))
        val links = WidgetStore(db, instances)
        assertTrue(links.accept(links.requestMetric(app.design(), ms), 8, owned, ms + 1))
        val old = requireNotNull(links.metricBinding(8, now))
        assertEquals(MetricSummary(now, HomeMetric.LINKED, 1), old.summary)
        val edit = db.reviewLinkedEdit(app, LinkedEdit.Rename(LinkedLevel.CHILDREN, "charge", "fee"))
        assertEquals(old.key, links.metricBinding(8, now)?.key)
        val next = db.applyLinkedEdit(edit)
        assertNull(links.metricBinding(8, now))
        assertNull(db.dashboard(now.toLocalDate()).single().value)
        assertThrows(IllegalArgumentException::class.java) { links.resolve(old.key, owned) }
        db.saveHomeCards(cards, listOf(cards.single().copy(source = next.design())))
        assertEquals(1, db.dashboard(now.toLocalDate()).single().value)
        assertNull(links.metricBinding(8, now))
        val review = links.reviewMetric(next.design(), now)
        assertEquals(8, review.id)
        links.hide(next.design(), review)
        assertTrue(links.accept(links.requestMetric(next.design(), ms + 2), 9, owned, ms + 3))
        val fresh = requireNotNull(links.metricBinding(9, now))
        assertEquals(MetricSummary(now, HomeMetric.LINKED, 1), fresh.summary)
        assertNotEquals(fresh.key, old.key)
        for (privateValue in listOf("Private", "Example", "Trim", "35.00", "fee")) {
            assertFalse(fresh.summary.toString().contains(privateValue))
        }
        assertEquals("35.00", db.linkedPage(next, client.id, 0).total)
    }
}
