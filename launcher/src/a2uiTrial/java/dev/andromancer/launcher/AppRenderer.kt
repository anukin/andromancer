package dev.andromancer.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.compose.runtime.LocalA2uiReadinessEvaluator
import androidx.a2ui.compose.runtime.observeA2uiComponentState
import androidx.a2ui.compose.ui.asReadinessEvaluator
import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import java.time.LocalDate
import kotlinx.coroutines.*

private val personalEdition = BuildConfig.APPLICATION_ID.endsWith(".personal")

/** Both layouts open the same Workspace snapshot. Only the trial names the frameworks. */
@Composable
internal fun AppRenderer(
    work: Workspace, design: Definition, data: AppData, preview: Boolean, chooseModel: () -> Unit,
) {
    var interactive by remember { mutableStateOf(true) }
    var fallback by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    // AndroidX owns live field bindings. Keep this in-memory copy for local page changes only.
    val draft = remember(design, preview) { mutableStateMapOf<String, String>() }
    val focus = LocalFocusManager.current
    fun switch() {
        focus.clearFocus()
        switching = false
        draft.clear()
        fallback = false
        interactive = !interactive
    }
    var arranging by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
            val choices = if (personalEdition) listOf("Layout", "Classic") else listOf("A2UI", "Compose")
            choices.forEachIndexed { i, label ->
                val active = interactive == (i == 0)
                SegmentedButton(
                    selected = active, enabled = !work.saving,
                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = Mint.copy(alpha = .14f), activeContentColor = Mint,
                        activeBorderColor = Mint.copy(alpha = .52f), inactiveBorderColor = Soft.copy(alpha = .38f),
                        inactiveContentColor = Soft,
                    ),
                    onClick = {
                        if (!active) {
                            val hasInputs = if (interactive) draft.isNotEmpty() || design.form?.mode == "keypad"
                                else design.kind == "form" || design.kind == "records"
                            if (preview || !hasInputs) switch() else switching = true
                        }
                    },
                ) { Text(label) }
            }
        }
        if (interactive && !preview) {
            OutlinedButton(onClick = { focus.clearFocus(); arranging = true },
                enabled = !work.saving && work.deleteReview == null) { Text(if (personalEdition) "Arrange" else "Layout") }
        }
    }
    if (switching) {
        AlertDialog(
            onDismissRequest = { switching = false },
            title = { Text("Switch layout?") },
            text = { Text("Saved data stays in this app. Unsaved input may be cleared.") },
            confirmButton = { TextButton(onClick = ::switch) { Text("Switch") } },
            dismissButton = { TextButton(onClick = { switching = false }) { Text("Cancel") } },
        )
    }
    if (interactive) {
        LiveApp(work, design, data, preview, switching, draft, arranging, chooseModel,
            closeLayout = { arranging = false },
            useClassic = {
                arranging = false
                switching = false
                interactive = false
                fallback = true
            })
    } else {
        if (fallback) Text("Using Classic because the layout couldn’t be displayed.", color = Soft)
        NativeAppBody(work, design, data, preview)
    }
}

@Composable
private fun LiveApp(
    work: Workspace, design: Definition, data: AppData, preview: Boolean, switching: Boolean,
    draft: MutableMap<String, String>, arranging: Boolean, chooseModel: () -> Unit, closeLayout: () -> Unit, useClassic: () -> Unit,
) {
    val host = LocalActivity.current as? ComponentActivity ?: return
    val app = work.current
    val context = LocalContext.current
    val spec = design.form
    val today = work.today
    val cycle = isPeriodTracker(design)
    var entering by remember(app?.entryCount) { mutableStateOf(false) }
    var filters by remember { mutableStateOf<Record>(emptyMap()) }
    var filtering by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<LocalDate?>(null) }
    val day = if (spec?.mode == "calendar") selection ?: today else null
    var choosingDay by remember { mutableStateOf(false) }
    var groupOffset by remember(app) { mutableStateOf<Int?>(null) }
    var browsing by remember { mutableStateOf(false) }
    var browseDay by remember { mutableStateOf<LocalDate?>(null) }
    var removing by remember { mutableStateOf<Record?>(null) }
    var offset by remember { mutableIntStateOf(0) }
    // Explicit reset can restore the same stored value. In that case AndroidX still needs
    // new bindings to discard edits held by the old surface.
    var bindingRevision by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }
    var keypad by remember { mutableStateOf(KeypadState()) }
    val prefs = remember(app?.id, preview) {
        if (app == null || preview || spec?.mode != "timer") null else context.timerSettings(app.id)
    }
    var timer by remember(prefs, spec) {
        mutableStateOf(if (spec?.mode == "timer") {
            val defaults = IntervalTimer(spec.workSeconds, spec.breakSeconds)
            prefs?.restoreTimer(defaults) ?: defaults
        } else null)
    }
    val source = app?.takeUnless { preview }?.design()
    var stored by remember(source) { mutableStateOf<SavedLayout?>(null) }
    var readError by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source) {
        if (source != null) {
            try {
                stored = withContext(Dispatchers.IO) { work.store.readLayout(source) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { readError = true }
        }
    }
    val settings = stored
    val layout = settings?.plan
    val overview = app?.overview
    val refresh = if (app != null && overview != null && overview.asOf != today &&
        spec?.metrics?.any { it.op == "streak" } == true) {
        pageRead(app, today) { work.metricsOn(app, today) }
    } else null
    if (source != null && settings == null && !readError) {
        Text("Opening layout…", color = Soft)
        return
    }
    if (readError) Text("Couldn’t load the layout. Showing the default.", color = Soft)
    if (refresh != null && refresh.value == null) {
        refresh.Status()
        return
    }

    fun cancelEditor() {
        if (filtering) {
            filtering = false
            draft.keys.filter { '.' in it }.forEach { draft.remove(it) }
        } else {
            entering = false
            draft.clear()
        }
        localError = null
    }
    BackHandler(enabled = (entering || filtering) && !work.saving) { cancelEditor() }
    val subset = if (!preview && app != null && overview != null && (day != null || filters.isNotEmpty()))
        readEntries(work, app, day = day, filters = filters) else null
    val groups = groupOffset?.let { start ->
        if (app != null && overview != null) pageRead(app, start, today) { work.groupPage(app, start, today) }
        else null
    }
    if ((subset != null && subset.value == null) || (groups != null && groups.value == null)) {
        subset?.Status()
        groups?.Status()
        if (subset?.error != null || groups?.error != null) {
            TextButton(onClick = { filters = emptyMap(); groupOffset = null; selection = null }) { Text("Reset view") }
        }
        return
    }
    val view = RecordView(filters, filtering, day, subset?.value, groupOffset, groups?.value.orEmpty())
    val summary = if (refresh?.value != null) overview?.copy(metrics = refresh.value) else overview
    fun render(plan: LayoutPlan?, readOnly: Boolean) = appSurface(
        design, data, preview, today, summary, entering, offset, timer,
        if (preview) "" else work.item, view, draft, plan, readOnly,
    )
    val document = remember(app, design, data, preview, today, entering, offset, timer, summary, view, bindingRevision, layout) {
        try { render(layout, false) } catch (_: IllegalArgumentException) { null }
    }
    var failed by remember(document) { mutableStateOf(false) }
    val live = when {
        spec?.mode == "keypad" -> mapOf(
            "display" to (keypad.error ?: keypad.display),
            "pending" to (keypad.operation?.let { "${keypad.left?.toPlainString()} ${keypadSymbols[it] ?: it}" } ?: "Result"),
        )
        timer != null -> timerValues(requireNotNull(timer), draft)
        else -> emptyMap()
    }
    if (arranging) {
        val blocked = when {
            settings == null -> "Reopen this app before changing the layout."
            entering || filtering || draft.isNotEmpty() || work.item.isNotEmpty() ->
                "Finish your current edit before changing the layout."
            filters.isNotEmpty() || groupOffset != null -> "Clear the filter or close the breakdown first."
            else -> null
        }
        if (blocked != null) {
            AlertDialog(onDismissRequest = closeLayout, title = { Text("Layout") },
                text = { Text(blocked) },
                confirmButton = { TextButton(onClick = closeLayout) { Text("OK") } })
        } else {
            LayoutDialog(work, requireNotNull(settings), live, chooseModel, closeLayout,
                render = { plan -> render(plan, true) },
                applied = { result -> stored = result; closeLayout() })
        }
    }
    if (!preview && design.appointments != null && app != null) {
        val style = bookStyle(design, layout)
        AppointmentScreen(work, design, false, style, !switching && !arranging) { panel, enabled, act ->
            BookContent(work, app, style, panel, enabled, act)
        }
        return
    }
    if (document == null || failed) {
        when {
            !personalEdition -> Text("A2UI couldn’t display this layout. Switch to Compose to continue.", color = Soft)
            draft.isNotEmpty() || spec?.mode == "keypad" ->
                Text("Can’t display this layout. Switch to Classic to continue. Unsaved input may be lost.", color = Soft)
            else -> LaunchedEffect(Unit) { useClassic() }
        }
        return
    }
    localError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val enabled = !preview && !work.saving && !switching && !arranging && !choosingDay && !browsing &&
        removing == null && work.deleteReview == null
    SurfaceContent(document, layout?.compact ?: (design.layout == "compact"), enabled, live, { failed = true }, { key, value ->
        if (design.kind == "list") work.item = value else document.recordEdit(draft, key, value)
    }) { target, fields ->
        // The processor lives only as long as this exact screen. Also refuse queued actions
        // after a navigation, app write, pause, or opening a trusted review.
        if (!enabled || app == null || work.current !== app || app.definition != design ||
            work.page != Page.Running || work.saving || work.deleteReview != null ||
            !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@SurfaceContent
        localError = null
        when (target.event) {
            AppEvent.BookControl -> return@SurfaceContent // Only a scoped BookContent session can resolve this event.
            AppEvent.Increment -> work.act("increment")
            AppEvent.Undo -> work.act("undo")
            AppEvent.Append -> {
                work.item = fields.getValue("value")
                work.act("append") { offset = data.items.size / LIST_PAGE * LIST_PAGE }
            }
            AppEvent.RemoveItem -> work.act("remove", mapOf(
                "position" to (target.index + 1).toString(), "value" to data.items[target.index]))
            AppEvent.Next, AppEvent.Previous -> offset = target.index
            AppEvent.NewEntry -> entering = true
            AppEvent.CancelEntry, AppEvent.CancelFilters -> cancelEditor()
            AppEvent.Insert -> {
                fun inserted() {
                    if (day != null) {
                        val date = design.fields.first { it.type == ArgumentType.DATE }
                        selection = LocalDate.parse(fields.getValue(date.name))
                    }
                    draft.clear()
                    entering = false
                }
                if (spec == null) work.act("insert", fields, ::inserted)
                else work.formAction("insert", fields, onSuccess = ::inserted)
            }
            AppEvent.Budget -> work.formAction("setBudget", fields) {
                fields.keys.forEach { draft.remove(it) }
                bindingRevision++
            }
            AppEvent.Browse, AppEvent.BrowseDay -> {
                browseDay = if (target.event == AppEvent.BrowseDay) day ?: return@SurfaceContent else null
                browsing = true
            }
            AppEvent.EditFilters -> filtering = true
            AppEvent.ClearFilters -> filters = emptyMap()
            AppEvent.ApplyFilters -> {
                try {
                    filters = normalizeFilters(design.fields, fields.filterValues { it.isNotBlank() })
                    cancelEditor()
                } catch (invalid: IllegalArgumentException) {
                    localError = invalid.message ?: "Check your filters."
                }
            }
            AppEvent.ChooseDay, AppEvent.PreviousDay, AppEvent.NextDay -> {
                if (day == null) return@SurfaceContent
                when {
                    draft.isNotEmpty() -> localError = "Finish your entry before changing days."
                    target.event == AppEvent.ChooseDay -> choosingDay = true
                    else -> {
                        val next = day.plusDays(if (target.event == AppEvent.NextDay) 1 else -1)
                        if (next.year in 1..9999) selection = next
                    }
                }
            }
            AppEvent.GroupPage -> groupOffset = target.index
            AppEvent.CloseGroups -> groupOffset = null
            AppEvent.RemoveStart -> {
                val rows = overview?.first?.rows?.map { it.value }
                    ?: data.records.sortedByDescending { it.getValue(PERIOD_START) }
                removing = rows[target.index]
            }
            AppEvent.Key -> keypad = keypad.press(calculatorKeys[target.index])
            AppEvent.Start, AppEvent.Resume, AppEvent.Pause, AppEvent.Reset -> {
                val current = timer ?: return@SurfaceContent
                val now = System.currentTimeMillis()
                val next = when (target.event) {
                    AppEvent.Reset -> current.reset()
                    AppEvent.Pause -> current.pause(now)
                    AppEvent.Resume -> current.start(now)
                    else -> {
                        val seconds = fields["work"]?.toIntOrNull() ?: 0
                        val rest = fields["rest"]?.toIntOrNull() ?: 0
                        if (seconds !in timerSeconds || rest !in timerSeconds) {
                            localError = "Use 1 to 86,400 seconds for each interval."
                            return@SurfaceContent
                        }
                        IntervalTimer(seconds, rest).start(now)
                    }
                }
                prefs?.saveTimer(next)
                draft.clear()
                if (target.event == AppEvent.Reset) bindingRevision++
                timer = next
            }
        }
    }

    if (!preview && !entering && spec?.pdf != null && invoiceIssue(design) == null) {
        PdfPanel(design, data.records, false, work)
    }
    if (browsing) BrowseRecords(work, design, filters, browseDay, { removing = it }) { browsing = false }
    if (choosingDay && day != null && app != null) {
        CalendarDialog(work, app, day, { choosingDay = false }) {
            selection = it
            choosingDay = false
            draft.remove(design.fields.first { field -> field.type == ArgumentType.DATE }.name)
            bindingRevision++
        }
    }
    removing?.let { row ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove period start?") },
            text = { Text("Remove ${row.getValue(PERIOD_START)} from your logged starts?") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    if (work.current === app && cycle && work.page == Page.Running) work.act("remove_start", row)
                }, enabled = !work.saving) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CalendarDialog(
    work: Workspace, app: SavedApp, day: LocalDate, dismiss: () -> Unit, select: (LocalDate) -> Unit,
) {
    var date by remember { mutableStateOf(day) }
    val read = readEntries(work, app, day = date)
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                MonthPicker(date, read.value?.marked.orEmpty(), !work.saving) { date = it }
                read.Status()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = dismiss) { Text("Cancel") }
                    Button(onClick = { select(date) }, enabled = !work.saving && read.value != null) { Text("Show day") }
                }
            }
        }
    }
}

@Composable
private fun BrowseRecords(
    work: Workspace, design: Definition, filters: Record, day: LocalDate?, remove: (Record) -> Unit, close: () -> Unit,
) {
    var editing by remember { mutableStateOf<RowChange?>(null) }
    EntryBrowser(work, filters = filters, selectedDay = day, close = { if (editing == null) close() }) { target ->
        if (design.form != null) {
            val focus = LocalFocusManager.current
            EntryCard(design, target, !work.saving, design.layout == "compact") {
                focus.clearFocus()
                editing = RowChange(it, target)
            }
        } else {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = Panel) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    design.fields.forEach { field ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(field.name.fieldLabel(), color = Soft, modifier = Modifier.weight(1f))
                            Text(target.value.getValue(field.name), modifier = Modifier.weight(1.4f),
                                color = if (field.type == ArgumentType.DECIMAL) Mint else White)
                        }
                    }
                    if (isPeriodTracker(design)) {
                        TextButton(onClick = { remove(target.value) }, enabled = !work.saving) { Text("Remove") }
                    }
                }
            }
        }
    }
    editing?.let { change -> EntryDialog(design, change, work, !work.saving) { editing = null } }
}

@Composable
internal fun timerValues(timer: IntervalTimer, draft: Record): Map<String, String> {
    var reading by remember(timer) { mutableStateOf(timer.reading(System.currentTimeMillis())) }
    if (timer.running) LaunchedEffect(timer) {
        while (isActive) {
            reading = timer.reading(System.currentTimeMillis())
            delay(250L)
        }
    }
    val status = if (timer.running) "Running" else if (timer.ready) "Ready" else "Paused"
    val work = draft["work"]?.toIntOrNull()?.takeIf { timer.ready && it in timerSeconds }
    return mapOf("phase" to "${reading.phase} · $status", "time" to (work ?: reading.remainingSeconds).clockLabel())
}

/** AndroidX parses, validates, binds and dispatches within this composition. There is no transport. */
@Composable
internal fun SurfaceContent(
    document: AppSurface, compact: Boolean, enabled: Boolean, live: Map<String, String>,
    fail: () -> Unit, edit: (String, String) -> Unit, ready: () -> Unit = {}, send: (EventTarget, Record) -> Unit,
) {
    key(document) { SurfaceSession(document, compact, enabled, live, fail, edit, ready, send) }
}

@Composable
private fun SurfaceSession(
    document: AppSurface, compact: Boolean, enabled: Boolean, live: Map<String, String>,
    fail: () -> Unit, edit: (String, String) -> Unit, ready: () -> Unit, send: (EventTarget, Record) -> Unit,
) {
    val processor = remember(document) { A2uiMessageProcessor(listOf(surfaceCatalog)) }
    val controls = remember(document) { SurfaceControls(document, compact, edit) }
    val readiness = remember { surfaceCatalog.asReadinessEvaluator() }
    val parser = remember { A2uiMessageParser() }
    val surfaces by processor.activeSurfaces.collectAsState()
    val currentSend by rememberUpdatedState(send)
    val currentFailure by rememberUpdatedState(fail)
    LaunchedEffect(processor) {
        try {
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    processor.outboundEvents.collect { msg ->
                        when (msg) {
                            is A2uiClientErrorMessage -> currentFailure()
                            is A2uiClientEventMessage -> {
                                val resolved = document.resolve(msg.surfaceId, msg.componentId, msg.type, msg.context)
                                if (resolved == null || msg.clientDataModel != null) currentFailure()
                                else currentSend(resolved.first, resolved.second)
                            }
                        }
                    }
                }
                document.messages.forEach { processor.processMessage(parser.parse(it)) }
                processor.collectMessages()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { currentFailure() }
    }
    val surface = surfaces.singleOrNull() ?: return
    LaunchedEffect(processor, surface, live) {
        live.forEach { (key, value) -> processor.processMessage(parser.parse(dataMessage(document.id, "/$key", value))) }
    }
    CompositionLocalProvider(
        LocalA2uiReadinessEvaluator provides readiness, LocalEnabled provides enabled,
        LocalControls provides controls, LocalSurfaceError provides fail,
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        val root = observeA2uiComponentState(surface)
        if (root is androidx.a2ui.compose.runtime.A2uiComponentState.Success) {
            LaunchedEffect(document) { ready() }
        }
        SurfaceNode("root", root)
    }
}
