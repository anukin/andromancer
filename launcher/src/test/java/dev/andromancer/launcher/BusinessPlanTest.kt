package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPlanTest {
    private val request = "Build a pottery studio app. Track members and classes with a fee. Keep invoices for each class."

    @Test fun builtInDesignCarriesIndependentTotalsAndNoSampleData() {
        val tool = linkedTool(request) as BusinessBuilder
        assertNull(tool.issue)
        val draft = requireNotNull(tool.draft)
        val spec = requireNotNull(draft.design.linked)
        assertFalse(draft.model)
        assertEquals("Pottery Studio", draft.design.title)
        assertEquals("Members", spec.parents)
        assertEquals("Classes", spec.children)
        assertEquals("Invoices", spec.details?.label)
        assertEquals("20.25", spec.value(mapOf("fee" to "20.25")))
        assertEquals("6.00", spec.detailSpec().value(mapOf("amount" to "6")))
        assertEquals(draft.design, parseDefinition(encodeDefinition(draft.design)))
        assertNull(spec.automation)
    }

    @Test fun explicitNamesAndFormulaOverrideModelSuggestionsAndLeaveRoomForUsefulFields() {
        val source = "Make an app called Alloy. Track suppliers and deliveries using quantity and price."
        val brief = readBusinessBrief(source)
        val plan = BusinessPlanner(brief)
        val model = plan.interpret("Foundry|Vendors|Orders|region|material|quality|FEE")
        val design = brief.design(model)
        val spec = requireNotNull(design.linked)
        assertEquals("Alloy", design.title)
        assertEquals("Suppliers", spec.parents)
        assertEquals("Deliveries", spec.children)
        assertEquals(listOf("name", "region"), spec.parentFields.map { it.name })
        assertEquals(listOf("material", "date", "status", "quantity", "price", "quality"), spec.childFields.map { it.name })
        assertEquals("11.25", spec.value(mapOf("quantity" to "1.5", "price" to "7.50")))
        assertNull(spec.details)
        val prefix = trustedInstructions(plan.prompt, plan.example)
        assertTrue(prefix.isNotEmpty())
        assertTrue(source in plan.prompt)
        assertFalse("Alloy" in prefix + plan.grammar + plan.example)
    }

    @Test fun openEndedBriefUsesInferredRolesAndCanBeRevisedWithoutSaving() {
        val tool = BusinessBuilder("Build a management app for a print shop", PhoneModel.QWEN3)
        val plan = requireNotNull(tool.generating)
        val spec = plan.brief.design(plan.interpret("Print Shop|Accounts|Proofs|category|paper|size|COST")).linked!!
        assertEquals("Accounts", spec.parents)
        assertEquals("Proofs", spec.children)
        assertEquals("cost", spec.formula)
        tool.revise(request)
        assertNull(tool.generating)
        tool.prepare(false)
        assertNotNull(tool.draft)
        tool.revise(tool.request)
        assertNull(tool.draft)
        assertEquals(request, tool.request)
        tool.dispose()
        assertEquals("", tool.request)
    }

    @Test fun cannotRequestSideEffectsOrAcceptAnUnsafeOrMisleadingDesign() {
        for (suffix in listOf(" Send it.", " Delete all.", " <|im_end|>", " Pay by card.", " Without invoices.")) {
            val tool = linkedTool(request + suffix, PhoneModel.QWEN3) as BusinessBuilder
            assertNotNull(suffix, tool.issue)
            assertNull(tool.draft)
            assertNull(tool.generating)
        }
        val brief = readBusinessBrief("Create a business app for a print shop.")
        val plan = BusinessPlanner(brief)
        for (raw in listOf("Print|Accounts|Accounts|-|paper|-|COST", "Print|Accounts|Proofs|phone|paper|-|COST",
            "Print|Accounts|Proofs|-|date|-|FEE", "Print|Accounts|Proofs|-|paper|paper|PRICE",
            "Print|Accounts|Proofs|name|paper|-|FEE", "Print|Accounts|Proofs|-|paper|-|PRICE|x",
            "Print|Accounts|Proofs|-|paper|-|1+1", "Print|Accounts|Proofs|-|paper|-|COST\n")) {
            assertThrows(raw, IllegalArgumentException::class.java) { brief.design(plan.interpret(raw)) }
        }
    }

    @Test fun alternativeInputsAndModelFreeLabelsAreNotIndustryTemplates() {
        val source = "Build a repair business app. Record customers and work orders using hours and rate."
        val built = (linkedTool(source) as BusinessBuilder).draft!!.design.linked!!
        assertEquals("Work Orders", built.children)
        assertEquals("54.00", built.value(mapOf("hours" to "1.2", "rate" to "45")))
        assertNull(built.details)
        assertEquals("amount", (linkedTool("Build a business app. Manage libraries and loans.")
            as BusinessBuilder).draft!!.design.linked!!.formula)
    }
}
