package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LinkedDestination(val records: LinkedPath, val lists: List<RelatedPath>)

/** Require every owner, even when there is just one match. IDs are local to a screen. */
internal fun LinkedSpec.destination(screen: Int, owners: List<LinkedRow>): LinkedDestination {
    val route = pathTo(screen)
    require(owners.size == route.lastIndex)
    val main = owners.take(route.takeWhile { it < FIRST_RELATED }.size - 1)
    val path = LinkedPath(main.firstOrNull(), main.getOrNull(1))
    val trail = route.mapIndexedNotNull { index, id ->
        if (id < FIRST_RELATED) return@mapIndexedNotNull null
        val row = owners[index - 1]
        val list = route[index - 1]
        RelatedPath(id, RelatedOwner(list, row.id), row.referenceName(screenFields(list)))
    }
    return LinkedDestination(path, trail)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedScreenMenu(spec: LinkedSpec, enabled: Boolean, choose: (Int) -> Unit) {
    val names = spec.listNames()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (panel in spec.presentation) {
            val screen = panel.screen
            val name = names.getValue(screen)
            FilterChip(screen == 0, onClick = { choose(screen) }, enabled = enabled,
                label = { Text(name) }, modifier = Modifier.semantics { contentDescription = "Screen · $name" })
        }
    }
}

@Composable
internal fun LinkedScreenPicker(
    work: Workspace, app: SavedApp, target: Int, close: () -> Unit, open: (LinkedDestination) -> Unit,
) {
    val spec = requireNotNull(app.definition.linked)
    val names = spec.listNames()
    val route = spec.pathTo(target)
    var owners by remember(app, target) { mutableStateOf(emptyList<LinkedRow>()) }
    val screen = route[owners.size]
    val name = names.getValue(screen)
    var offset by remember(owners) { mutableIntStateOf(0) }
    var page by remember(owners, offset) { mutableStateOf<LinkedPage?>(null) }
    var issue by remember(owners, offset) { mutableStateOf<String?>(null) }
    LaunchedEffect(owners, offset) {
        try {
            page = if (screen < FIRST_RELATED) {
                work.linkedPage(app, owners.firstOrNull()?.id, offset, owners.getOrNull(1)?.id)
            } else withContext(Dispatchers.IO) {
                val owner = RelatedOwner(spec.relatedScreen(screen).owner, owners.last().id)
                work.store.relatedPage(app, screen, owner, offset)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            issue = "Couldn’t load $name. Go back and choose the screen again."
        }
    }
    key(owners, offset) {
        ToolPage("Open ${names.getValue(target)}", work, issue = issue, close = close, back = {
            if (owners.isEmpty()) close() else owners = owners.dropLast(1)
        }) {
            for ((index, row) in owners.withIndex()) {
                Detail(names.getValue(route[index]), row.referenceName(spec.screenFields(route[index])))
            }
            val result = page
            if (result == null) {
                if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (result.count == 0) {
                Text("Add a record in $name first.", color = Soft)
                ToolButton("Open $name", !work.saving, primary = true) { open(spec.destination(screen, owners)) }
            } else {
                Text("Choose a record in $name", color = Mint, style = MaterialTheme.typography.titleMedium)
                for (row in result.rows) {
                    ToolButton(row.referenceName(spec.screenFields(screen)), !work.saving) {
                        val selected = owners + row
                        if (selected.size == route.lastIndex) open(spec.destination(target, selected))
                        else owners = selected
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (offset > 0) TextButton(onClick = { offset -= LINKED_PAGE_SIZE }) { Text("Previous page") }
                    if (offset + result.rows.size < result.count)
                        TextButton(onClick = { offset += LINKED_PAGE_SIZE }) { Text("Next page") }
                }
            }
        }
    }
}
