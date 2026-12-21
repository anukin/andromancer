package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class OfferWorkspaceTest {
    private val fields = listOf(RecordField("service", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
        RecordField("status", ArgumentType.TEXT), RecordField("fee", ArgumentType.DECIMAL))
    private val spec = LinkedSpec("Customers", listOf(RecordField("name", ArgumentType.TEXT)), "Jobs", fields, "fee")
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() {
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
    }

    @Test fun workflowRequiresCurrentAppAndExplicitReviewAndNeverAppliesCopiedOrCancelledTerms() {
        AppStore(context, null).use { db ->
            val first = db.create(linkedDefinition("Shop", spec))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                work.open(first.design())
                settled()
                val current = requireNotNull(work.current)
                work.reviewOffer(current, 2, "0")
                settled()
                assertFalse(work.editingLinked)
                assertNull(work.linkedReview)
                assertNotNull(work.error)
                work.reviewOffer(current, 2, "10")
                settled()
                val cancelled = requireNotNull(work.linkedReview)
                assertTrue(work.editingLinked)
                assertEquals(first, db.get(first.id))
                work.dismissLinkedReview(close = true)
                work.applyLinkedEdit(cancelled)
                settled()
                assertEquals(first, db.get(first.id))

                work.reviewOffer(current, 3, "5")
                settled()
                val ready = requireNotNull(work.linkedReview)
                work.applyLinkedEdit(ready.copy())
                settled()
                assertEquals(first, db.get(first.id))
                work.applyLinkedEdit(ready)
                settled()
                val updated = requireNotNull(work.current)
                assertEquals(2, updated.revision)
                assertEquals(3, updated.definition.linked?.repeatOffer?.every)
                assertEquals("5.00", updated.definition.linked?.repeatOffer?.amount)
                assertFalse(work.editingLinked)
                work.reviewOffer(current, 1, "20")
                settled()
                assertNull(work.linkedReview)
                assertEquals(updated, db.get(first.id))
            }
        }
    }

    @Test fun invalidTotalsCannotPartiallyMigrateAnExistingBook() {
        AppStore(context, null).use { db ->
            val source = spec.copy(formula = "fee - cost", childFields = fields + RecordField("cost", ArgumentType.DECIMAL))
            var app = db.create(linkedDefinition("Sales", source))
            app = db.putLinked(app, null, null, mapOf("name" to "Sample"))
            val owner = db.linkedPage(app, null, 0).rows.single()
            for (n in 0..101) app = db.putLinked(app, owner.id, null, mapOf("service" to "Job",
                "date" to "2026-01-01", "status" to "completed", "fee" to "10", "cost" to if (n == 101) "12" else "1"))
            val saved = db.exportArchive()
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(app, source.offerEdit(2, "20"))
            }
            assertArrayEquals(saved, db.exportArchive())
        }
    }
}
