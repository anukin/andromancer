package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark

private val followUpSpaces = Regex("""\s+""")
private val politeFollowUp = Regex("""^(?:(?:can|could|would) you )?please,? +""")
private val followUpPrefix = Regex(
    """^(?:(?:and )?(?:(?:what|how) about|same(?: (?:question|calculation))?)|and)(?:[ ,]+|$)"""
)
private val periodPrefix = Regex("""^(?:(?:for|during|in|over) )?(?:the )?""")
private val priorPeriod = Regex("""^(?:previous|prior) """)
private val currentPeriod = Regex("""^current """)
private const val CALENDAR_PHRASE = "(?:today|yesterday|tomorrow|ever|all (?:time|dates)|" +
    "(?:this|current|last|previous|prior|next) (?:calendar )?(?:day|week|month|quarter|year)(?: to date)?|" +
    "(?:week|month|year) to date)"
private val calendarStart = Regex("""^$CALENDAR_PHRASE\b""")

private fun questionFollowUpBody(input: String): String? {
    val text = input.trim().lowercase().trimEnd('?', '.', '!').replace(followUpSpaces, " ").trimEnd()
        .replaceFirst(politeFollowUp, "")
    followUpPrefix.find(text)?.let { return text.drop(it.value.length).replaceFirst(periodPrefix, "") }
    val body = text.replaceFirst(periodPrefix, "")
    val period = calendarStart.find(body) ?: return null
    // A complete question can put its date first. Keep incomplete or qualified fragments
    // here so "last month for Reed?" cannot become a search or an unfiltered report.
    val rest = body.drop(period.value.length).trimStart(' ', ',')
    return body.takeUnless { rest.isNotEmpty() && recordQuestion(rest) != null }
}

/** Also route incomplete contextual phrases locally, so unsupported edits cannot reach inference. */
internal fun looksLikeQuestionFollowUp(input: String): Boolean = questionFollowUpBody(input) != null

internal fun questionFollowUpPeriod(input: String): QuestionPeriod {
    require(input.trim().isDisplayText(320)) { "Ask one short question in plain text." }
    val body = questionFollowUpBody(input).orEmpty()
    if (body in listOf("ever", "all time", "all dates")) return QuestionPeriod.ALL
    val calendar = body.replaceFirst(priorPeriod, "last ").replaceFirst(currentPeriod, "this ")
        .replaceFirst(" calendar ", " ")
    val words = if (calendar.endsWith(" to date")) {
        "this " + calendar.removePrefix("this ").removeSuffix(" to date")
    } else calendar
    return requireNotNull(QuestionPeriod.entries.singleOrNull {
        it != QuestionPeriod.ALL && it != QuestionPeriod.BOTH_MONTHS && it != QuestionPeriod.SIX_MONTHS &&
            it.wire.replace('_', ' ') == words
    }) { "Ask about one date range, such as “What about last month?” or “And all time?”" }
}

internal const val NO_QUESTION_FOLLOW_UP = "Ask a full question first, then approve the read to ask about another period."

/** Never keep a cursor, raw answer, read permission or conversation transcript. */
internal sealed class QuestionContext(val source: SavedDesign, private val answeredAt: TimeMark) {
    val remaining get() = 5.minutes - answeredAt.elapsedNow()
    val isCurrent get() = remaining.isPositive()
    abstract val calculation: String
}

internal class QuestionFollowUp private constructor(
    source: SavedDesign,
    private val intent: RecordIntent,
    private val metric: Metric,
    private val dateField: String?,
    answeredAt: TimeMark,
) : QuestionContext(source, answeredAt) {
    override val calculation get() = when (intent.measure) {
        QuestionMeasure.INVOICE -> "Invoiced amount"
        QuestionMeasure.EXPENSES -> "Total spending"
        QuestionMeasure.SUM -> "Total " + metric.args.single().replace('_', ' ')
        QuestionMeasure.COUNT -> "Count entries"
        else -> error("Only period-based totals and counts support follow-ups")
    }

    fun rebind(
        designs: List<SavedDesign>, period: QuestionPeriod, today: LocalDate, weekStart: DayOfWeek,
    ): RecordQuery {
        require(isCurrent) { NO_QUESTION_FOLLOW_UP }
        val actual = requireNotNull(designs.singleOrNull { it.id == source.id }?.takeIf { it == source }) {
            "The previous app changed or is unavailable. Ask a full question to choose a source."
        }
        val options = recordQueries(listOf(actual), intent.copy(period = period), today, weekStart)
        val compatible = options.choices.filter {
            it.metric == metric && (period == QuestionPeriod.ALL || dateField == null || it.dateField == dateField)
        }
        return requireNotNull(compatible.singleOrNull()) {
            when {
                options.missingDates -> "The previous app has no matching date field for that period."
                compatible.size > 1 -> "The previous answer did not choose a date field. Ask a full question to choose one."
                else -> "The previous calculation is unavailable. Ask a full question to review it again."
            }
        }
    }

    companion object {
        fun fromAnswer(query: RecordQuery, answeredAt: TimeMark, previous: QuestionFollowUp?): QuestionFollowUp? {
            if (query.intent.measure.reportPeriod != null) return null
            return QuestionFollowUp(query.source, query.intent, query.metric,
                query.dateField ?: previous?.dateField, answeredAt)
        }
    }
}
