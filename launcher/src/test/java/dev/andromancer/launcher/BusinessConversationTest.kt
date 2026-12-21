package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessConversationTest {
    private val source = "Build a business app called Fern. Include invoices."

    @Test fun dividesMissingDetailsIntoTwoDecisionsAndBindsEachAnswerToItsOwnTurn() {
        val builder = linkedTool(source) as BusinessBuilder
        val first = requireNotNull(builder.clarification)
        assertEquals(BusinessQuestion.RECORDS, first.question)
        assertNull(builder.draft)
        builder.answerRecords(first, "Accounts", "Rentals")
        val second = requireNotNull(builder.clarification)
        assertEquals(BusinessQuestion.PRICING, second.question)
        assertEquals("Accounts", second.brief.owners)
        builder.answerRecords(first, "Hidden", "Change")
        assertSame(second, builder.clarification)
        builder.answerPrice(second, BusinessPrice.HOURS)
        val draft = requireNotNull(builder.draft).design
        assertEquals("Fern", draft.title)
        assertEquals("Accounts", draft.linked!!.parents)
        assertEquals("Rentals", draft.linked!!.children)
        assertEquals("hours * rate", draft.linked!!.formula)
        builder.previous()
        assertNull(builder.draft)
        builder.answerPrice(second, BusinessPrice.FEE)
        assertNull(builder.draft)
        builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.ITEMS)
        assertEquals("quantity * price", builder.draft!!.design.linked!!.formula)
        builder.previous()
        builder.previous()
        assertEquals(BusinessQuestion.RECORDS, builder.clarification?.question)
        builder.previous()
        assertEquals(source, builder.request)
        assertNull(builder.clarification)
    }

    @Test fun invalidScreenNamesStayOnTheQuestionAndDisposalRevokesTheTurn() {
        val builder = BusinessBuilder(source)
        val turn = requireNotNull(builder.clarification)
        for (name in listOf("Accounts", "Account", "Invoice", "Run | end", "And send", "<script>", "", "A".repeat(33))) {
            builder.answerRecords(turn, "Accounts", name)
            assertSame(name, turn, builder.clarification)
            assertNotNull(name, builder.issue)
            assertNull(builder.draft)
        }
        builder.dispose()
        builder.answerRecords(turn, "People", "Jobs")
        assertNull(builder.clarification)
        assertTrue(builder.request.isEmpty())
    }

    @Test fun modelGetsOneTurnOnlyAfterPricingIsSetAndCannotUndoTheDecision() {
        val builder = BusinessBuilder(source, PhoneModel.QWEN3)
        assertNull(builder.generating)
        builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.HOURS)
        val plan = requireNotNull(builder.generating)
        val chosen = plan.interpret("Fern|Colleges|Courses|region|topic|-|FEE")
        val proposal = plan.brief.design(chosen)
        assertEquals("Colleges", proposal.linked?.parents)
        assertEquals("hours * rate", proposal.linked?.formula)
        assertTrue(source in plan.prompt)
        assertNull(builder.clarification)
        builder.previous()
        assertNull(builder.generating)
        assertEquals(BusinessQuestion.PRICING, builder.clarification?.question)
    }

    @Test fun unsupportedActionsAndEditedDescriptionsCannotBeSmuggledThroughAnAnswer() {
        val builder = BusinessBuilder(source)
        val old = requireNotNull(builder.clarification)
        builder.revise("$source Send the file to my supplier.")
        builder.prepare(true)
        builder.answerRecords(old, "Accounts", "Rentals")
        assertNull(builder.clarification)
        assertNull(builder.generating)
        assertNull(builder.draft)
        assertNotNull(builder.issue)
    }
}
