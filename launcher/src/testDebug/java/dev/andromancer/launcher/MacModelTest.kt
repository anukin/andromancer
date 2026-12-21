package dev.andromancer.launcher

import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MacModelTest {
    private val counter = Definition("counter", "Practice Laps", "comfortable", listOf("increment"))
    private val shopping = Definition("list", "Shopping List", "comfortable", listOf("append"))

    private fun reply(content: String, finish: String = "stop"): String {
        val message = JSONObject().put("role", "assistant").put("content", content)
        val choice = JSONObject().put("finish_reason", finish).put("message", message)
        return JSONObject().put("choices", JSONArray().put(choice)).toString()
    }

    @Test fun serializesOnlyOneUserMessageToLoopback() {
        val input = """Open "Test" & 🎵"""
        val request = modelRequest(input)
        assertEquals("http://127.0.0.1:18081/v1/chat/completions", request.url.toString())
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        val payload = JSONObject(buffer.readUtf8())
        val messages = payload.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertFalse(messages.getJSONObject(0).getString("content").contains(input))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals(input, messages.getJSONObject(1).getString("content"))
        assertEquals(setOf("model", "temperature", "messages", "response_format", "max_tokens", "stream"),
            payload.keys().asSequence().toSet())
        assertFalse(payload.getBoolean("stream"))
        assertThrows(IllegalArgumentException::class.java) { modelRequest("x".repeat(513)) }
    }

    @Test fun acceptsOnlyAStateFreeTargetOrNull() {
        assertEquals("Tap Counter", parseModelReply(reply("""{ "app" : "Tap Counter" }""")))
        assertEquals("A/B", parseModelReply(reply("""{"app":"A\/B"}""")))
        assertNull(parseModelReply(reply("""{"app":null}""")))
    }

    @Test fun rejectsMalformedOrAmbiguousOutput() {
        val valid = """{"app":"Phone"}"""
        val malformed = listOf("Phone", """{"app":42}""", """{"app":""}""",
            """{"app":"Phone","app":"Settings"}""", """{"app":"Phone","action":"call"}""",
            """{"app":"a\u0000b"}""", """{'app':'Phone'}""", "{}",
            valid + " trailing data", valid + valid)
        for (body in malformed.map { reply(it) } + listOf(
            reply(valid, "length"), reply(valid) + " invalid", """{"choices":[]}""", "bad response"
        )) {
            assertThrows(IllegalArgumentException::class.java) { parseModelReply(body) }
        }
    }

    @Test fun generationSendsOnlyTheRequestAndPreviousDesignToLoopback() {
        val input = "Add a button to undo the last lap"
        val fields = setOf("version", "kind", "title", "layout", "actions", "permissions")
        for (base in listOf(null, counter, shopping)) {
            val request = definitionRequest(input, base)
            assertEquals("http://127.0.0.1:18081/v1/chat/completions", request.url.toString())
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val payload = JSONObject(buffer.readUtf8())
            assertEquals(setOf("model", "temperature", "messages", "response_format", "max_tokens", "stream"),
                payload.keys().asSequence().toSet())
            val messages = payload.getJSONArray("messages")
            assertEquals(2, messages.length())
            val instructions = messages.getJSONObject(0)
            assertEquals("system", instructions.getString("role"))
            assertFalse(instructions.getString("content").contains(counter.title))
            val user = messages.getJSONObject(1)
            assertEquals("user", user.getString("role"))
            val content = JSONObject(user.getString("content"))
            assertEquals(setOf("request", "previous"), content.keys().asSequence().toSet())
            assertEquals(input, content.getString("request"))
            if (base == null) assertEquals(JSONObject.NULL, content.get("previous"))
            else assertEquals(base, parseDefinition(content.getJSONObject("previous").toString()))
            val schema = payload.getJSONObject("response_format").getJSONObject("schema")
            assertFalse(schema.getBoolean("additionalProperties"))
            assertEquals(fields, schema.getJSONObject("properties").keys().asSequence().toSet())
            val required = schema.getJSONArray("required")
            assertEquals(fields, (0 until required.length()).map { required.getString(it) }.toSet())
            assertEquals(0, schema.getJSONObject("properties").getJSONObject("permissions")
                .getJSONArray("const").length())
        }
        assertThrows(IllegalArgumentException::class.java) { definitionRequest(" ", null) }
        assertThrows(IllegalArgumentException::class.java) { definitionRequest("x".repeat(513), counter) }
    }

    @Test fun trackerRequestIncludesFieldTypesAndExcludesRecords() {
        val tracker = localDefinition("Make an expense tracker")
        for (previous in listOf(null, tracker)) {
            val input = if (previous == null) "Make an expense tracker" else "Make it compact"
            val request = definitionRequest(input, previous)
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val payload = JSONObject(buffer.readUtf8())
            val properties = payload.getJSONObject("response_format").getJSONObject("schema").getJSONObject("properties")
            assertEquals(2, properties.getJSONObject("version").getInt("const"))
            val amount = properties.getJSONObject("fields").getJSONArray("const").getJSONObject(0)
            assertEquals("amount", amount.getString("name"))
            assertEquals("decimal", amount.getString("type"))
            val user = JSONObject(payload.getJSONArray("messages").getJSONObject(1).getString("content"))
            assertEquals(setOf("request", "previous"), user.keys().asSequence().toSet())
            if (previous != null) {
                val design = user.getJSONObject("previous")
                assertEquals(setOf("version", "title", "kind", "layout", "actions", "permissions", "fields"),
                    design.keys().asSequence().toSet())
                assertEquals(tracker, parseDefinition(design.toString()))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseDefinitionReply(reply(encodeDefinition(localDefinition("Make a reading log"))), tracker)
        }
    }

    @Test fun acceptsNewAndCompatibleEditedDesigns() {
        val undo = counter.copy(actions = listOf("increment", "undo"))
        val compact = shopping.copy(layout = "compact")
        for ((before, after) in listOf(null to counter, null to shopping, counter to undo, shopping to compact)) {
            assertEquals(after, parseDefinitionReply(reply(encodeDefinition(after)), before))
        }
    }

    @Test fun rejectsTruncatedInvalidOrPrivilegedDesignsOnCreateAndEdit() {
        val valid = encodeDefinition(counter)
        for (base in listOf(null, counter)) {
            for (body in listOf(
                reply(valid, "length"),
                reply(valid) + "junk",
                reply(valid + valid),
                reply("""{"app":"Clock"}"""),
                reply(JSONObject(valid).put("permissions", JSONArray().put("phone")).toString()),
                reply(JSONObject(valid).put("actions", JSONArray().put("call")).toString()),
                reply(JSONObject(valid).put("count", 50).toString()),
            )) {
                assertThrows(IllegalArgumentException::class.java) { parseDefinitionReply(body, base) }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseDefinitionReply(reply(encodeDefinition(shopping)), counter)
        }
    }
}
