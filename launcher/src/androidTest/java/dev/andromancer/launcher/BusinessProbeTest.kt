package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BusinessProbeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun design(price: BusinessPrice, policy: BusinessPolicy = BusinessPolicy(),
                       invoices: Boolean = false, request: String = "dashboard"): Definition {
        val brief = BusinessBrief(request, "Sample", "Clients", "Visits", invoices, price, policy)
        return brief.design(BusinessOutline("Sample", "Clients", "Visits", "region", "service", "style", price))
    }

    @Test fun localAndSuggestedFieldsExerciseCalculationsAndCharts() {
        val single = design(BusinessPrice.FEE, request = "records")
        val calculated = design(BusinessPrice.ITEMS)
        assertTrue(probeBusiness(context, single).checks.contains("Sample records and totals checked"))
        assertTrue(probeBusiness(context, calculated).checks.contains("Sample dashboard charts checked"))
        assertEquals(CALCULATED_AMOUNT, calculated.linked!!.charts.first().field)
        assertEquals(ChartGroup.WEEK, calculated.linked!!.charts.first().group)
    }

    @Test fun automationRepeatReferralsAndRollupStayInDisposableStores() {
        val policy = BusinessPolicy(discount = "10", every = 10000, autoInvoice = true,
            referrer = true, uninvoiced = true)
        val definition = design(BusinessPrice.FEE, policy, invoices = true)
        AppStore(context, null).use { real ->
            val sentinel = real.create(design(BusinessPrice.AMOUNT, request = "records"))
            val before = real.exportArchive()
            val proof = probeBusiness(context, definition)
            assertTrue(proof.checks.contains("Status and repeat discount checked"))
            assertTrue(proof.checks.contains("Paused and enabled invoice automation checked"))
            assertArrayEquals(before, real.exportArchive())
            assertEquals(sentinel, real.get(sentinel.id))
        }
    }

    @Test fun modelOutlineAndAutomaticCalculatedInvoiceAreExercised() {
        val brief = BusinessBrief("dashboard", "Sample", "Clients", "Visits", true,
            BusinessPrice.ITEMS, BusinessPolicy(autoInvoice = true))
        val outline = BusinessPlanner(brief).interpret("Ignored|Stores|Orders|region|service|style|FEE")
        val proof = probeBusiness(context, brief.design(outline))
        assertTrue(proof.checks.contains("Paused and enabled invoice automation checked"))
        assertTrue(proof.checks.contains("Sample dashboard charts checked"))
    }

    @Test fun aWellTypedInvoiceWithTheUnitPriceInPlaceOfALineTotalIsDetected() {
        val correct = design(BusinessPrice.ITEMS, BusinessPolicy(autoInvoice = true), true)
        val spec = requireNotNull(correct.linked)
        val event = requireNotNull(spec.automation)
        val wrong = linkedDefinition(correct.title, spec.copy(automation = event.copy(
            mappings = event.mappings.map { if (it.target == "amount") it.copy(source = "price") else it }
        )))
        val failure = assertThrows(IllegalStateException::class.java) { probeBusiness(context, wrong) }
        assertEquals("The sample check could not verify this design.", failure.message)
        assertTrue(probeBusiness(context, correct).checks.size >= 3)
    }

    @Test fun firstAndLaterDiscountsAndAllPricingModesHaveUsableSamples() {
        for (price in BusinessPrice.entries) for (every in listOf(1, 2, 5)) {
            val app = design(price, BusinessPolicy(discount = "12.25", every = every,
                trigger = "delivered", autoInvoice = every != 2), true, "Show weekly invoices and weekly earnings.")
            val tested = probeBusiness(context, app)
            assertTrue(tested.checks.contains("Status and repeat discount checked"))
            assertTrue(tested.checks.contains("Sample dashboard charts checked"))
        }
    }
}
