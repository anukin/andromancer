package dev.andromancer.launcher

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class A2uiPreviewTest {
    private val period = parseForm("Period Tracker|log|start:date|forecast(start) meanDays(start)|unique(start)")
    private val expenses = parseForm("Costs|log|category:text,amount:decimal,budget:decimal|" +
        "sum(amount) remaining(budget,amount)|group(category) positive(amount)")

    private fun inspect(name: String, definition: Definition): JsonObject {
        val messages = a2uiPreview(definition)
        assertEquals(messages, a2uiPreview(definition))
        assertEquals(3, messages.size)
        val operations = listOf("createSurface", "updateDataModel", "updateComponents")
        val bodies = messages.mapIndexed { index, raw ->
            println("A2UI|$name|$raw")
            val envelope = JsonParser.parseString(raw).asJsonObject
            val operation = operations[index]
            assertEquals(setOf("version", operation), envelope.keySet())
            assertEquals("v0.9.1", envelope["version"].asString)
            envelope.getAsJsonObject(operation).also { assertEquals("form-preview", it["surfaceId"].asString) }
        }
        val (create, update, tree) = bodies
        // These closed property sets exclude actions, custom functions and permission requests.
        assertEquals(setOf("surfaceId", "catalogId", "sendDataModel"), create.keySet())
        assertEquals("https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json", create["catalogId"].asString)
        assertFalse(create["sendDataModel"].asBoolean)
        assertEquals(setOf("surfaceId", "path", "value"), update.keySet())
        assertEquals("/", update["path"].asString)
        val data = update.getAsJsonObject("value")
        assertEquals(setOf("surfaceId", "components"), tree.keySet())
        val components = tree.getAsJsonArray("components").map { it.asJsonObject }
        val root = components.first()
        assertEquals(setOf("id", "component", "children"), root.keySet())
        assertEquals("root", root["id"].asString)
        assertEquals("Column", root["component"].asString)
        val ids = components.map { it["id"].asString }
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(ids.drop(1), root.getAsJsonArray("children").map { it.asString })
        assertEquals(ids.drop(1).toSet(), data.keySet())
        for (component in components.drop(1)) {
            assertEquals(setOf("id", "component", "text", "variant"), component.keySet())
            assertEquals("Text", component["component"].asString)
            val id = component["id"].asString
            val binding = component.getAsJsonObject("text")
            assertEquals(setOf("path"), binding.keySet())
            assertEquals("/$id", binding["path"].asString)
            assertTrue(data[id].asJsonPrimitive.isString)
        }
        assertEquals(definition.title, data["title"].asString)
        assertTrue(data["notice"].asString.contains("Sample data"))
        return data
    }

    @Test fun syntheticDatesFollowTheNativeForecastCalculation() {
        val data = inspect("period", period)
        assertTrue(data["entry0"].asString.contains("2024-02-01"))
        assertTrue(data["entry1"].asString.contains("2024-02-29"))
        assertEquals("Next estimated date", data["label0"].asString)
        assertEquals("2024-03-28", data["metric0"].asString)
        assertEquals("28", data["metric1"].asString)
    }

    @Test fun expenseBindingsResolveTheTotalAndCurrentBudget() {
        val data = inspect("expenses", expenses)
        assertEquals("20.00", data["metric0"].asString)
        assertEquals("Remaining budget", data["label1"].asString)
        assertEquals("80.00", data["metric1"].asString)
    }

    @Test fun rejectUnsupportedKindsAndForgedActions() {
        for (invalid in listOf(localDefinition("lap counter"), parseForm("Focus|timer|1500,300"),
            parseForm("Math|keypad"), period.copy(actions = period.actions + "send_sms"))) {
            assertThrows(IllegalArgumentException::class.java) { a2uiPreview(invalid) }
        }
    }
}
