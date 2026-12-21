package dev.andromancer.launcher

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BusinessLayoutTrial {
    @Test fun qwenAndTheLocalBuilderReceiveTheSameOwnerLayout() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val request = "Build a business app called Cedar. Track customers and jobs. " +
            "Total = hours * rate + materials. Create invoices automatically. " +
            "Screen order: Jobs, Customers, Invoices. On Jobs show status, date, hours, rate, materials in two columns."
        val local = (linkedTool(request) as BusinessBuilder).draft!!.design
        val plan = requireNotNull((linkedTool(request, PhoneModel.QWEN3) as BusinessBuilder).generating)
        assertTrue("Cedar" in plan.prompt)
        assertFalse("two columns" in plan.prompt || "Screen order" in plan.prompt || "materials" in plan.prompt)
        val response = LocalInference.complete(context, PhoneModel.QWEN3, plan.prompt, plan.grammar, plan.example)
        val proposed = plan.review(response)
        val spec = requireNotNull(proposed.design.linked)
        assertEquals(local.linked!!.presentation, spec.presentation)
        assertEquals(listOf(1, 0, 2), spec.screens().map { it.screen })
        assertEquals(2, spec.panel(1).columns)
        assertEquals(listOf("status", "date", "hours", "rate", "materials"), spec.displayFields(1).take(5).map { it.name })
        assertEquals("43.13", spec.value(mapOf("hours" to "1.25", "rate" to "30.50", "materials" to "5")))
        val proof = probeBusiness(context, proposed.design)
        assertTrue("Paused and enabled invoice automation checked" in proof.checks)
        runner.sendStatus(0, Bundle().apply {
            putString("stream", "\nLAYOUT screens=1,0,2 fields=5 columns=2 total=43.13 checks=${proof.checks.size}\n")
        })
    }
}
