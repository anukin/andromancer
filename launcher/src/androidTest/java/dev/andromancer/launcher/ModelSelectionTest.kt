package dev.andromancer.launcher

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ModelSelectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("selection-${System.nanoTime()}", Context.MODE_PRIVATE)

    @Test fun onlyTheExplicitChoiceSurvivesAReopenAndOptOutClearsIt() {
        val selection = ModelSelection(prefs)
        assertNull(selection.restore { true })
        for (model in PhoneModel.enabled) {
            selection.choose(model)
            assertEquals(mapOf("choice" to model.name), prefs.all)
            assertEquals(model, ModelSelection(prefs).restore { it == model })
            assertNull(selection.restore { it != model })
        }
        selection.choose(null)
        assertTrue(prefs.all.isEmpty())
        assertNull(ModelSelection(prefs).restore { true })
    }

    @Test fun missingOrTruncatedFileAndUnsupportedModesReturnToBuiltInRules() {
        val folder = File(context.cacheDir, "selection-${System.nanoTime()}")
        val testContext = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val selection = ModelSelection(prefs)
        selection.choose(PhoneModel.DROID)
        assertNull(selection.restore(testContext))
        assertTrue(folder.mkdir())
        PhoneModel.DROID.file(testContext).writeText("truncated")
        assertNull(selection.restore(testContext))
        for (name in listOf("MAC", "retired") + (PhoneModel.entries - PhoneModel.enabled.toSet()).map { it.name }) {
            prefs.edit().putString("choice", name).apply()
            assertNull(selection.restore { error("Unknown selection must not touch a model") })
        }
        prefs.edit().putInt("choice", 11).apply()
        assertNull(selection.restore { true })
    }
}
