package dev.andromancer.launcher

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*

private fun <T> Iterable<T>.money(value: (T) -> String) =
    sumOf { value(it).toBigDecimal() }.setScale(2).toPlainString()

private data class QuarterStock(
    val sold: Map<LocalDate, Long>, val received: Long, val lowDays: Int, val remaining: Long, val moves: Int,
)

private fun AppStore.measureStock(app: SavedApp, month: ChartPeriod): QuarterStock {
    val item = stockItems(app).items.single()
    assertEquals(6L, item.reorder)
    val first = stockHistory(app, item)
    val history = buildList {
        addAll(first.movements)
        for (offset in RECORD_PAGE_SIZE until first.total step RECORD_PAGE_SIZE) {
            val page = stockHistory(app, item, offset)
            assertEquals(first.total, page.total)
            addAll(page.movements)
        }
    }.asReversed()
    assertEquals(first.total, history.size)
    assertEquals(StockMovement(StockKind.OPENING, quarterStart, 10, 10), history.first())
    assertEquals(1, history.count { it.kind == StockKind.OPENING })
    val days = history.map { requireNotNull(it.day) }
    assertEquals(days.sorted(), days)
    assertTrue(days.last() <= month.last)
    val byDay = history.groupBy { it.day }
    var balance = 0L
    var low = 0
    var received = 0L
    var moves = 0
    val sold = mutableMapOf<LocalDate, Long>()
    var day = quarterStart
    while (day <= month.last) {
        for (event in byDay[day].orEmpty()) {
            balance += event.delta
            assertEquals(balance, event.balance)
            assertTrue(balance >= 0)
            if (day < month.first) continue
            moves++
            when (event.kind) {
                StockKind.RECEIVED -> {
                    assertEquals(20L, event.delta)
                    assertTrue(balance - event.delta <= 6)
                    received += event.delta
                }
                StockKind.SOLD -> {
                    assertTrue(event.delta < 0)
                    assertNull(sold.put(day, -event.delta))
                }
                StockKind.OPENING -> assertEquals(quarterStart, day)
                StockKind.COUNT -> fail("Unexpected count adjustment")
            }
        }
        if (day >= month.first && balance <= 6) low++
        day = day.plusDays(1)
    }
    assertEquals(item.units, balance)
    assertEquals(item.low, balance <= 6)
    return QuarterStock(sold, received, low, balance, moves)
}

private fun AppStore.measureChart(
    books: QuarterBooks, range: ChartPeriod, completed: List<LinkedRow>, billed: String,
): ChartComparison {
    val app = books.business
    val chart = books.spec.charts.single { it.group == ChartGroup.WEEK }
    val report = chartComparison(app, chart, range)
    assertEquals(billed, report.selected.total)
    assertEquals(completed.size, report.selected.count)
    assertEquals(billed, report.selected.buckets.money { it.value })
    val weeks = completed.groupBy {
        val day = LocalDate.parse(it.values.getValue("date"))
        day.minusDays(day.dayOfWeek.value - 1L).toString()
    }.toSortedMap()
    assertEquals(weeks.keys.toList(), report.selected.buckets.map { it.key })
    for (bucket in report.selected.buckets) {
        val week = weeks.getValue(bucket.key)
        val amount = week.money { requireNotNull(books.spec.value(it.values)) }
        assertEquals(ChartBucket(bucket.key, "Week of ${bucket.key}", amount, week.size), bucket)
        val detail = chartPage(app, chart, bucket.key, 0, range)
        assertEquals(week.size, detail.count)
        assertEquals(week.map { it.id }.sorted(), detail.rows.map { it.row.id }.sorted())
    }
    val expected = completed.map { it.id }.sorted()
    val ids = buildList {
        for (offset in expected.indices step LINKED_PAGE_SIZE) {
            val page = chartPage(app, chart, null, offset, range)
            assertEquals(expected.size, page.count)
            addAll(page.rows.map { it.row.id })
        }
    }
    assertEquals(expected, ids.sorted())
    val request = BusinessDocument.ChartReport(books.spec.charts.indexOf(chart), range)
    val pdf = BusinessPdfReview.prepare(this, app, request).content
    assertEquals(billed, pdf.value)
    assertTrue(PdfLine("Date", range.label) in pdf.rows)
    assertTrue(PdfLine("Records", completed.size.toString()) in pdf.rows)
    return report
}

/** Rebuild all counts from the persisted rows. The independent cents-based oracle owns the expected totals. */
internal fun AppStore.measureMonth(books: QuarterBooks, key: String, period: YearMonth): String {
    val app = books.business
    val spec = books.spec
    val range = ChartPeriod("date", period.atDay(1), period.atEndOfMonth())
    val owners = linkedPage(app, null, 0)
    assertEquals(10, owners.count)
    val history = owners.rows.flatMap { owner ->
        val page = linkedPage(app, owner.id, 0)
        assertEquals(page.count, page.rows.size)
        page.rows.map { owner to it }
    }
    val allLedgers = invoiceLedgers(app)
    checkHistory(books, key, range.last, owners.rows, history, allLedgers)
    val entries = history.filter { range.includes(it.second.values) }
    assertEquals(period.lengthOfMonth(), entries.size)
    assertEquals((1..period.lengthOfMonth()).map { period.atDay(it).toString() },
        entries.map { it.second.values.getValue("date") }.sorted())
    val (done, cancelled) = entries.partition { it.second.values["status"] == "completed" }
    assertTrue(cancelled.all { it.second.values["status"] == "cancelled" })
    val completed = done.map { it.second }
    val stock = measureStock(books.inventory, range)
    assertEquals(completed.map { LocalDate.parse(it.values.getValue("date")) }.toSet(), stock.sold.keys)
    val ledgers = allLedgers.filter { range.includes(it.child.values) }
    assertEquals(completed.size, ledgers.size)
    var parts = 0
    for ((_, child) in entries) {
        val date = child.values.getValue("date")
        val sale = stock.sold[LocalDate.parse(date)]
        if (key == "grocery" && sale != null) {
            assertEquals(sale, child.values.getValue("quantity").toBigDecimal().longValueExact())
        }
        if (key == "workshop") {
            val page = relatedPage(app, FIRST_RELATED, RelatedOwner(1, child.id), 0)
            assertEquals(if (sale == null) 0 else 1, page.count)
            if (sale != null) {
                val values = page.rows.single().values
                assertEquals("Gasket", values[spec.related.single().fields.first().name])
                assertEquals(sale, values.getValue("quantity").toBigDecimal().longValueExact())
                assertEquals("3.25", values["price"])
                assertEquals((BigDecimal("3.25") * sale.toBigDecimal()).toPlainString(), page.total)
                parts++
            }
        }
    }
    fun charge(row: LinkedRow) = requireNotNull(spec.value(row.values))
    fun gross(row: LinkedRow) = spec.rule?.sourceAmount(spec.childFields, row.values) ?: charge(row)
    val discounts = completed.count { charge(it).toBigDecimal() < gross(it).toBigDecimal() }
    val billed = ledgers.money { it.balance.invoiced }
    val paid = ledgers.money { it.balance.paid }
    val refunds = ledgers.money { it.balance.refunded }
    val due = ledgers.money { it.balance.due }
    assertEquals(due.toBigDecimal(), billed.toBigDecimal() - paid.toBigDecimal() + refunds.toBigDecimal())
    val report = measureChart(books, range, completed, billed)
    val activity = customerActivity(app)
    assertEquals(10, activity.customers.size)
    val quiet = activity.page(CustomerSegment(quietDays = 30), range.last)
    val dueNext = activity.customers.count { it.offerDue }
    if (activity.offer != null) assertEquals(dueNext, activity.page(CustomerSegment(dueOnly = true), range.last).total)
    return "attempts=${entries.size} completed=${completed.size} cancelled=${cancelled.size} discounts=$discounts " +
        "gross=${completed.money(::gross)} billed=$billed paid=$paid refunds=$refunds due=$due " +
        "paymentEvents=${ledgers.sumOf { it.entries.size }} issued=${ledgers.size} used=${stock.sold.values.sum()} " +
        "received=${stock.received} lowDays=${stock.lowDays} endStock=${stock.remaining} stockMoves=${stock.moves} " +
        "parts=$parts dueNext=$dueNext quiet=${quiet.total} chart=${report.selected.total} previous=${report.previous.total}"
}
