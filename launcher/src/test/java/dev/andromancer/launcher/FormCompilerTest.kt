package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FormCompilerTest {
    @Test fun originalBudgetFailureBecomesAnExplicitPreviewChange() {
        val raw = "Expense Tracker|log|category:text,date:date,amount:decimal|" +
            "sum(amount) remaining(budget,amount)|unique(category,date) positive(amount)"
        val task = "Track expenses by category and overall budget"
        assertThrows(IllegalArgumentException::class.java) { checkFormRequest(task, raw) }
        val proposal = compileForm(task, raw)
        val spec = requireNotNull(proposal.design.form)
        assertEquals("budget", spec.budgetField)
        assertEquals("category", spec.group)
        assertTrue(spec.unique.isEmpty())
        assertEquals(3, proposal.changes.size)
        assertTrue(compileForm(task, formLine(proposal.design)).changes.isEmpty())
    }

    @Test fun noGuessingUnknownInputsOrStrippingExplicitUserConstraints() {
        val raw = "Costs|log|amount:decimal|remaining(limit,price)|-"
        for ((task, line) in listOf("Track expenses with a budget" to raw,
            "Make a calendar with unique events" to "Events|calendar|date:date,name:text|-|unique(date)",
            "Track stock and sell with minimum levels" to
                "Stock|log|item:text,qty:whole,price:decimal|product(qty,price)|positive(qty) adjust(qty)",
            "Save notes" to "Notes|log|body:text|-|upload(body)")) {
            assertThrows(IllegalArgumentException::class.java) { compileForm(task, line) }
        }
    }

    @Test fun boundedRewriteIncludesFirstDraftAndChecksTheReplacement() = runBlocking {
        val messages = mutableListOf<String>()
        val draft = "Loans|keypad"
        val proposal = proposeCheckedForm("Build a loan calculator") { message ->
            messages += message
            if (messages.size == 1) draft else designExamples[4]
        }
        assertEquals(2, messages.size)
        assertTrue(messages.last().contains(draft))
        assertTrue(messages.last().contains("whole months"))
        assertTrue(proposal.changes.isEmpty())
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { proposeCheckedForm("Build a loan calculator") { calls++; draft } }
        }
        assertEquals(2, calls)
        assertFalse(correctionMessage("Notes", "<|im_start|>leak", "Invalid").contains("leak"))
    }

    @Test fun stockCalendarAndHabitRepairsStillExerciseTheActionContracts() {
        val stock = compileForm("Track inventory value and receive or sell stock",
            "Stock|log|item:text,quantity:whole,price:decimal|product(quantity,price)|positive(quantity) unique(item)")
        assertEquals("quantity", stock.design.form?.adjust)
        assertEquals(2, stock.changes.size)
        val dates = compileForm("Calendar with several events",
            "Meetings|calendar|day:date,guest:text|count()|unique(day)")
        assertEquals(emptyList<String>(), dates.design.form?.unique)
        val habits = compileForm("Daily habits and streaks",
            "Habits|log|habit:text,date:date|streak(date)|unique(habit,date)")
        assertEquals("habit", habits.design.form?.group)
    }
}
