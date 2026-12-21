package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

internal data class RoutineTime(val minute: Int, val weekday: DayOfWeek? = null) {
    init { require(minute in 0..1439) { "Choose a time of day." } }

    fun label(): String {
        val day = weekday?.name?.lowercase()?.replaceFirstChar(Char::uppercaseChar)
        return "Every " + (day ?: "day") + " at " + LocalTime.of(minute / 60, minute % 60)
    }

    /** Rebuild the wall time for each occurrence; atZone shifts gaps forward and chooses the earlier overlap offset. */
    fun next(after: ZonedDateTime): ZonedDateTime {
        val date = weekday?.let { after.toLocalDate().with(TemporalAdjusters.nextOrSame(it)) }
            ?: after.toLocalDate()
        fun occurrence(day: java.time.LocalDate) = day.atTime(minute / 60, minute % 60).atZone(after.zone)
        val first = occurrence(date)
        if (first.isAfter(after)) return first
        return occurrence(date.plusDays(if (weekday == null) 1 else 7))
    }
}

internal sealed interface RoutineCommand {
    data object Manage : RoutineCommand
    data class Schedule(val time: RoutineTime, val appointments: Boolean, val unpaid: Boolean) : RoutineCommand
    data class Invalid(val message: String) : RoutineCommand
}

private const val HINT = "Use one daily or weekly local routine for appointments or unpaid invoices."
private val spaces = Regex("\\s+")
private fun normalized(input: String) = input.trim().lowercase().replace('’', '\'').replace(spaces, " ")
    .trimEnd('.', '!', '?')

private val manage = setOf("show routines", "manage routines")
private val topic = Regex("""\b(?:appointments?|visits?|bookings?|invoices?|unpaid|routines?|clients?|all records)\b""")
private val whenToRun = """day|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday"""
private val item = """tomorrow(?:'s|s)? (?:appointments?|bookings?|visits?)"""
private val invoices = """(?:unpaid|outstanding) invoices?"""
private val pattern = Regex(
    """every ($whenToRun)(?: at (\d{1,2}(?::\d{2})? ?[ap]m|\d{1,2}:\d{2}))? show (?:my )?""" +
        """($item(?: and $invoices)?|$invoices(?: and $item)?)""",
)

internal fun routineCommand(text: String): RoutineCommand? {
    val input = normalized(text)
    if (input in manage) return RoutineCommand.Manage
    if (!input.startsWith("every ") && !input.startsWith("schedule a routine") &&
        !input.startsWith("set up a routine")) return null
    if (!topic.containsMatchIn(input)) return null
    if (!text.trim().isDisplayText(240)) return RoutineCommand.Invalid(HINT)
    if (isNamedRecurringReport(input)) return null
    val request = pattern.matchEntire(input) ?: return RoutineCommand.Invalid(HINT)
    val (day, clock, requested) = request.destructured
    val weekday = DayOfWeek.entries.firstOrNull { it.name.equals(day, true) }
    val minute = if (clock.isEmpty()) {
        if (day == "evening") 18 * 60 else 9 * 60
    } else parseRoutineMinute(clock) ?: return RoutineCommand.Invalid(HINT)
    return RoutineCommand.Schedule(RoutineTime(minute, weekday), "tomorrow" in requested, "invoice" in requested)
}

private fun parseRoutineMinute(text: String): Int? {
    val compact = text.replace(" ", "")
    val marker = compact.takeLast(2).takeIf { it == "am" || it == "pm" }
    val raw = compact.removeSuffix(marker.orEmpty()).split(':')
    val hour = raw[0].toIntOrNull() ?: return null
    val minute = raw.getOrNull(1)?.toIntOrNull() ?: if (raw.size == 1) 0 else return null
    if (minute !in 0..59) return null
    val value = if (marker != null) {
        if (hour !in 1..12) return null
        (hour % 12 + if (marker == "pm") 12 else 0) * 60 + minute
    } else {
        if (raw.size != 2 || hour !in 0..23) return null
        hour * 60 + minute
    }
    return value
}
