package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessLanguageTest {
    @Test fun optionalModelFieldsAreDescriptiveAndStillCheckedByTheHost() {
        val plan = BusinessPlanner(readBusinessBrief("Build a business app. Track clients and jobs with a fee."))
        val option = plan.grammar.lines().single { it.startsWith("option ::=") }
        assertTrue("attribute" in option && "\"condition\"" in option)
        assertFalse("key" in option || "[a-z]" in option)
        val label = plan.grammar.lines().single { it.startsWith("key ::=") }
        assertTrue("\"work_type\"" in label && "\"description\"" in label)
        assertFalse("suffix" in label || "[a-z]" in label)
        assertThrows(IllegalArgumentException::class.java) {
            plan.review("Studio|Clients|Jobs|-|work_type|contact_name|FEE")
        }
        val accepted = plan.review("Studio|Clients|Jobs|-|work_type|condition|FEE")
        assertEquals(listOf("work_type", "date", "status", "fee", "condition"),
            accepted.design.linked?.childFields?.map { it.name })
    }

    @Test fun appAndScreenNamesAreSeparateEvenWhenBothAreCalledSomething() {
        for (request in listOf(
            "From Home, build an app called Drift for my tours. Use Guests and Journeys as the two screens. Track a fee.",
            "Set up Drift from Home for my business. Add screens called Guests and Journeys. Each journey has a fee.",
            "I’d like an app named Drift. The screens should be Guests and Journeys. Give each journey a fee.",
            "Make Drift for my business. Set up Guests and Journeys screens. Use a fee.",
            "Build a business app named Drift. Track Journeys under Guests with a fee."
        )) {
            val result = (linkedTool(request) as? BusinessBuilder)?.draft?.design
            assertEquals(request, "Drift", result?.title)
            assertEquals(request, "Guests", result?.linked?.parents)
            assertEquals(request, "Journeys", result?.linked?.children)
            assertEquals(request, "fee", result?.linked?.formula)
        }
    }

    @Test fun openRequestNeverUsesAnArticleOrAClauseAsTheAppOrScreenName() {
        val text = "Make an app from Home for my used record business. I want to track who bought each record and the individual sales. Each sale has a price."
        val local = requireNotNull(linkedTool(text) as? BusinessBuilder)
        assertEquals(BusinessQuestion.RECORDS, local.clarification?.question)
        val qwen = requireNotNull((linkedTool(text, PhoneModel.QWEN3) as? BusinessBuilder)?.generating)
        assertNull(qwen.brief.title)
        assertNull(qwen.brief.owners)
        assertEquals(BusinessPrice.PRICE, qwen.brief.pricing)
    }

    @Test fun multiplyingCountsUsesUnitPricingAndWeeklyRevenueStaysAChart() {
        for (phrase in listOf("the number of meters times the price per meter",
            "multiplying the box count by the price per box", "a quantity and a unit price")) {
            val draft = BusinessBuilder("Create a business app. Track farms and loads. Use $phrase. Show weekly earnings.").draft
            assertEquals(phrase, "quantity * price", draft?.design?.linked?.formula)
            assertEquals(ChartGroup.WEEK, draft?.design?.linked?.charts?.single()?.group)
        }
    }

    @Test fun invoicedEntriesGetASeparateManualLedger() {
        val words = "Create a business app named Jet. Track clients and flights with a fee. Track which flights have been invoiced."
        val proposal = (linkedTool(words) as? BusinessBuilder)?.draft?.design?.linked
        assertEquals("Invoices", proposal?.details?.label)
        assertNull(proposal?.automation)
    }
}
