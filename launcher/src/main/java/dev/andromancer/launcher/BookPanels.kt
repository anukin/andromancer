package dev.andromancer.launcher

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class BookStyle(
    val pages: List<BookPage>, val compact: Boolean, val cards: Boolean,
) {
    init {
        require(pages.size == 3 && pages.containsAll(BookPage.entries))
    }
    companion object {
        fun default(design: Definition) = BookStyle(requireNotNull(design.appointments).order(),
            design.layout == "compact", true)
    }
}

internal data class BookLine(val name: String, val detail: String, val action: String) {
    val description get() = if (action == "View") "View $name · $detail" else "$action $name"
}
internal data class BookPanel(
    val title: String, val detail: String, val action: String? = null,
    val rows: List<BookLine> = emptyList(),
)

internal fun LocalDate.bookLabel(): String = format(DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.ENGLISH))

/** The preview describes structure only. No selected record or profile survives into it. */
internal fun AppointmentSpec.sample(page: BookPage, today: LocalDate) = when (page) {
    BookPage.DAY -> BookPanel(daysFrom(today).bookLabel(),
        "${bookingTime(opens)}–${bookingTime(closes)} · $minutes min per visit", "Book appointment")
    BookPage.PEOPLE -> BookPanel(label(page), "Profiles and appointment history", "Add ${type.person.lowercase()}")
    BookPage.REPORTS -> BookPanel("Monthly reports", "Completed fees · Attendance · Cancellations",
        if (attendance) "Show revenue" else "Show attendance")
}

internal fun Visit.line(history: Boolean = false) = BookLine(
    if (history) "${day.bookLabel()} · $range" else "$range · ${person.name}",
    "$service · ${status.label} · $fee", "View"
)

internal fun BookDay.panel(spec: AppointmentSpec, date: LocalDate, now: LocalDateTime): BookPanel {
    val open = available.times(spec, spec.minutes).filter {
        date > now.toLocalDate() || (date == now.toLocalDate() && it >= now.hour * 60 + now.minute)
    }
    val summary = when {
        date < now.toLocalDate() -> "Past appointments · ${spec.minutes} min per visit"
        open.isEmpty() -> "No ${spec.minutes} min slots left"
        else -> "First available at ${bookingTime(open.first())} · ${spec.minutes} min"
    }
    return BookPanel("$booked booked · $completed completed", summary, "Book appointment",
        visits.rows.map { it.line() })
}

internal fun BookReport.panel(attendance: Boolean) = BookPanel(
    if (attendance) total.attendance else "${bookMoney(total.revenue)} in completed fees",
    "${total.completed} completed · ${total.missed} missed\n${total.booked} booked · ${total.cancelled} cancelled",
    if (attendance) "Show revenue" else "Show attendance"
)
