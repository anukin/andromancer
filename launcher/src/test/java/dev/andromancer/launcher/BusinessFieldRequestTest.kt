package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BusinessFieldRequestTest {
    private val words = "Create a repair app called Elm. Track customers and jobs. "

    @Test fun knownFieldsOnlyNeedOneShortProposalAndStaySeparateFromTheModel() {
        val plan = BusinessPlanner(readBusinessBrief(words +
            "Include the customer region. Total = hours * rate + parts. Keep invoices. On Jobs show status, date in two columns."))
        assertTrue(plan.fieldsOnly)
        var calls = 0
        val result = runBlocking {
            plan.propose { prompt, grammar, reference ->
                calls++
                val prefix = trustedInstructions(prompt, reference)
                assertTrue(prefix.isNotBlank())
                assertTrue("Elm" in prompt && "customers and jobs" in prompt)
                for (excluded in listOf("hours * rate", "parts", "two columns", "On Jobs")) {
                    assertFalse(excluded in prompt || excluded in grammar)
                }
                assertFalse("Elm" in prefix || "Elm" in grammar || "Elm" in reference)
                assertFalse("title ::=" in grammar || "price ::=" in grammar)
                assertTrue("attribute" in grammar && "key" in grammar)
                assertTrue(prompt.length < plan.prompt.length)
                "region|work|-"
            }
        }
        assertEquals(1, calls)
        val draft = plan.review(result)
        assertTrue(draft.model)
        assertEquals("Elm", draft.design.title)
        val spec = requireNotNull(draft.design.linked)
        assertEquals("Customers", spec.parents)
        assertEquals("Jobs", spec.children)
        assertEquals("region", spec.parentFields.last().name)
        assertEquals("work", spec.childFields.first().name)
        assertEquals("hours * rate + parts", spec.formula)
        assertEquals(2, spec.panel(1).columns)
        assertEquals("43.13", formulaAmount(spec.formula!!, spec.childFields,
            mapOf("hours" to "1.25", "rate" to "30.50", "parts" to "5")))
    }

    @Test fun openRequestsStillGiveTheModelAllChoices() {
        for (message in listOf("Build a business app for a repair shop with a fee.",
            "Build a business app. Track customers and jobs with a fee.", words.trim())) {
            val plan = BusinessPlanner(readBusinessBrief(message))
            assertFalse(message, plan.fieldsOnly)
            val proposal = "Shop|Owners|Repairs|-|work|-|FEE"
            val output = runBlocking {
                plan.propose { prompt, grammar, reference ->
                    assertEquals(plan.prompt, prompt)
                    assertEquals(plan.example, reference)
                    assertEquals(plan.grammar, grammar)
                    proposal
                }
            }
            assertEquals(proposal, output)
            assertTrue(plan.review(output).model)
        }
    }

    @Test fun fieldSuggestionsCannotSetPriceOrSmuggleExtraColumns() {
        val plan = BusinessPlanner(readBusinessBrief(words + "Bill by the hour. Include notes."))
        assertTrue(plan.fieldsOnly)
        val draft = plan.review(runBlocking { plan.propose { _, _, _ -> "-|task|notes" } })
        assertEquals("hours * rate", draft.design.linked?.formula)
        for (bad in listOf("invalid", "Shop|Owners|Jobs|-|work|-|FEE", "-|task|-|PRICE", "-|phone|-",
            "email|work|-", "-|work|password", "-|work|-\n", "-|" + "x".repeat(65) + "|-")) {
            assertThrows(IllegalArgumentException::class.java) {
                plan.review(runBlocking { plan.propose { _, _, _ -> bad } })
            }
        }
    }

    @Test fun aNamedBusinessWithoutAnOptionalFieldAsksForJustOneLabel() {
        val plan = BusinessPlanner(readBusinessBrief(words + "Bill by the hour."))
        val draft = plan.review(runBlocking {
            plan.propose { prompt, grammar, reference ->
                assertTrue(trustedInstructions(prompt, reference).isNotBlank())
                assertFalse("attribute" in grammar || "option" in grammar)
                assertTrue("Elm" in prompt)
                assertFalse("Elm" in grammar || "Elm" in reference)
                "work"
            }
        })
        val spec = requireNotNull(draft.design.linked)
        assertEquals(listOf("name"), spec.parentFields.map { it.name })
        assertEquals(listOf("work", "date", "status", "hours", "rate"), spec.childFields.map { it.name })
        for (bad in listOf("service\n", "work|type", "-|work|notes", "invoice", "address", "not_in_grammar", "treatment")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { plan.propose { _, _, _ -> bad } } }
        }
    }

    @Test fun aSpecializedLabelOrSeparateCommentCanBeExplicitlyRequested() {
        val salon = BusinessPlanner(readBusinessBrief(
            "Build a business app called Rue. Track clients and visits with a fee. Record each treatment."))
        val proposal = runBlocking { salon.propose { _, grammar, _ ->
            assertTrue("\"treatment\"" in grammar)
            assertFalse("\"order_number\"" in grammar)
            "treatment"
        } }
        assertEquals("treatment", salon.review(proposal).design.linked?.childFields?.first()?.name)
        val notes = BusinessPlanner(readBusinessBrief(words + "Bill by the hour. Keep a comment on each job."))
        val output = runBlocking { notes.propose { _, grammar, _ ->
            assertTrue("option" in grammar)
            "-|task|notes"
        } }
        assertEquals("notes", notes.review(output).design.linked?.childFields?.last()?.name)
    }

    @Test fun priceNarrowsGenericChoicesWithoutOverridingAnExplicitNoun() {
        for ((suffix, label) in listOf("Charge a fee." to "service",
            "Track quantity and price." to "item", "Charge a fee. Record the product." to "product")) {
            val plan = BusinessPlanner(readBusinessBrief(words + suffix))
            val reply = runBlocking { plan.propose { prompt, grammar, _ ->
                assertTrue("Form: Jobs" in prompt && "\"$label\"" in grammar)
                if (label == "service") assertFalse("\"product\"" in grammar)
                if (label == "item") assertFalse("\"subject\"" in grammar)
                label
            } }
            assertEquals(label, plan.review(reply).design.linked?.childFields?.first()?.name)
        }
    }
}
