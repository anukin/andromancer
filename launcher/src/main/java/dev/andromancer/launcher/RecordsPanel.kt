package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

private fun String.label() = replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun RecordInput(
    title: String, type: ArgumentType, value: String, enabled: Boolean, update: (String) -> Unit
) {
    val label = if (type == ArgumentType.DATE) "$title (YYYY-MM-DD)" else title
    OutlinedTextField(
        value = value, onValueChange = { if (it.length <= MAX_ITEM_LENGTH) update(it) },
        enabled = enabled, singleLine = true, shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType =
            if (type == ArgumentType.DECIMAL) KeyboardType.Decimal else KeyboardType.Text),
        label = { Text(label) }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = title }
    )
}

@Composable
internal fun RecordsPanel(design: Definition, data: AppData, work: Workspace, preview: Boolean) {
    if (isPeriodTracker(design)) {
        CyclePanel(data, work, preview)
        return
    }
    val enabled = !preview && !work.saving
    val focus = LocalFocusManager.current
    val fields = design.fields
    val numbers = fields.filter { it.type == ArgumentType.DECIMAL }
    val compact = design.layout == "compact"
    var filters by remember { mutableStateOf<Record>(emptyMap()) }
    var editingFilters by remember { mutableStateOf(false) }
    val app = work.current?.takeIf { it.overview != null }
    val count = app?.overview?.count ?: data.records.size
    val read = app?.let { readEntries(work, it, filters = filters) }
    val rows = remember(data.records, filters, read) {
        if (read == null) filterRecords(fields, data.records, filters).asReversed()
        else read.value?.rows.orEmpty().map { it.value }
    }
    val matches = read?.value?.total ?: rows.size

    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (filters.isEmpty()) "All records" else "Filtered records", color = Soft,
                modifier = Modifier.weight(1f))
            if (filters.isNotEmpty()) {
                TextButton(onClick = { filters = emptyMap(); editingFilters = false }, enabled = enabled) {
                    Text("Clear")
                }
            }
            OutlinedButton(onClick = { editingFilters = !editingFilters }, enabled = enabled) {
                Text(if (editingFilters) "Cancel" else "Filter")
            }
        }
        if (filters.isNotEmpty()) {
            Text(filters.entries.joinToString("  ·  ") { (key, value) ->
                val field = key.substringAfter('.').label()
                val operator = when (key.substringBefore('.')) {
                    "from" -> "from "
                    "to" -> "to "
                    else -> ""
                }
                "$field $operator$value"
            }, color = Soft)
        }
        if (read != null && read.value == null) read.Status() else {
            for (field in numbers) {
                val sum = if (read == null) total(rows, field.name) else read.value?.sums?.get(field.name) ?: "Unavailable"
                Text("Total ${field.name}", color = Mint, fontSize = 14.sp)
                Text(sum, fontWeight = FontWeight.Medium, fontSize = 36.sp, lineHeight = 40.sp, color = White)
            }
            Text(if (matches == 1) "1 entry" else "$matches entries", color = Soft)
        }
    }

    var entry by remember(count) { mutableStateOf(fields.associate {
        it.name to if (it.type == ArgumentType.DATE) LocalDate.now().toString() else ""
    }) }
    if (editingFilters) {
        var draft by remember { mutableStateOf(filters) }
        var error by remember { mutableStateOf<String?>(null) }
        for ((name, type) in fields) {
            val operators = if (type == ArgumentType.DATE) listOf("from", "to") else listOf("eq")
            for (operator in operators) {
                val key = "$operator.$name"
                val label = if (operator == "eq") name.label() else "${name.label()} $operator"
                RecordInput(label, type, draft[key].orEmpty(), enabled) { draft = draft + (key to it) }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = {
            focus.clearFocus()
            val next = draft.filterValues { it.isNotBlank() }
            try {
                normalizeFilters(fields, next)
                filters = next
                editingFilters = false
            } catch (invalid: IllegalArgumentException) {
                error = invalid.message
            }
        }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Apply filters") }
    } else if (filters.isEmpty()) {
        if (count < MAX_STORED_ROWS) {
            for ((name, type) in fields) {
                RecordInput(name.label(), type, entry.getValue(name), enabled) { entry = entry + (name to it) }
            }
            Button(onClick = { focus.clearFocus(); work.act("insert", entry) },
                enabled = enabled && entry.values.none { it.isBlank() },
                modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Add entry") }
        } else Text("Tracker full", color = Soft)
    }

    if (read != null && read.value == null) return
    if (matches == 0) {
        Text(if (filters.isEmpty()) "No entries yet" else "No matching entries", color = Soft)
    }
    TrackerRows(work, preview, rows, matches, filters) { row ->
        Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 16.dp)) {
            for ((name, type) in fields) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(name.label(), color = Soft, modifier = Modifier.weight(1f))
                    Text(row.getValue(name), color = if (type == ArgumentType.DECIMAL) Mint else White,
                        modifier = Modifier.weight(1.4f))
                }
            }
        }
    }
}

@Composable
private fun TrackerRows(
    work: Workspace, preview: Boolean, rows: List<Record>, matches: Int, filters: Record = emptyMap(),
    card: @Composable (Record) -> Unit,
) {
    var browsing by remember { mutableStateOf(false) }
    val cards = if (work.current?.overview == null) rows else rows.take(RECENT_ENTRIES)
    if (matches > cards.size) {
        if (!preview) {
            val focus = LocalFocusManager.current
            OutlinedButton(onClick = { focus.clearFocus(); browsing = true }, enabled = !work.saving,
                modifier = Modifier.fillMaxWidth()) { Text("Browse entries") }
        }
        Text("Showing ${cards.size} of $matches entries", color = Soft)
    }
    if (browsing) EntryBrowser(work, filters = filters, close = { browsing = false }) { card(it.value) }
    for (row in cards) card(row)
}

@Composable
private fun CyclePanel(data: AppData, work: Workspace, preview: Boolean) {
    val enabled = !preview && !work.saving
    val focus = LocalFocusManager.current
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var removing by remember { mutableStateOf<Record?>(null) }
    val overview = work.current?.overview
    val rows = remember(data.records, overview) {
        overview?.first?.rows?.map { it.value } ?: data.records.sortedByDescending { it.getValue(PERIOD_START) }
    }
    val count = overview?.count ?: rows.size
    val estimate = remember(data.records, overview) {
        if (overview == null) nextPeriodEstimate(data.records) else overview.estimate
    }

    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Next period", color = Soft)
        if (count >= 2 && estimate != null && !estimate.isBefore(LocalDate.now())) {
            Text(estimate.toString(), color = Mint, fontWeight = FontWeight.Medium, fontSize = 30.sp)
            Text("A rough estimate based on the average of your logged gaps. Dates may vary.", color = Soft)
        } else {
            Text("No estimate yet", color = White, fontWeight = FontWeight.Medium, fontSize = 24.sp)
            Text(if (count < 2)
                "Log at least two period starts for a rough estimate based on the average of your logged gaps. Dates may vary."
            else "There is no upcoming estimate from your logged starts. Estimates use the average of logged gaps and dates may vary.",
                color = Soft)
        }
        Text("Do not use for contraception.", color = Soft)
    }

    if (count < MAX_STORED_ROWS) {
        RecordInput("Period start", ArgumentType.DATE, date, enabled) { date = it }
        Button(onClick = {
            focus.clearFocus()
            work.act("insert", mapOf(PERIOD_START to date))
        }, enabled = enabled && date.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Mark period start")
        }
    } else Text("Tracker full", color = Soft)

    Text("Period starts", color = Soft, fontWeight = FontWeight.Medium)
    if (rows.isEmpty()) Text("No period starts logged yet", color = Soft)
    TrackerRows(work, preview, rows, count) { row ->
        Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(row.getValue(PERIOD_START), color = White, modifier = Modifier.weight(1f))
            TextButton(onClick = { removing = row }, enabled = enabled) { Text("Remove") }
        }
    }
    removing?.let { row ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove period start?") },
            text = { Text("Remove ${row.getValue(PERIOD_START)} from your logged starts?") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    work.act("remove_start", row)
                }, enabled = enabled) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }
        )
    }
}
