package dev.andromancer.launcher

import android.content.Context
import java.time.YearMonth
import java.util.UUID
import org.junit.Assert.*

/** Restore into a populated, isolated library so IDs cannot accidentally refer to the original rows. */
internal fun AppStore.checkQuarterRestore(
    context: Context, snapshot: Pair<ByteArray, String>, key: String, period: YearMonth,
) {
    val originals = decodeArchive(snapshot.first)
    assertEquals(2, originals.apps.size)
    val source = all().single { it.definition.linked != null }
    assertEquals(key == "salon", automationAccess(source).allowed)
    val stock = all().single { it.definition.stockKey() != null }
    val secret = UUID.randomUUID().toString()
    val (file, summary) = encryptedSnapshot(secret.toCharArray())
    assertEquals(originals.summary(), summary)
    val review = RestoreReview.unlock(file, secret.toCharArray())
    assertEquals(summary, review.summary)
    AppStore(context, null).use { dest ->
        val existing = dest.create(source.definition.copy(title = "Control"))
        val fields = requireNotNull(existing.definition.linked).parentFields
        dest.putLinked(existing, null, null, industryFields(fields, "Existing", quarterStart.toString()))
        val spare = dest.create(stock.definition.copy(title = "Reference"))
        dest.stockChange(spare, "insert", mapOf("item" to "Paper", "units" to "17", "price" to "1.00"), quarterStart)
        val controls = decodeArchive(dest.exportArchive())
        assertEquals(summary, review.restore(dest))
        val after = dest.exportArchive()
        assertThrows(IllegalArgumentException::class.java) { review.restore(dest) }
        assertArrayEquals(after, dest.exportArchive())
        val combined = decodeArchive(after)
        assertEquals(4, combined.apps.size)
        assertEquals(controls.apps, combined.apps.take(2))
        for (original in originals.apps) {
            val copy = combined.apps.single { it.current.title == original.current.title }
            assertNotEquals(original.key, copy.key)
            assertEquals(original, copy.copy(key = original.key))
        }
        val copies = dest.all()
        val restored = QuarterBooks(copies.single { it.definition.title == source.definition.title },
            copies.single { it.definition.title == stock.definition.title })
        assertNotEquals(source.id, restored.business.id)
        assertNotEquals(stock.id, restored.inventory.id)
        assertFalse(dest.automationAccess(restored.business).allowed)
        assertEquals(snapshot.second, dest.measureMonth(restored, key, period))
    }
    assertArrayEquals(snapshot.first, exportArchive())
}
