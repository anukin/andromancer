package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

internal const val RECENT_ENTRIES = 3

// Preserve the original absolute position and, for a database page, the exact row identity.
internal data class EntryRef(val index: Int, val value: Record, val rowId: Long? = null)

internal fun RecordPage.references() = rows.map { EntryRef(it.index, it.value, it.id) }

internal data class PageRead<T : Any>(val value: T? = null, val error: String? = null) {
    @Composable
    fun Status() {
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
        else if (value == null) Text("Loading…", color = Soft)
    }
}

/** A new query or write invalidates the visible result immediately, including its edit targets. */
@Composable
internal fun <T : Any> pageRead(vararg keys: Any?, read: suspend () -> T): PageRead<T> {
    var result by remember(*keys) { mutableStateOf(PageRead<T>()) }
    LaunchedEffect(*keys) {
        result = try {
            PageRead(read())
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            PageRead(error = e.message ?: "Check your search or reopen the app.")
        } catch (_: Exception) {
            PageRead(error = "Could not load entries. Please reopen the app.")
        }
    }
    return result
}

@Composable
internal fun readEntries(
    work: Workspace, app: SavedApp, after: PageCursor? = null, search: String = "",
    day: LocalDate? = null, filters: Record = emptyMap(),
): PageRead<RecordPage> {
    val query = search.trim()
    if (after == null && query.isEmpty() && day == null && filters.isEmpty()) {
        return PageRead(requireNotNull(app.overview).first)
    }
    return pageRead(app, after, query, day, filters) {
        work.recordPage(app, after, query, day, filters)
    }
}

@Composable
private fun PageControls(
    label: String, offset: Int, hasNext: Boolean, enabled: Boolean,
    previous: () -> Unit, next: () -> Unit,
) {
    if (offset == 0 && !hasNext) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = previous, enabled = enabled && offset > 0,
            modifier = Modifier.semantics { contentDescription = "Previous $label" }) { Text("Previous") }
        Text("Page ${offset / RECORD_PAGE_SIZE + 1}", color = Soft,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(onClick = next, enabled = enabled && hasNext,
            modifier = Modifier.semantics { contentDescription = "Next $label" }) { Text("Next") }
    }
}

// Group and customer listings provide a bounded set of names, without counting all distinct values.
@Composable
internal fun GroupControls(
    label: String, offset: Int, size: Int?, enabled: Boolean, jump: (Int) -> Unit,
) {
    val hasNext = size != null && size > RECORD_PAGE_SIZE
    PageControls(label, offset, hasNext, enabled, previous = { jump(offset - RECORD_PAGE_SIZE) },
        next = { jump(offset + RECORD_PAGE_SIZE) })
}

// A separate window keeps the entry draft, selected day and scroll position mounted underneath.
@Composable
internal fun EntryBrowser(
    work: Workspace, initialQuery: String = "", filters: Record = emptyMap(),
    selectedDay: LocalDate? = null,
    close: () -> Unit, card: @Composable (EntryRef) -> Unit,
) {
    val app = work.current ?: return
    val definition = app.definition
    val enabled = !work.saving
    var search by remember { mutableStateOf(initialQuery) }
    // Keep only the boundary of each visited page. The cards occupy at most one page.
    var cursors by remember(app, search.trim(), filters, selectedDay) { mutableStateOf(emptyList<PageCursor>()) }
    val history = cursors
    val read = if (app.overview != null) readEntries(work, app, history.lastOrNull(), search, selectedDay, filters)
        else null
    val entries = remember(app, read, search, filters, selectedDay) {
        if (read == null) {
            val rows = if (filters.isEmpty()) app.data.records else filterRecords(definition.fields, app.data.records, filters)
            val day = if (definition.form != null || isPeriodTracker(definition))
                definition.fields.firstOrNull { it.type == ArgumentType.DATE }?.name else null
            formRows(rows, search, day, selectedDay).map { EntryRef(it.index, it.value) }
        } else read.value?.references().orEmpty()
    }
    val total = read?.value?.total ?: entries.size
    Dialog(onDismissRequest = { if (enabled) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            decorFitsSystemWindows = false)) {
        val focus = LocalFocusManager.current
        val scroll = rememberLazyListState()
        LaunchedEffect(app, history.size) { scroll.scrollToItem(0) }
        Box(Modifier.fillMaxSize().background(Ink).safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 20.dp)) {
                TextButton(onClick = close, enabled = enabled) {
                    Text(if (definition.form != null) "‹  Back to form" else "‹  Back to tracker")
                }
                if (isPeriodTracker(definition)) work.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll,
                    verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    item { Text(definition.title, color = White, fontSize = 26.sp) }
                    item {
                        val label = when {
                            selectedDay != null -> "Search $selectedDay"
                            filters.isEmpty() -> "Search all entries"
                            else -> "Search filtered entries"
                        }
                        FieldInput(label, ArgumentType.TEXT, search, enabled) { search = it }
                    }
                    item(key = "matches") {
                        if (read != null && read.value == null) read.Status()
                        else Text(when {
                            app.overview == null && app.data.records.isEmpty() -> "No entries yet"
                            total == 0 -> "No matching entries"
                            total == 1 -> "1 entry"
                            else -> "$total entries"
                        }, color = Soft, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    items(entries, key = { it.rowId?.let { id -> "row-$id" } ?: "entry-${it.index}" }) { card(it) }
                }
                val after = read?.value?.next
                PageControls("entries", history.size * RECORD_PAGE_SIZE, after != null, enabled,
                    previous = { focus.clearFocus(); cursors = history.dropLast(1) },
                    next = {
                        focus.clearFocus()
                        if (after != null) cursors = history + after
                    })
            }
        }
    }
}
