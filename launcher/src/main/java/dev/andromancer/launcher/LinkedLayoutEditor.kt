package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
private fun MoveRow(
    label: String, position: Int, count: Int, enabled: Boolean, selected: Boolean? = null,
    select: () -> Unit = {}, move: (Int) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val toggle = if (selected == null) Modifier else Modifier.selectable(
            selected = selected, enabled = enabled, role = Role.RadioButton, onClick = select)
        Row(Modifier.weight(1f).heightIn(min = 48.dp).then(toggle).semantics {
            stateDescription = "${position + 1} of $count"
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selected != null) RadioButton(selected, onClick = null, enabled = enabled)
            else Text("${position + 1}", color = Soft, style = MaterialTheme.typography.labelLarge)
            Text(label, color = if (selected == true) Mint else White, style = MaterialTheme.typography.bodyLarge)
        }
        for (step in listOf(-1, 1)) {
            val direction = if (step < 0) "up" else "down"
            val canMove = enabled && position + step in 0 until count
            IconButton(onClick = { move(step) }, enabled = canMove, modifier = Modifier.size(48.dp).semantics {
                contentDescription = "Move $label $direction"
                stateDescription = "${position + 1} of $count"
            }) {
                Box(Modifier.rotate(90f * step)) { Glyph(Symbol.Arrow, if (canMove) Mint else Soft.copy(alpha = .3f)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedLayoutEditor(
    spec: LinkedSpec, panels: List<ScreenLayout>, enabled: Boolean, action: String,
    change: (List<ScreenLayout>) -> Unit, submit: () -> Unit,
) {
    val names = spec.listNames()
    var selected by remember(spec) { mutableIntStateOf(spec.screens().first().screen) }
    val current = panels.single { it.screen == selected }
    fun update(panel: ScreenLayout) = change(panels.map { if (it.screen == selected) panel else it })
    Text("Screen order", color = Mint, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() })
    Text("Choose a screen to arrange its fields. Use the arrows to move it in the app menu.", color = Soft)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        panels.forEachIndexed { index, item ->
            key(item.screen) {
                MoveRow(names.getValue(item.screen), index, panels.size, enabled, selected == item.screen,
                    select = { selected = item.screen }) { step ->
                    selected = item.screen
                    change(panels.moveItem(index, step))
                }
            }
        }
    }
    HorizontalDivider(color = Hairline)
    Text("Fields in ${names.getValue(selected)}", color = Mint, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() })
    val fields = spec.screenFields(selected)
    if (fields.size == 1) {
        Text(fields.single().name.linkedCaption(), color = White)
        Text("This screen has one field. Choose another screen to arrange more fields.", color = Soft)
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (columns in 1..2) {
                FilterChip(selected = current.columns == columns, enabled = enabled,
                    onClick = { update(current.copy(columns = columns)) },
                    label = { Text(if (columns == 1) "One column" else "Two columns") })
            }
        }
        if (current.columns == 2) Text("Fields stack when space is tight.", color = Soft)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            current.fields.forEachIndexed { index, field ->
                key(field) {
                    MoveRow(fields[field].name.linkedCaption(), index, fields.size, enabled) { step ->
                        update(current.copy(fields = current.fields.moveItem(index, step)))
                    }
                }
            }
        }
        val rule = when (selected) {
            1 -> spec.rule
            2 -> spec.details?.rule
            else -> null
        }
        rule?.let { Text("${it.output.linkedCaption()} appears at review. The app calculates it for you.", color = Soft) }
    }
    ToolButton(action, enabled && panels != spec.screens(), primary = true, click = submit)
    if (panels != spec.defaultScreens()) ToolButton("Reset layout", enabled) { change(spec.defaultScreens()) }
}

@Composable
internal fun LinkedLayoutSummary(spec: LinkedSpec) {
    val names = spec.listNames()
    for (panel in spec.screens()) {
        HorizontalDivider(color = Hairline)
        val list = if (panel.screen >= FIRST_RELATED) spec.relatedScreen(panel.screen) else null
        // Keep the owner in the heading even when a list appears before its owner in the preview.
        val label = if (list == null) names.getValue(panel.screen) else "${list.label} · ${names.getValue(list.owner)}"
        Text(label, color = Mint, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        if (list != null) {
            Text("A separate list for each record in ${names.getValue(list.owner)}.", color = Soft)
            list.formula?.let { Detail("Total per owner", it) }
        }
        if (panel.columns == 2) Text("Two columns when space allows", color = Soft)
        LinkedFieldGrid(spec.displayFields(panel.screen), panel.columns, preview = true) { field, paired ->
            if (paired) Detail(field.name.linkedCaption(), field.type.name.lowercase())
            else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(field.name.linkedCaption(), color = White, modifier = Modifier.weight(1f))
                Text(field.type.name.lowercase(), color = Soft)
            }
        }
    }
}
