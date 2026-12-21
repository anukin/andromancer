package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessCommandsTest {
    @Test fun parsesHoursPricesBooksAndForgetCommands() {
        assertEquals(BusinessCommand.Show, businessCommand("Show business preferences"))
        assertEquals(BusinessCommand.Show, businessCommand("Show business memory"))
        assertEquals(BusinessCommand.Rate(ServiceRate("haircut", 3500)), businessCommand("Remember a haircut costs 35"))
        assertEquals(BusinessCommand.Hours(BusinessHours(540, 1020, 30)),
            businessCommand("Remember my business hours are 9 am to 5 pm with 30 minute appointments"))
        assertEquals(BusinessCommand.Rate(ServiceRate("Haircut", 3500)),
            businessCommand("Remember my price for Haircut is 35"))
        assertEquals(BusinessCommand.Rate(ServiceRate("Cut and style", 3575)),
            businessCommand("Remember my rate for Cut and style is $35.75"))
        assertEquals(BusinessCommand.Book("Willow Studio"),
            businessCommand("Remember my preferred appointment book is Willow Studio"))
        assertEquals(BusinessCommand.ForgetRate("Haircut"), businessCommand("Forget my price for Haircut"))
        assertEquals(BusinessCommand.ForgetBook, businessCommand("Forget my preferred appointment book"))
        assertEquals(BusinessCommand.ForgetHours, businessCommand("Forget my business hours"))
        assertEquals(BusinessCommand.ForgetAll, businessCommand("Forget my business preferences"))
    }

    @Test fun invalidBusinessRequestsAreLocalAndSingleIntentOnly() {
        val invalid = listOf(
            "Remember my business hours are 9 am to 5 pm with 32 minute appointments",
            "Remember my business hours are 9:10 am to 5 pm with 30 minute appointments",
            "Remember my business hours are 5 pm to 9 am with 30 minute appointments",
            "Remember my price for Haircut is -35", "Remember my price for Haircut is 35.755",
            "Remember my price for Haircut is 35 and email the customer",
            "Remember my preferred appointment book is Willow Studio and book Sarah",
            "Remember my business hours are 9 am to 5 pm with 30 minute appointments every day",
        )
        for (text in invalid) assertTrue(text, businessCommand(text) is BusinessCommand.Invalid)
    }

    @Test fun oldGenericMemoryCommandsAndUnrelatedInputRemainUnclaimed() {
        for (text in listOf("Show memory", "Show preferences", "Forget my preferences", "Make a salon app",
            "How much money did my business make last month?", "Remember my default list is Business",
            "Remember I like blue", "Book a haircut for Sarah at 3 pm", "Show appointments")) {
            assertNull(text, businessCommand(text))
        }
    }
}
