package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CommandsTest {
    private val monday = LocalDate.parse("2026-01-05")
    private fun parse(text: String) = requireNotNull(parseCommand(text, monday))

    @Test fun listCommandsKeepEntriesAndTargetDistinct() {
        val add = parse("Please add Milk and eggs to my Shopping List.")
        assertEquals(listOf("Milk", "eggs"), add.items)
        assertEquals("Shopping List", add.target)
        assertEquals("remove", parse("Remove milk from shopping list").action)
        assertEquals("read", parse("What’s on my shopping list?").action)
        assertEquals("increment", parse("Increment my lap counter").action)
        assertNull(parseCommand("Open Clock"))
        assertNull(parseCommand("Do not add milk to my shopping list"))
        assertThrows(IllegalArgumentException::class.java) {
            parse("Add milk then send a text to my shopping list")
        }
    }

    @Test fun expenseCommandsUseCalendarDays() {
        assertEquals(mapOf("amount" to "45", "category" to "groceries", "date" to "2026-01-04"),
            parse("I spent $45 on groceries yesterday").args)
        assertEquals("coffee", parse("Add coffee for $12.50").args["category"])
        assertEquals(mapOf("field" to "amount", "from.date" to "2026-01-05", "to.date" to "2026-01-05"),
            parse("How much have I spent this week?").args)
        val month = parse("How much did I spend on food this month?")
        assertEquals("food", month.args["eq.category"])
        assertEquals("2026-01-01", month.args["from.date"])
    }

    @Test fun weekPreferenceAffectsWeekBoundariesOnly() {
        val sunday = monday.minusDays(1)
        val week = "How much have I spent this week?"
        assertEquals("2025-12-29", parseCommand(week, sunday)!!.args["from.date"])
        assertEquals("2026-01-04", parseCommand(week, sunday, java.time.DayOfWeek.SUNDAY)!!.args["from.date"])
        assertEquals("2026-01-01", parseCommand("How much did I spend this month?", sunday,
            java.time.DayOfWeek.SUNDAY)!!.args["from.date"])
    }

    @Test fun cannotInvokeUnrelatedAppOrRemoveAmbiguousValue() {
        val list = localDefinition("Enable removal", localDefinition("Shopping list"))
        val original = SavedApp(1, 1, list, AppData(items = listOf("Milk", "milk")))
        val remove = parse("remove milk from my shopping list")
        assertThrows(IllegalArgumentException::class.java) { remove.calls(original) }
        assertThrows(IllegalArgumentException::class.java) {
            remove.calls(original.copy(definition = list.copy(title = "Other List")))
        }
        val call = remove.calls(original.copy(data = AppData(items = listOf("Milk")))).single()
        assertEquals(mapOf("position" to "1", "value" to "Milk"), call.arguments)
    }
}
