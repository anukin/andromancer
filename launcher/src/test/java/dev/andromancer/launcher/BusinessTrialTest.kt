package dev.andromancer.launcher

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Prompt creation and replay share the same paths for all comparison arms. */
private class BusinessRun(
    private val suite: String,
    private val tasks: Map<String, String>,
    private val build: (String, String) -> String,
) {
    private fun prompt(name: String, message: String) = PhoneModel.QWEN3.assistantPrompt(build(name, message))

    private fun emit(stage: String, name: String, message: String?) {
        val data = message?.let { Base64.getEncoder().encodeToString(prompt(name, it).toByteArray()) } ?: "OK"
        println("BUSINESS|$suite-$stage|$name|$data")
    }

    fun firstPrompts() {
        for ((name, request) in tasks) emit("first", name, formMessage(request))
    }

    private fun answers(stage: String): List<JsonObject> =
        requireNotNull(javaClass.getResourceAsStream("/reliability/$suite-$stage.jsonl"))
            .bufferedReader().useLines { lines -> lines.map { JsonParser.parseString(it).asJsonObject }.toList() }

    private fun answer(name: String, message: String, row: JsonObject): String? {
        val hash = MessageDigest.getInstance("SHA-256").digest(prompt(name, message).toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(name, row["case"].asString)
        assertEquals(hash, row["prompt_sha256"].asString)
        assertTrue(row["ms"].asLong >= 0)
        assertTrue(row.has("design") xor row.has("error"))
        return row.get("design")?.asString
    }

    fun revisionPrompts() {
        val first = answers("first")
        assertEquals(tasks.keys.toList(), first.map { it["case"].asString })
        for (row in first) {
            val name = row["case"].asString
            val task = tasks.getValue(name)
            val design = answer(name, formMessage(task), row)
            val feedback = if (design == null) null else try {
                compileForm(task, design)
                null
            } catch (bad: IllegalArgumentException) {
                correctionMessage(task, design, bad.message ?: "Check the fields and rules.")
            }
            emit("revision", name, feedback)
        }
    }

    private class GenerationFailed : RuntimeException()

    fun replay() = runBlocking {
        val revisions = answers("revision").iterator()
        val passed = mutableListOf<String>()
        val first = answers("first")
        assertEquals(tasks.keys.toList(), first.map { it["case"].asString })
        for (row in first) {
            val name = row["case"].asString
            var calls = 0
            val proposal = try {
                proposeCheckedForm(tasks.getValue(name)) { message ->
                    val result = if (++calls == 1) row else revisions.next()
                    answer(name, message, result) ?: throw GenerationFailed()
                }
            } catch (_: GenerationFailed) {
                println("SCORE|$suite|$name|$calls|-|error|Generation failed")
                continue
            } catch (bad: IllegalArgumentException) {
                assertEquals(2, calls)
                println("SCORE|$suite|$name|$calls|-|rejected|${bad.message}")
                continue
            }
            val stage = "SCORE|$suite|$name|$calls|${proposal.changes.size}"
            try {
                if (name in businessRequests()) verifyBusinessScenario(name, proposal.design)
                else verifyScenario(name, proposal.design)
                println("$stage|passed|${formLine(proposal.design)}")
                passed += name
            } catch (bad: IllegalArgumentException) {
                println("$stage|failed|${bad.message}")
            }
        }
        assertFalse(revisions.hasNext())
        passed.toList()
    }
}

class BusinessTrialTest {
    private val model = PhoneModel.QWEN3
    private val tasks = businessRequests() - "sms"
    private fun historical(suite: String, version: String): BusinessRun {
        val original = requireNotNull(javaClass.getResourceAsStream("/reliability/references-$version.json"))
            .bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        return BusinessRun(suite, tasks) { name, message ->
            val key = original["tasks"].asJsonObject[name].asString
            formPrompt(message, original["instructions"].asJsonObject[key].asString)
        }
    }
    private val short = historical("business", "v1")
    private val mobile = historical("mobile", "v2")
    private val full = BusinessRun("full", tasks) { _, message -> formPrompt(message) }
    private val focused = BusinessRun("focused", tasks) { _, message -> model.customDesignPrompt(message) }
    private val unseen = BusinessRun("held-out", businessRequests("held-out")) { _, message ->
        model.customDesignPrompt(message)
    }

    @Test fun firstPrompts() {
        assertEquals(6, tasks.size)
        short.firstPrompts()
        full.firstPrompts()
        mobile.firstPrompts()
        focused.firstPrompts()
        assertEquals(10, businessRequests("held-out").size)
        unseen.firstPrompts()
    }

    @Test fun revisionPrompts() {
        short.revisionPrompts()
        full.revisionPrompts()
        mobile.revisionPrompts()
        focused.revisionPrompts()
        unseen.revisionPrompts()
    }

    @Test fun replay() = assertEquals(listOf("kiln"), short.replay())

    @Test fun fullCatalog() = assertEquals(listOf("receipts", "hardware", "deliveries", "kiln"), full.replay())

    @Test fun sharedExamples() = assertEquals(listOf("hardware", "deliveries", "kiln"), mobile.replay())

    @Test fun focusedExamples() = assertEquals(tasks.keys.toList(), focused.replay())

    @Test fun unseenWording() {
        assertEquals(listOf("lessons", "receipts", "printshop", "hardware", "kiln", "packing", "rehearsals"),
            unseen.replay())
    }

    @Test fun referencesKeepTheUserRequestIntactAndIgnoreTheRejectedDraft() {
        val inputs = mapOf(
            "Create private PDF invoices for my clients" to INVOICE_INSTRUCTIONS,
            "Record the total payments by member" to PAYMENT_INSTRUCTIONS,
            "Keep a calendar of staff shifts by day" to RECORD_INSTRUCTIONS,
            "Make a stock ledger" to RECORD_INSTRUCTIONS,
            "An alternating 20 minute and 5 minute timer" to INTERVAL_INSTRUCTIONS,
        )
        for ((request, reference) in inputs) {
            assertTrue(reference.length < FORM_INSTRUCTIONS.length)
            val revision = correctionMessage(request, "Loan|log|day:date|forecast(day)|-", "Include a calendar.")
            for (message in listOf(formMessage(request), revision)) {
                assertEquals(formPrompt(message, reference), model.customDesignPrompt(message))
                assertEquals(formPrompt(message, PHONE_FORM_INSTRUCTIONS), PhoneModel.DROID.customDesignPrompt(message))
            }
        }
        for (request in listOf("Estimate the next invoice date", "An inventory with a PDF invoice",
            "A 20 minute timer and a monthly calendar", "Compute interest and total fees",
            "Record total payments by client with a remaining budget")) {
            assertEquals(formPrompt(request), model.customDesignPrompt(request))
        }
    }
}
