package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class CheckoutLanguageTest {
    @Test fun checkoutIsSeparateFromQuestionsAndNeverSendsASecondInstruction() {
        for (text in listOf("Check out Tess Grove", "Please check out Ana María in Willow Studio", "Checkout Jo O’Neil")) {
            assertTrue(text, checkoutCommand(text) is CheckoutTool)
        }
        for (text in listOf("Check out", "Check out everyone", "Check out Tess and send a text", "Check out it",
            "Check out Tess Grove in Willow Studio and pay", "Check out Tess in A in B")) {
            assertTrue(text, checkoutCommand(text) is LocalNotice)
        }
        for (text in listOf("How many visits tomorrow?", "Open Checkout", "Book a trim for Tess at 1 pm",
            "Invoice Reed for 3 prints at 12.50", "Make a checkout list")) assertNull(checkoutCommand(text))
    }
}
