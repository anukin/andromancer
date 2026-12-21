package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Optional offline inference gate on synthetic three-screen apps, with no prompt or model output logging. */
class LinkedChainTrial {
    private data class Case(val tag: String, val request: String, val first: String?, val last: String)
    private val cases = listOf(
        Case("salon", "Make a salon app with clients, visits and invoices. Suggest fields. Total charge per client. Total amount per visit.",
            "charge", "amount"),
        Case("job", "Make an app called Workshop with customers, jobs and payments. Suggest fields. Total fee per customer. Total amount per job.",
            "fee", "amount"),
        Case("shelter", "Build an app called Adoption with centres, animals and checkups. Suggest fields. Total cost per animal.",
            null, "cost"),
    )
    @Test fun oneModelCallPerDesignWithIndependentCalculations() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        var count = 0
        for (example in cases) {
            val input = planLinked(example.request)
            val start = SystemClock.elapsedRealtime()
            val output = withTimeout(120_000) {
                LocalInference.complete(runner.targetContext, PhoneModel.QWEN3, input.prompt, input.grammar, input.example)
            }
            val spec = try { input.validate(output).linked } catch (_: IllegalArgumentException) { null }
            val ok = spec != null && spec.formula == example.first && spec.details?.formula == example.last
            if (ok) count++
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nCHAIN case=${example.tag} pass=$ok ms=${SystemClock.elapsedRealtime() - start}\n")
            })
        }
        assertEquals(cases.size, count)
    }
}
