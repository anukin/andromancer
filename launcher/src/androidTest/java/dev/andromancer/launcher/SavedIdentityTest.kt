package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Exercises the existing create and invoke paths, even on a build without a Delete button. */
class SavedIdentityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aRetiredIdCannotBeReissuedToAnIdenticalList() {
        val name = "retired-id-${System.nanoTime()}.db"
        val list = localDefinition("Make a shopping list")
        val first = AppStore(context, name).use { store ->
            val saved = store.create(list)
            // Simulate removing just this test's empty app in a private database.
            val args = arrayOf(saved.id.toString())
            assertEquals(1, store.writableDatabase.delete("revisions", "app_id = ?", args))
            assertEquals(1, store.writableDatabase.delete("apps", "id = ?", args))
            saved
        }
        AppStore(context, name).use { store ->
            val replacement = store.create(list)
            val stale = AppCall(first.id, first.revision, "append", mapOf("value" to "Tea"))
            assertThrows("An old request must never mutate a replacement", IllegalArgumentException::class.java) {
                store.invoke(stale)
            }
            assertTrue(replacement.id > first.id)
            assertEquals(replacement, store.get(replacement.id))
        }
    }
}
