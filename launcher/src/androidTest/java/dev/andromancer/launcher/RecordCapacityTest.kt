package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordCapacityTest {
    @Test fun theHundredAndFirstEntryIsSavedAndIncludedInTheTotal() {
        AppStore(InstrumentationRegistry.getInstrumentation().targetContext, null).use { store ->
            val app = store.create(expenseTracker())
            val row = mapOf("amount" to "1.25", "category" to "Freight", "date" to "2026-01-01")
            repeat(101) { store.invoke(AppCall(app.id, 1, "insert", row)) }
            assertEquals(ActionResult.Count(101), store.invoke(AppCall(app.id, 1, "count")))
            assertEquals(ActionResult.Sum("amount", "126.25"),
                store.invoke(AppCall(app.id, 1, "sum", mapOf("field" to "amount"))))
        }
    }
}
