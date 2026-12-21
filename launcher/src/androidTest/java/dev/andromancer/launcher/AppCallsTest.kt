package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AppCallsTest {
    private fun database() = AppStore(InstrumentationRegistry.getInstrumentation().targetContext, null)

    @Test fun discoveryUsesLatestRevisionAndDispatchRechecksIt() = database().use { db ->
        val list = localDefinition("Create a shopping list")
        val first = db.create(list)
        val second = db.create(list)
        val apps = db.registry()
        assertEquals(listOf(second.id, first.id), apps.map { it.id })
        val append = AppCall(first.id, 1, "append", mapOf("value" to "Tea"))
        assertEquals(ActionResult.Items(listOf("Tea")), db.invoke(append))
        assertEquals(listOf("Tea"), db.get(first.id).data.items)
        assertEquals(apps, db.registry())
        db.edit(first.id, 1, localDefinition("Enable removal", list))
        val edited = db.registry().last()
        assertEquals(2, edited.revision)
        assertTrue(edited.actions.any { it.name == "remove" })
        assertThrows(IllegalArgumentException::class.java) { db.invoke(append) }
        val removal = AppCall(first.id, 2, "remove", mapOf("value" to "Tea", "position" to "1"))
        assertEquals(ActionResult.Items(emptyList()), db.invoke(removal))
        db.restore(first.id, 2, 1)
        assertFalse(db.registry().last().actions.any { it.name == "remove" })
        assertThrows(IllegalArgumentException::class.java) { db.invoke(removal.copy(revision = 3)) }
        assertEquals(second, db.get(second.id))
    }

    @Test fun uiAndHeadlessCallsShareLatestDataAndReadDoesNotWrite() = database().use { db ->
        val app = db.create(localDefinition("Make a counter"))
        val call = AppCall(app.id, app.revision, "increment")
        assertEquals(ActionResult.Count(1), db.invoke(call))
        assertEquals(2, db.act(call).data.count)
        db.writableDatabase.execSQL("""CREATE TRIGGER reject_update BEFORE UPDATE ON apps
            BEGIN SELECT RAISE(ABORT, 'unexpected update'); END""")
        assertEquals(ActionResult.Count(2), db.invoke(call.copy(action = "read")))
        assertThrows(IllegalStateException::class.java) { db.invoke(call) }
        assertEquals(2, db.get(app.id).data.count)
        assertEquals(listOf(1), db.history(app.id))
    }
}
