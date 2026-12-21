package dev.andromancer.launcher

import java.time.DayOfWeek.MONDAY
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class FormCommandsTest {
    private val base = "Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units)"
    private val stock = parseForm("$base unique(item)")
    private val target = registerApp(1, 1, stock)
    private val row = mapOf("item" to "Box", "units" to "3.00", "price" to "10.00")
    private val app = SavedApp(1, 1, stock, AppData(records = listOf(row)))
    private val now = ZonedDateTime.parse("2026-03-07T09:00:00Z")

    private fun command(text: String) = requireNotNull(parseCommand(text))
    private fun rejects(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun namedEntriesPreserveContentAndRequireEveryFieldExactlyOnce() {
        val note = command("Please Add to Reading List: Title=Don’t panic,body=Meet at 9:30!")
        assertEquals("form", note.kind)
        assertEquals("Reading List", note.target)
        assertEquals(mapOf("title" to "Don’t panic", "body" to "Meet at 9:30!"), note.args)
        assertEquals("list", command("Add milk to Shopping List").kind)
        val add = command("Add to Stock: item=Box,units=3,price=10")
        assertTrue(add.matches(target))
        assertFalse(add.copy(target = null).matches(target))
        assertFalse(add.copy(args = add.args - "units").matches(target))
        assertFalse(add.copy(args = add.args + ("position" to "1")).matches(target))
        for (text in listOf("Add to Stock: item=1,ITEM=2", "Add to Stock: price=",
            "Add to Stock: item=Box,units=2,", "Add to Stock: one=two=three",
            "Add to Stock item=Box", "Sell 0 of Box from Stock", "Receive -1 of Box into Stock",
            "Sell 1 of Box from Store from Stock")) {
            rejects { parseCommand(text) }
        }
    }

    @Test fun stockCommandsRejectInexactAmbiguousOrStaleRows() {
        val sell = command("Sell 2 of box from Stock")
        val call = sell.calls(app).single()
        assertEquals("1", call.arguments["position"])
        assertEquals("3.00", call.arguments["old.units"])
        assertEquals("2", call.arguments["units"])
        val sold = executeAction(app, call)
        assertEquals("1.00", sold.data.records.single()["units"])
        val updated = app.copy(data = sold.data)
        rejects { executeAction(updated, call) }
        rejects { executeAction(updated, sell.calls(updated).single()) }
        rejects { command("Sell 1 of Bo from Stock").calls(app) }
        rejects { sell.calls(app.copy(definition = parseForm(base))) }
        rejects { sell.calls(app.copy(definition = parseForm("$base unique(item,price)"))) }
        rejects { sell.calls(app.copy(data = AppData(records = listOf(row, row)))) }
        val other = target.copy(id = 2)
        val choices = resolveTargets(sell, listOf(target, other), target)
        assertEquals(listOf(target, other), choices)
        assertNull(Prompt.Choose(sell, choices).select("Stock"))
        assertEquals(other, Prompt.Choose(sell, choices).select("2"))
    }

    @Test fun totalsOnlyReadNumericEntryFields() {
        val total = command("Show total UNITS in Stock?")
        assertTrue(total.matches(target))
        val value = executeAction(app, total.calls(app).single())
        assertFalse(value.writes)
        assertEquals(app.data, value.data)
        assertEquals(ActionResult.Sum("units", "3.00"), value.result)
        val expenses = parseForm("Costs|log|cost:decimal,budget:decimal|remaining(budget,cost)|-")
        assertFalse(command("Show total budget in Costs").matches(registerApp(2, 1, expenses)))
        for (field in listOf("item", "unknown")) {
            val bad = command("Show total $field in Stock")
            assertFalse(bad.matches(target))
            rejects { executeAction(app, AppCall(1, 1, "total", bad.args)) }
        }
        rejects { executeAction(app, AppCall(1, 1, "total", total.args + ("item" to "Box"))) }
    }

    @Test fun scheduledTotalsRequireOneUnchangedReadOnlyTarget() {
        val prompt = "In 1 minute show total units in Stock"
        val plan = planSchedule(prompt, listOf(target), MONDAY, now)
        assertEquals(command("Show total units in Stock"), plan.validate(target))
        assertTrue(plan.describe().contains("Total units"))
        rejects { plan.copy(field = "item").validate(target) }
        rejects { plan.copy(field = "").validate(target) }
        rejects { plan.copy(report = Report.SUMMARY).validate(target) }
        rejects { plan.validate(target.copy(revision = 2)) }
        rejects { plan.validate(target.copy(actions = target.actions.map {
            if (it.name == "total") it.copy(writes = true) else it
        })) }
        rejects { planSchedule(prompt, listOf(target, target.copy(id = 2)), MONDAY, now) }
        for (bad in listOf("add to Stock: item=Box,units=3,price=10", "sell 1 of Box from Stock",
            "receive 1 of Box into Stock", "show total item in Stock")) {
            rejects { planSchedule("in 5 minutes $bad", listOf(target), MONDAY, now) }
        }
    }
}
