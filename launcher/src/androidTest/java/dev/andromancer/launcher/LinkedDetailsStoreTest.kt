package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedDetailsStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = RecordField("name", ArgumentType.TEXT)
    private val price = RecordField("price", ArgumentType.DECIMAL)
    private val invoices = LinkedDetails("Invoices", listOf(name, price), "price / 2")
    private val spec = LinkedSpec("Clients", listOf(name), "Appointments", listOf(name, price), "price * 2")
    private val original = linkedDefinition("Studio", spec)
    private val nested = linkedDefinition("Studio", spec.copy(details = invoices))
    private val client = mapOf("name" to "Same name")
    private val visit = mapOf("name" to "Same visit", "price" to "2.00")
    private val bill = mapOf("name" to "Sample bill", "price" to "0.01")
    private val attach = LinkedEdit.Attach(invoices)

    private fun AppStore.populated(design: Definition = nested): SavedApp {
        val first = putLinked(create(design), null, null, client)
        val second = putLinked(first, null, null, client)
        val (one, two) = linkedPage(second, null, 0).rows
        val a = putLinked(second, one.id, null, visit)
        val b = putLinked(a, one.id, null, visit)
        return putLinked(b, two.id, null, visit)
    }

    private fun AppStore.hasDetailTable() = readableDatabase.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='linked_details'", null,
    ).use { it.moveToFirst() }

    @Test fun openingAnExistingStoreLeavesOldTablesUntouchedAndAttachmentKeepsEveryIdAndValue() {
        val database = "linked-attach-${System.nanoTime()}.db"
        val before = AppStore(context, database).use { db ->
            val app = db.populated(original)
            assertFalse(db.hasDetailTable())
            app
        }
        val saved = AppStore(context, database).use { db ->
            assertEquals(before, db.get(before.id))
            assertFalse(db.hasDetailTable())
            val parents = db.linkedPage(before, null, 0)
            val children = parents.rows.associate { it.id to db.linkedPage(before, it.id, 0) }
            val proposal = db.reviewLinkedEdit(before, attach)
            assertEquals(0, proposal.affected)
            assertNull(proposal.oldTotal)
            assertEquals("0.00", proposal.newTotal)
            assertFalse(db.hasDetailTable())
            assertThrows(IllegalArgumentException::class.java) { db.edit(before.id, 1, nested) }
            val current = db.applyLinkedEdit(proposal)
            assertTrue(db.hasDetailTable())
            assertEquals(before.copy(definition = nested, revision = 2), current)
            assertThrows(IllegalArgumentException::class.java) { db.restore(before.id, 2, 1) }
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(proposal) }
            assertEquals(parents, db.linkedPage(current, null, 0))
            for ((id, page) in children) {
                val next = db.linkedPage(current, id, 0)
                assertEquals(page.copy(summaries = page.rows.associate { it.id to LinkedSummary(0, "0.00") }), next)
            }
            val p = parents.rows.first().id
            val c = children.getValue(p).rows.first().id
            assertEquals(LinkedPage(emptyList(), 0, "0.00"), db.linkedDetailPage(current, p, c, 0))
            db.putLinkedDetail(current, p, c, null, bill)
        }
        AppStore(context, database).use { db ->
            assertEquals(saved, db.get(before.id))
            val p = db.linkedPage(saved, null, 0).rows.first().id
            val c = db.linkedPage(saved, p, 0).rows.first().id
            assertEquals(bill, db.linkedDetailPage(saved, p, c, 0).rows.single().values)
            assertEquals(original, db.version(before.id, 1))
        }
    }

    @Test fun everyReadWriteAndDeleteChecksTheEntirePathAndRejectsStaleVersions() {
        AppStore(context, null).use { db ->
            val empty = db.populated()
            val other = db.populated()
            val (a, b) = db.linkedPage(empty, null, 0).rows
            val (x, y) = db.linkedPage(empty, a.id, 0).rows
            val foreign = db.linkedPage(other, null, 0).rows.first()
            val z = db.linkedPage(other, foreign.id, 0).rows.first()
            val first = db.putLinkedDetail(empty, a.id, x.id, null, bill)
            assertEquals(empty.recordVersion + 1, first.recordVersion)
            val detail = db.linkedDetailPage(first, a.id, x.id, 0).rows.single()
            for ((p, c) in listOf(b.id to x.id, a.id to z.id, foreign.id to z.id, a.id to b.id)) {
                assertThrows(IllegalArgumentException::class.java) { db.linkedDetailPage(first, p, c, 0) }
                assertThrows(IllegalArgumentException::class.java) { db.putLinkedDetail(first, p, c, null, bill) }
                assertThrows(IllegalArgumentException::class.java) { db.putLinkedDetail(first, p, c, detail, bill) }
                assertThrows(IllegalArgumentException::class.java) { db.removeLinkedDetail(first, p, c, detail) }
            }
            assertThrows(IllegalArgumentException::class.java) { db.putLinkedDetail(first, a.id, y.id, detail, bill) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinkedDetail(first, a.id, y.id, detail) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(first, a.id, x) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(first, null, a) }
            assertThrows(IllegalArgumentException::class.java) { db.linkedPage(empty, a.id, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.deleteApp(empty) }
            val review = db.reviewLinkedEdit(first, LinkedEdit.Formula("price", LinkedLevel.DETAILS))
            val next = db.putLinkedDetail(first, a.id, x.id, detail, bill + ("price" to "0.03"))
            assertEquals(first.recordVersion + 1, next.recordVersion)
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(review) }
            assertThrows(IllegalArgumentException::class.java) { db.linkedDetailPage(first, a.id, x.id, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinkedDetail(next, a.id, x.id, detail) }
            val changed = db.linkedDetailPage(next, a.id, x.id, 0)
            assertEquals(detail.id, changed.rows.single().id)
            assertEquals("0.02", changed.total)
            val clean = db.removeLinkedDetail(next, a.id, x.id, changed.rows.single())
            assertEquals(next.recordVersion + 1, clean.recordVersion)
            assertEquals(LinkedCounts(2, 2), db.removeLinked(clean, a.id, x).linkedCounts)
            assertEquals(other, db.get(other.id))
        }
    }

    @Test fun sqliteRejectsInvalidParentsReassignmentAndOrphansAndCascadesOnlyTheDeletedApp() {
        AppStore(context, null).use { db ->
            val app = db.populated()
            val legacy = db.populated(original)
            val p = db.linkedPage(app, null, 0).rows.first().id
            val (a, b) = db.linkedPage(app, p, 0).rows
            val oldParent = db.linkedPage(legacy, null, 0).rows.first().id
            val oldChild = db.linkedPage(legacy, oldParent, 0).rows.first().id
            val saved = db.putLinkedDetail(app, p, a.id, null, bill)
            val detail = db.linkedDetailPage(saved, p, a.id, 0).rows.single()
            for ((owner, parent) in listOf(app.id to p, app.id to oldChild, legacy.id to oldChild)) {
                assertThrows(SQLiteConstraintException::class.java) {
                    db.writableDatabase.execSQL("INSERT INTO linked_details(app_id,parent_id,payload) VALUES(?,?,?)",
                        arrayOf<Any>(owner, parent, encodeRecords(listOf(bill))))
                }
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("UPDATE linked_details SET parent_id=? WHERE id=?", arrayOf<Any>(b.id, detail.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("DELETE FROM linked_rows WHERE id=?", arrayOf<Any>(a.id))
            }
            assertThrows(IllegalArgumentException::class.java) { db.putLinkedDetail(legacy, oldParent, oldChild, null, bill) }
            db.deleteApp(saved)
            assertEquals(LinkedCounts(0, 0, 0), db.readableDatabase.linkedCounts(app.id))
            assertEquals(legacy, db.get(legacy.id))
            assertTrue(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { !it.moveToFirst() })
            assertTrue(db.readableDatabase.rawQuery("SELECT 1 FROM linked_details", null).use { !it.moveToFirst() })
        }
    }

    @Test fun summariesRemainLocalToVisibleChildrenAcrossPagesAndFormulaChanges() {
        AppStore(context, null).use { db ->
            val start = db.create(nested)
            val children = List(26) { visit }
            val details = List(26) { index ->
                when (index) {
                    0 -> List(26) { bill }
                    25 -> listOf(bill + ("price" to "0.03"))
                    else -> emptyList()
                }
            }
            db.transaction(true) {
                insertLinkedArchive(start.id, requireNotNull(nested.linked), listOf(LinkedGroup(client, children, details)))
            }
            val app = db.get(start.id)
            val parents = db.linkedPage(app, null, 0)
            val p = parents.rows.single().id
            assertEquals(LinkedSummary(26, "104.00"), parents.summaries[p])
            val first = db.linkedPage(app, p, 0)
            val c = first.rows.first().id
            val next = db.linkedPage(app, p, 25)
            assertEquals("104.00", first.total)
            assertEquals("104.00", next.total)
            assertEquals(25, first.summaries.size)
            assertEquals(LinkedSummary(26, "0.26"), first.summaries[c])
            assertEquals(LinkedSummary(0, "0.00"), first.summaries[first.rows.last().id])
            assertEquals(mapOf(next.rows.single().id to LinkedSummary(1, "0.02")), next.summaries)
            val last = db.linkedDetailPage(app, p, c, 25)
            assertEquals(26, last.count)
            assertEquals("0.26", last.total)
            assertEquals(bill, last.rows.single().values)
            assertThrows(IllegalArgumentException::class.java) { db.linkedDetailPage(app, p, c, 26) }
            val clear = db.reviewLinkedEdit(app, LinkedEdit.Formula(null, LinkedLevel.DETAILS))
            assertEquals(27, clear.affected)
            assertEquals("0.28", clear.oldTotal)
            assertNull(clear.newTotal)
            val cleared = db.applyLinkedEdit(clear)
            val result = db.linkedPage(cleared, p, 0)
            assertEquals("104.00", result.total)
            assertEquals(LinkedSummary(26, null), result.summaries[c])
            assertNull(db.linkedDetailPage(cleared, p, c, 0).total)
        }
    }

    @Test fun reviewedDetailMigrationsAndEncryptedRestorePreserveDuplicateAppointmentsAndTheirDistinctInvoices() {
        AppStore(context, null).use { db ->
            val legacy = db.populated(original)
            val app = db.applyLinkedEdit(db.reviewLinkedEdit(legacy, attach))
            val p = db.linkedPage(app, null, 0).rows.first().id
            val (a, b) = db.linkedPage(app, p, 0).rows
            val first = db.putLinkedDetail(app, p, a.id, null, bill)
            val saved = db.putLinkedDetail(first, p, b.id, null, bill + ("price" to "0.03"))
            val before = db.linkedDetailPage(saved, p, a.id, 0).rows.single()
            val add = db.reviewLinkedEdit(saved, LinkedEdit.Add(LinkedLevel.DETAILS, price.copy(name = "tax"), "1"))
            assertEquals(2, add.affected)
            val added = db.applyLinkedEdit(add)
            val renamed = db.applyLinkedEdit(db.reviewLinkedEdit(added, LinkedEdit.Rename(LinkedLevel.DETAILS, "price", "fee")))
            val recalc = db.reviewLinkedEdit(renamed, LinkedEdit.Formula("fee + tax", LinkedLevel.DETAILS))
            assertEquals("0.03", recalc.oldTotal)
            assertEquals("2.04", recalc.newTotal)
            val calculated = db.applyLinkedEdit(recalc)
            val changed = db.applyLinkedEdit(db.reviewLinkedEdit(calculated, LinkedEdit.Formula(null)))
            assertEquals(LinkedCounts(2, 3, 2), changed.linkedCounts)
            assertEquals(before.copy(values = mapOf("name" to "Sample bill", "fee" to "0.01", "tax" to "1.00")),
                db.linkedDetailPage(changed, p, a.id, 0).rows.single())
            assertNull(db.linkedPage(changed, p, 0).total)
            assertEquals(LinkedSummary(1, "1.01"), db.linkedPage(changed, p, 0).summaries[a.id])
            val two = db.populated(original)
            val passphrase = "synthetic archive key".toCharArray()
            try {
                val (sealed, summary) = db.encryptedSnapshot(passphrase)
                assertEquals(4, summary.linkedParents)
                assertEquals(6, summary.linkedChildren)
                assertEquals(2, summary.linkedDetails)
                val unlock = RestoreReview.unlock(sealed, passphrase)
                assertEquals(summary, unlock.summary)
                unlock.restore(db)
                val copy = db.all().single { it.id != app.id && it.definition.linked?.details != null }
                assertEquals(changed.linkedCounts, copy.linkedCounts)
                assertEquals(db.history(app.id), db.history(copy.id))
                for (revision in db.history(copy.id)) {
                    assertEquals(db.version(app.id, revision).linked, db.version(copy.id, revision).linked)
                }
                val (fresh, other) = db.linkedPage(copy, null, 0).rows
                assertNotEquals(p, fresh.id)
                val (x, y) = db.linkedPage(copy, fresh.id, 0).rows
                assertNotEquals(a.id, x.id)
                for ((oldChild, newChild) in listOf(a.id to x.id, b.id to y.id)) {
                    val old = db.linkedDetailPage(changed, p, oldChild, 0)
                    val restored = db.linkedDetailPage(copy, fresh.id, newChild, 0)
                    assertEquals(old.total, restored.total)
                    assertNotEquals(old.rows.single().id, restored.rows.single().id)
                    assertEquals(old.rows.single().values, restored.rows.single().values)
                }
                assertEquals(LinkedSummary(0, "0.00"), db.linkedPage(copy, other.id, 0).summaries.values.single())
                assertEquals(changed, db.get(app.id))
                assertEquals(two, db.get(two.id))
            } finally {
                passphrase.fill(0.toChar())
            }
        }
    }

    @Test fun failedAttachmentAndFailedDetailMigrationRollBackTheDesignRowsAndVersions() {
        AppStore(context, null).use { db ->
            val app = db.populated()
            val legacy = db.populated(original)
            val p = db.linkedPage(app, null, 0).rows.first().id
            val c = db.linkedPage(app, p, 0).rows.first().id
            val first = db.putLinkedDetail(app, p, c, null, bill)
            val saved = db.putLinkedDetail(first, p, c, null, bill)
            val before = db.exportArchive()
            val proposal = db.reviewLinkedEdit(legacy, attach)
            db.writableDatabase.execSQL("CREATE TRIGGER deny_attachment BEFORE INSERT ON linked_detail_apps " +
                "BEGIN SELECT RAISE(ABORT,'denied'); END")
            assertThrows(IllegalStateException::class.java) { db.applyLinkedEdit(proposal) }
            assertEquals(legacy, db.get(legacy.id))
            assertEquals(listOf(1), db.history(legacy.id))
            val edit = db.reviewLinkedEdit(saved, LinkedEdit.Formula("price * 3", LinkedLevel.DETAILS))
            db.writableDatabase.execSQL("CREATE TRIGGER reject_last BEFORE UPDATE ON linked_details " +
                "WHEN NEW.id=(SELECT max(id) FROM linked_details) BEGIN SELECT RAISE(ABORT,'denied'); END")
            assertThrows(IllegalStateException::class.java) { db.applyLinkedEdit(edit) }
            assertEquals(saved, db.get(saved.id))
            assertEquals("0.02", db.linkedDetailPage(saved, p, c, 0).total)
            assertArrayEquals(before, db.exportArchive())
        }
    }
}
