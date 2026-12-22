package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class PhoneModelCatalogTest {
    @Test fun pinnedPublicFilesAreDistinctAndUseOnlyVersionedGgufPaths() {
        val models = PhoneModel.entries
        assertEquals(models.size, models.map { it.filename }.distinct().size)
        assertEquals(models.size, models.map { it.sha }.distinct().size)
        assertEquals(models.size, models.map { it.label }.distinct().size)
        assertEquals(4, models.count { it.source != null })
        assertNull(PhoneModel.QWEN3.source)
        assertEquals("qwen3-8b.gguf", PhoneModel.QWEN3.filename)
        assertNotEquals(PhoneModel.QWEN3.filename, PhoneModel.QWEN3_8B_HF.filename)
        for (model in models) {
            assertTrue(Regex("[a-z0-9.-]+\\.gguf").matches(model.filename))
            assertTrue(Regex("[a-f0-9]{64}").matches(model.sha))
            assertTrue(model.size > 0)
            assertEquals(512L * 1024 * 1024, model.importBytes - model.size)
            val file = model.source ?: continue
            assertTrue(Regex("[a-zA-Z0-9-]+/[a-zA-Z0-9.-]+").matches(file.repo))
            assertTrue(Regex("[0-9a-f]{40}").matches(file.revision))
            assertTrue(Regex("[a-zA-Z0-9.-]+Q4_K_M\\.gguf").matches(file.artifact))
            assertEquals("https://huggingface.co/${file.repo}/resolve/${file.revision}/${file.artifact}?download=true", file.url)
        }
    }

    @Test fun onlyEnabledDownloadsAreOfferedInIncreasingSizeOrder() {
        val expected = if (BuildConfig.QWEN_TRIAL)
            listOf(PhoneModel.QWEN3_1_7B, PhoneModel.QWEN3_4B, PhoneModel.DROID, PhoneModel.QWEN3_8B_HF)
        else listOf(PhoneModel.DROID)
        assertEquals(expected, PhoneModel.downloads)
        assertEquals(PhoneModel.downloads.sortedBy { it.size }, PhoneModel.downloads)
        assertFalse(PhoneModel.QWEN3 in PhoneModel.downloads)
        assertTrue(PhoneModel.DROID in PhoneModel.downloads)
    }

    @Test fun allQwenSizesUseTheExistingLocalPromptAndDroidSeniorKeepsItsOwnTemplate() {
        val message = "Make a reading log with title and date"
        val template = PhoneModel.QWEN3
        for (model in PhoneModel.entries) {
            assertEquals(model != PhoneModel.DROID, model.isQwen)
            if (model.isQwen) {
                assertEquals(template.assistantPrompt("request"), model.assistantPrompt("request"))
                assertEquals(template.customDesignPrompt(message), model.customDesignPrompt(message))
            }
        }
        assertEquals("request", PhoneModel.DROID.assistantPrompt("request"))
        assertNotEquals(PhoneModel.DROID.assistantPrompt("request"), template.assistantPrompt("request"))
    }
}
