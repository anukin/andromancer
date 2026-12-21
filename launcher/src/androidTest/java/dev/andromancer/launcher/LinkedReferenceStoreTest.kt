package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedReferenceStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = linkedDefinition("Studio", LinkedSpec(
        "Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", listOf(RecordField("service", ArgumentType.TEXT), RecordField("fee", ArgumentType.DECIMAL)), "fee",
    ))
    private val client = mapOf("name" to "Same name")
    private val visit = mapOf("service" to "Trim", "fee" to "12.50")

    private data class Records(val app: SavedApp, val owner: LinkedRow, val child: LinkedRow,
        val sameName: LinkedRow, val third: LinkedRow)

    private fun AppStore.populate(): Records {
        var app = create(design)
        app = applyLinkedEdit(reviewLinkedEdit(app, LinkedEdit.Reference("Referred by")))
        repeat(3) { app = putLinked(app, null, null, client) }
        val (owner, sameName, third) = linkedPage(app, null, 0).rows
        app = putLinked(app, owner.id, null, visit)
        val child = linkedPage(app, owner.id, 0).rows.single()
        return Records(app, owner, child, sameName, third)
    }

    private fun AppStore.refs(app: SavedApp) = transaction(false) { linkedReferences(app.id) }

    @Test fun linkReplaceAndUnlinkByIdLeaveOriginalOwnershipAndTotalsIntact() {
        AppStore(context, null).use { db ->
            val (app, owner, child, sameName, third) = db.populate()
            assertEquals(owner.values, sameName.values)
            val review = db.reviewLinkedReference(app, owner.id, child, sameName)
            assertEquals(app, review.app)
            assertEquals(owner.id, review.owner)
            assertEquals(child, review.child)
            assertNull(review.before)
            assertEquals(sameName, review.target)
            assertTrue(db.refs(app).isEmpty())

            val linked = db.applyLinkedReference(review)
            assertEquals(app.recordVersion + 1, linked.recordVersion)
            assertEquals(mapOf(child.id to sameName.id), db.refs(linked))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedReference(review) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewLinkedReference(linked, owner.id, child, sameName) }

            val change = db.reviewLinkedReference(linked, owner.id, child, third)
            assertEquals(sameName, change.before)
            val changed = db.applyLinkedReference(change)
            assertEquals(linked.recordVersion + 1, changed.recordVersion)
            assertEquals(mapOf(child.id to third.id), db.refs(changed))
            val removal = db.reviewLinkedReference(changed, owner.id, child, null)
            assertEquals(third, removal.before)
            val unlinked = db.applyLinkedReference(removal)
            assertEquals(changed.recordVersion + 1, unlinked.recordVersion)
            assertTrue(db.refs(unlinked).isEmpty())
            assertEquals(app.linkedCounts, unlinked.linkedCounts)
            assertEquals(listOf(child), db.linkedPage(unlinked, owner.id, 0).rows)
            assertEquals("12.50", db.linkedPage(unlinked, owner.id, 0).total)
            assertTrue(db.linkedPage(unlinked, sameName.id, 0).rows.isEmpty())
            assertTrue(db.linkedPage(unlinked, third.id, 0).rows.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { db.reviewLinkedReference(unlinked, owner.id, child, null) }
        }
    }

    @Test fun scopesRolesAndExactPayloadsAreCheckedBeforeAnyWrite() {
        AppStore(context, null).use { db ->
            val (app, owner, child, sameName) = db.populate()
            val foreign = db.populate()
            val withoutRole = db.create(design)
            for ((wrongOwner, wrongChild, wrongTarget) in listOf(
                Triple(sameName.id, child, sameName), Triple(owner.id, owner, sameName),
                Triple(owner.id, foreign.child, sameName), Triple(owner.id, child, foreign.sameName),
                Triple(owner.id, child, owner), Triple(owner.id, child, child),
                Triple(owner.id, child.copy(values = visit + ("fee" to "0.00")), sameName),
                Triple(owner.id, child, sameName.copy(values = mapOf("name" to "Another name"))),
            )) assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedReference(app, wrongOwner, wrongChild, wrongTarget)
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedReference(withoutRole, owner.id, child, sameName)
            }
            for ((wrongChild, wrongTarget) in listOf(owner.id to sameName.id, foreign.child.id to sameName.id,
                child.id to owner.id, child.id to foreign.sameName.id, child.id to child.id)) {
                assertThrows(SQLiteConstraintException::class.java) {
                    db.writableDatabase.execSQL("INSERT INTO linked_references(app_id,child_id,target_id) VALUES(?,?,?)",
                        arrayOf(app.id, wrongChild, wrongTarget))
                }
            }
            assertEquals(app, db.get(app.id))
            assertTrue(db.refs(app).isEmpty())
            assertEquals(foreign.app, db.get(foreign.app.id))
            assertTrue(db.refs(foreign.app).isEmpty())
        }
    }

    @Test fun endpointRenamePreservesLinksAndInvalidatesOtherPendingReviews() {
        AppStore(context, null).use { db ->
            val (app, owner, child, sameName, third) = db.populate()
            val first = db.reviewLinkedReference(app, owner.id, child, sameName)
            AppStore(context, null).use { other ->
                assertThrows(IllegalArgumentException::class.java) { other.applyLinkedReference(first) }
            }
            val linked = db.applyLinkedReference(first)
            val pending = db.reviewLinkedReference(linked, owner.id, child, third)
            val renamed = db.putLinked(linked, null, sameName, mapOf("name" to "Renamed client"))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedReference(pending) }
            assertEquals(mapOf(child.id to sameName.id), db.refs(renamed))
            val afterName = db.linkedPage(renamed, null, 0).rows.single { it.id == sameName.id }
            val removal = db.reviewLinkedReference(renamed, owner.id, child, null)
            assertEquals(afterName, removal.before)

            val fieldRename = LinkedEdit.Rename(LinkedLevel.PARENTS, "name", "client")
            val revised = db.applyLinkedEdit(db.reviewLinkedEdit(renamed, fieldRename))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedReference(removal) }
            assertEquals(mapOf(child.id to sameName.id), db.refs(revised))
            assertEquals(mapOf("client" to "Renamed client"),
                db.reviewLinkedReference(revised, owner.id, child, null).before?.values)
        }
    }

    @Test fun targetAndRoleAreProtectedWhileSourceAndWholeAppDeletesCascade() {
        AppStore(context, null).use { db ->
            val (app, owner, child, sameName) = db.populate()
            val other = db.populate()
            val linked = db.applyLinkedReference(db.reviewLinkedReference(app, owner.id, child, sameName))
            val unrelated = db.applyLinkedReference(db.reviewLinkedReference(other.app, other.owner.id, other.child, other.sameName))
            assertThrows(IllegalArgumentException::class.java) { db.removeLinked(linked, null, sameName) }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(linked, LinkedEdit.Reference(null))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                db.writableDatabase.execSQL("DELETE FROM linked_rows WHERE app_id=? AND id=?", arrayOf(app.id, sameName.id))
            }
            assertEquals(linked, db.get(app.id))
            assertEquals(mapOf(child.id to sameName.id), db.refs(linked))

            val noChild = db.removeLinked(linked, owner.id, child)
            assertEquals(linked.recordVersion + 2, noChild.recordVersion)
            assertTrue(db.refs(noChild).isEmpty())
            val noTarget = db.removeLinked(noChild, null, sameName)
            assertEquals(LinkedCounts(2, 0), noTarget.linkedCounts)
            val roleRemoved = db.applyLinkedEdit(db.reviewLinkedEdit(noTarget, LinkedEdit.Reference(null)))
            assertNull(roleRemoved.definition.linked?.reference)

            val last = db.populate()
            val lastLinked = db.applyLinkedReference(db.reviewLinkedReference(last.app, last.owner.id, last.child, last.sameName))
            db.deleteApp(lastLinked)
            assertThrows(IllegalArgumentException::class.java) { db.get(last.app.id) }
            assertTrue(db.refs(last.app).isEmpty())
            assertEquals(unrelated, db.get(other.app.id))
            assertEquals(mapOf(other.child.id to other.sameName.id), db.refs(unrelated))
        }
    }
}
