package dev.andromancer.launcher

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

internal const val BOOK_PAGE_SIZE = 8
internal const val BOOK_CHANGED = "This appointment book changed. Reopen it before saving."
internal const val SLOT_BUSY = "That time overlaps another appointment. Choose an available time."
internal const val BOOK_MAX_PROFILES = 1_000
internal const val BOOK_MAX_VISITS = 10_000

internal data class BookCounts(val people: Int, val visits: Int) {
    fun label(spec: AppointmentSpec): String {
        val noun = spec.type.person.lowercase()
        return "$people $noun" + (if (people == 1) "" else "s") +
            " · $visits appointment" + (if (visits == 1) "" else "s")
    }
}

internal data class Profile(val id: Long, val name: String, val note: String) {
    val label get() = "$name · #$id"
}

internal enum class VisitStatus(val label: String) {
    BOOKED("Booked"), COMPLETED("Completed"), MISSED("Missed"), CANCELLED("Cancelled"),
}

internal data class Visit(
    val id: Long,
    val person: Profile,
    val day: LocalDate,
    val start: Int,
    val minutes: Int,
    val service: String,
    val cents: Long,
    val status: VisitStatus,
    val remind: Boolean,
) {
    val end get() = start + minutes
    val range get() = "${bookingTime(start)}–${bookingTime(end)}"
    val fee get() = bookMoney(cents)
}

internal fun bookMoney(cents: Long) = BigDecimal.valueOf(cents, 2).toPlainString()

internal fun bookingFee(input: String): Long {
    val amount = input.trim().ifEmpty { "0" }
    require(Regex("""\d{1,7}(?:\.\d{1,2})?""").matches(amount)) {
        "Enter a fee from 0 to 9999999.99 with up to two decimal places."
    }
    return amount.toBigDecimal().movePointRight(2).longValueExact()
}

internal sealed interface BookChange {
    data class Person(val id: Long?, val name: String, val note: String) : BookChange
    data class Slot(
        val id: Long?, val person: Long, val day: LocalDate, val start: Int, val minutes: Int,
        val service: String, val cents: Long, val remind: Boolean = false,
    ) : BookChange {
        fun validate(spec: AppointmentSpec) {
            require(day.year in 1..9999 && person > 0) { "Select a date and a profile." }
            require(service.isDisplayText(80)) { "Enter a short ${spec.type.service.lowercase()} name." }
            require(cents in 0L..999_999_999L) { "Check the appointment fee." }
            require(minutes in 15..480 && minutes % 15 == 0) { BOOK_LIMIT }
            require(start in spec.opens..(spec.closes - minutes) && start % 15 == 0) {
                "Use quarter hours between ${bookingTime(spec.opens)} and ${bookingTime(spec.closes)}."
            }
        }
    }
    data class Finish(val id: Long, val status: VisitStatus) : BookChange
}

internal data class BusyTime(val id: Long, val start: Int, val end: Int)

internal data class Availability(val occupied: List<BusyTime>) {
    // Half-open intervals allow one client to start exactly when another leaves.
    fun free(start: Int, minutes: Int, editing: Long? = null) =
        occupied.none { it.id != editing && start < it.end && it.start < start + minutes }

    fun times(spec: AppointmentSpec, minutes: Int, editing: Long? = null): List<Int> {
        if (minutes !in 15..480 || minutes % 15 != 0) return emptyList()
        return (spec.opens..spec.closes - minutes step 15).filter { free(it, minutes, editing) }
    }
}

internal data class BookRows<T>(val rows: List<T>, val more: Boolean)
internal data class BookDay(
    val visits: BookRows<Visit>, val available: Availability, val marked: Set<String>,
    val booked: Int, val completed: Int,
)

internal data class VisitTotals(
    val booked: Int = 0, val completed: Int = 0, val missed: Int = 0, val cancelled: Int = 0,
    val revenue: Long = 0,
) {
    operator fun plus(other: VisitTotals) = VisitTotals(booked + other.booked, completed + other.completed,
        missed + other.missed, cancelled + other.cancelled, revenue + other.revenue)

    val attendance: String get() = if (completed + missed == 0) "No outcomes"
        else "${completed * 100 / (completed + missed)}% attended"
}

internal data class BookReport(val month: YearMonth, val days: Map<Int, VisitTotals>) {
    val total = days.values.fold(VisitTotals(), VisitTotals::plus)
    // Fixed seven-day buckets from day 1. The final one may be a partial week.
    val periods = (1..month.lengthOfMonth() step 7).map { start ->
        val range = start..minOf(start + 6, month.lengthOfMonth())
        range to range.mapNotNull(days::get).fold(VisitTotals(), VisitTotals::plus)
    }
}

internal data class VisitReminder(val day: LocalDate, val start: Int) {
    fun label(now: LocalDateTime): String {
        val date = when (day) {
            now.toLocalDate() -> "Today"
            now.toLocalDate().plusDays(1) -> "Tomorrow"
            else -> day.toString()
        }
        return "Next reminder · $date at ${bookingTime(start)}"
    }
}
