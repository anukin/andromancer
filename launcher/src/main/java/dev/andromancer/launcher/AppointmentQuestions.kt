package dev.andromancer.launcher

import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeMark

internal enum class AppointmentMeasure(val wire: String, val title: String) {
    COUNT("count", "Count appointments"),
    NEXT("next", "Next appointment"),
    FREE("availability", "Check availability"),
    FEES("fees", "Completed fees");

    val action get() = "appointment_$wire"
}

internal val appointmentActions = AppointmentMeasure.entries.map { measure ->
    ActionSpec(measure.action, writes = false, required = mapOf("day" to ArgumentType.DATE),
        optional = when (measure) {
            AppointmentMeasure.FREE -> mapOf("start" to ArgumentType.TEXT)
            AppointmentMeasure.NEXT -> mapOf("scope" to ArgumentType.TEXT)
            else -> emptyMap()
        })
}

internal data class AppointmentQuery(
    val source: SavedDesign,
    val measure: AppointmentMeasure,
    val day: LocalDate,
    val minute: Int? = null,
    val upcoming: Boolean = false,
) {
    val title get() = if (measure == AppointmentMeasure.FREE && minute == null) "Next opening" else measure.title

    fun checked(): AppointmentQuery {
        require(day.year in 1..9999 && source.definition.appointments != null) { "Review the book and date again." }
        val args = buildMap {
            put("day", day.toString())
            if (upcoming) {
                require(measure == AppointmentMeasure.NEXT) { "Choose one day." }
                put("scope", "upcoming")
            }
            if (minute != null) {
                require(measure == AppointmentMeasure.FREE && minute in 0..1425 && minute % 15 == 0) {
                    "Choose a quarter hour for availability."
                }
                put("start", bookingTime(minute))
            }
        }
        source.checkedReview(AppCall(source.id, source.revision, measure.action, args), writes = false)
        return this
    }
}

internal class AppointmentPermit(private val query: AppointmentQuery) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    fun consume(): AppointmentQuery {
        require(available.compareAndSet(true, false)) { "This approval has expired. Ask again." }
        return query
    }
}

internal const val APPOINTMENT_HEADER = """<|im_start|>system
Classify one appointment question."""
internal const val APPOINTMENT_GRAMMAR = """root ::= "count" | "next" | "availability" | "fees" | "unsupported"
"""

internal fun appointmentPrompt(cue: String) = """$APPOINTMENT_HEADER Return exactly one code.
count = how many appointments or visits are scheduled.
next = the start time of the next booked visit.
availability = a free slot or next opening.
fees = income from completed visits.
Otherwise return unsupported. Never answer the question.<|im_end|>
<|im_start|>user
$cue<|im_end|>
<|im_start|>assistant
"""

private const val VISITS = "(?:appointments?|bookings?|visits?)"
private const val MINE = "(?:(?:my|our|the) )?"
private const val WHEN = "(?:when(?: is|'s)|what time(?: is|'s)|what(?: is|'s))"
private const val SHOW = "(?:(?:show|tell|give)(?: me)? )?"
private val count = Regex(
    """(?:how many (?:$MINE)$VISITS(?: (?:do (?:i|we) have|are (?:there|booked|scheduled)))?|""" +
        """${SHOW}(?:count (?:of )?|number of )$MINE$VISITS|(?:what(?: is|'s) )?$MINE(?:appointment|booking|visit) count)"""
)
private val next = Regex("""(?:(?:$WHEN) |$SHOW)${MINE}next (?:appointment|booking|visit)""")
private val opening = Regex("""(?:(?:$WHEN) |$SHOW)${MINE}next (?:free |available )?(?:opening|slot|appointment slot)""")
private val free = Regex("""(?:is TIME (?:free|available)|(?:am i|are we) (?:free|available) at TIME|""" +
    """(?:do (?:i|we) have|is there) (?:a |an )?(?:free |available )?(?:slot|opening) at TIME)""")
private val fees = Regex(
    """(?:how much (?:did (?:i|we) (?:earn|make)|have (?:i|we) (?:earned|made)) from (?:completed )?$VISITS|""" +
        """(?:(?:what (?:are|were|is|was)|what's|show(?: me)?) )?$MINE(?:total )?(?:completed )?""" +
        """(?:(?:appointment|booking|visit) (?:fees|income|revenue)|(?:fees|income|revenue) from (?:completed )?$VISITS))"""
)
private val dateToken = Regex("""\b(?:on |for )?($APPOINTMENT_DAY)(?:'s)?\b""")
private val timeToken = Regex("""\b$APPOINTMENT_TIME\b""")
private val dateOnly = Regex("""(?:(?:and )?(?:what about|how about|same question|same)|and)?[ ,]*(?:on |for )?($APPOINTMENT_DAY)""")
private val appointmentTerm = Regex(
    """\b(?:$VISITS|reservations?|slots?|openings?|availability|free time)\b|""" +
        """\b(?:am i|are we|is .+) (?:free|available)\b"""
)
private val appointmentIntro = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?""")
private val white = Regex("""\s+""")
private fun words(input: String) = input.trim().lowercase().replace('’', '\'').trimEnd('?', '!', '.')
    .replace(white, " ").trimEnd().replaceFirst(appointmentIntro, "")

internal fun looksLikeAppointmentQuestion(input: String): Boolean {
    val text = words(input)
    if (!appointmentTerm.containsMatchIn(text)) return false
    if (creationRequest.containsMatchIn(text) || isEntryCorrection(input)) return false
    if (Regex("""^(?:open|launch|start) .+""").matches(text)) return false
    // Preserve explicit list, counter and form commands, including values that look like questions.
    val command = try { parseCommand(input) } catch (_: IllegalArgumentException) { null }
    return command?.kind !in setOf("list", "counter", "form")
}

internal fun appointmentFollowUp(input: String): Boolean = dateOnly.matches(words(input))
private const val ASK_DAY = "Ask about one day. Try “How many appointments do I have tomorrow?” or “Is 3 pm free today?”"
private const val SAME_BOOK = "The appointment book changed or is unavailable. Ask a full question."

/** Reuse only the approved calculation, start and design. Never retain an answer or a permit. */
internal class AppointmentFollowUp(query: AppointmentQuery, at: TimeMark) : QuestionContext(query.source, at) {
    private val measure = query.measure
    private val minute = query.minute
    override val calculation = query.title + (minute?.let { " at " + bookingTime(it) } ?: "")

    fun rebind(input: String, designs: List<SavedDesign>, today: LocalDate): AppointmentQuery {
        require(isCurrent) { NO_QUESTION_FOLLOW_UP }
        require(input.trim().isDisplayText(320)) { ASK_DAY }
        val match = requireNotNull(dateOnly.matchEntire(words(input))) { ASK_DAY }
        val day = appointmentDay(match.groupValues[1], today)
        require(designs.singleOrNull { it.id == source.id } == source) { SAME_BOOK }
        return AppointmentQuery(source, measure, day, minute).also { it.validateDay(today) }.checked()
    }
}

private fun AppointmentQuery.validateDay(today: LocalDate) {
    if (measure == AppointmentMeasure.NEXT || measure == AppointmentMeasure.FREE) {
        require(day >= today) { "Choose today or a future date for this question." }
    }
}

/** The only text sent for classification is a fully matched, closed-vocabulary cue.
 * Dates, times, app titles, and any unsupported input stay outside the prompt. */
internal suspend fun planAppointments(
    input: String, today: LocalDate, designs: List<SavedDesign>, infer: (suspend (String) -> String)?,
): List<AppointmentQuery> = planBookQuestion(input, today, designs, null, infer)

internal suspend fun planBookQuestion(
    input: String, today: LocalDate, designs: List<SavedDesign>, preferred: PreferredBook?,
    infer: (suspend (String) -> String)?,
): List<AppointmentQuery> {
    require(input.trim().isDisplayText(320)) { ASK_DAY }
    val normalized = words(input)
    val title = if (" in " in normalized) normalized.substringAfter(" in ") else null
    val request = normalized.substringBefore(" in ")
    val dates = dateToken.findAll(request).toList()
    val times = timeToken.findAll(request).toList()
    require(dates.size <= 1 && times.size <= 1) { ASK_DAY }
    val day = dates.singleOrNull()?.let { appointmentDay(it.groupValues[1], today) } ?: today
    val minute = times.singleOrNull()?.let { appointmentMinute(it.value) }
    val cue = request.replace(dateToken, " ").replace(timeToken, "TIME")
        .replace(white, " ").trim().trimStart(',').trimStart()
    val measure = when {
        count.matches(cue) -> AppointmentMeasure.COUNT
        next.matches(cue) -> AppointmentMeasure.NEXT
        opening.matches(cue) || free.matches(cue) -> AppointmentMeasure.FREE
        fees.matches(cue) -> AppointmentMeasure.FEES
        else -> throw IllegalArgumentException(ASK_DAY)
    }
    val options = appointmentBooks(designs, title, preferred).map {
        AppointmentQuery(it, measure, day, minute, upcoming = measure == AppointmentMeasure.NEXT && dates.isEmpty())
            .also { query -> query.validateDay(today) }.checked()
    }
    if (infer != null) {
        val code = infer(appointmentPrompt(cue.replace("TIME", "that time"))).trim()
        require(code == measure.wire) {
            "The model couldn’t confirm this calculation. Check your wording or use built-in rules."
        }
    }
    return options
}
