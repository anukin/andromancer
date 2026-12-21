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
import java.math.BigDecimal

/** Builds a proposal; saving remains the responsibility of the review flow. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedRuleEditor(spec: LinkedSpec, level: LinkedLevel, enabled: Boolean, review: (LinkedRule?) -> Unit) {
    val fields = spec.fieldsAt(level)
    val decimals = fields.filter { it.type == ArgumentType.DECIMAL }
    val existing = spec.ruleAt(level)
    var source by remember(spec, level) { mutableStateOf(existing?.sourceFields?.firstOrNull() ?: decimals.firstOrNull()?.name.orEmpty()) }
    var multiplier by remember(spec, level) { mutableStateOf(existing?.sourceFields?.getOrNull(1)) }
    var useFormula by remember(spec, level) { mutableStateOf(existing?.customSource == true) }
    var formula by remember(spec, level) { mutableStateOf(existing?.source.orEmpty()) }
    var output by remember(spec, level) { mutableStateOf(existing?.output ?: decimals.getOrNull(1)?.name.orEmpty()) }
    var condition by remember(spec, level) { mutableStateOf(existing?.condition?.field ?: fields.firstOrNull { it.name != output }?.name.orEmpty()) }
    var comparison by remember(spec, level) { mutableStateOf(existing?.condition?.comparison ?: RuleComparison.EQ) }
    var operand by remember(spec, level) { mutableStateOf(existing?.condition?.operand.orEmpty()) }
    var effect by remember(spec, level) { mutableStateOf(existing?.effect ?: RuleEffect.DISCOUNT) }
    var amount by remember(spec, level) { mutableStateOf(existing?.amount.orEmpty()) }
    var every by remember(spec, level) { mutableStateOf(existing?.every?.toString() ?: "1") }
    var problem by remember(spec, level) { mutableStateOf<String?>(null) }
    val conditionFields = fields.filter { it.name != output }
    val selectedCondition = conditionFields.firstOrNull { it.name == condition }
    val comparisons = if (selectedCondition?.type == ArgumentType.TEXT) listOf(RuleComparison.EQ, RuleComparison.NE)
        else RuleComparison.entries.toList()

    fun chooseSource(first: String, second: String?) {
        source = first
        multiplier = second
        if (output == first || output == second) output = decimals.first { it.name != first && it.name != second }.name
        if (condition == output) condition = fields.first { it.name != output }.name
        problem = null
    }

    Text("Business rule", color = White)
    val owners = if (level == LinkedLevel.CHILDREN) spec.parents else spec.children
    Text("Count matching records in the order you save them, separately for each record in $owners. The result starts at the original amount. Saving a rule leaves past records unchanged.", color = Soft)
    if (decimals.size < 2) {
        Text("Add two decimal fields in Edit design before creating a rule.", color = Soft)
    } else {
        val status = fields.firstOrNull { it.name == "status" && it.type == ArgumentType.TEXT }
        if (status != null && decimals.any { it.name == "fee" } && decimals.any { it.name == "net" }) {
            TextButton(onClick = {
                source = "fee"; multiplier = null; useFormula = false; formula = "fee"
                output = "net"; condition = "status"; comparison = RuleComparison.EQ
                operand = "completed"; effect = RuleEffect.DISCOUNT; amount = "10"; every = "5"; problem = null
            }, enabled = enabled) { Text("Try 10% off every fifth completed visit") }
        }
        if (useFormula) {
            Text("Use numeric fields, numbers, parentheses and + − × ÷. Leave the output out of the formula.", color = Soft)
            Text(decimals.joinToString(" · ") { it.name }, color = White)
            OutlinedTextField(formula, { if (it.length <= 120) formula = it; problem = null }, singleLine = true,
                enabled = enabled, label = { Text("Source formula") }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = {
                useFormula = false
                chooseSource(decimals.first { it.name != output }.name, null)
            }, enabled = enabled) { Text("Use a single field or product") }
        } else {
            Text("Source decimal field", color = Soft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                decimals.filter { it.name != multiplier }.forEach { field -> FilterChip(source == field.name,
                    { chooseSource(field.name, multiplier) }, enabled = enabled, label = { Text(field.name) }) }
            }
            if (decimals.size >= 3) {
                Text("Multiply by another field", color = Soft)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(multiplier == null, { chooseSource(source, null) }, enabled = enabled,
                        label = { Text("Use source only") })
                    decimals.filter { it.name != source }.forEach { field -> FilterChip(multiplier == field.name,
                        { chooseSource(source, field.name) }, enabled = enabled, label = { Text(field.name) }) }
                }
            }
            TextButton(onClick = {
                formula = multiplier?.let { "$source * $it" } ?: source
                useFormula = true
                problem = null
            }, enabled = enabled) { Text("Use a custom formula") }
        }
        Text("Output decimal field", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            decimals.filter { useFormula || it.name != source && it.name != multiplier }.forEach { field -> FilterChip(output == field.name, {
                output = field.name
                if (condition == output) condition = fields.first { it.name != output }.name
                problem = null
            }, enabled = enabled, label = { Text(field.name) }) }
        }
        Text("When this field matches", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            conditionFields.forEach { field -> FilterChip(condition == field.name, {
                condition = field.name
                if (field.type == ArgumentType.TEXT && comparison !in listOf(RuleComparison.EQ, RuleComparison.NE)) comparison = RuleComparison.EQ
                problem = null
            }, enabled = enabled, label = { Text(field.name) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            comparisons.forEach { choice -> FilterChip(comparison == choice, { comparison = choice; problem = null },
                enabled = enabled, label = { Text(choice.label) }) }
        }
        OutlinedTextField(operand, { if (it.length <= MAX_ITEM_LENGTH) operand = it; problem = null }, label = { Text("Match value") },
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text(when (selectedCondition?.type) {
            ArgumentType.DATE -> "Use YYYY-MM-DD."
            ArgumentType.DECIMAL -> "Use up to two decimal places."
            else -> "Text matches exactly, ignoring case."
        }, color = Soft)
        Text("Effect on source", color = Soft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuleEffect.entries.forEach { choice -> FilterChip(effect == choice, { effect = choice; problem = null },
                enabled = enabled, label = { Text(choice.label) }) }
        }
        OutlinedTextField(amount, { if (it.length <= 12) amount = it; problem = null }, label = { Text("Amount or percent") },
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(every, { if (it.length <= 5) every = it; problem = null }, label = { Text("Every Nth match") },
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Enter 1 to apply it every time, or 5 to apply it on the fifth, tenth and later multiples of five.", color = Soft)
        problem?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        ToolButton("Review rule", enabled, primary = true) {
            val count = every.toIntOrNull()
            val number = amount.toBigDecimalOrNull()
            problem = when {
                selectedCondition == null -> "Choose a condition field."
                comparison !in comparisons -> "Choose a comparison for this field."
                operand.isBlank() -> "Enter a match value."
                count == null || count !in 1..10000 -> "Enter a number from 1 to 10000."
                number == null || !amount.matches(Regex("[0-9]+(\\.[0-9]{1,2})?")) || number <= BigDecimal.ZERO -> "Enter a positive amount with at most two decimal places."
                effect == RuleEffect.DISCOUNT && number > BigDecimal("100") -> "Discount cannot exceed 100 percent."
                else -> null
            }
            if (problem == null && count != null) {
                val expression = if (useFormula) normalizeTotal(formula, fields) else multiplier?.let { "$source * $it" } ?: source
                val proposed = LinkedRule.forSource(RuleCondition(condition, comparison, operand), expression, output, effect, amount, count)
                try {
                    review(proposed.checked(fields))
                } catch (invalid: IllegalArgumentException) {
                    problem = invalid.message ?: "Check the rule and its input fields."
                }
            }
        }
    }
    if (existing != null) ToolButton("Review removal of rule", enabled) { review(null) }
}
