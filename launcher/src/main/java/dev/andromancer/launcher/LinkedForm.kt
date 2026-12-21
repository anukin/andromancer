package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal fun pairLinkedFields(fields: List<RecordField>, columns: Int, widthDp: Float, fontScale: Float) =
    columns == 2 && fields.size > 1 && widthDp >= 336 * fontScale.coerceAtLeast(1f) + 12 &&
        fields.all { it.name.length <= 14 }

/** The same row-major traversal is used for keyboard entry, previews and confirmation. */
@Composable
internal fun LinkedFieldGrid(
    fields: List<RecordField>, columns: Int, preview: Boolean = false,
    content: @Composable (RecordField, Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // The summary sits inside a ToolCard. Preview the width of the actual form outside it.
        val width = if (preview) maxWidth + 36.dp else maxWidth
        val paired = pairLinkedFields(fields, columns, width.value, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (group in fields.chunked(if (paired) 2 else 1)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (field in group) key(field.name) {
                        Column(Modifier.weight(1f)) { content(field, paired) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LinkedRecordForm(
    fields: List<RecordField>, columns: Int, values: MutableMap<String, String>, enabled: Boolean,
) {
    LinkedFieldGrid(fields, columns) { field, paired ->
        val title = field.name.linkedCaption()
        val type = field.type.name.lowercase()
        OutlinedTextField(values[field.name].orEmpty(), {
            if (it.length <= MAX_ITEM_LENGTH) values[field.name] = it
        }, label = { Text(if (paired) title else "$title · $type") },
            supportingText = if (paired) ({ Text(type) }) else null,
            keyboardOptions = if (field.type == ArgumentType.DECIMAL)
                KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}
