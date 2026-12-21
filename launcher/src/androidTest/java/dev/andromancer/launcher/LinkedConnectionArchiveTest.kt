package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedConnectionArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val client = mapOf("name" to "Sam Example")
    private val completed = mapOf("service" to "Cut", "status" to "completed", "fee" to "70.00", "net" to "70.00")
    private val invoice = mapOf("label" to "Partial", "amount" to "12.50")
    private fun AppStore.change(app: SavedApp, command: String): SavedApp =
        applyLinkedEdit(reviewLinkedEdit(app, linkedEditRequest(requireNotNull(app.definition.linked), command)))

    private fun AppStore.connected(): SavedApp {
        var app = create(design)
        app = change(app, "For Visits when status is completed take 10% off fee into net every 5 matches")
        app = change(app, "Link Visits to Clients as Referred by")
        app = change(app, "Calculate Uninvoiced as Visits.net minus Invoices.amount")
        repeat(2) { app = putLinked(app, null, null, client) }
        val (owner, other) = linkedPage(app, null, 0).rows
        app = putLinked(app, owner.id, null, completed)
        val child = linkedPage(app, owner.id, 0).rows.single()
        repeat(2) { app = putLinkedDetail(app, owner.id, child.id, null, invoice) }
        return applyLinkedReference(reviewLinkedReference(app, owner.id, child, other))
    }

    @Test fun restoreRemapsForwardLinksAndKeepsBothCalculationScopesIndependent() {
        AppStore(context, null).use { db ->
            val saved = db.connected()
            val root = db.linkedPage(saved, null, 0)
            val (owner, other) = root.rows
            assertEquals(mapOf(other.id to 1), root.incoming)
            assertEquals(LinkedBalance("70.00", "25.00", "45.00"), root.balances[owner.id])
            assertEquals(LinkedBalance("0.00", "0.00", "0.00"), root.balances[other.id])
            val lookup = db.incomingLinks(saved, other, 0).single()
            assertEquals(owner, lookup.owner)
            assertEquals(completed, lookup.child.values)
            val key = java.util.UUID.randomUUID().toString().toCharArray()
            try {
                val (encrypted, _) = db.encryptedSnapshot(key)
                val review = RestoreReview.unlock(encrypted, key)
                assertEquals(2, review.summary.linkedDetails)
                review.restore(db)
            } finally { key.fill('\u0000') }
            val copy = db.all().single { it.id != saved.id }
            assertEquals(saved.definition.linked, copy.definition.linked)
            val (copiedOwner, copiedOther) = db.linkedPage(copy, null, 0).rows
            val rows = db.linkedPage(copy, copiedOwner.id, 0)
            val copiedChild = rows.rows.single()
            assertNotEquals(lookup.child.id, copiedChild.id)
            assertNotEquals(other.id, copiedOther.id)
            assertEquals(copiedOther, rows.references.getValue(copiedChild.id))
            assertEquals(listOf(IncomingLink(copiedOwner, copiedChild)), db.incomingLinks(copy, copiedOther, 0))
            assertEquals("45.00", rows.balances.getValue(copiedChild.id).result)
            assertThrows(IllegalArgumentException::class.java) { db.incomingLinks(copy, other, 0) }
            val removed = db.applyLinkedReference(db.reviewLinkedReference(copy, copiedOwner.id, copiedChild, null))
            val detail = db.linkedDetailPage(removed, copiedOwner.id, copiedChild.id, 0).rows.first()
            val changed = db.removeLinkedDetail(removed, copiedOwner.id, copiedChild.id, detail)
            assertEquals("57.50", db.linkedPage(changed, null, 0).balances.getValue(copiedOwner.id).result)
            assertTrue(db.incomingLinks(changed, copiedOther, 0).isEmpty())
            assertEquals(root, db.linkedPage(saved, null, 0))
            assertEquals(other, db.linkedPage(saved, owner.id, 0).references.getValue(lookup.child.id))
        }
    }

    @Test fun refuseMissingSelfOrUnknownReferencePositionsAndArchiveDowngradesBeforeWriting() {
        AppStore(context, null).use { db ->
            val original = db.connected()
            val json = db.exportArchive().toString(Charsets.UTF_8)
            assertTrue(json.contains("\"references\":[2]"))
            for (bad in listOf("1", "3", "", "0,2", "-1", "\"2\"").map {
                json.replace("\"references\":[2]", "\"references\":[$it]")
            } + json.replaceFirst("\"version\":6", "\"version\":5")) {
                assertNotEquals(json, bad)
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad.toByteArray()) }
                assertEquals(listOf(original), db.all())
            }
            assertEquals(json, db.exportArchive().toString(Charsets.UTF_8))
        }
    }

    @Test fun linkedTotalsAndReverseLookupsRemainCompleteAcrossPages() {
        AppStore(context, null).use { db ->
            var app = db.connected()
            val (owner, other) = db.linkedPage(app, null, 0).rows
            repeat(LINKED_PAGE_SIZE) { i ->
                val quote = db.previewLinkedRule(app, owner.id, null, null, completed - "net")
                app = db.putLinked(app, owner.id, null, completed + ("net" to quote.proposed))
                val offset = (i + 1) / LINKED_PAGE_SIZE * LINKED_PAGE_SIZE
                val child = db.linkedPage(app, owner.id, offset).rows.last()
                app = db.applyLinkedReference(db.reviewLinkedReference(app, owner.id, child, other))
            }
            val last = db.linkedPage(app, owner.id, LINKED_PAGE_SIZE)
            assertEquals(1, last.rows.size)
            assertEquals(26, last.count)
            assertEquals("1785.00", last.total)
            assertEquals(other, last.references.getValue(last.rows.single().id))
            assertEquals(25, db.incomingLinks(app, other, 0).size)
            assertEquals(last.rows.single(), db.incomingLinks(app, other, LINKED_PAGE_SIZE).single().child)
            assertEquals("1760.00", db.linkedPage(app, null, 0).balances.getValue(owner.id).result)
            assertThrows(IllegalArgumentException::class.java) { db.incomingLinks(app, other, 1) }
        }
    }
}
