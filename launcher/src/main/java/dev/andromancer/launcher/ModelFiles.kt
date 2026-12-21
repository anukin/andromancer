package dev.andromancer.launcher

import java.io.File
import java.util.Locale
import kotlinx.coroutines.sync.Mutex

// A file picker, a download and a removal may outlive an activity. They share one writer.
private val fileWriter = Mutex()

internal suspend fun <T> changeModelFiles(action: suspend () -> T): T {
    if (!fileWriter.tryLock()) throw DownloadProblem("Another model operation is still finishing.")
    return try {
        action()
    } finally {
        fileWriter.unlock()
    }
}

internal fun File.modelPart() = File(parentFile, name + ".part")

/** A confirmation is bound to one catalog slot and the file seen when the user opened it. */
internal class ModelRemoval private constructor(
    val model: PhoneModel,
    val partial: Boolean,
    private val target: File,
    private val bytes: Long,
    private val modified: Long,
) {
    val sizeLabel: String get() = when {
        bytes >= 1_000_000_000 -> String.format(Locale.ROOT, "%.2f GB", bytes / 1e9)
        bytes >= 1_000_000 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1e6)
        else -> "$bytes bytes"
    }

    companion object {
        fun capture(dir: File, model: PhoneModel, partial: Boolean): ModelRemoval? {
            require(model in PhoneModel.enabled)
            val installed = File(dir, model.filename)
            val file = if (partial) installed.modelPart() else installed
            if (!file.isFile) return null
            return ModelRemoval(model, partial, file, file.length(), file.lastModified())
        }
    }

    fun removeConfirmed() {
        if (!target.isFile || target.length() != bytes || target.lastModified() != modified ||
            target.canonicalFile != File(requireNotNull(target.parentFile).canonicalFile, target.name)) {
            throw DownloadProblem("The file changed. Review it again before removing it.")
        }
        if (!target.delete()) throw DownloadProblem("Couldn’t remove the file. Check device storage.")
    }
}
