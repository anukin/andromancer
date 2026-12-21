package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedLanguageTest {
    @Test fun numbersThatIdentifyRecordsAreTextAndQuantitiesStillCalculate() {
        val input = "Make an app called Studio with customers and orders. " +
            "Customers have name, phone number, tax id and account number. " +
            "Orders have order number, serial number, number of items and price."
        val simple = input.replace("order number, ", "label, ")
        val single = requireNotNull(linkedRequest(simple)?.linked)
        assertEquals(RecordField("phone_number", ArgumentType.TEXT), single.parentFields[1])
        assertTrue(single.parentFields.all { it.type == ArgumentType.TEXT })
        assertEquals(ArgumentType.TEXT, single.childFields[1].type)
        val spec = requireNotNull(linkedRequest("$input Total number of items times price per customer.")?.linked)
        assertEquals(listOf(ArgumentType.TEXT, ArgumentType.TEXT, ArgumentType.DECIMAL, ArgumentType.DECIMAL),
            spec.childFields.map { it.type })
        assertEquals("number_of_items * price", spec.formula)
        assertThrows(IllegalArgumentException::class.java) {
            linkedRequest("$input Total serial number times price per customer.")
        }
    }

    @Test fun oneCollectionWithItsFieldsIsNotALinkedApp() {
        val form = "Create an app called Expenses. Expense entries have amount, category and date."
        assertFalse(isLinkedRequest(form))
        assertNull(linkedRequest(form))
        assertFalse(isLinkedRequest("Build an app called Notes. Notes have title and description."))
        assertTrue(isLinkedRequest("Create an app called Payroll. People have name. Shifts have role and hours."))
        assertTrue(isLinkedRequest("Create an app called Payroll with people and shifts. People have name."))
    }

    @Test fun buildsGeneralParentChildExamplesAndArithmetic() {
        val studio = linkedRequest("Make an app called Studio with customers and orders. Customers have name and phone. Orders have item, quantity and price. Total quantity times price per customer")
        assertEquals("Studio", studio?.title)
        assertEquals(LinkedSpec("Customers", listOf(RecordField("name", ArgumentType.TEXT),
            RecordField("phone", ArgumentType.TEXT)), "Orders", listOf(RecordField("item", ArgumentType.TEXT),
            RecordField("quantity", ArgumentType.DECIMAL), RecordField("price", ArgumentType.DECIMAL)),
            "quantity * price"), studio?.linked)

        val projects = linkedRequest("Build an app called Projects with projects and tasks. Projects have name. Tasks have description, hours and rate. Total hours times rate per project")
        assertEquals("Projects", projects?.title)
        assertEquals(LinkedSpec("Projects", listOf(RecordField("name", ArgumentType.TEXT)), "Tasks",
            listOf(RecordField("description", ArgumentType.TEXT), RecordField("hours", ArgumentType.DECIMAL),
                RecordField("rate", ArgumentType.DECIMAL)), "hours * rate"), projects?.linked)
    }

    @Test fun formulaMayBeOmittedAndExplicitTypesOverrideInference() {
        val noFormula = linkedRequest("Create an app called Deliveries with customers and parcels. Customers have name, email and joined date. Parcels have label, weight and delivery date")
        assertNull(noFormula?.linked?.formula)
        assertEquals(listOf(ArgumentType.TEXT, ArgumentType.TEXT, ArgumentType.DATE),
            noFormula?.linked?.parentFields?.map { it.type })
        assertEquals(ArgumentType.DECIMAL, noFormula?.linked?.childFields?.get(1)?.type)

        val explicit = linkedRequest("Make an app called Readings with sites and samples. Sites have code:text, active:decimal. Samples have label:text, value:decimal, taken:date")
        assertEquals(listOf(ArgumentType.TEXT, ArgumentType.DECIMAL), explicit?.linked?.parentFields?.map { it.type })
        assertEquals(listOf(ArgumentType.TEXT, ArgumentType.DECIMAL, ArgumentType.DATE),
            explicit?.linked?.childFields?.map { it.type })
    }

    @Test fun trimsSentenceStopsOnlyAndInfersMultiwordTypes() {
        val result = linkedRequest("Make an app called Stockroom with suppliers and deliveries. Suppliers have supplier name and start date. Deliveries have item name, unit price, quantity and delivery date. Total unit price times quantity per supplier.")
        assertEquals(listOf("supplier_name" to ArgumentType.TEXT, "start_date" to ArgumentType.DATE),
            result?.linked?.parentFields?.map { it.name to it.type })
        assertEquals(listOf("item_name" to ArgumentType.TEXT, "unit_price" to ArgumentType.DECIMAL,
            "quantity" to ArgumentType.DECIMAL, "delivery_date" to ArgumentType.DATE),
            result?.linked?.childFields?.map { it.name to it.type })
        assertEquals("unit_price * quantity", result?.linked?.formula)
    }

    @Test fun rejectsPunctuationMixedTypesAndUnexpectedTrailingActions() {
        val invalid = listOf(
            "Make an app called Studio with customers and orders. Customers have full name! Orders have item and price",
            "Make an app called Studio with customers and orders. Customers have name:text and phone. Orders have item and price",
            "Make an app called Studio with customers and orders. Customers have name. Orders have item and price. Total quantity times price per customer. Then delete it",
            "Make an app called Studio with customers and orders. Customers have name. Orders have item and price. Total quantity times price per customer and open Linked App",
        )
        for (text in invalid) {
            assertTrue(text, isLinkedRequest(text))
            assertThrows(text, IllegalArgumentException::class.java) { linkedRequest(text) }
        }
        assertFalse(isLinkedRequest("Open Linked App"))
        assertFalse(isLinkedRequest("Delete Linked App"))
    }

    @Test fun malformedAmbiguousAndUnsafeLinkedRequestsFailClosed() {
        val invalid = listOf(
            "Make an app called Studio with customers and orders. Customers have name and name. Orders have item and price",
            "Make an app called Studio with customers and orders. Orders have item and price. Customers have name",
            "Make an app called Studio with customers and orders. Customers have name. Orders have item. Total price times quantity per orders",
            "Make an app called Studio with customers and orders. Customers have name:text and phone. Orders have item:text",
            "Make an app called Studio with customers and orders. Customers have price and phone. Orders have item and price. Total quantity times price per customer",
            "Make an app called Studio with customers and orders. Customers have name. Orders have item and price. Total price times unknown per customer",
            "Make an app called Studio with customers and orders. Customers have name. Orders have item and price. Total quantity times price per customer and email it",
            "Make an app called Studio with customers and orders.",
            "Create an app called Studio with customers and customers. Customers have name. Customers have item",
            "Make an app called Studio with customers and orders. Customers have name, phone, address, city, state, zip, country. Orders have item",
        )
        for (text in invalid) {
            assertTrue(text, isLinkedRequest(text))
            assertThrows(text, IllegalArgumentException::class.java) { linkedRequest(text) }
        }
    }

    @Test fun detectorClaimsUnsupportedLinkedOnlyRequestsButNotOtherAppTypes() {
        for (text in listOf("Make a linked app with customers and orders",
            "Build an app with projects and tasks but no parent fields", "Create an app with parent and child screens")) {
            assertTrue(text, isLinkedRequest(text))
            assertThrows(IllegalArgumentException::class.java) { linkedRequest(text) }
        }
        for (text in listOf("Make a salon booking app", "Create a period tracker", "Make a counter",
            "Create a shopping list", "Create a form with date and amount fields",
            "Create an app with date and amount fields", "Create an app called Records with date and amount fields.",
            "Build a calendar app")) {
            assertFalse(text, isLinkedRequest(text))
            assertNull(linkedRequest(text))
        }
        assertNull(linkedRequest(""))
    }

    @Test fun leaveOrdinarySearchAndListCommandsAlone() {
        for (input in listOf("Could you open Linked App?", "Add Linked App to my Shopping List",
            "Please delete Linked App", "Create an app for price per gallon",
            "Make an app called Costs with date and amount.")) {
            assertFalse(input, isLinkedRequest(input))
            assertNull(input, linkedRequest(input))
        }
    }

    @Test fun ordinaryPoliteCreationPhrasesCanDescribeBothScreens() {
        val data = "Customers have name and phone. Orders have item, quantity and price. Total quantity times price per customer."
        val sample = requireNotNull(linkedRequest("Make an app called Studio with customers and orders. " + data))
        for (request in listOf("Could you please create me an app named Studio", "Please generate a linked app called Studio",
            "Build a linked app called Studio", "Design an app called Studio")) {
            assertEquals(request, sample, linkedRequest(request + " with customers and orders. " + data))
        }
    }
}
