package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessLayoutRequestTest {
    private val book = "Build a business app called Cedar. Track customers and jobs. Total = hours * rate + materials."
    private val request = "Screen order: Jobs, Customers. On Jobs show status, date, hours, rate in two columns."

    @Test fun screenOrderAndFieldOrderChangeOnlyThePresentation() {
        val basic = requireNotNull(BusinessBuilder(book).draft?.design)
        val tool = linkedTool("$book $request") as BusinessBuilder
        val layout = requireNotNull(tool.draft?.design) { tool.issue.orEmpty() }
        assertNotEquals("The requested layout was dropped", basic, layout)
        assertEquals(basic.linked?.childFields, layout.linked?.childFields)
        assertEquals("hours * rate + materials", layout.linked?.formula)
        assertEquals(15, layout.linked?.wireVersion)
        assertEquals(layout, parseDefinition(encodeDefinition(layout)))
    }

    @Test fun conditionalLayoutLanguageNeverAddsAnInvoiceOrAField() {
        for (suffix in listOf("Screen order: Jobs, Invoices, Customers.", "On Jobs show materials, missing in two columns.",
            "On Jobs show date, date in one column.", "Screen order: Jobs, Jobs.", "On Jobs use three columns.",
            "On Jobs use two columns. On Jobs use one column.", "Screen order: Jobs.",
            "On Jobs show status in two columns and send the invoice.")) {
            val result = BusinessBuilder("$book $suffix")
            assertNotNull("Layout accepted without honoring the whole request — $suffix", result.issue)
            assertNull(result.draft)
        }
    }

    @Test fun modelChoosesFieldsWithoutSeeingLayoutOrInferringAPriceFromIt() {
        val model = requireNotNull(BusinessBuilder("$book $request", PhoneModel.QWEN3).generating)
        assertFalse("Screen order:" in model.prompt)
        assertFalse("two columns" in model.prompt)
        val draft = model.review("Shop|People|Items|region|service|-|COST")
        assertEquals(15, draft.design.linked?.wireVersion)
        assertEquals("hours * rate + materials", draft.design.linked?.formula)
        assertEquals("service", draft.design.linked?.childFields?.first()?.name)
    }

    @Test fun editCommandsCanReorderAndRestoreTheExactPreviousDesign() {
        val original = requireNotNull(BusinessBuilder(book).draft?.design)
        val edit = requireNotNull(LinkedEditConversation.begin(original.linked!!, request, null).edit)
        val next = original.editedLinkedDesign(edit)
        assertNotEquals(original, next)
        checkLinkedProgression(original, next)
        val reset = next.editedLinkedDesign(linkedEditRequest(next.linked!!, "Reset layout"))
        checkLinkedProgression(next, reset)
        assertEquals(encodeDefinition(original), encodeDefinition(reset))
    }
}
