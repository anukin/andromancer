package dev.andromancer.launcher

import android.content.Context
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal val quarterStart: LocalDate = LocalDate.of(2026, 1, 1)
internal data class QuarterBooks(val business: SavedApp, val inventory: SavedApp) {
    val spec get() = requireNotNull(business.definition.linked)
}

private fun AppStore.books() = all().let { apps ->
    QuarterBooks(apps.single { it.definition.linked != null }, apps.single { it.definition.stockKey() != null })
}

private suspend fun CoroutineScope.finishQuarterStep() {
    val pending = coroutineContext.job.children.toList()
    withTimeout(8000) { pending.joinAll() }
}

private fun AppStore.setupShop(context: Context, shop: IndustryCase, model: Boolean,
    propose: suspend (BusinessPlanner) -> String) = runBlocking {
    val work = Workspace(this@setupShop, this, PreferenceMemory(context), null, context)
    finishQuarterStep()
    if (model) work.phone = PhoneModel.QWEN3
    assertTrue(work.submitCommand(shop.description))
    val builder = work.tool as BusinessBuilder
    if (model) builder.generate(work, requireNotNull(builder.generating), propose)
    val draft = requireNotNull(builder.draft) { builder.issue ?: "Expected a business preview." }
    assertEquals(model, draft.model)
    checkIndustryDesign(shop, draft.design)
    builder.checkDraft(work, draft) { probeBusiness(context, it) }
    assertNotNull(builder.proof)
    assertTrue(all().isEmpty())
    work.createBusiness(builder, draft)
    finishQuarterStep()
    var app = all().single()
    assertEquals(LinkedCounts(0, 0), app.linkedCounts)
    assertFalse(automationAccess(app).allowed)
    val fields = requireNotNull(app.definition.linked).parentFields
    for (i in 1..10) app = putLinked(app, null, null, industryFields(fields, "Sample $i", quarterStart.toString()))
    if (shop.automated) {
        assertTrue(reviewAutomationAccess(app, automationAccess(app), true).save(this@setupShop).allowed)
    }
    val stock = create(parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)"))
    val (label, price) = when (shop.key) {
        "salon" -> "Shampoo" to "8.00"
        "grocery" -> "Apples" to "2.45"
        else -> "Gasket" to "3.25"
    }
    val initial = stockChange(stock, "insert", mapOf("item" to label, "units" to "10", "price" to price), quarterStart)
    setReorder(initial, stockItems(initial).items.single(), 6)
    Unit
}

// Use the production write and version checks with a synthetic date. Never change the device clock.
internal fun AppStore.stockChange(app: SavedApp, action: String, args: Record, day: LocalDate): SavedApp {
    val row = if (action == "insert") null else recordPage(app).rows.single()
    val call = AppCall(app.id, app.revision, action, row?.arguments().orEmpty() + args)
    return forDesign(app.design(), true) {
        require(recordVersion(app.id) == app.recordVersion)
        writeEntry(app.design(), call, row?.id, day)
        with(this@stockChange) { current(app.id) }
    }
}

private fun AppStore.useSupplies(app: SavedApp, units: Int, day: LocalDate): SavedApp {
    val item = stockItems(app).items.single()
    assertEquals(6L, item.reorder)
    assertEquals(item.units <= 6, item.low)
    val ready = if (item.low) stockChange(app, "receive", mapOf("units" to "20"), day) else app
    val result = stockChange(ready, "sell", mapOf("units" to units.toString()), day)
    assertEquals(item.units - units + (if (item.low) 20 else 0), stockItems(result).items.single().units)
    return result
}

private fun AppStore.recordPayment(app: SavedApp, invoice: InvoicePath, day: String, index: Int): SavedApp {
    val due = invoiceLedger(app, invoice).balance.due.toBigDecimal()
    var updated = app
    fun post(amount: BigDecimal, kind: PaymentKind = PaymentKind.PAYMENT) {
        val event = PaymentEntry(kind, PaymentMethod.CASH, day, amount.toPlainString())
        val review = reviewPayment(updated, invoice, event)
        updated = applyPayment(review)
        assertEquals(review.after, invoiceLedger(updated, invoice).balance)
    }
    val half = due.divide(2.toBigDecimal(), 2, RoundingMode.DOWN)
    when (index % 6) {
        0 -> Unit
        1 -> post(half)
        2 -> {
            post(due)
            post(due.divide(4.toBigDecimal(), 2, RoundingMode.DOWN), PaymentKind.REFUND)
        }
        3 -> {
            post(half)
            post(due - half)
        }
        else -> post(due)
    }
    return updated
}

private fun AppStore.trade(books: QuarterBooks, key: String, day: LocalDate): QuarterBooks {
    val index = ChronoUnit.DAYS.between(quarterStart, day).toInt()
    val ownerIndex = if (index == 89) 9 else index % (if (day.monthValue == 1) 9 else 8)
    val cancelled = index % 11 == 10
    val status = if (cancelled) "cancelled" else "completed"
    val date = day.toString()
    val spec = books.spec
    val before = books.business
    val owner = linkedPage(before, null, 0).rows[ownerIndex].id
    val used = when (key) {
        "grocery" -> 1 + index % 4
        "workshop" -> 1 + index % 2
        else -> 1
    }
    val prices = when (key) {
        "grocery" -> mapOf("quantity" to used.toString(), "price" to "2.45")
        "salon" -> mapOf("fee" to (3000 + index % 5 * 525).toBigDecimal().movePointLeft(2).toPlainString())
        else -> mapOf("fee" to (4550 + index % 7 * 745).toBigDecimal().movePointLeft(2).toPlainString())
    }
    val label = when (key) { "salon" -> "Trim"; "grocery" -> "Apples"; else -> "Service" }
    val input = industryFields(spec.childFields.filterNot { it.name == spec.rule?.output }, label, date,
        prices + ("status" to status))
    val proposal = spec.rule?.let { previewLinkedRule(before, owner, null, null, input) }
    if (proposal != null) {
        val customer = customerActivity(before).customers.single { it.owner.id == owner }
        assertEquals(!cancelled && customer.offerDue, proposal.applied)
        assertEquals(if (cancelled) null else customer.count + 1, proposal.matchNumber)
    }
    val values = normalizeRecord(spec.childFields, if (proposal == null) input else input + ("net" to proposal.proposed))
    var app = if (spec.automation == null) putLinked(before, owner, null, values)
        else {
            val review = previewAutomation(before, owner, null, values)
            assertEquals(!cancelled, review.detail != null)
            applyAutomation(review)
        }
    val child = linkedPage(app, owner, 0).rows.single { it.values["date"] == date }
    if (cancelled) {
        assertTrue(linkedDetailPage(app, owner, child.id, 0).rows.isEmpty())
        return QuarterBooks(app, books.inventory)
    }
    val charge = requireNotNull(spec.value(child.values))
    if (spec.automation == null) {
        app = putLinkedDetail(app, owner, child.id, null, mapOf("label" to label, "date" to date, "amount" to charge))
    }
    val invoice = linkedDetailPage(app, owner, child.id, 0).rows.single()
    assertEquals(charge, invoice.values["amount"])
    assertEquals(date, invoice.values["date"])
    if (key == "workshop") {
        val inputPart = industryFields(spec.related.single().fields, "Gasket", date,
            mapOf("quantity" to used.toString(), "price" to "3.25"))
        val part = reviewRelated(app, FIRST_RELATED, RelatedOwner(1, child.id), null, inputPart)
        assertEquals((BigDecimal("3.25") * used.toBigDecimal()).toPlainString(), part.amount)
        app = applyRelated(part)
    }
    app = recordPayment(app, InvoicePath(owner, child.id, invoice.id), date, index)
    return QuarterBooks(app, useSupplies(books.inventory, used, day))
}

internal fun runQuarter(key: String, model: Boolean = false,
    propose: suspend (BusinessPlanner) -> String = { error("Unexpected model request.") }) {
    val runner = InstrumentationRegistry.getInstrumentation()
    val context = runner.targetContext
    val database = "quarter-${UUID.randomUUID()}.db"
    val shop = industryCases().single { it.key == key }
    AppStore(context, database).use { it.setupShop(context, shop, model, propose) }
    for (month in 1..3) {
        val period = YearMonth.of(2026, month)
        val snapshot = AppStore(context, database).use { db ->
            var books = db.books()
            if (month == 2 && key != "salon") {
                val offer = if (key == "grocery") books.spec.offerEdit(3, "5") else books.spec.offerEdit(4, "15")
                val review = db.reviewLinkedEdit(books.business, offer)
                assertEquals(review.oldTotal, review.newTotal)
                books = books.copy(business = db.applyLinkedEdit(review))
            }
            for (day in 1..period.lengthOfMonth()) books = db.trade(books, key, period.atDay(day))
            val record = db.measureMonth(books, key, period)
            db.exportArchive() to record
        }
        AppStore(context, database).use { db ->
            assertArrayEquals(snapshot.first, db.exportArchive())
            assertEquals(snapshot.second, db.measureMonth(db.books(), key, period))
            db.checkQuarterRestore(context, snapshot, key, period)
        }
        val engine = if (model) "qwen" else "builtin"
        runner.sendStatus(0, Bundle().apply {
            putString("stream", "\nQUARTER case=$key engine=$engine month=$period ${snapshot.second} restored=true reopened=true\n")
        })
    }
}

class BusinessQuarterTest {
    @Test fun salon() = runQuarter("salon")
    @Test fun grocery() = runQuarter("grocery")
    @Test fun workshop() = runQuarter("workshop")
}
