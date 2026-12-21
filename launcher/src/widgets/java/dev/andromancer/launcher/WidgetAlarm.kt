package dev.andromancer.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant

internal const val WIDGET_BOUNDARY = "dev.andromancer.launcher.WIDGET_BOUNDARY"
private const val WINDOW_MS = 10 * 60_000L

// One non-waking, inexact broadcast across all active cards. It cannot open the app, and
// carries no book ID, launch key, record, date or time. Delivery always rereads current grants.
internal fun widgetBoundaryIntent(context: Context) =
    Intent(context, AppointmentWidget::class.java).setAction(WIDGET_BOUNDARY)

// Keep a scheduling refusal separate from the result of publishing or hiding a card.
internal fun updateWidgetAlarm(context: Context, boundary: Instant?) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val flags = PendingIntent.FLAG_IMMUTABLE or (if (boundary == null) PendingIntent.FLAG_NO_CREATE else 0)
    val event = PendingIntent.getBroadcast(context, 0, widgetBoundaryIntent(context), flags)
    if (boundary == null) {
        if (event != null) alarms.cancel(event)
    } else {
        alarms.setWindow(AlarmManager.RTC, boundary.toEpochMilli(), WINDOW_MS, requireNotNull(event))
    }
}
