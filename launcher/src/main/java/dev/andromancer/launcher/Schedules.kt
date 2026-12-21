package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

internal enum class Report(val title: String, val kind: String) {
    LIST("List contents", "list"), COUNT("Current count", "counter"), WEEK("Weekly expenses", "records"),
    SUMMARY("Form summary", "form"), TOTAL("Total", "form")
}

internal data class Schedule(
    val appId: Long, val revision: Int, val title: String, val report: Report,
    val due: Long, val zone: String, val recurrence: String, val clock: String,
    val weekStart: DayOfWeek, val result: String = "", val field: String = "",
) {
    fun request(): AppRequest = when (report) {
        Report.WEEK -> requireNotNull(parseCommand("How much have I spent this week",
            Instant.ofEpochMilli(due).atZone(ZoneId.of(zone)).toLocalDate(), weekStart))
        Report.SUMMARY -> AppRequest(report.kind, "summary", title)
        Report.TOTAL -> AppRequest(report.kind, "total", title, mapOf("field" to field))
        Report.LIST, Report.COUNT -> AppRequest(report.kind, "read")
    }

    fun validate(app: RegisteredApp): AppRequest {
        val command = request()
        require((report == Report.TOTAL || field.isEmpty()) &&
            app.id == appId && app.revision == revision && app.title == title &&
            command.matches(app) && app.actions.single { it.name == command.action }.writes.not()) {
            "The app changed. Schedule this again."
        }
        return command
    }

    fun describe(): String {
        val time = if (due == 0L) "Finished" else {
            val date = Instant.ofEpochMilli(due).atZone(ZoneId.of(zone))
            date.format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm VV")) + " · $recurrence"
        }
        val label = if (report == Report.TOTAL) "Total $field" else report.title
        return "$title (#$appId) · $label\n$time"
    }

    fun advance(now: Long, message: String): Schedule {
        val next = if (recurrence == "once") 0L else
            nextTime(Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)), recurrence, LocalTime.parse(clock))
        return copy(due = next, result = message)
    }
}

private fun nextTime(now: ZonedDateTime, repeat: String, at: LocalTime): Long {
    val day = if (repeat == "daily") now.toLocalDate()
        else now.toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.valueOf(repeat.uppercase())))
    var next = day.atTime(at).atZone(now.zone)
    if (!next.isAfter(now)) {
        next = day.plusDays(if (repeat == "daily") 1 else 7).atTime(at).atZone(now.zone)
    }
    return next.toInstant().toEpochMilli()
}

private val once = Regex("""in ([1-9][0-9]{0,3}) minutes? (.+)""")
private val repeated = Regex("""every (day|monday|tuesday|wednesday|thursday|friday|saturday|sunday) at ((?:[01][0-9]|2[0-3]):[0-5][0-9]) (.+)""")
// Preserve named summaries, lists and counters whose titles mention invoices or appointments.
internal fun isNamedRecurringReport(input: String): Boolean {
    val action = repeated.matchEntire(input)?.groupValues?.last() ?: return false
    val request = try { parseCommand(action) } catch (_: IllegalArgumentException) { null }
    return request?.action in setOf("read", "summary", "total")
}

internal val cancelSchedule = Regex("""cancel schedule ([1-9][0-9]{0,8})""")
internal fun isSchedule(text: String) = text in setOf("show schedules", "schedules") ||
    listOf("every ", "in ", "remind ", "schedule ", "cancel schedule").any { text.startsWith(it) }

internal fun planSchedule(
    text: String, apps: List<RegisteredApp>, weekStart: DayOfWeek,
    now: ZonedDateTime = ZonedDateTime.now(),
): Schedule {
    val normalized = when (val key = text.trim().lowercase()) {
        "remind me every sunday evening to review my expenses" -> "every sunday at 18:00 show my weekly spending"
        else -> key
    }
    val delay = once.matchEntire(normalized)
    val recurring = repeated.matchEntire(normalized)
    require(delay != null || recurring != null) {
        "Try “In 10 minutes read my shopping list” or “Every Sunday at 18:00 show my weekly spending”."
    }
    val repeat = recurring?.groupValues?.get(1)?.let { if (it == "day") "daily" else it } ?: "once"
    val clock = recurring?.groupValues?.get(2) ?: "00:00"
    val due = if (delay != null) now.plusMinutes(delay.groupValues[1].toLong()).toInstant().toEpochMilli()
        else nextTime(now, repeat, LocalTime.parse(clock))
    val action = (delay ?: requireNotNull(recurring)).groupValues.last()
    val request = if (action == "show my weekly spending") parseCommand("How much have I spent this week")
        else parseCommand(action)
    val report = when {
        action == "show my weekly spending" -> Report.WEEK
        request?.action == "read" && request.kind == "list" -> Report.LIST
        request?.action == "read" && request.kind == "counter" -> Report.COUNT
        request?.action == "summary" && request.kind == "form" -> Report.SUMMARY
        request?.action == "total" && request.kind == "form" -> Report.TOTAL
        else -> throw IllegalArgumentException("Schedule a named list, counter, form summary, total or weekly spending report.")
    }
    val target = requireNotNull(apps.singleOrNull(requireNotNull(request)::matches)) {
        "The schedule needs one matching app. Check the name or duplicate apps."
    }
    val field = if (report == Report.TOTAL) requireNotNull(request).args.getValue("field") else ""
    return Schedule(target.id, target.revision, target.title, report, due, now.zone.id, repeat, clock,
        weekStart, field = field)
}
