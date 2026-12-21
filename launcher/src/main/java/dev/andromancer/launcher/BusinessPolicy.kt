package dev.andromancer.launcher

/** Explicit conditions become typed rules. No inference result can turn an action on. */
internal data class BusinessPolicy(
    val discount: String? = null, val every: Int? = null,
    val trigger: String = "completed", val autoInvoice: Boolean = false,
    val referrer: Boolean = false, val uninvoiced: Boolean = false,
    val confirmEligibility: Boolean = false,
    val adjustment: BusinessAdjustment? = null,
) {
    val hasRule get() = discount != null || adjustment != null

    fun apply(spec: LinkedSpec): LinkedSpec {
        val event = RuleCondition("status", RuleComparison.EQ, trigger)
        val fields = if (hasRule) spec.childFields + RecordField("net", ArgumentType.DECIMAL) else spec.childFields
        val source = requireNotNull(spec.formula)
        val rule = (discount ?: adjustment?.amount)?.let {
            LinkedRule.forSource(event, source, "net", adjustment?.effect ?: RuleEffect.DISCOUNT, it,
                requireNotNull(adjustment?.every ?: every) { "Choose when to apply the discount." }).checked(fields)
        }
        val measure = rule?.output ?: source
        val singleField = fields.any { it.type == ArgumentType.DECIMAL && it.name == measure }
        val automation = if (autoInvoice) LinkedAutomation(event, listOf(
            AutomationMapping("label", fields.first().name), AutomationMapping("date", "date"),
            AutomationMapping("amount", if (singleField) measure else CALCULATED_AMOUNT),
        )) else null
        require(!uninvoiced || (spec.details != null && singleField)) {
            "To track the amount left to invoice, include invoices and a single amount field."
        }
        val remaining = if (uninvoiced)
            LinkedRollup("Uninvoiced", LinkedTerm(LinkedLevel.CHILDREN, measure), LinkedTerm(LinkedLevel.DETAILS, "amount"))
        else null
        return spec.copy(childFields = fields, formula = measure, rule = rule, automation = automation,
            reference = if (referrer) "Referrer" else null, rollup = remaining)
    }
}

private val ordinal = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
private val frequency = Regex("""\bevery (?:other|[0-9]{1,5}(?:st|nd|rd|th)?|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\b(?!\.\d)""")
private val percentage = Regex("""(?<![-+.\d])(\d{1,3}(?:\.\d{1,2})?)\s*(?:%|percent\b)""")
internal val businessEvent = Regex("""\b(completed|finished|fulfilled|delivered|closed|sold|approved|shipped|collected|attended)\b""")

/** A status in a discount or a different sentence cannot supply a missing invoice condition. */
private fun checkInvoiceConditions(text: String, expected: String) {
    val invoice = Regex("""\binvoices?\b""")
    val condition = Regex("""\b(?:(?:when|once|after|upon) |on (?=completion\b))""")
    val subject = Regex("""^(?:(?:an?|the|each) )?[a-z][a-z -]{0,32}? (?:is|are|has been|have been|gets) """)
    val action = Regex("""(?:then )?(?:automatically )?(?:create|prepare|add|issue|generate|draft) (?:an? )?invoices?(?: automatically)?""")
    val completed = setOf("completion", "complete", "finish", "finishes")
    for (sentence in text.split(Regex("""[.!?;] +""")).filter(invoice::containsMatchIn)) {
        for (cue in condition.findAll(sentence)) {
            val clause = sentence.substring(cue.range.last + 1).trimEnd('.', '!', '?', ';')
            val trigger = clause.replaceFirst(subject, "")
            val state = trigger.substringBefore(' ').removeSuffix(",")
            val rest = trigger.removePrefix(state).trimStart(',', ' ')
            val value = if (state in completed) "completed" else state
            require(businessEvent.matches(value) && value == expected && (rest.isEmpty() || action.matches(rest))) {
                "Name one invoice status, such as “when completed”. Use the same status for the adjustment."
            }
        }
    }
}

internal fun businessPolicy(text: String, invoices: Boolean, adjustment: BusinessAdjustment? = null): BusinessPolicy {
    val events = businessEvent.findAll(text).map { it.value }.toSet() + listOfNotNull(adjustment?.trigger)
    require(events.size <= 1) { "Use the same status for the discount and invoice, or describe one rule at a time." }
    val state = events.singleOrNull() ?: "completed"
    require(!Regex("""\b(?:points|coupon|cashback|surcharge|tips?|penalty|interest|commission|profit|loyalty card|buy one|free|stock levels?)\b""")
        .containsMatchIn(text)) { "Describe the supported records and discounts separately from other pricing or stock changes." }
    val automatic = invoices && (
        Regex("""\b(?:automatically |auto(?:matic)?[ -]?)(?:\s*(?:make|generate|create|prepare|draft|issue|add)\s+)?(?:an? )?invoices?\b""")
            .containsMatchIn(text) ||
        Regex("""\binvoices? (?:automatically|on completion|when|once|after|upon|for (?:each|every) (?:completed|delivered|closed))\b""")
            .containsMatchIn(text) ||
        Regex("""\b(?:when|once|after|upon)\b[^.;]{0,65}\b(?:create|prepare|add|issue|generate|draft) (?:an? )?invoices?\b""")
            .containsMatchIn(text))
    require(automatic || !Regex("""\b(?:automatic(?:ally)?|auto[ -](?:generate|create|prepare|issue|send)|automate)\b""").containsMatchIn(text)) {
        "The available automation prepares one invoice for each matching record."
    }
    val discount = Regex("""\b(?:discounts?|off)\b""").containsMatchIn(text)
    require(!discount || adjustment == null) { "Choose either a repeat discount or a custom adjustment." }
    val rule = discount || adjustment != null
    require(!(invoices || rule) || !Regex("""\b(?:if|only|excluding|except|before|until|later|threshold|once a|more|less|greater|exactly)\b""")
        .containsMatchIn(text)) { "Use a single completion status and repeat count. Remove other conditions." }
    require(!(automatic || rule) || !Regex("""\b(?:unless|over|under|above|below|at least|more than|less than|greater than|exceeds?|vip|new customers?|only if|paid|cancelled|canceled|booked|pending|weekends?|mondays?|tuesdays?|wednesdays?|thursdays?|fridays?|saturdays?|sundays?|birthdays?)\b""").containsMatchIn(text)) {
        "Use one completion status and an optional repeat count. Other conditions need a separate rule."
    }
    require(!rule || !Regex("""\b(?:after|next|only|first time|between|minimum|until)\b""").containsMatchIn(text)) {
        "Give a repeat interval such as every fifth completion. A one-time or delayed discount needs a separate rule."
    }
    if (automatic) checkInvoiceConditions(text, state)
    val regular = Regex("""\b(?:regular|repeat|loyal|returning|frequent) (?:customers?|clients?|members?|patrons?|buyers?|students?)\b""")
        .containsMatchIn(text)
    require(!regular || discount) { "Describe the repeat discount, or omit the customer group." }
    val groups = Regex("""\b(?:give|offer|for|to|on|among|reward) (?:the |my |our )?([a-z]+) (?:customers?|clients?|members?|patrons?|buyers?|students?)\b""")
    require(!(automatic || rule) || groups.findAll(text).all {
        it.groupValues[1] in setOf("regular", "repeat", "loyal", "returning", "frequent", "all", "each", "every")
    }) { "Use a repeat count for everyone. Separate customer groups need a different rule." }
    val numbers = percentage.findAll(text).toList()
    require(numbers.size == (if (discount) 1 else 0) && text.count { it == '%' } <= numbers.size) {
        "Give one percentage for the discount, such as 10% off every fifth visit."
    }
    val amount = numbers.singleOrNull()?.groupValues?.get(1)?.toBigDecimal()?.toPlainString()
    require(amount == null || amount.toBigDecimal() > 0.toBigDecimal() && amount.toBigDecimal() <= 100.toBigDecimal()) {
        "Use a positive discount of at most 100%."
    }
    val periods = frequency.findAll(text).toList()
    require(periods.size <= 1 && (periods.isEmpty() || discount)) { "Give one frequency for the discount." }
    require(!discount || !Regex("""\bevery\s+\d""").containsMatchIn(text) || periods.isNotEmpty()) {
        "Use a whole repeat count between 1 and 10000."
    }
    val nth = periods.singleOrNull()?.value?.substringAfter("every ")?.let { token ->
        if (token == "other") 2 else token.takeWhile(Char::isDigit).toIntOrNull() ?: (ordinal.indexOf(token) + 1)
    }
    require(nth == null || nth in 1..10_000) { "Use a frequency from 1 to 10000." }
    return BusinessPolicy(amount, nth, state, automatic,
        Regex("""\b(?:referrer|referrals?|referred by)\b""").containsMatchIn(text),
        Regex("""\b(?:uninvoiced|unbilled|left to invoice)\b""").containsMatchIn(text), regular, adjustment)
}
