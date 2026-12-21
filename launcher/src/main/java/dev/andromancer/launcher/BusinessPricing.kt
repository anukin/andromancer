package dev.andromancer.launcher

/** Both builders use this interpretation. Unresolved terms go to the owner before inference. */
internal data class PricingIntent(val price: BusinessPrice?, val clarify: Boolean)

private val reporting = Regex("""\b(?:show|display|compare|plot|summari[sz]e|graph|view|chart)\b[^.!?;]*""")
private val pricingVerb = Regex("""\b(?:i |we )?(?:charge|bill)(?= (?:an? |by |per |each |for |hourly\b|using |based on ))""")
private val pricingTerms = Regex("""\b(?:fees?|prices?|amounts?|costs?|rates?|charges?)\b""")
private val countTerm = Regex("""\b(?:quantity|quantities|qty|units?|per (?:item|piece)|by the (?:item|piece)|number of items)\b""")
private val timeTerm = Regex("""\b(?:hourly|hours?)\b""")
private val hourBilling = Regex("""\b(?:hourly rates?|rates? per hour|by the hour|per hour|(?:bill|charge|billed|charged) hourly)\b""")
private val numericLabel = Regex("""(?:unit |hourly )?(?:quantities|units|hours|prices|rates|fees|amounts|costs)""")
private val countByPrice = Regex("""\b(?:number of [a-z -]{1,32}|[a-z-]+ count)\b[^.!?;]{0,48}\bprice per [a-z-]+\b""")

internal fun isNumericPair(left: String, right: String) = numericLabel.matches(left) && numericLabel.matches(right)

private fun priceWords(request: String): String {
    // A chart can refer to "amounts" even when the amount is calculated from hours and rate.
    // Do not drop pricing instructions in a later sentence or in a second clause.
    return reporting.replace(request.lowercase()) { report ->
        val next = Regex("""\b(?:and |then )?(?:charge|bill|add|use|track|record|include|price by|calculate)\b""")
            .find(report.value)
        if (next == null) " " else " " + report.value.substring(next.range.first)
    }
}

private fun priceTerms(words: String) =
    pricingTerms.findAll(pricingVerb.replace(words, " ")).map { it.value.removeSuffix("s") }.toSet()

internal fun priceFieldsAgree(request: String, fields: List<String>): Boolean {
    val words = priceWords(request)
    val tokens = fields.flatMap { it.split('_') }.toSet()
    return priceTerms(words).all { it in tokens } &&
        (!timeTerm.containsMatchIn(words) || tokens.any { it == "hours" || it == "hour" }) &&
        (!countTerm.containsMatchIn(words) || tokens.any { it in setOf("qty", "quantity", "unit", "units") })
}

internal fun pricingIntent(request: String, invoices: Boolean): PricingIntent {
    val words = priceWords(request)
    val terms = priceTerms(words)
    val units = countTerm.containsMatchIn(words) || countByPrice.containsMatchIn(words)
    val time = timeTerm.containsMatchIn(words)
    val calculation = when {
        units && "price" in terms -> BusinessPrice.ITEMS
        time && ("rate" in terms || hourBilling.containsMatchIn(words)) -> BusinessPrice.HOURS
        "fee" in terms -> BusinessPrice.FEE
        "price" in terms -> BusinessPrice.PRICE
        "cost" in terms -> BusinessPrice.COST
        "amount" in terms -> BusinessPrice.AMOUNT
        else -> null
    }
    val conflict = terms.size > 1 || units && calculation != BusinessPrice.ITEMS ||
        time && calculation != BusinessPrice.HOURS ||
        calculation == BusinessPrice.HOURS && terms.any { it != "rate" }
    val needsPrice = invoices || terms.isNotEmpty() || Regex("""\b(?:pricing|charge|billing|billed)\b""").containsMatchIn(words)
    return PricingIntent(calculation.takeUnless { conflict }, conflict || calculation == null && needsPrice)
}
