package dev.andromancer.launcher

import java.time.Instant
import java.time.ZonedDateTime

private fun attemptWidgetUpdate(update: () -> Unit): Boolean = try {
    update()
    true
} catch (_: RuntimeException) {
    false
}

/** Hold the same lock from the first read through publication, alarm changes and fallback. */
internal fun publishWidgets(
    display: Any,
    alarm: (Instant?) -> Unit,
    clearProvider: () -> Unit,
    publish: (WidgetRefreshPlan) -> Boolean,
): Boolean = synchronized(display) {
    try {
        val plan = WidgetRefreshPlan(ZonedDateTime.now())
        val success = publish(plan)
        // A refused alarm does not change whether a card was published or withdrawn.
        attemptWidgetUpdate { alarm(plan.boundary) }
        success
    } catch (_: RuntimeException) {
        attemptWidgetUpdate { alarm(null) }
        attemptWidgetUpdate(clearProvider)
        false
    }
}

/** Called after revocation, under the same display lock. Never reschedule the revoked ID. */
internal fun clearRevokedWidget(id: Int, clear: (Int) -> Unit, refreshOthers: (Int) -> Unit): Boolean {
    val cleared = attemptWidgetUpdate { clear(id) }
    refreshOthers(id)
    // The launcher may have refused the first update while busy. A persistent failure is
    // visible to the user, who can remove the inactive card directly from the launcher.
    return cleared || attemptWidgetUpdate { clear(id) }
}
