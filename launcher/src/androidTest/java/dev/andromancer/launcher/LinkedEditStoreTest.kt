package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedEditStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = RecordField("name", ArgumentType.TEXT)
    private val cost = RecordField("cost", ArgumentType.DECIMAL)
    private val spec = LinkedSpec("Clients", listOf(name), "Jobs", listOf(name, cost), "cost / 2")
    private val design = linkedDefinition("Projects", spec)
    private val parent = mapOf("name" to "Same client")
    private val job = mapOf("name" to "Job", "cost" to "0.01")
    private val extra = LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("fee", ArgumentType.DECIMAL), "2")
    private val rename = LinkedEdit.Rename(LinkedLevel.CHILDREN, "cost", "price")

    private fun AppStore.populated(): SavedApp {
        val app = create(design)
        transaction(true) {
            insertLinkedArchive(app.id, spec, listOf(
                LinkedGroup(parent, listOf(job)), LinkedGroup(parent, listOf(job + ("name" to "Other"))),
            ))
        }
        return get(app.id)
    }

    @Test fun reviewsAreReadOnlyAndEditsPreserveExactIdsRelationshipsAndUnrelatedApps() {
        AppStore(context, null).use { db ->
            val start = db.populated()
            val other = db.populated()
            val parents = db.linkedPage(start, null, 0).rows
            val children = parents.map { db.linkedPage(start, it.id, 0).rows.single() }
            val key = db.shortcutFor(start.design())
            val initial = db.exportArchive()
            val change = db.reviewLinkedEdit(start, extra)
            assertEquals(extra.copy(initial = "2.00"), change.edit)
            assertEquals(2, change.affected)
            assertEquals("0.02", change.oldTotal)
            assertEquals("0.02", change.newTotal)
            assertArrayEquals(initial, db.exportArchive())
            assertEquals(start, db.get(start.id))
            assertThrows(IllegalArgumentException::class.java) { db.edit(start.id, 1, change.after) }
            val extended = db.applyLinkedEdit(change)
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(change) }
            assertThrows(IllegalArgumentException::class.java) { db.restore(start.id, extended.revision, 1) }
            val renamed = db.applyLinkedEdit(db.reviewLinkedEdit(extended, rename))
            assertEquals("price / 2", renamed.definition.linked?.formula)
            val parentEdit = db.reviewLinkedEdit(renamed, LinkedEdit.Add(
                LinkedLevel.PARENTS, RecordField("city", ArgumentType.TEXT), "  Here  "))
            assertEquals(2, parentEdit.affected)
            assertEquals("Here", (parentEdit.edit as LinkedEdit.Add).initial)
            val cities = db.applyLinkedEdit(parentEdit)
            val labels = db.applyLinkedEdit(db.reviewLinkedEdit(cities,
                LinkedEdit.Rename(LinkedLevel.PARENTS, "name", "client")))
            val formula = db.reviewLinkedEdit(labels, LinkedEdit.Formula("price / 2 + fee"))
            assertEquals("0.02", formula.oldTotal)
            assertEquals("4.02", formula.newTotal)
            val final = db.applyLinkedEdit(formula)
            assertEquals(final, db.openShortcut(key))
            assertEquals(start.id, final.id)
            assertEquals((6 downTo 1).toList(), db.history(start.id))
            assertEquals(design, db.version(start.id, 1))
            assertEquals(parents.map { it.copy(values = mapOf("client" to "Same client", "city" to "Here")) },
                db.linkedPage(final, null, 0).rows)
            for ((index, holder) in parents.withIndex()) {
                val rows = db.linkedPage(final, holder.id, 0)
                val original = children[index]
                assertEquals(original.copy(values = original.values - "cost" + mapOf("price" to "0.01", "fee" to "2.00")),
                    rows.rows.single())
                assertEquals("2.01", rows.total)
            }
            val clear = db.reviewLinkedEdit(final, LinkedEdit.Formula(null))
            assertNull(clear.newTotal)
            val cleared = db.applyLinkedEdit(clear)
            assertNull(db.linkedPage(cleared, parents.first().id, 0).total)
            assertNull(cleared.definition.linked?.formula)
            assertEquals(other, db.get(other.id))
            assertEquals(job, db.linkedPage(other, db.linkedPage(other, null, 0).rows.first().id, 0).rows.single().values)
            assertTrue(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { !it.moveToFirst() })
        }
    }

    @Test fun emptyScreensHaveExactZeroTotalsAndDefaultsAndFormulasStillRequireValidation() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            val clear = db.reviewLinkedEdit(app, LinkedEdit.Formula(null))
            assertEquals(0, clear.affected)
            assertEquals("0.00", clear.oldTotal)
            assertNull(clear.newTotal)
            assertThrows(IllegalArgumentException::class.java) { db.reviewLinkedEdit(app, extra.copy(initial = "-1")) }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(app, LinkedEdit.Formula("cost + unknown"))
            }
            val cleared = db.applyLinkedEdit(clear)
            val restore = db.reviewLinkedEdit(cleared, LinkedEdit.Formula("cost"))
            assertNull(restore.oldTotal)
            assertEquals("0.00", restore.newTotal)
            assertEquals(3, db.applyLinkedEdit(restore).revision)
        }
    }

    @Test fun forgedAndStaleReviewsCannotMigrateRowsOrOverwriteASubsequentRevision() {
        AppStore(context, null).use { db ->
            val app = db.populated()
            val other = db.populated()
            val edit = db.reviewLinkedEdit(app, extra)
            val original = db.exportArchive()
            for (bad in listOf(edit.copy(edit = extra.copy(initial = "3.00")), edit.copy(before = other),
                edit.copy(after = design), edit.copy(affected = 1), edit.copy(newTotal = "0.00"))) {
                assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(bad) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(app, LinkedEdit.Formula("cost / (cost - 0.01)"))
            }
            assertArrayEquals(original, db.exportArchive())
            val holder = db.linkedPage(app, null, 0).rows.first()
            val row = db.linkedPage(app, holder.id, 0).rows.single()
            val updated = db.putLinked(app, holder.id, row, job + ("name" to "Same amount"))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(edit) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewLinkedEdit(app, extra) }
            val review = db.reviewLinkedEdit(updated, extra)
            val changed = db.edit(updated.id, updated.revision, design.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(review) }
            assertEquals(changed, db.get(app.id))
            assertEquals(other, db.get(other.id))
            assertEquals("Same amount", db.linkedPage(changed, holder.id, 0).rows.single().values["name"])
        }
    }

    @Test fun migrationAcrossBatchesChecksVersionCapacityAndPreservesLargeDecimalTotalsExactly() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            val large = job + ("cost" to "999999999.99")
            db.transaction(true) {
                insertLinkedArchive(app.id, spec, listOf(LinkedGroup(parent, List(101) { large })))
            }
            val edit = LinkedEdit.Formula("cost * cost")
            val before = db.get(app.id)
            val review = db.reviewLinkedEdit(before, edit)
            assertEquals(101, review.affected)
            assertEquals("50500000000.00", review.oldTotal)
            assertEquals("100999999997980000000.00", review.newTotal)
            val applied = db.applyLinkedEdit(review)
            assertEquals(before.recordVersion + 101, applied.recordVersion)
            val holder = db.linkedPage(applied, null, 0).rows.single()
            assertEquals(review.newTotal, db.linkedPage(applied, holder.id, 0).total)
            assertEquals(large, db.linkedPage(applied, holder.id, 100).rows.single().values)
            db.writableDatabase.execSQL("UPDATE apps SET record_version=? WHERE id=?",
                arrayOf<Any>(Long.MAX_VALUE - 100, applied.id))
            val full = db.get(app.id)
            assertThrows(IllegalArgumentException::class.java) { db.reviewLinkedEdit(full, rename) }
            assertEquals(full, db.get(app.id))
        }
    }

    @Test fun failureInALaterBatchRollsBackEarlierPayloadsAmountsVersionsAndHistory() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            db.transaction(true) {
                insertLinkedArchive(app.id, spec, listOf(LinkedGroup(parent, List(105) { job })))
            }
            val before = db.get(app.id)
            val initial = db.exportArchive()
            db.writableDatabase.execSQL("""CREATE TRIGGER reject_last BEFORE UPDATE ON linked_rows
                WHEN NEW.id = (SELECT MAX(id) FROM linked_rows)
                BEGIN SELECT RAISE(ABORT,'test failure'); END""")
            for (edit in listOf(rename, LinkedEdit.Formula("cost * 3"))) {
                val review = db.reviewLinkedEdit(before, edit)
                assertEquals(105, review.affected)
                assertEquals("1.05", review.oldTotal)
                assertThrows(IllegalStateException::class.java) { db.applyLinkedEdit(review) }
                assertEquals(listOf(1), db.history(app.id))
                assertEquals(before, db.get(app.id))
                assertArrayEquals(initial, db.exportArchive())
            }
        }
    }

    @Test fun encryptedBackupRestoresEditedDesignHistoryAndRecomputesAmountsAsFreshCopies() {
        AppStore(context, null).use { db ->
            val app = db.populated()
            val added = db.applyLinkedEdit(db.reviewLinkedEdit(app, extra))
            val renamed = db.applyLinkedEdit(db.reviewLinkedEdit(added, rename))
            val changed = db.applyLinkedEdit(db.reviewLinkedEdit(renamed, LinkedEdit.Formula("price + fee")))
            val passphrase = "synthetic archive key".toCharArray()
            try {
                val (encrypted, summary) = db.encryptedSnapshot(passphrase)
                val review = RestoreReview.unlock(encrypted, passphrase)
                assertEquals(summary, review.summary)
                review.restore(db)
                val copy = db.all().single { it.id != changed.id }
                assertEquals(db.history(app.id), db.history(copy.id))
                for (revision in db.history(copy.id)) {
                    assertEquals(db.version(app.id, revision).linked, db.version(copy.id, revision).linked)
                }
                val originals = db.linkedPage(changed, null, 0).rows
                val copies = db.linkedPage(copy, null, 0).rows
                assertEquals(2, copies.size)
                for ((saved, fresh) in originals.zip(copies)) {
                    assertNotEquals(saved.id, fresh.id)
                    assertEquals(saved.values, fresh.values)
                    val old = db.linkedPage(changed, saved.id, 0).rows.single()
                    val restored = db.linkedPage(copy, fresh.id, 0)
                    assertEquals("2.01", restored.total)
                    assertNotEquals(old.id, restored.rows.single().id)
                    assertEquals(old.values, restored.rows.single().values)
                }
                assertEquals(changed, db.get(changed.id))
            } finally {
                passphrase.fill(0.toChar())
            }
        }
    }
}
