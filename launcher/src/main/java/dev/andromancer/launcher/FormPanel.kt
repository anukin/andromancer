package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun String.fieldLabel() = replace('_', ' ').replaceFirstChar { it.uppercase() }

internal fun formRows(
    records: List<Record>, search: String, dateField: String?, day: LocalDate? = null,
): List<IndexedValue<Record>> {
    val query = search.trim()
    val matches = records.withIndex().filter { (_, row) ->
        (day == null || (dateField != null && row[dateField] == day.toString())) &&
            row.values.any { it.contains(query, ignoreCase = true) }
    }
    return if (dateField == null) matches.asReversed()
        else matches.sortedByDescending { it.value.getValue(dateField) }
}

// Positions always refer to the full stored list, even in search results and calendar views.
internal data class RowChange(val action: String, val target: EntryRef) {
    fun arguments(changes: Record): Record = buildMap {
        put("position", (target.index + 1).toString())
        target.value.forEach { (name, value) -> put("old.$name", value) }
        putAll(changes)
    }
}

@Composable
internal fun FormPanel(definition: Definition, data: AppData, work: Workspace, preview: Boolean) {
    val spec = requireNotNull(definition.form)
    val enabled = !preview && !work.saving
    val compact = definition.layout == "compact"
    val focus = LocalFocusManager.current
    val fields = definition.fields
    val dateField = fields.firstOrNull { it.type == ArgumentType.DATE }?.name
    val calendar = spec.mode == "calendar" && dateField != null
    var selectedDay by remember { mutableStateOf(LocalDate.now()) }
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<RowChange?>(null) }
    var draft by remember { mutableStateOf<Record>(emptyMap()) }
    var browsing by remember { mutableStateOf(false) }
    val app = work.current?.takeIf { it.overview != null }
    val overview = app?.overview
    val count = overview?.count ?: data.records.size
    val day = if (calendar) selectedDay else null
    val read = if (!preview && app != null) readEntries(work, app, search = search, day = day) else null

    if (calendar) {
        val marked = read?.value?.marked ?: data.records.mapTo(mutableSetOf()) { it.getValue(dateField) }
        MonthPicker(selectedDay, marked, enabled) {
            selectedDay = it
            draft = draft + (dateField to it.toString())
        }
    }
    val metrics = spec.metrics.filterNot { spec.group != null && it.op == "streak" }
    // Search and calendar filters only affect the cards. Totals and streaks span the full history.
    val invoiceError = remember(definition) { invoiceIssue(definition) }
    if (invoiceError != null) {
        Text("Invoice totals and PDF export are unavailable. $invoiceError", color = Soft)
    } else if (metrics.isNotEmpty()) {
        val today = work.today
        val refreshed = if (app != null && overview != null && overview.asOf != today && metrics.any { it.op == "streak" })
            pageRead(app, today) { work.metricsOn(app, today) } else null
        refreshed?.Status()
        if (refreshed == null || refreshed.value != null) {
            Summary(metrics, data, compact, refreshed?.value ?: overview?.metrics, today)
        }
    }

    if (!preview) {
        OutlinedButton(onClick = { focus.clearFocus(); browsing = true }, enabled = enabled,
            modifier = Modifier.fillMaxWidth()) { Text("Browse entries") }
        if (browsing) EntryBrowser(work, search, close = { if (editing == null) browsing = false }) { target ->
            val browserFocus = LocalFocusManager.current
            EntryCard(definition, target, enabled, compact) { action ->
                browserFocus.clearFocus()
                editing = RowChange(action, target)
            }
        }
    }

    val budget = spec.budgetField
    if (budget != null) {
        val value = draft[budget] ?: data.budget.orEmpty()
        FieldInput(budget.fieldLabel(), ArgumentType.DECIMAL, value, enabled, budget in spec.whole) {
            draft = draft + (budget to it)
        }
        OutlinedButton(
            onClick = {
                focus.clearFocus()
                work.formAction("setBudget", mapOf(budget to value)) { draft = draft - budget }
            },
            enabled = enabled && value.isNotBlank() && value != data.budget,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Set budget") }
    }

    if (count < MAX_STORED_ROWS) {
        val entry = fields.associate { field ->
            field.name to (draft[field.name] ?: when {
                field.name == budget -> data.budget.orEmpty()
                field.type != ArgumentType.DATE -> ""
                calendar && field.name == dateField -> selectedDay.toString()
                else -> LocalDate.now().toString()
            })
        }
        EntryInputs(definition, entry, enabled) { name, value -> draft = draft + (name to value) }
        Button(
            onClick = {
                focus.clearFocus()
                work.formAction("insert", entry) {
                    if (calendar) selectedDay = LocalDate.parse(entry.getValue(dateField))
                    draft = emptyMap()
                    search = ""
                }
            },
            enabled = enabled && entry.values.none { it.isBlank() },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) { Text("Add entry") }
    } else Text("Entry limit reached", color = Soft)

    if (spec.pdf != null && invoiceError == null) PdfPanel(definition, data.records, preview, work)
    if (preview && overview != null) {
        Text("$count saved entries", color = Soft)
        return
    }
    if (count > 0) {
        FieldInput("Search entries", ArgumentType.TEXT, search, enabled) { search = it }
    }
    if (invoiceError == null && spec.group != null && count > 0) {
        if (app != null) PagedBreakdown(work, app, spec.group)
        else Breakdown(spec.group, spec.breakdown(data.records, work.today))
    }
    if (read != null && read.value == null) {
        read.Status()
        return
    }
    val shown = remember(data.records, search, day, dateField, read) {
        read?.value?.references()
            ?: formRows(data.records, search, dateField, day).map { EntryRef(it.index, it.value) }
    }
    val total = read?.value?.total ?: shown.size
    val cards = if (preview) shown else shown.take(RECENT_ENTRIES)
    Text(when {
        total > cards.size -> "Showing ${cards.size} of $total entries · Browse entries for more"
        total > 0 -> if (total == 1) "1 entry" else "$total entries"
        search.isNotBlank() -> "No matching entries"
        calendar -> "No entries on $selectedDay"
        else -> "No entries yet"
    }, color = Soft, fontWeight = FontWeight.Medium)
    for (target in cards) {
        EntryCard(definition, target, enabled, compact) { action ->
            focus.clearFocus()
            editing = RowChange(action, target)
        }
    }
    editing?.let { change ->
        EntryDialog(definition, change, work, enabled) { editing = null }
    }
}

@Composable
internal fun FieldInput(
    title: String, type: ArgumentType, value: String, enabled: Boolean, whole: Boolean = false,
    update: (String) -> Unit
) {
    val date = type == ArgumentType.DATE
    val keyboard = when {
        whole -> KeyboardType.Number
        type == ArgumentType.DECIMAL -> KeyboardType.Decimal
        else -> KeyboardType.Text
    }
    OutlinedTextField(
        value, { if (it.length <= MAX_ITEM_LENGTH) update(it) }, enabled = enabled, singleLine = true,
        shape = RoundedCornerShape(16.dp), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        label = { Text(if (date) "$title (YYYY-MM-DD)" else title) },
        supportingText = if (type == ArgumentType.TEXT) ({
            Text("${value.length} / $MAX_ITEM_LENGTH characters")
        }) else null,
        trailingIcon = if (date) ({
            TextButton(onClick = { update(LocalDate.now().toString()) }, enabled = enabled) { Text("Today") }
        }) else null,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = title }
    )
}

@Composable
private fun EntryInputs(definition: Definition, row: Record, enabled: Boolean, change: (String, String) -> Unit) {
    val spec = requireNotNull(definition.form)
    Column(verticalArrangement = Arrangement.spacedBy(if (definition.layout == "compact") 4.dp else 10.dp)) {
        for ((name, type) in definition.fields) {
            if (name == spec.budgetField) continue
            FieldInput(name.fieldLabel(), type, row.getValue(name), enabled, name in spec.whole) {
                change(name, it)
            }
        }
    }
}

internal fun displayValue(
    metric: Metric, rows: List<Record>, budget: String? = null, today: LocalDate = LocalDate.now(),
): String = try {
    metricValue(metric, rows, today, budget)
} catch (_: IllegalArgumentException) {
    "Unavailable"
}

@Composable
private fun Summary(
    metrics: List<Metric>, data: AppData, compact: Boolean, stored: Map<Metric, String>?, today: LocalDate,
) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(if (compact) 14.dp else 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for ((index, metric) in metrics.withIndex()) {
            if (index > 0) HorizontalDivider(color = Hairline)
            Text(metric.label, color = Soft, fontSize = 14.sp)
            val size = if (compact) 22 else if (index == 0) 30 else 24
            val value = if (stored == null) displayValue(metric, data.records, data.budget, today)
                else stored[metric] ?: "Unavailable"
            Text(value, color = if (index == 0) Mint else White,
                fontSize = size.sp, lineHeight = (size + 4).sp, fontWeight = FontWeight.Medium)
            if (metric.op == "remaining" && data.budget != null) {
                Text("${metric.args.first().fieldLabel()}  ·  ${data.budget}", color = Soft)
            }
        }
        if (metrics.any { it.op == "forecast" }) {
            Text("Estimates use the average interval between saved dates. Actual dates may vary.",
                color = Soft, fontSize = 13.sp)
        }
    }
}

@Composable
private fun PagedBreakdown(work: Workspace, app: SavedApp, group: String) {
    var showing by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { showing = !showing }, enabled = !work.saving) {
        Text(if (showing) "Hide breakdown" else "Totals by ${group.fieldLabel()}")
    }
    if (!showing) return
    val (offset, jump) = remember(app) { mutableIntStateOf(0) }
    val today = work.today
    val read = pageRead(app, offset, today) { work.groupPage(app, offset, today) }
    read.Status()
    val values = read.value
    if (values != null) {
        if (values.isEmpty()) Text("No more groups", color = Soft)
        else Breakdown(group, values.entries.take(RECORD_PAGE_SIZE).associate { it.toPair() })
    }
    GroupControls("groups", offset, values?.size, !work.saving, jump)
}

@Composable
private fun Breakdown(group: String, values: Map<String, List<String>>) {
    if (values.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("By ${group.fieldLabel()}", color = Soft, fontSize = 14.sp)
        for ((name, totals) in values) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, color = White, modifier = Modifier.weight(1f))
                Text(totals.joinToString("  ·  "),
                    color = Mint, textAlign = TextAlign.End, modifier = Modifier.weight(1.5f))
            }
        }
    }
}

@Composable
internal fun EntryCard(
    definition: Definition, target: EntryRef, enabled: Boolean, compact: Boolean,
    select: (String) -> Unit
) {
    val spec = requireNotNull(definition.form)
    val row = target.value
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(20.dp))
        .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
        Text("Entry ${target.index + 1}", color = Soft, fontSize = 13.sp)
        for ((field, type) in definition.fields) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val label = if (field == spec.budgetField) "Budget at entry" else field.fieldLabel()
                Text(label, color = Soft, modifier = Modifier.weight(1f))
                Text(row.getValue(field), color = if (type == ArgumentType.DECIMAL) Mint else White,
                    modifier = Modifier.weight(1.6f))
            }
        }
        for (metric in spec.metrics.filter { it.op == "product" && invoiceIssue(definition) == null }) {
            Text("Line total  ·  ${displayValue(metric, listOf(row))}", color = Mint)
        }
        HorizontalDivider(color = Hairline)
        if (spec.adjust != null && spec.pdf == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (action in listOf("receive", "sell")) {
                    val title = action.fieldLabel()
                    OutlinedButton(onClick = { select(action) }, enabled = enabled,
                        modifier = Modifier.weight(1f).semantics {
                            contentDescription = "$title units for entry ${target.index + 1}"
                        }) { Text(title) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { select("update") }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "Edit entry ${target.index + 1}" }) {
                Text("Edit")
            }
            TextButton(onClick = { select("delete") }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "Delete entry ${target.index + 1}" }) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun EntryDialog(
    definition: Definition, change: RowChange, work: Workspace, enabled: Boolean, close: () -> Unit
) {
    val (action, target) = change
    val update = action == "update"
    val deleting = action == "delete"
    val title = when (action) {
        "update" -> "Edit entry"
        "delete" -> "Delete entry"
        else -> "${action.fieldLabel()} units"
    }
    var values by remember(change) {
        mutableStateOf<Record>(when {
            update -> target.value
            deleting -> emptyMap()
            else -> mapOf("units" to "")
        })
    }
    var attempted by remember(change) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (enabled) close() },
        title = { Text(if (deleting) "$title?" else title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (update) {
                    EntryInputs(definition, values, enabled) { name, value -> values = values + (name to value) }
                } else {
                    Text(definition.fields.joinToString("  ·  ") { target.value.getValue(it.name) })
                    if (deleting && definition.stockKey() != null)
                        Text("Deleting this item also removes its movement history and reorder level.")
                    if (!deleting) {
                        FieldInput("Units", ArgumentType.DECIMAL, values.getValue("units"), enabled, true) {
                            values = mapOf("units" to it)
                        }
                    }
                }
                if (attempted) work.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                attempted = true
                work.formAction(action, change.arguments(values), target.rowId, close)
            }, enabled = enabled && values.values.none { it.isBlank() }) {
                Text(if (update) "Save changes" else title)
            }
        },
        dismissButton = { TextButton(onClick = close, enabled = enabled) { Text("Cancel") } }
    )
}

private val monthTitle = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH)

@Composable
internal fun MonthPicker(day: LocalDate, marked: Set<String>, enabled: Boolean, select: (LocalDate) -> Unit) {
    val first = day.withDayOfMonth(1)
    val offset = first.dayOfWeek.value - 1
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { select(day.minusMonths(1)) },
                enabled = enabled && !(day.year == 1 && day.monthValue == 1),
                modifier = Modifier.semantics { contentDescription = "Previous month" }) {
                Text("‹", color = Mint, fontSize = 28.sp)
            }
            Text(day.format(monthTitle), color = White, textAlign = TextAlign.Center,
                fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            IconButton(onClick = { select(day.plusMonths(1)) },
                enabled = enabled && !(day.year == 9999 && day.monthValue == 12),
                modifier = Modifier.semantics { contentDescription = "Next month" }) {
                Text("›", color = Mint, fontSize = 28.sp)
            }
        }
        Row {
            for (label in listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")) {
                Text(label, color = Soft, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            }
        }
        repeat((offset + first.lengthOfMonth() + 6) / 7) { week ->
            Row {
                repeat(7) { column ->
                    val number = week * 7 + column - offset + 1
                    if (number !in 1..first.lengthOfMonth()) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        val date = first.withDayOfMonth(number)
                        val active = day == date
                        val hasEntries = date.toString() in marked
                        Box(
                            Modifier.weight(1f).height(44.dp).clip(CircleShape)
                                .background(if (active) Mint else Color.Transparent)
                                .clickable(enabled, role = Role.Button) { select(date) }
                                .semantics {
                                    selected = active
                                    contentDescription = date.toString()
                                    if (hasEntries) stateDescription = "Has entries"
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(number.toString(), color = if (active) Ink else White)
                            if (hasEntries) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                .size(4.dp).background(if (active) Ink else Mint, CircleShape))
                        }
                    }
                }
            }
        }
    }
}
