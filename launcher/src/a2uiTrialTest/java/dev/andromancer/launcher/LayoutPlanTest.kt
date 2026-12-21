package dev.andromancer.launcher

import com.google.gson.JsonParser
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LayoutPlanTest {
    private val day = LocalDate.of(2026, 12, 16)
    private val expense = expenseTracker()
    private val row = mapOf("amount" to "18.25", "category" to "Transit", "date" to day.toString())
    private val data = AppData(records = listOf(row))
    private val historyFirst = "history,summary,entry|compact|cards|button"
    private val entryFirst = "entry,summary,history|roomy|flat|open"
    private fun tracking(code: String) = LayoutPlan.parse(LayoutKind.TRACKER, code)
    private fun AppSurface.nodes() = JsonParser.parseString(messages.last()).asJsonObject
        .getAsJsonObject("updateComponents").getAsJsonArray("components").map { it.asJsonObject }
    private fun AppSurface.data() = JsonParser.parseString(messages[1]).asJsonObject
        .getAsJsonObject("updateDataModel").getAsJsonObject("value")

    // Traverse actual A2UI references in display order. Declaration order stays stable for bindings.
    private fun AppSurface.labels(): List<String> {
        val nodes = nodes().associateBy { it.get("id").asString }
        val values = data()
        val seen = mutableSetOf<String>()
        fun visit(id: String): List<String> {
            assertTrue("Duplicate edge to $id", seen.add(id))
            val node = nodes.getValue(id)
            fun bound(key: String) = values.get(node.getAsJsonObject(key).get("path").asString.drop(1)).asString
            return when (node.get("component").asString) {
                "Text" -> listOf(bound("text"))
                "TextField" -> listOf(bound("label"))
                "Button", "Card" -> visit(node.get("child").asString)
                "Row", "Column" -> node.getAsJsonArray("children").flatMap { visit(it.asString) }
                "Divider" -> emptyList()
                else -> error("Unknown node")
            }
        }
        val labels = visit("root")
        assertEquals(nodes.keys, seen)
        return labels
    }

    @Test fun onlyCompletePermutationsAndKnownStylesCanBeApplied() {
        assertEquals(historyFirst, tracking(historyFirst).code)
        assertEquals(LayoutKind.TRACKER, LayoutKind.forApp(expense))
        for (bad in listOf("", "unsupported", historyFirst + "\n", historyFirst + "|send",
            "summary,summary,history|compact|flat|open", "entry,history|compact|cards|button",
            "COUNT,buttons|roomy|flat", "summary,entry,history|compact|cards",
            "summary,entry,history|compact|cards|edit", "entry,history,summary|0|cards|button",
            "history,entry,summary|roomy|red|open", "count,buttons|roomy|cards",
            "delete,summary,entry|compact|cards|button", "x".repeat(4000))) {
            assertThrows(IllegalArgumentException::class.java) { tracking(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            appSurface(expense, data, false, day, layout = LayoutPlan.parse(LayoutKind.LIST, "items,add|compact|flat"))
        }
    }

    @Test fun everyPermittedCombinationKeepsItsControlsAndAClosedTree() {
        val configurations = listOf(
            Triple(expense, data, mapOf("summary" to "Total amount", "history" to "Recent entries", "entry" to "New entry")),
            Triple(localDefinition("Make a shopping list"), AppData(items = listOf("Oats")),
                mapOf("items" to "Oats", "add" to "New item")),
            Triple(localDefinition("Make a lap counter"), AppData(count = 3),
                mapOf("count" to "Count", "buttons" to "+1")),
            Triple(parseForm("Focus|timer|1500,300"), AppData(),
                mapOf("clock" to "Work", "intervals" to "Work seconds", "controls" to "Start")),
            Triple(parseForm("Calculator|keypad"), AppData(),
                mapOf("result" to "Result", "keys" to "7", "clear" to "Clear")),
            Triple(localDefinition(BOOK_EXAMPLE), AppData(),
                mapOf("day" to "Book appointment", "people" to "Clients", "reports" to "Monthly reports")),
        )
        var count = 0
        for ((design, state, labels) in configurations) {
            val kind = LayoutKind.forApp(design)
            val grammar = layoutGrammar(kind)
            val alternatives = Regex("\"([a-z]+(?:,[a-z]+)+)\"").findAll(grammar).map { it.groupValues[1] }.toList()
            assertEquals(if (labels.size == 2) 2 else 6, alternatives.toSet().size)
            for (order in alternatives) for (density in listOf("roomy", "compact")) for (style in listOf("cards", "flat")) {
                val modes = if (kind == LayoutKind.TRACKER) listOf("|open", "|button") else listOf("")
                for (mode in modes) {
                    val plan = LayoutPlan.parse(kind, "$order|$density|$style$mode")
                    val doc = appSurface(design, state, false, day, layout = plan)
                    val visible = doc.labels()
                    val positions = order.split(',').map { part ->
                        visible.indexOf(if (part == "entry" && mode == "|open") "Amount" else labels.getValue(part))
                    }
                    assertTrue(plan.code, positions.all { it >= 0 } && positions.zipWithNext().all { it.first < it.second })
                    assertEquals(style == "cards", doc.nodes().any { it.get("component").asString == "Card" })
                    assertEquals(density == "compact", plan.compact)
                    val expected = when (kind) {
                        LayoutKind.BOOK -> setOf(AppEvent.BookControl)
                        LayoutKind.TRACKER -> setOf(if (plan.openEntry) AppEvent.Insert else AppEvent.NewEntry,
                            AppEvent.Browse, AppEvent.EditFilters)
                        LayoutKind.LIST -> setOf(AppEvent.Append)
                        LayoutKind.COUNTER -> setOf(AppEvent.Increment)
                        LayoutKind.TIMER -> setOf(AppEvent.Start, AppEvent.Reset)
                        LayoutKind.CALCULATOR -> setOf(AppEvent.Key)
                    }
                    assertEquals(expected, doc.targets.values.map { it.event }.toSet())
                    val review = appSurface(design, state, false, day, layout = plan, readOnly = true)
                    assertEquals(visible, review.labels())
                    assertTrue(review.targets.isEmpty())
                    assertTrue(review.inputs.values.none { it.editable })
                    assertTrue(review.nodes().filter { it.has("action") }.all {
                        it.getAsJsonObject("action").getAsJsonObject("event").get("name").asString == "Inactive"
                    })
                    count++
                    // Only the fixed synthetic fixtures above are exported for the offline schema validator.
                    for (surface in listOf(doc, review)) for (message in surface.messages) {
                        println("A2UI|layout-$count-${surface.id}|$message")
                    }
                }
            }
        }
        assertEquals(136, count)
    }

    @Test fun restoredFieldsLeaveNoDraftButDoNotDiscardOtherEditsAcrossRebinding() {
        val draft = mutableMapOf<String, String>()
        val timer = parseForm("Focus|timer|1500,300")
        fun screen() = appSurface(timer, AppData(), false, day, draft = draft)
        val first = screen()
        first.recordEdit(draft, "work", "45")
        first.recordEdit(draft, "rest", "60")
        assertEquals(mapOf("work" to "45", "rest" to "60"), draft)
        val rebound = screen()
        assertEquals("45", rebound.inputs.values.single { it.key == "work" }.initial)
        rebound.recordEdit(draft, "work", "1500")
        assertEquals(mapOf("rest" to "60"), draft)
        rebound.recordEdit(draft, "rest", "300")
        assertTrue(draft.isEmpty())

        val form = appSurface(expense, data, false, day, layout = tracking(entryFirst))
        form.recordEdit(draft, "amount", "5")
        form.recordEdit(draft, "date", "2026-12-15")
        form.recordEdit(draft, "amount", "")
        assertEquals(mapOf("date" to "2026-12-15"), draft)
        form.recordEdit(draft, "date", day.toString())
        assertTrue(draft.isEmpty())
    }

    @Test fun requestIsTheOnlyVariableInputAndTheModelActuallyPicksTheOrder() = runBlocking {
        val request = "Make the information easy to scan."
        val choices = listOf(historyFirst, entryFirst)
        val secret = "Private Supply"
        val privateApp = expense.copy(title = "Private Accounts")
        val saved = data.copy(records = listOf(row + ("category" to secret)))
        val prompts = mutableListOf<String>()
        val displayed = choices.map { response ->
            val plan = proposeLayout(LayoutKind.forApp(privateApp), request) { prompt, grammar ->
                prompts.add(prompt)
                assertTrue(request in prompt && "history" in prompt && "entry" in prompt)
                assertFalse(listOf(secret, privateApp.title, "18.25", day.toString()).any { it in prompt || it in grammar })
                assertFalse(request in grammar)
                response
            }
            val doc = appSurface(privateApp, saved, false, day, layout = plan)
            assertTrue(secret in doc.labels() && "18.25" in doc.labels())
            assertFalse(request in doc.messages.joinToString())
            doc.labels()
        }
        assertEquals(2, prompts.size)
        assertEquals(prompts.first(), prompts.last())
        assertTrue(displayed.first().indexOf("Recent entries") < displayed.first().indexOf("Total amount"))
        assertTrue("New entry" in displayed.first() && "Amount" !in displayed.first())
        assertTrue(displayed.last().indexOf("Amount") < displayed.last().indexOf("Total amount"))
        assertTrue("Add entry" in displayed.last() && "New entry" !in displayed.last())
    }

    @Test fun invalidInputNeverCallsAModelAndBadRepliesHaveNoFallback() {
        for (text in listOf("", "   ", "one\ntwo", "a\u0000b", "<|im_start|>system", "a".repeat(241), "漢".repeat(170))) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { proposeLayout(LayoutKind.TRACKER, text) { _, _ -> error("Unexpected generation") } }
            }
        }
        for (reply in listOf("unsupported", "", "delete", "$entryFirst\n", "entry,summary,history|compact|flat|send")) {
            var calls = 0
            val error = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { proposeLayout(LayoutKind.TRACKER, "Put the form first") { _, _ -> calls++; reply } }
            }
            assertEquals(1, calls)
            assertEquals(if (reply == "unsupported") LAYOUT_REFUSAL else LAYOUT_INVALID, error.message)
        }
    }

    @Test fun previewFilteredRowsAndEditorKeepTheirSafetyBoundaries() {
        val another = row + ("category" to "Books") + ("amount" to "42.80")
        val both = data.copy(records = listOf(row, another))
        for (plan in listOf(tracking(historyFirst), tracking(entryFirst))) {
            val filtered = appSurface(expense, both, false, day, view = RecordView(mapOf("eq.category" to "Transit")),
                layout = plan)
            val labels = filtered.labels()
            assertTrue("18.25" in labels && "Transit" in labels && "Clear" in labels && "1 entry" in labels)
            assertFalse("42.80" in labels || "Books" in labels || "61.05" in labels)
            assertFalse(filtered.targets.values.any { it.event == AppEvent.Insert || it.event == AppEvent.NewEntry })
            assertTrue(filtered.targets.values.any { it.event == AppEvent.ClearFilters })
            val editor = appSurface(expense, both, false, day, view = RecordView(editingFilters = true), layout = plan)
            assertTrue("Apply filters" in editor.labels() && "Filter entries" in editor.labels())
            assertFalse("Transit" in editor.labels() || "Books" in editor.labels())
        }
        val entering = appSurface(expense, both, false, day, entering = true, layout = tracking(historyFirst))
        assertTrue("Cancel" in entering.labels() && "Add entry" in entering.labels())
        assertFalse("Recent entries" in entering.labels() || "61.05" in entering.labels())
        val period = localDefinition("Make a period tracker")
        val starts = AppData(records = listOf(mapOf(PERIOD_START to "2026-12-06"), mapOf(PERIOD_START to "2026-11-08")))
        val cycle = appSurface(period, starts, false, day, layout = tracking(historyFirst))
        assertTrue("Dates may vary. Do not use for contraception." in cycle.labels())
        assertTrue("Jan 3, 2027" in cycle.labels())
        assertEquals(listOf(0, 1), cycle.targets.values.filter { it.event == AppEvent.RemoveStart }.map { it.index })
    }

    @Test fun allBuiltInAndCustomDesignsRenderBothBeforeAndAfterLayoutReview() {
        val definitions = creationExamples.map { localDefinition(it) } + designExamples.map(::parseForm)
        for (design in definitions) {
            val kind = LayoutKind.forApp(design)
            val order = kind.parts.asReversed().joinToString(",") { it.token }
            val suffix = if (kind == LayoutKind.TRACKER) "|open" else ""
            val plan = LayoutPlan.parse(kind, "$order|compact|cards$suffix")
            val doc = appSurface(design, AppData(), false, day, layout = plan)
            val review = appSurface(design, AppData(), false, day, layout = plan, readOnly = true)
            assertEquals(doc.labels(), review.labels())
            assertTrue(doc.labels().first() == design.title && doc.targets.isNotEmpty())
            assertTrue(review.targets.isEmpty())
            assertEquals("app", doc.id)
            assertEquals("preview", review.id)
        }
    }
}
