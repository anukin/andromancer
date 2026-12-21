package dev.andromancer.launcher

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FormReliabilityTest {
    private fun capture(name: String, suffix: String = "") =
        requireNotNull(javaClass.getResourceAsStream("/catalog/catalog-qwen$suffix.jsonl"))
            .bufferedReader().useLines { lines ->
                lines.map { JsonParser.parseString(it).asJsonObject }.single { it["case"].asString == name }
            }

    private fun rejects(task: String, raw: String) =
        assertThrows(IllegalArgumentException::class.java) { compileForm(task, raw) }

    @Test fun aReturningDonorCanMakeIdenticalGiftsWithoutLosingZeroValidation() {
        val revised = capture("donations", "-rewrite")
        val task = revised["task"].asString
        val raw = revised["design"].asString
        val result = compileForm(task, raw)
        val design = result.design
        verifyScenario("donations", design)
        assertTrue(result.changes.isNotEmpty())
        val gift = mapOf("donor" to "East", "amount" to "4.25")
        var app = SavedApp(1, 1, design, AppData())
        repeat(2) {
            app = app.copy(data = executeAction(app, AppCall(1, 1, "insert", gift)).data)
        }
        assertEquals(listOf("Total amount 8.50"), design.form!!.breakdown(app.data.records)["East"])
        val old = app.data.records.first().mapKeys { "old." + it.key }
        assertThrows(IllegalArgumentException::class.java) {
            executeAction(app, AppCall(1, 1, "update", old + gift + mapOf("position" to "1", "amount" to "0")))
        }
        assertEquals(2, app.data.records.size)
        assertEquals(listOf("donor"), checkFormRequest("", raw).form!!.unique)
        assertTrue(compileForm(task, formLine(design)).changes.isEmpty())
    }

    @Test fun groupedMoneyRulesFollowTheRequestAndPreserveIndependentIdentifiers() {
        val request = "Record payments by client, show totals by client. Clients can pay more than once. Reject zero."
        val draft = "Ledger|log|client:text,amount:decimal|sum(amount)|unique(client)"
        val adjusted = compileForm(request, draft)
        verifyScenario("donations", adjusted.design)
        val spec = adjusted.design.form!!
        assertEquals("client", spec.group)
        assertEquals(listOf("amount"), spec.positive)
        assertTrue(spec.unique.isEmpty())
        val receipt = "Ledger|log|client:text,code:text,amount:decimal|sum(amount)|unique(code)"
        val preserved = compileForm("$request Require a unique code.", receipt).design.form!!
        assertEquals(listOf("code"), preserved.unique)
        assertEquals("client", preserved.group)
        rejects("$request Require a unique client.", draft)
        rejects(request, "Ledger|log|client:text,region:text,amount:decimal|sum(amount)|group(region) positive(amount)")
        rejects(request, "Ledger|log|client:text,amount:decimal,tax:decimal|sum(tax)|group(client) positive(tax)")
        rejects(request, "Ledger|log|client:text,amount:whole|sum(amount)|group(client) positive(amount)")
    }

    @Test fun customerLineTotalsUseTheRealInputsAndAllowMultipleSameDayLines() = runBlocking {
        val first = capture("invoice")
        val revision = capture("invoice", "-rewrite")
        val request = first["task"].asString
        val drafts = listOf(first, revision).iterator()
        val proposal = proposeCheckedForm(request) { drafts.next()["design"].asString }
        val form = proposal.design.form!!
        assertTrue(proposal.changes.isNotEmpty())
        assertEquals("customer", form.pdf)
        assertEquals(listOf("quantity", "unit_price"), form.metrics.single { it.op == "product" }.args)
        assertTrue(form.unique.isEmpty())
        verifyScenario("invoice", proposal.design)
        assertTrue(compileForm(request, formLine(proposal.design)).changes.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { checkFormRequest("", revision["design"].asString) }
        Unit
    }

    @Test fun anInvoiceCannotGuessUnknownColumnsOrHideARequestedIdentifier() {
        val task = "Make a private PDF invoice with several items, customer, description, quantity and unit price."
        val fields = "Bill|log|customer:text,item:text,qty:whole,price:decimal"
        val good = "$fields|product(qty,price)|pdf(customer)"
        val withId = good.replace("item:text", "item:text,serial:text") + " unique(serial)"
        assertEquals(listOf("serial"), compileForm("$task Each serial is unique.", withId).design.form!!.unique)
        rejects(task, "$fields|sum(unrelated)|pdf(customer)")
        rejects(task, "$fields|product(qty,bad)|pdf(customer)")
        rejects(task, "$fields|product(qty,price)|pdf(item)")
        rejects(task, "$fields|product(qty,price)|pdf(customer) adjust(qty)")
        rejects("$task Allow only one line per customer.", "$good unique(customer)")
        val line = "$good unique(customer)"
        assertEquals("customer", checkFormRequest("", line).form!!.unique.single())
        assertTrue(compileForm(task, line).design.form!!.unique.isEmpty())
    }

    @Test fun explicitDurationsAreConvertedToSecondsAndExplained() {
        val task = "Make an interval timer alternating 45 seconds of effort with 15 seconds of rest."
        val fixed = compileForm(task, "Runs|timer|45,15000")
        assertEquals("Runs|timer|45,15", formLine(fixed.design))
        assertTrue(fixed.changes.isNotEmpty())
        assertTrue(compileForm(task, formLine(fixed.design)).changes.isEmpty())
        assertEquals("Focus|timer|90,300", formLine(compileForm(
            "A timer with 1 minute 30 seconds of work followed by a 5 minute break", "Focus|timer|1,5").design))
        assertEquals("Desk|timer|25,7", formLine(compileForm(
            "A timer with editable durations in seconds", "Desk|timer|25,7").design))
        for (duration in listOf("-4 seconds", "0 minutes", "1.5 minutes", "30 hours", "900000000000 minutes")) {
            rejects("Timer with $duration of work and 25 seconds of rest", "Desk|timer|2,3")
        }
        assertEquals(15000, checkFormRequest("", "Runs|timer|45,15000").form!!.breakSeconds)
    }

    @Test fun externalActionsAreRefusedBeforeGenerationAndLoggingIsStillPossible() {
        val unsupported = listOf("When an order arrives automatically send the tracking number by SMS.",
            "Call the customer when I add an entry", "Text each buyer their new balance",
            "Send the PDF to the client by email", "Use the camera to read a receipt")
        for (task in unsupported) {
            var calls = 0
            val exception = assertThrows(task, IllegalArgumentException::class.java) {
                runBlocking { proposeCheckedForm(task) { calls++; "Shipments|log|code:text|count()|-" } }
            }
            assertEquals(0, calls)
            assertTrue(exception.message.orEmpty().contains("cannot"))
        }
        assertEquals("Calls", runBlocking {
            proposeCheckedForm("Log customer call dates and SMS notes") {
                "Calls|log|customer:text,day:date,notes:text|count()|-"
            }.design.title
        })
    }
}
