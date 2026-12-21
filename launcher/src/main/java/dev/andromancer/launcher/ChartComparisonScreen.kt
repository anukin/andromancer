package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CompareDates(
    val index: Int, val period: ChartPeriod? = null, val previous: Boolean = false, val editing: Boolean = true,
)

@Composable
internal fun ChartComparisonScreen(
    work: Workspace, app: SavedApp, state: CompareDates, back: () -> Unit, close: () -> Unit,
    change: (CompareDates) -> Unit, records: (LinkedChart, ChartBucket?, ChartPeriod) -> Unit, export: (ChartPeriod) -> Unit,
) {
    val spec = requireNotNull(app.definition.linked)
    val chart = spec.charts[state.index]
    val period = state.period
    val enabled = !work.saving
    if (state.editing || period == null) {
        PeriodEditor(work, spec, chart, period, back, close) {
            change(CompareDates(state.index, it, editing = false))
        }
        return
    }

    var result by remember(app, period) { mutableStateOf<ChartComparison?>(null) }
    var issue by remember(app, period) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, period) {
        try {
            result = withContext(Dispatchers.IO) { work.store.chartComparison(app, chart, period) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { issue = "The chart or its records changed. Reopen the dashboard." }
    }
    ToolPage("Compare dates", work, back, issue, close) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(chart.name, color = White, fontSize = 21.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            TextButton({ change(state.copy(editing = true)) }, enabled = enabled) { Text("Change dates") }
        }
        val data = result
        if (data != null) {
            val earlier = period.previous()
            Text(data.change(), color = Mint, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp)
            Text("Selected period compared with the previous one, using ${period.field.linkedCaption()}. " +
                "Choose either period to see its records.", color = Soft, lineHeight = 22.sp)
            Column(Modifier.selectableGroup()) {
                PeriodChoice("Selected", period, data.selected, !state.previous, enabled) { change(state.copy(previous = false)) }
                HorizontalDivider(color = Hairline)
                PeriodChoice("Previous", earlier, data.previous, state.previous, enabled) { change(state.copy(previous = true)) }
            }
            val shown = if (state.previous) earlier else period
            val values = if (state.previous) data.previous else data.selected
            key(shown) {
                LinkedChartCard(spec, chart, values, enabled) { records(chart, it, shown) }
            }
            ToolButton("Report PDF · ${shown.label}", enabled) { export(shown) }
        } else if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun PeriodChoice(label: String, period: ChartPeriod, result: ChartResult, selected: Boolean, enabled: Boolean,
    choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick = choose).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("$label · ${period.label}", color = if (selected) Mint else White)
            Text("${result.total} · ${chartRecordCount(result.count)}", color = Soft, fontWeight = FontWeight.Medium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeriodEditor(work: Workspace, spec: LinkedSpec, chart: LinkedChart, initial: ChartPeriod?,
    back: () -> Unit, close: () -> Unit, compare: (ChartPeriod) -> Unit) {
    val dates = spec.fieldsAt(chart.level).filter { it.type == ArgumentType.DATE }
    val today = work.today
    val default = remember(initial, chart) {
        initial ?: ChartPeriod.fullMonths(dates.firstOrNull { it.name == chart.groupField }?.name ?: dates.first().name, today, 1)
    }
    var field by remember { mutableStateOf(default.field) }
    var first by remember { mutableStateOf(default.first.toString()) }
    var last by remember { mutableStateOf(default.last.toString()) }
    var rollingDays by remember { mutableStateOf(default.rollingDays) }
    var picker by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val enabled = !work.saving
    fun select(period: ChartPeriod) {
        first = period.first.toString()
        last = period.last.toString()
        rollingDays = period.rollingDays
        picker = null
        problem = null
    }
    ToolPage("Compare dates", work, back, problem, close) {
        Text(chart.name, color = White, fontSize = 21.sp, fontWeight = FontWeight.Medium)
        Text(chart.describe(spec), color = Soft)
        if (dates.size > 1) {
            Text("Which date should count?", color = Mint)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (date in dates) FilterChip(field == date.name, { field = date.name; problem = null },
                    enabled = enabled, label = { Text(date.name.linkedCaption()) })
            }
        }
        val presets = listOf("Last 30 days" to ChartPeriod.last30Days(field, today),
            "Last full month" to ChartPeriod.fullMonths(field, today, 1),
            "Last 3 full months" to ChartPeriod.fullMonths(field, today, 3))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, period) in presets) {
                FilterChip(first == period.first.toString() && last == period.last.toString() && rollingDays == period.rollingDays,
                    { select(period) }, enabled = enabled, label = { Text(label) })
            }
        }
        for (start in listOf(true, false)) {
            val label = if (start) "Start date" else "End date"
            val value = if (start) first else last
            fun dateChanged(input: String) {
                if (start) first = input else last = input
                rollingDays = false
                problem = null
            }
            OutlinedTextField(value, { if (it.length <= 10) dateChanged(it) }, enabled = enabled, singleLine = true,
                modifier = Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = { Text("YYYY-MM-DD") },
                trailingIcon = {
                    TextButton({ picker = if (picker == label) null else label }, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = "Calendar · $label" }) {
                        Text(if (picker == label) "Done" else "Pick")
                    }
                })
            if (picker == label) {
                val day = remember(value) { runCatching { LocalDate.parse(value).takeIf { it.year in 1..9999 } }.getOrNull() ?: today }
                MonthPicker(day, emptySet(), enabled) { dateChanged(it.toString()) }
            }
        }
        fun selection() = ChartPeriod.parse(field, first, last).copy(rollingDays = rollingDays)
        val previous = remember(first, last, field, rollingDays) {
            runCatching { selection().previous() }.getOrNull()
        }
        Text(previous?.let { "Compare with ${it.label}. Both ranges include the first and last day." }
            ?: "Use YYYY-MM-DD for both dates.", color = Soft, lineHeight = 22.sp)
        ToolButton("Compare periods", enabled, primary = true) {
            try {
                val period = selection()
                period.previous()
                compare(period)
            } catch (invalid: IllegalArgumentException) { problem = invalid.message ?: "Check the dates." }
        }
        Text("The saved chart and its records stay unchanged.", color = Soft)
    }
}
