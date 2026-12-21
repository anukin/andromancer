package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Development cases for the planner. Keep the end-to-end evaluation independent. */
class BusinessPlannerTrial {
    @Test fun localModelSuggestsFieldsAndAWorkingOwnerPath() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val cases = listOf(
            "Build an app called Harbor. Track boats and rentals with hours and rate. Keep invoices.",
            "I need a business app for my bicycle shop. Track customers and repairs with a fee.",
            "Design a management app for a furniture restoration service.",
        )
        var valid = 0
        for ((index, request) in cases.withIndex()) {
            val plan = BusinessPlanner(readBusinessBrief(request))
            val start = SystemClock.elapsedRealtime()
            val raw = withTimeout(120_000) {
                LocalInference.complete(runner.targetContext, PhoneModel.QWEN3, plan.prompt, plan.grammar, plan.example)
            }
            val design = try { plan.brief.design(plan.interpret(raw)) } catch (_: IllegalArgumentException) { null }
            val spec = design?.linked
            val ok = spec != null && when (index) {
                0 -> spec.parents == "Boats" && spec.children == "Rentals" && spec.formula == "hours * rate" &&
                    spec.details?.label == "Invoices"
                1 -> spec.parents == "Customers" && spec.children == "Repairs" && spec.formula == "fee" && spec.details == null
                else -> spec.parents != spec.children && spec.details == null
            }
            if (ok) {
                val accepted = requireNotNull(design)
                AppStore(runner.targetContext, null).use { db ->
                    val app = db.create(accepted)
                    assertEquals(accepted, db.get(app.id).definition)
                }
                valid++
            }
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nBUSINESS development=$index valid=$ok ms=${SystemClock.elapsedRealtime() - start}\n")
            })
        }
        assertEquals(cases.size, valid)
    }
}
