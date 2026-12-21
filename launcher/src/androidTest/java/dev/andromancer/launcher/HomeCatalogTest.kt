package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HomeCatalogTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun listingAppTitlesDoesNotLoadTheRecordsOfEveryApp() {
        AppStore(context, null).use { db ->
            val broken = db.create(localDefinition("Make a reading log"))
            val other = db.create(localDefinition("Make a shopping list"))
            db.writableDatabase.execSQL("UPDATE apps SET records = ? WHERE id = ?", arrayOf<Any>("invalid", broken.id))
            assertThrows(IllegalArgumentException::class.java) { db.get(broken.id) }
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertEquals("A malformed record must not hide the Home catalog",
                    listOf(other.id, broken.id), work.apps.map { it.id })
                assertNull(work.error)
            }
        }
    }


    @Test fun aTileOpensTheLatestRevisionOfTheSameAppAndRefreshesItsTitle() {
        AppStore(context, null).use { db ->
            val first = db.create(localDefinition("Make a reading log"))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                val tile = work.apps.single()
                val updated = db.edit(first.id, 1, first.definition.copy(title = "Renamed books"))
                work.open(tile)
                settled()
                assertEquals("A stale Home tile must still open the same app", updated, work.current)
                assertNull(work.error)
                assertEquals(listOf(updated.design()), work.apps)
                work.home()
                work.open(work.apps.single())
                settled()
                assertEquals(updated, work.current)
            }
        }
    }

    @Test fun openingOneAppLoadsOnlyItsOwnRowsAndLeavesNoDuplicate() {
        AppStore(context, null).use { db ->
            val broken = db.create(localDefinition("Make a reading log"))
            val list = db.create(localDefinition("Make a shopping list"))
            val saved = db.act(list.id, list.revision, "append", "Tea")
            db.writableDatabase.execSQL("INSERT INTO record_rows(app_id) VALUES (?)", arrayOf(broken.id))
            assertThrows(IllegalArgumentException::class.java) { db.get(broken.id) }
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                val catalog = work.apps
                assertEquals(listOf(saved.design(), broken.design()), catalog)
                work.open(catalog.first())
                settled()
                assertEquals(saved, work.current)
                assertEquals(catalog, work.apps)
                work.home()
                work.open(catalog.last())
                settled()
                assertNull(work.current)
                assertNotNull(work.error)
                assertEquals(catalog, work.apps)
                work.open(catalog.first())
                settled()
                assertEquals(saved, work.current)
                assertNull(work.error)
            }
        }
    }
}
