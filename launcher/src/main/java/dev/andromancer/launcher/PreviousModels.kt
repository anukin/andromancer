package dev.andromancer.launcher

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*

/** Explicit model-picker action. Only exact copies imported by the earlier Personal trial qualify. */
internal fun previousModelMatches(name: String, bytes: Long, digest: String): Boolean = when (name) {
    "qwen.gguf" -> bytes == 491400032L &&
        digest == "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"
    "smol.gguf" -> bytes == 386404992L &&
        digest == "48ab3034d0dd401fbc721eb1df3217902fee7dab9078992d66431f09b7750201"
    else -> false
}

private val previousFiles = listOf("qwen.gguf", "smol.gguf")

internal fun hasPreviousModels(dir: File) = previousFiles.any { File(dir, it).exists() }

internal suspend fun removePreviousModels(dir: File): String = withContext(Dispatchers.IO) {
    val buffer = ByteArray(256 * 1024)
    val files = previousFiles.map { File(dir, it) }.filter { it.exists() }
    for (file in files) {
        require(file.isFile && file.canonicalFile == File(dir.canonicalFile, file.name))
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            while (true) {
                ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        require(previousModelMatches(file.name, file.length(), hash))
    }
    ensureActive()
    for (file in files) check(file.delete())
    check(!hasPreviousModels(dir))
    "Removed ${files.size} previous model file(s)."
}
