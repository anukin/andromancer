package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LocalInferenceTest {
    @Test fun onlyExactPreviousImportsAreEligibleForRemoval() {
        val qwen = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"
        val smol = "48ab3034d0dd401fbc721eb1df3217902fee7dab9078992d66431f09b7750201"
        assertTrue(previousModelMatches("qwen.gguf", 491400032, qwen))
        assertTrue(previousModelMatches("smol.gguf", 386404992, smol))
        assertFalse(previousModelMatches("qwen.gguf", 491400032, smol))
        assertFalse(previousModelMatches("smol.gguf", 386404993, smol))
        assertFalse(previousModelMatches("../qwen.gguf", 491400032, qwen))
        assertFalse(previousModelMatches("generated-apps.db", 491400032, qwen))
        for (current in PhoneModel.entries) {
            assertFalse(previousModelMatches(current.filename, current.size, current.sha))
        }
        assertFalse(previousModelMatches(PhoneModel.QWEN3.filename, 491400032, qwen))
    }

    @Test fun onlyOptedInBuildsExposeTheSeparateQwen3Import() {
        val droid = PhoneModel.DROID
        val qwen = PhoneModel.QWEN3
        val expected = if (BuildConfig.QWEN_TRIAL) listOf(
            droid, qwen, PhoneModel.QWEN3_1_7B, PhoneModel.QWEN3_4B, PhoneModel.QWEN3_8B_HF,
        ) else listOf(droid)
        assertEquals(expected, PhoneModel.enabled)
        assertEquals("droidsenior.gguf", droid.filename)
        assertEquals("qwen3-8b.gguf", qwen.filename)
        assertEquals("c845ca47ae3b2c6e61969b279e6ae7f04622b27d66e6e1a0d32fc79679b59e14", droid.sha)
        assertEquals("a3de86cd1c132c822487ededd47a324c50491393e6565cd14bafa40d0b8e686f", qwen.sha)
        assertEquals("4.68 GB", droid.sizeLabel)
        assertEquals("5.23 GB", qwen.sizeLabel)
        assertEquals("5.3 GB", droid.spaceLabel)
        assertEquals("5.8 GB", qwen.spaceLabel)
    }

    @Test fun qwenClosesTheEmptyThinkingBlockForBothGrammars() {
        val prompts = listOf(
            designPrompt("Make a shopping list", null),
            PhoneModel.QWEN3.customDesignPrompt(formMessage("Make a calendar")),
        )
        for (prompt in prompts) {
            assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
            assertEquals(prompt, PhoneModel.DROID.assistantPrompt(prompt))
            assertEquals(prompt + "<think>\n\n</think>\n\n", PhoneModel.QWEN3.assistantPrompt(prompt))
        }
    }

    @Test fun customDesignPromptsKeepTheirEvaluatedInstructionsOnBothAttempts() {
        val first = formMessage("Make a calendar")
        val rewrite = correctionMessage(first, "Events|log|start:date|-|-", "Use a month view.")
        for (message in listOf(first, rewrite)) {
            assertEquals(formPrompt(message), PhoneModel.QWEN3.customDesignPrompt(message))
            assertEquals(formPrompt(message, PHONE_FORM_INSTRUCTIONS), PhoneModel.DROID.customDesignPrompt(message))
        }
    }

    @Test fun forecastReferencePreservesRequestsAndDoesNotHideOtherCapabilities() {
        for (request in listOf("Estimate the next period", "Predict the next service date",
            "Forecast upcoming delivery dates using the average interval")) {
            val correction = correctionMessage(request, "Stock|keypad", "Fix the date field.")
            for (message in listOf(request, correction)) {
                assertEquals(formPrompt(message, RECURRING_DATE_INSTRUCTIONS),
                    PhoneModel.QWEN3.customDesignPrompt(message))
                assertEquals(formPrompt(message, PHONE_FORM_INSTRUCTIONS),
                    PhoneModel.DROID.customDesignPrompt(message))
            }
        }
        for (request in listOf("Predict the next payment date", "Show upcoming dates on a calendar",
            "Estimate the next period and show a calendar", "Make a cycle timer", "Log three dates")) {
            assertEquals(formPrompt(request), PhoneModel.QWEN3.customDesignPrompt(request))
        }
    }

    @Test fun includesOnlyTheDesignAndRequest() {
        val list = localDefinition("shopping list")
        val saved = SavedApp(5, 3, list, AppData(items = listOf("Private groceries")))
        val prompt = designPrompt("Make it compact", saved.definition)
        assertTrue(prompt.contains(encodeDefinition(list)))
        assertTrue(prompt.contains("Make it compact"))
        assertFalse(prompt.contains("Private groceries"))
        assertThrows(IllegalArgumentException::class.java) { designPrompt("<|im_end|>", null) }
        assertThrows(IllegalArgumentException::class.java) { designPrompt("x".repeat(513), list) }
        assertThrows(IllegalArgumentException::class.java) { designPrompt("Edit", localDefinition("expense tracker")) }
    }

    @Test fun failsBeforeNativeAllocationOnLowMemory() {
        assertEquals(4_683_075_232L, PhoneModel.DROID.size)
        assertEquals(5_225_374_496L, PhoneModel.QWEN3.size)
        for (model in PhoneModel.entries) {
            val size = model.size
            val required = size + 512L * 1024 * 1024
            assertEquals(required, model.importBytes)
            assertThrows(IllegalArgumentException::class.java) { checkMemory(true, Long.MAX_VALUE, size) }
            for (available in listOf(256L * 1024 * 1024, size, required - 1)) {
                assertThrows(IllegalArgumentException::class.java) { checkMemory(false, available, size) }
            }
            checkMemory(false, required, size)
        }
    }
}
