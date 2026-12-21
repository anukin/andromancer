package dev.andromancer.launcher

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Optional model suite. Uses the same private, pinned files as PhoneTrials. */
class InstructionReplayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val missing = object : ContextWrapper(context) {
        override fun getFilesDir() = File(context.cacheDir, "synthetic-no-model-" + System.nanoTime())
    }

    @Test fun replayDoesNotReuseTheLastRequestAndCannotHideAMissingFile() = runBlocking {
        LocalInference.clearInstructions()
        try {
            for (model in PhoneModel.enabled) {
                val first = withTimeout(60_000) { LocalInference.design(context, model, "Make a lap counter", null) }
                assertEquals(localDefinition("Make a lap counter"), first)
                assertTrue(LocalInference.hasInstructions())
                val next = withTimeout(60_000) { LocalInference.design(context, model, "Make a shopping list", null) }
                assertEquals(localDefinition("Make a shopping list"), next)
                assertTrue(LocalInference.hasInstructions())
                val invalid = runCatching {
                    LocalInference.design(missing, model, "Make a lap counter", null)
                }.exceptionOrNull()
                assertTrue(invalid is IllegalArgumentException && invalid.message.orEmpty().startsWith("Import "))
                assertFalse(LocalInference.hasInstructions())
            }
        } finally {
            LocalInference.clearInstructions()
        }
    }

    @Test fun explicitDiscardReleasesTheNativeSequence() = runBlocking {
        val selected = PhoneModel.enabled.first()
        withTimeout(60_000) { LocalInference.design(context, selected, "Make a lap counter", null) }
        assertTrue(LocalInference.hasInstructions())
        LocalInference.clearInstructions()
        assertFalse(LocalInference.hasInstructions())
    }
}
