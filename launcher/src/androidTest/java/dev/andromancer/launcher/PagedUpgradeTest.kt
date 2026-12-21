package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class PagedUpgradeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = parseForm("Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)")

    private fun previous(fail: Boolean): String {
        val name = "pages-four-" + System.nanoTime() + ".db"
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE apps (id INTEGER PRIMARY KEY, count INTEGER NOT NULL,
                items TEXT NOT NULL, records TEXT NOT NULL DEFAULT '[]', budget TEXT)""")
            old.execSQL("""CREATE TABLE revisions (app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL, definition TEXT NOT NULL, PRIMARY KEY (app_id, revision))""")
            val slots = (0 until MAX_FIELDS).joinToString {
                "text_$it TEXT, key_$it TEXT, date_$it TEXT, number_$it INTEGER"
            }
            old.execSQL("CREATE TABLE record_rows (id INTEGER PRIMARY KEY, app_id INTEGER NOT NULL, $slots)")
            old.beginTransaction()
            try {
                for (app in 1..2) {
                    old.execSQL("INSERT INTO apps VALUES (?, 0, '[]', '[]', NULL)", arrayOf(app))
                    old.execSQL("INSERT INTO revisions VALUES (?, 1, ?)", arrayOf(app, encodeDefinition(design)))
                    for (index in 1..100) {
                        val text = "Café $index"
                        old.execSQL("INSERT INTO record_rows (app_id, text_0, key_0, number_0) VALUES (?, ?, ?, 300)",
                            arrayOf(app, text, equalKey(text)))
                    }
                }
                if (fail) old.execSQL("""CREATE TRIGGER prevent_changes BEFORE UPDATE ON record_rows
                    WHEN old.id = 180 BEGIN SELECT RAISE(ABORT, 'busy'); END""")
                old.version = 4
                old.setTransactionSuccessful()
            } finally {
                old.endTransaction()
            }
        }
        return name
    }

    @Test fun multipleBatchesKeepRowsAndPopulateUnicodeKeysForCommandsAndUniqueChecks() {
        AppStore(context, previous(false)).use { store ->
            assertEquals(6, store.readableDatabase.version)
            for (id in 1L..2L) {
                val app = store.get(id)
                assertEquals(100, app.entryCount)
                assertEquals("300.00", app.overview!!.metrics.values.single())
                val target = store.recordPage(app, search = "CAFÉ 100").rows.single()
                assertEquals(100 * id, target.id)
                assertEquals(99, target.index)
                assertEquals("Café 100", target.value["item"])
                assertThrows(IllegalArgumentException::class.java) {
                    store.invoke(AppCall(id, 1, "insert", mapOf("item" to "café 100", "units" to "1")))
                }
            }
            val sale = store.runCommand(store.registry().single { it.id == 2L },
                requireNotNull(parseCommand("Sell 1 of CAFÉ 100 from Stock")))
            assertTrue(sale.message.contains("2.00 in stock"))
            assertEquals("300.00", store.get(1).overview!!.metrics.values.single())
            assertEquals("299.00", store.get(2).overview!!.metrics.values.single())
        }
    }

    @Test fun aLateFailurePreservesAllRowsAndTheOriginalSchemaForRecovery() {
        val name = previous(true)
        AppStore(context, name).use { store ->
            assertThrows(IllegalStateException::class.java) { store.get(1) }
        }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            assertEquals(4, db.version)
            db.rawQuery("SELECT COUNT(*), SUM(number_0) FROM record_rows", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(200, it.getInt(0))
                assertEquals(60000, it.getInt(1))
            }
            db.rawQuery("SELECT * FROM record_rows LIMIT 1", null).use {
                assertEquals(-1, it.getColumnIndex("fold_0"))
                assertTrue(it.getColumnIndex("key_0") >= 0)
            }
        }
    }
}
