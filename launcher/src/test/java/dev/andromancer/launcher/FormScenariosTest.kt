package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** Hand-authored examples for the trial requests. Exercise the runtime independently of generation. */
class FormScenariosTest {
    private fun app(line: String) = SavedApp(1, 1, validateDefinition(parseForm(line)), AppData())

    private fun SavedApp.reload(): SavedApp {
        val design = parseDefinition(encodeDefinition(definition))
        val stored = AppData(records = decodeRecords(encodeRecords(data.records)), budget = data.budget)
        val loaded = copy(definition = design, data = validateData(design, stored))
        assertEquals(this, loaded)
        return loaded
    }

    private fun SavedApp.target(position: Int): Record =
        data.records[position - 1].mapKeys { "old." + it.key } + ("position" to position.toString())

    private fun SavedApp.write(action: String, args: Record): SavedApp {
        val execution = executeAction(this, AppCall(id, revision, action, args))
        assertTrue(execution.writes)
        assertEquals(ActionResult.Count(execution.data.records.size), execution.result)
        return copy(data = execution.data)
    }

    private fun SavedApp.add(row: Record) = write("insert", row)

    private fun SavedApp.summary(): List<String> {
        val execution = executeAction(this, AppCall(id, revision, "summary"))
        assertFalse(execution.writes)
        assertEquals(data, execution.data)
        return (execution.result as ActionResult.Items).values
    }

    private fun SavedApp.metric(op: String) = requireNotNull(definition.form).metrics.single { it.op == op }

    private fun rejects(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun expenseTotalsByCategoryAndLatestBudgetSurviveEditsAndReload() {
        fun entry(category: String, amount: String, budget: String = "100") =
            mapOf("category" to category, "amount" to amount, "budget" to budget)

        val expenses = app(
            "Expenses|log|category:text,amount:decimal,budget:decimal|" +
                "sum(amount) remaining(budget,amount)|group(category) positive(amount)"
        ).add(entry("Food", "10.25")).add(entry("Bus", "5")).add(entry("Food", "2.5"))
        assertEquals("82.25", metricValue(expenses.metric("remaining"), expenses.data.records))

        val changed = expenses.write("setBudget", mapOf("budget" to "80"))
            .write("update", expenses.target(3) + entry("Food", "2.50")).reload()
        assertEquals("100.00", changed.data.records.last()["budget"])
        assertEquals("80.00", changed.data.budget)
        assertEquals("17.75", metricValue(changed.metric("sum"), changed.data.records))
        assertEquals("62.25", metricValue(changed.metric("remaining"), changed.data.records, budget = changed.data.budget))
        val group = requireNotNull(changed.definition.form?.group)
        val byCategory = changed.data.records.groupBy { it.getValue(group) }
        assertEquals(mapOf("Food" to "12.75", "Bus" to "5.00"),
            byCategory.mapValues { metricValue(changed.metric("sum"), it.value) })

        for (amount in listOf("0", "-1", "1.001", "NaN")) {
            rejects { changed.add(entry("Food", amount)) }
            rejects { changed.write("update", changed.target(1) + entry("Food", amount)) }
        }
    }

    @Test fun inventoryAdjustmentsAffectOnlySelectedStockAndRejectStaleSales() {
        fun product(name: String, stock: String, price: String) =
            mapOf("name" to name, "stock" to stock, "price" to price)

        val inventory = app(
            "Inventory|compact|name:text,stock:whole,price:decimal|product(stock,price)|unique(name) adjust(stock)"
        ).add(product("Notebook", "4", "3.25")).add(product("Pen", "2", "1.50"))
        assertEquals("16.00", metricValue(inventory.metric("product"), inventory.data.records))
        val received = inventory.write("receive", inventory.target(2) + ("units" to "5"))
        assertEquals("23.50", metricValue(received.metric("product"), received.data.records))
        rejects { received.write("sell", inventory.target(2) + ("units" to "1")) }
        val sold = received.write("sell", received.target(2) + ("units" to "7")).reload()
        assertEquals(listOf(product("Notebook", "4.00", "3.25"), product("Pen", "0.00", "1.50")),
            sold.data.records)
        assertEquals(listOf("Entries · 2", "Total value · 13.00"), sold.summary())
        rejects { sold.write("sell", sold.target(2) + ("units" to "1")) }
        rejects { sold.add(product("pen", "2", "9.00")) }
        rejects { sold.add(product("Paper", "1.5", "1.00")) }
        for (action in listOf("receive", "sell")) {
            for (units in listOf("0", "-1", "1.5")) {
                rejects { sold.write(action, sold.target(1) + ("units" to units)) }
            }
        }
    }

    @Test fun habitMarksUseTheNameAndDateTogetherAcrossLeapDay() {
        val today = LocalDate.of(2024, 3, 1)
        fun mark(name: String, daysAgo: Long) = mapOf("habit" to name, "day" to today.minusDays(daysAgo).toString())
        val habits = app("Habits|log|habit:text,day:date|streak(day)|group(habit) unique(habit,day)")
            .add(mark("Walk", 1)).add(mark("Read", 2)).add(mark("WALK", 0))
            .add(mark("Read", 0)).add(mark("Walk", 2)).reload()
        // The summary uses the device clock. Check group identity there and freeze today for streak values.
        assertEquals(listOf("Entries", "Walk", "Read"), habits.summary().map { it.substringBefore(" · ") })
        val key = requireNotNull(habits.definition.form?.group)
        val groups = habits.data.records.groupBy { it.getValue(key).lowercase() }
        val streak = habits.metric("streak")
        assertEquals("3", metricValue(streak, groups.getValue("walk"), today))
        assertEquals("1", metricValue(streak, groups.getValue("read"), today))
        assertEquals("0", metricValue(streak, groups.getValue("walk"), today.plusDays(1)))
        rejects { habits.add(mark("walk", 0)) }
        rejects { habits.write("update", habits.target(2) + mark("READ", 0)) }
    }

    @Test fun loanSummaryUsesTheLastValidInputsAndHandlesZeroRate() {
        fun terms(rate: String, months: String, amount: String = "12000") =
            mapOf("principal" to amount, "rate" to rate, "months" to months)

        val loan = app(
            "Loan|log|principal:decimal,rate:decimal,months:whole|" +
                "payment(principal,rate,months) interest(principal,rate,months)|-"
        ).add(terms("6.5", "24")).reload()
        assertEquals(listOf("Entries · 1", "Monthly payment · 534.56", "Total interest · 829.32"), loan.summary())
        val zero = loan.add(terms("0", "24")).reload()
        assertEquals(listOf("Entries · 2", "Monthly payment · 500.00", "Total interest · 0.00"), zero.summary())
        for (bad in listOf(terms("-1", "24"), terms("2", "0"), terms("2", "2.5"),
            terms("2", "1201"), terms("5", "12", "0"))) {
            rejects { zero.add(bad) }
            rejects { zero.write("update", zero.target(1) + bad) }
        }
    }

    @Test fun invoiceLinesAndTotalsAreScopedToTheChosenCustomer() {
        fun line(customer: String, description: String, units: String, price: String) = mapOf(
            "customer" to customer, "description" to description, "units" to units, "unit_price" to price
        )
        val invoices = app(
            "Invoices|log|customer:text,description:text,units:whole,unit_price:decimal|" +
                "product(units,unit_price)|pdf(customer) positive(units)"
        ).add(line("Studio", "Framing", "2", "14.50"))
            .add(line("Shop", "Packing", "3", "4.00"))
            .add(line("Studio", "Prints", "5", "1.25")).reload()
        val rows = invoices.data.records
        val product = invoices.metric("product")
        assertEquals(listOf("29.00", "12.00", "6.25"), rows.map { metricValue(product, listOf(it)) })
        assertEquals("47.25", metricValue(product, rows))
        val bill = pdfContents(invoices.definition, rows, "Studio")
        assertEquals("35.25", bill.total)
        assertEquals(2, bill.lines.size)
        assertTrue(bill.lines.first().contains("Framing"))
        assertTrue(bill.lines.last().contains("Prints"))
        assertFalse(bill.lines.joinToString().contains("Packing"))
        rejects { invoices.add(line("Studio", "Prints", "0", "2")) }
        rejects { invoices.write("pdf", mapOf("customer" to "Studio")) }
    }

    @Test fun calendarKeepsEventsOnTheirFullDateAndDeletesOnlyTheSelectedEntry() {
        fun event(day: String, name: String) = mapOf("day" to day, "name" to name)
        val first = event("2024-02-29", "Delivery")
        val otherMonth = event("2024-03-29", "Delivery")
        val last = event("2024-02-29", "Call")
        val calendar = app("Calendar|calendar|day:date,name:text|count()|-")
            .add(first).add(otherMonth).add(last).reload()
        assertEquals("calendar", calendar.definition.form?.mode)
        val dateField = calendar.definition.fields.single { it.type == ArgumentType.DATE }.name
        val selected = calendar.data.records.filter { it[dateField] == "2024-02-29" }
        assertEquals(listOf(first, last), selected)
        assertEquals("2", metricValue(calendar.metric("count"), selected))
        val target = calendar.target(3)
        rejects { calendar.write("delete", target + ("position" to "2")) }
        val remaining = calendar.write("delete", target).reload()
        assertEquals(listOf(first, otherMonth), remaining.data.records)
        rejects { remaining.write("delete", target) }
        rejects { remaining.add(event("2025-02-29", "Delivery")) }
        rejects { remaining.add(event("2024-03-29", " ")) }
    }
}
