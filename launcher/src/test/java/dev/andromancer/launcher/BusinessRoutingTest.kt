package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessRoutingTest {
    @Test fun standardTrackersAndDesignSyntaxDoNotStartTheFormModel() {
        for (request in listOf("Make a lap counter", "Create a grocery list", "Build a reading log",
            "Make an expense tracker", "Make a period tracker", "Inventory list", "Make a calendar|log|day:date|-|-",
            "Make something fun", "Import contacts", "Make a timer " + "x".repeat(512))) {
            assertFalse(request, needsCustomDesign(request))
        }
        for (request in listOf("Make an invoice generator", "Create a monthly calendar",
            "Give me a Pomodoro timer", "A stock ledger with unit prices", "Make a mortgage calculator",
            "Make a tracker for repeated payments", "Track donations by member")) {
            assertTrue(request, needsCustomDesign(request))
        }
    }

    @Test fun currencyTotalsDoNotTeachTheModelToAdjustStock() {
        val model = PhoneModel.QWEN3
        for (task in listOf("Log expenses with a total amount by shop.", "Record total payments by member.",
            "Receive payments and show totals per customer.")) {
            for (message in listOf(task, correctionMessage(task, "Stock|log|qty:whole|-|adjust(qty)", "Check the operation."))) {
                val reference = model.customDesignPrompt(message).substringBefore("<|im_end|>")
                assertFalse("adjust(" in reference)
                assertTrue("sum(" in reference && "group(" in reference && "positive(" in reference)
            }
        }
        val stock = model.customDesignPrompt("Receive supplies, sell stock and show the total inventory value.")
        assertTrue("adjust(" in stock && "product(" in stock)
    }
}
