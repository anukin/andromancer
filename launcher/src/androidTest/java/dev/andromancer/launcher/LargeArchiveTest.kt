package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LargeArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun invoiceFormsWithMetricsAreExportedInFullAndRestoredWithExactTotals() {
        AppStore(context, null).use { db ->
            val saved = db.create(parseForm(DATED_INVOICE))
            val line = mapOf("customer" to "Synthetic Client", "job" to "Trim", "date" to "2028-02-29",
                "quantity" to "1.00", "price" to "4.25")
            repeat(101) { db.invoke(AppCall(saved.id, 1, "insert", line)) }
            val before = db.get(saved.id)
            assertEquals(101, before.entryCount)
            assertEquals("429.25", requireNotNull(before.overview).metrics.values.single())
            val bytes = db.exportArchive()
            assertEquals(101, inspectArchive(bytes).entries)
            db.restoreArchive(bytes)
            val restored = db.all().single { it.id != saved.id }
            assertEquals(101, restored.entryCount)
            assertEquals("429.25", requireNotNull(restored.overview).metrics.values.single())
            assertEquals(202, inspectArchive(db.exportArchive()).entries)
            assertEquals(before, db.get(saved.id))
        }
    }
}
