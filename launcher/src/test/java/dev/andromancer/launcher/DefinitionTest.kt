package dev.andromancer.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DefinitionTest {
    private val counter = Definition("counter", "Lap Counter", "comfortable", listOf("increment"))
    private val undo = counter.copy(actions = listOf("increment", "undo"))
    private val list = Definition("list", "Shopping List", "comfortable", listOf("append"))
    private val json = """{"version":1,"kind":"counter","title":"Lap Counter","layout":"comfortable","actions":["increment"],"permissions":[]}"""

    private fun rejects(block: () -> Unit): IllegalArgumentException =
        assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun localCounterKeepsItsValueThroughEditAndRestore() {
        val original = localDefinition("Make me a counter for laps at the pool.")
        assertEquals(counter, original)
        val one = applyAction(original, AppData(), "increment")
        val two = applyAction(original, one, "increment")
        assertEquals(AppData(count = 2), two)
        val edited = localDefinition("Add a button to undo the last lap.", original)
        assertEquals(undo, edited)
        assertEquals(two, validateData(edited, two))
        val afterUndo = applyAction(edited, two, "undo")
        assertEquals(AppData(count = 1), afterUndo)
        val restored = validateDefinition(parseDefinition(encodeDefinition(original)), edited)
        assertEquals(afterUndo, validateData(restored, afterUndo))
        rejects { applyAction(restored, afterUndo, "undo") }
        assertEquals(AppData(), applyAction(undo, AppData(), "undo"))
    }

    @Test fun layoutChangesKeepListItemsAsData() {
        val shopping = localDefinition("Make a shopping list")
        assertEquals(list, shopping)
        val milk = applyAction(shopping, AppData(), "append", "  Milk ")
        val items = applyAction(shopping, milk, "append", "Add undo")
        assertEquals(listOf("Milk", "Add undo"), items.items)
        assertEquals(listOf("Milk"), milk.items)
        val compact = localDefinition("Make it compact!", shopping)
        assertEquals(list.copy(layout = "compact"), compact)
        assertEquals(items, validateData(compact, items))
        val third = applyAction(compact, items, "append", "Tea")
        val restored = validateDefinition(shopping, compact)
        assertEquals(listOf("Milk", "Add undo", "Tea"), validateData(restored, third).items)
        assertFalse(encodeDefinition(compact).contains("Milk"))
    }

    @Test fun requestedMigrationIsRejectedInEitherDirection() {
        for ((from, to) in listOf(list to counter, counter to list)) {
            val direct = rejects { validateDefinition(to, from) }
            assertTrue(direct.message.orEmpty().contains("migration"))
            for (prefix in listOf("Turn this into a ", "Convert to a ", "Make it a ", "Change this app to a ")) {
                val local = rejects { localDefinition(prefix + to.kind, from) }
                assertEquals(direct.message, local.message)
            }
        }
    }

    @Test fun localGrammarDoesNotApplyPartsOfUnsupportedRequests() {
        assertEquals(counter, localDefinition("Can you please make a lap counter?"))
        assertEquals(undo, localDefinition("Add Undo", counter))
        assertEquals(undo, localDefinition("Add an undo button", counter))
        assertEquals("compact", localDefinition("Switch to compact layout", list).layout)
        for (input in listOf("", "x".repeat(513), "Make a list and send SMS", "Do not make a counter")) {
            rejects { localDefinition(input) }
        }
        rejects { localDefinition("Add undo and read contacts", counter) }
        rejects { localDefinition("Add undo", list) }
        rejects { localDefinition("Make it compact and delete old entries", list) }
    }

    @Test fun roundTripAndCanonicalEncoding() {
        assertEquals(json, encodeDefinition(counter))
        assertEquals(counter, parseDefinition(" \n$json\t"))
        for (app in listOf(counter, undo, list, list.copy(title = "A \"quoted\" list 📝"))) {
            assertEquals(app, parseDefinition(encodeDefinition(app)))
        }
    }

    @Test fun onlyStrictSingleObjectIsAccepted() {
        for (bad in listOf(
            "", "[]", "null", "{}", json + json, "/*hi*/$json", json + " trailing", json.dropLast(1),
            json.replace('"', '\''), json.replace("\"title\"", "title"), json.replace("}", ",}"),
            json.replace("1,", "1.0,"), json.replace("1,", "\"1\","),
            json.replace("1,", "2,"), json.replace("1,", "1e0,"),
            json.replace("\"Lap Counter\"", "123"), json.replace("\"Lap Counter\"", "null"),
            json.replace("Lap Counter", "Lap\nCounter"), json.replace("Lap Counter", """Bad\uD800"""),
            json.replace("[\"increment\"]", "\"increment\""), json.replace("\"increment\"", "42"),
            json.replace("[]", "null"), json.replace("[]", "{}"), json.replace("[]", "[true]"),
            json.replace("[]", "[\"contacts\"]"), json.replace("[]", "[".repeat(1500)),
            json.replace("}", ""","action":"send"}"""), json.replace("}", ""","count":7}"""),
            json.replace("}", ""","title":"Lap Counter"}"""),
            json.replace("}", ""","\u0074itle":"Lap Counter"}"""),
            json.replace("}", ""","permissions":[]}"""),
            json.replace("}", ""","permissions":["contacts"]}"""),
            json.padEnd(4097),
        )) {
            rejects { parseDefinition(bad) }
        }
        assertEquals(counter, parseDefinition(json.padEnd(4096)))
    }

    @Test fun allSixFieldsAreRequiredOnce() {
        val fields = json.removeSurrounding("{", "}").split(",")
        assertEquals(counter, parseDefinition(fields.reversed().joinToString(",", "{", "}")))
        for (field in fields) {
            rejects { parseDefinition((fields - field).joinToString(",", "{", "}")) }
            rejects { parseDefinition((fields + field).joinToString(",", "{", "}")) }
        }
    }

    @Test fun typedAndSerializedDefinitionsUseSamePolicyOnCreateEditAndRestore() {
        val invalid = listOf(
            counter.copy(kind = "script"), counter.copy(layout = "unknown"),
            counter.copy(title = " "), counter.copy(title = "x".repeat(49)),
            counter.copy(title = "x\u202ey"), counter.copy(title = "x\ny"),
            counter.copy(actions = emptyList()), counter.copy(actions = listOf("call")),
            counter.copy(actions = listOf("undo")), counter.copy(actions = listOf("append")),
            counter.copy(actions = listOf("increment", "increment")),
            counter.copy(actions = List(3) { "increment" }), list.copy(actions = listOf("increment")),
        )
        for (bad in invalid) {
            rejects { validateDefinition(bad) }
            rejects { validateDefinition(bad, if (bad.kind == "list") list else counter) }
            rejects { encodeDefinition(bad) }
            rejects { applyAction(bad, AppData(), "increment") }
        }
        for (actions in listOf("", "\"send\"", "\"increment\",\"undo\",\"send\"", "\"increment\",\"increment\"")) {
            rejects { parseDefinition(json.replace("\"increment\"", actions)) }
        }
        val longest = list.copy(title = "a".repeat(48))
        assertEquals(longest, parseDefinition(encodeDefinition(longest)))
    }

    @Test fun invalidStateAndCrossAppActionsDoNotMutateData() {
        val original = AppData(items = listOf("Tea"))
        rejects { validateData(counter, original) }
        rejects { validateData(list, original.copy(count = 1)) }
        rejects { applyAction(list, original, "increment") }
        rejects { applyAction(counter, original, "increment") }
        rejects { applyAction(counter, AppData(), "increment", "extra") }
        rejects { applyAction(counter, AppData(), "append", "Tea") }
        rejects { applyAction(counter, AppData(), "call") }
        assertEquals(AppData(items = listOf("Tea")), original)
    }

    @Test fun limitsApplyToStoredDataAndNewActions() {
        rejects { validateData(counter, AppData(-1)) }
        rejects { validateData(counter, AppData(MAX_COUNT + 1)) }
        val max = applyAction(counter, AppData(MAX_COUNT - 1), "increment")
        assertEquals(MAX_COUNT, max.count)
        rejects { applyAction(counter, max, "increment") }
        val full = applyAction(list, AppData(items = List(MAX_ITEMS - 1) { "Eggs" }),
            "append", "a".repeat(MAX_ITEM_LENGTH))
        assertEquals(MAX_ITEMS, full.items.size)
        rejects { applyAction(list, full, "append", "Tea") }
        rejects { validateData(list, AppData(items = full.items + "Tea")) }
        for (item in listOf("", " ", "x\ny", "x".repeat(MAX_ITEM_LENGTH + 1))) {
            rejects { applyAction(list, AppData(), "append", item) }
            rejects { validateData(list, AppData(items = listOf(item))) }
        }
    }
}
