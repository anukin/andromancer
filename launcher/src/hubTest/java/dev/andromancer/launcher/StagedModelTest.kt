package dev.andromancer.launcher

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StagedModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val good = ByteArray(710_000) { (it % 239).toByte() }
    private val previous = "installed and working"
    private val sha = MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) }
    private val destination: File get() = File(folder.root, "model.gguf")
    private fun staging() = StagedModel(destination.apply { writeText(previous) }, "Sample", good.size.toLong(), sha, 32)

    @Test fun segmentBoundariesAdvanceOnceAndTheShortTailDoesNotTruncateEarlierData() = runBlocking {
        val segment = 200_000
        destination.writeText(previous)
        val staged = StagedModel(destination, "Sample", good.size.toLong(), sha, 32, segment.toLong())
        val starts = mutableListOf<Long>()
        val progress = mutableListOf<ModelProgress>()
        val failure = runCatching {
            staged.fetch(false, 800_000, progress::add) { start, accept ->
                starts += start
                val sent = if (start == 200_000L) 19 else segment
                accept(good.inputStream(start.toInt(), sent))
            }
        }.exceptionOrNull()
        assertTrue(failure is DownloadProblem)
        assertEquals(listOf(0L, 200_000L), starts)
        assertEquals(200_019L, staged.partial.length())
        assertEquals(previous, destination.readText())
        staged.fetch(false, 610_000, progress::add) { start, accept ->
            starts += start
            accept(good.inputStream(start.toInt(), minOf(segment, good.size - start.toInt())))
            assertEquals(previous, destination.readText())
        }
        assertEquals(listOf(0L, 200_000L, 200_019L, 400_019L, 600_019L), starts)
        val percentages = progress.filterNot { it.verifying }.map { it.percent }
        assertEquals(percentages.sorted(), percentages)
        assertEquals(ModelProgress(100, true), progress.last())
        assertArrayEquals(good, destination.readBytes())
        assertFalse(staged.partial.exists())
    }

    @Test fun segmentOverflowNeverAppendsOutsideTheAgreedRange() = runBlocking {
        destination.writeText(previous)
        val staged = StagedModel(destination, "Sample", good.size.toLong(), sha, 32, 100)
        val failure = runCatching {
            staged.fetch(false, 800_000, {}) { _, accept -> accept(good.inputStream(0, 101)) }
        }.exceptionOrNull()
        assertTrue(failure is DownloadProblem)
        assertEquals(0L, staged.partial.length())
        assertEquals(previous, destination.readText())
    }

    @Test fun resumesAnInterruptedTransferAndChecksEveryByteBeforeActivation() = runBlocking {
        val staged = staging()
        val progress = mutableListOf<ModelProgress>()
        val failure = runCatching {
            staged.fetch(false, 800_000, progress::add) { offset, accept ->
                assertEquals(0L, offset)
                accept(good.copyOf(300_000).inputStream())
                throw IOException()
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(previous, destination.readText())
        assertEquals(300_000L, staged.partial.length())
        staged.fetch(false, 410_032, progress::add) { offset, accept ->
            assertEquals(300_000L, offset)
            accept(good.inputStream(offset.toInt(), good.size - offset.toInt()))
            assertEquals(previous, destination.readText())
        }
        assertArrayEquals(good, destination.readBytes())
        assertFalse(staged.partial.exists())
        assertTrue(progress.any { it.percent in 1..99 && !it.verifying })
        assertTrue(progress.any { it.percent in 1..99 && it.verifying })
        assertEquals(ModelProgress(100, true), progress.last())
    }

    @Test fun corruptedPrefixNeedsExplicitRestartAndNeverOverwritesInstalledFile() = runBlocking {
        val staged = staging()
        staged.partial.writeBytes(byteArrayOf(1, 2))
        val failure = runCatching {
            staged.fetch(false, 800_000, {}) { offset, accept ->
                assertEquals(2L, offset)
                accept(good.inputStream(2, good.size - 2))
            }
        }.exceptionOrNull()
        assertTrue(failure is DownloadProblem)
        assertEquals(previous, destination.readText())
        assertEquals(good.size.toLong(), staged.partial.length())
        staged.fetch(true, 32, {}) { offset, accept ->
            assertEquals(0L, offset)
            accept(good.inputStream())
        }
        assertArrayEquals(good, destination.readBytes())
    }

    @Test fun cancelDuringVerificationLeavesResumableFileAndPriorInstallation() = runBlocking {
        val staged = staging()
        val cancelled = launch {
            staged.fetch(false, 800_000, { if (it.verifying && it.percent == 100) cancel() }) { _, accept ->
                accept(good.inputStream())
            }
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(previous, destination.readText())
        assertArrayEquals(good, staged.partial.readBytes())
        staged.fetch(false, 0, {}) { _, _ -> fail("A complete file must verify offline") }
        assertArrayEquals(good, destination.readBytes())
    }

    @Test fun storageAndLengthLimitsStopBadTransfers() = runBlocking {
        val staged = staging()
        assertTrue(runCatching {
            staged.fetch(false, good.size + 31L, {}) { _, _ -> fail("No space") }
        }.exceptionOrNull() is DownloadProblem)
        assertFalse(staged.partial.exists())
        for (payload in listOf(good.copyOf(5), good.copyOf(good.size + 1))) {
            assertTrue(runCatching {
                staged.fetch(true, 800_000, {}) { _, accept -> accept(payload.inputStream()) }
            }.exceptionOrNull() is DownloadProblem)
            assertTrue(staged.partial.length() < good.size)
            assertEquals(previous, destination.readText())
        }
    }

    @Test fun pauseDuringCopyCanResumeAtTheDurableOffset() = runBlocking {
        val staged = staging()
        val stopped = launch {
            staged.fetch(false, 800_000, { if (!it.verifying && it.percent > 0) cancel() }) { _, accept ->
                accept(good.inputStream())
            }
        }
        stopped.join()
        assertTrue(stopped.isCancelled)
        val saved = staged.partial.readBytes()
        assertTrue(saved.size in 1 until good.size)
        assertArrayEquals(good.copyOf(saved.size), saved)
        assertEquals(previous, destination.readText())
        staged.fetch(false, 800_000, {}) { offset, accept ->
            assertEquals(saved.size.toLong(), offset)
            accept(good.inputStream(saved.size, good.size - saved.size))
        }
        assertArrayEquals(good, destination.readBytes())
    }

    @Test fun aPartialLinkCannotOverwriteTheRunningModelOrReadFromTheNetwork() = runBlocking {
        val staged = staging()
        Files.createSymbolicLink(staged.partial.toPath(), destination.toPath())
        for (restart in listOf(false, true)) {
            val error = runCatching {
                staged.fetch(restart, 800_000, {}) { _, _ -> fail("Invalid staging slot") }
            }.exceptionOrNull()
            assertTrue(error is DownloadProblem)
            assertEquals(previous, destination.readText())
            assertTrue(Files.isSymbolicLink(staged.partial.toPath()))
        }
    }

    @Test fun invalidRangeOrFailedRestartKeepsPartialAndInstalledFile() = runBlocking {
        val staged = staging()
        val partial = good.copyOf(50)
        staged.partial.writeBytes(partial)
        for (restart in listOf(false, true)) {
            assertTrue(runCatching {
                staged.fetch(restart, 800_000, {}) { offset, _ ->
                    assertEquals(if (restart) 0L else 50L, offset)
                    throw RestartDownload()
                }
            }.exceptionOrNull() is RestartDownload)
            assertArrayEquals(partial, staged.partial.readBytes())
            assertEquals(previous, destination.readText())
        }
    }
}
