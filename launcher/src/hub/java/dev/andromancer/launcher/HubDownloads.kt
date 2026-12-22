package dev.andromancer.launcher

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object HubDownloads : ModelDownloads {
    private fun plan(context: Context, model: PhoneModel) = StagedModel(
        model.file(context), model.label, model.size, model.sha, model.importBytes - model.size,
    )

    override fun partialBytes(context: Context, model: PhoneModel) = plan(context, model).partial.length()

    override suspend fun download(context: Context, model: PhoneModel, restart: Boolean,
                                  progress: (ModelProgress) -> Unit) = withContext(Dispatchers.IO) {
        val source = requireNotNull(model.source)
        changeModelFiles {
            val target = plan(context, model)
            try {
                target.fetch(restart, context.filesDir.usableSpace, progress) { offset, consume ->
                    HuggingFaceTransport.read(source.url, offset, model.size, consume)
                }
            } catch (_: RestartDownload) {
                throw DownloadProblem("The server couldn’t resume at this position. Choose Start over.")
            }
        }
    }
}

/** The only state across app restarts is the partial file. Its entire prefix is untrusted. */
internal class StagedModel(
    private val destination: File,
    private val label: String,
    private val size: Long,
    private val sha: String,
    private val reserve: Long,
    private val segmentBytes: Long = MODEL_SEGMENT_BYTES,
) {
    val partial = destination.modelPart()

    suspend fun fetch(
        restart: Boolean,
        freeBytes: Long,
        progress: (ModelProgress) -> Unit,
        read: suspend (Long, suspend (InputStream) -> Unit) -> Unit,
    ) {
        require(segmentBytes > 0L)
        if (Files.isSymbolicLink(partial.toPath()) || (partial.exists() && !partial.isFile)) {
            throw DownloadProblem("This download can’t use the current staging file.")
        }
        val previous = partial.length()
        val offset = if (restart) 0L else previous
        if (offset > size) throw DownloadProblem("This partial file is too large. Choose Start over.")
        if (offset < size) {
            // Start over only truncates the partial after a valid response. It never touches the active file.
            if (freeBytes < size - previous + reserve) {
                throw DownloadProblem("Free more storage on this device, then try again.")
            }
            var count = offset
            var percent = (count * 100 / size).toInt()
            progress(ModelProgress(percent))
            val buffer = ByteArray(256 * 1024)
            while (count < size) {
                currentCoroutineContext().ensureActive()
                val start = count
                val end = start + minOf(segmentBytes, size - start)
                read(start) { input ->
                    currentCoroutineContext().ensureActive()
                    val expected = if (start == offset) previous else start
                    if (expected != partial.length() || Files.isSymbolicLink(partial.toPath())) {
                        throw DownloadProblem("The partial file changed. Reopen Models.")
                    }
                    FileOutputStream(partial, start > 0L).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val bytes = input.read(buffer)
                            if (bytes < 0) break
                            currentCoroutineContext().ensureActive()
                            if (bytes > end - count) throw DownloadProblem("Unexpected file size. Choose Start over.")
                            output.write(buffer, 0, bytes)
                            count += bytes
                            val next = (count * 100 / size).toInt()
                            if (next != percent) {
                                percent = next
                                progress(ModelProgress(next))
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (count != end) {
                    throw DownloadProblem("Download interrupted. Reopen the model to continue.")
                }
            }
        }
        currentCoroutineContext().ensureActive()
        progress(ModelProgress(0, verifying = true))
        try {
            partial.inputStream().use { stream ->
                LocalInference.verifyModel(stream, size, sha, label) { progress(ModelProgress(it, verifying = true)) }
            }
        } catch (_: IllegalArgumentException) {
            throw DownloadProblem("Verification failed. Choose Start over to download a fresh copy.")
        }
        LocalInference.publishVerified(partial, destination)
    }
}
