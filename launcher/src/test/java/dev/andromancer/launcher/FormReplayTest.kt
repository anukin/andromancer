package dev.andromancer.launcher

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class FormReplayTest {
    private fun results(name: String) = requireNotNull(javaClass.getResourceAsStream("/forms/forms-$name.jsonl"))
        .bufferedReader().useLines { lines -> lines.map { JsonParser.parseString(it).asJsonObject }.toList() }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    @Test fun phoneInstructionsKeepTheCompleteUserMessageAndValidationIssue() {
        val request = results("droid").first()["task"].asString
        val message = formMessage(request, "Only use positive for numbers.")
        val prompt = formPrompt(message, PHONE_FORM_INSTRUCTIONS)
        assertTrue(prompt.contains("<|im_start|>user\n$message<|im_end|>"))
        assertTrue(prompt.contains("Maintenance|log|"))
        assertTrue(prompt.length < formPrompt(message).length)
    }

    @Test fun replayFirstAttempts() {
        val samples = results("droid")
        assertEquals(10, samples.size)
        assertEquals(10, samples.map { it["case"].asString }.distinct().size)
        for (model in listOf("droid", "qwen")) {
            val rows = results(model)
            assertEquals(samples.map { it["task"] }, rows.map { it["task"] })
            rows.forEachIndexed { index, row ->
                val task = row["task"].asString
                val name = row["case"].asString
                val raw = row["design"].asString
                val suffix = if (model == "qwen") "<think>\n\n</think>\n\n" else ""
                assertEquals(row["prompt_sha256"].asString, digest(formPrompt(formMessage(task)) + suffix))
                checkFormRequest(task, designExamples[index])
                val parses = try { parseForm(raw); true } catch (_: IllegalArgumentException) { false }
                val issue = try {
                    checkFormRequest(task, raw)
                    "OK"
                } catch (bad: IllegalArgumentException) { requireNotNull(bad.message) }
                println("FORM|$model|$name|$parses|$issue")
            }
        }
    }

    @Test fun replayRewritesWithExactValidationMessages() = runBlocking {
        val expected = mapOf(
            "droid" to listOf("period", "pomodoro", "calculator"),
            "qwen" to listOf("period", "habit", "loan", "pomodoro", "notes", "calculator", "invoice")
        )
        for ((model, accepted) in expected) {
            val suffix = if (model == "qwen") "<think>\n\n</think>\n\n" else ""
            val rewrites = results("$model-rewrite").iterator()
            val actual = mutableListOf<String>()
            for (row in results(model)) {
                val name = row["case"].asString
                var count = 0
                try {
                    proposeForm(row["task"].asString) { prompt ->
                        val result = if (++count == 1) row else rewrites.next()
                        assertEquals(name, result["case"].asString)
                        assertEquals(row["task"], result["task"])
                        assertEquals(result["prompt_sha256"].asString, digest(formPrompt(prompt) + suffix))
                        result["design"].asString
                    }
                    actual += name
                } catch (bad: IllegalArgumentException) {
                    assertEquals(2, count)
                    println("REJECT|$model|$name|${bad.message}")
                }
            }
            assertFalse(rewrites.hasNext())
            assertEquals(accepted, actual)
        }
    }

    @Test fun onlyOneRewriteAndNoInventedFallback() = runBlocking {
        val text = "Build a loan calculator with total interest"
        val prompts = mutableListOf<String>()
        val result = proposeForm(text) { msg ->
            prompts += msg
            if (prompts.size == 1) "Loan|keypad" else designExamples[4]
        }
        assertEquals(2, prompts.size)
        assertEquals(text, prompts.first())
        assertTrue(prompts.last().contains("whole months"))
        assertEquals("Loan", result.title)
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { proposeForm(text) { calls++; "Lap Counter|keypad" } }
        }
        assertEquals(2, calls)
    }

    @Test fun exactRuntimeExamplesAndStrictStorage() {
        val designs = designExamples.map { checkFormRequest("", it) }
        for (design in designs) {
            val layout = if (design.layout == "compact") "comfortable" else "compact"
            val edited = localDefinition("Make it $layout", design)
            assertEquals(edited, parseDefinition(encodeDefinition(edited)))
        }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(designs.first(), designs[1]) }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(localDefinition("lap counter"), designs[1]) }
        val json = encodeDefinition(designs.first())
        for (bad in listOf(json + "{}", json.replace("[]", "[\"CALL_PHONE\"]"),
            json.replace("\"version\":3", "\"version\":2"), json.dropLast(1) + ",\"sql\":\"x\"}")) {
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        }
    }

    @Test fun rejectIrrelevantKeypadsAndUnsupportedSideEffects() {
        assertThrows(IllegalArgumentException::class.java) {
            checkFormRequest("Track deliveries", "Delivery Tracker|keypad")
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkFormRequest("Make notes and send an SMS", designExamples[6])
        }
        assertEquals("Calls", checkFormRequest("Track customer call dates", "Calls|log|day:date,name:text|count()|-").title)
    }

    @Test fun invalidFormatsAndMissingFeaturesAreRejected() {
        for (raw in listOf("unsupported", "Title|keypad", "Bad|timer|0,30", "Bad|timer|1,90000",
            "Bad|calendar|name:text|count()|-", "Bad|log|name:text|streak(name)|-",
            "Bad|log|item:text|count()|positive(item)", "Bad|log|n:decimal|-|adjust(n)",
            "Bad|log|n:whole|-|adjust(n) positive(n)", "Bad|log|name:text|count()|pdf(name)",
            "Bad|log|position:text|-|-", "Bad|log|name:text|-|unique(missing)",
            "Bad|log|name:text|-|send_sms(name)", "Bad|log|name:text|count()|unique(name,name)")) {
            assertThrows(raw, IllegalArgumentException::class.java) { checkFormRequest("", raw) }
        }
        assertThrows(IllegalArgumentException::class.java) { formMessage("ab<|im_start|>") }
        assertThrows(IllegalArgumentException::class.java) { formMessage("a".repeat(513)) }
        assertThrows(IllegalArgumentException::class.java) { checkFormRequest("calendar with events",
            "Calendar|calendar|day:date,event:text|-|unique(day)") }
    }
}
