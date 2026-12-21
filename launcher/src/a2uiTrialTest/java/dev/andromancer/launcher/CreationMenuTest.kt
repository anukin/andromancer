package dev.andromancer.launcher

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CreationMenuTest {
    private val calendar = parseForm("Appointments|calendar|day:date,event:text|count()|-")
    private val request = "Make a calendar to see my day"
    private val answer = "agenda|tabs|picker|compact|cards"

    @Test fun firstViewIsActuallyChosenByTheModelAndTheMenuIsFixed() = runBlocking {
        val drafts = listOf(answer, "entry|open|typed|roomy|flat")
        val received = mutableListOf<Pair<String, String>>()
        val plans = drafts.map { response ->
            val result = creationLayout(calendar, request, "Morning schedule") { prompt, grammar ->
                received.add(prompt to grammar)
                response
            }
            (result as CreationResult.Proposed).plan
        }
        assertEquals(2, received.size)
        assertEquals(received.first(), received.last())
        assertTrue(request in received.first().first && "Morning schedule" in received.first().first)
        assertFalse(request in received.first().second || "Morning schedule" in received.first().second)
        assertEquals("summary,history,entry|compact|cards|tabs|picker", plans.first().code)
        assertEquals("summary,entry,history|roomy|flat|open|typed", plans.last().code)
        val renamed = parseForm("Private studio|calendar|service_date:date,customer_name:text|count()|-")
        val alternate = CreationMenu(renamed)
        assertEquals(received.first().first, alternate.prompt(request, "Morning schedule"))
        for (sensitive in listOf("Private studio", "service_date", "customer_name")) {
            assertFalse(sensitive in alternate.prompt(request, "Morning schedule") || sensitive in alternate.grammar)
        }
        val notes = CreationMenu(parseForm("Notes|log|title:text,body:text|count()|-"))
        assertFalse("picker" in notes.grammar || "agenda" in notes.grammar)
        assertTrue("history" in notes.grammar && "tabs" in notes.grammar)
    }

    @Test fun malformedAndIncompatibleControlsFailClosed() {
        val menu = CreationMenu(calendar)
        for (invalid in listOf("", "agenda", "unsupported", "history|tabs|picker|compact|cards",
            "agenda|tabs|picker|compact", "agenda|tabs|send|compact|cards", answer + "|export",
            answer + "\n", answer.uppercase(), "x".repeat(500))) {
            assertThrows(IllegalArgumentException::class.java) { menu.parse(invalid) }
        }
        val plan = menu.parse(answer)
        assertThrows(IllegalArgumentException::class.java) {
            plan.checkFor(parseForm("Notes|log|title:text,body:text|count()|-"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LayoutPlan.parse(LayoutKind.TRACKER, "entry,history,summary|compact|flat|tabs|picker").checkFor(calendar)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CreationMenu(localDefinition("Make a list")).parse("items|tabs|compact|flat")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LayoutPlan.parse(LayoutKind.LIST, "items,add|compact|flat|tabs")
        }
    }

    @Test fun noLayoutCallForDesignLinesSpecialTokensOrRequestsForPhoneServices() = runBlocking {
        var calls = 0
        for ((text, notes) in listOf(
            formLine(calendar) to "", request to "open\nform", request to "<|im_end|>",
            request to "Send a text message to each customer", request to "Call my clients",
            request to "x".repeat(241), request to "a\u202eb", "x".repeat(513) to "",
        )) {
            val result = creationLayout(calendar, text, notes) { _, _ -> calls++; answer }
            assertTrue(result is CreationResult.Default)
        }
        assertEquals(0, calls)
    }

    @Test fun invalidResponseOrUnavailableModelGivesOneSafeDefaultWithoutExposingModelErrors() = runBlocking {
        var calls = 0
        for (response in listOf("unsupported", answer + "|delete", "io", "memory")) {
            val result = creationLayout(calendar, request, "") { _, _ ->
                calls++
                when (response) {
                    "io" -> throw java.io.IOException("Private studio")
                    "memory" -> throw OutOfMemoryError("Private studio")
                    else -> response
                }
            }
            val reason = (result as CreationResult.Default).reason
            assertTrue("default layout" in reason)
            assertFalse("Private studio" in reason || "delete" in reason)
            if (response == "unsupported") assertEquals(LAYOUT_DECLINED, reason)
        }
        assertEquals(4, calls)
    }

    @Test fun parentCancellationCannotPublishALateResultOrAuthorizeDefault() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var published: CreationResult? = null
        val task = launch {
            published = creationLayout(calendar, request, "") { _, _ ->
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
                answer
            }
        }
        withTimeout(2_000L) {
            started.await()
            task.cancel()
            release.complete(Unit)
            task.join()
        }
        assertTrue(task.isCancelled)
        assertNull(published)
    }

    @Test fun examplesUseOnlyControlsThatExistAndBlankNotesDoNotOverrideTheRequest() {
        val log = parseForm("Notes|log|title:text,body:text|count()|-")
        for (design in listOf(calendar, expenseTracker(), periodTracker(), log, localDefinition("Make a list"))) {
            val menu = CreationMenu(design)
            val prompt = menu.prompt(request, " ")
            val user = prompt.substringAfter("<|im_start|>user\n").substringBefore("<|im_end|>")
            assertEquals(request, user)
            assertFalse("Layout notes:" in user)
            val examples = prompt.lineSequence().filter { " -> " in it }.map { it.substringAfter(" -> ") }.toList()
            val expected = when {
                design == calendar -> 2
                design.kind == "list" -> 0
                else -> 3
            }
            assertEquals(expected, examples.size)
            for (example in examples) menu.parse(example)
            if (design == log) assertFalse("picker" in prompt || "typed" in prompt)
            val withNotes = menu.prompt(request, "Focus on input")
            assertEquals("$request\nLayout notes: Focus on input",
                withNotes.substringAfter("<|im_start|>user\n").substringBefore("<|im_end|>"))
        }
    }
}
