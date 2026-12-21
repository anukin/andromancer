package dev.andromancer.launcher

/** A repeat promotion is a reviewed pricing rule. It never sends a message or changes a payment. */
internal fun LinkedSpec.offerEdit(every: Int, percent: String): LinkedEdit {
    val value = RecordField("discount", ArgumentType.DECIMAL).normalize(percent)
    require(every in 1..MAX_LINKED_CHILDREN) { "Use a frequency from 1 to 10000." }
    require(value.toBigDecimal().signum() > 0 && value.toBigDecimal() <= 100.toBigDecimal()) {
        "Choose a percentage above zero and at most 100."
    }
    if (rule == null) return LinkedEdit.Offer(every, value)
    val active = requireNotNull(repeatOffer) { "Review the existing pricing rule in Edit design first." }
    return LinkedEdit.Rule(LinkedLevel.CHILDREN, active.copy(amount = value, every = every))
}

internal val LinkedSpec.offerUnavailable: String? get() = when {
    !supportsCustomerActivity -> "Use a status, date and calculated amount on this screen."
    rule != null && repeatOffer == null -> "Review the existing pricing rule in Edit design first."
    rule != null -> null
    childFields.size >= MAX_FIELDS -> "A new discount needs one free field for the agreed price."
    childFields.any { it.name == "net" } -> "There’s already a Net field. Use Edit design to choose a rule."
    automation?.mappings?.any { it.target == "amount" && it.source !in listOf(formula, CALCULATED_AMOUNT) } == true ->
        "The invoice amount uses a different field. Review the automation first."
    else -> null
}

internal fun LinkedSpec.installOffer(change: LinkedEdit.Offer): LinkedSpec {
    require(rule == null) { "Review the existing pricing rule first." }
    val reason = offerUnavailable
    require(reason == null) { reason.orEmpty() }
    val source = requireNotNull(formula)
    val fields = childFields + RecordField("net", ArgumentType.DECIMAL)
    val discount = LinkedRule.forSource(RuleCondition("status", RuleComparison.EQ, activityStatus),
        source, "net", RuleEffect.DISCOUNT, change.percent, change.every).checked(fields)
    require(discount.amount == change.percent) { "Review the discount percentage." }
    val reports = charts.map { chart ->
        if (chart.level == LinkedLevel.CHILDREN && chart.field == source) chart.copy(field = "net") else chart
    }
    // A calculated total already follows the formula. Update a direct price binding only
    // for the invoice amount. Do not change unrelated fields, grouping or chart filters.
    val invoices = automation?.copy(mappings = automation.mappings.map { mapping ->
        if (mapping.target == "amount" && mapping.source == source) mapping.copy(source = "net") else mapping
    })
    return appendToLayout(copy(childFields = fields, formula = "net", rule = discount, charts = reports,
        rollup = rollup?.renamed(LinkedLevel.CHILDREN, source, "net"), automation = invoices))
}

internal fun LinkedSpec.startsOffer(after: LinkedSpec): Boolean =
    rule == null && after.rule != null && after.childFields.size == childFields.size + 1

internal fun LinkedRule.discountLabel(): String {
    val percent = amount.toBigDecimal().stripTrailingZeros().toPlainString()
    return if (every == 1) "$percent% off every match" else "$percent% off every $every matches"
}
