package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class StockCapacityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = parseForm("Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)")

    @Test fun theItemAndItsHistoryMustFitInTheBackupTogether() {
        AppStore(context, null).use { db ->
            val app = db.create(design)
            val added = db.act(AppCall(app.id, 1, "insert", mapOf("item" to "Lamp", "units" to "1")))
            val item = db.stockItems(added).items.single()
            // Fill the history with alternating receipts and sales in a single test transaction.
            // One item plus its opening plus an even number of events reaches the shared limit.
            db.transaction(true) {
                execSQL("""WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < ?)
                    INSERT INTO stock_movements(app_id,item_id,kind,day,delta,balance)
                    SELECT ?,?,CASE n%2 WHEN 1 THEN 'RECEIVED' ELSE 'SOLD' END,'2026-02-01',
                    CASE n%2 WHEN 1 THEN 1 ELSE -1 END, 1+n%2 FROM seq ORDER BY n""",
                    arrayOf<Any>(ARCHIVE_TOTAL_ROWS - 2, app.id, item.id))
            }
            assertEquals(ARCHIVE_TOTAL_ROWS - 1, db.stockHistory(added, item).total)
            val accept = db.recordPage(added).rows.single()
            val error = assertThrows(IllegalArgumentException::class.java) {
                db.act(AppCall(app.id, 1, "receive", accept.arguments() + ("units" to "1")))
            }
            assertTrue(error.message.orEmpty().contains("limit"))
            assertThrows(IllegalArgumentException::class.java) {
                db.act(AppCall(app.id, 1, "insert", mapOf("item" to "Shade", "units" to "0")))
            }
            assertEquals(added, db.get(app.id))
            assertEquals(ARCHIVE_TOTAL_ROWS - 1, decodeArchive(db.exportArchive()).summary().stockMoves)
        }
    }
}
