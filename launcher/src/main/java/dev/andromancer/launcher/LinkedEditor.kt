package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun linkedFieldsText(fields: List<RecordField>) = fields.joinToString("\n") { "${it.name}:${it.type.name.lowercase()}" }
private fun parseLinkedFields(text: String): List<RecordField> {
    val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
    require(lines.size in 1..6) { "Use one to six fields per screen." }
    val fields = lines.map { line ->
        val parts = line.split(':').map(String::trim)
        require(parts.size == 2 && Regex("[a-z][a-z0-9_]{0,23}").matches(parts[0])) { "Use one lower_snake_case name:type per line." }
        val type = when (parts[1].lowercase()) {
            "text" -> ArgumentType.TEXT
            "decimal" -> ArgumentType.DECIMAL
            "date" -> ArgumentType.DATE
            else -> throw IllegalArgumentException("Field types are text, decimal or date.")
        }
        RecordField(parts[0], type)
    }
    require(fields.first().type == ArgumentType.TEXT) { "The first field on each screen must be text." }
    require(fields.distinctBy { it.name }.size == fields.size) { "Field names must be unique on each screen." }
    return fields
}

internal data class LinkedDetailDraft(val label: String = "", val fields: String = "", val formula: String = "") {
    constructor(details: LinkedDetails) : this(details.label, linkedFieldsText(details.fields), details.formula.orEmpty())
    fun checked() = LinkedDetails(label.trim(), parseLinkedFields(fields), formula.trim().ifEmpty { null })
}

@Composable
internal fun LinkedDetailInputs(owner: String, draft: LinkedDetailDraft, enabled: Boolean, related: Boolean = false,
    update: (LinkedDetailDraft) -> Unit) {
    val title = if (related) "Related list" else "Third screen"
    Text(title, color = Mint, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
    Text("Each entry here belongs to one record in ${owner.ifBlank { "the second screen" }}.", color = Soft)
    if (related) ToolButton("Use a parts example", enabled) {
        update(LinkedDetailDraft("Parts", "item:text\nquantity:decimal\nprice:decimal", "quantity * price"))
    } else ToolButton("Use invoice example", enabled) {
        update(LinkedDetailDraft("Invoices", "label:text\namount:decimal", "amount"))
    }
    OutlinedTextField(draft.label, { if (it.length <= 32) update(draft.copy(label = it)) },
        label = { Text("$title name") }, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(draft.fields, { if (it.length <= 240) update(draft.copy(fields = it)) },
        label = { Text("$title fields") }, enabled = enabled, minLines = 2, modifier = Modifier.fillMaxWidth())
    Text("Use one name:type per line. Start with text, then use text, decimal or date.", color = Soft)
    OutlinedTextField(draft.formula, { if (it.length <= 120) update(draft.copy(formula = it)) },
        label = { Text("$title calculation (optional)") }, enabled = enabled,
        singleLine = true, modifier = Modifier.fillMaxWidth())
}

internal const val SALON_PRICING_EXAMPLE = "Make an app called Spruce with clients, visits and invoices. " +
    "Clients have name. Visits have service, status, fee and net. Invoices have label and amount. " +
    "Total net per client. Total amount per visit."

@Composable
internal fun SalonPricingExample(work: Workspace) {
    ToolButton("Try salon pricing", enabled = !work.saving) {
        work.showTool(LinkedTool(requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))))
    }
}

@Composable
internal fun LinkedEditor(work: Workspace, initial: Definition?, review: (Definition?) -> Unit,
    save: (Definition) -> Unit, close: () -> Unit, message: String?, generatedBy: PhoneModel? = null) {
    val initialSpec = initial?.linked
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var parents by remember { mutableStateOf(initialSpec?.parents ?: "") }
    var children by remember { mutableStateOf(initialSpec?.children ?: "") }
    var parentFields by remember { mutableStateOf(initialSpec?.parentFields?.let(::linkedFieldsText) ?: "") }
    var childFields by remember { mutableStateOf(initialSpec?.childFields?.let(::linkedFieldsText) ?: "") }
    var formula by remember { mutableStateOf(initialSpec?.formula.orEmpty()) }
    var detail by remember { mutableStateOf(initialSpec?.details?.let { LinkedDetailDraft(it) }) }
    var includeDetails by remember { mutableStateOf(detail != null) }
    var reviewing by remember { mutableStateOf(initial != null) }
    var candidate by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf(message) }
    fun example(projects: Boolean) {
        includeDetails = false
        if (projects) {
            title = "Projects"; parents = "Projects"; children = "Tasks"
            parentFields = "name:text\ndeadline:date"; childFields = "task:text\nhours:decimal\nrate:decimal"; formula = "hours * rate"
        } else {
            title = "Customers"; parents = "Customers"; children = "Orders"
            parentFields = "name:text"; childFields = "item:text\nquantity:decimal\nprice:decimal"; formula = "quantity * price"
        }
        error = null
    }
    fun build(): Definition = linkedDefinition(title.trim(), LinkedSpec(parents.trim(), parseLinkedFields(parentFields),
        children.trim(), parseLinkedFields(childFields), formula.trim().ifEmpty { null },
        if (includeDetails) (detail ?: LinkedDetailDraft()).checked() else null))
    ToolPage(if (reviewing) "Review linked app" else "Design linked app", work,
        back = { if (reviewing) { review(null); reviewing = false; error = null } else close() }, issue = error ?: work.error) {
        if (reviewing) {
            val design = candidate
            val spec = design?.linked
            if (design != null && spec != null) {
                if (generatedBy != null && design === initial) {
                    Text("${generatedBy.label} · Checks passed", color = Mint)
                }
                ToolCard {
                    Text(design.title, fontSize = 23.sp, color = White, fontWeight = FontWeight.SemiBold)
                    val levels = listOfNotNull(spec.parents to spec.parentFields, spec.children to spec.childFields,
                        spec.details?.let { it.label to it.fields })
                    for ((name, fields) in levels) {
                        HorizontalDivider(color = Hairline)
                        Text(name, fontSize = 18.sp, color = Mint, fontWeight = FontWeight.Medium)
                        for (field in fields) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(field.name.linkedCaption(), color = White, modifier = Modifier.weight(1f))
                            Text(field.type.name.lowercase(), color = Soft)
                        }
                    }
                    spec.formula?.let {
                        HorizontalDivider(color = Hairline)
                        Detail("Calculation for each entry in ${spec.children}", it)
                    }
                    spec.details?.let { last ->
                        Text("Each entry in ${last.label} belongs to one record in ${spec.children}.", color = Soft)
                        last.formula?.let { Detail("Calculation for each entry in ${last.label}", it) }
                    }
                }
                Text("Open a record in ${spec.parents} to see its entries in ${spec.children}." +
                    if (spec.formula != null || spec.details?.formula != null) " Each value rounds to two decimals before it is added to the total." else "",
                    color = Soft, lineHeight = 22.sp)
                if (spec.childFields.map { it.name }.containsAll(listOf("status", "fee", "net"))) {
                    Text("After saving, open Edit design → Business rule to choose when to discount the fee.", color = Soft)
                }
                ToolButton("Save linked app", enabled = !work.saving, primary = true) {
                    save(design)
                }
                ToolButton("Edit design", enabled = !work.saving) { review(null); reviewing = false; error = null }
            } else Text("This design has no linked screens. Edit the design to continue.", color = Soft)
        } else {
            Text("Start with two screens and add a third if needed. Review the fields before saving.", color = Soft, lineHeight = 22.sp)
            ToolButton("Use Projects and Tasks example", enabled = !work.saving) { example(true) }
            ToolButton("Use Customers and Orders example", enabled = !work.saving) { example(false) }
            SalonPricingExample(work)
            OutlinedTextField(title, { if (it.length <= 48) title = it }, label = { Text("App name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Parent screen", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            OutlinedTextField(parents, { if (it.length <= 32) parents = it }, label = { Text("Parent screen name (plural)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(parentFields, { if (it.length <= 240) parentFields = it }, label = { Text("Parent fields") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("Child screen", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            OutlinedTextField(children, { if (it.length <= 32) children = it }, label = { Text("Child screen name (plural)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(childFields, { if (it.length <= 240) childFields = it }, label = { Text("Child fields") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("Enter one field per line as name:type, such as item:text. Use lowercase names and text, decimal or date. Start each screen with a text field and add up to five more fields.", color = Soft, lineHeight = 22.sp)
            OutlinedTextField(formula, { if (it.length <= 120) formula = it }, label = { Text("Optional calculation") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Use decimal fields from the child screen, +, -, *, / and parentheses. Each result rounds to two decimals before it is added to the total.", color = Soft, lineHeight = 22.sp)
            if (includeDetails) {
                LinkedDetailInputs(children, detail ?: LinkedDetailDraft(), !work.saving) { detail = it }
            }
            ToolButton(if (includeDetails) "Leave out third screen" else "Add a third screen", enabled = !work.saving) {
                includeDetails = !includeDetails
            }
            ToolButton("Review linked app", enabled = !work.saving, primary = true) {
                try { candidate = build(); review(candidate); error = null; reviewing = true } catch (e: IllegalArgumentException) { error = e.message }
            }
        }
        TextButton(onClick = close, enabled = !work.saving) { Text("Discard and close") }
    }
}
