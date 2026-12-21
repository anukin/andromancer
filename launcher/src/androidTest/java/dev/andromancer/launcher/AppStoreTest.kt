package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AppStoreTest {
    private val counter = localDefinition("Make a lap counter")
    private val list = localDefinition("Make a shopping list")
    private fun database() = AppStore(InstrumentationRegistry.getInstrumentation().targetContext, null)

    @Test fun restoreKeepsTheLatestItemsAndCreatesANewRevision() = database().use { db ->
        val id = db.create(list).id
        db.act(id, 1, "append", "Tea")
        db.edit(id, 1, list.copy(layout = "compact"))
        db.act(id, 2, "append", "Rice")
        val restored = db.restore(id, 2, 1)
        assertEquals(list, restored.definition)
        assertEquals(listOf("Tea", "Rice"), restored.data.items)
        assertEquals(listOf(3, 2, 1), db.history(id))
        assertEquals("compact", db.version(id, 2).layout)
        assertEquals(restored, db.get(id))
    }

    @Test fun duplicateTitlesKeepSeparateStateAndHistory() = database().use { db ->
        val first = db.create(list)
        val other = db.create(list)
        assertNotEquals(first.id, other.id)
        db.act(first.id, 1, "append", "Tea")
        db.edit(first.id, 1, list.copy(layout = "compact"))
        assertEquals(other, db.get(other.id))
        assertEquals(listOf(1), db.history(other.id))
        assertThrows(IllegalArgumentException::class.java) { db.restore(other.id, 1, 2) }
        assertEquals(listOf("Tea"), db.get(first.id).data.items)
    }

    @Test fun invalidCreateEditAndRestoreDoNotChangeTheLiveApp() = database().use { db ->
        val id = db.create(counter).id
        db.act(id, 1, "increment")
        db.act(id, 1, "increment")
        val state = db.edit(id, 1, localDefinition("Add undo", counter))
        assertEquals(2, state.data.count)
        val bad = counter.copy(actions = listOf("call"))
        val rejected = listOf<() -> Unit>(
            { db.create(bad) }, { db.edit(id, 2, bad) }, { db.edit(id, 2, list) },
            { db.edit(id, 1, counter) }, { db.restore(id, 1, 1) }, { db.restore(id, 2, 7) },
            { db.act(id, 1, "increment") }, { db.act(id, 2, "send") },
            { db.edit(id, 2, parseDefinition(encodeDefinition(counter).replace("[]", "[\"sms\"]"))) },
            { db.edit(id, 2, parseDefinition("{")) },
            { db.edit(id, 2, parseDefinition("x".repeat(4097))) }
        )
        for (operation in rejected) {
            assertThrows(IllegalArgumentException::class.java) { operation() }
            assertEquals(listOf(state), db.all())
            assertEquals(listOf(2, 1), db.history(id))
        }
        assertEquals(1, db.act(id, 2, "undo").data.count)
    }

    @Test fun incompatibleSavedVersionCannotOverwriteCurrentData() = database().use { db ->
        val id = db.create(list).id
        db.act(id, 1, "append", "Tea")
        val second = db.edit(id, 1, list.copy(layout = "compact"))
        // Simulate a legacy revision in this private in-memory test database.
        db.writableDatabase.execSQL("UPDATE revisions SET definition=? WHERE app_id=? AND revision=1",
            arrayOf<Any>(encodeDefinition(counter), id))
        assertThrows(IllegalArgumentException::class.java) { db.restore(id, 2, 1) }
        assertEquals(second, db.get(id))
        assertEquals(listOf(2, 1), db.history(id))
    }
}
