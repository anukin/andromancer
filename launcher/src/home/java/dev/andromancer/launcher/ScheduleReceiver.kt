package dev.andromancer.launcher

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*

private const val REPORT_DUE = "dev.andromancer.launcher.REPORT_DUE"
private const val CHANNEL = "scheduled-reports"

/** Only the system launcher can supply alarm and notification capabilities. */
internal fun schedules(context: Context): ScheduleStore {
    val app = context.applicationContext
    return ScheduleStore(app.getSharedPreferences("schedules", Context.MODE_PRIVATE), { time ->
        val manager = app.getSystemService(AlarmManager::class.java)
        val alarm = PendingIntent.getBroadcast(app, 0, Intent(app, ScheduleReceiver::class.java).setAction(REPORT_DUE),
            PendingIntent.FLAG_IMMUTABLE)
        if (time == null) manager.cancel(alarm)
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, alarm)
    }, {
        val manager = app.getSystemService(NotificationManager::class.java)
        if (manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Scheduled reports",
                NotificationManager.IMPORTANCE_DEFAULT))
            val intent = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            manager.notify(1, Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.mark).setContentTitle("Andromancer")
                .setContentText("Scheduled report updated. Ask “Show schedules” on Home.")
                .setContentIntent(intent).setAutoCancel(true).build())
        }
    })
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            REPORT_DUE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppStore(context).use { schedules(context).deliver(it) }
            } catch (_: Exception) {
                // Leave persisted requests intact. The next launcher start reconciles overdue work.
            } finally {
                pending.finish()
            }
        }
    }
}
