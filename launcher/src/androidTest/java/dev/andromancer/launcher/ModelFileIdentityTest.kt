package dev.andromancer.launcher

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ModelFileIdentityTest {
    @Test fun descriptorCannotBePairedWithADifferentFileOfTheSameLength() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val original = File.createTempFile("model-a-", ".fixture", dir).apply { writeText("test") }
        val other = File.createTempFile("model-b-", ".fixture", dir).apply { writeText("same") }
        ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val first = descriptor.identity(original)
            assertEquals(first, descriptor.identity(original))
            assertEquals(4L, first.length)
            assertThrows(IllegalArgumentException::class.java) { descriptor.identity(other) }
            original.appendText("!")
            assertNotEquals(first, descriptor.identity(original))
        }
    }
}
