package dev.andromancer.launcher

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

internal const val APPOINTMENT_DAY = "(?:today|tomorrow|yesterday|[0-9]{4}-[0-9]{2}-[0-9]{2}|" +
    "(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"
internal const val APPOINTMENT_TIME = """(?:\d{1,2}(?::\d{2})? ?[ap]m|\d{1,2}:\d{2})"""

private const val BAD_DAY = "Use one day, such as tomorrow, Thursday or a date in YYYY-MM-DD format."
private const val BAD_MINUTE = "Use a quarter-hour start, such as 3 pm or 15:15."

/** Once the minute has started a new booking for its beginning would be in the past. */
internal fun LocalDateTime.firstBookableMinute() = hour * 60 + minute + if (second == 0 && nano == 0) 0 else 1

/** A plain weekday includes today. “Next” always means a later day. */
internal fun appointmentDay(text: String, today: LocalDate): LocalDate {
    val value = text.lowercase()
    require(Regex(APPOINTMENT_DAY).matches(value)) { BAD_DAY }
    return try {
        when (value) {
            "today" -> today
            "tomorrow" -> today.plusDays(1)
            "yesterday" -> today.minusDays(1)
            else -> if (value.first().isDigit()) LocalDate.parse(value) else {
                val weekday = DayOfWeek.valueOf(value.removePrefix("next ").uppercase())
                today.with(if (value.startsWith("next ")) TemporalAdjusters.next(weekday)
                    else TemporalAdjusters.nextOrSame(weekday))
            }
        }.also { require(it.year in 1..9999) { BAD_DAY } }
    } catch (_: DateTimeException) {
        throw IllegalArgumentException(BAD_DAY)
    }
}

internal fun appointmentMinute(text: String): Int {
    val value = text.lowercase()
    require(Regex(APPOINTMENT_TIME).matches(value)) { BAD_MINUTE }
    val minute = openingMinute(value)
    require(minute in 0..1425 && minute % 15 == 0) { BAD_MINUTE }
    return minute
}

internal fun appointmentBooks(designs: List<SavedDesign>, title: String?, preferred: PreferredBook? = null): List<SavedDesign> {
    val books = designs.filter { it.definition.appointments != null }
    require(books.isNotEmpty()) { "Create an appointment book first, such as a salon booking app." }
    if (title == null && preferred != null) {
        return listOf(requireNotNull(books.singleOrNull { preferred.matches(it) }) {
            "Your preferred book changed. Choose it again or forget it in Business preferences."
        })
    }
    if (title == null) return books
    return books.filter { it.definition.title.equals(title, ignoreCase = true) }.also {
        require(it.isNotEmpty()) { "Use the exact title of a saved appointment book." }
    }
}
