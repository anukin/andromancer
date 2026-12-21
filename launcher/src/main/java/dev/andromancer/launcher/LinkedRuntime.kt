package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

internal fun String.linkedCaption() = replace('_', ' ').replaceFirstChar(Char::uppercaseChar)

private data class ReviewedLinkedRow(
    val path: LinkedPath, val before: LinkedRow?, val values: Record, val result: RuleResult? = null,
    val automation: AutomationReview? = null,
)

/** Keep the whole route. Row numbers on different screens can overlap. */
internal data class LinkedPath(val owner: LinkedRow? = null, val entry: LinkedRow? = null) {
    init { require(entry == null || owner != null) }
    val selected get() = entry ?: owner
    fun up() = if (entry == null) LinkedPath() else LinkedPath(owner)
    fun open(row: LinkedRow) = when {
        owner == null -> LinkedPath(row)
        entry == null -> LinkedPath(owner, row)
        else -> error("Already on the final screen.")
    }
}

@Composable
private fun LinkedAncestors(original: LinkedSpec, path: LinkedPath) {
    val owner = path.owner ?: return
    Detail(original.parents, owner.values.getValue(original.parentFields.first().name) + " · #${owner.id}")
    val entry = path.entry ?: return
    Detail(original.children, entry.values.getValue(original.childFields.first().name) + " · #${entry.id}")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedRuntime(work: Workspace, app: SavedApp, openDashboard: () -> Unit, openAutomation: () -> Unit) {
    val original = app.definition.linked ?: return
    var path by remember(app.id) { mutableStateOf(LinkedPath()) }
    val parent = path.selected
    var payments by remember(app.id) { mutableStateOf<LedgerRoute?>(null) }
    var customers by remember(app.id) { mutableStateOf<CustomerBrowser?>(null) }
    var beginOffer by remember(app.id) { mutableStateOf(false) }
    var related by remember(app.id) { mutableStateOf(emptyList<RelatedPath>()) }
    var destination by remember(app.id) { mutableStateOf<Int?>(null) }
    val screen = if (path.entry != null) 2 else if (path.owner != null) 1 else 0
    val spec = if (path.entry != null) original.detailSpec() else original
    var offset by remember(app.id, path) { mutableIntStateOf(0) }
    var refresh by remember(app.id) { mutableIntStateOf(0) }
    var page by remember(app.id, app.recordVersion, path, offset, refresh) { mutableStateOf<LinkedPage?>(null) }
    var loadingError by remember(app.id, app.recordVersion, path, offset, refresh) { mutableStateOf<String?>(null) }
    var editing by remember(app.id) { mutableStateOf(false) }
    var before by remember(app.id) { mutableStateOf<LinkedRow?>(null) }
    var deleting by remember(app.id) { mutableStateOf<LinkedRow?>(null) }
    var connecting by remember(app.id, path) { mutableStateOf<LinkedRow?>(null) }
    var reviewed by remember(app.id, path, editing, before) { mutableStateOf<ReviewedLinkedRow?>(null) }
    var formError by remember(app.id) { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val fields = if (parent == null) spec.parentFields else spec.childFields
    val display = original.displayFields(screen)
    val columns = original.panel(screen).columns
    val rule = spec.rule.takeIf { parent != null }
    val values = remember(app.id, path, editing, before) { mutableStateMapOf<String, String>().apply {
        fields.forEach { put(it.name, before?.values?.get(it.name).orEmpty()) }
    } }
    LaunchedEffect(beginOffer, path, editing, before) {
        if (beginOffer && editing && before == null && screen == 1) {
            values["status"] = original.activityStatus
            values["date"] = work.today.toString()
        }
        beginOffer = false
    }
    LaunchedEffect(app.id, app.recordVersion, path, offset, refresh) {
        try {
            val result = work.linkedPage(app, path.owner?.id, offset, path.entry?.id)
            if (offset > 0 && result.rows.isEmpty()) offset = (offset - LINKED_PAGE_SIZE).coerceAtLeast(0)
            else page = result
        } catch (e: CancellationException) { throw e }
        catch (e: IllegalArgumentException) { loadingError = e.message ?: "Could not load records." }
        catch (e: Exception) { loadingError = "Could not load records. Please try again." }
    }
    LaunchedEffect(path, editing, deleting?.id, reviewed != null, offset) { scroll.scrollTo(0) }
    LaunchedEffect(work.automationPreview, reviewed?.automation) {
        if (reviewed?.automation != null && reviewed?.automation !== work.automationPreview) reviewed = null
    }
    LaunchedEffect(work.error, loadingError, formError) {
        if (work.error != null || loadingError != null || formError != null) scroll.scrollTo(0)
    }
    val browser = customers
    if (browser != null && parent == null && !editing && deleting == null) {
        CustomerActivityScreen(work, app, browser, close = { customers = null }) { owner, newMatch ->
            path = LinkedPath(owner)
            before = null
            formError = null
            beginOffer = newMatch
            editing = newMatch
        }
        return
    }
    val ledger = payments
    if (ledger != null) {
        LedgerScreen(work, app, ledger) { payments = null }
        return
    }
    val target = destination
    if (target != null) {
        LinkedScreenPicker(work, app, target, close = { destination = null }) {
            path = it.records
            related = it.lists
            destination = null
        }
        return
    }
    if (related.isNotEmpty()) {
        RelatedRuntime(work, app, related) { related = emptyList() }
        return
    }
    val link = connecting
    if (link != null) {
        if (parent == null) {
            LinkedIncomingScreen(work, app, link, page?.incoming?.get(link.id) ?: 0, close = { connecting = null }) { entry ->
                connecting = null
                path = if (original.details == null) LinkedPath(entry.owner) else LinkedPath(entry.owner, entry.child)
            }
        } else {
            LinkedReferenceScreen(work, app, parent, link, page?.references?.get(link.id),
                close = { connecting = null })
        }
        return
    }
    fun back() {
        when {
            reviewed != null -> { work.dismissAutomationPreview(); reviewed = null }
            deleting != null -> deleting = null
            editing -> { editing = false; before = null; formError = null }
            parent != null -> path = path.up()
            else -> work.home()
        }
    }
    BackHandler { if (!work.saving) back() }
    Column(Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { back() }, enabled = !work.saving) { Text("‹  Back") }
            TextButton(onClick = { work.home() }, enabled = !work.saving) { Text("Home") }
            AppOptions(work, app)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(app.definition.title, color = White, fontSize = 29.sp, lineHeight = 35.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            work.error?.let { Text(it, color = Soft) }
            if (parent == null && !editing && reviewed == null && deleting == null) {
                if (original.presentation.isNotEmpty()) LinkedScreenMenu(original, !work.saving) {
                    if (it == 0) offset = 0 else destination = it
                }
                val inset = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { work.startLinkedEdit(app) }, enabled = !work.saving, contentPadding = inset) {
                        Text("Edit design")
                    }
                    OutlinedButton(onClick = openDashboard, enabled = !work.saving, contentPadding = inset) {
                        Text("Dashboard")
                    }
                    if (original.details != null)
                        OutlinedButton(onClick = openAutomation, enabled = !work.saving, contentPadding = inset) {
                            Text("Automation")
                        }
                    if (original.supportsPayments)
                        OutlinedButton(onClick = { payments = LedgerRoute() }, enabled = !work.saving, contentPadding = inset) {
                            Text("Invoices & balances")
                        }
                    if (original.supportsCustomerActivity)
                        OutlinedButton(onClick = { customers = CustomerBrowser() }, enabled = !work.saving, contentPadding = inset) {
                            Text("Customers & offers")
                        }
                }
            }
            loadingError?.let { Text(it, color = Soft) }
            formError?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xffffd4ad)) }
            if (work.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            val deletion = deleting
            val confirmation = reviewed
            when {
                deletion != null -> {
                    Text("Delete record?", color = androidx.compose.ui.graphics.Color(0xffffd4ad), fontSize = 20.sp)
                    LinkedAncestors(original, path)
                    Detail("Record number", "#${deletion.id}")
                    LinkedFieldGrid(display, columns) { field, _ ->
                        Detail(field.name.linkedCaption(), deletion.values.getValue(field.name))
                    }
                    if (path.owner != null && path.entry == null) page?.references?.get(deletion.id)?.let {
                        Text("This also removes the ${original.reference} link to ${it.referenceName(original.parentFields)}.", color = Soft)
                    }
                    Text("This cannot be undone.", color = Soft)
                    Button(onClick = { work.deleteLinked(app, path.owner?.id, deletion, path.entry?.id) {
                        deleting = null; refresh++
                    } }, enabled = !work.saving, modifier = Modifier.fillMaxWidth()) { Text("Confirm delete") }
                    OutlinedButton(onClick = { deleting = null }, enabled = !work.saving) { Text("Cancel") }
                }
                confirmation != null -> {
                    Text("Review record", color = Mint, fontSize = 20.sp)
                    LinkedAncestors(original, confirmation.path)
                    confirmation.before?.let { Detail("Record number", "#${it.id}") }
                    LinkedFieldGrid(display, columns) { field, _ ->
                        Detail(field.name.linkedCaption(), confirmation.values.getValue(field.name))
                    }
                    if (rule != null) confirmation.result?.let { result ->
                        ToolCard {
                            Text(when {
                                result.retained -> "Previous amount kept"
                                result.applied -> "Rule applied · match #${result.matchNumber}"
                                result.matchNumber != null -> "Match #${result.matchNumber} · no adjustment"
                                else -> "Condition not met"
                            }, color = Mint, fontWeight = FontWeight.SemiBold)
                            Text(rule.describe(), color = Soft, lineHeight = 22.sp)
                            Detail(rule.output.linkedCaption(), if (result.retained) result.proposed
                                else "${result.source} → ${result.proposed}")
                            if (path.entry == null && result.applied && original.repeatOffer == rule) {
                                Detail("Discount", (result.source.toBigDecimal() - result.proposed.toBigDecimal()).toPlainString())
                            }
                            if (result.retained) Text("The original inputs are unchanged.", color = Soft)
                        }
                    }
                    if (parent != null) spec.value(confirmation.values)?.let { Detail("Calculated value", it) }
                    val automation = confirmation.automation
                    automation?.let { preview ->
                        ToolCard {
                            Text("Automation", color = Mint, fontWeight = FontWeight.SemiBold)
                            Text(preview.reason, color = White, lineHeight = 22.sp)
                            preview.detail?.let { proposed ->
                                val destination = requireNotNull(spec.details)
                                Text(destination.label, color = Mint, fontWeight = FontWeight.Medium)
                                LinkedFieldGrid(original.displayFields(2), original.panel(2).columns) { field, _ ->
                                    Detail(field.name.linkedCaption(), proposed.getValue(field.name))
                                }
                                spec.detailSpec().value(proposed)?.let { Detail("Calculated value", it) }
                                Text("No payment or message will be sent.", color = Soft)
                            }
                        }
                    }
                    Button(onClick = { work.saveLinked(app, confirmation.path.owner?.id, confirmation.before,
                        confirmation.values, confirmation.path.entry?.id, automation) {
                        reviewed = null; editing = false; before = null; offset = 0; refresh++
                    } }, enabled = !work.saving, modifier = Modifier.fillMaxWidth()) {
                        Text(if (automation?.detail != null) "Save both records" else "Save record")
                    }
                    OutlinedButton(onClick = ::back, enabled = !work.saving) { Text("Edit record") }
                }
                editing -> {
                    Text(if (before == null) "New record" else "Edit record", color = Mint, fontSize = 20.sp)
                    LinkedAncestors(original, path)
                    before?.let { Detail("Record", it.values[fields.first().name].orEmpty() + " · #${it.id}") }
                    if (rule != null) Text("${rule.output.linkedCaption()} is calculated at review. ${rule.describe()}",
                        color = Soft, lineHeight = 22.sp)
                    LinkedRecordForm(display.filterNot { it.name == rule?.output }, columns, values, !work.saving)
                    Button(onClick = {
                        try {
                            formError = null
                            if (rule == null && (parent == null || spec.automation == null)) {
                                val normalized = normalizeRecord(fields, values.toMap())
                                if (parent != null) spec.value(normalized)
                                reviewed = ReviewedLinkedRow(path, before, normalized)
                            } else {
                                fun inputs() = if (rule == null) values.toMap() else values.toMap() - rule.output
                                val draft = inputs()
                                val target = path
                                val current = before
                                work.previewLinkedRecord(app, requireNotNull(target.owner).id, target.entry?.id,
                                    current, draft) { normalized, result, automation ->
                                    if (editing && path == target && before == current && inputs() == draft) {
                                        reviewed = ReviewedLinkedRow(target, current, normalized, result, automation)
                                    } else {
                                        work.dismissAutomationPreview()
                                    }
                                }
                            }
                        } catch (e: IllegalArgumentException) { formError = e.message?.replace('_', ' ') ?: "Check the record." }
                        catch (e: Exception) { formError = "Could not validate this record." }
                    }, enabled = !work.saving, modifier = Modifier.fillMaxWidth()) { Text("Review record") }
                    OutlinedButton(onClick = { editing = false; before = null; formError = null }, enabled = !work.saving) { Text("Discard") }
                }
                else -> {
                    val selected = parent
                    val scope = if (selected == null) spec.parents else spec.children
                    if (selected != null) {
                        if (path.entry != null) {
                            val owner = requireNotNull(path.owner)
                            Text("${original.parents} · ${owner.values.getValue(original.parentFields.first().name)} · #${owner.id}",
                                color = Mint, fontSize = 14.sp)
                        }
                        Text("${spec.parents} · #${selected.id}", color = Soft, fontSize = 14.sp)
                        Text(selected.values.getValue(spec.parentFields.first().name), color = White,
                            fontSize = 27.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium)
                        val extra = original.displayFields(screen - 1).filterNot { it == spec.parentFields.first() }
                        if (extra.isNotEmpty()) LinkedFieldGrid(extra, original.panel(screen - 1).columns) { field, _ ->
                            Detail(field.name.linkedCaption(), selected.values.getValue(field.name))
                        }
                        if (path.entry != null) original.value(selected.values)?.let { Detail("Calculated value", it) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { before = selected; path = path.up(); editing = true },
                                enabled = !work.saving) { Text("Edit details") }
                            TextButton(onClick = { path = path.up(); deleting = selected },
                                enabled = !work.saving && page?.count == 0) { Text("Delete record") }
                        }
                        if (page?.count?.let { it > 0 } == true) {
                            Text("Remove the entries in ${spec.children} before deleting this record.",
                                color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                    page?.let { result ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(scope, color = White, fontSize = 23.sp, lineHeight = 28.sp,
                                    fontWeight = FontWeight.SemiBold)
                                Text(if (result.count == 1) "1 record" else "${result.count} records", color = Soft)
                            }
                            Button(enabled = !work.saving, onClick = { before = null; editing = true },
                                modifier = Modifier.semantics { contentDescription = "Add record · $scope" }) {
                                Text("+ Add")
                            }
                        }
                        result.total?.let { total ->
                            Surface(color = Mint, shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                    Text("Total", color = Ink, fontWeight = FontWeight.Medium)
                                    Text(total, color = Ink, fontSize = 34.sp, lineHeight = 40.sp,
                                        fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (result.count == 0) {
                            Text(if (selected == null) "Add your first record here. Open it to add entries in ${spec.children}."
                                else "Add a record to ${spec.children} for this selection.",
                                color = Soft, lineHeight = 22.sp)
                        }
                        LinkedCards(spec, selected, result, !work.saving, display, columns,
                            customized = original.presentation.isNotEmpty(),
                            open = { path = path.open(it) },
                            edit = { before = it; editing = true },
                            remove = { deleting = it },
                            connect = { connecting = it },
                            actions = { row ->
                                if (screen == 2 && original.supportsPayments) {
                                    OutlinedButton(onClick = {
                                        payments = LedgerRoute(InvoicePath(requireNotNull(path.owner).id,
                                            requireNotNull(path.entry).id, row.id))
                                    }, enabled = !work.saving, modifier = Modifier.fillMaxWidth()) {
                                        Text("Payments · ${row.values.getValue("label")} · #${row.id}")
                                    }
                                }
                                RelatedActions(original, screen, row, fields, !work.saving) { related = listOf(it) }
                            })
                        if (offset > 0 || result.count > result.rows.size) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { offset = (offset - LINKED_PAGE_SIZE).coerceAtLeast(0) },
                                    enabled = !work.saving && offset > 0) { Text("Previous page") }
                                TextButton(onClick = { offset += LINKED_PAGE_SIZE },
                                    enabled = !work.saving && offset + result.rows.size < result.count) { Text("Next page") }
                            }
                        }
                    } ?: if (loadingError == null) Text("Loading…", color = Soft) else Unit
                }
            }
        }
    }
}
