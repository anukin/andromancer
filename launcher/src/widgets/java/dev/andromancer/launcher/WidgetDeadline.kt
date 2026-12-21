package dev.andromancer.launcher

import java.time.Instant
import java.time.ZonedDateTime

/** First boundary at which today's count or the next booked minute may change. */
internal fun widgetDeadline(now: ZonedDateTime, earliest: Int?): Instant {
    val minute = now.hour * 60 + now.minute
    require(earliest == null || earliest in minute..1439)

    val today = now.toLocalDate()
    val midnight = today.plusDays(1).atStartOfDay(now.zone).toInstant()
    val bookingExpiry = earliest?.let {
        today.atStartOfDay().plusMinutes(it.toLong() + 1).toInstant(now.offset)
    } ?: midnight

    // The current offset applies until the next transition. Recalculate there because
    // a repeated hour can make a booking eligible again, even when there is no Next.
    val transition = now.zone.rules.nextTransition(now.toInstant())?.instant ?: midnight
    return minOf(midnight, bookingExpiry, transition)
}

/** Reduce the authorized summaries to a single instant, including empty active books. */
internal class WidgetRefreshPlan(val now: ZonedDateTime) {
    var boundary: Instant? = null
        private set

    fun include(summary: AgendaSummary) {
        require(summary.observed == now.toLocalDateTime())
        val due = widgetDeadline(now, summary.next)
        boundary = minOf(boundary ?: due, due)
    }
}
