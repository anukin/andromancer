package dev.andromancer.launcher

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CreationSurfaceTest {
    private val today = LocalDate.of(2026, 12, 16)
    private val calendar = parseForm("Appointments|calendar|day:date,event:text|count()|-")

    @Test fun aClosedFormInCreationPreviewMatchesTheFirstLiveScreen() {
        val plan = LayoutPlan.parse(LayoutKind.TRACKER, "history,summary,entry|compact|cards|button")
        for (design in listOf(calendar, expenseTracker(), periodTracker())) {
            val preview = appSurface(design, AppData(), true, today, layout = plan)
            val live = appSurface(design, AppData(), false, today, layout = plan)
            assertTrue("Preview exposed a form behind New entry", preview.inputs.isEmpty())
            assertTrue(preview.targets.isEmpty())
            assertTrue(live.inputs.isEmpty())
            assertTrue(live.targets.values.any { it.event == AppEvent.NewEntry })
            assertTrue(preview.messages[1].contains("New entry"))
            assertEquals(values(live), values(preview))
        }
    }

    private fun values(doc: AppSurface) = JsonParser.parseString(doc.messages[1]).asJsonObject
        .getAsJsonObject("updateDataModel").getAsJsonObject("value")

    private fun nodes(doc: AppSurface) = JsonParser.parseString(doc.messages.last()).asJsonObject
        .getAsJsonObject("updateComponents").getAsJsonArray("components").map { it.asJsonObject }

    private fun verifyBindings(doc: AppSurface, preview: Boolean, plan: LayoutPlan) {
        val tree = nodes(doc)
        val ids = tree.map { it["id"].asString }
        assertEquals("root", ids.first())
        assertEquals(ids.size, ids.toSet().size)
        val refs = tree.flatMap { node ->
            node["children"]?.asJsonArray?.map { it.asString }
                ?: node["tabs"]?.asJsonArray?.map { it.asJsonObject["child"].asString }
                ?: listOfNotNull(node["child"]?.asString)
        }
        assertEquals(ids.drop(1).sorted(), refs.sorted())
        val byId = tree.associateBy { it["id"].asString }
        val reached = mutableSetOf<String>()
        fun visit(id: String) {
            assertTrue("Cycle or reused node $id", reached.add(id))
            val node = byId.getValue(id)
            node["children"]?.asJsonArray?.forEach { visit(it.asString) }
            node["child"]?.let { visit(it.asString) }
            node["tabs"]?.asJsonArray?.forEach { visit(it.asJsonObject["child"].asString) }
        }
        visit("root")
        assertEquals(ids.toSet(), reached)
        assertEquals(if (plan.tabs) 1 else 0, tree.count { it["component"].asString == "Tabs" })
        for ((id, field) in doc.inputs) {
            val picker = plan.dateInput == "picker" && field.type == ArgumentType.DATE
            assertEquals(if (picker) "DateTimeInput" else "TextField", byId.getValue(id)["component"].asString)
            assertEquals(!preview, field.editable)
        }
        assertEquals(preview, doc.targets.isEmpty())
        if (preview) tree.filter { it.has("action") }.forEach {
            val event = it.getAsJsonObject("action").getAsJsonObject("event")
            assertEquals("Inactive", event.get("name").asString)
            assertFalse(event.has("context"))
        }
    }

    @Test fun fullCreationMenuRendersTheSameContentBeforeAndAfterSaving() {
        val fixtures = listOf(
            calendar to 48, expenseTracker() to 72, periodTracker() to 72,
            parseForm("Notes|compact|title:text,body:text|count()|-") to 36,
            localDefinition("Make a shopping list") to 8, localDefinition("Make a lap counter") to 8,
            parseForm("Focus|timer|1500,300") to 12, parseForm("Calculator|keypad") to 12,
            localDefinition(BOOK_EXAMPLE) to 12,
        )
        var index = 0
        for ((design, expected) in fixtures) {
            val menu = CreationMenu(design)
            val codes = mutableSetOf<String>()
            val all = menu.choices.fold(listOf(emptyList<String>())) { prefixes, position ->
                prefixes.flatMap { prefix -> position.map { prefix + it } }
            }
            assertEquals(expected, all.size)
            for (choice in all) {
                val plan = menu.parse(choice.joinToString("|"))
                assertTrue(codes.add(plan.code))
                val preview = appSurface(design, AppData(), true, today, layout = plan)
                val live = appSurface(design, AppData(), false, today, layout = plan)
                assertEquals(plan.code, values(live), values(preview))
                // Compare actual parent/child order and tab bindings, not just the backing text.
                fun appearance(doc: AppSurface) = nodes(doc).onEach { it.remove("action") }
                assertEquals(plan.code, appearance(live), appearance(preview))
                assertEquals(live.inputs.keys, preview.inputs.keys)
                verifyBindings(preview, true, plan)
                verifyBindings(live, false, plan)
                if (design.form?.mode == "calendar") {
                    assertTrue(live.targets.values.any { it.event == AppEvent.NextDay })
                    assertEquals(LayoutPart.SUMMARY, plan.order.first())
                    assertEquals(if (choice.first() == "agenda") LayoutPart.HISTORY else LayoutPart.ENTRY,
                        plan.order[1])
                }
                index++
                for (screen in listOf(live, preview)) screen.messages.forEach {
                    println("A2UI|creation-$index-${screen.id}|$it")
                }
            }
        }
        assertEquals(280, index)
    }

    @Test fun tabOrderAndDayNavigationUseOnlyTheSelectedDay() {
        val menu = CreationMenu(calendar)
        val first = menu.parse("agenda|tabs|picker|compact|cards")
        val second = menu.parse("entry|tabs|typed|roomy|flat")
        val next = today.plusDays(1)
        val rows = listOf(today to "New booking", next to "Consultation", today to "Repair")
            .map { (d, title) -> mapOf("day" to d.toString(), "event" to title) }
        for (plan in listOf(first, second)) for (day in listOf(today, next)) {
            val doc = appSurface(calendar, AppData(records = rows), false, today,
                view = RecordView(day = day), layout = plan)
            val fields = values(doc)
            val labels = fields.entrySet().map { it.value.asString }
            assertEquals(day == today, "New booking" in labels)
            assertEquals(day == today, "Repair" in labels)
            assertEquals(day == next, "Consultation" in labels)
            assertTrue("3 events in calendar" in labels)
            assertTrue((if (day == today) "2 events" else "1 event") in labels)
            val tabs = nodes(doc).single { it["component"].asString == "Tabs" }
                .getAsJsonArray("tabs").map { fields[it.asJsonObject.getAsJsonObject("title")["path"].asString.drop(1)].asString }
            assertEquals(if (plan === first) listOf("Agenda", "Add event") else listOf("Add event", "Agenda"), tabs)
            assertEquals(day.toString(), doc.inputs.values.single { it.key == "day" }.initial)
            assertTrue(doc.targets.values.any { it.event == AppEvent.BrowseDay })
            assertEquals(1, doc.targets.values.count { it.event == AppEvent.Browse })
            assertTrue("All dates" in labels)
            assertEquals(2, nodes(doc).count { it["component"].asString == "Icon" })
        }
        val other = appSurface(calendar, AppData(records = rows), false, today,
            view = RecordView(day = next.plusDays(1)), layout = first)
        assertTrue("No events on this day" in other.messages[1] && "All dates" in other.messages[1])
        assertTrue(other.targets.values.any { it.event == AppEvent.Browse })
        assertFalse(other.targets.values.any { it.event == AppEvent.BrowseDay })
        assertFalse("New booking" in other.messages[1] || "Consultation" in other.messages[1])
        val end = LocalDate.of(9999, 12, 31)
        val start = LocalDate.of(1, 1, 1)
        for (day in listOf(start, end, LocalDate.of(2024, 2, 29), LocalDate.of(1969, 12, 31))) {
            assertEquals(day, dateAtUtc(dateMillis(day)))
            val doc = appSurface(calendar, AppData(), false, day, layout = first)
            val events = doc.targets.values.map { it.event }
            assertEquals(day > start, AppEvent.PreviousDay in events)
            assertEquals(day < end, AppEvent.NextDay in events)
        }
    }

    @Test fun aTypedFilterNeverBecomesAPickerAndAFilteredViewNeverExposesUnmatchedData() {
        val costs = expenseTracker()
        val plan = CreationMenu(costs).parse("entry|tabs|picker|compact|flat")
        val data = AppData(records = listOf("Tea" to "2.00", "Train" to "5.50").map { (item, price) ->
            mapOf("amount" to price, "category" to item, "date" to today.toString())
        })
        val form = appSurface(costs, data, false, today, view = RecordView(editingFilters = true), layout = plan)
        assertTrue(nodes(form).none { it["component"].asString in setOf("Tabs", "DateTimeInput") })
        assertTrue(form.inputs.values.any { it.key == "from.date" })
        val view = appSurface(costs, data, false, today,
            view = RecordView(filters = mapOf("eq.category" to "Train")), layout = plan)
        val labels = values(view).entrySet().map { it.value.asString }
        assertTrue("Train" in labels && "5.50" in labels && "Clear" in labels)
        assertFalse("Tea" in labels || "2.00" in labels || "7.50" in labels)
        assertFalse(view.targets.values.any { it.event in setOf(AppEvent.Insert, AppEvent.NewEntry) })
    }

    @Test fun browsingLivesWithEntriesEvenWhenFilteringRemovesTheAddTab() {
        val costs = expenseTracker()
        val plan = CreationMenu(costs).parse("entry|tabs|picker|compact|cards")
        val row = mapOf("amount" to "2.00", "category" to "Tea", "date" to today.toString())
        for (filter in listOf(null, "Tea", "Travel")) {
            val filters = if (filter == null) emptyMap() else mapOf("eq.category" to filter)
            val doc = appSurface(costs, AppData(records = listOf(row)), false, today,
                view = RecordView(filters = filters), layout = plan)
            val fields = values(doc)
            val tree = nodes(doc).associateBy { it["id"].asString }
            val tabs = tree.values.single { it["component"].asString == "Tabs" }
                .getAsJsonArray("tabs").associate {
                    val path = it.asJsonObject.getAsJsonObject("title")["path"].asString.drop(1)
                    fields[path].asString to tree.getValue(it.asJsonObject["child"].asString)
                }
            assertEquals(filter == null, "Add" in tabs)
            assertTrue("Entries" in tabs && "Overview" in tabs)
            val actions = tabs.getValue("Entries").getAsJsonArray("children").mapNotNull {
                doc.targets[it.asString]?.event
            }
            assertEquals("Browse should belong to Entries", filter != "Travel", AppEvent.Browse in actions)
            assertEquals(if (filter != "Travel") 1 else 0, doc.targets.values.count { it.event == AppEvent.Browse })
        }
    }
}
