package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RelatedStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val title = RecordField("label", ArgumentType.TEXT)
    private val amount = RecordField("amount", ArgumentType.DECIMAL)
    private val extras = RelatedScreen("Items", 0, listOf(title, amount), "amount * 2")
    private val base = LinkedSpec("Owners", listOf(title), "Visits", listOf(title))

    private fun item(label: String, value: String) = mapOf("label" to label, "amount" to value)

    @Test fun attachmentInstallsStorageOnlyOnApplyAndLeavesLegacyOwnersUntouched() {
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(linkedDefinition("Example", base)), null, null, mapOf("label" to "Aster"))
            val original = db.linkedPage(app, null, 0)
            assertFalse(db.readableDatabase.hasRelatedStorage())
            assertFalse(db.readableDatabase.rawQuery("SELECT 1 FROM sqlite_master WHERE name='linked_details'", null)
                .use { it.moveToFirst() })
            val review = db.reviewLinkedEdit(app, LinkedEdit.Related(extras))
            assertEquals(0, review.affected)
            assertFalse(db.readableDatabase.hasRelatedStorage())
            val before = app
            app = db.applyLinkedEdit(review)
            assertEquals(before.recordVersion, app.recordVersion)
            assertEquals(before.linkedCounts, app.linkedCounts)
            assertEquals(original, db.linkedPage(app, null, 0))
            assertNull(app.definition.linked?.details)
            val owner = RelatedOwner(0, original.rows.single().id)
            assertEquals(LinkedPage(emptyList(), 0, "0.00"), db.relatedPage(app, 3, owner, 0))
            assertThrows(IllegalArgumentException::class.java) { db.relatedPage(before, 3, owner, 0) }
        }
    }

    @Test fun reviewBindsOwnerSnapshotsAndChangeForEachMutation() {
        AppStore(context, null).use { db ->
            val definition = linkedDefinition("Example", base.copy(related = listOf(extras)))
            var app = db.create(definition)
            app = db.putLinked(app, null, null, mapOf("label" to "Aster"))
            app = db.putLinked(app, null, null, mapOf("label" to "Birch"))
            val ids = db.linkedPage(app, null, 0).rows.map { it.id }
            val owner = RelatedOwner(0, ids.first())
            val sibling = RelatedOwner(0, ids.last())
            val input = item("Paper", "1.25").toMutableMap()
            val create = db.reviewRelated(app, 3, owner, null, input)
            input["amount"] = "99.00"
            assertEquals("2.50", create.amount)
            assertThrows(IllegalArgumentException::class.java) { db.applyRelated(create.copy()) }
            AppStore(context, null).use { other ->
                other.create(definition)
                assertThrows(IllegalArgumentException::class.java) { other.applyRelated(create) }
            }
            app = db.applyRelated(create)
            assertEquals(create.app.recordVersion + 1, app.recordVersion)
            assertEquals(LinkedCounts(2, 0, related = 1), app.linkedCounts)
            val page = db.relatedPage(app, 3, owner, 0)
            val record = page.rows.single()
            assertEquals(owner.id, record.id) // IDs overlap across the physical tables.
            assertEquals(item("Paper", "1.25"), record.values)
            assertEquals("2.50", page.total)
            assertTrue(db.relatedPage(app, 3, sibling, 0).rows.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { db.applyRelated(create) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewRelated(app, 3, sibling, record, null) }
            assertThrows(IllegalArgumentException::class.java) { db.relatedPage(app, 3, RelatedOwner(1, owner.id), 0) }

            val update = db.reviewRelated(app, 3, owner, record, item("Paper", "2"))
            assertEquals("4.00", update.amount)
            app = db.applyRelated(update)
            val updated = db.relatedPage(app, 3, owner, 0).rows.single()
            assertEquals(record.id, updated.id)
            assertEquals(item("Paper", "2.00"), updated.values)
            assertThrows(IllegalArgumentException::class.java) { db.reviewRelated(app, 3, owner, record, null) }
            val remove = db.reviewRelated(app, 3, owner, updated, null)
            app = db.applyRelated(remove)
            assertEquals(0, app.linkedCounts?.related)
            assertEquals(LinkedPage(emptyList(), 0, "0.00"), db.relatedPage(app, 3, owner, 0))
        }
    }

    @Test fun ownerConstraintsRejectCrossAppAndNonemptyDeletesButWholeAppCascades() {
        AppStore(context, null).use { db ->
            val spec = base.copy(details = LinkedDetails("Invoices", listOf(title)), related = listOf(
                extras.copy(owner = 2), RelatedScreen("Notes", 3, listOf(title)), RelatedScreen("Follow ups", 1, listOf(title)),
            ))
            var app = db.putLinked(db.create(linkedDefinition("Example", spec)), null, null, mapOf("label" to "Aster"))
            val parent = db.linkedPage(app, null, 0).rows.single()
            app = db.putLinked(app, parent.id, null, mapOf("label" to "Visit"))
            val visit = db.linkedPage(app, parent.id, 0).rows.single()
            app = db.putLinkedDetail(app, parent.id, visit.id, null, mapOf("label" to "Invoice"))
            val invoice = db.linkedDetailPage(app, parent.id, visit.id, 0).rows.single()
            val bill = RelatedOwner(2, invoice.id)
            app = db.applyRelated(db.reviewRelated(app, 3, bill, null, item("Paper", "1")))
            val paper = db.relatedPage(app, 3, bill, 0).rows.single()
            app = db.applyRelated(db.reviewRelated(app, 4, RelatedOwner(3, paper.id), null, mapOf("label" to "Review")))
            app = db.applyRelated(db.reviewRelated(app, 5, RelatedOwner(1, visit.id), null, mapOf("label" to "Call")))
            assertEquals(3, app.linkedCounts?.related)

            var other = db.putLinked(db.create(linkedDefinition("Other example", spec)), null, null, mapOf("label" to "Birch"))
            val otherParent = db.linkedPage(other, null, 0).rows.single().id
            other = db.putLinked(other, otherParent, null, mapOf("label" to "Other visit"))
            val otherVisit = db.linkedPage(other, otherParent, 0).rows.single().id
            assertThrows(IllegalArgumentException::class.java) { db.relatedPage(other, 3, bill, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewRelated(app, 3, bill, paper, null) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinkedDetail(app, parent.id, visit.id, invoice) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(app, parent.id, visit) }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("DELETE FROM linked_details WHERE app_id=? AND id=?", arrayOf(app.id, invoice.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("UPDATE related_rows SET detail_owner_id=? WHERE app_id=? AND id=?",
                    arrayOf(invoice.id + 1, app.id, paper.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("""INSERT INTO related_rows(app_id,screen,owner_screen,legacy_owner_id,payload)
                    VALUES(?,5,1,?,?)""", arrayOf<Any>(app.id, otherVisit, encodeRecords(listOf(mapOf("label" to "Other")))))
            }
            db.deleteApp(app)
            assertEquals(LinkedCounts(0, 0), db.readableDatabase.linkedCounts(app.id))
            assertEquals(other, db.get(other.id))
            assertFalse(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { it.moveToFirst() })
        }
    }

    @Test fun pagingAndTotalsIncludeEveryRowOfOnlyTheRequestedOwner() {
        AppStore(context, null).use { db ->
            val definition = linkedDefinition("Example", base.copy(related = listOf(extras)))
            var app = db.create(definition)
            app = db.putLinked(app, null, null, mapOf("label" to "Aster"))
            app = db.putLinked(app, null, null, mapOf("label" to "Birch"))
            val (first, second) = db.linkedPage(app, null, 0).rows.map { RelatedOwner(0, it.id) }
            val id = app.id
            val spec = requireNotNull(app.definition.linked)
            db.transaction(true) {
                repeat(26) { insertRelated(id, spec, 3, first, item("Paper $it", "1.00")) }
                insertRelated(id, spec, 3, second, item("Other", "10.00"))
            }
            app = db.get(id)
            val firstPage = db.relatedPage(app, 3, first, 0)
            val nextPage = db.relatedPage(app, 3, first, 25)
            assertEquals(25, firstPage.rows.size)
            assertEquals("Paper 25", nextPage.rows.single().values["label"])
            assertEquals(26, firstPage.count)
            assertEquals(26, nextPage.count)
            assertEquals("52.00", firstPage.total)
            assertEquals("52.00", nextPage.total)
            assertEquals("20.00", db.relatedPage(app, 3, second, 0).total)
            assertThrows(IllegalArgumentException::class.java) { db.relatedPage(app, 3, first, 23) }
        }
    }

    @Test fun capacityIsPerScreenAndCorrectionsRemainPossibleAtTheLimit() {
        AppStore(context, null).use { db ->
            val design = linkedDefinition("Capacity", base.copy(related = listOf(extras.copy(formula = null),
                RelatedScreen("Notes", 0, listOf(title)))))
            var app = db.putLinked(db.create(design), null, null, mapOf("label" to "Aster"))
            val owner = RelatedOwner(0, db.linkedPage(app, null, 0).rows.single().id)
            db.transaction(true) {
                execSQL("""WITH RECURSIVE seed(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seed WHERE n<?)
                    INSERT INTO related_rows(app_id,screen,owner_screen,legacy_owner_id,payload)
                    SELECT ?,3,0,?,? FROM seed""", arrayOf<Any>(MAX_RELATED_ROWS, app.id, owner.id,
                    encodeRecords(listOf(item("Paper", "1.00")))))
            }
            app = db.get(app.id)
            assertEquals(MAX_RELATED_ROWS, app.linkedCounts?.related)
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewRelated(app, 3, owner, null, item("Additional", "2.00"))
            }
            val first = db.relatedPage(app, 3, owner, 0).rows.first()
            app = db.applyRelated(db.reviewRelated(app, 3, owner, first, item("Corrected", "2.00")))
            assertEquals("Corrected", db.relatedPage(app, 3, owner, 0).rows.first().values["label"])
            app = db.applyRelated(db.reviewRelated(app, 4, owner, null, mapOf("label" to "Also review")))
            assertEquals(MAX_RELATED_ROWS + 1, app.linkedCounts?.related)
        }
    }
}
