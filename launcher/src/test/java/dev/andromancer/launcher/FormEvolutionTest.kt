package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FormEvolutionTest {
    private val invoice = parseForm(DATED_INVOICE)
    private val notes = parseForm("Notes|compact|title:text,body:text|count()|unique(title)")
    private val payment = "Add a payment status to each invoice"

    private fun propose(request: String, old: Definition = notes): FormEvolution =
        requireNotNull(proposeEvolution(request, old)).also {
            assertEquals(it, validateEvolution(old, it))
            assertEquals(it.design, parseDefinition(encodeDefinition(it.design)))
        }

    private fun rejected(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun existingInvoicesStartUnknownAndOnlyExplicitUnpaidLinesEnterTheReport() {
        val change = propose(payment, invoice)
        assertEquals(RecordField("payment_status", ArgumentType.TEXT), change.field)
        assertEquals("Unknown", change.defaultValue)
        assertEquals(parseForm(PAYMENT_INVOICE).copy(title = invoice.title), change.design)
        assertEquals(change, propose("Could you please add payment status to all invoices?", invoice))
        val source = SavedDesign(3, 2, change.design)
        val intent = RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL)
        val query = recordQueries(listOf(source), intent, LocalDate.of(2026, 2, 1), DayOfWeek.MONDAY).choices.single()
        val line = mapOf("customer" to "Maple", "job" to "Print", "date" to "2026-01-30",
            "quantity" to "2.00", "price" to "3.50")
        val original = line + (change.field.name to change.defaultValue)
        val unpaid = line + (change.field.name to "Unpaid")
        val paid = line + (change.field.name to "paid")
        assertEquals(listOf(unpaid), filterRecords(change.design.fields, listOf(original, unpaid, paid), query.filters()))
        assertEquals(pdfContents(invoice, listOf(line), "Maple").total,
            pdfContents(change.design, listOf(original), "Maple").total)
        // Ordinary layout edits cannot be used to bypass the migration preview or hide the new field.
        rejected { validateDefinition(change.design, invoice) }
        rejected { validateDefinition(invoice, change.design) }
    }

    @Test fun textIsLiteralAndPreviousLayoutRulesAndStockActionsSurvive() {
        val stock = parseForm("Stock|compact|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
        val change = propose("Add a text field named Shelf with a default of \"Bay  2\"", stock)
        assertEquals("Bay  2", change.defaultValue)
        assertEquals(stock.copy(fields = stock.fields + RecordField("shelf", ArgumentType.TEXT)), change.design)
        assertFalse(encodeDefinition(change.design).contains("Bay  2"))
        val app = registerApp(1, 2, change.design)
        for (action in listOf("receive", "sell", "update", "delete")) {
            assertEquals(ArgumentType.TEXT, app.actions.single { it.name == action }.required["old.shelf"])
        }
        assertEquals("None", propose("Add a text field note with default None").defaultValue)
    }

    @Test fun numericAndCalendarFieldsUseCanonicalRecordTypesAndRequiredInputs() {
        val decimal = propose("Add a decimal field fee with default 0")
        assertEquals("0.00", decimal.defaultValue)
        assertEquals(RecordField("fee", ArgumentType.DECIMAL), decimal.field)
        assertEquals(notes.actions, decimal.design.actions.filterNot { it == "total" })
        assertTrue("total" in decimal.design.actions)
        val date = propose("Add date field called due_date default 2024-02-29", decimal.design)
        assertEquals("2024-02-29", date.defaultValue)
        assertEquals(RecordField("due_date", ArgumentType.DATE), date.field)
        val app = SavedApp(1, 3, date.design, AppData())
        val missing = AppCall(1, 3, "insert", mapOf("title" to "Task", "body" to "Print", "fee" to "3"))
        rejected { executeAction(app, missing) }
        val added = executeAction(app, missing.copy(arguments = missing.arguments + ("due_date" to "2024-02-28")))
        assertEquals("2024-02-28", added.data.records.single()["due_date"])
        assertEquals("3.00", added.data.records.single()["fee"])
    }

    @Test fun unrelatedRequestsNeverProposeAFieldAndMalformedAddsCannotPartiallyMatch() {
        for (text in listOf("Make it comfortable", "Rename title to name", "Delete body", "Remove all fields")) {
            assertNull(proposeEvolution(text, notes))
        }
        for (text in listOf(
            "Add a text field title with default None", "Add a text field position with default None",
            "Add a text field note", "Add a text field note with default \"\"",
            "Add a text field note with default \" padded \"", "Add a text field note with default \"bad\nvalue\"",
            "Add a text field note with default " + "x".repeat(MAX_ITEM_LENGTH + 1),
            "Add a text field note with default None and delete body",
            "Add a text field note with default \"None\" and send messages",
            "Add a date field day with default 2026-02-29", "Add a decimal field price with default -1",
            "Add a decimal field price with default 2.001", "Add a decimal field price with default 1000000000",
            "Add a whole field amount with default 3", "Add a text field x:text,y with default None",
            "Add a text field note with default \"None", "Add a text field note with default a second field"
        )) rejected { proposeEvolution(text, notes) }
    }

    @Test fun invoiceIdentityAndPaymentHistoryCannotBeChangedAsSideEffects() {
        for (text in listOf(
            "$payment and mark all as paid", "Add a text field status with default unpaid",
            "Add a text field payment_status with default Paid", "Add a text field client with default None",
            "Add a text field grand_total with default None", "Add a decimal field tax with default 0"
        )) rejected { proposeEvolution(text, invoice) }
        val short = parseForm("Bills|log|customer:text,work:text,qty:whole,price:decimal,status:text|product(qty,price)|pdf(customer)")
        rejected { proposeEvolution(payment, short) }
        rejected { proposeEvolution(payment, notes) }
        rejected { proposeEvolution(payment, parseForm(PAYMENT_INVOICE)) }
    }

    @Test fun aNewFieldCannotDisplaceCalendarAndForecastDatesOrTurnToolsIntoForms() {
        val calendar = parseForm("Tasks|calendar|day:date,task:text|count()|-").copy(layout = "compact")
        val tracker = parseForm("Period Tracker|log|start:date|forecast(start) meanDays(start)|unique(start)")
        val extra = "Add a date field due_date with default 2026-03-01"
        for (before in listOf(calendar, tracker, expenseTracker(), parseForm("Break|timer|60,10"),
            parseForm("Math|keypad"), parseForm(PAYMENT_INVOICE))) {
            rejected { proposeEvolution(extra, before) }
        }
        val change = propose("Add text field notes default None", calendar)
        assertEquals("compact", change.design.layout)
        assertEquals(calendar.form, change.design.form)
    }

    @Test fun storageRebuildsTheOnlyAllowedDesignAndRejectsNoncanonicalOrForgedChanges() {
        val added = propose("Add a decimal field fee with default 3.5")
        val design = added.design
        val spec = requireNotNull(design.form)
        for (forged in listOf(
            added.copy(defaultValue = "3.5"), added.copy(field = RecordField("other", ArgumentType.DECIMAL)),
            added.copy(field = RecordField("position", ArgumentType.POSITION)),
            added.copy(design = design.copy(title = "Changed")), added.copy(design = design.copy(layout = "comfortable")),
            added.copy(design = design.copy(fields = design.fields.reversed())),
            added.copy(design = design.copy(actions = notes.actions)),
            added.copy(design = design.copy(form = spec.copy(unique = emptyList()))),
            added.copy(design = notes)
        )) rejected { validateEvolution(notes, forged) }
        val status = propose(payment, invoice)
        rejected { validateEvolution(invoice, status.copy(defaultValue = "unpaid")) }
        rejected { validateEvolution(invoice.copy(layout = "compact"), status) }
    }
}
