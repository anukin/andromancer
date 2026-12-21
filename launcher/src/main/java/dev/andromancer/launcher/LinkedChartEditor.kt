package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedChartEditor(spec: LinkedSpec, initial: LinkedChart?, enabled: Boolean, review: (LinkedChart) -> Unit) {
    var name by remember(spec, initial) { mutableStateOf(initial?.name.orEmpty()) }
    var level by remember(spec, initial) { mutableStateOf(initial?.level ?: LinkedLevel.CHILDREN) }
    var metric by remember(spec, initial) { mutableStateOf(initial?.metric ?: ChartMetric.COUNT) }
    var field by remember(spec, initial) { mutableStateOf(initial?.field) }
    var group by remember(spec, initial) { mutableStateOf(initial?.group ?: ChartGroup.ALL) }
    var groupField by remember(spec, initial) { mutableStateOf(initial?.groupField) }
    var filtered by remember(spec, initial) { mutableStateOf(initial?.filter != null) }
    var filterField by remember(spec, initial) { mutableStateOf(initial?.filter?.field) }
    var comparison by remember(spec, initial) { mutableStateOf(initial?.filter?.comparison ?: RuleComparison.EQ) }
    var operand by remember(spec, initial) { mutableStateOf(initial?.filter?.operand.orEmpty()) }
    var style by remember(spec, initial) { mutableStateOf(initial?.style ?: ChartStyle.BARS) }
    var issue by remember(spec, initial) { mutableStateOf<String?>(null) }
    val fields = spec.fieldsAt(level)
    val measures = spec.chartMeasures(level)
    val grouping = fields.filter { it.type == ArgumentType.TEXT || it.type == ArgumentType.DATE }
    val dates = fields.filter { it.type == ArgumentType.DATE }
    val groups = ChartGroup.entries.filter {
        when (it) {
            ChartGroup.ALL -> true
            ChartGroup.FIELD -> grouping.isNotEmpty()
            ChartGroup.WEEK, ChartGroup.MONTH -> dates.isNotEmpty()
            ChartGroup.OWNER -> level != LinkedLevel.PARENTS
            ChartGroup.ROOT -> level == LinkedLevel.DETAILS
            ChartGroup.REFERENCE -> level == LinkedLevel.CHILDREN && spec.reference != null
        }
    }
    val filterType = fields.firstOrNull { it.name == filterField }?.type
    val comparisons = if (filterType == ArgumentType.TEXT) listOf(RuleComparison.EQ, RuleComparison.NE) else RuleComparison.entries.toList()
    val visits = spec.screenLevels().firstOrNull { it.second.equals("Visits", true) }?.first
    if (visits != null) {
        val visitFields = spec.fieldsAt(visits)
        if (visitFields.any { it.name == "net" && it.type == ArgumentType.DECIMAL } &&
            visitFields.any { it.name == "service" && it.type == ArgumentType.TEXT } &&
            visitFields.any { it.name == "status" && it.type == ArgumentType.TEXT }) {
            TextButton(onClick = {
                name = "Net by service"; level = visits; metric = ChartMetric.SUM; field = "net"
                group = ChartGroup.FIELD; groupField = "service"; filtered = true; filterField = "status"
                comparison = RuleComparison.EQ; operand = "completed"; style = ChartStyle.BARS; issue = null
            }, enabled = enabled) { Text("Try net by service") }
        }
    }
    OutlinedTextField(name, { if (it.length <= 32) { name = it; issue = null } },
        label = { Text("Chart name") }, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("Screen", color = Soft)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        spec.screenLevels().forEach { (choice, title) -> FilterChip(level == choice, {
            level = choice; metric = ChartMetric.COUNT; field = null; group = ChartGroup.ALL; groupField = null
            filtered = false; filterField = null; comparison = RuleComparison.EQ; operand = ""; issue = null
        }, enabled = enabled, label = { Text(title) }) }
    }
    Text("Measure", color = Soft)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChartMetric.entries.forEach { choice -> FilterChip(metric == choice, {
            metric = choice; field = null; issue = null
        }, enabled = enabled && (choice == ChartMetric.COUNT || measures.isNotEmpty()), label = { Text(choice.label) }) }
    }
    if (metric != ChartMetric.COUNT) {
        Text("Measure source", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            measures.forEach { choice -> FilterChip(field == choice, { field = choice; issue = null },
                enabled = enabled, label = { Text(if (choice == CALCULATED_AMOUNT) choice.automationSourceLabel() else choice) }) }
        }
    }
    Text("Group by", color = Soft)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        groups.forEach { choice -> FilterChip(group == choice, { group = choice; groupField = null; issue = null },
            enabled = enabled, label = { Text(choice.label) }) }
    }
    if (group == ChartGroup.FIELD || group.isPeriod) {
        Text("Grouping field", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (group.isPeriod) dates else grouping).forEach { choice ->
                FilterChip(groupField == choice.name, { groupField = choice.name; issue = null }, enabled = enabled,
                    label = { Text(choice.name) })
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!filtered, { filtered = false; issue = null }, enabled = enabled, label = { Text("All records") })
        FilterChip(filtered, { filtered = true; issue = null }, enabled = enabled, label = { Text("Filter records") })
    }
    if (filtered) {
        Text("Filter field", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fields.forEach { choice -> FilterChip(filterField == choice.name, {
                filterField = choice.name
                if (choice.type == ArgumentType.TEXT && comparison !in listOf(RuleComparison.EQ, RuleComparison.NE)) comparison = RuleComparison.EQ
                issue = null
            }, enabled = enabled, label = { Text("Filter: ${choice.name}") }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            comparisons.forEach { choice -> FilterChip(comparison == choice, { comparison = choice; issue = null },
                enabled = enabled, label = { Text(choice.label) }) }
        }
        OutlinedTextField(operand, { if (it.length <= MAX_ITEM_LENGTH) operand = it; issue = null }, label = { Text("Filter value") },
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text(when (filterType) {
            ArgumentType.DATE -> "Use YYYY-MM-DD."
            ArgumentType.DECIMAL -> "Use up to two decimal places."
            else -> "Text matches exactly, ignoring case."
        }, color = Soft)
    }
    Text("Display", color = Soft)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChartStyle.entries.forEach { choice -> FilterChip(style == choice, { style = choice; issue = null },
            enabled = enabled, label = { Text(choice.label) }) }
    }
    issue?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    ToolButton("Preview chart", enabled, primary = true) {
        try {
            val filter = if (filtered) RuleCondition(requireNotNull(filterField) { "Choose a filter field." }, comparison, operand) else null
            val proposal = LinkedChart(name.trim(), level, metric, if (metric == ChartMetric.COUNT) null else field,
                group, if (group == ChartGroup.FIELD || group.isPeriod) groupField else null, filter, style).checked(spec)
            issue = null
            review(proposal)
        } catch (invalid: IllegalArgumentException) {
            issue = invalid.message ?: "Check this chart."
        }
    }
}
