package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class ConversationTest {
    private val design = requireNotNull(inlineList("Create a shopping list."))
    private val first = registerApp(1, 1, design)
    private val second = first.copy(id = 2)
    private val third = first.copy(id = 3, title = "Grocery List")
    private val registry = listOf(first, second, third)

    @Test fun explicitNameWinsAndAmbiguityDoesNotPickFirst() {
        val show = requireNotNull(parseCommand("What is on my shopping list?"))
        val options = resolveTargets(show, registry, third)
        assertEquals(listOf(first, second), options)
        val question = Prompt.Choose(show, options)
        assertNull(question.select("Shopping List"))
        assertNull(question.select("3"))
        assertEquals(second, question.select("2"))
        assertEquals(first, question.select(first.label()))
    }

    @Test fun implicitTargetRequiresTheSameRevision() {
        val add = requireNotNull(followUp("Add milk and eggs"))
        assertEquals(listOf(first), resolveTargets(add, registry, first))
        assertEquals(registry, resolveTargets(add, registry, null))
        assertThrows(IllegalArgumentException::class.java) {
            resolveTargets(add, listOf(first.copy(revision = 2), second), first)
        }
        assertNull(followUp("Add milk to another app"))
        assertNull(inlineList("Create a shopping list and call Joe"))
    }

    @Test fun shoppingSequenceSharesOneInMemoryTarget() {
        var app = SavedApp(1, 1, design, AppData())
        for (phrase in listOf("Add milk and eggs", "Remove milk", "What's left?")) {
            val command = requireNotNull(followUp(phrase))
            for (call in command.calls(app)) app = app.copy(data = executeAction(app, call).data)
        }
        assertEquals(listOf("eggs"), app.data.items)
    }
}
