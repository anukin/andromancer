package dev.andromancer.launcher

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BuiltinCreationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val missing = object : ContextWrapper(context) {
        override fun getFilesDir() = File(context.cacheDir, "synthetic-missing-" + System.nanoTime())
    }

    private fun checkRequest(text: String) {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, missing)
                coroutineContext.job.children.toList().joinAll()
                work.phone = PhoneModel.DROID
                work.create(text, false)
                coroutineContext.job.children.toList().joinAll()
                assertEquals("A complete local design must reach review without an inference call. ${work.error}",
                    Page.Preview, work.page)
                assertEquals(localDefinition(text), work.proposal)
                assertNull(work.error)
                assertTrue(db.all().isEmpty())
            }
        }
    }

    @Test fun namedListDoesNotWaitForASecondDesign() = checkRequest("Make a packing list")
    @Test fun counterDoesNotWaitForASecondDesign() = checkRequest("Make a lap counter")
}
