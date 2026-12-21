package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BusinessCorrectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = "Build an app called Echo. Track clients and visits with a fee."

    private fun preview(request: String, output: String): Definition = AppStore(context, null).use { store ->
        runBlocking {
            val work = Workspace(store, this, PreferenceMemory(context), null, context)
            work.phone = PhoneModel.QWEN3
            work.submitCommand(request)
            val tool = work.tool as BusinessBuilder
            tool.generate(work, requireNotNull(tool.generating)) { output }
            assertTrue(store.all().isEmpty())
            requireNotNull(tool.draft) { tool.issue ?: "Missing review" }.design
        }
    }

    @Test fun duplicateOptionalFieldProducesOneServiceColumnWithoutChangingAmountOrOwner() {
        val spec = requireNotNull(preview(source, "Else|People|Work|region|service|service|PRICE").linked)
        assertEquals("Clients", spec.parents)
        assertEquals("Visits", spec.children)
        assertEquals(listOf("service", "date", "status", "fee"), spec.childFields.map { it.name })
        assertEquals("fee", spec.formula)
    }

    @Test fun anExplicitServiceBreakdownTakesPriorityOverAnIncompatibleSuggestedLabel() {
        val spec = preview("$source Show earnings by service.", "Else|Customers|Work|type|activity|notes|COST").linked!!
        assertEquals("service", spec.childFields.first().name)
        assertEquals("service", spec.charts.single().groupField)
        assertEquals("fee", spec.charts.single().field)
        assertEquals("completed", spec.charts.single().filter?.operand)
    }

    @Test fun aDateAlreadyHasItsOwnFieldAndCannotReplaceTheRecordLabel() {
        val spec = preview(source, "Echo|Clients|Visits|level|date|notes|FEE").linked!!
        assertEquals(listOf("description", "date", "status", "fee", "notes"), spec.childFields.map { it.name })
        assertEquals(ArgumentType.DATE, spec.childFields.single { it.name == "date" }.type)
    }
}
