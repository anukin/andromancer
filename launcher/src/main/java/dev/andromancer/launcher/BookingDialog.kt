package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun BookEditor(
    work: Workspace, app: SavedApp, spec: AppointmentSpec, dialog: BookDialog, day: LocalDate,
    show: (BookDialog?) -> Unit, person: (Profile) -> Unit, saved: (LocalDate) -> Unit,
) {
    val enabled = !work.saving && work.current === app && work.deleteReview == null
    val close = { if (enabled) show(null) }
    val noun = spec.type.person.lowercase()
    val heading = when (dialog) {
        is BookDialog.Person -> if (dialog.profile == null) "New $noun" else "Edit profile"
        is BookDialog.Slot -> if (dialog.existing == null) "Book appointment" else "Edit appointment"
        is BookDialog.Details -> "Appointment"
        is BookDialog.Finish -> when (dialog.outcome) {
            VisitStatus.CANCELLED -> "Cancel appointment?"
            VisitStatus.COMPLETED -> "Mark completed?"
            VisitStatus.MISSED -> "Mark missed?"
            else -> error("Invalid outcome")
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().widthIn(max = 520.dp).padding(16.dp).imePadding(),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(heading, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = close, enabled = enabled) { Text("Close") }
                }
                work.error?.let { Text(it, color = Color(0xffffd4ad),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                key(dialog) {
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (dialog) {
                            is BookDialog.Person -> {
                                var name by remember { mutableStateOf(dialog.profile?.name.orEmpty()) }
                                var note by remember { mutableStateOf(dialog.profile?.note.orEmpty()) }
                                if (dialog.book) Text("Save a profile first. Then choose the visit details.", color = Soft)
                                BookField("${spec.type.person} name", name, enabled, 80) { name = it }
                                BookField("Private note (optional)", note, enabled, 160) { note = it }
                                Button(enabled = enabled && name.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                                    val change = BookChange.Person(dialog.profile?.id, name.trim(), note.trim())
                                    work.bookChange(app, change) { id ->
                                        val profile = Profile(id, change.name, change.note)
                                        if (dialog.book) show(BookDialog.Slot(profile)) else person(profile)
                                    }
                                }) { Text(if (dialog.book) "Save and continue" else "Save profile") }
                            }
                            is BookDialog.Slot -> SlotEditor(work, app, spec, dialog, day, enabled, show, saved)
                            is BookDialog.Details -> {
                                val visit = dialog.visit
                                VisitSummary(visit)
                                TextButton(onClick = { person(visit.person) }, enabled = enabled) { Text("Open profile") }
                                if (visit.status == VisitStatus.BOOKED) {
                                    if (visit.remind) Text("In-app reminder on", color = Mint)
                                    Button(onClick = { show(BookDialog.Slot(visit.person, visit)) }, enabled = enabled,
                                        modifier = Modifier.fillMaxWidth()) { Text("Edit or reschedule") }
                                    OutlinedButton(onClick = {
                                        show(null)
                                        work.showTool(CheckoutTool.fromBook(app, visit))
                                    }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                                        Text("Complete and invoice")
                                    }
                                    for ((outcome, action) in listOf(VisitStatus.COMPLETED to "Mark completed",
                                        VisitStatus.MISSED to "Mark missed", VisitStatus.CANCELLED to "Cancel appointment")) {
                                        OutlinedButton(enabled = enabled, onClick = { show(BookDialog.Finish(visit, outcome)) },
                                            modifier = Modifier.fillMaxWidth()) { Text(action) }
                                    }
                                }
                            }
                            is BookDialog.Finish -> {
                                val visit = dialog.visit
                                VisitSummary(visit)
                                Text(when (dialog.outcome) {
                                    VisitStatus.COMPLETED -> "Adds ${visit.fee} to completed fees."
                                    VisitStatus.CANCELLED -> "Frees this time and keeps the cancelled visit in history."
                                    else -> "Counts as a missed visit. No fee is added."
                                } + " This is final.", color = Soft)
                                Button(enabled = enabled, modifier = Modifier.fillMaxWidth(), onClick = {
                                    work.bookChange(app, BookChange.Finish(visit.id, dialog.outcome)) { saved(visit.day) }
                                }) { Text(if (dialog.outcome == VisitStatus.CANCELLED) "Confirm cancellation" else "Confirm outcome") }
                                TextButton(enabled = enabled, onClick = { show(BookDialog.Details(visit)) }) { Text("Go back") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisitSummary(visit: Visit) {
    Text(visit.person.label, style = MaterialTheme.typography.titleMedium)
    Text("${visit.day.bookLabel()} · ${visit.range}")
    Text("${visit.service} · ${visit.fee} · ${visit.status.label}", color = Soft)
}

@Composable
private fun BookField(
    label: String, value: String, enabled: Boolean, limit: Int,
    type: KeyboardType = KeyboardType.Text, change: (String) -> Unit,
) {
    OutlinedTextField(value = value, onValueChange = { if (it.length <= limit) change(it) }, label = { Text(label) },
        enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = type))
}

@Composable
private fun SlotEditor(
    work: Workspace, app: SavedApp, spec: AppointmentSpec, dialog: BookDialog.Slot,
    initial: LocalDate, enabled: Boolean, show: (BookDialog?) -> Unit, saved: (LocalDate) -> Unit,
) {
    val visit = dialog.existing
    var profile by remember { mutableStateOf(dialog.profile) }
    var date by remember { mutableStateOf(visit?.day ?: initial) }
    var picking by remember { mutableStateOf(false) }
    var service by remember { mutableStateOf(visit?.service.orEmpty()) }
    var minutes by remember { mutableStateOf((visit?.minutes ?: spec.minutes).toString()) }
    var fee by remember { mutableStateOf(visit?.fee.orEmpty()) }
    var time by remember { mutableStateOf(visit?.let { bookingTime(it.start) }.orEmpty()) }
    var remind by remember { mutableStateOf(visit?.remind ?: false) }
    var invalid by remember { mutableStateOf<String?>(null) }
    val person = profile
    if (person == null) {
        var search by remember { mutableStateOf("") }
        var offset by remember { mutableIntStateOf(0) }
        BookSearch(spec, search, enabled) { search = it; offset = 0 }
        val rows = bookRead(work, app, search, offset) { profiles(search, offset) }
        OutlinedButton(onClick = { show(BookDialog.Person(null, true)) }, enabled = enabled) {
            Text("New ${spec.type.person.lowercase()}")
        }
        rows?.let {
            if (it.rows.isEmpty()) Text("No matching profiles.", color = Soft)
            it.rows.forEach { item ->
                TextButton(onClick = { profile = item }, enabled = enabled) { Text(item.label) }
            }
            BookPages(offset, it.more, enabled) { next -> offset = next }
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(person.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (visit == null) TextButton(onClick = { profile = null }, enabled = enabled) { Text("Change") }
    }
    BookField(spec.type.service, service, enabled, 80) { service = it }
    OutlinedButton(onClick = { picking = !picking }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("Date · ${date.bookLabel()}")
    }
    if (picking) {
        MonthPicker(date, emptySet(), enabled) {
            if (YearMonth.from(it) == YearMonth.from(date)) picking = false
            date = it
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) { BookField("Start (HH:mm)", time, enabled, 5) { time = it } }
        Box(Modifier.weight(1f)) {
            BookField("Minutes", minutes, enabled, 3, KeyboardType.Number) { minutes = it }
        }
    }
    val length = minutes.toIntOrNull() ?: 0
    val schedule = bookRead(work, app, date) { available(date) }
    if (schedule != null) {
        val choices = schedule.times(spec, length, visit?.id)
        val start = runCatching { parseBookingTime(time) }.getOrNull()
        val hint = when {
            length !in 15..480 || length % 15 != 0 -> BOOK_LIMIT
            choices.isEmpty() -> "No open times for this duration."
            start != null && start !in choices -> "Unavailable. Choose an open time."
            start != null -> "Available · Ends at ${bookingTime(start + length)}"
            else -> "Available starts · Swipe for later times"
        }
        Text(hint, color = if (start != null && start in choices) Mint else Soft)
        if (choices.isNotEmpty()) {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(choices.size) { i ->
                    val at = choices[i]
                    FilterChip(selected = at == start, enabled = enabled, onClick = { time = bookingTime(at) },
                        label = { Text(bookingTime(at)) })
                }
            }
        }
    }
    BookField("Fee (optional)", fee, enabled, 10, KeyboardType.Decimal) { fee = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = remind, enabled = enabled, onCheckedChange = { remind = it },
            modifier = Modifier.semantics { contentDescription = "In-app reminder" })
        Text("Show the next reminder when this app is open.", color = Soft, style = MaterialTheme.typography.bodyMedium)
    }
    invalid?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    Button(modifier = Modifier.fillMaxWidth(), enabled = enabled && schedule != null, onClick = {
        try {
            val change = BookChange.Slot(visit?.id, person.id, date, parseBookingTime(time), length,
                service.trim(), bookingFee(fee), remind)
            change.validate(spec)
            require(schedule != null && schedule.free(change.start, length, visit?.id)) { SLOT_BUSY }
            invalid = null
            work.bookChange(app, change) { saved(date) }
        } catch (e: IllegalArgumentException) {
            invalid = e.message
        }
    }) { Text(if (visit == null) "Save appointment" else "Save changes") }
}
