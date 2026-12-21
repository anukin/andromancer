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
import java.time.format.DateTimeFormatter
import java.util.Locale

private val appointmentDate = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)
private val AppointmentQuery.scope: String get() = when (measure) {
    AppointmentMeasure.COUNT -> "All appointments on this day except cancellations, including completed and missed visits."
    AppointmentMeasure.NEXT -> if (upcoming) "The first booked start from this minute onward, including later days."
        else "The first remaining booked start on this day, including the current minute."
    AppointmentMeasure.FREE -> "Availability for the book’s default appointment length on this day."
    AppointmentMeasure.FEES -> "Completed appointments on this day and the sum of their fees."
}

@Composable
private fun AppointmentDetails(query: AppointmentQuery) {
    Detail("Source", query.source.label() + " · Version " + query.source.revision)
    Detail(if (query.upcoming) "From" else "Day", query.day.format(appointmentDate))
    if (query.measure == AppointmentMeasure.FREE) {
        query.minute?.let { Detail("Requested start", bookingTime(it)) }
        query.source.definition.appointments?.minutes?.let { Detail("Duration", "$it minutes") }
    }
    Detail("Scope", query.scope)
}

@Composable
internal fun AppointmentAccess(choices: List<AppointmentQuery>, selected: AppointmentQuery?,
    select: (AppointmentQuery) -> Unit, change: () -> Unit, allow: () -> Unit,
    edit: () -> Unit, cancel: () -> Unit) {
    if (selected == null) {
        Text("Choose one appointment book. No appointments have been read.", color = Soft, lineHeight = 22.sp)
        for (choice in choices) {
            OutlinedButton(onClick = { select(choice) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(choice.source.label() + " · Version " + choice.source.revision)
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(selected.title, color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            AppointmentDetails(selected)
        }
        if (choices.size > 1) TextButton(onClick = change) { Text("Change source") }
        Text("Allow one local calculation. Results stay on this screen. This won’t save a permission or change any appointments.",
            color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        Button(onClick = allow, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Allow once") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = edit) { Text("Edit question") }
        TextButton(onClick = cancel) { Text("Cancel") }
    }
}

@Composable
internal fun AppointmentResult(answer: AppointmentAnswer) {
    val query = answer.query
    val value = when (query.measure) {
        AppointmentMeasure.COUNT -> answer.count.toString()
        AppointmentMeasure.NEXT -> answer.next?.let(::bookingTime) ?: if (query.upcoming) "No upcoming visits" else "None"
        AppointmentMeasure.FREE -> if (query.minute == null) answer.next?.let(::bookingTime) ?: "None"
            else when (answer.free) { true -> "Available"; false -> "Not available"; null -> "Unavailable" }
        AppointmentMeasure.FEES -> answer.cents?.let(::bookMoney) ?: "Unavailable"
    }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(query.title, color = Soft, fontWeight = FontWeight.Medium)
        Text(value, color = Mint, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (query.upcoming) answer.nextDay?.let { Text(it.format(appointmentDate), color = White, fontSize = 18.sp) }
        if (query.measure == AppointmentMeasure.FEES) Text(when (answer.count) {
            0 -> "No completed appointments"
            1 -> "1 completed appointment"
            else -> "${answer.count} completed appointments"
        }, color = Soft)
        HorizontalDivider(color = Hairline)
        AppointmentDetails(query)
    }
}
