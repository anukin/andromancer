package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun LinkedRow.referenceName(fields: List<RecordField>) = values.getValue(fields.first().name) + " · #" + id

@Composable
private fun ConnectionPager(offset: Int, count: Int, enabled: Boolean, move: (Int) -> Unit) {
    if (count <= LINKED_PAGE_SIZE) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { move(offset - LINKED_PAGE_SIZE) }, enabled = enabled && offset > 0) {
            Text("Previous page")
        }
        TextButton(onClick = { move(offset + LINKED_PAGE_SIZE) }, enabled = enabled && offset + LINKED_PAGE_SIZE < count) {
            Text("Next page")
        }
    }
}

@Composable
internal fun LinkedReferenceScreen(
    work: Workspace, app: SavedApp, owner: LinkedRow, child: LinkedRow, current: LinkedRow?, close: () -> Unit,
) {
    val spec = requireNotNull(app.definition.linked)
    val role = requireNotNull(spec.reference)
    var offset by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<LinkedReferenceReview?>(null) }
    var issue by remember(offset) { mutableStateOf<String?>(null) }
    var page by remember(offset) { mutableStateOf<LinkedPage?>(null) }
    LaunchedEffect(offset) {
        try {
            page = work.linkedPage(app, null, offset)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "Could not load the records. Reopen the app to check for changes." }
    }
    fun choose(target: LinkedRow?) { work.reviewReference(app, owner.id, child, target) { review = it } }
    val proposed = review
    key(offset) {
        ToolPage(if (proposed == null) role else "Review link", work, close = close,
            back = { if (proposed == null) close() else review = null }, issue = issue ?: work.error) {
            ToolCard {
                Detail(spec.children, child.referenceName(spec.childFields))
                Detail("Original owner · ${spec.parents}", owner.referenceName(spec.parentFields))
                Detail("Current link", current?.referenceName(spec.parentFields) ?: "None")
            }
            if (proposed != null) {
                Detail(role, proposed.target?.referenceName(spec.parentFields) ?: "Remove link")
                Text("The original owner keeps this record and its total. This link only changes how you find it.",
                    color = Soft, lineHeight = 22.sp)
                ToolButton(if (proposed.target == null) "Remove link" else "Save link", !work.saving, primary = true) {
                    work.saveReference(proposed, close)
                }
                ToolButton("Cancel", !work.saving, click = close)
            } else {
                current?.let { ToolButton("Review unlink", !work.saving) { choose(null) } }
                Text("Choose another record in ${spec.parents}. Check the number beside the name.", color = Soft)
                page?.let { options ->
                    val choices = options.rows.filter { it.id != owner.id && it.id != current?.id }
                    if (choices.isEmpty()) Text("No other choices on this page.", color = Soft)
                    for (row in choices) {
                        ToolButton("Choose · " + row.referenceName(spec.parentFields), !work.saving) { choose(row) }
                    }
                    ConnectionPager(offset, options.count, !work.saving) { offset = it }
                } ?: if (issue == null) Text("Loading…", color = Soft) else Unit
            }
        }
    }
}

@Composable
internal fun LinkedIncomingScreen(
    work: Workspace, app: SavedApp, target: LinkedRow, count: Int, close: () -> Unit, open: (IncomingLink) -> Unit,
) {
    val spec = requireNotNull(app.definition.linked)
    var offset by remember { mutableIntStateOf(0) }
    var links by remember(offset) { mutableStateOf<List<IncomingLink>?>(null) }
    var issue by remember(offset) { mutableStateOf<String?>(null) }
    LaunchedEffect(offset) {
        try {
            links = withContext(Dispatchers.IO) { work.store.incomingLinks(app, target, offset) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "These links may have changed. Reopen the app." }
    }
    key(offset) {
        ToolPage("Incoming links", work, back = close, close = close, issue = issue) {
            Detail(requireNotNull(spec.reference), target.referenceName(spec.parentFields))
            Text("These records count toward the total for their original owner.", color = Soft, lineHeight = 22.sp)
            links?.let { rows ->
                for (entry in rows) ToolCard {
                    Detail(spec.children, entry.child.referenceName(spec.childFields))
                    Detail("Original owner", entry.owner.referenceName(spec.parentFields))
                    spec.value(entry.child.values)?.let { Detail("Calculated value", it) }
                    ToolButton(if (spec.details == null) "Open owner" else "Open record", !work.saving) { open(entry) }
                }
                ConnectionPager(offset, count, !work.saving) { offset = it }
            } ?: if (issue == null) Text("Loading…", color = Soft) else Unit
        }
    }
}
