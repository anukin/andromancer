package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EditRequestTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun anEditPreviewsBeforeItPreservesAndExtendsTheExistingInvoice() {
        AppStore(context, null).use { db ->
            val app = db.create(parseForm(DATED_INVOICE))
            val invoice = mapOf("customer" to "Reed", "job" to "Prints", "date" to "2026-01-02",
                "quantity" to "3.00", "price" to "1.25")
            val before = db.act(AppCall(app.id, 1, "insert", invoice))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                work.open(app.design())
                settled()
                work.edit()
                work.prompt = "Add a payment status to each invoice"
                work.propose(false)
                settled()
                assertEquals(work.error, Page.Preview, work.page)
                assertEquals(before, db.get(app.id))
                work.back()
                assertEquals(before, db.get(app.id))
                work.propose(false)
                settled()
                assertEquals(Page.Preview, work.page)
                work.confirm()
                settled()
                assertEquals(Page.Running, work.page)
                val updated = requireNotNull(work.current)
                assertEquals(app.id, updated.id)
                assertEquals(2, updated.revision)
                assertEquals(invoice + ("payment_status" to "Unknown"), updated.data.records.single())
                assertEquals(updated, db.get(app.id))
            }
        }
    }
}
