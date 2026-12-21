package dev.andromancer.launcher

import android.content.Context
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

internal data class BusinessProof(val checks: List<String>)

/** Runs only against fresh, private in-memory databases and synthetic values. */
internal fun probeBusiness(context: Context, design: Definition, examples: Record = emptyMap()): BusinessProof {
    try {
        return exerciseBusiness(context, design, examples)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw IllegalStateException("The sample check could not verify this design.")
    }
}

private fun money(value: BigDecimal) = value.setScale(2, RoundingMode.HALF_UP).toPlainString()
private fun sample(fields: List<RecordField>, status: String): Record = fields.associate { field ->
    field.name to when (field.type) {
        ArgumentType.TEXT -> if (field.name == "status") status else "Example ${field.name}"
        ArgumentType.DATE -> "2022-03-10"
        ArgumentType.DECIMAL -> if (field.name in setOf("quantity", "hours")) "2.00" else "10.00"
        else -> error("Unsupported sample field")
    }
}

/** A stable, disposable example for both the preview and the database exercise. */
internal fun LinkedSpec.exampleInput(status: String): Record {
    val row = sample(childFields, status)
    val expression = rule?.source ?: formula ?: return row
    if (BusinessPrice.entries.any { it.expression == expression }) return row
    val names = formulaReferences(expression, childFields)
    val examples = listOf("10.00", "4.00", "2.00")
    return row + names.zip(examples)
}

/** Keep the simple-price checks independent. Complex calculations use the same
 * decimal evaluator as the live preview, with separate known-answer tests. */
private fun sampleAmount(formula: String, values: Record): String {
    if (BusinessPrice.entries.none { it.expression == formula } && formula !in values) {
        val fields = formulaReferences(formula).map { RecordField(it, ArgumentType.DECIMAL) }
        return formulaAmount(formula, fields, values)
    }
    val terms = formula.split(" * ")
    check(terms.size in 1..2)
    return money(terms.map { values.getValue(it).toBigDecimal() }.reduce(BigDecimal::multiply))
}

private fun expectedRule(rule: LinkedRule, values: Record, applies: Boolean): String {
    val source = sampleAmount(rule.source, values).toBigDecimal()
    if (!applies) return money(source)
    val value = rule.amount.toBigDecimal()
    return money(when (rule.effect) {
        RuleEffect.DISCOUNT -> source - source.multiply(value).movePointLeft(2).setScale(2, RoundingMode.HALF_UP)
        RuleEffect.SURCHARGE -> source.multiply(BigDecimal.ONE + value.movePointLeft(2))
        RuleEffect.ADD -> source + value
        RuleEffect.SUBTRACT -> source - value
        RuleEffect.SET -> value
    })
}

private fun exerciseBusiness(context: Context, design: Definition, examples: Record): BusinessProof {
    val spec = requireNotNull(design.linked)
    val numbers = if (examples.isEmpty()) emptyMap() else {
        val inputs = formulaReferences(requireNotNull(spec.rule?.source ?: spec.formula), spec.childFields)
        examples.mapValues { (name, value) ->
            require(name in inputs)
            spec.childFields.single { it.name == name }.normalize(value)
        }
    }
    val checks = mutableListOf<String>()
    AppStore(context, null).use { db ->
        var app = db.create(design)
        app = db.putLinked(app, null, null, sample(spec.parentFields, "pending"))
        val owner = db.linkedPage(app, null, 0).rows.single()
        val rule = spec.rule
        val trigger = spec.automation?.condition?.operand ?: rule?.condition?.operand
            ?: spec.charts.firstOrNull { it.filter?.field == "status" }?.filter?.operand ?: "completed"
        fun prepare(status: String): Record {
            var input = spec.exampleInput(status) + numbers
            if (rule != null) {
                input = input - rule.output
                val preview = db.previewLinkedRule(app, owner.id, null, null, input)
                val expected = expectedRule(rule, input, status == trigger && rule.every == 1)
                check(preview.proposed == expected)
                input = input + (rule.output to expected)
            }
            return input
        }
        val pending = prepare("pending")
        if (spec.automation != null) {
            check(!db.automationAccess(app).allowed)
            check(db.previewAutomation(app, owner.id, null, prepare(trigger)).detail == null)
            val paused = db.previewAutomation(app, owner.id, null, pending)
            check(paused.detail == null)
            app = db.applyAutomation(paused)
            db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db)
            app = db.get(app.id)
        } else app = db.putLinked(app, owner.id, null, pending)
        val completed = prepare(trigger)
        if (spec.automation != null) {
            val preview = db.previewAutomation(app, owner.id, null, completed)
            val detail = requireNotNull(preview.detail)
            check(detail == mapOf(
                "label" to completed.getValue(spec.childFields.first().name),
                "date" to completed.getValue("date"),
                "amount" to sampleAmount(requireNotNull(spec.formula), completed),
            ))
            app = db.applyAutomation(preview)
            check(db.automationReceipts(app, 0).size == 1)
        } else app = db.putLinked(app, owner.id, null, completed)
        val children = db.linkedPage(app, owner.id, 0)
        check(children.count == 2)
        val expectedTotal = listOf(pending, completed).fold(BigDecimal.ZERO) { sum, row ->
            sum + sampleAmount(requireNotNull(spec.formula), row).toBigDecimal()
        }
        check(children.total == money(expectedTotal))
        check(db.linkedPage(app, null, 0).summaries.getValue(owner.id) == LinkedSummary(2, money(expectedTotal)))
        checks += "Sample records and totals checked"
        if (rule != null) {
            val row = completed
            val before = rule.evaluate(spec.childFields, row, rule.every - 1)
            check(before.applied && before.proposed == expectedRule(rule, row, true))
            if (rule.every > 1) {
                val earlier = rule.evaluate(spec.childFields, row, rule.every - 2)
                check(!earlier.applied && earlier.proposed == expectedRule(rule, row, false))
            }
            checks += if (rule.effect == RuleEffect.DISCOUNT) "Status and repeat discount checked"
                else "Status and price adjustment checked"
        }
        if (spec.details != null && spec.automation == null) {
            val child = children.rows.last()
            app = db.putLinkedDetail(app, owner.id, child.id, null, sample(spec.details.fields, "pending"))
            check(db.linkedDetailPage(app, owner.id, child.id, 0).total == "10.00")
        }
        if (spec.automation != null) {
            val child = db.linkedPage(app, owner.id, 0).rows.last()
            check(db.linkedDetailPage(app, owner.id, child.id, 0).count == 1)
            checks += "Paused and enabled invoice automation checked"
        }
        if (spec.reference != null) {
            app = db.putLinked(app, null, null, sample(spec.parentFields, "pending") + (spec.parentFields.first().name to "Other"))
            val target = db.linkedPage(app, null, 0).rows.last()
            val child = db.linkedPage(app, owner.id, 0).rows.first()
            app = db.applyLinkedReference(db.reviewLinkedReference(app, owner.id, child, target))
            check(db.linkedPage(app, owner.id, 0).references[child.id]?.id == target.id)
        }
        if (spec.rollup != null) {
            val balance = db.linkedPage(app, null, 0).balances.getValue(owner.id)
            val left = listOf(pending, completed).sumOf { it.getValue(spec.rollup.left.field).toBigDecimal() }
            // The invoice amount comes from the actual synthetic detail, independently summed below.
            val detailSum = db.linkedPage(app, owner.id, 0).rows.sumOf { child ->
                db.linkedDetailPage(app, owner.id, child.id, 0).rows.sumOf { it.values.getValue(spec.rollup.right.field).toBigDecimal() }
            }
            check(balance.left == money(left) && balance.right == money(detailSum) && balance.result == money(left - detailSum))
        }
        if (spec.charts.isNotEmpty()) {
            for (chart in spec.charts) {
                val rows = if (chart.level == LinkedLevel.CHILDREN) listOf(pending, completed) else {
                    db.linkedPage(app, owner.id, 0).rows.flatMap { db.linkedDetailPage(app, owner.id, it.id, 0).rows.map(LinkedRow::values) }
                }
                val fields = spec.fieldsAt(chart.level)
                val selected = rows.filter { chart.filter?.matches(fields, it) != false }
                val actual = db.chartResult(app, chart)
                check(actual.count == selected.size)
                val nums = selected.map { row -> if (chart.field == CALCULATED_AMOUNT)
                    sampleAmount(requireNotNull(spec.formula), row).toBigDecimal() else chart.field?.let { row.getValue(it).toBigDecimal() } }
                val expected = when (chart.metric) {
                    ChartMetric.COUNT -> selected.size.toString()
                    ChartMetric.SUM -> money(nums.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add))
                    ChartMetric.AVERAGE -> if (nums.isEmpty()) "—" else money(nums.filterNotNull().reduce(BigDecimal::add).divide(BigDecimal(nums.size), 2, RoundingMode.HALF_UP))
                    ChartMetric.MIN -> nums.filterNotNull().minOrNull()?.let(::money) ?: "—"
                    ChartMetric.MAX -> nums.filterNotNull().maxOrNull()?.let(::money) ?: "—"
                }
                check(actual.total == expected)
                if (chart.group == ChartGroup.WEEK && selected.isNotEmpty()) {
                    val bucket = actual.buckets.single()
                    check(bucket.key == "2022-03-07" && bucket.count == selected.size && bucket.value == expected)
                }
            }
            checks += "Sample dashboard charts checked"
        }
        if (spec.related.isNotEmpty()) {
            val addresses = mutableMapOf(0 to owner.id, 1 to children.rows.last().id)
            if (spec.details != null) {
                val entries = db.linkedDetailPage(app, owner.id, addresses.getValue(1), 0).rows
                addresses[2] = entries.single().id
            }
            for ((index, list) in spec.related.withIndex()) {
                val screen = FIRST_RELATED + index
                val parent = RelatedOwner(list.owner, addresses.getValue(list.owner))
                val values = sample(list.fields, "sample")
                val review = db.reviewRelated(app, screen, parent, null, values)
                app = db.applyRelated(review)
                val observed = db.relatedPage(app, screen, parent, 0)
                check(observed.rows.single().values == values && observed.total == review.amount)
                addresses[screen] = observed.rows.single().id
            }
            check(app.linkedCounts?.related == spec.related.size)
            checks += "Related records and their owners checked"
        }
        if (spec.supportsPayments) {
            val ledger = db.invoiceLedgers(app).single()
            val invoice = ledger.invoice.values.getValue("amount").toBigDecimal()
            check(ledger.entries.isEmpty() && ledger.balance.due == money(invoice))
            if (invoice.signum() > 0) {
                val part = money(invoice.divide(BigDecimal(2)))
                val payment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2022-03-11", part)
                val pay = db.reviewPayment(app, ledger.path, payment)
                check(pay.after.due == money(invoice - part.toBigDecimal()))
                app = db.applyPayment(pay)
                app = db.applyPayment(db.reviewPayment(app, ledger.path, payment.copy(kind = PaymentKind.REFUND)))
                val after = db.invoiceLedger(app, ledger.path)
                check(after.entries.size == 2 && after.balance.net == "0.00" && after.balance.due == money(invoice))
                checks += "Payment, refund and balance checked"
            } else checks += "Zero balance checked"
        }
        val card = HomeCard(app.design(), HomeTint.MINT)
        db.saveHomeCards(emptyList(), listOf(card))
        check(db.dashboard(LocalDate.of(2022, 3, 7)).single().value == 2)
        val archive = db.exportArchive()
        AppStore(context, null).use { restored ->
            restored.restoreArchive(archive)
            val copy = restored.all().single()
            check(copy.definition == design && copy.linkedCounts == app.linkedCounts)
            if (spec.supportsPayments) {
                val original = db.invoiceLedgers(app).single()
                val reopened = restored.invoiceLedgers(copy).single()
                check(reopened.entries == original.entries && reopened.balance == original.balance)
            }
            val copiedOwner = restored.linkedPage(copy, null, 0).rows.first()
            val copiedPage = restored.linkedPage(copy, copiedOwner.id, 0)
            check(copiedPage.total == money(expectedTotal))
            check(copiedPage.rows.map { it.values } == listOf(pending, completed))
            if (spec.reference != null) check(copiedPage.references.size == 1)
            if (spec.rollup != null) check(restored.linkedPage(copy, null, 0).balances[copiedOwner.id] ==
                db.linkedPage(app, null, 0).balances[owner.id])
        }
        checks += "Sample dashboard count and archive checked"
    }
    return BusinessProof(checks)
}
