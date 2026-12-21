package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val bookingDayFormat = DateTimeFormatter.ofPattern("EEEE, MMM d, uuuu", Locale.ENGLISH)
private fun bookingRange(day: LocalDate, start: Int, duration: Int) =
    day.format(bookingDayFormat) + " · " + bookingTime(start) + "–" + bookingTime(start + duration)
private val BookingOperation.actionLabel get() = when (this) {
    BookingOperation.BOOK -> "Book appointment"
    BookingOperation.MOVE -> "Move appointment"
    BookingOperation.EDIT -> "Edit appointment"
    BookingOperation.CANCEL -> "Cancel appointment"
}

@Composable
private fun BookingCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
internal fun BookingAccess(options: List<SavedDesign>, selected: SavedDesign?, request: BookingRequest,
    select: (SavedDesign?) -> Unit, allow: () -> Unit, edit: () -> Unit, cancel: () -> Unit) {
    if (selected == null) {
        Text("Choose one book. No appointments or profiles have been read.", color = Soft, lineHeight = 22.sp)
        for (option in options) OutlinedButton(onClick = { select(option) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(option.label() + " · Version " + option.revision)
        }
    } else {
        BookingCard {
            Text(request.operation.actionLabel, color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Detail("Book", selected.label() + " · Version " + selected.revision)
            val spec = requireNotNull(selected.definition.appointments)
            request.name?.let { Detail(spec.type.person, it) }
            request.day?.let { day ->
                val start = request.start
                val time = if (start == null) "Same start" else bookingTime(start)
                Detail("Requested time", day.format(bookingDayFormat) + " · " + time)
            }
            Text(when (request.operation) {
                BookingOperation.BOOK -> "Check for a matching profile and an opening for ${spec.minutes} minutes."
                BookingOperation.EDIT -> "Find the matching upcoming visits and check the service and fee. No payment is taken."
                else -> "Check the matching upcoming bookings and any requested time. Private notes stay out of the review."
            },
                color = Soft, lineHeight = 22.sp)
        }
        if (options.size > 1) TextButton(onClick = { select(null) }) { Text("Change source") }
        Text("Allow this lookup once on this device. Nothing changes until you review and confirm.",
            color = Soft, lineHeight = 22.sp)
        Button(onClick = allow, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Allow once") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = edit) { Text("Edit request") }
        TextButton(onClick = cancel) { Text("Dismiss") }
    }
}

@Composable
private fun BookingChoiceDetails(source: SavedDesign, request: BookingRequest, choice: BookingChoice, saved: Boolean = false) {
    val spec = requireNotNull(source.definition.appointments)
    val role = spec.type.person
    val visit = choice.visit
    val person = choice.personId?.let { " · #$it" }.orEmpty()
    Detail(role, choice.name + person)
    if (request.operation == BookingOperation.BOOK && choice.personId == null && choice.free) {
        Text(if (saved) "New profile created" else "A new profile will be created with this name.",
            color = Mint, fontSize = 15.sp, lineHeight = 20.sp)
    }
    if (visit != null) {
        val label = when {
            !saved -> "Current appointment"
            request.operation == BookingOperation.MOVE -> "Previous time"
            request.operation == BookingOperation.EDIT -> "Appointment"
            else -> "Cancelled visit"
        }
        Detail(label + " · #${visit.reference.visitId}", bookingRange(visit.day, visit.start, visit.duration))
    }
    val service = visit?.service ?: requireNotNull(request.service)
    val fee = visit?.cents ?: requireNotNull(request.cents)
    if (request.operation == BookingOperation.EDIT) {
        Detail(if (saved) "Before" else "Current service and fee", service + " · " + bookMoney(fee))
        Detail(if (saved) "Saved service and fee" else "Proposed service and fee",
            (request.service ?: service) + " · " + bookMoney(request.cents ?: fee))
        Text(if (choice.unchanged(request)) "The booking already has these details."
            else "The time and reminder stay the same. This only updates your book.", color = Soft)
    } else Detail(spec.type.service + " and fee", service + " · " + bookMoney(fee))
    if (request.rememberedPrice) Text("Using your saved service price.", color = Mint)
    if (request.operation != BookingOperation.CANCEL && request.day != null && choice.targetStart != null) {
        val duration = visit?.duration ?: spec.minutes
        Detail(if (saved) "Saved appointment" else "Proposed appointment", bookingRange(request.day, choice.targetStart, duration))
        when {
            choice.unchanged(request) -> Text("This appointment is already at that time. Choose a different day or start.", color = Soft)
            !choice.free -> Text("This time is not available. Edit the request to choose another time.", color = Soft)
        }
    }
    if (request.operation == BookingOperation.MOVE && visit != null) {
        Detail("Reminder", if (visit.remind) {
            if (saved) "Kept on for the new time" else "Will stay on for the new time"
        } else if (saved) "Remained off" else "Will remain off")
    }
    if (request.operation == BookingOperation.CANCEL) {
        Text(if (saved) "The cancelled appointment remains in the book’s history."
            else "The appointment will be cancelled and kept in the book’s history.", color = Soft, lineHeight = 22.sp)
    }
}

@Composable
internal fun BookingPreview(review: BookingReview, selected: BookingChoice?, select: (BookingChoice?) -> Unit,
    confirm: (BookingChoice) -> Unit, edit: () -> Unit, cancel: () -> Unit) {
    val choice = selected?.takeIf { it in review.choices }
    if (review.choices.isEmpty()) Text("No upcoming bookings matched this name. Check the spelling or open the appointment book.", color = Soft)
    else if (choice == null) {
        Text("Choose one match to review.", color = Mint)
        for (option in review.choices) {
            OutlinedButton(onClick = { select(option) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                val role = requireNotNull(review.source.definition.appointments).type.person
                Text(option.name + (option.personId?.let { " · $role #$it" } ?: " · New profile") +
                    (option.visit?.let { " · Appointment #${it.reference.visitId} · " + bookingRange(it.day, it.start, it.duration) } ?: ""))
            }
        }
    } else {
        BookingCard {
            Text(when (review.request.operation) {
                BookingOperation.BOOK -> "New appointment"
                BookingOperation.MOVE -> "Reschedule"
                BookingOperation.EDIT -> "Appointment details"
                BookingOperation.CANCEL -> "Cancellation"
            }, color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Detail("Book", review.source.label() + " · Version " + review.source.revision)
            BookingChoiceDetails(review.source, review.request, choice)
        }
        if (review.choices.size > 1) TextButton(onClick = { select(null) }) { Text("Choose another match") }
        if (choice.free && !choice.unchanged(review.request)) Button(onClick = { confirm(choice) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text(review.request.operation.actionLabel) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = edit) { Text("Edit request") }
        TextButton(onClick = cancel) { Text("Dismiss") }
    }
}

@Composable
internal fun BookingReceipt(receipt: SavedBooking) {
    BookingCard {
        Text(when (receipt.request.operation) {
            BookingOperation.BOOK -> "Appointment booked"
            BookingOperation.MOVE -> "Appointment moved"
            BookingOperation.EDIT -> "Appointment updated"
            BookingOperation.CANCEL -> "Appointment cancelled"
        }, color = Mint, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Detail("Book", receipt.source.label() + " · Version " + receipt.source.revision)
        BookingChoiceDetails(receipt.source, receipt.request, receipt.choice, saved = true)
        if (!receipt.widgetCurrent) Text("Home widget may need a refresh.", color = Soft)
    }
}
