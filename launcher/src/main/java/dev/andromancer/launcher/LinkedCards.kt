package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LinkedCards(
    spec: LinkedSpec,
    selected: LinkedRow?,
    result: LinkedPage,
    enabled: Boolean,
    display: List<RecordField>,
    columns: Int,
    customized: Boolean,
    open: (LinkedRow) -> Unit,
    edit: (LinkedRow) -> Unit,
    remove: (LinkedRow) -> Unit,
    connect: (LinkedRow) -> Unit,
    actions: @Composable (LinkedRow) -> Unit,
) {
    val fields = if (selected == null) spec.parentFields else spec.childFields
    val extra = display.filterNot { it == fields.first() }
    for (row in result.rows) {
        val label = row.values.getValue(fields.first().name)
        if (selected == null || spec.details != null) {
            val next = if (selected == null) spec else spec.detailSpec()
            val summary = result.summaries.getValue(row.id)
            Surface(onClick = { open(row) }, enabled = enabled, color = Panel,
                shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = "Open · $label · #${row.id}"
                }) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, modifier = Modifier.weight(1f), color = White,
                            fontSize = 21.sp, fontWeight = FontWeight.Medium, lineHeight = 26.sp)
                        Text("#${row.id}", color = Soft, fontSize = 13.sp)
                        Spacer(Modifier.width(12.dp))
                        Glyph(Symbol.Arrow, Mint, 20)
                    }
                    if (customized && extra.isNotEmpty()) {
                        LinkedFieldGrid(extra.take(2), columns) { field, _ ->
                            Detail(field.name.linkedCaption(), row.values.getValue(field.name))
                        }
                    } else if (selected != null) {
                        val date = fields.firstOrNull { it.type == ArgumentType.DATE }
                        if (date != null) Text(row.values.getValue(date.name), color = Soft)
                    }
                    if (selected != null) spec.value(row.values)?.let { Detail("Calculated value", it) }
                    HorizontalDivider(color = Hairline)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${next.children} · ${summary.count}", modifier = Modifier.weight(1f),
                            fontSize = 15.sp, color = Soft)
                        summary.total?.let { amount ->
                            Text(amount, fontSize = 20.sp, color = Mint, fontWeight = FontWeight.Medium)
                        }
                    }
                    LinkedBalanceView(spec, row, result)
                }
            }
        } else ToolCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, modifier = Modifier.weight(1f), color = White, fontWeight = FontWeight.Medium,
                    fontSize = 20.sp, lineHeight = 25.sp)
                Text("#${row.id}", color = Soft, fontSize = 13.sp)
            }
            if (extra.isNotEmpty()) LinkedFieldGrid(extra, columns) { field, paired ->
                if (paired) Detail(field.name.linkedCaption(), row.values.getValue(field.name))
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(field.name.linkedCaption(), color = Soft, modifier = Modifier.weight(1f))
                    Text(row.values.getValue(field.name), color = White, modifier = Modifier.weight(1f))
                }
            }
            spec.value(row.values)?.let { Text(it, color = Mint, fontSize = 21.sp) }
            LinkedBalanceView(spec, row, result)
            Row {
                TextButton(onClick = { edit(row) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "Edit · #${row.id}" }) { Text("Edit") }
                TextButton(onClick = { remove(row) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "Delete · #${row.id}" }) { Text("Delete") }
            }
        }
        actions(row)
        val role = spec.reference ?: continue
        if (selected != null) {
            val current = result.references[row.id]?.referenceName(spec.parentFields) ?: "Choose"
            OutlinedButton(onClick = { connect(row) }, enabled = enabled, modifier = Modifier.fillMaxWidth()
                .semantics { contentDescription = "$role · $label · #${row.id}" }) {
                Text("$role · $current")
            }
        } else result.incoming[row.id]?.let { count ->
            TextButton(onClick = { connect(row) }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "Incoming links · $label · #${row.id}" }) {
                Text("$role · $count linked")
            }
        }
    }
}

@Composable
private fun LinkedBalanceView(spec: LinkedSpec, row: LinkedRow, result: LinkedPage) {
    val total = result.balances[row.id] ?: return
    val calculation = spec.rollup ?: return
    val operation = if (calculation.subtract) "−" else "+"
    HorizontalDivider(color = Hairline)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(calculation.name, color = White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text("${total.left} $operation ${total.right}", color = Soft, fontSize = 14.sp)
        }
        Text(total.result, fontSize = 20.sp, color = Mint, fontWeight = FontWeight.Medium)
    }
}
