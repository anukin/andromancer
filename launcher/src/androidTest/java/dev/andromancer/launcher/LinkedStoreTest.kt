package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = LinkedSpec(
        "Customers", listOf(RecordField("name", ArgumentType.TEXT)),
        "Orders", listOf(RecordField("item", ArgumentType.TEXT), RecordField("quantity", ArgumentType.DECIMAL),
            RecordField("price", ArgumentType.DECIMAL)),
        "quantity * price",
    )
    private val title = "Customer orders"
    private val parent = mapOf("name" to "Synthetic Customer")
    private val order = mapOf("item" to "Synthetic Item", "quantity" to "0.10", "price" to "0.20")

    @Test fun duplicateNamesAreSeparateAndChildrenCannotCrossParentsOrApps() {
        AppStore(context, null).use { db ->
            val first = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val app = db.putLinked(first, null, null, parent)
            val (one, two) = db.linkedPage(app, null, 0).rows
            assertEquals(one.values, two.values)
            assertNotEquals(one.id, two.id)
            val other = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val foreign = db.linkedPage(other, null, 0).rows.single()

            val booked = db.putLinked(app, one.id, null, order)
            val child = db.linkedPage(booked, one.id, 0).rows.single()
            assertNotEquals(one.id, child.id)
            assertEquals(order, child.values)
            assertTrue(db.linkedPage(booked, two.id, 0).rows.isEmpty())
            assertEquals(LinkedCounts(2, 1), booked.linkedCounts)
            assertEquals(mapOf(one.id to LinkedSummary(1, "0.02"), two.id to LinkedSummary(0, "0.00")),
                db.linkedPage(booked, null, 0).summaries)
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(booked, two.id, child, order) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(booked, two.id, child) }
            assertThrows(IllegalArgumentException::class.java) { db.linkedPage(booked, foreign.id, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(other, one.id, null, order) }
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(booked, child.id, null, order) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(booked, null, child) }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("UPDATE linked_rows SET parent_id=? WHERE id=?", arrayOf<Any>(two.id, child.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("INSERT INTO linked_rows(app_id,parent_id,payload) VALUES(?,?,?)",
                    arrayOf<Any>(other.id, one.id, encodeRecords(listOf(order))))
            }
            assertEquals(booked, db.get(app.id))
            assertEquals(other, db.get(other.id))
        }
    }

    @Test fun staleOrInexactEditsFailAndParentsCannotBeDeletedUntilTheirChildrenAreRemoved() {
        AppStore(context, null).use { db ->
            val first = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val holder = db.linkedPage(first, null, 0).rows.single()
            val withOrder = db.putLinked(first, holder.id, null, order)
            val child = db.linkedPage(withOrder, holder.id, 0).rows.single()
            val changed = db.putLinked(withOrder, holder.id, child, order + ("price" to "0.30"))
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(withOrder, holder.id, child, order) }
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(changed, holder.id, child, order) }
            assertThrows(IllegalArgumentException::class.java) { db.linkedPage(withOrder, holder.id, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(changed, null, holder) }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("DELETE FROM linked_rows WHERE id=?", arrayOf<Any>(holder.id))
            }
            val updatedChild = db.linkedPage(changed, holder.id, 0).rows.single()
            assertEquals(child.id, updatedChild.id)
            assertEquals("0.03", db.linkedPage(changed, holder.id, 0).total)
            assertEquals(LinkedSummary(1, "0.03"), db.linkedPage(changed, null, 0).summaries[holder.id])
            val noChild = db.removeLinked(changed, holder.id, updatedChild)
            assertEquals("0.00", db.linkedPage(noChild, holder.id, 0).total)
            assertEquals(LinkedSummary(0, "0.00"), db.linkedPage(noChild, null, 0).summaries[holder.id])
            val empty = db.removeLinked(noChild, null, holder)
            assertEquals(LinkedCounts(0, 0), empty.linkedCounts)
            val replacement = db.putLinked(empty, null, null, parent)
            assertTrue(db.linkedPage(replacement, null, 0).rows.single().id > child.id)
        }
    }

    @Test fun pagesKeepAllChildCountsAndExactDecimalTotalsAcrossReopen() {
        val database = "linked-store-test-${System.nanoTime()}.db"
        val (appId, parentId) = AppStore(context, database).use { db ->
            var app = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val parentId = db.linkedPage(app, null, 0).rows.single().id
            repeat(26) { index ->
                app = db.putLinked(app, parentId, null, order + ("item" to "Order $index"))
            }
            app.id to parentId
        }
        AppStore(context, database).use { db ->
            val app = db.get(appId)
            val before = db.linkedPage(app, parentId, 0)
            val after = db.linkedPage(app, parentId, LINKED_PAGE_SIZE)
            assertEquals(25, before.rows.size)
            assertEquals(1, after.rows.size)
            assertTrue(before.rows.last().id < after.rows.single().id)
            assertEquals("Order 25", after.rows.single().values["item"])
            assertEquals(26, before.count)
            assertEquals(26, after.count)
            assertEquals("0.52", before.total)
            assertEquals("0.52", after.total)
            assertTrue(before.summaries.isEmpty())
            assertTrue(after.summaries.isEmpty())
            assertEquals(LinkedCounts(1, 26), app.linkedCounts)
            val parentPage = db.linkedPage(app, null, 0)
            assertNull(parentPage.total)
            assertEquals(mapOf(parentId to LinkedSummary(26, "0.52")), parentPage.summaries)
            assertThrows(IllegalArgumentException::class.java) { db.linkedPage(app, parentId, 1) }
        }
    }

    @Test fun deletingTheReviewedAppCascadesBothKindsOfRowsButKeepsAnotherApp() {
        AppStore(context, null).use { db ->
            val first = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val holder = db.linkedPage(first, null, 0).rows.single()
            val latest = db.putLinked(first, holder.id, null, order)
            val other = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            assertThrows(IllegalArgumentException::class.java) { db.deleteApp(first) }
            val review = DeleteReview(latest, AppLinks(false, null, null, emptyList(), null))
            assertEquals(LinkedCounts(1, 1), review.app.linkedCounts)
            assertNotEquals("Calculator · 1 design version", review.contents())
            db.deleteApp(latest)
            assertEquals(LinkedCounts(0, 0), db.readableDatabase.linkedCounts(first.id))
            assertEquals(LinkedCounts(1, 0), db.readableDatabase.linkedCounts(other.id))
            assertEquals(other, db.get(other.id))
            assertTrue(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { !it.moveToFirst() })
        }
    }

    @Test fun archiveRoundTripRecomputesTotalsAndRestoresOnlyIntoAnEmptyApp() {
        AppStore(context, null).use { db ->
            val app = db.create(linkedDefinition(title, spec))
            val groups = listOf(LinkedGroup(parent, listOf(order, order)), LinkedGroup(parent, emptyList()))
            db.transaction(true) { insertLinkedArchive(app.id, spec, groups) }
            val restored = db.get(app.id)
            val captured = db.transaction(false) { captureLinked(app.id, spec) }
            assertEquals(groups, captured)
            val copy = db.create(linkedDefinition(title, spec))
            db.transaction(true) { insertLinkedArchive(copy.id, spec, captured) }
            val current = db.get(copy.id)
            val parents = db.linkedPage(current, null, 0).rows
            assertEquals(2, parents.size)
            assertEquals("0.04", db.linkedPage(current, parents.first().id, 0).total)
            assertEquals("0.00", db.linkedPage(current, parents.last().id, 0).total)
            assertThrows(IllegalArgumentException::class.java) {
                db.transaction(true) { insertLinkedArchive(app.id, spec, captured) }
            }
            val invalid = db.create(linkedDefinition(title, spec))
            val malformed = LinkedGroup(parent, listOf(order + ("price" to "0.2")))
            assertThrows(IllegalArgumentException::class.java) {
                db.transaction(true) { insertLinkedArchive(invalid.id, spec, captured + malformed) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.transaction(true) {
                    insertLinkedArchive(invalid.id, spec, List(MAX_LINKED_PARENTS + 1) { LinkedGroup(parent, emptyList()) })
                }
            }
            val unrelated = db.create(localDefinition("Make a lap counter"))
            assertThrows(IllegalArgumentException::class.java) {
                db.transaction(true) { insertLinkedArchive(unrelated.id, spec, captured) }
            }
            assertEquals(invalid, db.get(invalid.id))
            assertEquals(restored, db.get(app.id))
        }
    }

    @Test fun aLinkedAppWithoutAFormulaStillCountsChildrenWithoutProducingATotal() {
        AppStore(context, null).use { db ->
            val app = db.putLinked(db.create(linkedDefinition(title, spec.copy(formula = null))), null, null, parent)
            val holder = db.linkedPage(app, null, 0).rows.single()
            val updated = db.putLinked(app, holder.id, null, order)
            val page = db.linkedPage(updated, holder.id, 0)
            assertEquals(1, page.count)
            assertEquals(order, page.rows.single().values)
            assertNull(page.total)
            assertTrue(page.summaries.isEmpty())
            assertEquals(mapOf(holder.id to LinkedSummary(1, null)), db.linkedPage(updated, null, 0).summaries)
        }
    }

    @Test fun summariesOnlyReadAmountsForParentsOnTheRequestedPageOfTheSelectedApp() {
        AppStore(context, null).use { db ->
            var app = db.create(linkedDefinition(title, spec))
            repeat(LINKED_PAGE_SIZE + 1) { app = db.putLinked(app, null, null, parent) }
            val first = db.linkedPage(app, null, 0)
            val visible = first.rows.first().id
            val later = db.linkedPage(app, null, LINKED_PAGE_SIZE).rows.single().id
            app = db.putLinked(app, visible, null, order)
            app = db.putLinked(app, later, null, order + ("price" to "0.30"))
            assertEquals(mapOf(later to LinkedSummary(1, "0.03")),
                db.linkedPage(app, null, LINKED_PAGE_SIZE).summaries)

            val another = db.putLinked(db.create(linkedDefinition(title, spec)), null, null, parent)
            val foreignParent = db.linkedPage(another, null, 0).rows.single().id
            val foreign = db.putLinked(another, foreignParent, null, order)
            db.writableDatabase.execSQL(
                "UPDATE linked_rows SET amount=? WHERE app_id=? AND parent_id=?",
                arrayOf<Any>("malformed amount", foreign.id, foreignParent),
            )
            db.writableDatabase.execSQL(
                "UPDATE linked_rows SET amount=? WHERE app_id=? AND parent_id=?",
                arrayOf<Any>("malformed amount", app.id, later),
            )
            db.writableDatabase.execSQL(
                "UPDATE linked_rows SET payload=? WHERE app_id=? AND parent_id=?",
                arrayOf<Any>("malformed payload", app.id, visible),
            )
            val refreshed = db.get(app.id)
            val summaries = db.linkedPage(refreshed, null, 0).summaries
            val expected = first.rows.associate { it.id to LinkedSummary(0, "0.00") } +
                (visible to LinkedSummary(1, "0.02"))
            assertEquals(expected, summaries)
            assertFalse(summaries.containsKey(later))
            assertFalse(summaries.containsKey(foreignParent))
            assertThrows(IllegalArgumentException::class.java) {
                db.linkedPage(refreshed, null, LINKED_PAGE_SIZE)
            }
        }
    }
}
