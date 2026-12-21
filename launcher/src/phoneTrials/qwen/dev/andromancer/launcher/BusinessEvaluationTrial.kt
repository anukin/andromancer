package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

class BusinessEvaluationTrial {
    @Test fun qwen() = trial(false)
    @Test fun alternativeDescriptions() = trial(true)

    private fun trial(alternate: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        evaluateBusinesses(alternate) { LocalInference.complete(context, PhoneModel.QWEN3, it.prompt, it.grammar, it.example) }
    }
}
