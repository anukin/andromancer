package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class StockArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
    private val records = listOf(
        ArchivedRow(91, mapOf("item" to "Prints", "units" to "7.00", "price" to "9.00")),
        ArchivedRow(94, mapOf("item" to "Cards", "units" to "0.00", "price" to "1.00")),
    )
    private val day = LocalDate.of(2026, 2, 14)
    private val moves = listOf(
        StockMovement(StockKind.OPENING, null, 10, 10),
        StockMovement(StockKind.RECEIVED, day, 2, 12),
        StockMovement(StockKind.SOLD, day.minusDays(1), -4, 8),
        StockMovement(StockKind.COUNT, day, -1, 7),
    )
    private val stock = listOf(
        ArchivedStock(91, 7, moves),
        ArchivedStock(94, 0, listOf(StockMovement(StockKind.OPENING, day, 0, 0))),
    )
    private val app = ArchivedApp(1, listOf(design), 0, emptyList(), null, records, emptyList(), emptyList(), stock = stock)

    private fun archive(app: ArchivedApp = this.app) = AppArchive(listOf(app), emptyList())

    @Test fun roundtripKeepsHistoryOnTheRemappedRowsAndLeavesExistingAppsAlone() {
        val first = encodeArchive(archive())
        assertEquals(archive(), decodeArchive(first))
        val (snapshot, sourceId) = AppStore(context, null).use { source ->
            val summary = source.restoreArchive(first)
            assertEquals(5, summary.stockMoves)
            assertEquals(2, summary.reorderLevels)
            val prints = source.get(source.designs().single().id)
            source.exportArchive() to source.recordPage(prints, search = "Prints").rows.single().id
        }

        AppStore(context, null).use { target ->
            val existing = target.create(parseForm(DATED_INVOICE))
            target.act(AppCall(existing.id, 1, "insert",
                mapOf("customer" to "Reed", "job" to "Proof", "quantity" to "1",
                    "price" to "3.00", "date" to "2026-01-12")))
            val existingRows = target.get(existing.id)
            val restored = target.restoreArchive(snapshot)
            assertEquals(5, restored.stockMoves)
            assertEquals(2, restored.reorderLevels)
            assertEquals(existingRows, target.get(existing.id))
            val restoredApp = target.get(target.designs().single { it.definition.title == "Stock" }.id)
            val prints = target.recordPage(restoredApp, search = "Prints").rows.single()
            assertNotEquals(sourceId, prints.id)
            assertEquals(records.first().values, prints.value)
            val roundtrip = decodeArchive(target.exportArchive()).apps.single { it.current.title == "Stock" }
            assertEquals(records.map { it.values }, roundtrip.rows.map { it.values })
            assertEquals(stock.zip(roundtrip.rows) { item, row -> item.copy(row = row.key) }, roundtrip.stock)
        }
    }

    @Test fun olderUntrackedInventoryKeepsItsExistingVersion() {
        val legacy = archive(app.copy(stock = emptyList()))
        val encoded = encodeArchive(legacy)
        assertTrue(encoded.decodeToString().contains("\"version\":1,"))
        assertEquals(legacy, decodeArchive(encoded))
        AppStore(context, null).use { target ->
            assertEquals(0, target.restoreArchive(encoded).stockMoves)
            val exported = target.exportArchive()
            assertTrue(exported.decodeToString().contains("\"version\":1,"))
            assertTrue(decodeArchive(exported).apps.single().stock.isEmpty())
        }
    }

    @Test fun rejectsMalformedHistoriesAndDoesNotInstallTheirRows() {
        val item = stock.first()
        val opening = moves.first()
        val received = moves[1]
        val sold = moves[2]
        val invalid = listOf(
            listOf(item, item),
            listOf(item.copy(row = 92)),
            listOf(item.copy(reorder = -1)),
            listOf(item.copy(reorder = MAX_STOCK_UNITS + 1)),
            listOf(item.copy(movements = emptyList())),
            listOf(item.copy(movements = moves.drop(1))),
            listOf(item.copy(movements = listOf(opening.copy(delta = 9)) + moves.drop(1))),
            listOf(item.copy(movements = listOf(opening, received.copy(kind = StockKind.SOLD)) + moves.drop(2))),
            listOf(item.copy(movements = listOf(opening, received.copy(day = null)) + moves.drop(2))),
            listOf(item.copy(movements = listOf(opening, received.copy(day = LocalDate.of(10000, 1, 1))) + moves.drop(2))),
            listOf(item.copy(movements = moves.take(2) + sold.copy(balance = 7) + moves.last())),
            listOf(item.copy(movements = moves.dropLast(1))),
        )
        for (stock in invalid) assertThrows(IllegalArgumentException::class.java) {
            encodeArchive(archive(app.copy(stock = stock)))
        }
        val encoded = encodeArchive(archive()).decodeToString()
        val malformed = listOf(
            encoded.replace("\"delta\":-4", "\"delta\":\"-4\""),
            encoded.replace("\"delta\":-4", "\"delta\":-5"),
            encoded.replace("\"day\":\"2026-02-14\"", "\"day\":\"2026-02-30\""),
            encoded.replace("\"version\":15", "\"version\":14"),
        )
        AppStore(context, null).use { target ->
            for (text in malformed) {
                assertNotEquals(encoded, text)
                assertThrows(IllegalArgumentException::class.java) { target.restoreArchive(text.encodeToByteArray()) }
                assertTrue(target.designs().isEmpty())
            }
        }
    }
}
