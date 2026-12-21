package dev.andromancer.launcher

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime

internal const val PREFERENCE_CHANGED = "The preferred invoice app changed. Choose it again or say “Forget my invoice app”."
internal const val REMINDER_CHANGED = "The reminder’s app changed. Say “Cancel reminder” and set it again."

internal data class InvoiceReply(val prompt: Prompt? = null, val message: String? = null)

private val unpaid = RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL)
private val followThem = Regex("""(?:please,? +)?remind me (.+) to follow[ -]up with them[.!?]?""",
    RegexOption.IGNORE_CASE)

internal fun reminderRequest(input: String, recentUnpaid: SavedDesign?): InvoiceReminderRequest? {
    val reference = followThem.matchEntire(input.trim()) ?: return parseInvoiceReminder(input)
    val source = requireNotNull(recentUnpaid) {
        "Name the report. Try “Remind me every Monday to follow up on unpaid invoices”."
    }
    val whenTo = reference.groupValues[1]
    val weekly = parseInvoiceReminder("Remind me $whenTo to follow up on unpaid invoices")
    require(weekly is InvoiceReminderRequest.Weekly && weekly.title == null) { "Choose one weekly reminder." }
    return weekly.copy(title = source.label(), expected = InvoiceTarget(source))
}

internal fun List<SavedDesign>.withPreferredInvoice(target: InvoiceTarget?): List<SavedDesign> {
    if (target == null) return this
    return listOf(requireNotNull(singleOrNull(target::matches)) { PREFERENCE_CHANGED })
}

/** Reads designs and two settings only. A due card never opens a record or a model on its own. */
internal class InvoiceFollowUps(
    private val settings: InvoiceReminders,
    private val clock: Clock,
    private val designs: () -> List<SavedDesign>,
) {
    private fun unpaidQueries(apps: List<SavedDesign>) =
        recordQueries(apps, unpaid, LocalDate.now(clock), DayOfWeek.MONDAY)

    private fun available(request: InvoiceReminderRequest): List<SavedDesign> {
        val list = designs()
        val (name, eligible) = when (request) {
            is InvoiceReminderRequest.Remember -> request.title to list.filter {
                it.definition.form?.pdf != null && invoiceIssue(it.definition) == null
            }
            is InvoiceReminderRequest.Weekly -> {
                val selected = when {
                    request.expected != null -> listOf(requireNotNull(list.singleOrNull(request.expected::matches)) {
                        "The previous invoice app changed. Ask about unpaid invoices again."
                    })
                    request.title != null -> list
                    else -> list.withPreferredInvoice(settings.preferred())
                }
                request.title to unpaidQueries(selected).choices.groupBy { it.source }
                    .filterValues { it.size == 1 }.keys.toList()
            }
            else -> error("No source required")
        }
        return eligible.filter { name == null || it.definition.title.equals(name, true) || it.label().equals(name, true) }
            .also {
                require(it.isNotEmpty()) {
                    if (request is InvoiceReminderRequest.Weekly)
                        "Choose a form with one invoice date and a payment status. Add a status with Edit app."
                    else "Check the saved invoice app name."
                }
            }
    }

    fun select(request: InvoiceReminderRequest, selected: SavedDesign? = null): InvoiceReply {
        val options = available(request)
        if (selected == null && options.size > 1) return InvoiceReply(Prompt.InvoiceChoice(request, options))
        val source = selected ?: options.single()
        require(source in options) { "The app changed. Ask again." }
        val plan = if (request is InvoiceReminderRequest.Weekly) {
            require(settings.reminder() == null) { "Cancel the current reminder before saving another." }
            request.plan(source, ZonedDateTime.now(clock))
        } else null
        return InvoiceReply(Prompt.InvoiceReview(source, plan))
    }

    fun confirm(review: Prompt.InvoiceReview): InvoiceReply {
        val app = review.source
        require(app in designs()) { "The app changed. Ask again." }
        val reminder = review.reminder
        if (reminder == null) {
            require(app.definition.form?.pdf != null && invoiceIssue(app.definition) == null)
            settings.remember(InvoiceTarget(app))
            return InvoiceReply(message = "Memory\nPreferred invoice app · " + app.label())
        }
        require(reminder.target.matches(app) && unpaidQueries(listOf(app)).choices.size == 1) { REMINDER_CHANGED }
        settings.save(reminder, clock.instant())
        return InvoiceReply(message = "Reminder saved\n" + app.label() + "\n" + reminder.describe() +
            "\nShown inside Andromancer. Say “Show reminders” or “Cancel reminder”.")
    }

    fun describePreference(): String? {
        val preferred = settings.preferred() ?: return null
        val saved = designs().singleOrNull(preferred::matches)
        return if (saved == null) PREFERENCE_CHANGED else "Preferred invoice app · " + saved.label()
    }

    fun handle(request: InvoiceReminderRequest): InvoiceReply {
        val result = when (request) {
            is InvoiceReminderRequest.Remember, is InvoiceReminderRequest.Weekly -> return select(request)
            InvoiceReminderRequest.ShowApp -> "Memory\n" + (describePreference() ?: "No preferred invoice app.")
            InvoiceReminderRequest.Forget -> {
                settings.forget()
                "Memory\nInvoice preference forgotten. Reminders are managed separately."
            }
            InvoiceReminderRequest.ShowReminders -> {
                val reminder = settings.reminder()
                if (reminder == null) "Reminders\nNo invoice reminder is saved."
                else {
                    val name = designs().singleOrNull(reminder.target::matches)?.label() ?: REMINDER_CHANGED
                    "Reminders\n$name\n" + reminder.describe() + "\nShown inside Andromancer only."
                }
            }
            InvoiceReminderRequest.Cancel -> {
                settings.cancel()
                "Reminders\nInvoice reminder cancelled."
            }
        }
        return InvoiceReply(message = result)
    }

    fun reviewDue(expected: InvoiceReminder): QueryOptions {
        require(settings.reminder() == expected && expected.isDue(clock.instant())) { "Check the current reminder." }
        val source = requireNotNull(designs().singleOrNull(expected.target::matches)) { REMINDER_CHANGED }
        return unpaidQueries(listOf(source)).also { require(it.choices.size == 1) { REMINDER_CHANGED } }
    }
}
