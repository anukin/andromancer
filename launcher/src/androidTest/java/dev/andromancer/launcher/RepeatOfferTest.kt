package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RepeatOfferTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val parents = listOf(RecordField("name", ArgumentType.TEXT), RecordField("credit", ArgumentType.DECIMAL))
    private val visitFields = listOf(RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
        RecordField("date", ArgumentType.DATE), RecordField("fee", ArgumentType.DECIMAL))
    private val visit = mapOf("service" to "Trim", "status" to "completed", "date" to "2026-02-07", "fee" to "40.00")
    private val client = mapOf("name" to "Bailey", "credit" to "100.00")

    private fun SavedApp.spec() = requireNotNull(definition.linked)

    private fun AppStore.enableAutomation(app: SavedApp): SavedApp {
        reviewAutomationAccess(app, automationAccess(app), true).save(this)
        return get(app.id)
    }

    @Test fun migratingExistingVisitsKeepsPricesAndReviewBindsTheFutureDiscount() {
        val chart = LinkedChart("Visit revenue", LinkedLevel.CHILDREN, ChartMetric.SUM, "fee")
        val rollup = LinkedRollup("Credit left", LinkedTerm(LinkedLevel.PARENTS, "credit"),
            LinkedTerm(LinkedLevel.CHILDREN, "fee"))
        val automation = LinkedAutomation(RuleCondition("status", RuleComparison.EQ, "completed"),
            listOf(AutomationMapping("label", "service"), AutomationMapping("amount", "fee")))
        val spec = LinkedSpec("Clients", parents, "Visits", visitFields, "fee",
            details = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
                RecordField("amount", ArgumentType.DECIMAL)), "amount"),
            rollup = rollup, charts = listOf(chart), automation = automation)
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(linkedDefinition("Studio", spec)), null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.enableAutomation(app)
            repeat(2) { app = db.applyAutomation(db.previewAutomation(app, owner, null, visit)) }
            val before = db.linkedPage(app, owner, 0).rows
            val firstInvoice = db.linkedDetailPage(app, owner, before.first().id, 0).rows.single()
            assertEquals("40.00", firstInvoice.values["amount"])
            assertEquals("80.00", db.chartResult(app, chart).total)
            val edit = app.spec().offerEdit(3, "10")
            val stale = db.reviewLinkedEdit(app, edit)
            assertEquals(2, stale.affected)
            assertEquals("80.00", stale.oldTotal)
            assertEquals("80.00", stale.newTotal)
            assertEquals(app, db.get(app.id))
            assertEquals(before, db.linkedPage(app, owner, 0).rows)
            assertTrue(db.automationAccess(app).allowed)
            app = db.putLinked(app, null, null, client + ("name" to "Reed"))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(stale) }
            assertEquals(app, db.get(app.id))
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, edit))

            val updated = app.spec()
            assertFalse(db.automationAccess(app).allowed)
            assertEquals("net", updated.formula)
            assertEquals("net", updated.charts.single().field)
            assertEquals("net", updated.rollup!!.right.field)
            assertEquals("net", updated.automation!!.mappings.single { it.target == "amount" }.source)
            assertEquals(before.map { it.copy(values = it.values + ("net" to "40.00")) },
                db.linkedPage(app, owner, 0).rows)
            assertEquals(firstInvoice, db.linkedDetailPage(app, owner, before.first().id, 0).rows.single())
            assertEquals("80.00", db.chartResult(app, updated.charts.single()).total)
            assertEquals(LinkedBalance("100.00", "80.00", "20.00"), db.linkedPage(app, null, 0).balances[owner])

            val summary = db.customerActivity(app).customers.single { it.owner.id == owner }
            assertEquals(2, summary.count)
            assertEquals("80.00", summary.amount)
            assertTrue(summary.offerDue)
            assertFalse(db.customerActivity(app).customers.single { it.owner.id != owner }.offerDue)
            val next = visit + ("date" to "2026-03-04")
            val proposed = db.previewLinkedRule(app, owner, null, null, next)
            assertEquals(3, proposed.matchNumber)
            assertTrue(proposed.applied)
            assertEquals("36.00", proposed.proposed)
            val approved = next + ("net" to proposed.proposed)
            assertNull(db.previewAutomation(app, owner, null, approved).detail)
            app = db.enableAutomation(app)
            val invoiceReview = db.previewAutomation(app, owner, null, approved)
            assertEquals("36.00", invoiceReview.detail?.get("amount"))
            app = db.applyAutomation(invoiceReview)
            val latest = db.linkedPage(app, owner, 0).rows.last()
            assertEquals("36.00", latest.values["net"])
            assertEquals("36.00", db.linkedDetailPage(app, owner, latest.id, 0).rows.single().values["amount"])
            assertEquals("116.00", db.chartResult(app, updated.charts.single()).total)

            val renamed = latest.values + ("service" to "Shaping")
            val retained = db.previewLinkedRule(app, owner, null, latest, renamed - "net")
            assertTrue(retained.retained)
            assertEquals("36.00", retained.proposed)
            app = db.applyAutomation(db.previewAutomation(app, owner, latest, renamed))
            assertEquals("36.00", db.linkedPage(app, owner, 0).rows.last().values["net"])
            assertEquals("36.00", db.linkedDetailPage(app, owner, latest.id, 0).rows.single().values["amount"])

            val bytes = db.exportArchive()
            assertTrue(bytes.decodeToString().contains("\"version\":16,"))
            val archive = decodeArchive(bytes)
            val archived = archive.apps.single()
            val compound = archived.current.editedLinkedDesign(
                LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("notes", ArgumentType.TEXT), "None"))
            val bad = archived.copy(revisions = archived.revisions.dropLast(1) + compound,
                linkedGroups = archived.linkedGroups.map { it.copy(parent = it.parent + ("notes" to "None")) })
            assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive.copy(apps = listOf(bad))) }
            assertEquals(3, db.restoreArchive(bytes).linkedChildren)
            val copy = db.all().single { it.id != app.id }
            val copiedOwner = db.linkedPage(copy, null, 0).rows.first().id
            assertEquals(updated, copy.spec())
            assertFalse(db.automationAccess(copy).allowed)
            assertEquals(listOf("40.00", "40.00", "36.00"),
                db.linkedPage(copy, copiedOwner, 0).rows.map { it.values["net"] })
        }
    }

    @Test fun openingAnOfferKeepsTheRoundedProductPriceAndDiscountsOnlyTheNextMatch() {
        val fields = visitFields.dropLast(1) + listOf(RecordField("hours", ArgumentType.DECIMAL),
            RecordField("rate", ArgumentType.DECIMAL))
        val spec = LinkedSpec("Clients", parents, "Visits", fields, "hours * rate")
        val input = (visit - "fee") + mapOf("hours" to "1.25", "rate" to "34.50")
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(linkedDefinition("Workshop", spec)), null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.putLinked(app, owner, null, input)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, app.spec().offerEdit(1, "10")))
            assertEquals("43.13", db.linkedPage(app, owner, 0).rows.single().values["net"])
            assertEquals("38.82", db.previewLinkedRule(app, owner, null, null, input).proposed)
        }
    }
}
