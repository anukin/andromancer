package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*

private fun Int.price() = toBigDecimal().movePointLeft(2).toPlainString()

/** Reconstruct the ordered event list in cents, independently of the decimal write path. */
private fun expectedEntries(day: LocalDate, billed: Int): List<PaymentEntry> {
    fun payment(cents: Int, kind: PaymentKind = PaymentKind.PAYMENT) =
        PaymentEntry(kind, PaymentMethod.CASH, day.toString(), cents.price())
    return when (day.dayOfYear % 6) {
        1 -> emptyList()
        2 -> listOf(payment(billed / 2))
        3 -> listOf(payment(billed), payment(billed / 4, PaymentKind.REFUND))
        4 -> listOf(payment(billed / 2), payment(billed - billed / 2))
        else -> listOf(payment(billed))
    }
}

/** Check every prior month too. A swap between owners, weeks or invoices can preserve a monthly sum. */
internal fun AppStore.checkHistory(
    books: QuarterBooks, key: String, end: LocalDate, owners: List<LinkedRow>,
    rows: List<Pair<LinkedRow, LinkedRow>>, ledgers: List<InvoiceLedger>,
) {
    val app = books.business
    val spec = books.spec
    val name = spec.parentFields.first().name
    assertEquals((1..10).map { "Sample $it" }, owners.map { it.values.getValue(name) })
    val byDay = rows.associateBy { LocalDate.parse(it.second.values.getValue("date")) }
    assertEquals(end.dayOfYear, rows.size)
    assertEquals(rows.size, byDay.size)
    val issued = ledgers.associateBy { it.child.id }
    assertEquals(ledgers.size, issued.size)
    val matches = IntArray(10)
    val values = IntArray(10)
    val latest = arrayOfNulls<LocalDate>(10)
    val (label, frequency, percent) = when (key) {
        "salon" -> Triple("Trim", 2, 10)
        "grocery" -> Triple("Apples", 3, 5)
        "workshop" -> Triple("Service", 4, 15)
        else -> error("Unknown business")
    }
    val receipts = mutableListOf<AutomationReceipt>()
    for (i in 0 until end.dayOfYear) {
        val day = quarterStart.plusDays(i.toLong())
        val (customer, child) = byDay.getValue(day)
        val owner = when {
            day == LocalDate.of(2026, 3, 31) -> 9
            day.monthValue == 1 -> i % 9
            else -> i % 8
        }
        assertEquals(day.toString(), owners[owner], customer)
        val cancelled = (i + 1) % 11 == 0
        val row = child.values
        assertEquals(if (cancelled) "cancelled" else "completed", row["status"])
        assertEquals(label, row[spec.childFields.first().name])
        val gross = when (key) {
            "grocery" -> 245 * (1 + i % 4)
            "salon" -> 3000 + 525 * (i % 5)
            else -> 4550 + 745 * (i % 7)
        }
        val base = spec.rule?.sourceAmount(spec.childFields, row) ?: spec.value(row)
        assertEquals(gross.price(), base)
        if (cancelled) {
            assertEquals(gross.price(), spec.value(row))
            assertNull(issued[child.id])
            continue
        }
        matches[owner]++
        latest[owner] = day
        val active = key == "salon" || day.monthValue > 1
        val reduction = if (active && matches[owner] % frequency == 0) (gross * percent + 50) / 100 else 0
        val billed = gross - reduction
        values[owner] += billed
        assertEquals(day.toString(), billed.price(), spec.value(row))
        val ledger = issued.getValue(child.id)
        assertEquals(customer, ledger.owner)
        assertEquals(child, ledger.child)
        assertEquals(mapOf("label" to label, "date" to day.toString(), "amount" to billed.price()), ledger.invoice.values)
        assertEquals(day.toString(), expectedEntries(day, billed), ledger.entries)
        if (key == "salon") receipts.add(AutomationReceipt(1, child.id, ledger.invoice.id))
    }
    assertEquals(matches.sum(), ledgers.size)
    assertEquals(receipts.size, automationAccess(app).completed)
    val actual = (0..receipts.size step LINKED_PAGE_SIZE).flatMap { automationReceipts(app, it) }
    assertEquals(receipts.asReversed(), actual)
    val customers = customerActivity(app).customers
    assertEquals(owners.size, customers.size)
    val offer = key == "salon" || end.monthValue > 1
    for ((i, customer) in customers.withIndex()) {
        val due = offer && (matches[i] + 1) % frequency == 0
        assertEquals(CustomerSummary(owners[i], "Sample ${i + 1}", matches[i], values[i].price(), latest[i], due), customer)
    }
}
