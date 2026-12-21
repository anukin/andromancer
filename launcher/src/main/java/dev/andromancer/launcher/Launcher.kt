package dev.andromancer.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.widget.TextClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

/** Only the Home build supplies access to other applications. */
internal interface DeviceApps {
    fun icon(app: AppEntry): android.graphics.Bitmap?
    fun launch(app: AppEntry): Boolean
    fun dialer(): Boolean
    fun homeSettings(): Boolean
    fun settings(): Boolean
}

private class ModelDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun Launcher(
    lifecycle: Lifecycle, catalog: DeviceApps? = null, installed: List<AppEntry>? = emptyList(),
    defaultHome: Boolean = false, homePress: Int = 0, reports: ScheduleStore? = null,
    shortcut: HomeLaunch? = null, widgets: AppointmentWidgets? = null,
) {
    val personal = catalog == null
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var useMac by rememberSaveable { mutableStateOf(false) }
    var list by rememberSaveable { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<AppEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    val gridState = rememberLazyGridState()
    val context = LocalContext.current.applicationContext
    val store = remember { AppStore(context) }
    DisposableEffect(store) { onDispose { store.close() } }
    val selection = remember(context) { ModelSelection(context) }
    val workspace = remember(store, reports, widgets) {
        Workspace(store, scope, PreferenceMemory(context), reports, context, widgets = widgets).apply {
            if (!useMac) phone = selection.restore(context)
        }
    }
    fun chooseModel(model: PhoneModel?, mac: Boolean = false) {
        workspace.cancelRequest()
        workspace.phone = model
        useMac = mac
        selection.choose(model)
    }
    ManageInstructionCache(context, workspace.phone)
    var importing by rememberSaveable { mutableStateOf<PhoneModel?>(null) }
    var importStatus by remember { mutableStateOf<String?>(null) }
    var copying by remember { mutableStateOf<Job?>(null) }
    var trial by remember { mutableStateOf<Job?>(null) }
    var previousModels by remember { mutableStateOf(false) }
    LaunchedEffect(picker) {
        if (picker && personal) previousModels = withContext(Dispatchers.IO) { hasPreviousModels(context.filesDir) }
    }
    fun runModelTask(initial: String, task: suspend () -> String) {
        if (trial != null || copying != null) return
        trial = scope.launch(start = CoroutineStart.LAZY) {
            importStatus = initial
            try {
                importStatus = task()
            } catch (_: TimeoutCancellationException) {
                importStatus = "Sample request timed out."
            } catch (e: CancellationException) {
                importStatus = "Cancelled."
                throw e
            } catch (_: OutOfMemoryError) {
                importStatus = "Low memory. Switch to On device."
            } catch (e: Exception) {
                importStatus = if (e is IllegalArgumentException && e.message != null) e.message
                    else "Could not finish. Check the local model files."
            } finally {
                trial = null
            }
        }
        trial?.start()
    }
    val pickerContract = remember(personal) {
        if (personal) ModelDocument() else ActivityResultContracts.OpenDocument()
    }
    val importModel = rememberLauncherForActivityResult(pickerContract) { uri ->
        val model = importing
        importing = null
        if (uri != null && model != null) {
            copying = scope.launch(start = CoroutineStart.LAZY) {
                importStatus = "Verifying ${model.label}…"
                try {
                    require(!personal || uri.scheme == "content")
                    LocalInference.install(context, model, uri) { percent ->
                        importStatus = "Importing ${model.label} · $percent%"
                    }
                    chooseModel(model)
                    importStatus = "${model.label} is ready."
                } catch (e: CancellationException) {
                    importStatus = "Import cancelled."
                    throw e
                } catch (_: IllegalArgumentException) {
                    importStatus = "Check the pinned ${model.label} GGUF and allow ${model.spaceLabel} of free space."
                } catch (_: Exception) {
                    importStatus = "Import failed. Check the model version and free space."
                } finally {
                    copying = null
                }
            }
            copying?.start()
        }
    }
    val saved = workspace.apps
    val apps = remember(saved, installed) {
        if (catalog == null) saved.map { it.entry() }
        else installed?.let { saved.map { it.entry() } + it }
    }
    fun reset() {
        pending?.cancel()
        pending = null
        choices = null
        workspace.clearReply()
        error = null
    }
    fun clear() {
        reset()
        workspace.endConversation()
        query = ""
        focus.clearFocus()
    }
    fun leave(action: () -> Boolean) {
        clear()
        workspace.endConversation()
        if (!action()) error = "That app is unavailable. Choose another app."
    }
    fun launch(app: AppEntry) {
        val own = saved.find { it.entry() == app }
        if (own == null) leave { catalog?.launch(app) == true }
        else {
            clear()
            workspace.open(own)
        }
    }
    fun submit() {
        if (apps == null || query.isBlank() || pending != null || workspace.saving) return
        reset()
        focus.clearFocus()
        val input = query
        if (workspace.submitCommand(input)) {
            query = ""
            return
        }
        if (creationRequest.containsMatchIn(input)) {
            clear()
            workspace.create(input, useMac)
            return
        }
        workspace.endConversation()
        val model = if (useMac) macModel ?: LocalModel else LocalModel
        // A synchronous local result must not leave the UI in its waiting state.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = route(input, apps, model)
            ensureActive()
            pending = null
            when (result) {
                is Route.Open -> launch(result.app)
                is Route.Choose -> choices = result.apps
                Route.Unknown -> error = "No matching app"
                Route.Invalid -> error = "Invalid model response. Try again or use on-device search."
                Route.TimedOut -> error = "Request timed out. Try again or use on-device search."
                Route.Unavailable -> error = "Mac unavailable. Tap an app or switch to On device."
            }
        }
        pending = job
        job.start()
    }
    fun cancel() {
        reset()
        error = "Request cancelled"
    }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
            if (event == Lifecycle.Event.ON_PAUSE && pending != null) cancel()
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (personal) copying?.cancel()
                trial?.cancel()
                workspace.cancelRequest()
                LocalInference.discard()
                // Android's document picker pauses Personal. Only an encrypted export or
                // the empty file-selection screen can be waiting for its result.
                if ((workspace.tool as? BackupTool)?.choosing != true) workspace.endConversation()
            }
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    // Keep a running tracker up to date without closing the editor or replacing its draft.
    val hasStreak = workspace.current?.definition?.form?.metrics?.any { it.op == "streak" } == true
    val needsClock = hasStreak || workspace.current?.definition?.appointments != null
    LaunchedEffect(resumed, needsClock) {
        if (!resumed || !needsClock) return@LaunchedEffect
        while (isActive) {
            workspace.refreshDate()
            delay(60_000L)
        }
    }
    LaunchedEffect(homePress) {
        if (homePress > 0) {
            clear()
            workspace.home()
            picker = false
            gridState.scrollToItem(0)
        }
    }
    var handled by remember { mutableStateOf<HomeLaunch?>(null) }
    val latestLaunch by rememberUpdatedState(shortcut)
    var reviewLaunch by remember(shortcut, resumed) { mutableStateOf<HomeLaunch?>(null) }
    var reviewBook by remember(shortcut, resumed) { mutableStateOf(false) }
    fun follow(link: HomeLaunch, confirmed: Boolean = false) {
        if (!resumed || latestLaunch !== link) return
        if (picker || pending != null || workspace.page == Page.Prompt || workspace.page == Page.Preview ||
            workspace.entryStep != null || workspace.questions.step != null || workspace.deleteReview != null ||
            workspace.tool != null || workspace.editingLinked) {
            val what = if (link is WidgetLaunch) "the widget" else "a shortcut"
            android.widget.Toast.makeText(context, "Finish the current task before opening $what.",
                android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val originalQuery = query
        workspace.openFromHome(link, mayReplace = { target ->
            when {
                !resumed || latestLaunch !== link || picker || pending != null -> false
                query != originalQuery || (!confirmed && (workspace.visible || query.isNotEmpty() ||
                    workspace.reply != null || workspace.question != null || choices != null)) -> {
                    reviewBook = link is WidgetLaunch && target.definition.appointments != null
                    reviewLaunch = link
                    false
                }
                else -> {
                    clear()
                    true
                }
            }
        })
    }
    LaunchedEffect(shortcut, resumed, workspace.saving) {
        if (!resumed || shortcut == null || handled === shortcut || workspace.saving) return@LaunchedEffect
        handled = shortcut
        follow(shortcut)
    }
    LaunchedEffect(query, choices, list) { gridState.scrollToItem(0) }
    BackHandler(enabled = !workspace.visible && (focused || query.isNotEmpty() || error != null || defaultHome ||
        workspace.reply != null || workspace.question != null || workspace.recentQuestion != null)) {
        if (pending != null) cancel() else clear()
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Mint, background = Ink,
        surface = Panel, onSurface = White, onPrimary = Ink)) {
        reviewLaunch?.let { requested ->
            AlertDialog(onDismissRequest = { reviewLaunch = null },
                title = { Text(if (reviewBook) "Open appointment book?" else "Open saved app?") },
                text = { Text("Switching apps will discard any unsaved input.") },
                confirmButton = {
                    Button(onClick = {
                        reviewLaunch = null
                        follow(requested, confirmed = true)
                    }, enabled = !workspace.saving) { Text(if (reviewBook) "Open book" else "Open app") }
                },
                dismissButton = { TextButton(onClick = { reviewLaunch = null }) { Text("Cancel") } })
        }
        val background = Brush.verticalGradient(listOf(Color(0xFF192D31), Ink, Color(0xFF0E1419)))
        Box(Modifier.fillMaxSize().background(background).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val entryStep = workspace.entryStep
            val tool = workspace.tool
            if (tool != null) {
                key(tool) {
                    BackHandler(enabled = workspace.saving) {}
                    tool.Screen(workspace)
                }
            } else if (entryStep != null) {
                EntryReviewScreen(entryStep, workspace.saving, workspace.error, workspace::reviewEntry,
                    workspace::saveEntry, ::clear)
            } else if (workspace.questions.step != null) {
                GenerationDisplay(workspace.questions.step is QuestionStep.Planning && workspace.questions.model != null)
                QuestionScreen(workspace.questions, workspace::datedInvoices, workspace::suggestReminder,
                    hasAppointments = saved.any { it.definition.appointments != null })
            } else if (workspace.visible) {
                key(workspace.current?.id) { GeneratedScreen(workspace, useMac) { picker = true } }
            } else Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 20.dp)) {
                Header(useMac, workspace.phone, personal, !workspace.saving && pending == null && query.isEmpty(),
                    tools = { clear(); workspace.showTool(ToolMenu) }) {
                    workspace.endConversation()
                    picker = true
                }
                val height = LocalWindowInfo.current.containerSize.height
                val previous = workspace.recentQuestion
                if (previous == null && workspace.reply == null && workspace.question == null && !focused && query.isEmpty() && height >= with(LocalDensity.current) { 610.dp.roundToPx() }) {
                    if (personal) PersonalIntro() else ClockAndOrbit()
                }
                Spacer(Modifier.height(10.dp))
                Search(query, pending != null, { focused = it }, {
                    if (it.length <= 512) { reset(); query = it }
                }, ::clear, ::submit, ::cancel)
                if (previous != null) {
                    FollowUpHint(previous) {
                        if (workspace.recentQuestion === previous) workspace.endConversation()
                    }
                }
                if (pending == null && !focused && query.isEmpty() && workspace.reply == null &&
                    workspace.question == null && (personal || saved.any {
                        it.definition.fields.isNotEmpty() || it.definition.appointments != null
                    })) {
                    AskRecordsButton(enabled = !workspace.saving) { reset(); workspace.ask() }
                    if (resumed) {
                        DueRoutine(workspace)
                        ReminderCard(workspace)
                    }
                }
                workspace.question?.let { question ->
                    ConversationPrompt(question) { choice ->
                        query = choice
                        submit()
                    }
                }
                workspace.reply?.let { response ->
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp)
                        .background(Panel, RoundedCornerShape(22.dp)).padding(16.dp)) {
                        Text(response.substringBefore('\n'), color = Mint, fontSize = 14.sp)
                        Text(response.substringAfter('\n'), color = White, fontSize = 19.sp,
                            modifier = Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState())
                                .semantics { liveRegion = LiveRegionMode.Polite })
                        if (reports != null && response.startsWith("Schedules\n") && android.os.Build.VERSION.SDK_INT >= 33 &&
                            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                            android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            val alerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                            TextButton(onClick = { alerts.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) {
                                Text("Enable report notifications")
                            }
                        }
                    }
                }
                val message = error ?: workspace.error
                if (message != null) {
                    Text(message, color = Color(0xffffd4ad), fontSize = 15.sp,
                        modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
                }
                val filter = requestedLabel(query).orEmpty()
                val visible = choices ?: searchApps(filter, apps.orEmpty())
                val choosing = choices != null
                Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    val title = when {
                        pending != null -> "Checking request…"
                        choosing -> "Choose an app"
                        query.isNotBlank() -> "Search results"
                        personal -> "My apps"
                        else -> "All apps"
                    }
                    Text(title, color = White, fontSize = 19.sp, fontWeight = FontWeight.Medium)
                    if (pending == null && apps != null) {
                        Text(visible.size.toString(), color = Soft, fontSize = 14.sp,
                            modifier = Modifier.padding(start = 9.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (!choosing && pending == null && !focused && query.isEmpty()) {
                        TextButton(onClick = { query = "Show memory"; submit() }) { Text("Memory") }
                        TextButton(onClick = { clear(); workspace.create("", useMac) }) {
                            Text("+ Create")
                        }
                    }
                    if (!choosing) {
                        IconButton(onClick = { list = !list }, modifier = Modifier.semantics {
                            contentDescription = if (list) "Grid view" else "List view"
                        }) { Glyph(if (list) Symbol.Grid else Symbol.List, Soft, 21) }
                    } else Spacer(Modifier.height(48.dp))
                }
                val rows = list || choosing
                if (visible.isEmpty()) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                        if (personal && apps.isNullOrEmpty() && query.isEmpty()) {
                            Text("Try a request", color = Soft, modifier = Modifier.padding(vertical = 12.dp))
                            for (example in creationExamples) {
                                OutlinedButton(onClick = { clear(); workspace.create(example, false) },
                                    modifier = Modifier.fillMaxWidth()) { Text(example) }
                            }
                        } else Text(when {
                            apps == null -> "Loading apps…"
                            personal -> "No matching saved app."
                            apps.isEmpty() -> "No apps available. You can still use the shortcuts below."
                            else -> "Try a different app name."
                        }, color = Soft, modifier = Modifier.padding(top = 12.dp))
                    }
                } else {
                    LazyVerticalGrid(
                        columns = if (rows) GridCells.Fixed(1) else GridCells.Adaptive(78.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        state = gridState,
                        contentPadding = PaddingValues(top = 2.dp, bottom = 10.dp),
                    ) {
                        if (resumed && !choosing && pending == null && !focused && query.isEmpty() &&
                            workspace.question == null && workspace.reply == null && saved.isNotEmpty()) {
                            item(key = "home-dashboard", span = { GridItemSpan(maxLineSpan) }) {
                                HomeDashboard(workspace)
                            }
                        }
                        items(visible, key = { it.id }) { item ->
                            AppTile(item, catalog, rows, choosing) { launch(item) }
                        }
                    }
                }
                if (catalog != null) Dock(defaultHome, { leave(catalog::dialer) }, { leave(catalog::homeSettings) },
                    { leave(catalog::settings) })
            }
        }
        if (picker) {
            val busy = copying != null || trial != null
            AlertDialog(
                onDismissRequest = { if (!busy) picker = false },
                title = { Text("App requests") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (busy) {
                            GenerationDisplay(true)
                            Text(importStatus.orEmpty(), color = Mint)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                            Text("Keep Andromancer open. Stop if your phone gets hot.", color = Soft,
                                modifier = Modifier.padding(top = 12.dp))
                        } else {
                            Text(if (personal) "Only apps you create here are available."
                                else "Search and touch always work on this device.", color = Soft)
                            ModeOption("On device", "Open apps or create counters, lists and trackers with built-in rules.", !useMac && workspace.phone == null) {
                                reset(); chooseModel(null); picker = false
                            }
                            if (macModel != null) {
                                ModeOption("Mac model", "Send requests and the current design when editing to your Mac via ADB. App data stays here.", useMac) {
                                    reset(); chooseModel(null, mac = true); picker = false
                                }
                            }
                            if (LocalInference.available) {
                                Text("Your local model choice is remembered. Describe an app on Home or in + Create.", color = Mint)
                                importStatus?.let { Text(it, color = Soft) }
                                for (model in PhoneModel.enabled) {
                                    ModeOption(model.label, "${model.sizeLabel} · Runs on this phone",
                                        workspace.phone == model) {
                                        reset()
                                        chooseModel(model)
                                        picker = false
                                    }
                                    TextButton(onClick = {
                                        importing = model
                                        importModel.launch(arrayOf("*/*"))
                                    }, enabled = copying == null) { Text("Import ${model.label} GGUF") }
                                    if (personal) {
                                        TextButton(onClick = {
                                            runModelTask("Starting ${model.label} trial…") {
                                                val results = sampleTrial({ text, previous ->
                                                    withTimeout(60_000L) { LocalInference.design(context, model, text, previous) }
                                                }, { importStatus = "${model.label} · $it" })
                                                "${model.label}\n$results"
                                            }
                                        }) {
                                            Text(if (BuildConfig.QWEN_TRIAL) "Run 3 ${model.label} previews"
                                                else "Run 3 sample previews")
                                        }
                                    }
                                }
                                if (personal && previousModels) {
                                    TextButton(onClick = {
                                        runModelTask("Checking previous model files…") {
                                            removePreviousModels(context.filesDir).also { previousModels = false }
                                        }
                                    }) {
                                        Text(if (BuildConfig.QWEN_TRIAL) "Remove older Qwen 0.5B and SmolLM2 files"
                                            else "Remove Qwen and SmolLM2 files")
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (busy) TextButton(onClick = { trial?.cancel(); copying?.cancel() }) { Text("Cancel") }
                    else TextButton(onClick = { picker = false }) { Text("Done") }
                },
            )
        }
    }
}

@Composable
private fun ConversationPrompt(prompt: Prompt, respond: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).background(Panel, RoundedCornerShape(22.dp))
        .heightIn(max = 262.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
        when (prompt) {
            is Prompt.InvoiceChoice -> {
                Text("Choose an invoice app", color = Mint, fontSize = 19.sp)
                prompt.options.forEachIndexed { index, app ->
                    OutlinedButton(onClick = { respond((index + 1).toString()) }) {
                        Text("${index + 1}. ${app.label()}")
                    }
                }
            }
            is Prompt.InvoiceReview -> {
                val reminder = prompt.reminder
                Text(if (reminder == null) "Remember this invoice app?" else "Save a weekly follow-up?",
                    color = Mint, fontSize = 19.sp)
                Text(prompt.source.label() + " · Version " + prompt.source.revision, color = White)
                if (reminder == null) {
                    Text("Use it for invoice requests without an app name. You’ll still review each request.", color = Soft)
                } else {
                    Text(reminder.describe(), color = White)
                    Text("Appears on Home inside Andromancer only. No notifications, automatic reads or messages.",
                        color = Soft)
                }
                Button(onClick = { respond("yes") }) {
                    Text(if (reminder == null) "Remember app" else "Save reminder")
                }
            }
            is Prompt.Approve -> {
                Text("Schedule a local report?", color = Mint, fontSize = 19.sp)
                Text(prompt.schedule.describe(), color = White)
                Text("Delivery may be delayed. See the latest result in Show schedules.", color = Soft)
                Button(onClick = { respond("yes") }) { Text("Save schedule") }
            }
            is Prompt.Create -> {
                Text("Create ${prompt.design.title}?", color = Mint, fontSize = 19.sp)
                Text("Local list · Add and remove items · No permissions", color = Soft)
                Button(onClick = { respond("yes") }) { Text("Create list") }
            }
            is Prompt.Edit -> {
                Text("Which app should I edit?", color = Mint, fontSize = 19.sp)
                prompt.options.forEachIndexed { index, app ->
                    OutlinedButton(onClick = { respond((index + 1).toString()) }) {
                        Text("${index + 1}. ${app.label()}")
                    }
                }
            }
            is Prompt.Choose -> {
                Text("Which app should I use?", color = Mint, fontSize = 19.sp)
                prompt.options.forEachIndexed { index, app ->
                    OutlinedButton(onClick = { respond((index + 1).toString()) }) {
                        Text("${index + 1}. ${app.label()}")
                    }
                }
            }
        }
        TextButton(onClick = { respond("cancel") }) { Text("Cancel") }
    }
}

@Composable
private fun ModeOption(label: String, detail: String, selected: Boolean, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = action).padding(vertical = 12.dp)) {
        RadioButton(selected, null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(label, color = White, fontWeight = FontWeight.Medium)
            Text(detail, color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun Header(mac: Boolean, phone: PhoneModel?, personal: Boolean, enabled: Boolean,
    tools: () -> Unit, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(28.dp))
        Text(if (personal) "Personal" else "Andromancer", fontSize = 17.sp, color = White, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = tools, enabled = enabled) { Text("Tools") }
        Box(Modifier.height(48.dp).clip(CircleShape).clickable(onClick = select), contentAlignment = Alignment.Center) {
            Row(Modifier.border(1.dp, Hairline, CircleShape).padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Spacer(Modifier.size(6.dp).background(if (mac) Color(0xffa7cfff) else Mint, CircleShape))
                Text(phone?.label ?: if (mac) "Mac model" else "On device", fontSize = 12.sp, color = White)
                Glyph(Symbol.Down, Soft, 15)
            }
        }
    }
}

@Composable
private fun PersonalIntro() {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Andromancer", color = White, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium)
            Text("Create and edit apps offline. Use sample data for this trial.", color = Soft,
                fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Orbit(Modifier.size(96.dp))
    }
}

@Composable
private fun ClockAndOrbit() {
    Row(Modifier.fillMaxWidth().height(154.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            AndroidView(factory = { context -> TextClock(context).apply {
                format12Hour = "h:mm"
                format24Hour = "HH:mm"
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                textSize = 62f
                letterSpacing = -.045f
                setTextColor(White.toArgb())
                includeFontPadding = false
                isSingleLine = true
            } })
            AndroidView(factory = { context -> TextClock(context).apply {
                format12Hour = "EEEE, MMM d"
                format24Hour = format12Hour
                textSize = 15f
                setTextColor(Soft.toArgb())
                includeFontPadding = false
            } }, modifier = Modifier.padding(top = 5.dp, start = 3.dp))
        }
        Orbit(Modifier.fillMaxWidth(.42f).height(138.dp))
    }
}

@Composable
private fun Search(
    query: String, busy: Boolean, focus: (Boolean) -> Unit, edit: (String) -> Unit,
    clear: () -> Unit, submit: () -> Unit, cancel: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).background(Panel, shape)
        .border(1.dp, Hairline, shape).padding(start = 17.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(Symbol.Search, Soft)
        val hint = "Search or open an app"
        BasicTextField(
            value = query,
            onValueChange = edit,
            singleLine = true,
            readOnly = busy,
            textStyle = TextStyle(color = White, fontSize = 16.sp),
            cursorBrush = SolidColor(Mint),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            modifier = Modifier.weight(1f).onFocusChanged { focus(it.isFocused) }
                .semantics { contentDescription = hint }.padding(horizontal = 10.dp)
                .heightIn(min = 48.dp),
            decorationBox = { input ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Ask or open an app", color = Soft, fontSize = 16.sp, maxLines = 1)
                    input()
                }
            },
        )
        if (query.isNotEmpty() && !busy) {
            IconButton(onClick = clear, modifier = Modifier.semantics { contentDescription = "Clear" }) {
                Glyph(Symbol.Close, Soft, 18)
            }
        }
        IconButton(
            onClick = if (busy) cancel else submit,
            enabled = busy || query.isNotBlank(),
            modifier = Modifier.background(if (busy) White else Mint, CircleShape)
                .semantics { contentDescription = if (busy) "Cancel request" else "Submit request" },
        ) { Glyph(if (busy) Symbol.Close else Symbol.Arrow, Ink) }
    }
}

@Composable
private fun AppTile(app: AppEntry, catalog: DeviceApps?, rows: Boolean, choosing: Boolean, launch: () -> Unit) {
    val saved = app.id.startsWith("saved:")
    val bitmap by produceState<android.graphics.Bitmap?>(null, app) {
        if (!saved && catalog != null) value = withContext(Dispatchers.IO) { catalog.icon(app) }
    }
    val clickable = Modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = launch)
    val icon: @Composable () -> Unit = {
        val image = bitmap
        val size = Modifier.size(if (rows) 42.dp else 50.dp).clip(CircleShape)
        if (saved) {
            val kind = app.id.substringAfterLast(':')
            val color = when (kind) {
                "counter" -> Mint
                "linked" -> Color(0xffd5c4f5)
                else -> Color(0xffabe4ee)
            }
            Box(size.background(color), contentAlignment = Alignment.Center) {
                when (kind) {
                    "counter" -> Text("+1", color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    "linked" -> Glyph(Symbol.Linked, Ink, 26)
                    else -> Glyph(Symbol.List, Ink, 28)
                }
            }
        } else if (image != null) Image(image.asImageBitmap(), null, size)
        else Box(size.background(Panel), contentAlignment = Alignment.Center) {
            Text(app.label.take(1), color = Mint)
        }
    }
    if (rows) {
        Row(clickable.fillMaxWidth().padding(vertical = 9.dp, horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            icon()
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(app.label, color = White, fontSize = 16.sp)
                if (choosing) Text(if (saved) "My app · " + app.id.split(':')[1] else app.id.substringBefore('/'),
                    color = Soft, fontSize = 12.sp)
            }
        }
    } else {
        Column(clickable.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            icon()
            Text(app.label, color = White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 7.dp))
        }
    }
}

@Composable
private fun Dock(defaultHome: Boolean, phone: () -> Unit, home: () -> Unit, settings: () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Row(Modifier.padding(vertical = 10.dp).fillMaxWidth().background(Panel, shape)
        .border(1.dp, Hairline, shape).padding(vertical = 6.dp)) {
        @Composable fun shortcut(label: String, description: String, icon: Symbol, action: () -> Unit) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                .semantics { contentDescription = description }.clickable(onClick = action)
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Glyph(icon, Mint, 23)
                Text(label, color = White, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        shortcut("Phone", "Phone shortcut", Symbol.Phone, phone)
        shortcut(if (defaultHome) "Home app" else "Set home", "Home settings", Symbol.Home, home)
        shortcut("Settings", "Settings shortcut", Symbol.Settings, settings)
    }
}
