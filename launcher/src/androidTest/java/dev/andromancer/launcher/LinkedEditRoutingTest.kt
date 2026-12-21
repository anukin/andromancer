package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedEditRoutingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = BusinessBuilder("Build a studio app called Pine. Track artists and sessions with a fee. Show weekly earnings.")
        .draft!!.design

    private suspend fun CoroutineScope.idle() {
        val children = coroutineContext.job.children.toList()
        withTimeout(5000) { children.joinAll() }
    }

    @Test fun aHomeRequestOpensOnlyTheNamedCurrentDesignAndDoesNotWrite() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            db.create(design.copy(title = "Pine Hill"))
            val archive = db.exportArchive()
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                idle()
                assertTrue(work.submitCommand("Edit Pine. Add a notes field to Sessions"))
                idle()
                assertTrue("Expected the saved app editor", work.editingLinked)
                assertEquals(app.id, work.current?.id)
                assertNull(work.linkedReview)
                assertArrayEquals(archive, db.exportArchive())
            }
        }
    }

    @Test fun aMissingTargetIsConsumedLocallyWithoutCreatingADifferentApp() {
        AppStore(context, null).use { db ->
            db.create(design)
            val archive = db.exportArchive()
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                idle()
                assertTrue(work.submitCommand("Edit Pine Hill. Rename fee to price"))
                idle()
                assertNotNull(work.error)
                assertNull(work.current)
                assertFalse(work.editingLinked)
                assertArrayEquals(archive, db.exportArchive())
            }
        }
    }

    @Test fun aSchemaChangeAfterTheCatalogueWasReadRequiresReopening() {
        AppStore(context, null).use { db ->
            val first = db.create(design)
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                idle()
                val revised = db.applyLinkedEdit(db.reviewLinkedEdit(first,
                    LinkedEdit.Rename(LinkedLevel.CHILDREN, "fee", "new_fee")))
                assertTrue(work.submitCommand("Edit Pine. Rename fee to price"))
                idle()
                assertNotNull(work.error)
                assertNull(work.current)
                assertFalse(work.editingLinked)
                assertEquals(revised, db.get(first.id))
            }
        }
    }
}
