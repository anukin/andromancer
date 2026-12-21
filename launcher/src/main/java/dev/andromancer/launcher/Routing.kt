package dev.andromancer.launcher

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class AppEntry(val id: String, val label: String)

internal sealed interface Route {
    data class Open(val app: AppEntry) : Route
    data class Choose(val apps: List<AppEntry>) : Route
    data object Unknown : Route
    data object TimedOut : Route
    data object Invalid : Route
    data object Unavailable : Route
}

/** Return the requested app label verbatim, or null if the request is unsupported. */
internal fun interface RequestModel {
    suspend fun extract(request: String): String?
}

private val spaces = Regex("""\s+""")
private fun String.compact() = trim().replace(spaces, " ")
private fun String.key() = compact().lowercase()

/** Search display names only. Keep the launcher's order and distinct components. */
internal fun searchApps(query: String, apps: List<AppEntry>): List<AppEntry> {
    val needle = query.key()
    return apps.filter { it.label.key().contains(needle) }.distinctBy { it.id }
}

private val command = Regex(
    """^(?:(?:can|could|would) you )?(?:please,? )?(?:open|launch|start|show(?: me)?)(?: |$)""",
    RegexOption.IGNORE_CASE,
)
private val courtesy = Regex("""(?: for me)?(?:,? please)?$""", RegexOption.IGNORE_CASE)

internal fun requestedLabel(request: String): String? {
    val text = request.compact().trimEnd('.', '!', '?').trimEnd()
    val prefix = command.find(text) ?: return text.ifEmpty { null }
    return text.drop(prefix.value.length).replace(courtesy, "").trim().ifEmpty { null }
}

internal object LocalModel : RequestModel {
    override suspend fun extract(request: String): String? = requestedLabel(request)
}

internal suspend fun route(
    request: String,
    apps: List<AppEntry>,
    model: RequestModel,
    timeoutMillis: Long = 20_000L,
): Route {
    currentCoroutineContext().ensureActive()
    val requested = requestedLabel(request)?.key() ?: return Route.Unknown
    val result = try {
        withTimeoutOrNull(timeoutMillis) {
            val target = model.extract(request) ?: return@withTimeoutOrNull Route.Unknown
            // The model cannot shorten "Maps Fake" to "Maps", invent a name or supply a component.
            if (target.key() != requested) return@withTimeoutOrNull Route.Invalid
            val matches = searchApps(requested, apps)
            val exact = matches.filter { it.label.key() == requested }
            when {
                exact.size == 1 -> Route.Open(exact.single())
                matches.isEmpty() -> Route.Unknown
                else -> Route.Choose(exact.ifEmpty { matches })
            }
        } ?: Route.TimedOut
    } catch (_: SocketTimeoutException) {
        Route.TimedOut
    } catch (_: IOException) {
        Route.Unavailable
    } catch (_: IllegalArgumentException) {
        Route.Invalid
    }
    // A transport may finish with an I/O error after the caller has cancelled.
    currentCoroutineContext().ensureActive()
    return result
}
