package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CustomerActivityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = LocalDate.parse("2028-04-01")
    private val base = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)), "Visits",
        listOf(RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
            RecordField("date", ArgumentType.DATE), RecordField("fee", ArgumentType.DECIMAL),
            RecordField("net", ArgumentType.DECIMAL)), formula = "net")
    private val rule = LinkedRule(RuleCondition("status", RuleComparison.EQ, "completed"),
        "fee", "net", RuleEffect.DISCOUNT, "10.00", 3)
    private val spec = base.copy(rule = rule)

    private fun visit(date: String, status: String = "completed", net: String = "10.00") =
        mapOf("service" to "Cut", "status" to status, "date" to date, "fee" to "10.00", "net" to net)

    private fun AppStore.fixture(): SavedApp {
        val design = linkedDefinition("Studio", spec)
        val created = create(design)
        val groups = (0..32).map { i ->
            val name = if (i < 2) "Duplicate" else "Client ${i.toString().padStart(2, '0')}"
            val rows = when (i) {
                0 -> listOf(visit("2028-01-01", net = "2.00"), visit("2028-03-02", "Completed", "5.00"),
                    visit("2028-03-30", "cancelled", "100.00"))
                1 -> listOf(visit("2028-04-02"))
                2 -> emptyList()
                else -> listOf(visit("2028-03-02"), visit("2028-03-02"))
            }
            LinkedGroup(mapOf("name" to name), rows)
        }
        transaction(true) { insertLinkedArchive(created.id, requireNotNull(design.linked), groups) }
        return get(created.id)
    }

    @Test fun summariesKeepOwnersSeparateAndUseSavedAmountsAndQualifyingRows() {
        AppStore(context, null).use { db ->
            val app = db.fixture()
            val activity = db.customerActivity(app)
            val duplicates = activity.customers.filter { it.owner.values["name"] == "Duplicate" }
            assertEquals(2, duplicates.size)
            assertNotEquals(duplicates[0].owner.id, duplicates[1].owner.id)
            val first = duplicates.single { it.count == 2 }
            assertEquals("7.00", first.amount)
            assertEquals(LocalDate.parse("2028-03-02"), first.last)
            assertTrue(first.offerDue)
            val future = duplicates.single { it.count == 1 }
            assertEquals("10.00", future.amount)
            assertEquals(LocalDate.parse("2028-04-02"), future.last)
            assertFalse(future.offerDue)
            val empty = activity.customers.single { it.owner.values["name"] == "Client 02" }
            assertEquals(0, empty.count)
            assertEquals("0.00", empty.amount)
            assertNull(empty.last)
            assertFalse(empty.offerDue)
        }
    }

    @Test fun filtersApplyTogetherBeforePagingAndQuietBoundaryIsInclusive() {
        AppStore(context, null).use { db ->
            val activity = db.customerActivity(db.fixture())
            val segment = CustomerSegment(minimum = 2, amount = "7.00", quietDays = 30, dueOnly = true)
            val first = activity.page(segment, today)
            val next = activity.page(segment, today, 25)
            assertEquals(31, first.total)
            assertEquals(25, first.customers.size)
            assertEquals(6, next.customers.size)
            assertTrue(first.customers.map { it.owner.id }.intersect(next.customers.map { it.owner.id }.toSet()).isEmpty())
            assertTrue((first.customers + next.customers).all { it.count == 2 && it.offerDue })
            assertEquals(0, activity.page(segment.copy(quietDays = 31), today).total)
            val search = activity.page(segment.copy(search = "dUpLiCaTe"), today)
            assertEquals(1, search.total)
            assertEquals("7.00", search.customers.single().amount)
            assertEquals(0, activity.page(CustomerSegment(search = "%' OR 1=1 --"), today).total)
            assertEquals(30, activity.page(segment.copy(amount = "8.00"), today).total)
        }
    }

    @Test fun calculatedLossUsesSignedDecimalWithoutMakingNegativePricesValid() {
        AppStore(context, null).use { db ->
            val net = base.copy(formula = "fee - net")
            val app = db.create(linkedDefinition("Margin", net))
            val saved = db.putLinked(app, null, null, mapOf("name" to "Retail"))
            val owner = db.linkedPage(saved, null, 0).rows.single()
            val changed = db.putLinked(saved, owner.id, null, visit("2028-02-01", net = "12.00"))
            assertEquals("-2.00", db.customerActivity(changed).customers.single().amount)
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinked(changed, owner.id, null, visit("2028-02-02", net = "-2.00"))
            }
        }
    }

    @Test fun nonDefaultStatusMatchesTheRealRuleBeforeAndAfterSavingAnOffer() {
        val source = base.copy(childFields = base.childFields.dropLast(1), formula = "fee",
            details = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
                RecordField("amount", ArgumentType.DECIMAL)), "amount"),
            automation = LinkedAutomation(RuleCondition("status", RuleComparison.EQ, "delivered"),
                listOf(AutomationMapping("label", "service"), AutomationMapping("amount", "fee"))))
        AppStore(context, null).use { db ->
            var app = db.create(linkedDefinition("Orders", source))
            app = db.putLinked(app, null, null, mapOf("name" to "Client"))
            val owner = db.linkedPage(app, null, 0).rows.single()
            val delivered = visit("2028-02-01", "Delivered") - "net"
            val completed = visit("2028-02-02") - "net"
            for (row in listOf(delivered, completed)) app = db.putLinked(app, owner.id, null, row)
            val first = db.customerActivity(app)
            assertEquals("delivered", first.status)
            assertEquals(1, first.customers.single().count)
            assertNull(first.offer)
            assertFalse(first.customers.single().offerDue)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, source.offerEdit(2, "10")))
            val active = db.customerActivity(app)
            assertTrue(active.customers.single().offerDue)
            assertEquals("delivered", active.offer?.condition?.operand)
            assertEquals("10.00", db.previewLinkedRule(app, owner.id, null, null, completed).proposed)
            val discount = db.previewLinkedRule(app, owner.id, null, null, delivered)
            assertEquals("9.00", discount.proposed)
            app = db.putLinked(app, owner.id, null, delivered + ("net" to discount.proposed))
            assertFalse(db.customerActivity(app).customers.single().offerDue)
            assertEquals("19.00", db.customerActivity(app).customers.single().amount)
        }
    }

    @Test fun anotherPricingRuleCannotBeOverwrittenOrAdvertisedAsAPromotion() {
        val surcharge = spec.copy(rule = rule.copy(effect = RuleEffect.SURCHARGE))
        assertNull(surcharge.repeatOffer)
        assertNotNull(surcharge.offerUnavailable)
        assertThrows(IllegalArgumentException::class.java) { surcharge.offerEdit(3, "12") }
        assertThrows(IllegalArgumentException::class.java) { surcharge.installOffer(LinkedEdit.Offer(2, "10.00")) }
    }

    @Test fun staleSnapshotsAreRejectedAndOtherAppsRemainIndependent() {
        AppStore(context, null).use { db ->
            val app = db.fixture()
            val other = db.create(linkedDefinition("Other", spec))
            assertTrue(db.customerActivity(other).customers.isEmpty())
            val owner = db.customerActivity(app).customers.first().owner
            val changed = db.putLinked(app, null, owner, owner.values + ("name" to "Changed"))
            assertThrows(IllegalArgumentException::class.java) { db.customerActivity(app) }
            assertEquals(33, db.customerActivity(changed).customers.size)
            assertTrue(db.customerActivity(other).customers.isEmpty())
        }
    }
}
