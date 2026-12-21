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
internal fun LinkedAutomationEditor(spec: LinkedSpec, enabled: Boolean, review: (LinkedEdit.Automation) -> Unit) {
    val detail = spec.details
    val existing = spec.automation
    var field by remember(spec) { mutableStateOf(existing?.condition?.field.orEmpty()) }
    var comparison by remember(spec) { mutableStateOf(existing?.condition?.comparison ?: RuleComparison.EQ) }
    var operand by remember(spec) { mutableStateOf(existing?.condition?.operand.orEmpty()) }
    val mappings = remember(spec) { mutableStateMapOf<String, String>().apply {
        existing?.mappings?.forEach { put(it.target, it.source) }
    } }
    var issue by remember(spec) { mutableStateOf<String?>(null) }
    val selected = spec.childFields.firstOrNull { it.name == field }
    val comparisons = if (selected?.type == ArgumentType.TEXT) listOf(RuleComparison.EQ, RuleComparison.NE)
        else RuleComparison.entries.toList()
    Text("Saving this design leaves automation off. Open Automation in the app to allow it on this device.", color = Soft)
    existing?.let { Detail("Current automation", it.describe(spec)) }
    if (detail == null) {
        Text("Add a third screen in Edit design first.", color = Soft)
    } else if (detail.rule != null) {
        Text("Remove the rule on ${detail.label} before adding an automation.", color = Soft)
    } else {
        val status = spec.childFields.any { it.name == "status" && it.type == ArgumentType.TEXT }
        val service = spec.childFields.any { it.name == "service" && it.type == ArgumentType.TEXT }
        val net = spec.childFields.any { it.name == "net" && it.type == ArgumentType.DECIMAL }
        val example = detail.fields.size == 2 && detail.fields.any { it.name == "label" && it.type == ArgumentType.TEXT } &&
            detail.fields.any { it.name == "amount" && it.type == ArgumentType.DECIMAL }
        if (status && service && net && example) {
            TextButton(onClick = {
                field = "status"; comparison = RuleComparison.EQ; operand = "completed"
                mappings.clear(); mappings["label"] = "service"; mappings["amount"] = "net"; issue = null
            }, enabled = enabled) { Text("Try invoice on completion") }
        }
        Text("When a ${spec.children} field matches", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            spec.childFields.forEach { choice -> FilterChip(field == choice.name, {
                field = choice.name
                if (choice.type == ArgumentType.TEXT && comparison !in listOf(RuleComparison.EQ, RuleComparison.NE)) comparison = RuleComparison.EQ
                issue = null
            }, enabled = enabled, label = { Text("Condition: ${choice.name}") }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            comparisons.forEach { choice -> FilterChip(comparison == choice, { comparison = choice; issue = null },
                enabled = enabled, label = { Text(choice.label) }) }
        }
        OutlinedTextField(operand, { if (it.length <= MAX_ITEM_LENGTH) operand = it; issue = null },
            label = { Text("Match value") }, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text(when (selected?.type) {
            ArgumentType.DATE -> "Use YYYY-MM-DD."
            ArgumentType.DECIMAL -> "Use up to two decimal places."
            else -> "Text matches exactly, ignoring case."
        }, color = Soft)
        Text("Copy values to ${detail.label}", color = White)
        Text("Choose a source of the same type for each destination.", color = Soft)
        detail.fields.forEach { target ->
            Text("${target.name} (${target.type.name.lowercase()})", color = Soft)
            val options = spec.automationSources(target.type)
            if (options.isEmpty()) Text("Add a ${target.type.name.lowercase()} field to ${spec.children} first.", color = Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { source -> FilterChip(mappings[target.name] == source, {
                    mappings[target.name] = source; issue = null
                }, enabled = enabled, label = {
                    val label = if (source == CALCULATED_AMOUNT) source.automationSourceLabel() else source
                    Text("${target.name} from $label")
                }) }
            }
        }
        ToolButton("Review automation", enabled, primary = true) {
            try {
                val proposed = LinkedAutomation(RuleCondition(field, comparison, operand),
                    detail.fields.map { AutomationMapping(it.name, mappings[it.name].orEmpty()) }).checked(spec)
                issue = null
                review(LinkedEdit.Automation(proposed))
            } catch (invalid: IllegalArgumentException) { issue = invalid.message ?: "Check this automation." }
        }
    }
    if (existing != null) ToolButton("Review removing automation", enabled) { review(LinkedEdit.Automation(null)) }
    issue?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
