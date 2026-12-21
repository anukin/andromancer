package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class ArchiveCapacityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun restoreUpToTheLimitAndRejectOverflowWithoutChangingTheLibrary() {
        AppStore(context, null).use { db ->
            val sample = localDefinition("Make a lap counter")
            db.create(sample)
            val first = db.exportArchive()
            for (index in 2 until ARCHIVE_APP_LIMIT) db.create(sample.copy(title = "Counter $index"))
            db.restoreArchive(first)
            val full = db.exportArchive()
            assertEquals(ARCHIVE_APP_LIMIT, inspectArchive(full).totalApps)
            assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(first) }
            assertArrayEquals(full, db.exportArchive())
        }
    }

    @Test fun aLongHistoryWithSharedPrefixesStillGetsDistinctRestoredNames() {
        AppStore(context, null).use { db ->
            val title = "A".repeat(47)
            val initial = localDefinition("Make a lap counter").copy(title = title + "B")
            val counter = db.create(initial)
            db.edit(counter.id, 1, initial.copy(title = title + "C"))
            db.edit(counter.id, 2, initial)
            val bytes = db.exportArchive()
            db.restoreArchive(bytes)
            val copy = db.all().single { it.id != counter.id }
            assertNotEquals(initial.title, copy.definition.title)
            assertEquals(db.version(copy.id, 1).title, db.version(copy.id, 3).title)
            assertNotEquals(db.version(copy.id, 2).title, db.version(copy.id, 1).title)
            assertEquals(2, inspectArchive(db.exportArchive()).totalApps)
        }
    }

    @Test fun limitsIncludeTheBytesOfExistingAndRestoredRows() {
        AppStore(context, null).use { db ->
            val table = recordDefinition("Catalog", *Array(MAX_FIELDS) { "field$it" to ArgumentType.TEXT })
            val row = table.fields.associate { it.name to "試".repeat(MAX_ITEM_LENGTH) }
            val items = List(4_000) { ArchivedRow(it + 1, row) }
            val app = ArchivedApp(1, listOf(table), 0, emptyList(), null, items, emptyList(), emptyList())
            val backup = encodeArchive(AppArchive(listOf(app), emptyList()))
            assertTrue(backup.size > MAX_ARCHIVE_BYTES / 2)
            db.restoreArchive(backup)
            val original = db.designs().single()
            assertEquals(items.size, db.get(original.id).entryCount)
            assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(backup) }
            assertEquals(listOf(original), db.designs())
            assertEquals(items.size, db.get(original.id).entryCount)
            assertArrayEquals(backup, db.exportArchive())
        }
    }
}
