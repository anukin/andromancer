package dev.andromancer.launcher

internal sealed interface BusinessCommand {
    data object Show : BusinessCommand
    data class Hours(val hours: BusinessHours) : BusinessCommand
    data class Rate(val rate: ServiceRate) : BusinessCommand
    data class Book(val title: String) : BusinessCommand
    data class ForgetRate(val service: String) : BusinessCommand
    data object ForgetBook : BusinessCommand
    data object ForgetHours : BusinessCommand
    data object ForgetAll : BusinessCommand
    data class Invalid(val message: String) : BusinessCommand
}

private const val HINT = "Use one business preference, such as hours, a service price or a preferred appointment book."
private const val NAME = "[\\p{L}][\\p{L}\\p{M}’'&.-]*(?: [\\p{L}][\\p{L}\\p{M}’'&.-]*){0,4}"
private const val TITLE = "[\\p{L}\\p{N}][\\p{L}\\p{N} &'’.-]{0,47}"
private const val TIME = "(?:[0-9]{1,2}(?::[0-9]{2})? ?[ap]m|[0-9]{1,2}:[0-9]{2})"
private val show = Regex("""show business (?:preferences|memory)""", RegexOption.IGNORE_CASE)
private val setHours = Regex(
    """remember my business hours are ($TIME) to ($TIME) with ([0-9]{1,3}) minute appointments""",
    RegexOption.IGNORE_CASE,
)
private val setRate = Regex("""remember my (?:price|rate) for ($NAME) is [$]?([0-9]{1,7}(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
private val costs = Regex("""remember (?:an? )?($NAME) costs? [$]?([0-9]{1,7}(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
private val setBook = Regex("""remember my preferred appointment book is ($TITLE)""", RegexOption.IGNORE_CASE)
private val forgetRate = Regex("""forget my (?:price|rate) for ($NAME)""", RegexOption.IGNORE_CASE)
private val unsafe = Regex("""\b(?:or|then|also|but|while|every|automatically|email|send|sync|share|delete|remove|create|make|build|book an appointment|and (?:book|cancel|move|add|text|call|charge|forget|remember))\b""", RegexOption.IGNORE_CASE)
private val businessTerms = Regex("""\b(?:business|hours|costs?|price|rate|appointment book|preferred appointment|service price)\b""", RegexOption.IGNORE_CASE)

internal fun businessCommand(text: String): BusinessCommand? {
    val input = text.trim().replace(Regex("\\s+"), " ").trimEnd('.', '?', '!').trimEnd()
    if (!Regex("""^(?:remember|forget|show business)\b""", RegexOption.IGNORE_CASE).containsMatchIn(input)) return null
    if (input.startsWith("Remember my default list is ", true) || input.endsWith(" as my invoice app", true)) return null
    if (!businessTerms.containsMatchIn(input) && !show.containsMatchIn(input)) return null
    if (!input.isDisplayText(240) || unsafe.containsMatchIn(input)) return BusinessCommand.Invalid(HINT)
    if (show.matches(input)) return BusinessCommand.Show
    if (input.equals("forget my business preferences", true)) return BusinessCommand.ForgetAll
    if (input.equals("forget my preferred appointment book", true)) return BusinessCommand.ForgetBook
    if (input.equals("forget my business hours", true)) return BusinessCommand.ForgetHours
    setHours.matchEntire(input)?.let { m ->
        return try {
            BusinessCommand.Hours(BusinessHours(parseBusinessMinute(m.groupValues[1]),
                parseBusinessMinute(m.groupValues[2]), m.groupValues[3].toInt()))
        } catch (_: IllegalArgumentException) { BusinessCommand.Invalid("Use valid opening hours and 15 minute appointment lengths.") }
    }
    (setRate.matchEntire(input) ?: costs.matchEntire(input))?.let { m ->
        val service = m.groupValues[1]
        val amount = try { java.math.BigDecimal(m.groupValues[2]).movePointRight(2).longValueExact() }
            catch (_: ArithmeticException) { return BusinessCommand.Invalid("Use a price with up to two decimal places.") }
        return try { BusinessCommand.Rate(ServiceRate(validServiceName(service), amount)) }
        catch (_: IllegalArgumentException) { BusinessCommand.Invalid(HINT) }
    }
    setBook.matchEntire(input)?.let { m -> return BusinessCommand.Book(m.groupValues[1]) }
    forgetRate.matchEntire(input)?.let { m -> return BusinessCommand.ForgetRate(m.groupValues[1]) }
    return BusinessCommand.Invalid(HINT)
}

private fun parseBusinessMinute(value: String): Int {
    if (value == "24:00") return 1440
    val normalized = value.lowercase().replace(" ", "")
    val minute = if (normalized.endsWith("am") || normalized.endsWith("pm")) {
        val suffix = normalized.takeLast(2)
        val clock = normalized.dropLast(2)
        val parts = clock.split(':')
        val hour = parts[0].toInt()
        val mins = parts.getOrElse(1) { "0" }.toInt()
        require(hour in 1..12 && mins in 0..59)
        (hour % 12 + if (suffix == "pm") 12 else 0) * 60 + mins
    } else {
        val parts = normalized.split(':')
        require(parts.size == 2)
        val hour = parts[0].toInt()
        val mins = parts[1].toInt()
        require(hour in 0..23 && mins in 0..59)
        hour * 60 + mins
    }
    require(minute % 15 == 0)
    return minute
}
