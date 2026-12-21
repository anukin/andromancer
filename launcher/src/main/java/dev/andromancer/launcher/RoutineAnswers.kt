package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean

/** Schema-only check: exactly one safe unpaid query can be bound for this saved design. */
internal fun SavedDesign.acceptsUnpaidReview(): Boolean = try {
    definition.appointments == null && recordQueries(listOf(this),
        RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL), LocalDate.of(2000, 1, 1),
        DayOfWeek.MONDAY).choices.singleOrNull() != null
} catch (_: IllegalArgumentException) { false }

internal class RoutinePermit(
    val book: SavedDesign?,
    val invoices: SavedDesign?,
    val today: LocalDate,
) {
    private val available = AtomicBoolean(true)
    fun revoke() { available.set(false) }

    internal fun consume(): RoutinePermit {
        require(available.compareAndSet(true, false)) { "This routine review has expired. Review it again." }
        require(book != null || invoices != null) { "Choose an appointment book or invoice app." }
        require(book == null || book.definition.appointments != null) { "Choose a saved appointment book." }
        require(invoices == null || invoices.acceptsUnpaidReview()) { "Choose an invoice app with a date, amount and unpaid status." }
        return this
    }
}

internal data class RoutineAnswer(
    val tomorrow: LocalDate,
    val visits: Long?,
    val unpaidCount: Long?,
    val amount: String?,
)

/** Reads only the approved aggregate queries; it never loads or returns customer rows. */
internal fun AppStore.readRoutine(
    permit: RoutinePermit,
    now: LocalDateTime = LocalDateTime.now(),
): RoutineAnswer {
    val approved = permit.consume()
    return transaction(false) { computeRoutine(approved, now) }
}

private fun AppStore.computeRoutine(approved: RoutinePermit, now: LocalDateTime): RoutineAnswer {
    require(now.toLocalDate() == approved.today) { "The day changed. Review this routine again." }
    val tomorrow = approved.today.plusDays(1)

    val visits = approved.book?.let { source ->
        require(source.definition.appointments != null) { "Choose a saved appointment book." }
        val query = AppointmentQuery(source, AppointmentMeasure.COUNT, tomorrow).checked()
        readAppointments(AppointmentPermit(query), now).count.toLong()
    }
    val invoiceResult = approved.invoices?.let { source ->
        require(source.acceptsUnpaidReview()) { "Choose an invoice app with a date, amount and unpaid status." }
        val query = recordQueries(listOf(source), RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL),
            approved.today, DayOfWeek.MONDAY).choices.single()
        answer(RecordPermit(query))
    }
    // Construct only after both source reads succeed; no partial answer escapes on a failure.
    return RoutineAnswer(tomorrow, visits, invoiceResult?.entries?.toLong(), invoiceResult?.value ?:
        invoiceResult?.let { "0.00" })
}
