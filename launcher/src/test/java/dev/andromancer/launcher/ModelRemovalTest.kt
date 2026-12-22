package dev.andromancer.launcher

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelRemovalTest {
    @get:Rule val folder = TemporaryFolder()
    private val model = PhoneModel.DROID
    private val installed get() = File(folder.root, model.filename)
    private val partial get() = installed.modelPart()
    private fun capture(part: Boolean) = requireNotNull(ModelRemoval.capture(folder.root, model, part))

    @Test fun discardingOnlyThePartialPreservesInstalledModelsAndRecords() = runBlocking {
        installed.writeText("verified")
        partial.writeText("in progress")
        val other = File(folder.root, PhoneModel.QWEN3.filename).apply { writeText("other") }
        val records = File(folder.root, "records.db").apply { writeText("sample rows") }
        val request = capture(true)
        assertTrue(request.partial)
        assertEquals("in progress", partial.readText())
        LocalInference.remove(request)
        assertFalse(partial.exists())
        assertNull(ModelRemoval.capture(folder.root, model, true))
        assertEquals("verified", installed.readText())
        assertEquals("other", other.readText())
        assertEquals("sample rows", records.readText())
    }

    @Test fun removingTheInstalledCopyLeavesAPartialOtherModelsAndRecords() = runBlocking {
        installed.writeText("installed")
        partial.writeText("partial")
        val other = File(folder.root, PhoneModel.QWEN3_8B_HF.filename).apply { writeText("other") }
        val records = File(folder.root, "records.db").apply { writeText("sample rows") }
        val request = capture(false)
        assertFalse(request.partial)
        assertEquals("installed", installed.readText())
        LocalInference.remove(request)
        assertFalse(installed.exists())
        assertNull(ModelRemoval.capture(folder.root, model, false))
        assertEquals("partial", partial.readText())
        assertEquals("other", other.readText())
        assertEquals("sample rows", records.readText())
    }

    @Test fun staleConfirmationCannotRemoveAChangedFileOrADirectory() = runBlocking {
        partial.writeText("first")
        val request = capture(true)
        partial.appendText(" continued")
        assertTrue(runCatching { LocalInference.remove(request) }.exceptionOrNull() is DownloadProblem)
        assertEquals("first continued", partial.readText())
        assertTrue(installed.mkdir())
        assertNull(ModelRemoval.capture(folder.root, model, false))
        assertTrue(installed.isDirectory)
    }

    @Test fun linksCannotRedirectRemovalToAnotherFile() = runBlocking {
        val records = File(folder.root, "records.db").apply { writeText("keep") }
        Files.createSymbolicLink(partial.toPath(), records.toPath())
        val request = ModelRemoval.capture(folder.root, model, true)
        if (request != null) {
            assertTrue(runCatching { LocalInference.remove(request) }.exceptionOrNull() is DownloadProblem)
        }
        assertTrue(Files.isSymbolicLink(partial.toPath()))
        assertEquals("keep", records.readText())
    }

    @Test fun transferInProgressPreventsRemovalUntilWriterExits() = runBlocking {
        partial.writeText("keep")
        changeModelFiles {
            val failure = runCatching { LocalInference.remove(capture(true)) }.exceptionOrNull()
            assertTrue(failure is DownloadProblem)
            assertEquals("keep", partial.readText())
        }
        LocalInference.remove(capture(true))
        assertFalse(partial.exists())
    }
}
