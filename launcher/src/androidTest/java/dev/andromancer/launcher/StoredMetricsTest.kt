package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class StoredMetricsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val invoice = parseForm("Orders|log|buyer:text,item:text,qty:decimal,price:decimal|" +
        "count() sum(price) product(qty,price)|group(buyer) pdf(buyer)")

    private fun line(buyer: String, item: String, qty: String = "0.01", price: String = "0.50") =
        mapOf("buyer" to buyer, "item" to item, "qty" to qty, "price" to price)

    private fun AppStore.seed(design: Definition, rows: List<Record>): SavedDesign {
        val source = create(design).design()
        val columns = RecordColumns(design.fields)
        rows.forEach { writableDatabase.insertRecord(source.id, columns, it) }
        return source
    }

    @Test fun tenThousandLinesKeepWholeHistoryProductsAndEveryGroupOnItsOwnPage() {
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            val source = store.create(invoice).design()
            val columns = RecordColumns(invoice.fields)
            val value = "999999999.99"
            val unit = BigDecimal(value)
            val customers = List(31) { "Order $it" }
            fun total(qty: Int, price: BigDecimal) =
                (qty.toBigDecimal() * price).setScale(2, RoundingMode.HALF_UP).toPlainString()
            val count = 10_000
            db.beginTransaction()
            try {
                repeat(count) { i ->
                    val row = line(customers[i % customers.size], "Item $i", value, value)
                    db.insertRecord(source.id, columns, row)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            store.seed(invoice, listOf(line(customers.first(), "Other app")))
            assertEquals(listOf("10000", total(count, unit), total(count, unit * unit)),
                db.storedMetrics(source, null).values.toList())
            val first = db.groupPage(source, 0)
            val second = db.groupPage(source, 25)
            assertEquals(customers.take(25), first.keys.toList())
            assertEquals(customers.drop(25), second.keys.toList())
            assertTrue(db.groupPage(source, 50).isEmpty())
            customers.forEachIndexed { index, name ->
                val n = count / customers.size + if (index < count % customers.size) 1 else 0
                assertEquals(listOf("Entries $n", "Total price " + total(n, unit),
                    "Total value " + total(n, unit * unit)), (first + second).getValue(name))
            }
        }
    }

    @Test fun projectedSeriesCountDistinctDaysHandleRoundingAndRespectStreakGaps() {
        val today = LocalDate.parse("2028-03-01")
        val form = parseForm("Visits|log|day:date|streak(day) meanDays(day) forecast(day) count()|-")
        val days = listOf(
            emptyList(), listOf("2028-02-29", "2028-02-29"),
            listOf("2028-03-01", "2028-02-27", "2028-02-29", "2028-03-01"),
            listOf("2028-02-29", "2028-03-05", "2028-03-01", "2028-02-28"),
            listOf("9999-12-29", "9999-12-31"),
        )
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            for (dates in days) {
                val entries = dates.map { mapOf("day" to it) }
                val formSource = store.seed(form, entries)
                assertEquals(form.form!!.metrics.associateWith { metricValue(it, entries, today) },
                    db.storedMetrics(formSource, null, today))
                val starts = dates.distinct().map { mapOf(PERIOD_START to it) }
                val cycleSource = store.seed(periodTracker(), starts)
                assertEquals(nextPeriodEstimate(starts), db.periodEstimate(cycleSource))
                assertNull(db.periodEstimate(formSource))
            }
            val history = List(366) { today.minusDays(it.toLong()).toString() }
            val series = store.seed(form, history.map { mapOf("day" to it) })
            assertEquals(listOf("366", "1", "2028-03-02", "366"),
                db.storedMetrics(series, null, today).values.toList())
            val cycles = store.seed(periodTracker(), history.map { mapOf(PERIOD_START to it) })
            assertEquals(today.plusDays(1), db.periodEstimate(cycles))
        }
    }

    @Test fun storedBudgetAndLatestLoanStayIndependentOfVisibleRowsAndEarlierTermsAreChecked() {
        val budget = parseForm("Budget|log|budget:decimal,spent:decimal|remaining(budget,spent) sum(spent)|-")
        val loan = parseForm("Loans|log|p:decimal,r:decimal,n:whole|payment(p,r,n) interest(p,r,n)|-")
        val expenses = List(77) { mapOf("budget" to "80.00", "spent" to "1.10") }
        fun terms(p: String, rate: String, months: String) = mapOf("p" to p, "r" to rate, "n" to months)
        val loans = List(45) { terms("1200.00", "0.00", "12.00") } + terms("9900.00", "1.25", "24.00")
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            for ((design, rows) in listOf(budget to expenses, loan to loans)) {
                val budgets = if (design == budget) listOf("100.00", null) else listOf(null)
                for (records in listOf(emptyList(), rows)) {
                    val source = store.seed(design, records)
                    for (limit in budgets) {
                        val expected = design.form!!.metrics.associateWith { metricValue(it, records, budget = limit) }
                        assertEquals(expected, db.storedMetrics(source, limit))
                    }
                }
            }
            for (bad in listOf(terms("0.00", "1.00", "1.00"), terms("1.00", "0.00", "1201.00"),
                terms("1.00", "0.00", "1.10"))) {
                val source = store.seed(loan, listOf(bad) + loans)
                assertThrows(IllegalArgumentException::class.java) { db.storedMetrics(source, null) }
            }
        }
    }

    @Test fun groupPagesMatchKotlinCaseRulesAndOriginalLabelsAcrossDatesAndAmounts() {
        val today = LocalDate.now()
        fun row(label: String, ago: Long, qty: String = "0.01") =
            mapOf("name" to label, "day" to today.minusDays(ago).toString(), "qty" to qty, "fee" to "0.50")
        val names = listOf("Café", "ς", "σ", "İ", "i", "i\u0307") + List(30) { "Staff $it" }
        val rows = names.map { row(it, 0) } + names.reversed().map { row(it.uppercase(), 1) } +
            listOf(row("CAFÉ", 1), row("CAFÉ", 3, "98.00"), row("σ", -1), row("Σ", 2, "9.00"))
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            for (field in listOf("name", "day", "qty")) {
                val design = parseForm("Work|log|name:text,day:date,qty:decimal,fee:decimal|" +
                    "count() sum(fee) product(qty,fee) streak(day)|group($field)")
                val source = store.seed(design, rows)
                val expected = design.form!!.breakdown(rows)
                val first = db.groupPage(source, 0)
                val second = db.groupPage(source, 25)
                assertEquals(expected.keys.take(25), first.keys.toList())
                assertEquals(expected.keys.drop(25), second.keys.toList())
                assertEquals(expected, first + second)
                assertTrue(db.groupPage(source, 50).isEmpty())
            }
        }
    }

    @Test fun groupedAndUngroupedStreaksUseTheSameDayAndRejectStaleRows() {
        val design = parseForm("Habits|compact|habit:text,day:date|streak(day)|group(habit) unique(habit,day)")
        val end = LocalDate.parse("2028-02-29")
        val tomorrow = end.plusDays(1)
        val rows = List(27) { mapOf("habit" to "Walk", "day" to end.minusDays(it.toLong()).toString()) }
        AppStore(context, null).use { store ->
            val source = store.seed(design, rows)
            val app = store.get(source.id)
            assertEquals("27", store.metricsOn(app, end).values.single())
            assertEquals("0", store.metricsOn(app, tomorrow).values.single())
            assertEquals("Current streak 27", store.groupPage(app, 0, true, end).getValue("Walk").single())
            assertEquals("Current streak 0", store.groupPage(app, 0, true, tomorrow).getValue("Walk").single())
            assertEquals(listOf("Current streak 2"), design.form!!.breakdown(rows.take(2), end)["Walk"])
            assertEquals(listOf("Current streak 0"), design.form.breakdown(rows.take(2), tomorrow)["Walk"])
            store.invoke(AppCall(source.id, source.revision, "insert",
                mapOf("habit" to "Walk", "day" to tomorrow.toString())))
            assertThrows(IllegalArgumentException::class.java) { store.metricsOn(app, tomorrow) }
            assertThrows(IllegalArgumentException::class.java) { store.groupPage(app, 0, true, tomorrow) }
            assertEquals("28", store.metricsOn(store.get(source.id), tomorrow).values.single())
        }
    }

    @Test fun lookAheadDistinguishesFullLastPagesFromFullIntermediatePages() {
        AppStore(context, null).use { store ->
            val names = List(51) { "Client " + it.toString().padStart(2, '0') }
            val source = store.seed(invoice, names.take(50).map { line(it, "Item") })
            val full = store.get(source.id)
            assertEquals(names.take(26), store.groupPage(full, 0, lookAhead = true).keys.toList())
            assertEquals(names.take(26), store.recipients(full, "", 0, lookAhead = true))
            val end = names.subList(25, 50)
            assertEquals(end, store.groupPage(full, 25, lookAhead = true).keys.toList())
            assertEquals(end, store.recipients(full, "Client", 25, lookAhead = true))
            store.writableDatabase.insertRecord(source.id, RecordColumns(invoice.fields), line(names.last(), "Item"))
            val longer = store.get(source.id)
            assertEquals(names.drop(25), store.groupPage(longer, 25, lookAhead = true).keys.toList())
            assertEquals(names.drop(25), store.recipients(longer, "", 25, lookAhead = true))
            assertEquals(listOf(names.last()), store.groupPage(longer, 50, lookAhead = true).keys.toList())
            assertEquals(listOf(names.last()), store.recipients(longer, "", 50, lookAhead = true))
        }
    }

    @Test fun invoicePickerSearchIsLiteralAndOnlyExactCustomersSupplyPdfLines() {
        val lines = listOf(line("Café", "First"), line("café", "Different customer"),
            line("Café", "Next"), line("O'Brien", "Reference"), line("50%_rate", "Literal")) +
            List(30) { line("Customer $it", "Service") }
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            val source = store.seed(invoice, lines)
            store.seed(invoice, listOf(line("Café", "Other app"), line("Trout", "Hidden")))
            val names = lines.map { it.getValue("buyer") }.distinct().sorted()
            assertEquals(names.take(25), db.recipients(source, "", 0))
            assertEquals(names.drop(25), db.recipients(source, "", 25))
            assertTrue(db.recipients(source, "", 50).isEmpty())
            assertEquals(listOf("Café", "café"), db.recipients(source, " AFÉ ", 0))
            assertEquals(listOf("50%_rate"), db.recipients(source, "%_", 0))
            assertEquals(listOf("O'Brien"), db.recipients(source, "'bri", 0))
            assertTrue(db.recipients(source, "' OR 1=1 --", 0).isEmpty())
            assertEquals(listOf(lines[0], lines[2]), db.invoiceRows(source, "Café"))
            assertEquals(listOf(lines[1]), db.invoiceRows(source, "café"))
            val contents = pdfContents(invoice, db.invoiceRows(source, "Café"), "Café")
            assertEquals("0.01", contents.total)
            assertTrue(contents.lines.first().contains("First") && contents.lines.last().contains("Next"))
            assertFalse(contents.lines.any { it.contains("Other app") || it.contains("Different customer") })
            for (bad in listOf("CAFÉ", "Café ", "Trout", "' OR 1=1 --")) {
                assertThrows(IllegalArgumentException::class.java) { db.invoiceRows(source, bad) }
            }
        }
    }

    @Test fun limitAppliesToOneExactInvoiceAndNeverProducesAPartialExport() {
        AppStore(context, null).use { store ->
            val db = store.writableDatabase
            val lines = List(100) { line("Print", "Line $it") }
            val source = store.seed(invoice, lines + line("print", "Another"))
            assertEquals(lines, db.invoiceRows(source, "Print"))
            db.insertRecord(source.id, RecordColumns(invoice.fields), line("Print", "Too many"))
            val error = assertThrows(IllegalArgumentException::class.java) { db.invoiceRows(source, "Print") }
            assertTrue(error.message.orEmpty().contains("100"))
            assertFalse(error.message.orEmpty().contains("Print"))
            assertEquals(listOf(line("print", "Another")), db.invoiceRows(source, "print"))
            val invalid = store.create(parseForm("Bad|log|buyer:text,qty:whole,price:decimal|" +
                "product(qty,qty)|group(buyer) pdf(buyer)")).design()
            assertThrows(IllegalArgumentException::class.java) { db.recipients(invalid, "", 0) }
            assertThrows(IllegalArgumentException::class.java) { db.invoiceRows(invalid, "Print") }
            assertThrows(IllegalArgumentException::class.java) { db.groupPage(invalid, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.recipients(source, "", -1) }
            assertThrows(IllegalArgumentException::class.java) { db.recipients(source, "A\u0000B", 0) }
            assertThrows(IllegalArgumentException::class.java) { db.groupPage(source, 10_001) }
        }
    }
}
