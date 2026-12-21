package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.ZoneId

@Composable
internal fun RoutineEditor(work: Workspace, preset: RoutineCommand.Schedule?, original: Routine?,
    review: (RoutineTime, SavedDesign?, SavedDesign?) -> Unit, back: () -> Unit) {
    val books = work.apps.filter { it.definition.appointments != null }
    val invoices = work.apps.filter { it.acceptsUnpaidReview() }
    var appointments by remember { mutableStateOf(preset?.appointments ?: false) }
    var unpaid by remember { mutableStateOf(preset?.unpaid ?: false) }
    var book by remember { mutableStateOf(original?.book ?: books.singleOrNull()) }
    var invoice by remember { mutableStateOf(original?.invoices ?: invoices.singleOrNull()) }
    var weekday by remember { mutableStateOf(preset?.time?.weekday) }
    var time by remember { mutableStateOf(preset?.time?.minute?.let { bookingTime(it) } ?: "09:00") }
    var error by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val selectedBook = book?.takeIf { it in books }
    val selectedInvoice = invoice?.takeIf { it in invoices }
    ToolPage("Set up routine", work, back = back, issue = error ?: work.error) {
        Text("When", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Box {
            ToolButton(weekday?.let { "Every " + it.name.lowercase().replaceFirstChar(Char::uppercaseChar) } ?: "Every day", enabled = !work.saving) { expanded = true }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("Every day") }, onClick = { weekday = null; expanded = false })
                for (day in DayOfWeek.entries) DropdownMenuItem(
                    text = { Text("Every " + day.name.lowercase().replaceFirstChar(Char::uppercaseChar)) },
                    onClick = { weekday = day; expanded = false })
            }
        }
        OutlinedTextField(time, { time = it }, label = { Text("Time (HH:mm)") }, singleLine = true,
            enabled = !work.saving, modifier = Modifier.fillMaxWidth())
        Text("Time zone · ${ZoneId.systemDefault().id}. The routine keeps this zone.", color = Soft, lineHeight = 22.sp)
        Text("What to review", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = appointments, onCheckedChange = { appointments = it }, enabled = !work.saving)
            Text("Tomorrow’s appointments", color = White)
        }
        if (appointments) {
            if (books.isEmpty()) Text("No appointment book is available. Create one or turn off this topic.", color = Soft)
            else ToolCard {
                Text("Appointment book", color = Mint, fontWeight = FontWeight.Medium)
                for (option in books) ToolButton((if (selectedBook == option) "Selected · " else "Choose · ") + option.label() + " · Version ${option.revision}", enabled = !work.saving) { book = option }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = unpaid, onCheckedChange = { unpaid = it }, enabled = !work.saving)
            Text("Unpaid invoices", color = White)
        }
        if (unpaid) {
            if (invoices.isEmpty()) Text("No compatible invoice app is available. Create one or turn off this topic.", color = Soft)
            else ToolCard {
                Text("Invoice app", color = Mint, fontWeight = FontWeight.Medium)
                for (option in invoices) ToolButton((if (selectedInvoice == option) "Selected · " else "Choose · ") + option.label() + " · Version ${option.revision}", enabled = !work.saving) { invoice = option }
            }
        }
        Text("Open Andromancer to see when a review is due. Each read needs your approval.", color = Soft, lineHeight = 22.sp)
        ToolButton("Review routine", enabled = !work.saving, primary = true) {
            val match = Regex("([01][0-9]|2[0-3]):([0-5][0-9])").matchEntire(time)
            when {
                match == null -> error = "Enter a time in HH:mm format."
                !appointments && !unpaid -> error = "Choose at least one topic."
                appointments && selectedBook == null -> error = "Choose an appointment book or turn off appointments."
                unpaid && selectedInvoice == null -> error = "Choose an invoice app or turn off unpaid invoices."
                else -> {
                    error = null
                    val minute = match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
                    review(RoutineTime(minute, weekday), if (appointments) selectedBook else null, if (unpaid) selectedInvoice else null)
                }
            }
        }
        TextButton(onClick = back, enabled = !work.saving) { Text("Discard") }
    }
}
