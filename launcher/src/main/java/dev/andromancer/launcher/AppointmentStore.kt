package dev.andromancer.launcher

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/** Installed transactionally on first use. Each profile and all of its visits belong
 * to a single saved app. An id from another book cannot be used as a foreign key. */
internal fun SQLiteDatabase.installBooks() {
    execSQL("""CREATE TABLE IF NOT EXISTS booking_profiles (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        name TEXT NOT NULL, note TEXT NOT NULL, UNIQUE(app_id, id))""")
    execSQL("""CREATE TABLE IF NOT EXISTS bookings (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        profile_id INTEGER NOT NULL, day TEXT NOT NULL, start INTEGER NOT NULL,
        duration INTEGER NOT NULL, service TEXT NOT NULL, fee INTEGER NOT NULL CHECK(fee BETWEEN 0 AND 999999999),
        status TEXT NOT NULL CHECK(status IN ('BOOKED','COMPLETED','MISSED','CANCELLED')),
        remind INTEGER NOT NULL CHECK(remind IN (0,1)),
        FOREIGN KEY (app_id,profile_id) REFERENCES booking_profiles(app_id,id) ON DELETE CASCADE)""")
    execSQL("CREATE INDEX IF NOT EXISTS booking_day ON bookings(app_id, day, start, id)")
    execSQL("CREATE INDEX IF NOT EXISTS booking_history ON bookings(app_id, profile_id, day, start, id)")
    for (table in listOf("bookings", "booking_profiles")) {
        for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
            execSQL("""CREATE TRIGGER IF NOT EXISTS ${table}_$event AFTER $event ON $table BEGIN
                UPDATE apps SET record_version = record_version + 1 WHERE id = $row.app_id;
            END""")
        }
    }
}

internal fun SQLiteDatabase.bookCounts(id: Long) = rawQuery(
    """SELECT (SELECT count(*) FROM booking_profiles WHERE app_id=?),
              (SELECT count(*) FROM bookings WHERE app_id=?)""", arrayOf(id.toString(), id.toString())
).use { check(it.moveToFirst()); BookCounts(it.getInt(0), it.getInt(1)) }

private fun Cursor.profile() = Profile(getLong(0), getString(1), getString(2))
private fun Cursor.visit() = Visit(getLong(3), profile(), LocalDate.parse(getString(4)), getInt(5), getInt(6),
    getString(7), getLong(8), VisitStatus.valueOf(getString(9)), getInt(10) == 1)

private const val VISITS = """SELECT p.id,p.name,p.note,b.id,b.day,b.start,b.duration,b.service,b.fee,b.status,b.remind
    FROM bookings b JOIN booking_profiles p ON p.app_id=b.app_id AND p.id=b.profile_id WHERE b.app_id=?"""

private fun <T> SQLiteDatabase.page(sql: String, args: Array<String>, offset: Int, decode: Cursor.() -> T): BookRows<T> {
    require(offset in 0..BOOK_MAX_VISITS && offset % BOOK_PAGE_SIZE == 0) { "Check the page number." }
    return rawQuery("$sql LIMIT ? OFFSET ?", args + arrayOf((BOOK_PAGE_SIZE + 1).toString(), offset.toString())).use { cursor ->
        val rows = buildList { while (size < BOOK_PAGE_SIZE && cursor.moveToNext()) add(cursor.decode()) }
        BookRows(rows, cursor.moveToNext())
    }
}

private fun SQLiteDatabase.occupied(app: String, day: LocalDate): Availability = rawQuery(
    """SELECT id,start,start+duration FROM bookings WHERE app_id=? AND day=? AND status!='CANCELLED'
       ORDER BY start""", arrayOf(app, day.toString())
).use { cursor ->
    Availability(buildList {
        while (cursor.moveToNext()) add(BusyTime(cursor.getLong(0), cursor.getInt(1), cursor.getInt(2)))
    })
}

/** Read on an IO dispatcher. Each screen uses one checked snapshot, including its paging controls. */
internal class AppointmentStore(private val store: AppStore, private val app: SavedApp) {
    private val id = app.id.toString()
    private fun <T> read(block: SQLiteDatabase.() -> T) = store.forDesign(app.design(), false) {
        require(app.definition.appointments != null && recordVersion(app.id) == app.recordVersion) { BOOK_CHANGED }
        block()
    }

    fun profiles(query: String, offset: Int) = read {
        require(query.length <= 80) { "Use a shorter search." }
        page("""SELECT id,name,note FROM booking_profiles WHERE app_id=? AND instr(lower(name),lower(?))>0
                ORDER BY name COLLATE NOCASE, id""", arrayOf(id, query.trim()), offset, Cursor::profile)
    }

    fun history(person: Long, offset: Int) = read {
        page("$VISITS AND b.profile_id=? ORDER BY b.day DESC,b.start DESC,b.id DESC",
            arrayOf(id, person.toString()), offset, Cursor::visit)
    }

    fun available(day: LocalDate) = read { occupied(id, day) }

    fun day(day: LocalDate, offset: Int) = read {
        val args = arrayOf(id, day.toString())
        val visits = page("$VISITS AND b.day=? ORDER BY b.status='CANCELLED',b.start,b.id", args, offset, Cursor::visit)
        val month = YearMonth.from(day)
        val marked = rawQuery("""SELECT DISTINCT day FROM bookings WHERE app_id=? AND day BETWEEN ? AND ?
            AND status!='CANCELLED'""", arrayOf(id, month.atDay(1).toString(), month.atEndOfMonth().toString())).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        rawQuery("""SELECT sum(status='BOOKED'),sum(status='COMPLETED') FROM bookings WHERE app_id=? AND day=?""",
            args).use { rows ->
            check(rows.moveToFirst())
            BookDay(visits, occupied(id, day), marked, rows.getInt(0), rows.getInt(1))
        }
    }

    fun reminder(now: LocalDateTime): VisitReminder? = read {
        val today = now.toLocalDate().toString()
        rawQuery("""SELECT day,start FROM bookings WHERE app_id=? AND status='BOOKED' AND remind=1
            AND (day>? OR (day=? AND start>=?)) ORDER BY day,start LIMIT 1""",
            arrayOf(id, today, today, (now.hour*60 + now.minute).toString())).use {
            if (it.moveToFirst()) VisitReminder(LocalDate.parse(it.getString(0)), it.getInt(1)) else null
        }
    }

    fun report(month: YearMonth) = read {
        rawQuery("""SELECT day,sum(status='BOOKED'),sum(status='COMPLETED'),sum(status='MISSED'),
            sum(status='CANCELLED'),sum(CASE WHEN status='COMPLETED' THEN fee ELSE 0 END)
            FROM bookings WHERE app_id=? AND day BETWEEN ? AND ? GROUP BY day ORDER BY day""",
            arrayOf(id, month.atDay(1).toString(), month.atEndOfMonth().toString())).use { rows ->
            BookReport(month, buildMap {
                while (rows.moveToNext()) put(LocalDate.parse(rows.getString(0)).dayOfMonth,
                    VisitTotals(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4), rows.getLong(5)))
            })
        }
    }
}

private fun SQLiteDatabase.changeBooking(
    table: String, app: String, row: Long, values: ContentValues, booked: Boolean = false,
) {
    val state = if (booked) " AND status='BOOKED'" else ""
    require(update(table, values, "app_id=? AND id=?$state", arrayOf(app, row.toString())) == 1) { BOOK_CHANGED }
}

internal fun SQLiteDatabase.applyBooking(app: SavedApp, change: BookChange): Long {
    val spec = requireNotNull(app.definition.appointments) { BOOK_CHANGED }
    require(recordVersion(app.id) == app.recordVersion) { BOOK_CHANGED }
    val id = app.id.toString()
    return when (change) {
        is BookChange.Person -> {
            require(change.name.isDisplayText(80)) { "Enter a name of up to 80 characters." }
            require(change.note.isEmpty() || change.note.isDisplayText(160)) { "Use a single line of up to 160 characters." }
            val values = ContentValues().apply {
                put("app_id", app.id)
                put("name", change.name)
                put("note", change.note)
            }
            if (change.id == null) {
                require(bookCounts(app.id).people < BOOK_MAX_PROFILES) { "This directory is full." }
                insertOrThrow("booking_profiles", null, values)
            } else {
                changeBooking("booking_profiles", id, change.id, values)
                change.id
            }
        }
        is BookChange.Slot -> {
            change.validate(spec)
            require(rawQuery("SELECT 1 FROM booking_profiles WHERE app_id=? AND id=?",
                arrayOf(id, change.person.toString())).use { it.moveToFirst() }) { "Select a profile from this app." }
            require(occupied(id, change.day).free(change.start, change.minutes, change.id)) { SLOT_BUSY }
            val values = ContentValues().apply {
                put("app_id", app.id)
                put("profile_id", change.person)
                put("day", change.day.toString())
                put("start", change.start)
                put("duration", change.minutes)
                put("service", change.service)
                put("fee", change.cents)
                put("remind", if (change.remind) 1 else 0)
            }
            if (change.id == null) {
                require(bookCounts(app.id).visits < BOOK_MAX_VISITS) { "This appointment book is full." }
                values.put("status", VisitStatus.BOOKED.name)
                insertOrThrow("bookings", null, values)
            } else {
                changeBooking("bookings", id, change.id, values, true)
                change.id
            }
        }
        is BookChange.Finish -> {
            require(change.status != VisitStatus.BOOKED) { "Choose an outcome." }
            val values = ContentValues().apply { put("status", change.status.name) }
            changeBooking("bookings", id, change.id, values, true)
            change.id
        }
    }
}
