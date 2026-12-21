package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPolicyTest {
    private val request = "Create an order management app. Track customers and orders with quantity and price. "

    @Test fun aModelCannotChooseDiscountOrAutomationPermission() {
        val source = request + "Take 12.5 percent off every 3rd delivered order. Automatically create invoices. Link a referrer."
        val plan = requireNotNull(BusinessBuilder(source, PhoneModel.QWEN3).generating)
        val spec = plan.brief.design(plan.interpret("Outlet|Shoppers|Purchases|category|item|size|FEE")).linked!!
        assertEquals("Customers", spec.parents)
        assertEquals("Orders", spec.children)
        assertEquals(6, spec.childFields.size)
        assertEquals("Referrer", spec.reference)
        assertEquals("12.50", spec.rule?.amount)
        assertEquals("quantity * price", spec.rule?.source)
        assertEquals(3, spec.rule?.every)
        assertEquals("delivered", spec.automation?.condition?.operand)
        assertEquals(listOf("item", "date", "net"), spec.automation?.mappings?.map { it.source })
        assertEquals("net", spec.formula)
        assertEquals(11, spec.wireVersion)
        val other = readBusinessBrief(request)
        val suggested = BusinessPlanner(other).interpret("Invoicing|Clients|Invoices|group|item|quality|COST")
        val ordinary = other.design(suggested).linked!!
        assertNull(ordinary.automation)
        assertNull(ordinary.rule)
        assertNull(ordinary.details)
    }

    @Test fun asksRatherThanInventingAFrequencyAndLeavesNoStateWhenRevised() {
        val tool = BusinessBuilder(request + "Give repeat customers a 7.5% discount.")
        val question = requireNotNull(tool.clarification)
        assertEquals(BusinessQuestion.FREQUENCY, question.question)
        for (invalid in listOf("", "-1", "0", "2.5", "10001")) {
            tool.answerFrequency(question, invalid)
            assertSame(question, tool.clarification)
            assertNotNull(tool.issue)
            assertNull(tool.draft)
        }
        tool.answerFrequency(question, "4")
        assertEquals(4, tool.draft?.design?.linked?.rule?.every)
        tool.revise(request)
        tool.prepare(false)
        assertNull(tool.draft?.design?.linked?.rule)
    }

    @Test fun refuseUnsupportedActionsAndAmbiguousPricing() {
        for (extra in listOf("Apply a discount.", "Give 110% off every third sale.", "Give 0% off every third sale.",
            "Give 10% off every 2.5 orders.", "Give 10% off every 0th order.", "Give 10% off every 10001st order.",
            "Take 5% off every second sale and 15% off every third sale.", "Give VIP customers 20% off.",
            "Automatically text customers.", "Send a reminder.", "Create invoices when overdue.",
            "Issue invoices automatically for booked visits.", "Give 10% off orders above 40.", "Give 10% off after 5 sales.")) {
            val builder = BusinessBuilder(request + extra, PhoneModel.QWEN3)
            assertNotNull(extra, builder.issue)
            assertNull(builder.draft)
            assertNull(builder.generating)
        }
    }

    @Test fun ownerLinkAndBalanceAreOnlyAddedWhenRequested() {
        val design = requireNotNull(BusinessBuilder("Build a business app. Track clients and jobs with a fee. " +
            "Include referrals and invoices. Show uninvoiced totals.").draft).design
        assertEquals("Referrer", design.linked?.reference)
        assertEquals("Uninvoiced", design.linked?.rollup?.name)
        assertNull(design.linked?.automation)
        assertEquals(design, parseDefinition(encodeDefinition(design)))
    }

    @Test fun existingTypedEditorCanChangeEitherOperandAndRejectDowngrades() {
        val design = BusinessBuilder(request + "Apply 20% off every other order.").draft!!.design
        val spec = requireNotNull(design.linked)
        val change = linkedEditRequest(spec, "For Orders when status is delivered take 15% off quantity * price into net every 3 matches")
        val changed = design.editedLinkedDesign(change)
        val renamed = changed.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "price", "unit_cost"))
        assertEquals("quantity * unit_cost", renamed.linked?.rule?.source)
        val encoded = encodeDefinition(renamed)
        assertEquals(renamed, parseDefinition(encoded))
        assertTrue(encoded.contains("\"version\":11"))
        assertThrows(IllegalArgumentException::class.java) { parseDefinition(encoded.replace("\"version\":11", "\"version\":7")) }
    }

    @Test fun carRepairIsADomainAndNegatedActionsCannotBecomeAutomations() {
        val base = "Build an auto repair business app. Track customers and jobs with a fee. "
        val ordinary = requireNotNull((linkedTool(base) as BusinessBuilder).draft)
        assertEquals("Jobs", ordinary.design.linked?.children)
        assertNull(ordinary.design.linked?.automation)
        val explicit = requireNotNull((linkedTool(base + "Create invoices automatically.") as BusinessBuilder).draft)
        assertNotNull(explicit.design.linked?.automation)
        for (suffix in listOf("Do not create invoices automatically.", "I don’t want automatic invoices.",
            "I would rather not create invoices automatically.", "Automatically issue invoices only on Fridays.",
            "Prepare an invoice if the order is held.", "Create invoices automatically if the customer is local.",
            "Give 9% off every fifth order for new customers.", "Only apply the discount on weekends. Take 10% off every third order.")) {
            val tool = BusinessBuilder(base + suffix, PhoneModel.QWEN3)
            assertNotNull(suffix, tool.issue)
            assertNull(suffix, tool.generating)
            assertNull(suffix, tool.draft)
        }
    }

    @Test fun runningABusinessCanStartARequestWithoutAnAppKeyword() {
        val source = "I run a studio. Track members and classes with a fee. Generate invoices automatically."
        val draft = (linkedTool(source) as? BusinessBuilder)?.draft
        assertEquals("Members", draft?.design?.linked?.parents)
        assertEquals("Classes", draft?.design?.linked?.children)
        assertNotNull(draft?.design?.linked?.automation)
        assertNull(linkedTool("I run every day."))
    }

    @Test fun aSinglePricingFormulaCannotSilentlyDropMaterialsOrAdditionalFees() {
        for (words in listOf("hours, rate, and materials cost", "quantity, price and a flat fee",
            "an hourly rate plus a delivery charge", "price with a fixed amount", "hours plus costs", "quantity or a fee")) {
            val tool = BusinessBuilder("Build a business app. Track clients and jobs with $words.")
            assertEquals(words, BusinessQuestion.PRICING, tool.clarification?.question)
            assertNull(tool.draft)
        }
        for (words in listOf("hours and hourly rate", "hours and rate", "a price per item and quantity", "a fee")) {
            val tool = BusinessBuilder("Build a business app. Track clients and jobs with $words.")
            assertNotNull(words, tool.draft)
            assertNull(tool.clarification)
        }
    }

    @Test fun doNotConvertAnUnsupportedSegmentOrANegativeStatusIntoAnUnconditionalDiscount() {
        for (words in listOf("Give 10% off every fifth order that is not delivered.",
            "Give senior customers a 10% discount every third order.", "Give 5% off for local clients every second order.",
            "Apply 15% off every fifth order for preferred members.", "Give gold members 5% off every other order.")) {
            val tool = BusinessBuilder(request + words)
            assertNotNull(words, tool.issue)
            assertNull(tool.draft)
        }
    }
}
