package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.LocalDateTime

internal data class AppointmentAnswer(
    val query: AppointmentQuery,
    val count: Int,
    val next: Int? = null,
    val cents: Long? = null,
    val free: Boolean? = null,
    val nextDay: LocalDate? = null,
)

internal fun AppStore.readAppointments(
    permit: AppointmentPermit,
    now: LocalDateTime = LocalDateTime.now(),
): AppointmentAnswer {
    val query = permit.consume().checked()
    return forDesign(query.source, false) {
        val today = now.toLocalDate()
        val currentMinute = if (query.day == today) now.hour * 60 + now.minute else 0
        val args = arrayOf(query.source.id.toString(), query.day.toString())
        when (query.measure) {
            AppointmentMeasure.COUNT -> rawQuery(
                """SELECT count(*) FROM bookings WHERE app_id=? AND day=? AND status!='CANCELLED'""", args,
            ).use {
                check(it.moveToFirst())
                AppointmentAnswer(query, it.getInt(0))
            }
            AppointmentMeasure.NEXT -> {
                require(query.day >= today) { "Select today or a future date for the next appointment." }
                val window = if (query.upcoming) "(day, start) >= (?, CAST(? AS INTEGER))" else "day=? AND start>=?"
                rawQuery(
                    """SELECT day,start FROM bookings WHERE app_id=? AND status='BOOKED' AND $window
                       ORDER BY day,start LIMIT 1""", args + currentMinute.toString(),
                ).use { rows ->
                    if (rows.moveToFirst()) AppointmentAnswer(query, 0, next = rows.getInt(1),
                        nextDay = LocalDate.parse(rows.getString(0)))
                    else AppointmentAnswer(query, 0)
                }
            }
            AppointmentMeasure.FEES -> rawQuery(
                """SELECT count(*), coalesce(sum(fee), 0) FROM bookings
                   WHERE app_id=? AND day=? AND status='COMPLETED'""", args,
            ).use {
                check(it.moveToFirst())
                AppointmentAnswer(query, it.getInt(0), cents = it.getLong(1))
            }
            AppointmentMeasure.FREE -> {
                val spec = requireNotNull(query.source.definition.appointments)
                val minute = query.minute
                val earliest = if (query.day == today) now.firstBookableMinute() else 0
                val first = maxOf(spec.opens, (earliest + 14) / 15 * 15)
                val last = spec.closes - spec.minutes
                val available = when {
                    query.day < today || first > last -> null
                    minute == null -> firstFreeStart(args, first, last, spec.minutes)
                    minute in first..last -> firstFreeStart(args, minute, minute, spec.minutes)
                    else -> null
                }
                AppointmentAnswer(query, 0, next = available.takeIf { minute == null }, free = available != null)
            }
        }
    }
}

/** The interval endpoints are exclusive at the end, so adjacent bookings leave the slot free. */
internal fun SQLiteDatabase.firstFreeStart(
    args: Array<String>, first: Int, last: Int, minutes: Int, moving: Long? = null,
): Int? =
    rawQuery(
        """WITH RECURSIVE candidates(start) AS (
               VALUES (CAST(? AS INTEGER))
               UNION ALL SELECT start+15 FROM candidates WHERE start+15<=CAST(? AS INTEGER)
           )
           SELECT candidate.start FROM candidates candidate
           WHERE NOT EXISTS (
               SELECT 1 FROM bookings b
               WHERE b.app_id=? AND b.day=? AND b.status!='CANCELLED' AND b.id!=?
               AND b.start < candidate.start+? AND candidate.start < b.start+b.duration
           )
           ORDER BY candidate.start LIMIT 1""",
        arrayOf(first.toString(), last.toString()) + args + (moving ?: 0).toString() + minutes.toString(),
    ).use { if (it.moveToFirst()) it.getInt(0) else null }
