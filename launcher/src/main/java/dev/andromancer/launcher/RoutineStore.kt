package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Only schedule metadata is persistent. The user grants each read at the time it runs. */
internal data class Routine(val id: Long, val time: RoutineTime, val book: SavedDesign?, val invoices: SavedDesign?,
    val next: Instant, val zone: ZoneId) {
    val description: String get() = listOfNotNull(
        book?.let { "Tomorrow’s appointments" }, invoices?.let { "Unpaid invoices" }
    ).joinToString(" and ")
    fun uses(id: Long) = book?.id == id || invoices?.id == id
    fun due(at: Instant) = !next.isAfter(at)
    fun current(apps: List<SavedDesign>) = (book == null || book in apps) && (invoices == null || invoices in apps)
}

private const val CHANGED_ROUTINE = "This routine changed. Review it again."
private const val ROUTINE_LIMIT = 12

private fun SQLiteDatabase.hasRoutines() = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='routines'", null,
).use { it.moveToFirst() }

private fun SQLiteDatabase.installRoutines() {
    execSQL("""CREATE TABLE IF NOT EXISTS routines (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        minute INTEGER NOT NULL CHECK(minute BETWEEN 0 AND 1439),
        weekday INTEGER CHECK(weekday BETWEEN 1 AND 7),
        zone TEXT NOT NULL,
        next_at INTEGER NOT NULL,
        book_id INTEGER REFERENCES apps(id) ON DELETE CASCADE,
        book_revision INTEGER,
        invoice_id INTEGER REFERENCES apps(id) ON DELETE CASCADE,
        invoice_revision INTEGER,
        CHECK (book_id IS NOT NULL OR invoice_id IS NOT NULL))""")
}

private fun SQLiteDatabase.listRoutines(): List<Routine> {
    if (!hasRoutines()) return emptyList()
    return rawQuery("""SELECT r.id, r.minute, r.weekday, r.zone, r.next_at,
        r.book_id, r.book_revision, b.definition, r.invoice_id, r.invoice_revision, i.definition
        FROM routines r
        LEFT JOIN revisions b ON b.app_id=r.book_id AND b.revision=r.book_revision
        LEFT JOIN revisions i ON i.app_id=r.invoice_id AND i.revision=r.invoice_revision
        ORDER BY r.next_at,r.id LIMIT ?""", arrayOf((ROUTINE_LIMIT + 1).toString())).use { cursor ->
        fun source(index: Int): SavedDesign? {
            if (cursor.isNull(index)) return null
            check(!cursor.isNull(index + 2))
            return SavedDesign(cursor.getLong(index), cursor.getInt(index + 1), parseDefinition(cursor.getString(index + 2)))
        }
        buildList {
            while (cursor.moveToNext()) {
                val day = if (cursor.isNull(2)) null else DayOfWeek.of(cursor.getInt(2))
                add(Routine(cursor.getLong(0), RoutineTime(cursor.getInt(1), day), source(5), source(8),
                    Instant.ofEpochMilli(cursor.getLong(4)), ZoneId.of(cursor.getString(3))))
            }
            check(size <= ROUTINE_LIMIT)
        }
    }
}

internal fun AppStore.routines(): List<Routine> = transaction(false) { listRoutines() }

internal fun planRoutine(time: RoutineTime, book: SavedDesign?, invoices: SavedDesign?, now: ZonedDateTime): Routine {
    require(book != null || invoices != null) { "Choose at least one report." }
    require(book == null || book.definition.appointments != null) { "Choose an appointment book." }
    require(invoices == null || invoices.acceptsUnpaidReview()) { "Choose invoices with a payment status." }
    return Routine(0, time, book, invoices, time.next(now).toInstant(), now.zone)
}

internal fun AppStore.addRoutine(preview: Routine, now: ZonedDateTime): Routine {
    val plan = planRoutine(preview.time, preview.book, preview.invoices, now)
    require(plan == preview) { "The next start changed. Review the schedule again." }
    return forDesign(requireNotNull(plan.book ?: plan.invoices), true, if (plan.book != null) plan.invoices else null) {
        val all = listRoutines()
        require(all.size < ROUTINE_LIMIT) { "The routine list is full." }
        require(all.none { it.time == plan.time && it.zone == plan.zone && it.book == plan.book &&
            it.invoices == plan.invoices }) { "This routine is already scheduled." }
        installRoutines()
        val values = ContentValues().apply {
            put("minute", plan.time.minute)
            put("weekday", plan.time.weekday?.value)
            put("zone", plan.zone.id)
            put("next_at", plan.next.toEpochMilli())
            put("book_id", plan.book?.id)
            put("book_revision", plan.book?.revision)
            put("invoice_id", plan.invoices?.id)
            put("invoice_revision", plan.invoices?.revision)
        }
        plan.copy(id = insertOrThrow("routines", null, values))
    }
}

internal fun AppStore.cancelRoutine(routine: Routine) = transaction(true) {
    require(routine in listRoutines()) { CHANGED_ROUTINE }
    check(delete("routines", "id=?", arrayOf(routine.id.toString())) == 1)
}

internal data class RoutineResult(val answer: RoutineAnswer, val current: Routine, val advanced: Boolean)

/** An early preview leaves the schedule alone. Reading an overdue review advances to the
 * next future occurrence once, even after the device has been offline for several days. */
internal fun AppStore.runRoutine(routine: Routine, permit: RoutinePermit, now: Instant): RoutineResult {
    val local = now.atZone(routine.zone)
    val due = routine.due(now)
    try {
        require(permit.book == routine.book && permit.invoices == routine.invoices) { CHANGED_ROUTINE }
        return transaction(due) {
            require(routine in listRoutines()) { CHANGED_ROUTINE }
            val answer = this@runRoutine.readRoutine(permit, local.toLocalDateTime())
            val updated = if (!due) routine else {
                val next = routine.time.next(local).toInstant()
                val values = ContentValues().apply { put("next_at", next.toEpochMilli()) }
                check(update("routines", values, "id=? AND next_at=?",
                    arrayOf(routine.id.toString(), routine.next.toEpochMilli().toString())) == 1)
                routine.copy(next = next)
            }
            RoutineResult(answer, updated, due)
        }
    } finally {
        permit.revoke()
    }
}
