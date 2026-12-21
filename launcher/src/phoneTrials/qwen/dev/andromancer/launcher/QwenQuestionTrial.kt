package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Independent wording trial. Only the synthetic question reaches the Android text generator. */
class QwenQuestionTrial {
    private val runner = InstrumentationRegistry.getInstrumentation()

    private fun report(message: String) {
        runner.sendStatus(0, Bundle().apply { putString("stream", "\nQUESTION $message\n") })
    }

    @Test fun proposeAndBindQuestionsWithoutDisclosingRecords() {
        evaluate("held-out.json", "31907cd43e485da6d096d32d17aeee17250a3c6eb9950387842e3e86d6ee1611")
    }

    @Test fun interpretIndependentParaphrases() {
        evaluate("second-blind.json", "b29d57ad125457a5101c33c24fe64d1a7f9c66482bed624af072793b3b0c0a3a")
    }

    private fun evaluate(file: String, expected: String) {
        val data = runner.context.assets.open("record-questions/$file").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        assertEquals(expected, digest)
        report("set=$file")
        val cases = JSONArray(data.decodeToString())
        assertEquals(12, cases.length())
        val invoice = SavedDesign(1, 1, parseForm(
            "Private Studio|log|customer:text,job:text,date:date,qty:whole,price:decimal|product(qty,price)|pdf(customer)"))
        val tracker = SavedDesign(2, 1, localDefinition("Make an expense tracker"))
        var accepted = 0
        var refused = 0
        var proposals = 0
        var routed = 0
        for (i in 0 until cases.length()) {
            val example = cases.getJSONObject(i)
            val question = example.getString("question")
            val home = recordQuestion(question) == question
            if (home) routed++
            val start = SystemClock.elapsedRealtime()
            var calls = 0
            var raw = "none"
            val intent = try {
                runBlocking {
                    withTimeout(60_000L) {
                        planQuestion(question) { prompt ->
                            check(++calls == 1)
                            assertEquals(questionPrompt(question), prompt)
                            assertFalse(prompt.contains("Private Studio"))
                            assertFalse(prompt.contains("Expense Tracker"))
                            LocalInference.question(runner.targetContext, PhoneModel.QWEN3, prompt).also { raw = it }
                        }
                    }
                }
            } catch (_: IllegalArgumentException) { null }
            val duration = SystemClock.elapsedRealtime() - start
            val kind = example.getString("intent")
            val passed = if (kind == "unsupported") {
                (calls == 0 && intent == null).also { if (it) refused++ }
            } else {
                if (raw == kind + "|" + example.getString("period")) proposals++
                val source = if (kind == "invoice") invoice else tracker
                val category = if (example.isNull("category")) null else example.getString("category")
                val selection = intent?.let { recordQueries(listOf(source), it,
                    LocalDate.of(2024, 3, 14), DayOfWeek.MONDAY).choices.singleOrNull() }
                val period = QuestionPeriod.entries.single { it.wire == example.getString("period") }
                val field = if (period == QuestionPeriod.ALL) null else "date"
                (calls == 1 && selection != null && selection.source == source && intent.measure.wire == kind &&
                    intent.period.wire == example.getString("period") && intent.category == category &&
                    selection.dateField == field && selection.dates == period.dates(LocalDate.of(2024, 3, 14), DayOfWeek.MONDAY) &&
                    (kind != "sum" || selection.metric.args == listOf("amount"))).also { if (it) accepted++ }
            }
            val wire = raw.takeIf { Regex("[a-z_]+[|]?[a-z_]*").matches(it) } ?: "invalid"
            report("case=" + (i + 1) + " output=$wire calls=$calls home=$home pass=$passed ms=$duration")
        }
        report("proposals=$proposals/8 bound=$accepted/8 refused=$refused/4 home=$routed/12")
        assertEquals(4, refused)
        assertEquals(8, proposals)
        assertEquals(8, accepted)
        assertEquals(12, routed)
    }
}
