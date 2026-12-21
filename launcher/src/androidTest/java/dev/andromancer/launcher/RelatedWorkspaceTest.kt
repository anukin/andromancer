package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RelatedWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prompt = "Create a business app called Birch. Track customers and jobs with a fee. Keep invoices. " +
        "Add a list called Parts under Jobs with item, quantity and price. Total quantity times price per job. " +
        "Add a list called Batches under Parts with lot and date. Add a list called Vehicles under Customers with name and code."
    private val definition = BusinessBuilder(prompt).draft!!.design
    private suspend fun CoroutineScope.idle() {
        val children = coroutineContext.job.children.toList()
        withTimeout(5000) { children.joinAll() }
    }

    @Test fun syntheticProofExercisesTheBranchesWithoutInsertingAnythingInTheApprovedDesign() {
        val checked = probeBusiness(context, definition)
        assertTrue("Related records and their owners checked" in checked.checks)
        val invoices = BusinessBuilder("Make a business app. Track customers and jobs with a fee. " +
            "Create invoices automatically. Add a list called Notes under Invoices with label and date.")
            .draft!!.design
        assertTrue("Related records and their owners checked" in probeBusiness(context, invoices).checks)
        AppStore(context, null).use { db ->
            assertEquals(LinkedCounts(0, 0, 0, 0), db.create(definition).linkedCounts)
        }
    }

    @Test fun aReviewCannotBeCopiedOrUsedAfterLeavingAndEachWriteKeepsJobPricingUnchanged() {
        AppStore(context, null).use { db ->
            val first = db.putLinked(db.create(definition), null, null, mapOf("name" to "Jun Example"))
            val customer = db.linkedPage(first, null, 0).rows.single()
            val app = db.putLinked(first, customer.id, null,
                mapOf("description" to "Brakes", "date" to "2028-05-11", "status" to "completed", "fee" to "87.50"))
            val job = db.linkedPage(app, customer.id, 0).rows.single()
            val parent = RelatedOwner(1, job.id)
            val part = mutableMapOf("item" to "Pad", "quantity" to "2", "price" to "12.25")
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                idle()
                work.open(app.design())
                idle()
                val source = requireNotNull(work.current)
                work.reviewRelated(source, 3, parent, null, part)
                idle()
                val abandoned = requireNotNull(work.relatedReview)
                assertEquals("24.50", abandoned.amount)
                work.endConversation()
                work.saveRelated(abandoned) { fail("Accepted an expired preview") }
                assertFalse(work.saving)
                assertEquals(0, db.get(app.id).linkedCounts!!.related)
                work.reviewRelated(source, 3, parent, null, part)
                part["price"] = "100"
                idle()
                val review = requireNotNull(work.relatedReview)
                assertEquals("24.50", review.amount)
                work.saveRelated(review.copy()) { fail("Accepted a copied review") }
                assertFalse(work.saving)
                work.saveRelated(review) {}
                idle()
                val saved = requireNotNull(work.current)
                assertEquals(1, saved.linkedCounts!!.related)
                assertEquals("87.50", db.linkedPage(saved, customer.id, 0).total)
                assertEquals("24.50", db.relatedPage(saved, 3, parent, 0).total)
                assertEquals("24.50", db.relatedPage(db.get(app.id), 3, parent, 0).total)
            }
        }
    }
}
