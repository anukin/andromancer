package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class AppRegistryTest {
    private val list = localDefinition("Create a shopping list")
    private val editable = localDefinition("Add remove buttons", list)
    private val original = SavedApp(2, 3, editable, AppData(items = listOf("Tea", "Rice", "Tea")))
    private val remove = AppCall(2, 3, "remove", mapOf("position" to "3", "value" to "Tea"))

    @Test fun registrationDescribesActionsWithoutValues() {
        val app = registerApp(2, 3, parseDefinition(encodeDefinition(editable)))
        assertEquals(2L, app.id)
        assertEquals(3, app.revision)
        assertEquals("Shopping List", app.title)
        assertEquals(listOf("append", "remove", "read"), app.actions.map { it.name })
        assertEquals(mapOf("position" to ArgumentType.POSITION, "value" to ArgumentType.TEXT),
            app.actions[1].required)
        assertFalse(app.actions.last().writes)
        assertFalse(app.toString().contains("Rice"))
        assertEquals(listOf("append", "read"), registerApp(2, 1, list).actions.map { it.name })
    }

    @Test fun readAndRemoveKeepDuplicateValuesDistinct() {
        val read = executeAction(original, AppCall(2, 3, "read"))
        assertFalse(read.writes)
        assertEquals(ActionResult.Items(original.data.items), read.result)
        val removed = executeAction(original, remove)
        assertTrue(removed.writes)
        assertEquals(ActionResult.Items(listOf("Tea", "Rice")), removed.result)
        assertEquals(listOf("Tea", "Rice", "Tea"), original.data.items)
    }

    @Test fun malformedWrongTargetAndStaleCallsFailClosed() {
        for (call in listOf(remove.copy(id = 1), remove.copy(revision = 2),
            remove.copy(action = "read"), remove.copy(action = "append"),
            remove.copy(action = "send"), remove.copy(arguments = emptyMap()),
            remove.copy(arguments = remove.arguments + ("extra" to ""))) +
            listOf("2", "4", "0", "-1", "03", "+3", "3.0", "999999999999").map {
                remove.copy(arguments = remove.arguments + ("position" to it))
            }) {
            assertThrows(IllegalArgumentException::class.java) { executeAction(original, call) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            executeAction(original.copy(definition = list), remove)
        }
    }

    @Test fun counterResultsRespectTheEnabledActions() {
        val counter = localDefinition("Create a lap counter")
        val app = SavedApp(7, 1, counter, AppData(4))
        val call = AppCall(7, 1, "increment")
        assertEquals(ActionResult.Count(5), executeAction(app, call).result)
        assertEquals(ActionResult.Count(4), executeAction(app, call.copy(action = "read")).result)
        assertThrows(IllegalArgumentException::class.java) { executeAction(app, call.copy(action = "undo")) }
        assertThrows(IllegalArgumentException::class.java) {
            executeAction(app, call.copy(arguments = mapOf("value" to "")))
        }
    }
}
