package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Test-only answers declared independently of the generated schema, amounts and chart buckets. */
internal data class IndustryCase(
    val key: String, val title: String, val owners: String, val entries: String, val description: String, val open: String,
    val firstLabel: String, val secondLabel: String, val firstInputs: Map<String, String>, val secondInputs: Map<String, String>,
    val firstDue: String, val secondDue: String, val total: String, val discount: String, val automated: Boolean,
    val related: String,
) {
    val price get() = when (firstInputs.keys) {
        setOf("quantity", "price") -> BusinessPrice.ITEMS
        setOf("hours", "rate") -> BusinessPrice.HOURS
        setOf("fee") -> BusinessPrice.FEE
        else -> error("Missing price expectation for $key")
    }
}

internal fun industryCases(): List<IndustryCase> {
    val input = InstrumentationRegistry.getInstrumentation().context.assets.open("business-industries.json")
    val cases = input.bufferedReader().use { JSONArray(it.readText()) }
    fun JSONObject.fields(key: String): Map<String, String> = getJSONObject(key).run {
        keys().asSequence().associateWith { getString(it) }
    }
    return List(cases.length()) { index ->
        cases.getJSONObject(index).run {
            IndustryCase(getString("key"), getString("title"), getString("owners"), getString("entries"),
                getString("description"), getString("open"), getString("firstLabel"), getString("secondLabel"),
                fields("firstInputs"), fields("secondInputs"), getString("firstDue"), getString("secondDue"),
                getString("total"), getString("discount"), getBoolean("automated"), getString("related"))
        }
    }.also { cases ->
        check(cases.map { it.key } == listOf("salon", "grocery", "workshop", "tutoring", "bakery"))
        check(cases.all { it.firstInputs.keys == it.secondInputs.keys &&
            it.firstDue.toBigDecimal() + it.secondDue.toBigDecimal() == it.total.toBigDecimal() })
    }
}

internal fun industryReport(line: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
        putString("stream", "\nINDUSTRY $line\n")
    })
}

internal fun checkIndustryDesign(case: IndustryCase, design: Definition) {
    val spec = requireNotNull(design.linked)
    assertEquals(case.title, design.title)
    assertEquals(case.owners, spec.parents)
    assertEquals(case.entries, spec.children)
    assertEquals(case.price.expression, spec.rule?.source ?: spec.formula)
    assertEquals(case.discount.ifEmpty { null }, spec.rule?.amount)
    if (case.discount.isNotEmpty()) {
        assertEquals("net", spec.formula)
        assertEquals(2, spec.rule?.every)
        assertEquals(RuleEffect.DISCOUNT, spec.rule?.effect)
    }
    assertEquals(case.automated, spec.automation != null)
    assertEquals("Invoices", spec.details?.label)
    assertTrue(spec.supportsPayments)
    assertFalse("Invoice is already a screen", spec.childFields.any { it.name == "invoice" || it.name == "invoices" })
    assertEquals(listOfNotNull(case.related.takeIf { it.isNotEmpty() }), spec.related.map { it.label })
    if (case.related.isNotEmpty()) assertEquals(1, spec.related.single().owner)
    val weekly = spec.charts.single { it.group == ChartGroup.WEEK }
    assertEquals(LinkedLevel.CHILDREN, weekly.level)
    assertEquals(ChartMetric.SUM, weekly.metric)
    assertEquals(RuleCondition("status", RuleComparison.EQ, "completed"), weekly.filter)
    if (case.key == "grocery") assertEquals("product", spec.charts.single { it.group == ChartGroup.FIELD }.groupField)
    assertEquals(design, parseDefinition(encodeDefinition(design)))
}

private suspend fun CoroutineScope.awaitWork() {
    val tasks = coroutineContext.job.children.toList()
    withTimeout(15_000) { tasks.joinAll() }
}

/** Exercise the same Home route, review and explicit save used by the signed app. */
internal fun runIndustry(
    scenario: IndustryCase, model: Boolean,
    report: (String) -> Unit = ::industryReport,
    generate: suspend (BusinessPlanner) -> String = { error("The built-in planner cannot invoke a model.") },
) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val started = SystemClock.elapsedRealtime()
    val design = AppStore(context, null).use { db ->
        runBlocking {
            val work = Workspace(db, this, PreferenceMemory(context), null, context)
            awaitWork()
            if (model) work.phone = PhoneModel.QWEN3
            assertTrue(scenario.key, work.submitCommand(scenario.description))
            val builder = work.tool as BusinessBuilder
            assertNull(builder.issue)
            assertNull(builder.clarification)
            if (model) builder.generate(work, requireNotNull(builder.generating), generate)
            val draft = requireNotNull(builder.draft) { "No design for ${scenario.key}. ${builder.issue}" }
            assertEquals(model, draft.model)
            checkIndustryDesign(scenario, draft.design)
            builder.checkDraft(work, draft) { probeBusiness(context, it) }
            val proof = requireNotNull(builder.proof)
            assertTrue(proof.checks.contains("Payment, refund and balance checked"))
            assertTrue(proof.checks.contains("Sample dashboard charts checked"))
            assertTrue(db.all().isEmpty())
            work.createBusiness(builder, draft)
            awaitWork()
            val saved = db.all().single()
            assertEquals(saved, work.current)
            assertEquals(draft.design, saved.definition)
            assertEquals(LinkedCounts(0, 0), saved.linkedCounts)
            assertFalse(db.automationAccess(saved).allowed)
            report("case=${scenario.key} engine=${if (model) "qwen" else "builtin"} " +
                "corrections=${draft.corrections.size} checks=${proof.checks.size} empty=true " +
                "ownerFields=${saved.definition.linked!!.parentFields.joinToString(",") { it.name }} " +
                "entryFields=${saved.definition.linked!!.childFields.joinToString(",") { it.name }}")
            saved.definition
        }
    }
    exerciseIndustry(context, scenario, design)
    report("case=${scenario.key} engine=${if (model) "qwen" else "builtin"} " +
        "workflow=pass total=${scenario.total} elapsedMs=${SystemClock.elapsedRealtime() - started}")
}

class IndustryEvaluationTest {
    private fun evaluate(key: String) = runIndustry(industryCases().single { it.key == key }, model = false)
    @Test fun salon() = evaluate("salon")
    @Test fun grocery() = evaluate("grocery")
    @Test fun workshop() = evaluate("workshop")
    @Test fun tutoring() = evaluate("tutoring")
    @Test fun bakery() = evaluate("bakery")
}
