package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Exercise replay in both directions across differently sized contexts, with the same trusted prefix. */
class BusinessContextTrial {
    @Test fun changingTheRequestLengthRetainsOnlyTheSharedInstructions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "<|im_start|>system\nExtract the selected colour from the order. " +
            "Copy the word after Selected colour: exactly. Output one lowercase word, with no explanation.\n" +
            "Example order: Selected colour: yellow\nAnswer: yellow<|im_end|>\n<|im_start|>user\n"
        fun prompt(body: String) = "$prefix$body<|im_end|>\n<|im_start|>assistant\n"
        val grammar = "root ::= \"red\" | \"green\" | \"blue\""
        LocalInference.clearInstructions()
        try {
            val long = "A sample order for a desk. ".repeat(65) + "Selected colour: green"
            for ((words, expected) in listOf("Selected colour: red" to "red", long to "green", "Selected colour: blue" to "blue")) {
                assertEquals(prefix, trustedInstructions(prompt(words), prompt("Example")))
                val result = withTimeout(120_000L) {
                    LocalInference.complete(context, PhoneModel.QWEN3, prompt(words), grammar, prompt("Example"))
                }
                assertEquals(expected, result)
                assertTrue(LocalInference.hasInstructions())
            }
        } finally {
            LocalInference.clearInstructions()
        }
        assertFalse(LocalInference.hasInstructions())
    }
}
