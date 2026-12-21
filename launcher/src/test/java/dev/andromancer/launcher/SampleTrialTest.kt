package dev.andromancer.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleTrialTest {
    @Test fun usesFixedPromptsAndReportsMissesWithoutEchoingDesigns() = runBlocking {
        val counter = localDefinition("lap counter")
        val events = mutableListOf<Any>()
        val outcome = sampleTrial(generate = { prompt, previous ->
            events += prompt to previous
            when (prompt) {
                "Make a lap counter" -> counter.copy(title = "Unexpected title")
                "Add a button to undo the last lap" -> checkNotNull(previous)
                "Make a shopping list" -> localDefinition("shopping list")
                else -> error("Unexpected sample prompt")
            }
        }, onStatus = { events += it })

        assertEquals(listOf(
            "Running Lap counter…", "Make a lap counter" to null,
            "Running Undo last lap…", "Add a button to undo the last lap" to counter,
            "Running Shopping list…", "Make a shopping list" to null,
        ), events)
        val lines = outcome.lines()
        assertEquals(4, lines.size)
        assertTrue(lines[0].matches(Regex("Lap counter · Miss · [0-9]+ ms")))
        assertTrue(lines[1].matches(Regex("Undo last lap · Miss · [0-9]+ ms")))
        assertTrue(lines[2].matches(Regex("Shopping list · Pass · [0-9]+ ms")))
        assertEquals("Trial complete · 1/3", lines[3])
    }

    @Test fun acceptsAllThreeExpectedDesigns() = runBlocking {
        val outcome = sampleTrial(generate = { prompt, previous -> localDefinition(prompt, previous) }, onStatus = {})
        assertEquals("Trial complete · 3/3", outcome.lines().last())
    }

    @Test fun propagatesCancellationAndStopsBeforeTheNextCase() {
        val cancellation = CancellationException("Trial cancelled")
        val statuses = mutableListOf<String>()
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                sampleTrial(generate = { _, _ -> throw cancellation }, onStatus = { statuses += it })
            }
        }
        assertEquals(cancellation.message, thrown.message)
        assertEquals(listOf("Running Lap counter…"), statuses)
    }
}
