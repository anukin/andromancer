package dev.andromancer.launcher

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

private fun evaluationCases(alternate: Boolean): List<JSONObject> {
    val name = if (alternate) "business-phrasing.json" else "business-evaluation.json"
    val file = InstrumentationRegistry.getInstrumentation().context.assets.open(name)
    val bytes = file.use { it.readBytes() }
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    check(hash == if (alternate) "3d9bad9b4cc88eada28aada1916dc251b1388918784448b8d328b549af72a05d"
        else "6779e19aa9d93c6e81bf972d1fae8dd1ab5a830e734819d137a0799b7e7960fc")
    val cases = JSONArray(bytes.decodeToString())
    return List(cases.length(), cases::getJSONObject).also { list ->
        check(list.size == 24 && list.map { it.getString("key") }.distinct().size == 24)
        check(list.count { it.getString("scope") == "detailed" } == 16)
        check(BusinessPrice.entries.all { price -> list.count { it.getString("price") == price.name } == 4 })
    }
}

private suspend fun CoroutineScope.finishWork() {
    val pending = coroutineContext.job.children.toList()
    withTimeout(15_000L) { pending.joinAll() }
}

/** Each prompt gets its own empty database. Supply expected answers only in response to a real question. */
private fun measureRequest(
    example: JSONObject, row: JSONObject, infer: (suspend (BusinessPlanner) -> String)?,
): String {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    return AppStore(context, null).use { db ->
        runBlocking {
            val work = Workspace(db, this, PreferenceMemory(context), null, context)
            finishWork()
            if (infer != null) work.phone = PhoneModel.QWEN3
            val routed = work.submitCommand(example.getString("description"))
            val tool = work.tool as? BusinessBuilder
            if (!routed || tool == null) return@runBlocking "route"
            row.put("routed", true)
            val answered = linkedSetOf<BusinessQuestion>()
            while (true) {
                val turn = tool.clarification ?: break
                val kind = requireNotNull(turn.question)
                if (!answered.add(kind)) return@runBlocking "unresolved"
                row.getJSONArray("answers").put(kind.name)
                when (kind) {
                    BusinessQuestion.RECORDS -> tool.answerRecords(turn, example.getString("owners"), example.getString("entries"))
                    BusinessQuestion.PRICING -> tool.answerPrice(turn, BusinessPrice.valueOf(example.getString("price")))
                    BusinessQuestion.FREQUENCY -> return@runBlocking "frequency"
                }
            }
            if (infer != null) {
                val plan = tool.generating ?: return@runBlocking "description"
                tool.generate(work, plan) {
                    check(row.getInt("calls") == 0)
                    row.put("calls", 1)
                    val result = infer(it)
                    val neutral = it.brief.copy(title = null, owners = null, entries = null, pricing = null)
                    val raw = BusinessPlanner(neutral).interpret(result)
                    // Log only validated schema choices from synthetic cases. Never log an arbitrary completion.
                    row.put("rawPrice", raw.price.name)
                    row.put("rawOwners", raw.owners).put("rawEntries", raw.entries)
                    row.put("rawTitle", raw.title)
                    val valid = try { neutral.design(raw); true } catch (_: IllegalArgumentException) { false }
                    row.put("rawValid", valid)
                    if (valid) row.put("rawText", JSONArray(listOfNotNull(raw.attribute, raw.label, raw.extra)))
                    result
                }
            }
            val draft = tool.draft ?: return@runBlocking if (tool.issue?.contains("limit") == true ||
                tool.issue?.contains("too long") == true) "timeout" else "rejected"
            assertEquals(infer != null, draft.model)
            val spec = requireNotNull(draft.design.linked)
            val formula = spec.rule?.source ?: spec.formula
            val weekly = spec.charts.any { chart ->
                chart.level == LinkedLevel.CHILDREN && chart.metric == ChartMetric.SUM &&
                    chart.group == ChartGroup.WEEK && chart.groupField == "date" &&
                    chart.filter == RuleCondition("status", RuleComparison.EQ, "completed") &&
                    chart.field == (spec.formula?.takeIf { name -> spec.childFields.any { it.name == name } } ?: CALCULATED_AMOUNT)
            }
            row.put("title", draft.design.title).put("owners", spec.parents).put("entries", spec.children)
                .put("ownerFields", JSONArray(spec.parentFields.map { it.name }))
                .put("entryFields", JSONArray(spec.childFields.map { it.name }))
                .put("formula", formula).put("corrections", draft.corrections.size)
                .put("invoices", spec.details != null).put("charts", spec.charts.size)
                .put("weeklyEarnings", weekly)
                .put("discount", spec.rule?.amount ?: "").put("every", spec.rule?.every ?: 0)
            assertNull(spec.automation)
            assertEquals(draft.design, parseDefinition(encodeDefinition(draft.design)))
            tool.checkDraft(work, draft) { probeBusiness(context, it) }
            val proof = tool.proof ?: return@runBlocking "sample"
            row.put("checks", proof.checks.size)
            assertTrue("Sample records and totals checked" in proof.checks)
            assertTrue("Sample dashboard count and archive checked" in proof.checks)
            assertTrue(db.all().isEmpty())
            if (example.getString("scope") == "detailed" &&
                (draft.design.title != example.getString("title") || spec.parents != example.getString("owners") ||
                    spec.children != example.getString("entries"))) return@runBlocking "names"
            if (formula != BusinessPrice.valueOf(example.getString("price")).expression) return@runBlocking "price"
            if (weekly != (example.getString("key") in setOf("photography", "audio")) ||
                spec.charts.size != (if (weekly) 1 else 0)) return@runBlocking "chart"
            if ((spec.details != null) != (example.getString("key") == "surveying")) return@runBlocking "invoice"
            if (spec.rule != null) return@runBlocking "rule"
            if (!tool.eligible(draft)) return@runBlocking "eligibility"
            work.createBusiness(tool, draft)
            finishWork()
            val saved = db.all().single()
            assertEquals(draft.design, saved.definition)
            assertEquals(saved, work.current)
            assertEquals(LinkedCounts(0, 0), saved.linkedCounts)
            assertFalse(db.automationAccess(saved).allowed)
            row.put("savedEmpty", true)
            "pass"
        }
    }
}

private fun publishMeasurement(line: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", line) })
}

/** Finish collecting first attempts before failing, so failures cannot censor later measurements. */
internal fun evaluateBusinesses(
    alternate: Boolean = false, publish: (String) -> Unit = ::publishMeasurement,
    infer: (suspend (BusinessPlanner) -> String)? = null,
) {
    val failed = mutableListOf<String>()
    var firstError: Throwable? = null
    val label = if (alternate) "REPHRASED" else "EVALUATION"
    for (example in evaluationCases(alternate)) {
        val key = example.getString("key")
        val row = JSONObject().put("key", key).put("engine", if (infer == null) "builtin" else "qwen")
            .put("routed", false).put("answers", JSONArray()).put("calls", 0).put("savedEmpty", false)
        val status = try {
            measureRequest(example, row, infer)
        } catch (discarded: CancellationException) {
            if (discarded !is TimeoutCancellationException) throw discarded
            if (firstError == null) firstError = discarded
            "timeout"
        } catch (failure: AssertionError) {
            if (firstError == null) firstError = failure
            "assertion"
        } catch (failure: Exception) {
            if (firstError == null) firstError = failure
            "exception"
        }
        row.put("status", status)
        publish("\n$label $row\n")
        if (status != "pass") failed += "$key=$status"
    }
    if (failed.isNotEmpty()) throw AssertionError("Failed business requests $failed", firstError)
}

class BusinessEvaluationFailureTest {
    @Test fun unsupportedActionsStopBeforeTheModelOrAnyWriteOnBothPaths() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = "From Home, build a business app named Grove. Track members and classes with a fee. "
        val unsupported = listOf("Upload the member list.", "Send each invoice by email.",
            "Charge their cards.", "Process payments.", "Export all contacts.", "Show quarterly revenue.")
        for (suffix in unsupported) for (engine in listOf(null, PhoneModel.QWEN3)) {
            AppStore(context, null).use { db ->
                runBlocking {
                    val work = Workspace(db, this, PreferenceMemory(context), null, context) { _, _ ->
                        throw AssertionError("An unsupported action reached inference")
                    }
                    finishWork()
                    if (engine != null) work.phone = engine
                    assertTrue(suffix, work.submitCommand(base + suffix))
                    finishWork()
                    val tool = requireNotNull(work.tool as? BusinessBuilder)
                    assertNotNull(suffix, tool.issue)
                    assertNull(suffix, tool.generating)
                    assertNull(suffix, tool.draft)
                    assertTrue(suffix, db.all().isEmpty())
                }
            }
        }
    }

    @Test fun anEarlyAssertionStillFailsTheRunAndCollectsEverySubsequentCase() {
        val rows = mutableListOf<JSONObject>()
        var calls = 0
        val failure = assertThrows(AssertionError::class.java) {
            evaluateBusinesses(publish = { rows += JSONObject(it.trim().removePrefix("EVALUATION ")) }) {
                calls++
                if (calls == 1) throw AssertionError("Synthetic assertion")
                "Notebook|Accounts|Entries|-|description|-|AMOUNT"
            }
        }
        assertEquals("Synthetic assertion", failure.cause?.message)
        assertEquals(24, calls)
        assertEquals(24, rows.map { it.getString("key") }.distinct().size)
        assertEquals("assertion", rows.first().getString("status"))
        assertTrue(rows.drop(1).all { it.getString("status") == "pass" && it.getBoolean("savedEmpty") })
        assertFalse(rows.any { "Synthetic assertion" in it.toString() })
    }
}

class BusinessEvaluationTest {
    @Test fun builtIn() = evaluateBusinesses()
    @Test fun alternativeDescriptions() = evaluateBusinesses(alternate = true)
}
