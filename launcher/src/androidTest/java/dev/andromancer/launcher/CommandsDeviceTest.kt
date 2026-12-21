package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class CommandsDeviceTest {
    private fun database() = AppStore(InstrumentationRegistry.getInstrumentation().targetContext, null)

    @Test fun expenseTotalsComeFromSavedRows() = database().use { db ->
        val app = db.create(localDefinition("Make an expense tracker"))
        val target = db.registry().single()
        fun run(text: String) = db.runCommand(target, requireNotNull(parseCommand(text))).result
        run("Spent $45 on groceries")
        run("Add coffee for $12")
        assertEquals("Total · 57.00", answer(run("How much have I spent this week?")))
        assertEquals(2, db.get(app.id).data.records.size)
    }

    @Test fun failedSecondAppendRollsBackTheFirst() = database().use { db ->
        val app = db.create(localDefinition("Shopping list"))
        val target = db.registry().single()
        val add = requireNotNull(parseCommand("Add milk and eggs to shopping list"))
        assertThrows(IllegalArgumentException::class.java) {
            db.runCommand(target, add.copy(items = listOf("Milk", "")))
        }
        assertEquals(app, db.get(app.id))
        assertEquals("milk, eggs", answer(db.runCommand(target, add).result))
        db.edit(app.id, 1, app.definition.copy(layout = "compact"))
        assertThrows(IllegalArgumentException::class.java) { db.runCommand(target, add) }
        assertEquals(listOf("milk", "eggs"), db.get(app.id).data.items)
    }
}
