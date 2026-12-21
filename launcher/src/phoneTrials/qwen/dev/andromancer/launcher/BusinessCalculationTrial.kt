package dev.andromancer.launcher

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BusinessCalculationTrial {
    @Test fun qwenNamesTheWorkWhileAndroidBindsTheRequestedAmounts() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val request = "Build a repair business app called Cedar. Track customers and jobs. " +
            "Total = hours * rate + materials. Create invoices automatically. Show weekly earnings."
        val planner = requireNotNull((linkedTool(request, PhoneModel.QWEN3) as? BusinessBuilder)?.generating)
        assertTrue("Cedar" in planner.prompt)
        assertFalse("materials" in planner.prompt)
        val response = LocalInference.complete(context, PhoneModel.QWEN3, planner.prompt, planner.grammar, planner.example)
        val preview = planner.review(response)
        val spec = requireNotNull(preview.design.linked)
        assertEquals("Cedar", preview.design.title)
        assertEquals("Customers", spec.parents)
        assertEquals("Jobs", spec.children)
        assertEquals("hours * rate + materials", spec.formula)
        val quote = spec.value(mapOf("hours" to "1.25", "rate" to "30.50", "materials" to "5"))
        assertEquals("43.13", quote)
        assertEquals(CALCULATED_AMOUNT, spec.automation?.mappings?.last()?.source)
        assertEquals(CALCULATED_AMOUNT, spec.charts.single().field)
        val proof = probeBusiness(context, preview.design)
        assertTrue("Sample dashboard charts checked" in proof.checks)
        assertTrue("Paused and enabled invoice automation checked" in proof.checks)
        runner.sendStatus(0, Bundle().apply {
            putString("stream", "\nCALCULATION total=$quote inputs=3 checks=${proof.checks.size} corrections=${preview.corrections.size}\n")
        })
    }
}
