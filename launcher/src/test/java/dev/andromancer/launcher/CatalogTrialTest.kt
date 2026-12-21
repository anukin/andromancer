package dev.andromancer.launcher

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CatalogTrialTest {
    private val models = listOf("droid", "qwen")
    private fun results(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/catalog/catalog-$name.jsonl"))
            .bufferedReader().useLines { lines -> lines.map { JsonParser.parseString(it).asJsonObject }.toList() }

    private fun output(model: String, message: String, row: JsonObject): String {
        val suffix = if (model == "qwen") "<think>\n\n</think>\n\n" else ""
        val hash = MessageDigest.getInstance("SHA-256").digest((formPrompt(message) + suffix).toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(row["prompt_sha256"].asString, hash)
        return row["design"].asString
    }

    // Emit only the actual model instruction, never the independent scenario checks.
    @Test fun firstAttempts() {
        for (model in models) {
            val rows = results(model)
            assertEquals(15, rows.size)
            assertEquals(15, rows.map { it["case"] }.distinct().size)
            for (row in rows) {
                val name = row["case"].asString
                val task = row["task"].asString
                val raw = output(model, formMessage(task), row)
                val feedback = try {
                    compileForm(task, raw)
                    "OK"
                } catch (bad: IllegalArgumentException) {
                    Base64.getEncoder().encodeToString(
                        correctionMessage(task, raw, bad.message ?: "Check the fields and rules.").toByteArray())
                }
                println("CATALOG|$model|$name|$feedback")
            }
        }
    }

    @Test fun replayAcceptedDesignsThroughIndependentScenarios() = runBlocking {
        for (model in models) {
            val corrections = results("$model-rewrite").iterator()
            val verified = mutableListOf<String>()
            for (first in results(model)) {
                val name = first["case"].asString
                val task = first["task"].asString
                var calls = 0
                val proposal = try {
                    proposeCheckedForm(task) { prompt ->
                        val row = if (++calls == 1) first else corrections.next()
                        assertEquals(first["task"], row["task"])
                        assertEquals(name, row["case"].asString)
                        output(model, prompt, row)
                    }
                } catch (error: IllegalArgumentException) {
                    assertEquals(2, calls)
                    println("SCORE|$model|$name|$calls|-|rejected|${error.message}")
                    continue
                }
                val stage = "SCORE|$model|$name|$calls|${proposal.changes.size}"
                try {
                    verifyScenario(name, proposal.design)
                    verified += name
                    println("$stage|passed|${formLine(proposal.design)}")
                } catch (error: IllegalArgumentException) {
                    println("$stage|failed|${error.message}")
                }
            }
            assertFalse(corrections.hasNext())
            val expected = when (model) {
                "droid" -> listOf("period", "inventory", "pomodoro", "notes", "calculator", "donations",
                    "rehearsals", "packing", "sprints")
                else -> listOf("period", "expense", "habit", "inventory", "loan", "pomodoro", "notes",
                    "calculator", "invoice", "calendar", "donations", "rehearsals", "packing", "pottery", "sprints")
            }
            assertEquals(expected, verified)
            println("VALIDATED|$model|$verified")
        }
    }
}
