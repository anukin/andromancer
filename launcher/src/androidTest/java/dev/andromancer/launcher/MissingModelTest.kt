package dev.andromancer.launcher

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MissingModelTest {
    @Test fun missingModelLeavesSavedAppsUsable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val empty = object : ContextWrapper(context) {
            override fun getFilesDir() = File(context.cacheDir, "absent-model-test")
        }
        AppStore(context, null).use { db ->
            val app = db.create(localDefinition("counter"))
            val error = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { LocalInference.design(empty, PhoneModel.DROID, "Make a counter", null) }
            }
            assertTrue(error.message.orEmpty().contains("Import"))
            assertEquals(1, db.act(app.id, 1, "increment").data.count)
        }
    }
}
