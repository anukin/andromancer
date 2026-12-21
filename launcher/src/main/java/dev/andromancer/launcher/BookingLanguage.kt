package dev.andromancer.launcher

import java.time.LocalDate

/** Only exact, single changes can reach a review. A name or date never becomes a model prompt. */
internal data class NamedBookingRequest(val request: BookingRequest, val title: String?)

private const val BOOK_HINT = "Try “Book a haircut for Sarah tomorrow at 3 pm” or “Move Sarah’s appointment to Thursday”."
internal const val NO_BOOKING_REFERENCE = "Name the client or first confirm a booking or move in this conversation."
private val politeBooking = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?""", RegexOption.IGNORE_CASE)
private val spacing = Regex("""\s+""")
private fun bookingWords(input: String) = input.trim().trimEnd('?', '!', '.').trimEnd()
    .replace(spacing, " ").replaceFirst(politeBooking, "")

private val changeStart = Regex(
    """^(?:book\b|(?:reschedule|move|cancel)\b.*\b(?:appointments?|bookings?|it|visits?)\b|""" +
        """(?:change|edit|update|set)\b.*\b(?:appointment|booking|visit|its)\b.*\b(?:service|fee|price)\b|""" +
        """(?:schedule|reserve|reschedule)\b.*\b(?:at|for)\b|(?:make|create|add) (?:an? )?(?:appointment|booking) for\b)""",
    RegexOption.IGNORE_CASE,
)
private val changeInside = Regex(
    """\b(?:book .+ for .+ at |(?:move|cancel|reschedule) (?:it|.+ (?:appointment|booking|visit))\b)""",
    RegexOption.IGNORE_CASE,
)

internal fun looksLikeBookingChange(input: String): Boolean {
    val text = bookingWords(input)
    if (!changeStart.containsMatchIn(text) && !changeInside.containsMatchIn(text)) return false
    if (isEntryCorrection(input) || isLiteralEntry(input)) return false
    if (creationRequest.containsMatchIn(text) && Regex("""(?i)\b(?:app|application|calendar|manager|tracker|list|counter|book)\b""")
            .containsMatchIn(text)) return false
    return true
}

private val book = Regex(
    """book (?:an? )?(.{1,80}?) for (.{1,112}?) at ($APPOINTMENT_TIME)(?: (?:on )?($APPOINTMENT_DAY))?""" +
        """(?: for [$]?([0-9]{1,7}(?:\.[0-9]{1,2})?))?""", RegexOption.IGNORE_CASE,
)
private val ownerAndDay = Regex("""(.+?) (?:on )?($APPOINTMENT_DAY)""", RegexOption.IGNORE_CASE)
private val move = Regex("""(?:move|reschedule) (.+?) to ($APPOINTMENT_DAY)(?: at ($APPOINTMENT_TIME))?""",
    RegexOption.IGNORE_CASE)
private val cancel = Regex("""cancel (.+)""", RegexOption.IGNORE_CASE)
private val edit = Regex("""(?:change|set|update) (.+?) (fee|service) to (.+)""", RegexOption.IGNORE_CASE)
private val feeAmount = Regex("""[$]?([0-9]{1,7}(?:\.[0-9]{1,2})?)""")
private val namedVisit = Regex("""(.+?)(?:['’]s|(?<=s)['’]) (?:appointment|booking|visit)""", RegexOption.IGNORE_CASE)
private val contextualVisit = Regex("""(?:it|(?:her|his|their|that|the) (?:appointment|booking|visit))""",
    RegexOption.IGNORE_CASE)
private val titleSeparator = Regex(""" in """, RegexOption.IGNORE_CASE)
private val nameWords = Regex("""[\p{L}][\p{L}\p{M}'’.-]*(?: [\p{L}][\p{L}\p{M}'’.-]*){0,5}""")
private val extraWords = Regex(
    """\b(?:or|then|also|but|except|unless|without|not|don't|don’t|send|call|email|text|notify|remind|""" +
        """repeat|recurring|every|sync|share|delete|remove|refund|charge|pay|paid|change|edit|create|build|""" +
        """make|list|search|what|calculate|total|revenue|report|book|reserve|move|reschedule|cancel|set|update)\b""",
    RegexOption.IGNORE_CASE,
)
private val unsupportedPart = Regex(
    """\b(?:$APPOINTMENT_DAY|at|on|to|for|by|from|in|before|after|until|this|last|next|week|month|""" +
        """morning|afternoon|evening|noon|tonight|minutes?|hours?|am|pm|instead|another|only|please)\b""",
    RegexOption.IGNORE_CASE,
)
private val unsafeName = Regex("""^(?:a|an|the) |\b(?:and|me|my|it|him|her|them|us|myself|someone|everyone|all|each)\b""",
    RegexOption.IGNORE_CASE)

private fun part(text: String, client: Boolean): String {
    require(text.isDisplayText(80) && nameWords.matches(text) && !unsupportedPart.containsMatchIn(text) &&
        (!client || !unsafeName.containsMatchIn(text))) { BOOK_HINT }
    return text
}

internal fun validServiceName(text: String): String {
    require(!extraWords.containsMatchIn(text) && !text.contains("  ") && runCatching {
        part(text, false)
    }.isSuccess) { "Use one service name that can be booked by typing, like Cut and style." }
    return text
}

internal fun parseBookingChange(
    input: String, today: LocalDate, reference: BookingReference?, preferences: BusinessSettings = BusinessSettings(),
): NamedBookingRequest {
    require(input.trim().isDisplayText(320)) { BOOK_HINT }
    val words = bookingWords(input)
    val parts = titleSeparator.split(words)
    require(parts.size in 1..2) { BOOK_HINT }
    val title = parts.getOrNull(1)?.also {
        require(it.isDisplayText(48) && !extraWords.containsMatchIn(it) && !unsupportedPart.containsMatchIn(it)) {
            "Use one appointment book’s exact title."
        }
    }
    val text = parts.first()
    require(extraWords.findAll(text).count() == 1) { "Ask for one appointment change at a time." }
    book.matchEntire(text)?.let { match ->
        val (service, client, clock, after, fee) = match.destructured
        val withDay = ownerAndDay.matchEntire(client)
        require(withDay == null || after.isEmpty()) { "Choose one day for the appointment." }
        val day = withDay?.groupValues?.get(2) ?: after.ifEmpty { "today" }
        val name = withDay?.groupValues?.get(1) ?: client
        val default = if (fee.isEmpty()) preferences.feeFor(service) else null
        return NamedBookingRequest(BookingRequest(BookingOperation.BOOK, name = part(name, true),
            service = part(service, false), day = appointmentDay(day, today), start = appointmentMinute(clock),
            cents = default ?: bookingFee(fee), rememberedPrice = default != null), title)
    }
    val change = move.matchEntire(text)
    val correction = edit.matchEntire(text)
    val match = requireNotNull(change ?: correction ?: cancel.matchEntire(text)) { BOOK_HINT }
    val owner = match.groupValues[1]
    val byReference = contextualVisit.matches(owner) || (correction != null && owner.equals("its", true))
    if (byReference) require(reference != null && title == null) { NO_BOOKING_REFERENCE }
    val name = if (byReference) null else {
        val found = requireNotNull(namedVisit.matchEntire(owner)) { "Name one client, as in “Cancel Sarah’s appointment”." }
        part(found.groupValues[1], true)
    }
    if (correction != null) {
        val value = correction.groupValues[3]
        val fee = correction.groupValues[2].equals("fee", true)
        val cents = if (fee) bookingFee(requireNotNull(feeAmount.matchEntire(value)) {
            "Use a nonnegative fee with up to two decimal places."
        }.groupValues[1]) else null
        return NamedBookingRequest(BookingRequest(BookingOperation.EDIT, name = name, cents = cents,
            service = if (fee) null else part(value, false), reference = reference.takeIf { byReference }), title)
    }
    return NamedBookingRequest(BookingRequest(if (change != null) BookingOperation.MOVE else BookingOperation.CANCEL,
        name = name, day = change?.groupValues?.get(2)?.let { appointmentDay(it, today) },
        start = change?.groupValues?.get(3)?.takeIf { it.isNotEmpty() }?.let(::appointmentMinute),
        reference = reference.takeIf { byReference }), title)
}
