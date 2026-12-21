package dev.andromancer.launcher

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.io.File
import java.io.IOException

/** Only matching, host-built instructions through the user role marker can be reused. */
internal fun trustedInstructions(prompt: String, reference: String): String {
    val boundary = "<|im_end|>\n<|im_start|>user\n"
    val index = reference.indexOf(boundary)
    if (index <= 0 || !reference.startsWith("<|im_start|>system\n")) return ""
    val template = reference.substring(0, index + boundary.length)
    return template.takeIf { prompt.startsWith(it) && prompt.length > it.length } ?: ""
}

/** A short lease on a static instruction snapshot, never an on-disk trust decision. */
internal const val INSTRUCTION_IDLE_MS = 60_000L
internal data class ModelFileIdentity(
    val device: Long, val inode: Long, val length: Long,
    val changedSeconds: Long, val changedNanos: Long, val modifiedSeconds: Long, val modifiedNanos: Long,
)

internal data class InstructionLease(
    val model: PhoneModel, val file: ModelFileIdentity, val generation: Long, val epoch: Long, val lastUse: Long,
) {
    fun reusable(selected: PhoneModel, opened: ModelFileIdentity, currentEpoch: Long, now: Long) =
        model == selected && file == opened && currentEpoch == epoch && now - lastUse in 0 until INSTRUCTION_IDLE_MS
}

private fun StructStat.identity(): ModelFileIdentity {
    require(OsConstants.S_ISREG(st_mode) && st_nlink == 1L) { "Choose a private model file." }
    return ModelFileIdentity(st_dev, st_ino, st_size, st_ctim.tv_sec, st_ctim.tv_nsec, st_mtim.tv_sec, st_mtim.tv_nsec)
}

/** Verify that the descriptor and its private directory entry still identify one
 * regular file. Checking both sides also rejects a rename during hashing or load. */
internal fun ParcelFileDescriptor.identity(path: File): ModelFileIdentity {
    try {
        val opened = Os.fstat(fileDescriptor).identity()
        require(opened == Os.lstat(path.path).identity()) { "The model changed. Import it again." }
        return opened
    } catch (_: ErrnoException) {
        throw IOException("Cannot inspect the model.")
    }
}

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
@Composable
internal fun ManageInstructionCache(context: Context, selected: PhoneModel?) {
    DisposableEffect(context) {
        val callback = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = LocalInference.discard()
            override fun onTrimMemory(level: Int) = LocalInference.discard()
        }
        context.registerComponentCallbacks(callback)
        onDispose {
            context.unregisterComponentCallbacks(callback)
            LocalInference.discard()
        }
    }
    DisposableEffect(selected) {
        onDispose { LocalInference.discard() }
    }
}
