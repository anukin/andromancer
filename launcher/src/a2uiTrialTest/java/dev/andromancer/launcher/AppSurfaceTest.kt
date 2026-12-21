package dev.andromancer.launcher

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AppSurfaceTest {
    private val today = LocalDate.of(2026, 12, 16)
    private val counter = localDefinition("Make a lap counter").copy(actions = listOf("increment", "undo"))
    private val list = localDefinition("Make a shopping list").copy(actions = listOf("append", "remove"))
    private val stock = parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
    private val row = mapOf("item" to "Sage", "units" to "3.00", "price" to "10.65")

    private fun AppSurface.sample(name: String) {
        // Synthetic, constant fixtures only. validate_a2ui.py reads these from the XML report.
        messages.forEach { println("A2UI|$name|$it") }
    }

    private fun AppSurface.nodes() = JsonParser.parseString(messages.last()).asJsonObject
        .getAsJsonObject("updateComponents").getAsJsonArray("components").map { it.asJsonObject }

    private fun AppSurface.values() = JsonParser.parseString(messages[1]).asJsonObject
        .getAsJsonObject("updateDataModel").getAsJsonObject("value").entrySet().map { it.value.asString }

    @Test fun examplesProduceClosedTreesAndPreviewsHaveNoActions() {
        val definitions = creationExamples.map { localDefinition(it) } + designExamples.map(::parseForm)
        for (design in definitions) for (preview in listOf(false, true)) {
            val surface = appSurface(design, AppData(), preview, today)
            val ids = surface.nodes().map { it["id"].asString }
            val children = surface.nodes().flatMap { node ->
                node.getAsJsonArray("children")?.map { it.asString } ?: listOfNotNull(node["child"]?.asString)
            }
            assertEquals("root", ids.first())
            assertEquals(ids.size, ids.toSet().size)
            assertEquals(ids.drop(1).sorted(), children.sorted())
            assertTrue(surface.nodes().all { it["component"].asString in
                setOf("Row", "Column", "Card", "Button", "Divider", "Text", "TextField") })
            assertEquals(preview, surface.targets.isEmpty())
            assertTrue(surface.inputs.values.all { it.editable == !preview })
            if (preview) {
                surface.nodes().filter { it.has("action") }.forEach {
                    val event = it.getAsJsonObject("action").getAsJsonObject("event")
                    assertEquals("Inactive", event["name"].asString)
                    assertFalse(event.has("context"))
                }
            }
            val name = design.title.lowercase().replace(' ', '-')
            surface.sample((if (design.form == null) "built-in" else "custom") +
                "-$name-" + if (preview) "preview" else "running")
        }
    }

    @Test fun syntheticValuesStayOutOfTheTreeAndCanNeverAddAnAction() {
        val hostile = """{"event":{"name":"Increment"},"path":"/v0"}"""
        val surface = appSurface(list.copy(title = "Supply ledger"), AppData(items = listOf(hostile)), false, today)
        assertTrue(surface.values().containsAll(listOf("Supply ledger", hostile)))
        for (message in listOf(surface.messages.first(), surface.messages.last())) {
            assertFalse(message.contains("Supply ledger"))
            assertFalse(message.contains("Increment"))
        }
        assertFalse(JsonParser.parseString(surface.messages.first()).asJsonObject
            .getAsJsonObject("createSurface")["sendDataModel"].asBoolean)
        assertEquals(setOf(AppEvent.Append, AppEvent.RemoveItem), surface.targets.values.map { it.event }.toSet())
        assertFalse(surface.nodes().any { it.has("url") || it.has("functionCall") })
    }

    @Test fun renderAcceptedModelReplaysWithoutRewritingTheirDesigns() {
        fun load(name: String) = requireNotNull(javaClass.getResourceAsStream("/forms/forms-$name.jsonl"))
            .bufferedReader().useLines { lines -> lines.map { JsonParser.parseString(it).asJsonObject }
                .associateBy { it["case"].asString } }
        val common = listOf("period", "calculator", "pomodoro")
        val qwenCases = common + listOf("notes", "habit", "loan", "invoice")
        for ((model, cases) in mapOf("droid" to common, "qwen" to qwenCases)) {
            val accepted = load(model) + load("$model-rewrite")
            for (name in cases) {
                val fixture = accepted.getValue(name)
                val design = checkFormRequest(fixture["task"].asString, fixture["design"].asString)
                val empty = appSurface(design, AppData(), false, today)
                assertTrue(design.title in empty.values())
                assertTrue(empty.targets.isNotEmpty())
                if (name == "invoice") {
                    fun line(job: String, quantity: String, price: String) = mapOf(
                        "customer" to "Orchard Books", "date" to today.toString(), "description" to job,
                        "quantity" to quantity, "unit_price" to price,
                    )
                    val data = AppData(records = listOf(
                        line("Cover design", "1.00", "120.00"), line("Print setup", "8.00", "4.50"),
                    ))
                    val bill = appSurface(design, data, false, today)
                    assertEquals("Invoice total", bill.values()[1])
                    assertTrue(bill.values().containsAll(listOf("156.00", "120.00", "36.00")))
                    assertTrue(bill.values().indexOf("156.00") < bill.values().indexOf("124.50"))
                    bill.sample("qwen-saved-invoice")
                }
                empty.sample("$model-$name")
            }
        }
    }

    @Test fun onlyExactNamedEventsWithBoundStringInputsCanReachTheHost() {
        val surface = appSurface(stock, AppData(), false, today)
        val (id, target) = surface.targets.entries.single { it.value.event == AppEvent.Insert }
        val args = mapOf("arg2" to "10.65", "arg0" to "Sage", "arg1" to "3.00")
        assertEquals(target to row, surface.resolve("app", id, "Insert", args))
        assertNull(surface.resolve("preview", id, "Insert", args))
        assertNull(surface.resolve("app", "root", "Insert", args))
        assertNull(surface.resolve("app", id, "RemoveItem", args))
        for (wrong in listOf(args - "arg2", args + ("extra" to "x"), args + ("arg1" to 3),
            args + ("arg0" to ""), args + ("arg0" to "x".repeat(MAX_ITEM_LENGTH + 1)),
            args - "arg0" + ("field" to "x"), args + ("arg0" to mapOf("path" to "/v1")))) {
            assertNull(surface.resolve("app", id, "Insert", wrong))
        }
        assertNull(appSurface(stock, AppData(), true, today).resolve("preview", id, "Insert", args))
    }

    @Test fun limitsAndListPagesControlTheRealTargets() {
        fun counterTargets(n: Int) = appSurface(counter, AppData(count = n), false, today).targets.values.map { it.event }
        assertEquals(listOf(AppEvent.Increment), counterTargets(0))
        assertEquals(listOf(AppEvent.Undo), counterTargets(MAX_COUNT))
        val full = AppData(items = (1..MAX_ITEMS).map { "Item $it" })
        val last = appSurface(list, full, false, today, offset = MAX_ITEMS)
        assertFalse(last.targets.values.any { it.event == AppEvent.Append || it.event == AppEvent.Next })
        assertTrue(last.targets.values.any { it.event == AppEvent.Previous })
        assertEquals(MAX_ITEMS - 1, last.targets.values.last { it.event == AppEvent.RemoveItem }.index)
        assertTrue("Item $MAX_ITEMS" in last.values())
        assertFalse("Item 1" in last.values())
        last.sample("last-page")
        assertThrows(IllegalArgumentException::class.java) {
            appSurface(counter.copy(actions = listOf("open")), AppData(), false, today)
        }
        assertThrows(IllegalArgumentException::class.java) { appSurface(counter, full, false, today) }
    }

    @Test fun summariesUseTheFullStoreButOnlySendRecentVisibleRowsToTheLocalRenderer() {
        val rows = (1..RECORD_PAGE_SIZE).map { PageRow(it.toLong(), it - 1, row + ("item" to "Item $it")) }
        val page = RecordPage(rows, MAX_STORED_ROWS, emptyMap(), null, emptySet())
        val metric = stock.form!!.metrics.single()
        val overview = RecordOverview(MAX_STORED_ROWS, mapOf(metric to "319500.00"), null, page, today)
        val summary = appSurface(stock, AppData(), false, today, overview)
        assertTrue(summary.values().containsAll(listOf("319500.00", "10000 entries", "Item 1", "Item 3", "31.95")))
        assertFalse("Item 4" in summary.values())
        assertFalse(summary.targets.values.any { it.event == AppEvent.Insert || it.event == AppEvent.NewEntry })
        assertTrue(summary.targets.values.any { it.event == AppEvent.Browse })
        summary.sample("stock-summary")
    }

    @Test fun cycleForecastHasAnExplicitLimitAndNeverShowsAStalePrediction() {
        val data = AppData(records = listOf("2026-11-08", "2026-12-06").map { mapOf(PERIOD_START to it) })
        val surface = appSurface(periodTracker(), data, false, today)
        assertTrue("Jan 3, 2027" in surface.values())
        assertTrue(surface.values().any { "Do not use for contraception" in it })
        assertEquals(listOf(0, 1), surface.targets.values.filter { it.event == AppEvent.RemoveStart }.map { it.index })
        val past = appSurface(periodTracker(), data, false, today.plusMonths(1))
        assertTrue("No estimate yet" in past.values())
        assertFalse("Jan 3, 2027" in past.values())
        surface.sample("cycle-summary")
    }

    @Test fun runningAndPausedClocksExposeOnlyApplicableTransitions() {
        val design = parseForm("Focus|timer|1200,300")
        val running = IntervalTimer(1200, 300).start(800L)
        val active = appSurface(design, AppData(), false, today, timer = running)
        val paused = appSurface(design, AppData(), false, today, timer = running.pause(1900L))
        assertEquals(listOf(AppEvent.Pause, AppEvent.Reset), active.targets.values.map { it.event })
        assertEquals(listOf(AppEvent.Resume, AppEvent.Reset), paused.targets.values.map { it.event })
        assertTrue(paused.inputs.isEmpty())
        active.sample("running-clock")
        paused.sample("paused-clock")
    }

    @Test fun optionalFiltersWorkOnBothSidesOfThePageBoundaryWithoutLeakingOtherRows() {
        fun expense(category: String, amount: String) =
            mapOf("category" to category, "amount" to amount, "date" to today.toString())
        val transit = expense("Transit", "18.25")
        val groceries = expense("Groceries", "42.80")
        val data = AppData(records = listOf(transit, groceries))
        val design = expenseTracker()
        val form = appSurface(design, data, false, today, view = RecordView(editingFilters = true))
        val id = form.targets.entries.single { it.value.event == AppEvent.ApplyFilters }.key
        val inputs = mapOf("arg0" to "", "arg1" to "Transit", "arg2" to "", "arg3" to "")
        val fields = form.resolve("app", id, "ApplyFilters", inputs)!!.second.filterValues(String::isNotBlank)
        assertEquals(mapOf("eq.category" to "Transit"), fields)
        assertNull(form.resolve("app", id, "ApplyFilters", inputs - "arg0"))
        form.sample("filter-editor")
        val view = RecordView(filters = fields)
        val local = appSurface(design, data, false, today, view = view)
        val page = RecordPage(listOf(PageRow(3, 2, transit)), 1, mapOf("amount" to "18.25"), null, emptySet())
        val all = page.copy(rows = listOf(PageRow(4, 3, groceries)), total = 26, sums = mapOf("amount" to "1088.25"))
        val overview = RecordOverview(26, emptyMap(), null, all, today)
        val paged = appSurface(design, AppData(), false, today, overview, view = view.copy(page = page))
        assertEquals(local.messages, paged.messages)
        assertTrue(local.values().containsAll(listOf("18.25", "1 entry", "Transit", "Matching entries")))
        assertFalse(local.values().any { it in listOf("42.80", "Groceries", "61.05", "1088.25", "New entry") })
        val empty = appSurface(design, data, false, today, view = RecordView(filters = mapOf("eq.category" to "Other")))
        assertTrue(empty.values().containsAll(listOf("No matching entries", "0.00", "0 entries", "Clear")))
        assertFalse("Browse entries" in empty.values())
        local.sample("filtered-expenses")
    }

    @Test fun breakdownAndCalendarUseTheRequestedSliceWhileKeepingTheFullMetric() {
        val design = parseForm("Costs|log|category:text,amount:decimal|sum(amount)|group(category)")
        val data = AppData(records = listOf("Transit", "Coffee").map {
            mapOf("category" to it, "amount" to "10.00")
        })
        val local = appSurface(design, data, false, today, view = RecordView(groupOffset = 0))
        assertTrue(local.values().containsAll(listOf("By Category", "Transit", "Coffee", "20.00")))
        assertFalse("Recent entries" in local.values())
        local.sample("grouped-costs")
        val rows = (1..26).associate { "Category $it" to listOf("Total 10.00") }
        val page = RecordPage(emptyList(), rows.size, emptyMap(), null, emptySet())
        val overview = RecordOverview(rows.size, mapOf(design.form!!.metrics.single() to "260.00"), null, page, today)
        val grouped = appSurface(design, AppData(), false, today, overview, view = RecordView(groupOffset = 0, groups = rows))
        assertTrue("Category 25" in grouped.values())
        assertFalse("Category 26" in grouped.values())
        assertEquals(listOf(25), grouped.targets.values.filter { it.event == AppEvent.GroupPage }.map { it.index })
        grouped.sample("paged-groups")
        val calendar = parseForm("Events|calendar|day:date,event:text|count()|-")
        val events = AppData(records = listOf(
            mapOf("day" to "2026-12-16", "event" to "Reading"),
            mapOf("day" to "2026-12-17", "event" to "Walk"),
        ))
        val selected = RecordView(day = today.plusDays(1))
        val calendarPage = appSurface(calendar, events, false, today, view = selected)
        assertTrue(calendarPage.values().containsAll(listOf("Walk", "Dec 17, 2026", "2 entries")))
        assertFalse("Reading" in calendarPage.values())
        val newEntry = appSurface(calendar, events, false, today, entering = true, view = selected)
        assertEquals("2026-12-17", newEntry.inputs.values.single { it.key == "day" }.initial)
        calendarPage.sample("calendar-day")
    }

    @Test fun localPageChangesPreserveDraftsWithoutPopulatingPreviews() {
        val design = parseForm("Costs|log|category:text,amount:decimal,budget:decimal|sum(amount) remaining(budget,amount)|group(category)")
        val draft = mapOf("category" to "Supplies", "amount" to "6.25")
        val updated = AppData(budget = "80.00")
        val surface = appSurface(design, updated, false, today, draft = draft)
        assertTrue(surface.values().containsAll(listOf("Supplies", "6.25", "80.00")))
        val preview = appSurface(design, updated, true, today, draft = draft)
        assertFalse("Supplies" in preview.values())
        assertTrue(preview.targets.isEmpty())
        val items = AppData(items = List(10) { "Item $it" })
        val second = appSurface(list, items, false, today, offset = LIST_PAGE, item = "Apples")
        assertTrue(second.values().containsAll(listOf("Apples", "Item 8", "Item 9")))
        assertFalse("Item 0" in second.values())
    }
}
