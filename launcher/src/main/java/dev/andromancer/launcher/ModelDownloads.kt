package dev.andromancer.launcher

import android.content.Context
import java.io.IOException

internal data class ModelProgress(val percent: Int, val verifying: Boolean = false)

/** Only messages defined by the app are safe to show. Signed CDN URLs never enter UI state. */
internal class DownloadProblem(val detail: String) : IOException(detail)

internal interface ModelDownloads {
    fun partialBytes(context: Context, model: PhoneModel): Long
    suspend fun download(context: Context, model: PhoneModel, restart: Boolean, progress: (ModelProgress) -> Unit)
}
