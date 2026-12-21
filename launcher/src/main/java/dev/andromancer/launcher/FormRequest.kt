package dev.andromancer.launcher

/** Match explicit constraints in the request. Never read records or a rejected draft here. */
internal class FormRequest(request: String) {
    private val text = request.lowercase().replace(Regex("\\s+"), " ")
    private val words = text.split(Regex("[^a-z]+")).toSet()
    fun mentions(vararg terms: String) = terms.any { it in words }
    fun matches(pattern: String) = Regex(pattern).containsMatchIn(text)

    val invoice = mentions("invoice", "invoices") || (mentions("pdf", "pdfs") && mentions("customer", "client", "buyer"))
    val repeats = matches("""\b(more than once|repeat(?:ed)?|multiple|several|twice|two .{0,40} (?:same|one) day)\b""")
    val rejectZero = matches("""\b(positive|non[ -]?zero|(?:reject|exclude|disallow|no|block) (?:a )?(?:0|zero))\b""")
    val manyPerDay = matches("""\b(?:more than|at least) (?:once|(?:one|1) \w+) (?:per|a|each|that) (?:day|date)\b""")
    val oncePerDay = !manyPerDay && matches("""\b(?:once|(?:one|1|a single) \w+) (?:per|a|each|that) (?:day|date)\b""")
    // A named calendar must be able to distinguish two visits. A date-only check-in is different.
    val namedCalendar = mentions("calendar") &&
        mentions("event", "events", "appointment", "appointments", "visit", "visits", "booking", "bookings",
            "meeting", "meetings") &&
        !matches("""\b(?:dates?[ -]only\b|(?:only|just) (?:the )?dates?(?:[,.!?]|$))""")
    fun oneEntryPerDay(names: Set<String>) = !manyPerDay && groupedField(names) == null &&
        matches("""\b(?:one|1|a single) (?:entry|event|appointment|visit|booking|meeting|record|note|item) (?:per|a|each) (?:day|date)\b""")
    val totals = mentions("total", "totals", "subtotal", "subtotals", "sum", "paid", "spent")
    val asksForGroups = matches("""\b(?:totals?|subtotals?|sum)(?: (?:of |the )?(?:amounts?|fees?|payments?|paid|spent))? (?:by|per|for each) \w+""")
    val money = mentions("payment", "payments", "paid", "cost", "amount", "amounts", "fees", "fee",
        "decimal", "donations", "spent", "spending", "sales", "earnings", "revenue", "income")

    // Match a field name only at a word boundary. A first name is not a name for every purpose.
    private fun fieldPattern(field: String): String {
        val name = field.replace('_', ' ')
        val root = name.removeSuffix(" name").removeSuffix(" number").removeSuffix(" code")
        return "(?:$name|$root)s?"
    }

    fun groupedField(candidates: Set<String>): String? = candidates.singleOrNull {
        matches("""\b(?:by|per|each|for every|grouped under) (?:the |same )?${fieldPattern(it)}\b""")
    }

    fun protects(field: String): Boolean =
        matches("""\b(?:unique|duplicate|duplicates? (?:for|of)|only one \w+ per) (?:the )?${fieldPattern(field)}\b""") ||
            matches("""\b${fieldPattern(field)} (?:must be |is |are |should be )?unique\b""")

    /** "Duplicate booking numbers within the same branch" requires a composite identity. */
    fun scopedIdentifier(candidates: Set<String>): List<String>? {
        val match = Regex("""\bduplicate ([a-z_ ]{1,48}?) (?:within|for|per) (?:the )?(?:same |each )?([a-z_ ]{1,48})""")
            .find(text) ?: return null
        fun resolve(label: String) = candidates.singleOrNull {
            Regex("""^${fieldPattern(it)}\b""").containsMatchIn(label)
        }
        val id = resolve(match.groupValues[1])
        val owner = resolve(match.groupValues[2])
        require(id != null && owner != null && id != owner) { "Provide separate text fields for the identifier and its owner." }
        return listOf(owner, id)
    }
}

/** Keep existing built-ins ahead of model generation. Never infer a manual design line. */
internal fun needsCustomDesign(request: String): Boolean {
    if (request.length !in 1..512 || '|' in request) return false
    try {
        localDefinition(request)
        return false
    } catch (_: IllegalArgumentException) {
        // The request is outside the built-in grammar. Check for known form capabilities.
    }
    val intent = FormRequest(request)
    return intent.invoice || intent.mentions(
        "form", "log", "tracker", "calendar", "timer", "timers", "pomodoro", "countdown",
        "keypad", "calculator", "loan", "mortgage", "budget", "payments", "expenses", "sales",
        "donations", "receipts", "inventory", "stock", "habits", "streak", "notes", "ledger",
    ) || (intent.money && intent.totals)
}

// An unsupported external action must not be represented as a working, local-only tracker.
internal fun requireLocalForm(request: String) {
    val text = request.lowercase().replace(Regex("\\s+"), " ")
    val dispatch = Regex("""\b(?:send|forward|deliver|share|dispatch)\b[^.!?]{0,160}\b(?:sms|e-?mail|messages?|texts?|whatsapp)\b""")
    val people = """(?:the |a |my |all |each |every )?(?:customer|client|buyer|contact|person|number|recipient|driver|supplier|me|them)s?\b"""
    val direct = Regex("""\b(?:text|call|email|e-mail|message|dial) $people(?! (?:name|field|address|column|id|number)s?\b)""")
    val sendTo = Regex("""\b(?:send|forward|email|text|message) [^.!?]{1,100} to $people""")
    val notifications = Regex("""\b(?:(?:notify|remind|alert) $people|(?:send|schedule|with) (?:daily |automatic )?(?:notifications?|reminders?|alerts?)\b)""")
    val device = Regex("""\b(?:place (?:a )?call|(?:access|use|open|activate) (?:the |my |a )?(?:gps|camera|microphone))\b""")
    require(listOf(dispatch, direct, sendTo, device, notifications).none { it.containsMatchIn(text) }) {
        "Custom designs cannot use phone services, send messages or deliver alerts. Try a local record instead."
    }
}

/** Parse whole-unit intervals, including compound values such as 1 minute 30 seconds. */
internal fun requestedIntervals(request: String): Pair<Int, Int>? {
    val text = request.lowercase().replace(Regex("""(?<=\d)(h|m)(?=\d)"""), " $1 ")
    val durations = Regex("""(?<![\w.])([+-]?\d+(?:\.\d+)?)\s*[- ]?\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b""")
        .findAll(text).toList()
    if (durations.isEmpty()) return null
    val issue = "Specify two durations from 1 to 86400 seconds each, using whole hours, minutes or seconds."
    val seconds = mutableListOf<Int>()
    var lastUnit = 0
    var end = 0
    for (part in durations) {
        val unit = when (part.groupValues[2].first()) { 'h' -> 3600; 'm' -> 60; else -> 1 }
        val value = part.groupValues[1].toIntOrNull()
        require(value != null && value in 1..86400 / unit) { issue }
        val separator = text.substring(end, part.range.first).trim()
        if (unit < lastUnit && (separator.isEmpty() || (separator == "and" && durations.size > 2))) {
            seconds[seconds.lastIndex] += value * unit
        } else seconds.add(value * unit)
        end = part.range.last + 1
        lastUnit = unit
    }
    require(seconds.size == 2 && seconds.all { it in 1..86400 }) { issue }
    val rest = Regex("""\b(?:break|rest|cooling|recovery)\b""").find(text)
    val work = Regex("""\b(?:work|focus|effort|exercise)\b""").find(text)
    val restFirst = rest != null && work != null && rest.range.first < work.range.first
    return if (restFirst) seconds.last() to seconds.first() else seconds.first() to seconds.last()
}
