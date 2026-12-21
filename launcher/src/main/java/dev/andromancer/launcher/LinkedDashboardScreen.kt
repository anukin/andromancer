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

private data class ChartEditor(val index: Int, val initial: LinkedChart?)
private data class ChartDrill(val chart: LinkedChart, val group: ChartBucket?, val offset: Int = 0,
    val period: ChartPeriod? = null)

/** The displayed totals belong to this exact app revision and record version. */
@Composable
internal fun LinkedDashboardScreen(work: Workspace, app: SavedApp, onClose: () -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    var editor by remember(app) { mutableStateOf<ChartEditor?>(null) }
    var drill by remember(app) { mutableStateOf<ChartDrill?>(null) }
    var comparison by remember(app) { mutableStateOf<CompareDates?>(null) }
    var results by remember(app) { mutableStateOf<List<ChartResult>?>(null) }
    var issue by remember(app) { mutableStateOf<String?>(null) }
    var document by remember(app) { mutableStateOf<BusinessDocument?>(null) }
    val export = document
    if (export != null) {
        BusinessPdfScreen(work, app, export) { document = null }
        return
    }
    val enabled = !work.saving
    val change = work.chartReview
    val close = { work.dismissChartReview(); onClose() }
    val editing = editor
    val group = drill
    val dates = comparison
    LaunchedEffect(app) {
        try {
            results = withContext(Dispatchers.IO) { spec.charts.map { work.store.chartResult(app, it) } }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "The dashboard could not load. Reopen the app to see the latest records." }
    }
    fun propose(edit: LinkedEdit) {
        work.reviewChart(app, edit)
    }
    fun back() {
        when {
            change != null -> work.dismissChartReview()
            editing != null -> editor = null
            group != null -> drill = null
            dates != null -> comparison = when {
                dates.editing && dates.period != null -> dates.copy(editing = false)
                else -> null
            }
            else -> close()
        }
    }
    when {
        change != null -> ChartConfirmation(work, change, ::back, close, cancel = {
            work.dismissChartReview()
            editor = null
        }) {
            work.saveChart(change) { editor = null }
        }
        editing != null -> ToolPage(if (editing.index == spec.charts.size) "New chart" else "Edit chart",
            work, back = ::back, close = close, issue = work.error) {
            LinkedChartEditor(spec, editing.initial, enabled) { query ->
                editor = editing.copy(initial = query)
                propose(LinkedEdit.Chart(editing.index, query))
            }
        }
        group != null -> ChartRecords(work, app, group, back = ::back, close = close) { drill = group.copy(offset = it) }
        dates != null -> ChartComparisonScreen(work, app, dates, back = ::back, close = close,
            change = { comparison = it },
            records = { chart, bucket, period -> drill = ChartDrill(chart, bucket, period = period) },
            export = { document = BusinessDocument.ChartReport(dates.index, it) })
        else -> ToolPage("Dashboard", work, back = close, close = close, issue = issue ?: work.error) {
            Text(app.definition.title, color = Soft, fontSize = 18.sp)
            if (spec.charts.isEmpty()) {
                Text("Which numbers do you check each day?", color = White, fontSize = 22.sp, lineHeight = 28.sp,
                    fontWeight = FontWeight.Medium)
                Text("Count records or compare amounts by month, client or another field. A chart stays inside this app.",
                    color = Soft, lineHeight = 22.sp)
            }
            if (spec.charts.size < MAX_LINKED_CHARTS) ToolButton("Add chart", enabled, primary = spec.charts.isEmpty()) {
                editor = ChartEditor(spec.charts.size, null)
            }
            results?.let { loaded ->
                spec.charts.forEachIndexed { index, chart ->
                    LinkedChartCard(spec, chart, loaded[index], enabled) { drill = ChartDrill(chart, it) }
                    if (spec.fieldsAt(chart.level).any { it.type == ArgumentType.DATE })
                        ToolButton("Compare dates · ${chart.name}", enabled) { comparison = CompareDates(index) }
                    ToolButton("Report PDF · ${chart.name}", enabled) { document = BusinessDocument.ChartReport(index) }
                    ChartActions(chart.name, index, spec.charts.size, enabled,
                        edit = { editor = ChartEditor(index, chart) },
                        remove = { propose(LinkedEdit.Chart(index, null)) },
                        move = { propose(LinkedEdit.MoveChart(index, it)) })
                }
            } ?: if (issue == null && spec.charts.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth()) else Unit
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartActions(name: String, index: Int, size: Int, enabled: Boolean, edit: () -> Unit,
    remove: () -> Unit, move: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth()) {
        TextButton(edit, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Edit chart · $name" }) {
            Text("Edit")
        }
        if (index > 0) TextButton({ move(-1) }, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Move up · $name" }) { Text("Move up") }
        if (index + 1 < size) TextButton({ move(1) }, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Move down · $name" }) { Text("Move down") }
        TextButton(remove, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Remove chart · $name" }) {
            Text("Remove")
        }
    }
}

@Composable
private fun ChartConfirmation(work: Workspace, review: LinkedRevision, back: () -> Unit, close: () -> Unit,
    cancel: () -> Unit, save: () -> Unit) {
    val spec = requireNotNull(review.before.definition.linked)
    val edit = review.edit
    val proposal = (edit as? LinkedEdit.Chart)?.chart
    var result by remember(review) { mutableStateOf<ChartResult?>(null) }
    var issue by remember(review) { mutableStateOf<String?>(null) }
    LaunchedEffect(review) {
        if (proposal != null) try {
            result = withContext(Dispatchers.IO) { work.store.chartResult(review.before, proposal) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "Could not preview this chart. Reopen the app and check the fields." }
    }
    ToolPage(if (proposal != null) "Chart preview" else "Review dashboard", work, back = back, close = close,
        issue = issue ?: work.error) {
        Text(review.before.definition.title, color = Soft)
        when {
            proposal != null -> {
                result?.let { LinkedChartCard(spec, proposal, it, enabled = !work.saving, drill = null) }
                    ?: if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else Unit
            }
            edit is LinkedEdit.Chart -> {
                Detail("Remove chart", spec.charts[edit.index].name)
                Text("All source records will stay in the app.", color = Soft)
            }
            edit is LinkedEdit.MoveChart -> {
                Text("New chart order", color = Mint)
                requireNotNull(review.after.linked).charts.forEachIndexed { index, chart ->
                    Text("${index + 1}. ${chart.name}", color = White)
                }
            }
        }
        if (spec.automation != null)
            Text("Automation will be off in the new version. Review it again before allowing it.", color = Mint)
        Text("Saving updates this app’s design. Select the new version again for any Home card or count widget.",
            color = Soft, lineHeight = 22.sp)
        val action = when {
            proposal != null -> "Save chart"
            edit is LinkedEdit.MoveChart -> "Save order"
            else -> "Confirm removal"
        }
        ToolButton(action, !work.saving && (proposal == null || result != null), primary = true, click = save)
        if (proposal != null) ToolButton("Edit chart", !work.saving, click = back)
        ToolButton("Cancel", !work.saving, click = cancel)
    }
}

@Composable
private fun ChartRecords(work: Workspace, app: SavedApp, drill: ChartDrill, back: () -> Unit, close: () -> Unit,
    move: (Int) -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    val fields = spec.fieldsAt(drill.chart.level)
    var page by remember(drill) { mutableStateOf<ChartPage?>(null) }
    var issue by remember(drill) { mutableStateOf<String?>(null) }
    LaunchedEffect(drill) {
        try {
            page = withContext(Dispatchers.IO) {
                work.store.chartPage(app, drill.chart, drill.group?.key, drill.offset, drill.period)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "These records may have changed. Reopen the dashboard." }
    }
    key(drill) {
        ToolPage("Matching records", work, back = back, close = close, issue = issue) {
            Text(drill.chart.name, color = White, fontWeight = FontWeight.Medium, fontSize = 21.sp)
            Text(drill.chart.describe(spec), color = Soft)
            drill.period?.let { Detail(it.field.linkedCaption(), it.label) }
            drill.group?.let { Detail(it.label, it.value) }
            page?.let { data ->
                Text(chartRecordCount(data.count), color = Mint)
                for (entry in data.rows) ToolCard {
                    Text(entry.row.referenceName(fields), color = White, fontWeight = FontWeight.Medium)
                    entry.root?.let { Detail(spec.parents, it.referenceName(spec.parentFields)) }
                    entry.owner?.let {
                        if (drill.chart.level == LinkedLevel.CHILDREN) Detail(spec.parents, it.referenceName(spec.parentFields))
                        else Detail(spec.children, it.referenceName(spec.childFields))
                    }
                    fields.drop(1).forEach { Detail(it.name.linkedCaption(), entry.row.values.getValue(it.name)) }
                }
                if (drill.offset > 0 || data.count > data.rows.size) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { move(drill.offset - LINKED_PAGE_SIZE) }, enabled = drill.offset > 0) {
                            Text("Previous page")
                        }
                        TextButton(onClick = { move(drill.offset + LINKED_PAGE_SIZE) },
                            enabled = drill.offset + data.rows.size < data.count) { Text("Next page") }
                    }
                }
            } ?: if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else Unit
        }
    }
}
