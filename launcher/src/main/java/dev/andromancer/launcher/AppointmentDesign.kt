package dev.andromancer.launcher

import java.time.LocalDate
import java.util.Locale

/** All generated books have three related screens and a single local-time calendar. */
internal enum class BookingType(val title: String, val person: String, val service: String, val minutes: Int) {
    GENERAL("Appointments", "Client", "Service", 30),
    SALON("Salon Bookings", "Client", "Service", 45),
    BARBER("Barbershop", "Client", "Service", 30),
    TUTOR("Tutoring", "Student", "Subject", 60),
    REPAIR("Repair Desk", "Customer", "Repair", 60),
}

internal enum class BookPage { DAY, PEOPLE, REPORTS }

internal const val BOOK_EXAMPLE = "Make a salon booking app with clients, appointments and revenue reports"
internal const val BOOK_KIND = "appointments"
internal const val BOOK_LIMIT = "Use 15 to 480 minutes, in 15-minute steps, within your opening hours."

internal data class AppointmentSpec(
    val type: BookingType,
    val minutes: Int = type.minutes,
    val opens: Int = 9 * 60,
    val closes: Int = 18 * 60,
    val first: BookPage = BookPage.DAY,
    val tomorrow: Boolean = false,
    val attendance: Boolean = false,
) {
    init {
        require(opens in 0..1425 && closes in 15..1440 && opens % 15 == 0 && closes % 15 == 0 &&
            minutes in 15..480 && minutes % 15 == 0 && closes - opens >= minutes) { BOOK_LIMIT }
    }

    fun label(page: BookPage) = when (page) {
        BookPage.DAY -> "Day"
        BookPage.PEOPLE -> type.person + "s"
        BookPage.REPORTS -> "Reports"
    }

    fun daysFrom(today: LocalDate): LocalDate = if (tomorrow) today.plusDays(1) else today
    fun order() = listOf(first) + (BookPage.entries - first)
    fun code() = listOf(type.name, minutes, opens, closes, first.name,
        if (tomorrow) "tomorrow" else "today", if (attendance) "attendance" else "revenue").joinToString("|")

    companion object {
        fun parse(code: String): AppointmentSpec {
            val parts = code.split('|')
            val bad = "Invalid appointment book."
            require(parts.size == 7) { bad }
            fun number(i: Int) = requireNotNull(parts[i].toIntOrNull()) { bad }
            val spec = AppointmentSpec(
                requireNotNull(BookingType.entries.find { it.name == parts[0] }) { bad },
                number(1), number(2), number(3),
                requireNotNull(BookPage.entries.find { it.name == parts[4] }) { bad },
                parts[5] == "tomorrow", parts[6] == "attendance",
            )
            require(spec.code() == code) { bad }
            return spec
        }
    }
}

internal fun bookingTime(minute: Int): String {
    require(minute in 0..1440)
    return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)
}

internal fun parseBookingTime(value: String): Int {
    require(Regex("""(?:[01]?\d|2[0-3]):[0-5]\d|24:00""").matches(value)) { "Enter a time like 09:30." }
    return value.substringBefore(':').toInt() * 60 + value.substringAfter(':').toInt()
}

private val appointmentWords = Regex("""\b(?:appointments?|bookings?|reservations?|appointments? book)\b""")
private val bookFeatures = Regex(
    """\b(?:app|manager|management|manage|system|profiles?|scheduling|scheduler|availability|""" +
        """slots?|rescheduling|reschedule|durations?|minutes?|attendance|revenue|income|fees?|prices?|reports?|reminders?|payments?)\b"""
)
private val durationWords = Regex("""(?<![\w.+-])(\d+)[ -]?(minutes?|mins?|hours?|hrs?)\b""")
private val clockTime = """(?:\d{1,2}(?::\d{2})?\s*[ap]m|\d{1,2}:\d{2})"""
private val hoursWords = Regex("""\b($clockTime)\s*(?:-|–|to|until)\s*($clockTime)\b""")

internal fun openingMinute(part: String): Int {
    if (!part.endsWith("m")) return parseBookingTime(part)
    val hour = part.substringBefore(':').takeWhile { it.isDigit() }.toInt()
    require(hour in 1..12) { "Use times such as 9am to 5pm." }
    val mins = part.substringAfter(':', "00").take(2)
    return parseBookingTime("${hour % 12 + if (part.endsWith("pm")) 12 else 0}:$mins")
}
private val renamed = Regex("""(?i)\b(?:called|named|rename(?: it)? to)\s+([a-z0-9][a-z0-9 '&.-]{0,47})$""")

/** Keep plain calendars on their existing generation path. The local compiler owns
 * operational constraints. Layout choices never change dates, fees, or permissions. */
internal fun isBookingRequest(request: String): Boolean {
    val text = request.lowercase()
    if ('|' in text || !appointmentWords.containsMatchIn(text)) return false
    if ("calendar" in text && !Regex("""\b(?:profiles?|slots?|reschedul\w*|scheduler|manager|management|availability|durations?|revenue|attendance|fees?|minutes?)\b""").containsMatchIn(text)) return false
    return bookFeatures.containsMatchIn(text) ||
        Regex("""\b(?:salon|barbershop|barber|tutor|tutoring|repair|appointment book)\b""").containsMatchIn(text)
}

internal fun appointmentDefinition(request: String, defaults: BusinessHours? = null): Definition {
    require(request.trim().isDisplayText(512) && isBookingRequest(request) && request.none { it.isISOControl() }) {
        "Describe an appointment manager in one line."
    }
    requireLocalForm(request)
    val text = request.lowercase()
    require(!Regex("""\b(?:sms|whatsapp|texting|sync|e-?mail|automatic(?:ally)?|push|notifications?|alerts?|online|multi[- ]staff|recurring|repeating|weekly bookings?|pay online|contacts|send|export|invoices?|multiple calendars?)\b""")
        .containsMatchIn(text)) { "Try one local appointment book. Messages, sync and automatic actions are unavailable." }
    require(!Regex("""\b(?:multiple|several|two|three|four|five|\d+) (?:staff|chairs|providers?|barbers?|calendars?|stylists?|practitioners?)\b""")
        .containsMatchIn(text)) { "Choose one practitioner and one calendar." }
    require(!FormRequest(text).oncePerDay) { "Use a calendar for a one-per-day limit." }
    val type = when {
        Regex("""\b(?:barber|barbershop)\b""").containsMatchIn(text) -> BookingType.BARBER
        Regex("""\b(?:salon|hair|spa)\b""").containsMatchIn(text) -> BookingType.SALON
        Regex("""\b(?:tutor|tutoring|students?|lessons?)\b""").containsMatchIn(text) -> BookingType.TUTOR
        Regex("""\b(?:repair|repairs|garage)\b""").containsMatchIn(text) -> BookingType.REPAIR
        else -> BookingType.GENERAL
    }
    val hours = hoursWords.find(text)?.groupValues
    val opening = hours?.let { openingMinute(it[1]) } ?: defaults?.opens ?: 540
    val closing = hours?.let { openingMinute(it[2]) } ?: defaults?.closes ?: 1080
    require(!Regex("""\b\d{1,2}(?::\d\d)?\s*(?:am|pm)\b|\d:\d|(?:opens?|hours) from \d|\b\d{1,2}\s*(?:to|–|-)\s*\d{1,2}\b""")
        .containsMatchIn(hoursWords.replaceFirst(text, ""))) { "Give daily hours as 09:00 to 18:00." }
    val duration = durationWords.find(text)
    require(!Regex("""\d[ -]?(minutes?|mins?|hours?|hrs?)\b""").containsMatchIn(durationWords.replaceFirst(text, ""))) {
        "Use one default duration in whole minutes."
    }
    val minutes = duration?.let {
        val value = requireNotNull(it.groupValues[1].toIntOrNull()?.takeIf { n -> n in 1..480 }) { BOOK_LIMIT }
        if (it.groupValues[2].startsWith("h")) value * 60 else value
    } ?: defaults?.minutes ?: type.minutes
    val first = requestedBookPage(text) ?: BookPage.DAY
    val spec = AppointmentSpec(type, minutes, opening, closing, first, "tomorrow" in text,
        "attendance" in text && "revenue" !in text)
    val title = renamed.find(request.trim().trimEnd('.', '!'))?.groupValues?.get(1) ?: type.title
    return validateDefinition(Definition(BOOK_KIND, title, if ("compact" in text) "compact" else "comfortable",
        emptyList(), appointments = spec))
}

private fun requestedBookPage(text: String): BookPage? {
    fun asksFor(part: String) = Regex("""\b(?:(?:open|start|begin) (?:with|on) (?:the )?(?:$part)|(?:$part) first)\b""")
        .containsMatchIn(text)
    return when {
        asksFor("reports?|income|revenue|attendance") -> BookPage.REPORTS
        asksFor("clients?|customers?|students?|people|profiles?") -> BookPage.PEOPLE
        asksFor("day|agenda|schedule") -> BookPage.DAY
        else -> null
    }
}

internal fun editAppointments(previous: Definition, request: String): Definition {
    val spec = requireNotNull(previous.appointments)
    val line = request.trim().trimEnd('.', '!')
    val text = line.lowercase()
    val page = requestedBookPage(text)
    val duration = Regex("""(?:use|set|change to) (\d+)[ -]minutes?(?: slots?| appointments?)?""").matchEntire(text)
    val name = renamed.matchEntire(line)
    val change = when {
        text in listOf("make it compact", "make it comfortable") -> previous.copy(layout = text.substringAfterLast(' '))
        name != null -> previous.copy(title = name.groupValues[1])
        duration != null -> previous.copy(appointments = spec.copy(minutes = duration.groupValues[1].toIntOrNull() ?: 0))
        text == "open tomorrow" || text == "open today" ->
            previous.copy(appointments = spec.copy(first = BookPage.DAY, tomorrow = text == "open tomorrow"))
        text in listOf("chart revenue", "chart attendance") ->
            previous.copy(appointments = spec.copy(attendance = text == "chart attendance"))
        page != null && Regex("""(?:open|start|begin) (?:with|on) (?:the )?\w+|\w+ first""").matches(text) ->
            previous.copy(appointments = spec.copy(first = page))
        else -> throw IllegalArgumentException("Try “Open on reports”, “Use 45 minute slots” or “Rename to My Salon”.")
    }
    return validateDefinition(change, previous)
}
