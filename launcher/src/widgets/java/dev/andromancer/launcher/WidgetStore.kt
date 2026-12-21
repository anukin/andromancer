package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal const val PIN_WINDOW_MS = 120_000L
internal val widgetKey = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

/** The appointment projection is deliberately small. The host never receives a profile, business name, or price. */
internal data class AgendaSummary(val observed: LocalDateTime, val count: Int, val next: Int?) {
    init {
        require(count in 0..BOOK_MAX_VISITS)
        require(next == null || (count > 0 && next in (observed.hour * 60 + observed.minute)..1439))
    }
    val time get() = next?.let(::bookingTime) ?: "None"
    val asOf get() = observed.format(DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.ENGLISH))
}

internal data class WidgetBinding(val key: String, val summary: AgendaSummary)
internal sealed interface SharingReview {
    val id: Int?
    val key: String?
}

internal data class WidgetReview(override val id: Int?, override val key: String?, val summary: AgendaSummary) : SharingReview
internal data class MetricSummary(val observed: LocalDateTime, val metric: HomeMetric, val value: Int) {
    init { require(metric != HomeMetric.TODAY && value >= 0) }
    val asOf get() = observed.format(DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.ENGLISH))
}
internal data class MetricBinding(val key: String, val summary: MetricSummary)
internal data class MetricReview(override val id: Int?, override val key: String?, val summary: MetricSummary) : SharingReview

// Do not join profiles or select appointment text. Elapsed and finished visits remain in the day's
// workload. Only a booked visit from the current minute onwards can supply the next time.
private fun SQLiteDatabase.summary(book: Long, now: LocalDateTime): AgendaSummary = rawQuery(
    """SELECT count(*), min(CASE WHEN status='BOOKED' AND start>=? THEN start END)
       FROM bookings WHERE app_id=? AND day=? AND status!='CANCELLED'""",
    arrayOf((now.hour * 60 + now.minute).toString(), book.toString(), now.toLocalDate().toString())
).use { row ->
    check(row.moveToFirst())
    AgendaSummary(now, row.getInt(0), if (row.isNull(1)) null else row.getInt(1))
}

private fun SQLiteDatabase.hasWidgets() = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='appointment_widgets'", null
).use { it.moveToFirst() }

private fun SQLiteDatabase.installWidgets() {
    execSQL("""CREATE TABLE IF NOT EXISTS appointment_widgets (
        app_id INTEGER PRIMARY KEY REFERENCES apps(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL,
        ticket TEXT UNIQUE,
        requested_at INTEGER,
        widget_id INTEGER UNIQUE CHECK(widget_id>0),
        launch_key TEXT UNIQUE,
        CHECK((ticket IS NOT NULL AND requested_at IS NOT NULL AND widget_id IS NULL AND launch_key IS NULL)
           OR (ticket IS NULL AND requested_at IS NULL AND widget_id IS NOT NULL AND launch_key IS NOT NULL))
    )""")
}

/** The launcher sees only this one-way instance marker. The private click key stays separate. */
private fun marker(key: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
    MessageDigest.getInstance("SHA-256").digest("widget-instance/$key".toByteArray())
)

internal interface WidgetInstances {
    val boot: Int
    fun assign(id: Int, marker: String): Boolean
    fun matches(id: Int, marker: String): Boolean
}

/** At most one approved Home display per app. The Android widget ID alone is never a grant. */
internal class WidgetStore(private val store: AppStore, private val instances: WidgetInstances) {
    private fun scoped(ticket: String) = "${instances.boot}:$ticket"

    fun review(source: SavedDesign, now: LocalDateTime) = store.forDesign(source, false) {
        requireNotNull(source.definition.appointments)
        val data = summary(source.id, now)
        if (!hasWidgets()) return@forDesign WidgetReview(null, null, data)
        rawQuery("SELECT widget_id,launch_key FROM appointment_widgets WHERE app_id=? AND widget_id IS NOT NULL",
            arrayOf(source.id.toString())).use {
            if (it.moveToFirst()) WidgetReview(it.getInt(0), it.getString(1), data)
            else WidgetReview(null, null, data)
        }
    }

    fun request(source: SavedDesign, nowMs: Long): String {
        requireNotNull(source.definition.appointments)
        return requestPin(source, nowMs)
    }

    fun requestMetric(source: SavedDesign, nowMs: Long): String {
        require(source.definition.appointments == null && source.homeMetric() != null) {
            "Choose a counter, list or tracker for this widget."
        }
        return requestPin(source, nowMs)
    }

    private fun requestPin(source: SavedDesign, nowMs: Long): String = store.forDesign(source, true) {
        installWidgets()
        val ticket = UUID.randomUUID().toString()
        val values = ContentValues().apply {
            put("app_id", source.id)
            put("revision", source.revision)
            put("ticket", scoped(ticket))
            put("requested_at", nowMs)
        }
        // A new explicit request supersedes the old unanswered one, never an active widget.
        val args = arrayOf(source.id.toString())
        if (update("appointment_widgets", values, "app_id=? AND widget_id IS NULL", args) == 0) {
            require(!rawQuery("SELECT 1 FROM appointment_widgets WHERE app_id=?", args).use { it.moveToFirst() }) {
                "This app already has a widget. Reopen the widget settings."
            }
            insertOrThrow("appointment_widgets", null, values)
        }
        ticket
    }

    fun accept(ticket: String, id: Int, owned: Set<Int>, nowMs: Long) = store.transaction(true) {
        if (id <= 0 || id !in owned || !widgetKey.matches(ticket) || !hasWidgets()) return@transaction false
        val request = rawQuery(
            """SELECT w.requested_at FROM appointment_widgets w
               WHERE w.ticket=? AND w.revision=(SELECT MAX(revision) FROM revisions WHERE app_id=w.app_id)
               AND NOT EXISTS (SELECT 1 FROM appointment_widgets WHERE widget_id=?)""",
            arrayOf(scoped(ticket), id.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return@transaction false
        if (nowMs < request || nowMs - request >= PIN_WINDOW_MS) return@transaction false
        val key = UUID.randomUUID().toString()
        if (!instances.assign(id, marker(key))) return@transaction false
        val values = ContentValues().apply {
            putNull("ticket")
            putNull("requested_at")
            put("widget_id", id)
            put("launch_key", key)
        }
        update("appointment_widgets", values, "ticket=?", arrayOf(scoped(ticket))) == 1
    }

    fun binding(id: Int, now: LocalDateTime): WidgetBinding? = store.transaction(false) {
        if (!hasWidgets()) return@transaction null
        rawQuery(
            """SELECT w.app_id,w.launch_key,r.definition FROM appointment_widgets w
               JOIN revisions r ON r.app_id=w.app_id AND r.revision=w.revision WHERE w.widget_id=?""",
            arrayOf(id.toString())).use {
            if (!it.moveToFirst() || !instances.matches(id, marker(it.getString(1)))) return@transaction null
            if (parseDefinition(it.getString(2)).appointments == null) return@transaction null
            WidgetBinding(it.getString(1), summary(it.getLong(0), now))
        }
    }

    fun reviewMetric(source: SavedDesign, now: LocalDateTime): MetricReview = store.forDesign(source, false) {
        require(source.definition.appointments == null) { "Appointment books use the agenda widget." }
        val metric = requireNotNull(source.homeMetric()) { "Choose a counter, list or tracker for this widget." }
        val summary = MetricSummary(now, metric, homeValue(source, now.toLocalDate()))
        if (!hasWidgets()) return@forDesign MetricReview(null, null, summary)
        rawQuery("SELECT widget_id,launch_key FROM appointment_widgets WHERE app_id=? AND widget_id IS NOT NULL",
            arrayOf(source.id.toString())).use {
            if (!it.moveToFirst()) MetricReview(null, null, summary)
            else MetricReview(it.getInt(0), it.getString(1), summary)
        }
    }

    /** A stale metric binding yields no value and no launch key. */
    fun metricBinding(id: Int, now: LocalDateTime): MetricBinding? = store.transaction(false) {
        if (!hasWidgets()) return@transaction null
        rawQuery(
            """SELECT w.app_id,w.revision,w.launch_key,r.definition
               FROM appointment_widgets w JOIN revisions r ON r.app_id=w.app_id AND r.revision=w.revision
               WHERE w.widget_id=? AND w.widget_id IS NOT NULL
               AND w.revision=(SELECT MAX(revision) FROM revisions WHERE app_id=w.app_id)""",
            arrayOf(id.toString())).use { row ->
            if (!row.moveToFirst() || !instances.matches(id, marker(row.getString(2)))) return@transaction null
            val design = SavedDesign(row.getLong(0), row.getInt(1), parseDefinition(row.getString(3)))
            if (design.definition.appointments != null) return@transaction null
            val metric = design.homeMetric() ?: return@transaction null
            MetricBinding(row.getString(2), MetricSummary(now, metric, homeValue(design, now.toLocalDate())))
        }
    }

    fun resolve(key: String?, owned: Set<Int>): Long = store.transaction(false) {
        require(key != null && widgetKey.matches(key) && hasWidgets()) { WIDGET_UNAVAILABLE }
        rawQuery(
            """SELECT w.app_id,w.widget_id,w.revision,r.definition,
                      (SELECT MAX(revision) FROM revisions WHERE app_id=w.app_id)
               FROM appointment_widgets w JOIN revisions r ON r.app_id=w.app_id AND r.revision=w.revision
               WHERE w.launch_key=?""", arrayOf(key)).use {
            require(it.moveToFirst() && it.getInt(1) in owned && instances.matches(it.getInt(1), marker(key))) { WIDGET_UNAVAILABLE }
            val target = SavedDesign(it.getLong(0), it.getInt(2), parseDefinition(it.getString(3)))
            if (target.definition.appointments == null) {
                require(target.revision == it.getInt(4) && target.homeMetric() != null) { WIDGET_UNAVAILABLE }
            }
            it.getLong(0)
        }
    }

    fun hide(source: SavedDesign, review: SharingReview) = store.forDesign(source, true) {
        require((review is WidgetReview) == (source.definition.appointments != null)) { WIDGET_UNAVAILABLE }
        val key = requireNotNull(review.key)
        require(delete("appointment_widgets", "app_id=? AND widget_id=? AND launch_key=?",
            arrayOf(source.id.toString(), requireNotNull(review.id).toString(), key)) == 1) { WIDGET_UNAVAILABLE }
    }

    /** A delayed delete must not retire a newer, matching instance. A restored ID always needs new consent. */
    fun removed(id: Int, restored: Boolean = false) = store.transaction(true) {
        if (!hasWidgets()) return@transaction
        val args = arrayOf(id.toString())
        val key = rawQuery("SELECT launch_key FROM appointment_widgets WHERE widget_id=?", args).use {
            if (!it.moveToFirst()) return@transaction
            it.getString(0)
        }
        if (restored || !instances.matches(id, marker(key))) {
            delete("appointment_widgets", "widget_id=?", args)
        }
    }
}
