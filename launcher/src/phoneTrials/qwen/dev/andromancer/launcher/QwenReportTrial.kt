package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** A development set of synthetic report requests. No model sees stored inputs or answers. */
class QwenReportTrial {
    @Test fun fiveReportIntentsAndFiveParaphrases() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val cases = listOf(
            "Which customer generated the most revenue?" to "top_customer|all",
            "Compare this month's expenses with last month." to "compare_expenses|both_months",
            "What is my average cycle length over the last six months?" to "cycle_length|six_months",
            "Which invoices remain unpaid?" to "unpaid|all",
            "Show monthly revenue as a chart." to "monthly_billing|all",
            "Who did we bill the most?" to "top_customer|all",
            "Compare spending this month to last month" to "compare_expenses|both_months",
            "My mean cycle length in the past 6 months" to "cycle_length|six_months",
            "List invoices marked unpaid" to "unpaid|all",
            "Plot our invoice totals by month" to "monthly_billing|all",
        )
        var correct = 0
        for ((index, example) in cases.withIndex()) {
            val (text, code) = example
            assertEquals(text, recordQuestion(text))
            val start = SystemClock.elapsedRealtime()
            var calls = 0
            var response = ""
            val proposal = try {
                runBlocking {
                    withTimeout(60_000L) {
                        planQuestion(text) { prompt ->
                            calls++
                            assertEquals(reportPrompt(text), prompt)
                            LocalInference.question(runner.targetContext, PhoneModel.QWEN3, prompt).also {
                                response = it
                            }
                        }
                    }
                }
            } catch (_: IllegalArgumentException) { null }
            val passed = calls == 1 && response == code && proposal == reportIntent(text) && proposal != null
            if (passed) correct++
            val elapsed = SystemClock.elapsedRealtime() - start
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nREPORT case=" + (index + 1) + " expected=$code calls=$calls pass=$passed ms=$elapsed\n")
            })
        }
        assertEquals(cases.size, correct)
    }
}
