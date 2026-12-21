package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class CheckoutPricingTest {
    @Test fun exactServiceAndNthVisitControlEligibility() {
        val policy = CheckoutPricingPolicy.fromInput("5", "10", " Trim ")
        val settings = CheckoutPricingSettings(1, policy)
        assertEquals(3690L, settings.quote(4100, 4, "Trim").netCents)
        assertEquals(4100L, settings.quote(4100, 3, "Trim").netCents)
        assertEquals(4100L, settings.quote(4100, 4, "trim").netCents)
        assertEquals(4100L, settings.quote(4100, 4, "Color").netCents)
        assertEquals(3690L, settings.quote(4100, 9, "Trim").netCents)
    }

    @Test fun fractionalPercentAndCentRoundingUseExactArithmetic() {
        val fractional = CheckoutPricingPolicy.fromInput("1", "12.50", "")
        assertEquals("12.5", fractional.percent)
        assertNull(fractional.service)
        assertEquals(1L, CheckoutPricingSettings(1, fractional).quote(4, 0, "Trim").discountCents)
        assertEquals(0L, CheckoutPricingSettings(1, fractional).quote(3, 0, "Trim").discountCents)
        val free = CheckoutPricingSettings(2, CheckoutPricingPolicy(1, 10_000))
        assertEquals(0L, free.quote(999_999_999L, 0, "Trim").netCents)
        assertEquals(4L, CheckoutPricingSettings().quote(4, 0, "Trim").netCents)
    }

    @Test fun invalidPolicyInputsAreRejectedBeforeReview() {
        for ((interval, percent) in listOf("0" to "10", "10001" to "10", "1" to "0", "1" to "100.01",
            "1" to "1e1", "1" to "10.001")) {
            assertThrows(IllegalArgumentException::class.java) { CheckoutPricingPolicy.fromInput(interval, percent, "") }
        }
        assertThrows(IllegalArgumentException::class.java) { CheckoutPricingPolicy(5, 1000, "Bad\nService") }
    }
}
