package dev.andromancer.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.SizeF
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import kotlinx.coroutines.*

private const val PINNED = "dev.andromancer.launcher.WIDGET_PINNED"
private const val REFRESH = "dev.andromancer.launcher.WIDGET_REFRESH"
private const val OPEN = "dev.andromancer.launcher.OPEN_AGENDA"
private const val PIN_SCHEME = "andromancer-pin"
private const val BOOK_SCHEME = "andromancer-agenda"

private fun Context.provider() = ComponentName(this, AppointmentWidget::class.java)
private const val METRIC_INSTANCE = "dev.andromancer.launcher.metric_instance"
private const val INSTANCE = "dev.andromancer.launcher.widget_instance"

internal class AndroidInstances(private val context: Context) : WidgetInstances {
    private val manager = AppWidgetManager.getInstance(context)
    private val provider = context.provider()

    override val boot: Int
        get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).also {
            check(it >= 0)
        }

    private fun options(id: Int): Bundle? {
        if (id <= 0) return null
        val info = manager.getAppWidgetInfo(id) ?: return null
        if (info.provider != provider || info.profile != Process.myUserHandle()) return null
        val home = AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
        return manager.getAppWidgetOptions(id).takeIf {
            it.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, home) == home
        }
    }

    override fun assign(id: Int, marker: String): Boolean {
        val options = options(id) ?: return false
        if (options.containsKey(INSTANCE)) return false
        manager.updateAppWidgetOptions(id, Bundle().apply { putString(INSTANCE, marker) })
        return matches(id, marker)
    }

    override fun matches(id: Int, marker: String) = options(id)?.getString(INSTANCE) == marker
}

/** A broken host or an invalid ID must not stop a second book from being updated or blanked. */
internal fun publishEach(ids: IntArray, publish: (Int) -> Unit, blank: (Int) -> Unit): Boolean {
    var success = true
    for (id in ids) {
        try {
            publish(id)
        } catch (_: RuntimeException) {
            success = false
            try { blank(id) } catch (_: RuntimeException) { /* Continue to other IDs. */ }
        }
    }
    return success
}

private fun Intent.opaqueKey(scheme: String): String? {
    val uri = data ?: return null
    val key = uri.schemeSpecificPart ?: return null
    return key.takeIf { widgetKey.matches(it) && uri == Uri.fromParts(scheme, it, null) }
}

internal fun openAgenda(context: Context, key: String): Intent {
    require(widgetKey.matches(key))
    return Intent(OPEN, Uri.fromParts(BOOK_SCHEME, key, null))
        .setClassName(context, "dev.andromancer.launcher.PersonalActivity")
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

internal fun appointmentViews(context: Context, binding: WidgetBinding?): RemoteViews {
    if (binding == null) return RemoteViews(context.packageName, R.layout.appointment_inactive)
    val compact = appointmentCard(context, binding, compact = true)
    if (Build.VERSION.SDK_INT < 31) return compact
    return RemoteViews(mapOf(
        SizeF(180f, 102f) to compact,
        SizeF(180f, 156f) to appointmentCard(context, binding, compact = false)
    ))
}

internal fun appointmentCard(context: Context, binding: WidgetBinding, compact: Boolean): RemoteViews {
    val data = binding.summary
    val refresh = Intent(context, AppointmentWidget::class.java).setAction(REFRESH)
    val layout = if (compact) R.layout.appointment_compact else R.layout.appointment_summary
    return RemoteViews(context.packageName, layout).apply {
        setTextViewText(R.id.agenda_count, data.count.toString())
        setTextViewText(R.id.agenda_next, data.time)
        setTextViewText(R.id.agenda_observed, "Updated ${data.asOf}")
        setContentDescription(R.id.agenda_open,
            "Appointments today, ${data.count}. Next, ${data.time}. Updated ${data.asOf}. Open book.")
        setOnClickPendingIntent(R.id.agenda_open,
            PendingIntent.getActivity(context, 0, openAgenda(context, binding.key), PendingIntent.FLAG_IMMUTABLE))
        setOnClickPendingIntent(R.id.agenda_refresh,
            PendingIntent.getBroadcast(context, 0, refresh, PendingIntent.FLAG_IMMUTABLE))
    }
}

/** Preview the kind of number, never an active value, timestamp, or launch key. */
internal fun metricPreview(context: Context, metric: HomeMetric): RemoteViews =
    RemoteViews(context.packageName, R.layout.metric_summary).apply {
        setTextViewText(R.id.metric_label, metric.label)
        setTextViewText(R.id.agenda_count, "—")
    }

internal fun metricViews(context: Context, binding: MetricBinding): RemoteViews {
    val summary = binding.summary
    val refresh = Intent(context, AppointmentWidget::class.java).setAction(REFRESH)
    return RemoteViews(context.packageName, R.layout.metric_summary).apply {
        setTextViewText(R.id.metric_label, summary.metric.label)
        setTextViewText(R.id.agenda_count, summary.value.toString())
        setTextViewText(R.id.agenda_observed, "Updated ${summary.asOf}")
        setContentDescription(R.id.agenda_open,
            "${summary.metric.label}, ${summary.value}. Updated ${summary.asOf}. Open app.")
        setOnClickPendingIntent(R.id.agenda_open,
            PendingIntent.getActivity(context, 0, openAgenda(context, binding.key), PendingIntent.FLAG_IMMUTABLE))
        setOnClickPendingIntent(R.id.agenda_refresh,
            PendingIntent.getBroadcast(context, 0, refresh, PendingIntent.FLAG_IMMUTABLE))
    }
}

private fun inactiveMetric(context: Context) =
    RemoteViews(context.packageName, R.layout.appointment_inactive).apply {
        setTextViewText(R.id.inactive_title, context.getString(R.string.appointment_widget))
    }

internal val personalWidgets: AppointmentWidgets = HomeWidgets

internal object HomeWidgets : AppointmentWidgets {
    // Serialize reading and publishing so a delayed refresh cannot overwrite a later hide or deletion.
    private val display = Any()

    override fun launch(intent: Intent): WidgetLaunch? {
        if (intent.action != OPEN || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val key = try {
            if (intent.clipData != null || intent.selector != null || intent.type != null ||
                intent.extras?.isEmpty == false) null else intent.opaqueKey(BOOK_SCHEME)
        } catch (_: RuntimeException) { null }
        return WidgetLaunch(key)
    }

    override fun open(context: Context, store: AppStore, launch: WidgetLaunch) = synchronized(display) {
        try {
            val owned = AppWidgetManager.getInstance(context).getAppWidgetIds(context.provider()).toSet()
            store.transaction(false) {
                val id = WidgetStore(store, AndroidInstances(context)).resolve(launch.key, owned)
                store.get(id).also { require(it.design().homeMetric() != null) { WIDGET_UNAVAILABLE } }
            }
        } catch (_: RuntimeException) {
            throw IllegalArgumentException(WIDGET_UNAVAILABLE)
        }
    }

    fun pin(activity: ComponentActivity, ticket: String, metric: HomeMetric?): Boolean {
        require(widgetKey.matches(ticket))
        val manager = AppWidgetManager.getInstance(activity)
        if (!manager.isRequestPinAppWidgetSupported) return false
        // Only this explicit, single-use result is mutable. Android fills in EXTRA_APPWIDGET_ID.
        // The opaque ticket, action and destination are already set. Neither click accepts fill-ins.
        val result = Intent(activity, AppointmentWidget::class.java).setAction(PINNED)
            .setPackage(activity.packageName).setData(Uri.fromParts(PIN_SCHEME, ticket, null))
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val callback = PendingIntent.getBroadcast(activity, 0, result, mutable or PendingIntent.FLAG_ONE_SHOT)
        val preview = metric?.let { Bundle().apply {
            putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, metricPreview(activity, it))
        } }
        return manager.requestPinAppWidget(activity.provider(), preview, callback)
    }

    override fun refresh(context: Context) = publish(context)

    fun hide(context: Context, store: AppStore, source: SavedDesign, review: SharingReview) = synchronized(display) {
        WidgetStore(store, AndroidInstances(context)).hide(source, review)
        clearRevokedWidget(requireNotNull(review.id), { id ->
            val blank = if (review is MetricReview) inactiveMetric(context) else appointmentViews(context, null)
            AppWidgetManager.getInstance(context).updateAppWidget(id, blank)
        }, { id -> publish(context, hidden = id) })
    }

    fun publish(
        context: Context,
        ticket: String? = null,
        pinned: Int = 0,
        deleted: Int = 0,
        previous: IntArray = intArrayOf(),
        restored: IntArray = intArrayOf(),
        hidden: Int = 0,
    ): Boolean = publishWidgets(
        display,
        alarm = { updateWidgetAlarm(context, it) },
        clearProvider = {
            AppWidgetManager.getInstance(context).updateAppWidget(context.provider(), appointmentViews(context, null))
        },
    ) { plan ->
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(context.provider())
        if (ids.isEmpty() && deleted <= 0 && previous.isEmpty() && restored.isEmpty()) {
            return@publishWidgets true
        }
        AppStore(context).use { db ->
            val links = WidgetStore(db, AndroidInstances(context))
            if (deleted > 0) links.removed(deleted)
            for (id in restored) links.removed(id, restored = true)
            for (id in previous) links.removed(id)
            val accepted = ticket != null && links.accept(ticket, pinned, ids.toSet(), SystemClock.elapsedRealtime())
            // This flag picks the empty card title only. The private binding still controls all data.
            fun inactive(id: Int) = if (manager.getAppWidgetOptions(id).getBoolean(METRIC_INSTANCE))
                inactiveMetric(context) else appointmentViews(context, null)
            publishEach(ids, { id ->
                if (id != hidden) {
                    val now = plan.now.toLocalDateTime()
                    val book = links.binding(id, now)
                    val view = if (book != null) {
                        plan.include(book.summary)
                        appointmentViews(context, book)
                    } else {
                        links.metricBinding(id, now)?.let {
                            if (accepted && id == pinned) {
                                manager.updateAppWidgetOptions(id, Bundle().apply { putBoolean(METRIC_INSTANCE, true) })
                            }
                            metricViews(context, it)
                        } ?: inactive(id)
                    }
                    manager.updateAppWidget(id, view)
                }
            }, { id ->
                manager.updateAppWidget(id, appointmentViews(context, null))
            })
        }
    }

    @Composable
    override fun Review(activity: ComponentActivity, work: Workspace, source: SavedDesign, close: () -> Unit) =
        WidgetDialog(activity, work, source, close)
}

/** No exported receiver, boot listener, network or background model session. */
class AppointmentWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val ticket: String?
        val pinned: Int
        val removed: Int
        val previous: IntArray
        val restored: IntArray
        try {
            when (intent.action) {
                PINNED, REFRESH, WIDGET_BOUNDARY, AppWidgetManager.ACTION_APPWIDGET_DISABLED, AppWidgetManager.ACTION_APPWIDGET_ENABLED,
                AppWidgetManager.ACTION_APPWIDGET_UPDATE, AppWidgetManager.ACTION_APPWIDGET_DELETED,
                AppWidgetManager.ACTION_APPWIDGET_RESTORED, AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
                else -> return
            }
            ticket = if (intent.action == PINNED) intent.opaqueKey(PIN_SCHEME) ?: return else null
            pinned = if (ticket != null) intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) else 0
            removed = if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED)
                intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) else 0
            val restore = intent.action == AppWidgetManager.ACTION_APPWIDGET_RESTORED
            previous = if (restore) intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS) ?: intArrayOf() else intArrayOf()
            restored = if (restore) intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf() else intArrayOf()
        } catch (_: RuntimeException) { return }
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                HomeWidgets.publish(app, ticket, pinned, removed, previous, restored)
            } finally {
                pending.finish()
            }
        }
    }
}
