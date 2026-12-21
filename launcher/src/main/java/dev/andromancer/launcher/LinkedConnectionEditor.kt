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
internal fun LinkedConnectionEditor(spec: LinkedSpec, enabled: Boolean, review: (LinkedEdit) -> Unit) {
    var mode by remember(spec) { mutableStateOf(false) }
    var label by remember(spec) { mutableStateOf(spec.reference.orEmpty()) }
    var name by remember(spec) { mutableStateOf(spec.rollup?.name.orEmpty()) }
    var left by remember(spec) { mutableStateOf(spec.rollup?.left) }
    var right by remember(spec) { mutableStateOf(spec.rollup?.right) }
    var subtract by remember(spec) { mutableStateOf(spec.rollup?.subtract ?: true) }
    var issue by remember(spec) { mutableStateOf<String?>(null) }
    val screens = spec.screenLevels()
    val terms = screens.flatMap { (level, screen) ->
        spec.fieldsAt(level).filter { it.type == ArgumentType.DECIMAL }.map { LinkedTerm(level, it.name) to screen }
    }
    val hasPair = terms.any { first -> terms.any { second -> first.first.level != second.first.level } }
    fun submit(edit: LinkedEdit) {
        try {
            issue = null
            review(edit)
        } catch (invalid: IllegalArgumentException) {
            issue = invalid.message ?: "Check this change."
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!mode, { mode = false; issue = null }, enabled = enabled, label = { Text("Extra link") })
        FilterChip(mode, { mode = true; issue = null }, enabled = enabled, label = { Text("Cross-screen total") })
    }
    if (!mode) {
        Text("Give ${spec.children} an extra link to ${spec.parents}. This does not move the record from its owner.", color = Soft)
        Text("Current link: ${spec.reference ?: "None"}", color = Soft)
        OutlinedTextField(label, { if (it.length <= 32) { label = it; issue = null } },
            label = { Text("Link label") }, placeholder = { Text("Referred by") },
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        ToolButton("Review link", enabled, primary = true) {
            val value = label.trim()
            if (!value.isDisplayText(32)) issue = "Enter a link label of 1 to 32 characters on one line."
            else submit(LinkedEdit.Reference(value))
        }
        if (spec.reference != null) {
            Text("Unlink records from this role before removing it.", color = Soft)
            ToolButton("Review removing link", enabled) { submit(LinkedEdit.Reference(null)) }
        }
    } else {
        Text("Combine decimal fields from different screens. Each total uses the records under the same owner.", color = Soft)
        spec.rollup?.let { Text("Current total: ${it.describe(spec)}", color = Soft) }
        if (!hasPair) {
            Text("Add a decimal field to each of two screens in Edit design first.", color = Soft)
        } else {
            val visit = terms.firstOrNull { it.second.equals("Visits", true) && it.first.field == "net" }
            val invoice = terms.firstOrNull { it.second.equals("Invoices", true) && it.first.field == "amount" }
            if (visit != null && invoice != null && visit.first.level != invoice.first.level) {
                TextButton(onClick = {
                    name = "Uninvoiced"; left = visit.first; right = invoice.first; subtract = true; issue = null
                }, enabled = enabled) { Text("Use example: Uninvoiced") }
            }
            OutlinedTextField(name, { if (it.length <= 32) { name = it; issue = null } },
                label = { Text("Total name") }, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("First field", color = Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                terms.forEach { (term, screen) ->
                    FilterChip(left == term, { left = term; if (right?.level == term.level) right = null; issue = null },
                        enabled = enabled, label = { Text("First: $screen · ${term.field}") })
                }
            }
            Text("Calculation", color = Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(subtract, { subtract = true; issue = null }, enabled = enabled, label = { Text("Minus") })
                FilterChip(!subtract, { subtract = false; issue = null }, enabled = enabled, label = { Text("Plus") })
            }
            Text("Second field", color = Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                terms.filter { left == null || it.first.level != left?.level }.forEach { (term, screen) ->
                    FilterChip(right == term, { right = term; issue = null }, enabled = enabled,
                        label = { Text("Second: $screen · ${term.field}") })
                }
            }
            ToolButton("Review total", enabled, primary = true) {
                try {
                    val first = requireNotNull(left) { "Choose the first field." }
                    val second = requireNotNull(right) { "Choose a field from a different screen." }
                    val calculation = LinkedRollup(name.trim(), first, second, subtract).checked(spec)
                    submit(LinkedEdit.Rollup(calculation))
                } catch (invalid: IllegalArgumentException) {
                    issue = invalid.message ?: "Check this total."
                }
            }
        }
        if (spec.rollup != null) ToolButton("Review removing total", enabled) { submit(LinkedEdit.Rollup(null)) }
    }
    issue?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
