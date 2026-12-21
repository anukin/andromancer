package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class InstructionCacheTest {
    private val selected = PhoneModel.QWEN3
    private val stamp = ModelFileIdentity(4, 9, selected.size, 123, 456, 789, 321)
    private val loaded = InstructionLease(selected, stamp, 37, 8, 1_000)

    @Test fun reuseExpiresPreciselyAndCannotSurviveAClockReversal() {
        assertTrue(loaded.reusable(selected, stamp, 8, 1_000))
        assertTrue(loaded.reusable(selected, stamp, 8, 60_999))
        assertFalse(loaded.reusable(selected, stamp, 8, 61_000))
        assertFalse(loaded.reusable(selected, stamp, 8, 999))
    }

    @Test fun eachFileIdentityComponentAndEveryReleaseSignalInvalidateTheLease() {
        assertTrue(loaded.reusable(selected, stamp.copy(), 8, 1_234))
        assertFalse(loaded.reusable(selected, stamp, 9, 1_234))
        assertFalse(loaded.reusable(PhoneModel.DROID, stamp, 8, 1_234))
        for (change in listOf(stamp.copy(device = 5), stamp.copy(inode = 10),
            stamp.copy(length = stamp.length - 1), stamp.copy(changedSeconds = 124),
            stamp.copy(changedNanos = 457), stamp.copy(modifiedNanos = 322), stamp.copy(modifiedSeconds = 790))) {
            assertFalse(loaded.reusable(selected, change, 8, 1_234))
        }
    }

    @Test fun aStaticReferenceNeverAdoptsTheRequestOrPreviousDesign() {
        val fromHost = designPrompt("Example", null)
        val previous = localDefinition("Make a packing list")
        val prompt = designPrompt("Make it compact", previous)
        val template = trustedInstructions(prompt, fromHost)
        assertTrue(template.startsWith("<|im_start|>system"))
        assertTrue(template.endsWith("<|im_start|>user\n"))
        assertTrue(template.contains("Use the short app name"))
        assertFalse(template.contains("Example<|im_end|>"))
        assertFalse(template.contains("Packing List"))
        assertFalse(template.contains("Make it compact"))
        assertEquals("", trustedInstructions("different" + prompt, fromHost))
        assertEquals("", trustedInstructions(prompt, ""))
        assertEquals("", trustedInstructions(prompt, "text without roles"))
    }

    @Test fun questionsAndDesignsCannotReuseEachOthersSystemSequence() {
        val question = questionPrompt("How many entries today?")
        val report = reportPrompt("Who generated the most revenue?")
        val sample = questionPrompt("Total fees last week?")
        val template = trustedInstructions(question, sample)
        assertTrue(template.contains("Classify an offline record question"))
        assertFalse(template.contains("Total fees last week?"))
        assertFalse(template.contains("How many entries today?"))
        assertEquals("", trustedInstructions(question, report))
        assertEquals("", trustedInstructions(report, question))
        assertEquals("", trustedInstructions(report, designPrompt("Example", null)))
    }

    @Test fun onlyFormInstructionsAreReusableEvenOnARevisedDesign() {
        for (model in PhoneModel.entries) {
            val secret = "Private Shop"
            val first = model.customDesignPrompt("Make a timer for " + secret)
            val second = model.customDesignPrompt("Make a different timer for " + secret)
            val reference = formPrompt("", if (model == PhoneModel.DROID) PHONE_FORM_INSTRUCTIONS
                else phoneCatalogInstructions("Make a timer for " + secret))
            val fixed = trustedInstructions(first, reference)
            assertTrue(fixed.endsWith("<|im_start|>user\n"))
            assertFalse(fixed.contains(secret))
            assertEquals(fixed, trustedInstructions(second, reference))
        }
    }
}
