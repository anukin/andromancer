package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Use the same narrowed request as the app. No rows or test answers are passed to inference. */
class BusinessQuarterTrial {
    private fun exercise(key: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var calls = 0
        runQuarter(key, model = true) { plan ->
            assertTrue(plan.fieldsOnly)
            plan.propose { prompt, grammar, example ->
                assertEquals(1, ++calls)
                LocalInference.complete(context, PhoneModel.QWEN3, prompt, grammar, example)
            }
        }
        assertEquals(1, calls)
    }

    @Test fun salon() = exercise("salon")
    @Test fun grocery() = exercise("grocery")
    @Test fun workshop() = exercise("workshop")
}
