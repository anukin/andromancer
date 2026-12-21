package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Use the same route as the signed app. Raw, unpinned choices stay in IndustryPlannerTrial. */
class BusinessFieldTrial {
    private fun report(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nFIELDS $line\n")
        })
    }

    private fun evaluate(key: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val case = industryCases().single { it.key == key }
        var calls = 0
        runIndustry(case, model = true, report = ::report) { plan ->
            assertTrue(plan.fieldsOnly)
            val start = SystemClock.elapsedRealtime()
            val progress = mutableListOf<Int>()
            var verified = 0L
            val response = plan.propose { prompt, grammar, reference ->
                assertEquals(1, ++calls)
                LocalInference.complete(context, PhoneModel.QWEN3, prompt, grammar, reference) { percent ->
                    progress += percent
                    if (percent == 100) verified = SystemClock.elapsedRealtime()
                }
            }
            val done = SystemClock.elapsedRealtime()
            assertEquals(0, progress.first())
            assertEquals(100, progress.last())
            assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
            assertTrue(verified in (start + 1) until done)
            val draft = plan.review(response)
            checkIndustryDesign(case, draft.design)
            val spec = requireNotNull(draft.design.linked)
            assertEquals(listOf("name"), spec.parentFields.map { it.name })
            assertEquals(1, spec.childFields.count { it.type == ArgumentType.TEXT && it.name != "status" })
            if (key == "tutoring") assertNotEquals("treatment", spec.childFields.first().name)
            if (case.price == BusinessPrice.HOURS || case.price == BusinessPrice.FEE) {
                assertFalse(spec.childFields.first().name in setOf("item", "product"))
            }
            report("case=$key scope=fields modelMs=${done - start} verificationMs=${verified - start} " +
                "generationMs=${done - verified} corrections=${draft.corrections.size}")
            response
        }
        assertEquals(1, calls)
    }

    @Test fun salon() = evaluate("salon")
    @Test fun grocery() = evaluate("grocery")
    @Test fun workshop() = evaluate("workshop")
    @Test fun tutoring() = evaluate("tutoring")
    @Test fun bakery() = evaluate("bakery")
}
