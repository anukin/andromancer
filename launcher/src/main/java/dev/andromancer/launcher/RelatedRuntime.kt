package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class RelatedPath(val screen: Int, val owner: RelatedOwner, val caption: String)

@Composable internal fun RelatedActions(spec: LinkedSpec, screen: Int, row: LinkedRow, fields: List<RecordField>,
                                       enabled: Boolean, open: (RelatedPath) -> Unit) {
    val order = spec.screens().map { it.screen }
    for ((index, name) in spec.relatedChildren(screen).sortedBy { order.indexOf(it.first) }) {
        val caption = row.referenceName(fields)
        OutlinedButton(onClick = { open(RelatedPath(index, RelatedOwner(screen, row.id), caption)) },
            enabled = enabled, modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Open $name · $caption"
            }) { Text("$name · $caption") }
    }
}

@Composable internal fun RelatedRuntime(work: Workspace, app: SavedApp, start: List<RelatedPath>, leave: () -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    var trail by remember(start) { mutableStateOf(start) }
    val path = trail.last()
    val list = spec.relatedScreen(path.screen)
    val fields = spec.displayFields(path.screen)
    val columns = spec.panel(path.screen).columns
    val enabled = !work.saving
    val owner = spec.listNames().getValue(path.owner.screen)
    var offset by remember(path) { mutableIntStateOf(0) }
    var page by remember(app.recordVersion, path, offset) { mutableStateOf<LinkedPage?>(null) }
    var issue by remember(app.recordVersion, path, offset) { mutableStateOf<String?>(null) }
    var editing by remember(path) { mutableStateOf(false) }
    var before by remember(path) { mutableStateOf<LinkedRow?>(null) }
    val draft = remember(path, editing, before) { mutableStateMapOf<String, String>().apply {
        list.fields.forEach { put(it.name, before?.values?.get(it.name).orEmpty()) }
    } }
    val review = work.relatedReview?.takeIf { it.app === app && it.screen == path.screen && it.owner == path.owner }
    fun close() {
        work.dismissRelated()
        leave()
    }
    fun back() {
        work.dismissRelated()
        when {
            review != null -> if (review.values == null) before = null
            editing -> { editing = false; before = null }
            trail.size > 1 -> trail = trail.dropLast(1)
            else -> leave()
        }
    }
    LaunchedEffect(app, path, offset) {
        try {
            val result = withContext(Dispatchers.IO) { work.store.relatedPage(app, path.screen, path.owner, offset) }
            if (result.rows.isEmpty() && offset > 0) offset = (offset - LINKED_PAGE_SIZE).coerceAtLeast(0)
            else page = result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            issue = "The records may have changed. Reopen the list."
        }
    }
    val title = when {
        review != null && review.values == null -> "Delete record?"
        review != null -> "Review record"
        editing -> if (before == null) "New record" else "Edit record"
        else -> list.label
    }
    key(path, offset) {
        ToolPage(title, work, back = ::back, close = ::close, issue = issue ?: work.error) {
            Text(app.definition.title + " · " + list.label, color = Mint, fontWeight = FontWeight.Medium)
            for (step in trail) Detail(spec.listNames().getValue(step.owner.screen), step.caption)
            when {
                review != null -> {
                    val remove = review.values == null
                    val values = review.values ?: requireNotNull(review.before).values
                    review.before?.let { Detail("Record number", "#${it.id}") }
                    ToolCard {
                        LinkedFieldGrid(fields, columns) { field, _ ->
                            val old = review.before?.values?.get(field.name)
                            val value = values.getValue(field.name)
                            Detail(field.name.linkedCaption(), if (old == null || old == value) value else "$old → $value")
                        }
                        review.amount?.let { Detail("Calculated value", it) }
                    }
                    if (remove) Text("This removes just this record. It cannot be undone.", color = Soft)
                    ToolButton(if (remove) "Confirm delete" else "Save record", enabled, primary = !remove) {
                        work.saveRelated(review) {
                            if (!remove && review.before == null) offset = 0
                            before = null
                            editing = false
                        }
                    }
                    ToolButton(if (remove) "Cancel" else "Edit record", enabled, click = ::back)
                }
                editing -> {
                    LinkedRecordForm(fields, columns, draft, enabled)
                    list.formula?.let { Text("Calculation · $it", color = Soft) }
                    ToolButton("Review record", enabled, primary = true) {
                        work.reviewRelated(app, path.screen, path.owner, before, draft.toMap())
                    }
                    ToolButton("Discard", enabled, click = ::back)
                }
                else -> page?.let { data ->
                    ToolCard {
                        Text(chartRecordCount(data.count), color = Mint, fontSize = 20.sp)
                        data.total?.let { Detail("Total for this ${linkedEntity(owner)}", it) }
                    }
                    ToolButton("Add record · ${list.label}", enabled, primary = true) {
                        before = null
                        editing = true
                    }
                    for (row in data.rows) ToolCard {
                        Text(row.referenceName(list.fields), color = White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        val extra = fields.filterNot { it == list.fields.first() }
                        if (extra.isNotEmpty()) LinkedFieldGrid(extra, columns) { field, _ ->
                            Detail(field.name.linkedCaption(), row.values.getValue(field.name))
                        }
                        list.value(row.values)?.let { Detail("Calculated value", it) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { before = row; editing = true }, enabled = enabled,
                                modifier = Modifier.semantics { contentDescription = "Edit · #${row.id}" }) { Text("Edit") }
                            TextButton(onClick = { work.reviewRelated(app, path.screen, path.owner, row, null) }, enabled = enabled,
                                modifier = Modifier.semantics { contentDescription = "Delete · #${row.id}" }) { Text("Delete") }
                        }
                        RelatedActions(spec, path.screen, row, list.fields, enabled) { trail = trail + it }
                    }
                    if (offset > 0 || data.count > data.rows.size) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = enabled && offset > 0, onClick = { offset -= LINKED_PAGE_SIZE }) { Text("Previous page") }
                            TextButton(enabled = enabled && offset + data.rows.size < data.count,
                                onClick = { offset += LINKED_PAGE_SIZE }) { Text("Next page") }
                        }
                    }
                } ?: if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else Unit
            }
        }
    }
}
