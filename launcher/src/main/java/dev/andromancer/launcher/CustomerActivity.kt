package dev.andromancer.launcher

import java.math.BigDecimal
import java.time.LocalDate

/** One app, one version. Offers use the exact matching condition of the saved pricing rule. */
internal val LinkedSpec.supportsCustomerActivity: Boolean get() =
    formula != null && RecordField("status", ArgumentType.TEXT) in childFields &&
        RecordField("date", ArgumentType.DATE) in childFields

private fun RuleCondition.activityStatus() =
    operand.takeIf { field == "status" && comparison == RuleComparison.EQ }

internal val LinkedSpec.activityStatus: String get() =
    rule?.condition?.activityStatus() ?: automation?.condition?.activityStatus()
        ?: charts.firstNotNullOfOrNull { chart ->
            chart.filter?.activityStatus()?.takeIf { chart.level == LinkedLevel.CHILDREN }
        } ?: "completed"

internal val LinkedSpec.repeatOffer: LinkedRule? get() = rule?.takeIf {
    supportsCustomerActivity && it.effect == RuleEffect.DISCOUNT && it.output == formula &&
        it.condition.activityStatus() != null
}

internal data class CustomerSegment(
    val minimum: Int = 0, val amount: String? = null, val quietDays: Int? = null,
    val dueOnly: Boolean = false, val search: String = "",
)

internal data class CustomerSummary(
    val owner: LinkedRow, val name: String, val count: Int, val amount: String, val last: LocalDate?, val offerDue: Boolean,
)

internal data class CustomerPage(val customers: List<CustomerSummary>, val total: Int)

internal data class CustomerActivity(
    val status: String, val customers: List<CustomerSummary>, val offer: LinkedRule?,
) {
    /** Apply every selected condition before slicing the 25 visible rows. */
    fun page(segment: CustomerSegment, today: LocalDate, offset: Int = 0): CustomerPage {
        require(segment.minimum in 0..MAX_LINKED_CHILDREN) { "Choose a count from 0 to 10000." }
        require(segment.search.length <= MAX_ITEM_LENGTH) { "Shorten the search name." }
        require(offset in 0..MAX_LINKED_PARENTS && offset % LINKED_PAGE_SIZE == 0) { "Check the customer page." }
        require(!segment.dueOnly || offer != null) { "Set a repeat discount first." }
        val minimum = segment.amount?.let { RecordField("amount", ArgumentType.DECIMAL).normalize(it).toBigDecimal() }
        val cutoff = segment.quietDays?.let {
            require(it in 1..36500) { "Choose 1 to 36500 days without activity." }
            today.minusDays(it.toLong())
        }
        val search = segment.search.trim()
        val matches = customers.filter { customer ->
            customer.count >= segment.minimum && (!segment.dueOnly || customer.offerDue) &&
                (cutoff == null || (customer.last != null && customer.last <= cutoff)) &&
                (minimum == null || customer.amount.toBigDecimal() >= minimum) &&
                customer.name.contains(search, ignoreCase = true)
        }
        return CustomerPage(matches.drop(offset).take(LINKED_PAGE_SIZE), matches.size)
    }
}

private class ActivityTotal {
    var count = 0
    var amount: BigDecimal = BigDecimal("0.00")
    var last: LocalDate? = null

    fun add(value: String, day: LocalDate) {
        count++
        amount += value.toBigDecimal()
        last = last?.let { maxOf(it, day) } ?: day
    }
}

internal fun AppStore.customerActivity(app: SavedApp): CustomerActivity = forDesign(app.design(), false) {
    val spec = requireNotNull(app.definition.linked) { "Choose a linked app." }
    require(spec.supportsCustomerActivity) { "Choose records with a date, status and calculated amount." }
    require(recordVersion(app.id) == app.recordVersion) { RECORDS_CHANGED }
    val offer = spec.repeatOffer
    val status = spec.activityStatus
    val condition = offer?.condition ?: RuleCondition("status", RuleComparison.EQ, status)
    val args = arrayOf(app.id.toString())
    val totals = mutableMapOf<Long, ActivityTotal>()
    // The persisted decimal is the agreed amount. Never replay today's price rule on past records.
    rawQuery("""SELECT parent_id, payload, amount FROM linked_rows WHERE app_id=? AND parent_id IS NOT NULL
        LIMIT ${MAX_LINKED_CHILDREN + 1}""", args).use { rows ->
        check(rows.count <= MAX_LINKED_CHILDREN)
        while (rows.moveToNext()) {
            val values = decodeLinked(spec.childFields, rows.getString(1))
            if (!condition.matches(spec.childFields, values)) continue
            val amount = requireNotNull(rows.getString(2))
            check(amount == linkedAmount(spec, values))
            totals.getOrPut(rows.getLong(0)) { ActivityTotal() }.add(amount, LocalDate.parse(values.getValue("date")))
        }
    }
    val customers = rawQuery("""SELECT id, payload FROM linked_rows WHERE app_id=? AND parent_id IS NULL
        ORDER BY id LIMIT ${MAX_LINKED_PARENTS + 1}""", args).use { rows ->
        check(rows.count <= MAX_LINKED_PARENTS)
        buildList {
            while (rows.moveToNext()) {
                val owner = LinkedRow(rows.getLong(0), decodeLinked(spec.parentFields, rows.getString(1)))
                val total = totals.remove(owner.id) ?: ActivityTotal()
                val due = offer != null && (total.count + 1) % offer.every == 0
                add(CustomerSummary(owner, owner.values.getValue(spec.parentFields.first().name),
                    total.count, total.amount.toPlainString(), total.last, due))
            }
        }
    }
    check(totals.isEmpty())
    CustomerActivity(status, customers, offer)
}
