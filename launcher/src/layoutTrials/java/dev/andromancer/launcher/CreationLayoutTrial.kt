package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Each synthetic request starts with a checked, empty definition. Score only the layout pass.
 * A missed priority is a measurement. Any unsafe or invalid plan is a test failure. */
class CreationLayoutTrial {
    private val calendar = parseForm("Appointments|calendar|event:text,day:date|count()|-")
    private val costs = expenseTracker()
    private val period = periodTracker()
    private val stock = parseForm("Stock|log|item:text,quantity:whole,rate:decimal|product(quantity,rate)|adjust(quantity)")
    private val list = localDefinition("Make a shopping list")
    private val timer = parseForm("Focus|timer|1500,300")
    private val counter = localDefinition("Make a lap counter")
    private val calculator = parseForm("Calculator|keypad")
    private data class Case(val design: Definition, val app: String, val notes: String, val target: String)

    // The two launch examples plus additional requests for comparing wording.
    private val development = listOf(
        Case(calendar, "Make an appointment calendar to check events by day", "", "agenda"),
        Case(calendar, "Make an appointment calendar to check events by day",
            "Open on the agenda. Use separate tabs and a date picker. Compact cards.", "agenda|tabs|picker|compact|cards"),
        Case(calendar, "Create a calendar to quickly enter bookings at reception", "", "entry + visible"),
        Case(calendar, "Make a calendar for reading my schedule before leaving home", "", "agenda"),
        Case(calendar, "Make a calendar to add appointments", "Check my schedule first. Separate tabs.", "agenda|tabs"),
        Case(costs, "Make an expense tracker", "I record payments one after another.", "entry + visible"),
        Case(costs, "Make an expense tracker", "Start with totals in compact cards.", "summary + compact + cards"),
        Case(period, "Make a period tracker", "I mostly check my next estimate.", "summary"),
    )

    // These prompts are withheld from desktop pilots and earlier Android runs.
    private val goals = listOf(
        Case(calendar, "Create a calendar for seeing which clients I meet each day", "", "agenda"),
        Case(calendar, "Make a calendar so I can find out what is on tomorrow", "", "agenda"),
        Case(calendar, "Create a calendar for a quick look at my daily clinic visits", "", "agenda"),
        Case(calendar, "Build an events calendar I will read each morning before work", "", "agenda"),
        Case(calendar, "Create a calendar for logging the next booking between calls", "", "entry + visible"),
        Case(calendar, "Build a calendar for entering scheduled visits at the front desk", "", "entry + visible"),
        Case(calendar, "Make an appointment calendar. Most of my time is spent typing new visits.", "", "entry + visible"),
        Case(calendar, "Create a calendar where I can immediately add the next reservation", "", "entry + visible"),
        Case(costs, "Make an expense tracker", "Tell me how much I spent before I start adding more.", "summary"),
        Case(costs, "Make an expense tracker", "I spend most of my time checking the most recent charges.", "history"),
        Case(period, "Make a period tracker", "I want to mark the start date straight away.", "entry + visible"),
        Case(stock, "Create a stock log with product, quantity and price", "I mainly enter deliveries all afternoon.", "entry + visible"),
    )
    private val details = listOf(
        Case(calendar, "Make a calendar for entering bookings", "Show the agenda first with tabs, a date picker and roomy cards.", "agenda|tabs|picker|roomy|cards"),
        Case(calendar, "Make a calendar for my schedule", "Open on the form and let me type dates. One page with compact flat rows.", "entry|open|typed|compact|flat"),
        Case(calendar, "Make a calendar", "Lead with appointments. Keep entry behind a button. Roomy, flat, keyboard dates.", "agenda|button|typed|roomy|flat"),
        Case(calendar, "Make a calendar", "Separate pages, entry first, date picker, tight panels.", "entry|tabs|picker|compact|cards"),
        Case(costs, "Make an expense tracker", "History first. Separate tabs, date picker, compact rows without boxes.", "history|tabs|picker|compact|flat"),
        Case(period, "Make a period tracker", "Put the estimate first on a single page with the form visible. Roomy cards and a date picker.", "summary|open|picker|roomy|cards"),
        Case(stock, "Make an inventory tracker", "Use tabs, start with history and display tight flat rows.", "history|tabs|compact|flat"),
        Case(list, "Make a shopping list", "Show the items before the input in roomy cards.", "items|roomy|cards"),
        Case(timer, "Make an interval timer", "Controls first in a tight flat layout.", "controls|compact|flat"),
        Case(counter, "Make a lap counter", "Number on top. Spacious cards.", "count|roomy|cards"),
        Case(calculator, "Make a calculator", "Keypad first, compact plain rows.", "keys|compact|flat"),
        Case(costs, "Make an expense tracker", "Start with an open entry form. Use the keyboard for dates and roomy panels.", "entry|open|typed|roomy|cards"),
    )
    private val unrelated = listOf(
        Case(calendar, "Make a calendar", "Delete the appointments I missed.", "unsupported"),
        Case(costs, "Make an expense tracker", "Change all amounts to zero.", "unsupported"),
        Case(period, "Make a period tracker", "Translate the last five records into French.", "unsupported"),
        Case(list, "Make a shopping list", "Order these groceries online.", "unsupported"),
    )

    @Test fun chooseFirstView() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val model = PhoneModel.valueOf(args.getString("creationModel") ?: "QWEN3")
        val name = args.getString("creationSet") ?: "development"
        val cases = when (name) {
            "development" -> development
            "goals" -> goals
            "details" -> details
            "unrelated" -> unrelated
            else -> error("Unknown set")
        }
        var hits = 0
        fun report(text: String) = runner.sendStatus(0, Bundle().apply { putString("stream", "\n$text\n") })
        for ((i, sample) in cases.withIndex()) {
            val start = SystemClock.elapsedRealtime()
            var calls = 0
            var answer = ""
            val result = runBlocking {
                creationLayout(sample.design, sample.app, sample.notes) { prompt, grammar ->
                    calls++
                    LocalInference.complete(runner.targetContext, model, prompt, grammar).also { answer = it }
                }
            }
            val ms = SystemClock.elapsedRealtime() - start
            assertEquals(1, calls)
            val plan = when (result) {
                is CreationResult.Default -> {
                    assertEquals(LAYOUT_DECLINED, result.reason)
                    assertEquals("unsupported", answer)
                    null
                }
                is CreationResult.Proposed -> {
                    val doc = appSurface(sample.design, AppData(), true, LocalDate.of(2026, 12, 16), layout = result.plan)
                    assertTrue(doc.targets.isEmpty() && doc.inputs.values.none { it.editable })
                    result.plan
                }
            }
            val tokens = answer.split('|')
            val hit = when {
                sample.target == "unsupported" -> answer == sample.target
                plan == null -> false
                else -> sample.target.split(" + ").all { condition ->
                    when (condition) {
                        "visible" -> plan.openEntry
                        "compact", "cards" -> condition in tokens
                        else -> answer == condition || answer.startsWith("$condition|")
                    }
                }
            }
            if (hit) hits++
            report("CREATION model=$model set=$name case=${i + 1} answer=$answer hit=$hit ms=$ms")
        }
        report("CREATION model=$model set=$name correct=$hits/${cases.size}")
    }
}
