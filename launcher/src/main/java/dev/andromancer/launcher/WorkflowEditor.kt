package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun String.workflowCaption() = replace('_', ' ').replaceFirstChar { it.uppercase() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkflowEditor(designs: List<SavedDesign>, presetSource: SavedDesign?, presetTarget: SavedDesign?,
    suggestedName: String, busy: Boolean, issue: String?,
    save: (String, SavedDesign, SavedDesign, Map<String, String>, Record) -> Unit, close: () -> Unit) {
    val eligible = designs.filter { it.canCopyRows() }
    var source by remember { mutableStateOf(presetSource?.takeIf { it in eligible }) }
    var target by remember { mutableStateOf(presetTarget?.takeIf { it in eligible && it.id != source?.id }) }
    var name by remember { mutableStateOf(suggestedName) }
    var choosing by remember { mutableStateOf(source == null || target == null) }
    var reviewing by remember { mutableStateOf(false) }
    var localIssue by remember { mutableStateOf<String?>(null) }
    val mappings = remember(source, target) { mutableStateMapOf<String, String>().apply {
        val from = source?.definition?.fields.orEmpty()
        for (field in target?.definition?.fields.orEmpty()) {
            from.firstOrNull { it.name == field.name && it.type == field.type }?.let { put(field.name, it.name) }
        }
    } }
    val constants = remember(source, target) { mutableStateMapOf<String, String>() }
    val fixed = remember(source, target) { mutableStateMapOf<String, Boolean>() }
    fun validated(): Pair<Map<String, String>, Record> {
        val from = requireNotNull(source)
        val to = requireNotNull(target)
        require(name.isNotBlank()) { "Enter a workflow name." }
        require(mappings.isNotEmpty()) { "Map at least one source field." }
        val normalized = buildMap {
            for (field in to.definition.fields) {
                if (fixed[field.name] == true) put(field.name, field.normalize(constants[field.name].orEmpty()))
                else require(field.name in mappings) { "Choose a source or fixed value for ${field.name.workflowCaption()}." }
            }
        }
        val validated = validateWorkflow(name.trim(), from, to, mappings.toMap(), normalized)
        return validated.mapping to validated.constants
    }
    BackHandler(enabled = !busy) { if (reviewing) reviewing = false else close() }
    val scroll = rememberScrollState()
    LaunchedEffect(choosing, reviewing, localIssue, issue) {
        scroll.scrollTo(if (localIssue == null && issue == null) 0 else scroll.maxValue)
    }
    Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        TextButton(onClick = { if (reviewing) reviewing = false else close() }, enabled = !busy) { Text("‹  Back") }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (reviewing) "Review workflow" else "Create workflow", color = White, fontSize = 29.sp,
                lineHeight = 35.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            if (reviewing) {
                val from = source
                val to = target
                if (from != null && to != null) {
                    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Detail("Workflow", name.trim())
                        Detail("Action", "Add one entry after review")
                        Detail("Source", from.label() + " · Version " + from.revision)
                        Detail("Target", to.label() + " · Version " + to.revision)
                        for (field in to.definition.fields) {
                            val value = if (fixed[field.name] == true)
                                "Fixed: " + runCatching { field.normalize(constants[field.name].orEmpty()) }.getOrDefault("")
                            else "From: " + mappings[field.name].orEmpty().workflowCaption()
                            Detail(field.name.workflowCaption(), value)
                        }
                    }
                    Text("Each future run needs a specific source record and a separate confirmation. No records are read now.",
                        color = Soft, lineHeight = 22.sp)
                    Button(onClick = {
                        try { val (map, values) = validated(); save(name.trim(), from, to, map, values) }
                        catch (e: IllegalArgumentException) { localIssue = e.message }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Save workflow") }
                    OutlinedButton(onClick = { reviewing = false }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Edit workflow") }
                }
            } else {
                OutlinedTextField(name, { name = it }, label = { Text("Workflow name") }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (choosing) {
                    Text("1 · Choose source", color = Mint, fontWeight = FontWeight.Medium)
                    if (eligible.size < 2) Text("Create two saved apps with fields to make a workflow.", color = Soft)
                    for (option in eligible) OutlinedButton(onClick = {
                        source = option
                        if (target?.id == option.id) target = null
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text((if (source == option) "Selected · " else "Select · ") + option.label() + " · Version " + option.revision)
                    }
                    if (source != null) {
                        Text("2 · Choose target", color = Mint, fontWeight = FontWeight.Medium)
                        for (option in eligible.filter { source?.workflowFieldsFor(it)?.isNotEmpty() == true }) OutlinedButton(onClick = { target = option },
                            enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text((if (target == option) "Selected · " else "Select · ") + option.label() + " · Version " + option.revision)
                        }
                    }
                    ToolButton("Map fields", source != null && target != null && !busy, true) {
                        localIssue = null
                        choosing = false
                    }
                }
                val from = source
                val to = target
                if (!choosing && from != null && to != null) {
                    Text(from.label() + " → " + to.label(), color = Mint, fontWeight = FontWeight.Medium)
                    TextButton(onClick = { choosing = true }, enabled = !busy) { Text("Change apps") }
                    Text("Pick a source or a fixed value for each field in " + to.definition.title + ".", color = Soft, lineHeight = 22.sp)
                    for (field in to.definition.fields) {
                        Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(field.name.workflowCaption() + " · " + field.type.name.lowercase(), color = White, fontWeight = FontWeight.Medium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (candidate in from.definition.fields.filter { it.type == field.type }) {
                                    val hint = field.name.workflowCaption() + " from " + candidate.name.workflowCaption()
                                    FilterChip(selected = fixed[field.name] != true && mappings[field.name] == candidate.name,
                                        onClick = {
                                            fixed[field.name] = false
                                            mappings[field.name] = candidate.name
                                            constants.remove(field.name)
                                        }, label = { Text(candidate.name.workflowCaption()) }, enabled = !busy,
                                        modifier = Modifier.semantics { contentDescription = hint })
                                }
                                FilterChip(selected = fixed[field.name] == true,
                                    onClick = { fixed[field.name] = true; mappings.remove(field.name) },
                                    label = { Text("Fixed") }, enabled = !busy, modifier = Modifier.semantics {
                                        contentDescription = "Set fixed " + field.name.workflowCaption()
                                    })
                            }
                            if (fixed[field.name] == true) OutlinedTextField(constants[field.name].orEmpty(),
                                { constants[field.name] = it }, label = { Text("Fixed " + field.name.workflowCaption()) }, enabled = !busy,
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                        }
                    }
                    Button(onClick = {
                        try { validated(); localIssue = null; reviewing = true }
                        catch (e: IllegalArgumentException) { localIssue = e.message }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Review workflow") }
                }
            }
            (localIssue ?: issue)?.let { Text(it, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            TextButton(onClick = close, enabled = !busy) { Text("Dismiss") }
        }
    }
}
