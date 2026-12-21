package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ReorderColor = Color(0xFFFFD4AD)
private const val STOCK_READ_ERROR = "Couldn’t load stock. Reopen the app to check the latest counts."

@Composable
internal fun StockActivityButton(work: Workspace, app: SavedApp) {
    var open by remember(app.id, app.revision) { mutableStateOf(false) }
    var low by remember(app) { mutableStateOf<Int?>(null) }
    LaunchedEffect(app) {
        try { low = withContext(Dispatchers.IO) { work.store.lowStockCount(app) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { low = -1 }
    }
    val focus = LocalFocusManager.current
    OutlinedButton({ focus.clearFocus(); open = true }, Modifier.fillMaxWidth().heightIn(min = 50.dp),
        enabled = !work.saving) {
        Text("Stock activity")
        val value = low
        if (value != null && value != 0) {
            Spacer(Modifier.width(12.dp))
            Text(if (value < 0) "Check stock" else "$value low", color = ReorderColor, fontWeight = FontWeight.Medium)
        }
    }
    // Keep the active form and any unsaved text mounted behind the read-only history.
    if (open) StockActivity(work, app) { open = false }
}

@Composable
private fun StockActivity(work: Workspace, app: SavedApp, close: () -> Unit) {
    var selection by remember { mutableStateOf<StockItem?>(null) }
    var lowOnly by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    val selected = selection
    fun back() {
        if (work.saving) return
        if (selected != null) selection = null else close()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                if (selected == null) {
                    StockList(work, app, lowOnly, offset, search,
                        filter = { lowOnly = it; offset = 0 }, move = { offset = it },
                        find = { search = it; offset = 0 }, select = { selection = it }, close = close)
                } else StockDetail(work, app, selected, ::back, close) { level ->
                    selection = selected.copy(reorder = level)
                    offset = 0
                }
            }
        }
    }
}

@Composable
private fun StockList(
    work: Workspace, app: SavedApp, lowOnly: Boolean, offset: Int, search: String, filter: (Boolean) -> Unit,
    move: (Int) -> Unit, find: (String) -> Unit, select: (StockItem) -> Unit, close: () -> Unit,
) {
    var page by remember(app, lowOnly, offset, search) { mutableStateOf<StockPage?>(null) }
    var problem by remember(app, lowOnly, offset, search) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, lowOnly, offset, search) {
        try { page = withContext(Dispatchers.IO) { work.store.stockItems(app, lowOnly, offset, search) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { problem = STOCK_READ_ERROR }
    }
    val result = page
    key(lowOnly, offset) {
        ToolPage("Stock activity", work, close, problem ?: work.error, close) {
            Text(app.definition.title, color = White, fontSize = 20.sp)
            OutlinedTextField(search, { if (it.length <= 100) find(it) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Find an item") }, singleLine = true, enabled = !work.saving)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(!lowOnly, { filter(false) }, { Text("All items") })
                FilterChip(lowOnly, { filter(true) }, { Text(result?.let { "Low stock · ${it.low}" } ?: "Low stock") })
            }
            when {
                result == null && problem == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result == null -> Unit
                result.total == 0 -> Text(when {
                    search.isNotBlank() -> "No matching items."
                    lowOnly -> "No items at or below their reorder level."
                    else -> "Add your first item in the inventory form."
                }, color = Soft)
                else -> {
                    Text("Choose an item to see its movements or set a reorder level.", color = Soft, lineHeight = 22.sp)
                    for (item in result.items) {
                        Surface(onClick = { select(item) }, color = Panel, shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Stock history · ${item.name}" }) {
                            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(item.name, color = White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                                    Text(item.levelLabel(), color = if (item.low) ReorderColor else Soft)
                                }
                                Text("${item.units} left", color = if (item.low) ReorderColor else Mint, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    StockPages(result.total, offset, move)
                }
            }
        }
    }
}

private fun StockItem.levelLabel() = when {
    low -> "Low stock · Reorder at $reorder"
    reorder != null -> "Reorder at $reorder"
    else -> "No reorder level"
}

@Composable
private fun StockPages(total: Int, offset: Int, move: (Int) -> Unit) {
    if (total <= RECORD_PAGE_SIZE) return
    val end = minOf(total, offset + RECORD_PAGE_SIZE)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ move(offset - RECORD_PAGE_SIZE) }, enabled = offset > 0) { Text("Previous") }
        Text("${offset + 1}–$end of $total", color = Soft)
        TextButton({ move(end) }, enabled = end < total) { Text("Next") }
    }
}

@Composable
private fun StockDetail(work: Workspace, app: SavedApp, item: StockItem, back: () -> Unit,
    close: () -> Unit, saved: (Long?) -> Unit) {
    var offset by remember(item) { mutableIntStateOf(0) }
    var history by remember(app, item, offset) { mutableStateOf<StockHistory?>(null) }
    var problem by remember(app, item, offset) { mutableStateOf<String?>(null) }
    var editing by remember(item) { mutableStateOf(false) }
    LaunchedEffect(app, item, offset) {
        try { history = withContext(Dispatchers.IO) { work.store.stockHistory(app, item, offset) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { problem = STOCK_READ_ERROR }
    }
    val enabled = !work.saving && history != null
    key(offset) {
        ToolPage("Stock history", work, { if (editing) editing = false else back() }, problem ?: work.error, close) {
            Text(item.name, color = White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            ToolCard {
                Text("${item.units} in stock", color = Mint, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                Text(item.levelLabel(), color = if (item.low) ReorderColor else Soft, fontWeight = FontWeight.Medium)
                if (editing) ReorderEditor(item, enabled, { editing = false }) { level ->
                    work.setReorder(app, item, level) { editing = false; saved(level) }
                } else {
                    ToolButton(if (item.reorder == null) "Set reorder level" else "Change reorder level", enabled) { editing = true }
                }
            }
            val data = history
            if (data == null && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (data != null && data.total == 0) {
                Text("Earlier changes weren’t recorded. This balance becomes the starting count when you change stock or set a reorder level.",
                    color = Soft, lineHeight = 22.sp)
            } else if (data != null) {
                Text("Movements · Most recent first", color = White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text("Sales linked to an invoice use its date. Other changes use the date on this device.", color = Soft, lineHeight = 22.sp)
                for (move in data.movements) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(when (move.kind) {
                                StockKind.OPENING -> "Starting count"
                                StockKind.RECEIVED -> "Received"
                                StockKind.SOLD -> "Sold"
                                StockKind.COUNT -> "Count corrected"
                            }, color = White, fontWeight = FontWeight.Medium)
                            Text(move.day?.toString() ?: "Earlier balance · Date unknown", color = Soft)
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(if (move.delta > 0) "+${move.delta}" else move.delta.toString(),
                                color = if (move.delta > 0) Mint else White, fontWeight = FontWeight.SemiBold)
                            Text("${move.balance} left", color = Soft)
                        }
                    }
                    HorizontalDivider(color = Hairline)
                }
                StockPages(data.total, offset) { offset = it }
            }
        }
    }
}

@Composable
private fun ReorderEditor(item: StockItem, enabled: Boolean, cancel: () -> Unit, save: (Long?) -> Unit) {
    var text by remember(item) { mutableStateOf(item.reorder?.toString().orEmpty()) }
    val level = text.toLongOrNull()?.takeIf { it in 0..MAX_STOCK_UNITS }
    Text("Flag this item here at or below the level you choose. Zero means only when sold out.", color = Soft,
        lineHeight = 22.sp)
    OutlinedTextField(text, { input ->
        if (input.length <= 9 && input.all { it in '0'..'9' }) text = input
    }, modifier = Modifier.fillMaxWidth(), label = { Text("Reorder level") }, singleLine = true,
        enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    ToolButton("Save level", enabled && level != null && level != item.reorder, primary = true) {
        save(requireNotNull(level))
    }
    if (item.reorder != null) ToolButton("Turn off low stock alert", enabled) { save(null) }
    TextButton(cancel, enabled = enabled) { Text("Cancel") }
}
