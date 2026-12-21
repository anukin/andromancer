package dev.andromancer.launcher

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** One inference per request. Only validated design fields and timings appear in the measurement log. */
class IndustryPlannerTrial {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun propose(case: IndustryCase, plan: BusinessPlanner, explicit: Boolean): String {
        val prefix = "case=${case.key} scope=${if (explicit) "specified" else "open"}"
        val started = SystemClock.elapsedRealtime()
        val response = try {
            LocalInference.complete(context, PhoneModel.QWEN3, plan.prompt, plan.grammar, plan.example)
        } catch (failure: Exception) {
            industryReport("$prefix error=${failure.javaClass.simpleName}")
            throw failure
        }
        val elapsed = SystemClock.elapsedRealtime() - started
        // VmHWM belongs to the whole process. For a per-request comparison start
        // each case in a fresh instrumentation process, including the first hash.
        val peak = File("/proc/self/status").useLines { lines ->
            lines.first { it.startsWith("VmHWM:") }.substringAfter(':').trim().substringBefore(' ').toLong()
        }
        require(peak > 0)
        // Inspect the model's choices before the host reinstates explicitly requested screens and prices.
        val neutral = plan.brief.copy(title = null, owners = null, entries = null, pricing = null)
        val proposed = BusinessPlanner(neutral).interpret(response)
        fun valid(brief: BusinessBrief, outline: BusinessOutline) = try {
            brief.design(outline)
            true
        } catch (_: IllegalArgumentException) { false }
        val names = proposed.owners == case.owners && proposed.entries == case.entries
        val exact = names && proposed.title == case.title && proposed.price == case.price
        val fields = listOfNotNull(proposed.attribute, proposed.label, proposed.extra).joinToString(",")
        industryReport("$prefix modelMs=$elapsed peakKiB=$peak owners=${proposed.owners.replace(' ', '_')} " +
            "entries=${proposed.entries.replace(' ', '_')} price=${proposed.price} fields=$fields " +
            "exact=$exact unpinned=${valid(neutral, proposed)} pinned=${valid(plan.brief, plan.interpret(response))}")
        return response
    }

    private fun evaluate(key: String) {
        val case = industryCases().single { it.key == key }
        var calls = 0
        runIndustry(case, model = true) { plan ->
            calls++
            assertEquals(1, calls)
            propose(case, plan, explicit = true)
        }
        assertEquals(1, calls)
    }

    @Test fun salon() = evaluate("salon")
    @Test fun grocery() = evaluate("grocery")
    @Test fun workshop() = evaluate("workshop")
    @Test fun tutoring() = evaluate("tutoring")
    @Test fun bakery() = evaluate("bakery")

    /** Independent descriptions omit all table names. Score these as structural probes only. */
    @Test fun openDescriptions() = runBlocking {
        for (case in industryCases()) {
            val builder = BusinessBuilder(case.open, PhoneModel.QWEN3)
            val plan = requireNotNull(builder.generating) { "No model plan for ${case.key}" }
            assertNull(plan.brief.owners)
            assertNull(plan.brief.entries)
            val raw = withTimeout(120_000L) { propose(case, plan, explicit = false) }
            val review = plan.review(raw)
            val spec = requireNotNull(review.design.linked)
            assertEquals(case.price.expression, spec.formula)
            assertNull(spec.automation)
            assertNull(spec.details)
            assertTrue(spec.charts.isEmpty())
            val proof = probeBusiness(context, review.design)
            assertTrue("Sample records and totals checked" in proof.checks)
            assertTrue("Sample dashboard count and archive checked" in proof.checks)
            industryReport("case=${case.key} scope=open checked=true corrections=${review.corrections.size}")
        }
    }
}
