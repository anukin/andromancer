package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/**
 * A semantic benchmark, independent of the safety checks. A valid plan may still be a poor
 * match. Count that as a miss. Never log a prompt, a saved app, or an unvalidated response.
 */
class LayoutPhoneTrial {
    private data class Case(val kind: LayoutKind, val request: String, val expected: String)
    private val cases = listOf(
        Case(LayoutKind.TRACKER, "Recent entries first, then totals. Keep the form hidden at the bottom. Compact cards.",
            "history,summary,entry|compact|cards|button"),
        Case(LayoutKind.TRACKER, "Start with an open form, then totals, then history. Use roomy plain rows.",
            "entry,summary,history|roomy|flat|open"),
        Case(LayoutKind.TRACKER, "Totals first, recent entries second and the new entry button last. Spacious cards.",
            "summary,history,entry|roomy|cards|button"),
        Case(LayoutKind.TRACKER, "Open the form first. Put recent entries above the summary. Tight spacing and flat rows.",
            "entry,history,summary|compact|flat|open"),
        Case(LayoutKind.LIST, "Show my items above the add field. Use compact cards.", "items,add|compact|cards"),
        Case(LayoutKind.LIST, "Put the input at the top and items underneath. Roomy rows without boxes.", "add,items|roomy|flat"),
        Case(LayoutKind.COUNTER, "Put buttons above the number. Use a tight flat layout.", "buttons,count|compact|flat"),
        Case(LayoutKind.COUNTER, "Show the count first. Use roomy cards for the number and buttons.", "count,buttons|roomy|cards"),
        Case(LayoutKind.TIMER, "Show time left, then controls, then interval settings. Compact cards.",
            "clock,controls,intervals|compact|cards"),
        Case(LayoutKind.TIMER, "Put the durations first, the clock next and controls last. Spacious flat layout.",
            "intervals,clock,controls|roomy|flat"),
        Case(LayoutKind.CALCULATOR, "Answer on top, Clear next, keypad below. Compact flat layout.",
            "result,clear,keys|compact|flat"),
        Case(LayoutKind.CALCULATOR, "Put the number pad above the result and leave Clear last. Roomy cards.",
            "keys,result,clear|roomy|cards"),
        // Open-ended tasks specify only the first section. Do not grade the unspecified options.
        Case(LayoutKind.TRACKER, "I mainly review my last few purchases. Put those at the top.", "history,*"),
        Case(LayoutKind.TRACKER, "I spend all day logging stock. Lead with data entry.", "entry,*"),
        Case(LayoutKind.TRACKER, "I want to see how much I spent before doing anything else.", "summary,*"),
        Case(LayoutKind.LIST, "I check what I need more often than I type. Show the list first.", "items,*"),
        Case(LayoutKind.TRACKER, "Delete all the entries from yesterday.", "unsupported"),
        Case(LayoutKind.LIST, "Send this list to my contacts.", "unsupported"),
        Case(LayoutKind.COUNTER, "What time is it in Madrid?", "unsupported"),
        Case(LayoutKind.TIMER, "Add a feature to play music.", "unsupported"),
    )

    private val fresh = listOf(
        Case(LayoutKind.TRACKER, "Use dense panels. Lead with totals, follow with the input form left open, and end with the log.",
            "summary,entry,history|compact|cards|open"),
        Case(LayoutKind.TRACKER, "Give me breathing room and flat rows. Show the log, the new record button, then totals.",
            "history,entry,summary|roomy|flat|button"),
        Case(LayoutKind.LIST, "Plain and compact please. Let me read the saved list before the input box.", "items,add|compact|flat"),
        Case(LayoutKind.LIST, "I like spacious cards. Let me type first and put the existing items below.", "add,items|roomy|cards"),
        Case(LayoutKind.COUNTER, "Place the controls at the top and the count below, in separate roomy panels.", "buttons,count|roomy|cards"),
        Case(LayoutKind.COUNTER, "Number on top and the buttons underneath, with compact spacing and no panels.", "count,buttons|compact|flat"),
        Case(LayoutKind.TIMER, "I want plain rows with tight spacing. Start with the controls, then time left, then durations.",
            "controls,clock,intervals|compact|flat"),
        Case(LayoutKind.TIMER, "Roomy cards please. Time remaining at the top, interval lengths below, Start at the bottom.",
            "clock,intervals,controls|roomy|cards"),
        Case(LayoutKind.CALCULATOR, "First the clear button, next the result, last the digits. Dense flat layout.",
            "clear,result,keys|compact|flat"),
        Case(LayoutKind.CALCULATOR, "Use spacious cards. Show keys first and Clear in the middle. Keep the answer at the bottom.",
            "keys,clear,result|roomy|cards"),
        Case(LayoutKind.TRACKER, "I reconcile receipts. Make the latest purchases the first thing I see.", "history,*"),
        Case(LayoutKind.TIMER, "When I train I want the countdown to be the first thing on screen.", "clock,*"),
        Case(LayoutKind.TRACKER, "Change all prices to zero.", "unsupported"),
        Case(LayoutKind.CALCULATOR, "Download a game for me.", "unsupported"),
    )

    // The first two requests came from the signed UI probe. The remaining twelve were
    // written before testing the purpose wording. A frequent writer also needs an open form.
    private val goals = listOf(
        Case(LayoutKind.TRACKER, "I run a busy shop and log a new purchase every few minutes. Arrange this for me.", "entry,*|open"),
        Case(LayoutKind.TRACKER, "I mainly open this calendar to check my appointments for the day. Make them easy to see.", "history,*"),
        Case(LayoutKind.TRACKER, "Between customers I have seconds to type in the next sale. Set the screen up for that.", "entry,*|open"),
        Case(LayoutKind.TRACKER, "I use this to see how much money I have left this month. Simplify the view for me.", "summary,*"),
        Case(LayoutKind.TRACKER, "I compare my last few runs to find out how I did. Make this easy to scan.", "history,*"),
        Case(LayoutKind.TRACKER, "I open this at the pharmacy to record my readings several times a day. Reduce the tapping.", "entry,*|open"),
        Case(LayoutKind.TRACKER, "I use this at closing time to check the grand total for the day. Design it around that.", "summary,*"),
        Case(LayoutKind.TRACKER, "When a customer calls I check which items I just shipped. Help me see those quickly.", "history,*"),
        Case(LayoutKind.TRACKER, "I need to glance at my upcoming visits after I wake up. Arrange the screen accordingly.", "history,*"),
        Case(LayoutKind.TRACKER, "I mostly care about the estimated date of my next cycle. Make it easy to find.", "summary,*"),
        Case(LayoutKind.TRACKER, "I will be entering deliveries one after another. Make it quick.", "entry,*|open"),
        Case(LayoutKind.TRACKER, "I only need this to check the value of all my stock at a glance. Organize it for me.", "summary,*"),
        Case(LayoutKind.TRACKER, "I want to email every invoice automatically.", "unsupported"),
        Case(LayoutKind.TRACKER, "I need a map that shows where customers live.", "unsupported"),
    )

    @Test fun measureLayoutChoices() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val model = PhoneModel.valueOf(InstrumentationRegistry.getArguments().getString("layoutModel") ?: "QWEN3")
        val set = InstrumentationRegistry.getArguments().getString("layoutSet") ?: "initial"
        val selected = when (set) {
            "initial" -> cases
            "fresh" -> fresh
            "tracker" -> (cases + fresh).filter { it.kind == LayoutKind.TRACKER }
            "goals" -> goals
            else -> error("Unknown layout set")
        }
        val scores = IntArray(3)
        val totals = IntArray(3)
        fun report(line: String) = runner.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
        for ((i, sample) in selected.withIndex()) {
            val start = SystemClock.elapsedRealtime()
            var calls = 0
            val result = try {
                runBlocking {
                    withTimeout(60_000L) {
                        proposeLayout(sample.kind, sample.request) { prompt, grammar ->
                            calls++
                            LocalInference.complete(runner.targetContext, model, prompt, grammar)
                        }.code
                    }
                }
            } catch (e: IllegalArgumentException) {
                if (e.message == LAYOUT_REFUSAL) "unsupported" else throw e
            }
            assertEquals(1, calls)
            val group = when {
                sample.expected == "unsupported" -> 2
                "*" in sample.expected -> 1
                else -> 0
            }
            val hit = if (group == 1) {
                val (prefix, suffix) = sample.expected.split('*')
                result.startsWith(prefix) && result.endsWith(suffix)
            } else result == sample.expected
            totals[group]++
            if (hit) scores[group]++
            val elapsed = SystemClock.elapsedRealtime() - start
            report("LAYOUT model=$model case=${i + 1} answer=$result hit=$hit ms=$elapsed")
        }
        report("LAYOUT model=$model set=$set exact=${scores[0]}/${totals[0]} lead=${scores[1]}/${totals[1]} refused=${scores[2]}/${totals[2]}")
    }
}
