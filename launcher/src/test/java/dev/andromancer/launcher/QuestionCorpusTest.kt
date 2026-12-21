package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Exercise the same source binding with no model files, native code, emulator or network. */
class QuestionCorpusTest {
    private val invoice = SavedDesign(1, 1, parseForm(DATED_INVOICE))
    private val tracker = SavedDesign(2, 1, expenseTracker())

    private fun checkCases(file: String) {
        val data = requireNotNull(javaClass.getResourceAsStream("/record-questions/$file")).bufferedReader()
            .use { it.readText() }
        val cases = JSONArray(data)
        assertEquals(12, cases.length())
        val errors = mutableListOf<String>()
        var controls = 0
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val text = case.getString("question")
            val expected = case.getString("intent")
            if (recordQuestion(text) != text) errors += "Home missed case " + (index + 1)
            val intent = try {
                runBlocking { planQuestion(text) }
            } catch (_: IllegalArgumentException) { null }
            if (expected == "unsupported") {
                controls++
                if (intent != null) errors += "Unexpected plan for case " + (index + 1)
                continue
            }
            val source = if (expected == "invoice") invoice else tracker
            val category = if (case.isNull("category")) null else case.getString("category")
            val choice = intent?.let {
                recordQueries(listOf(source), it, LocalDate.of(2024, 3, 14), DayOfWeek.MONDAY).choices.singleOrNull()
            }
            val period = QuestionPeriod.entries.single { it.wire == case.getString("period") }
            val field = if (period == QuestionPeriod.ALL) null else "date"
            if (choice == null || choice.source != source || choice.intent.measure.wire != expected ||
                choice.intent.period.wire != case.getString("period") || choice.intent.category != category ||
                choice.dateField != field || choice.dates != period.dates(LocalDate.of(2024, 3, 14), DayOfWeek.MONDAY) ||
                (expected == "sum" && choice.metric.args != listOf("amount"))) {
                errors += "Wrong or missing binding for case " + (index + 1)
            }
        }
        assertEquals(4, controls)
        assertEquals(emptyList<String>(), errors)
    }

    @Test fun originalQuestionsWithBuiltInRules() = checkCases("held-out.json")

    @Test fun independentParaphrasesWithBuiltInRules() = checkCases("second-blind.json")
}
