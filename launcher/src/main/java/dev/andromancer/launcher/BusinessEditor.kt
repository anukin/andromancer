package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun BusinessSummary(settings: BusinessSettings, work: Workspace, justBook: Boolean = false) {
    val hours = settings.hours
    if (!justBook) Detail("New book defaults", hours?.let { "${bookingTime(it.opens)}–${bookingTime(it.closes)} · ${it.minutes} minutes" } ?: "Not set")
    val selected = settings.book
    val book = selected?.let { target -> work.apps.singleOrNull { target.matches(it) } }
    Detail("Preferred book", if (selected == null) "Not set" else book?.label()?.plus(" · Version ${book.revision}")
        ?: "Saved book #${selected.id} · Version ${selected.revision} is unavailable or changed")
    if (!justBook) Detail("Service prices", if (settings.rates.isEmpty()) "None" else settings.rates.joinToString("\n") { "${it.service} · ${bookMoney(it.cents)}" })
}

@Composable
internal fun BusinessEditor(work: Workspace, original: BusinessSettings, preset: BusinessSettings?,
    save: (BusinessSettings) -> Unit, close: () -> Unit) {
    var value by remember { mutableStateOf(preset ?: original) }
    var reviewing by remember { mutableStateOf(preset != null) }
    var hoursOn by remember { mutableStateOf(value.hours != null) }
    var opens by remember { mutableStateOf(value.hours?.let { bookingTime(it.opens) } ?: "09:00") }
    var closes by remember { mutableStateOf(value.hours?.let { bookingTime(it.closes) } ?: "18:00") }
    var minutes by remember { mutableStateOf(value.hours?.minutes?.toString() ?: "30") }
    var service by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val books = work.apps.filter { it.definition.appointments != null }
    fun prepared(): BusinessSettings {
        require(service.isBlank() && price.isBlank()) { "Add or clear the unfinished service price first." }
        val hours = if (!hoursOn) null else {
            val start = parseBookingTime(opens)
            val end = parseBookingTime(closes)
            val duration = requireNotNull(minutes.toIntOrNull()) { "Enter an appointment duration in minutes." }
            BusinessHours(start, end, duration)
        }
        return value.copy(hours = hours)
    }
    ToolPage(if (reviewing) "Review business preferences" else "Business preferences", work,
        back = { if (reviewing) { reviewing = false; error = null } else close() }, issue = error ?: work.error) {
        if (reviewing) {
            Text("Current", color = Mint, fontWeight = FontWeight.Medium)
            ToolCard { BusinessSummary(original, work) }
            Text("Proposed", color = Mint, fontWeight = FontWeight.Medium)
            ToolCard { BusinessSummary(value, work) }
            Text("These preferences apply to new books and typed booking requests. Existing appointments stay unchanged.", color = Soft, lineHeight = 22.sp)
            ToolButton("Save preferences", enabled = value != original && !work.saving, primary = true) { save(value) }
            ToolButton("Edit preferences", enabled = !work.saving) { reviewing = false; error = null }
        } else {
            Text("Defaults for new appointment books", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = hoursOn, onCheckedChange = { hoursOn = it }, enabled = !work.saving)
                Text("Set opening hours and duration", color = White)
            }
            if (hoursOn) {
                OutlinedTextField(opens, { opens = it }, label = { Text("Opening time (HH:MM)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(closes, { closes = it }, label = { Text("Closing time (HH:MM)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(minutes, { minutes = it }, label = { Text("Appointment duration (minutes)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(BOOK_LIMIT, color = Soft, lineHeight = 21.sp)
            }
            Text("Preferred appointment book", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            BusinessSummary(value, work, justBook = true)
            ToolButton("No preferred book", enabled = !work.saving) { value = value.copy(book = null) }
            for (book in books) ToolButton((if (value.book == PreferredBook(book.id, book.revision)) "Selected · " else "Choose · ") + book.label() + " · Version ${book.revision}", enabled = !work.saving) {
                value = value.copy(book = PreferredBook(book.id, book.revision))
            }
            Text("Service prices", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Text("Exact single service names apply to typed new bookings. Up to 12 prices.", color = Soft, lineHeight = 22.sp)
            for (rate in value.rates) {
                ToolCard {
                    Text(rate.service + " · " + bookMoney(rate.cents), color = White)
                    Row { TextButton(onClick = { editing = rate.service; service = rate.service; price = bookMoney(rate.cents) }) { Text("Edit") }
                        TextButton(onClick = { value = value.copy(rates = value.rates - rate); if (editing == rate.service) { editing = null; service = ""; price = "" } }) { Text("Remove") } }
                }
            }
            OutlinedTextField(service, { service = it }, label = { Text("Service name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(price, { price = it }, label = { Text("Price") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            ToolButton(if (editing == null) "Add service price" else "Update service price", enabled = !work.saving) {
                try {
                    val name = validServiceName(service.trim())
                    require(name.isDisplayText(80) && !name.contains(',') && name.isNotBlank()) { "Enter one service name." }
                    val amount = bookingFee(price.also { require(it.isNotBlank()) { "Enter a price." } })
                    val remaining = value.rates.filterNot { it.service == editing }
                    require(remaining.size < MAX_SERVICE_RATES) { "Use at most 12 service prices." }
                    require(remaining.none { it.service.equals(name, ignoreCase = true) }) { "That service already has a price." }
                    value = value.copy(rates = remaining + ServiceRate(name, amount)); editing = null; service = ""; price = ""; error = null
                } catch (e: IllegalArgumentException) { error = e.message }
            }
            if (service.isNotEmpty() || price.isNotEmpty()) TextButton(onClick = { editing = null; service = ""; price = ""; error = null }) { Text("Clear entry") }
            ToolButton("Forget all business preferences", enabled = !work.saving) {
                value = BusinessSettings(); hoursOn = false; editing = null; service = ""; price = ""; error = null
            }
            ToolButton("Review changes", enabled = !work.saving, primary = true) {
                try { val next = prepared(); require(next != original) { "There are no changes to save." }; value = next; error = null; reviewing = true }
                catch (e: IllegalArgumentException) { error = e.message }
            }
        }
        TextButton(onClick = close, enabled = !work.saving) { Text("Discard and close") }
    }
}
