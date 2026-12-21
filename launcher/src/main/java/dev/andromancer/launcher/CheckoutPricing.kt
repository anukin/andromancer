package dev.andromancer.launcher

import java.math.BigDecimal
import java.math.RoundingMode

internal data class CheckoutPricingPolicy(val every: Int, val basisPoints: Int, val service: String? = null) {
    init {
        require(every in 1..BOOK_MAX_VISITS) { "Enter a visit interval from 1 to $BOOK_MAX_VISITS." }
        require(basisPoints in 1..10_000) { "Enter a discount from 0.01 to 100 percent." }
        require(service == null || service.isDisplayText(80)) { "Enter an exact service name of up to 80 characters." }
    }

    val percent: String get() = BigDecimal.valueOf(basisPoints.toLong(), 2).stripTrailingZeros().toPlainString()

    companion object {
        fun fromInput(every: String, percent: String, service: String): CheckoutPricingPolicy {
            val interval = every.trim().toIntOrNull() ?: 0
            val rate = percent.trim()
            require(Regex("[0-9]{1,3}(?:\\.[0-9]{1,2})?").matches(rate)) {
                "Enter a discount with up to two decimal places."
            }
            return CheckoutPricingPolicy(interval, rate.toBigDecimal().movePointRight(2).intValueExact(),
                service.trim().ifEmpty { null })
        }
    }
}

internal data class CheckoutPricingSettings(val generation: Long = 0, val policy: CheckoutPricingPolicy? = null) {
    fun quote(originalCents: Long, completed: Int, service: String): CheckoutPrice {
        require(originalCents in 0L..999_999_999L && completed in 0..BOOK_MAX_VISITS)
        val eligible = policy != null && (policy.service == null || policy.service == service) &&
            (completed + 1) % policy.every == 0
        val discountCents = if (eligible) {
            BigDecimal.valueOf(originalCents).multiply(BigDecimal.valueOf(checkNotNull(policy).basisPoints.toLong()))
                .movePointLeft(4).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } else 0L
        return CheckoutPrice(this, completed, originalCents, discountCents)
    }
}

internal data class CheckoutPrice(
    val settings: CheckoutPricingSettings,
    val completed: Int,
    val originalCents: Long,
    val discountCents: Long,
) {
    val netCents get() = originalCents - discountCents
}
