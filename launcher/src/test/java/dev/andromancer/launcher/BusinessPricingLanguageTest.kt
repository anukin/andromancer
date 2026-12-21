package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPricingLanguageTest {
    private val request = "Build a business app called Harbor. Track accounts and bookings. "

    @Test fun hourlyAndUnitPricingDoNotRequireAPriceQuestion() {
        for ((description, price) in listOf(
            "I charge by the hour." to BusinessPrice.HOURS,
            "Use an hourly rate." to BusinessPrice.HOURS,
            "Charge per hour." to BusinessPrice.HOURS,
            "Record the quantity and unit price." to BusinessPrice.ITEMS,
            "Use a price per item." to BusinessPrice.ITEMS,
            "I charge a flat fee per booking." to BusinessPrice.FEE,
        )) {
            val local = BusinessBuilder(request + description)
            assertEquals(description, price.expression, local.draft?.design?.linked?.formula)
            val qwen = BusinessBuilder(request + description, PhoneModel.QWEN3)
            assertEquals(description, price, qwen.generating?.brief?.pricing)
            assertNull(qwen.clarification)
        }
    }

    @Test fun chargeAsAVerbDoesNotHideExtraFeesOrConflictingTerms() {
        for (words in listOf("Charge a fee plus an hourly rate.", "Charge by the hour or per item.",
            "Use a price per item plus a delivery charge.", "Track hours.", "Record the unit count.",
            "Use an hourly rate. Show weekly earnings. Add a fixed fee.")) {
            for (model in listOf(null, PhoneModel.QWEN3)) {
                val builder = BusinessBuilder(request + words, model)
                assertEquals(words, BusinessQuestion.PRICING, builder.clarification?.question)
                assertNull(builder.draft)
                assertNull(builder.generating)
            }
        }
    }

    @Test fun reportVocabularyCannotSelectThePricingFormula() {
        for (words in listOf("Keep invoices. Show weekly amounts.", "Keep invoices. Compare average fees.")) {
            assertEquals(words, BusinessQuestion.PRICING, BusinessBuilder(request + words).clarification?.question)
        }
        val local = BusinessBuilder(request + "Show weekly earnings. Charge an hourly rate.")
        assertEquals("hours * rate", local.draft?.design?.linked?.formula)
    }

    @Test fun priceAndQuantityAreNotCustomerAndEntryScreens() {
        val builder = BusinessBuilder("Create a business app for a store. Track quantities and prices.")
        assertEquals(BusinessQuestion.RECORDS, builder.clarification?.question)
        assertNull(builder.draft)
    }

    @Test fun userChoiceReachesTheModelWithoutChangingTheTrustedPrefixOrConstrainingTheScore() {
        val builder = BusinessBuilder(request + "Keep invoices.", PhoneModel.QWEN3)
        builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.HOURS)
        val plan = requireNotNull(builder.generating)
        assertTrue(plan.prompt.substringAfter("<|im_start|>user").contains("HOURS"))
        assertFalse("Harbor" in trustedInstructions(plan.prompt, plan.example) + plan.grammar + plan.example)
        assertTrue(BusinessPrice.entries.all { "\"${it.name}\"" in plan.grammar })
        assertEquals(BusinessPrice.HOURS, plan.interpret("Harbor|Accounts|Bookings|-|job|-|COST").price)
        builder.previous()
        builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.ITEMS)
        val revised = requireNotNull(builder.generating)
        assertTrue(revised.prompt.substringAfter("<|im_start|>user").contains("ITEMS"))
        assertFalse(revised.prompt.substringAfter("<|im_start|>user").contains("HOURS"))
    }
}
