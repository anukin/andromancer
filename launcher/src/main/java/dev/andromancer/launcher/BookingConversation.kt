package dev.andromancer.launcher

import java.time.LocalDate
import kotlin.time.TimeMark

/** Only the successful result may supply a short-lived target. No name, fee, note or transcript. */
internal class BookingFollowUp(val reference: BookingReference, at: TimeMark) :
    QuestionContext(reference.source, at) {
    override val calculation = "Last appointment"
}

internal data class SavedBooking(
    val source: SavedDesign,
    val request: BookingRequest,
    val choice: BookingChoice,
    val result: BookingReference,
    val widgetCurrent: Boolean,
)

internal class BookingResult(val receipt: SavedBooking, at: TimeMark) : QuestionStep.Result {
    private val context = if (receipt.request.operation == BookingOperation.CANCEL) null
        else BookingFollowUp(receipt.result, at)
    override val followUp get() = context?.takeIf { it.isCurrent }
}

internal sealed interface BookingStep : QuestionStep {
    val title: String
    fun revoke() {}

    class Access(
        val options: List<SavedDesign>, val selected: SavedDesign?, val request: BookingRequest, val plannedOn: LocalDate,
    ) : BookingStep {
        override val title = if (selected == null) "Choose an appointment book" else "Review access"
    }

    class Lookup(val permit: BookingLookupPermit) : BookingStep {
        override val title = "Checking the book"
        override fun revoke() = permit.revoke()
    }

    class Preview(val review: BookingReview, val selected: BookingChoice?, val plannedOn: LocalDate) : BookingStep {
        override val title = when {
            review.choices.isEmpty() -> "No appointments found"
            selected == null -> "Choose a match"
            selected.unchanged(review.request) -> "No change needed"
            !selected.free -> "Time unavailable"
            else -> "Review change"
        }
        override fun revoke() = review.revoke()
    }

    class Saving(val confirmation: BookingConfirmation) : BookingStep {
        override val title = "Saving appointment…"
        override fun revoke() = confirmation.revoke()
    }
}

internal fun NamedBookingRequest.access(designs: List<SavedDesign>, today: LocalDate, preferred: PreferredBook? = null): BookingStep.Access {
    val reference = request.reference
    val options = if (reference == null) appointmentBooks(designs, title, preferred) else {
        require(title == null && designs.singleOrNull { it.id == reference.source.id } == reference.source) {
            NO_BOOKING_REFERENCE
        }
        listOf(reference.source)
    }
    require(request.day == null || request.day >= today) { "Choose today or a future date." }
    options.forEach { request.checked(it) }
    return BookingStep.Access(options, options.singleOrNull(), request, today)
}
