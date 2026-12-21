package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class StockIntegrityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val product = parseForm("Parts|log|note:text,sku:text,qty:whole|sum(qty)|adjust(qty) unique(sku)")
    private val row = mapOf("sku" to "Lamp_%", "note" to "Keep out of stock search", "qty" to "0.00")

    @Test fun legacyZeroLevelIsLocalAndSurvivesOnlyWithItsItem() {
        AppStore(context, null).use { db ->
            val app = db.create(product)
            db.transaction(true) { insertRecord(app.id, RecordColumns(product.fields), row) }
            val before = db.get(app.id)
            val item = db.stockItems(before, search = "AMP_%").items.single()
            assertEquals(0, db.stockItems(before, search = "Keep").total)
            assertEquals(0, db.lowStockCount(before))
            assertTrue(db.stockHistory(before, item).movements.isEmpty())
            assertEquals(0, decodeArchive(db.exportArchive()).summary().stockMoves)
            for (invalid in listOf(-1L, MAX_STOCK_UNITS + 1))
                assertThrows(IllegalArgumentException::class.java) { db.setReorder(before, item, invalid) }
            val watched = db.setReorder(before, item, 0)
            val flagged = db.stockItems(watched, lowOnly = true).items.single()
            assertEquals(1, db.lowStockCount(watched))
            assertEquals(StockMovement(StockKind.OPENING, null, 0L, 0L),
                db.stockHistory(watched, flagged).movements.single())
            assertThrows(IllegalArgumentException::class.java) { db.setReorder(before, item, 8) }
            assertThrows(IllegalArgumentException::class.java) { db.setReorder(watched, item, 1) }
            val target = db.recordPage(watched).rows.single()
            val deleted = db.act(AppCall(app.id, 1, "delete", target.arguments()), target.id, watched.recordVersion)
            assertEquals(0, db.lowStockCount(deleted))
            val next = db.act(AppCall(app.id, 1, "insert", row))
            val replacement = db.stockItems(next).items.single()
            assertEquals(item.id, replacement.id)
            assertNull(replacement.reorder)
            assertNotNull(db.stockHistory(next, replacement).movements.single().day)
            assertThrows(IllegalArgumentException::class.java) { db.stockHistory(watched, flagged) }
            val other = db.act(AppCall(db.create(product).id, 1, "insert", row))
            assertThrows(IllegalArgumentException::class.java) { db.setReorder(other, replacement, 3) }
            assertThrows(IllegalArgumentException::class.java) { db.stockHistory(other, replacement) }
            db.deleteApp(next)
            val archive = decodeArchive(db.exportArchive())
            assertEquals(1, archive.apps.size)
            assertEquals(1, archive.summary().stockMoves)
        }
    }

    @Test fun journalFailureRollsBackBothTheInvoiceAndItsDeduction() {
        AppStore(context, null).use { db ->
            val invoice = db.create(parseForm(DATED_INVOICE))
            val design = parseForm("Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)")
            val app = db.act(AppCall(db.create(design).id, 1, "insert", mapOf("item" to "Prints", "units" to "4")))
            val step = requireNotNull(parseEntryOrder(
                "Invoice Reed for 3 Prints at 12.50 on 2026-02-14 and deduct from Stock")).plans(db.designs()).single()
            val draft = db.reviewEntry(step)
            db.writableDatabase.execSQL("""CREATE TRIGGER prevent_move BEFORE INSERT ON stock_movements
                BEGIN SELECT RAISE(ABORT, 'test failure'); END""")
            assertThrows(IllegalStateException::class.java) { db.confirmEntry(draft) }
            assertEquals(app, db.get(app.id))
            assertEquals(invoice, db.get(invoice.id))
            assertEquals(1, db.stockHistory(app, db.stockItems(app).items.single()).total)
        }
    }

    @Test fun similarFormsRequireTheCorrectProductIdentity() {
        AppStore(context, null).use { db ->
            val form = parseForm("Supplies|log|supplier:text,qty:whole|sum(qty)|adjust(qty) unique(supplier)")
            val saved = db.act(AppCall(db.create(form).id, 1, "insert", mapOf("supplier" to "West", "qty" to "10")))
            assertThrows(IllegalArgumentException::class.java) { db.stockItems(saved) }
            assertEquals(0, decodeArchive(db.exportArchive()).summary().stockMoves)
        }
    }
}
