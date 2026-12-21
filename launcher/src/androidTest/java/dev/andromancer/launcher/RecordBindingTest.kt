package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RecordBindingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = recordDefinition("Team", "position" to ArgumentType.TEXT)
    private val role = mapOf("position" to "Goalkeeper")
    private val invoice = parseForm(DATED_INVOICE)
    private val stock = parseForm("Stock|log|item:text,supplier:text,units:whole|sum(units)|adjust(units) unique(supplier)")

    @Test fun aUserFieldNamedPositionRoundTripsThroughInvoke() {
        AppStore(context, null).use { store ->
            val team = store.create(definition)
            assertEquals(ActionResult.Rows(listOf(role)), store.invoke(AppCall(team.id, 1, "insert", role)))
            assertEquals(listOf(role), store.get(team.id).data.records)
        }
    }

    @Test fun aUserFieldNamedPositionRoundTripsThroughTheTrackerAndCommand() {
        AppStore(context, null).use { store ->
            val team = store.create(definition)
            val first = store.act(AppCall(team.id, 1, "insert", role))
            assertEquals(listOf(role), first.data.records)
            val wing = mapOf("position" to "Wing")
            store.runCommand(store.registry().single(), AppRequest("records", "insert", args = wing))
            assertEquals(listOf(role, wing), store.get(team.id).data.records)
        }
    }

    private fun AppStore.inventory(): SavedApp {
        val app = create(stock)
        invoke(AppCall(app.id, 1, "insert", mapOf("item" to "Posters", "supplier" to "Prints", "units" to "10")))
        return act(AppCall(app.id, 1, "insert", mapOf("item" to "Prints", "supplier" to "Reed", "units" to "6")))
    }

    @Test fun regularStockCommandsCannotChangeTheSuppliersItem() {
        AppStore(context, null).use { store ->
            val before = store.inventory()
            for (request in listOf("Sell 3 of Prints from Stock", "Receive 2 of Prints into Stock")) {
                assertThrows(IllegalArgumentException::class.java) {
                    store.runCommand(store.registry().single(), requireNotNull(parseCommand(request)))
                }
                assertEquals(before, store.get(before.id))
            }
        }
    }

    @Test fun linkedSalesCannotInvoiceOneProductAndRemoveAnother() {
        AppStore(context, null).use { store ->
            val before = store.inventory()
            val bill = store.create(invoice)
            val request = "Invoice Reed for 3 Prints at 12.50 on 2026-02-14 and deduct from Stock"
            assertThrows(IllegalArgumentException::class.java) {
                val choice = requireNotNull(parseEntryOrder(request)).plans(store.designs()).single()
                store.confirmEntry(store.reviewEntry(choice))
            }
            assertEquals(before, store.get(before.id))
            assertEquals(bill, store.get(bill.id))
        }
    }

    @Test fun invoiceEntryCreationNeverChangesAnUnreviewedBudget() {
        AppStore(context, null).use { store ->
            val design = parseForm(DATED_INVOICE.replace("|positive(", " remaining(price,quantity)|positive("))
            val app = store.create(design)
            val before = store.act(AppCall(app.id, 1, "setBudget", mapOf("price" to "500")))
            val request = requireNotNull(parseEntryRequest("Invoice Reed for 3 Prints at 12.50 on 2026-02-14"))
            assertThrows(IllegalArgumentException::class.java) {
                val plan = EntryPlan(app.design(), request)
                store.confirmEntry(store.reviewEntry(plan))
            }
            assertEquals("500.00", store.get(app.id).data.budget)
            assertEquals(before, store.get(app.id))
        }
    }
}
