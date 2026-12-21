package dev.andromancer.launcher

import android.content.Context
import android.content.SharedPreferences
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** Preference and reminder targets never follow a name or silently adopt a newer revision. */
internal data class InvoiceTarget(val id: Long, val revision: Int) {
    constructor(source: SavedDesign) : this(source.id, source.revision)
    init {
        require(id > 0 && revision > 0) { "Choose a saved invoice app." }
    }

    fun matches(source: SavedDesign) = id == source.id && revision == source.revision
}

private fun nextOccurrence(weekday: DayOfWeek, time: LocalTime, now: ZonedDateTime): Instant {
    val day = now.toLocalDate().with(TemporalAdjusters.nextOrSame(weekday))
    // Reconstruct local time each week. atZone shifts a nonexistent hour through the spring
    // gap and selects the first occurrence of a repeated hour in autumn.
    val candidate = day.atTime(time).atZone(now.zone)
    return if (candidate.isAfter(now)) candidate.toInstant()
        else day.plusWeeks(1).atTime(time).atZone(now.zone).toInstant()
}

internal data class InvoiceReminder(
    val target: InvoiceTarget, val weekday: DayOfWeek, val time: LocalTime,
    val zone: ZoneId, val due: Instant,
) {
    init {
        val date = due.atZone(zone).toLocalDate()
        require(time.second == 0 && time.nano == 0 && date.dayOfWeek == weekday &&
            date.atTime(time).atZone(zone).toInstant() == due) { "Check the reminder date and time." }
    }

    fun isDue(now: Instant = Instant.now()) = !due.isAfter(now)

    fun describe(): String {
        val day = weekday.name.lowercase().replaceFirstChar { it.uppercase() }
        val local = due.atZone(zone)
        return "Follow up on unpaid invoices\nEvery $day at $time · " + zone.id +
            "\nDue " + local.toLocalDate() + " at " + local.toLocalTime()
    }
}

internal sealed interface InvoiceReminderRequest {
    data class Remember(val title: String) : InvoiceReminderRequest
    data object Forget : InvoiceReminderRequest
    data object ShowApp : InvoiceReminderRequest
    data object ShowReminders : InvoiceReminderRequest
    data object Cancel : InvoiceReminderRequest
    data class Weekly(val title: String?, val weekday: DayOfWeek, val time: LocalTime,
        val expected: InvoiceTarget? = null) : InvoiceReminderRequest {
        fun plan(source: SavedDesign, now: ZonedDateTime = ZonedDateTime.now()) =
            InvoiceReminder(InvoiceTarget(source), weekday, time, now.zone, nextOccurrence(weekday, time, now))
    }
}

private const val REMINDER_HINT =
    "Try “Remind me every Monday at 09:00 to follow up on unpaid invoices in Invoice status”."
private const val APP_HINT = "Try “Remember Invoice status as my invoice app”."
private val rememberInvoice = Regex("""remember (.+) as my invoice app""", RegexOption.IGNORE_CASE)
private val invoiceTitle = Regex("""[A-Za-z][A-Za-z0-9 '-]{0,47}(?: · #[1-9][0-9]{0,18})?""")
private val followUp = Regex(
    """remind me (?:every ([a-z]+)|weekly)(?: at ([0-9]{1,2}(?::[0-9]{2})?(?: ?[ap]m)?))? """ +
        """to follow[ -]up on (?:my |the )?unpaid invoices(?: in (.+))?""",
    RegexOption.IGNORE_CASE,
)

private fun reminderTime(value: String): LocalTime {
    if (value.isEmpty()) return LocalTime.of(9, 0)
    val clock = value.lowercase().replace(" ", "")
    val marker = clock.takeLast(2).takeIf { it == "am" || it == "pm" }
    val parts = clock.removeSuffix(marker.orEmpty()).split(':')
    val hours = parts.first().toInt()
    val minutes = parts.getOrNull(1)?.toInt() ?: 0
    require(minutes in 0..59) { REMINDER_HINT }
    if (marker == null) {
        require(parts.size == 2 && hours in 0..23) { REMINDER_HINT }
        return LocalTime.of(hours, minutes)
    }
    require(hours in 1..12) { REMINDER_HINT }
    return LocalTime.of(hours % 12 + if (marker == "pm") 12 else 0, minutes)
}

/** A name suffix is optional. Resolve it against saved designs before asking to save the plan. */
internal fun parseInvoiceReminder(input: String): InvoiceReminderRequest? {
    val text = input.trim().trimEnd('.', '?', '!').replaceFirst(Regex("^please,? +", RegexOption.IGNORE_CASE), "")
    val key = text.lowercase()
    when (key) {
        "forget my invoice app" -> return InvoiceReminderRequest.Forget
        "show my invoice app", "what is my invoice app" -> return InvoiceReminderRequest.ShowApp
        "reminders", "show reminders", "show my reminders", "show invoice reminders" ->
            return InvoiceReminderRequest.ShowReminders
        "cancel reminder", "cancel my reminder", "cancel invoice reminder", "cancel my invoice reminder" ->
            return InvoiceReminderRequest.Cancel
    }
    if (key.startsWith("remember my default list is ")) return null
    if (key.startsWith("remember ") && "invoice app" in key) {
        val title = requireNotNull(rememberInvoice.matchEntire(text)) { APP_HINT }.groupValues[1]
        require(title == title.trim() && invoiceTitle.matches(title)) { APP_HINT }
        return InvoiceReminderRequest.Remember(title)
    }
    if (!key.startsWith("remind me ") || "unpaid" !in key) return null
    require(input.length <= 512 && text.isDisplayText(512)) { REMINDER_HINT }
    val (day, clock, title) = requireNotNull(followUp.matchEntire(text)) { REMINDER_HINT }.destructured
    val weekday = if (day.isEmpty() || day.equals("week", true)) DayOfWeek.MONDAY
        else requireNotNull(DayOfWeek.values().singleOrNull { it.name.equals(day, true) }) { REMINDER_HINT }
    require(title.isEmpty() || (title == title.trim() && invoiceTitle.matches(title))) { REMINDER_HINT }
    return InvoiceReminderRequest.Weekly(title.takeIf { it.isNotEmpty() }, weekday, reminderTime(clock))
}

private fun InvoiceTarget.encode() = "$id|$revision"

private fun InvoiceReminder.encode() = target.encode() + "|$weekday|$time|" + zone.id + "|" + due

/**
 * Only two private settings. The reminder has no alarm, callback, report result or access to
 * records. Reading it leaves overdue work visible until the user acknowledges that occurrence.
 */
internal class InvoiceReminders(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("invoice-reminders", Context.MODE_PRIVATE))

    private companion object {
        const val APP = "preferred"
        const val WEEKLY = "weekly"
        val lock = Any()
    }

    private fun <T> read(key: String, message: String, decode: (String) -> T): T? {
        val value = prefs.all[key] ?: return null
        require(value is String && value.length in 1..256) { message }
        return try {
            decode(value)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException(message)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException(message)
        }
    }

    private fun write(key: String, value: String?) {
        val edit = prefs.edit()
        if (value == null) edit.remove(key) else edit.putString(key, value)
        check(edit.commit()) { "Could not save the invoice setting." }
    }

    fun preferred(): InvoiceTarget? = synchronized(lock) {
        read(APP, "Choose your invoice app again or say “Forget my invoice app”.") { raw ->
            val fields = raw.split('|')
            require(fields.size == 2)
            InvoiceTarget(fields[0].toLong(), fields[1].toInt()).also { require(it.encode() == raw) }
        }
    }

    fun remember(target: InvoiceTarget) = synchronized(lock) { write(APP, target.encode()) }

    fun forget() = synchronized(lock) { write(APP, null) }

    fun reminder(): InvoiceReminder? = synchronized(lock) {
        read(WEEKLY, "Invalid reminder. Say “Cancel reminder” and set it again.") { raw ->
            val fields = raw.split('|')
            require(fields.size == 6)
            InvoiceReminder(InvoiceTarget(fields[0].toLong(), fields[1].toInt()),
                DayOfWeek.valueOf(fields[2]), LocalTime.parse(fields[3]), ZoneId.of(fields[4]),
                Instant.parse(fields[5])).also { require(it.encode() == raw) }
        }
    }

    fun save(reminder: InvoiceReminder, now: Instant = Instant.now()) = synchronized(lock) {
        require(!prefs.contains(WEEKLY)) { "Cancel the current reminder before saving another." }
        require(reminder.due == nextOccurrence(reminder.weekday, reminder.time, now.atZone(reminder.zone))) {
            "The scheduled time changed. Review a new reminder."
        }
        write(WEEKLY, reminder.encode())
    }

    fun advance(expected: InvoiceReminder, now: Instant = Instant.now()): InvoiceReminder = synchronized(lock) {
        require(reminder() == expected && expected.isDue(now)) { "Check the current reminder again." }
        val next = expected.copy(due = nextOccurrence(expected.weekday, expected.time, now.atZone(expected.zone)))
        write(WEEKLY, next.encode())
        next
    }

    fun cancel() = synchronized(lock) {
        require(prefs.contains(WEEKLY)) { "No invoice reminder is saved." }
        write(WEEKLY, null)
    }

    fun removeForApp(id: Long) = synchronized(lock) {
        prefs.removeKeys(buildList {
            if (preferred()?.id == id) add(APP)
            if (reminder()?.target?.id == id) add(WEEKLY)
        })
    }
}
