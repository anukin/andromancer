package dev.andromancer.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.ensureActive

internal fun creationAssistant(model: PhoneModel): CreationAssistant = PhoneCreation(model)

@Composable
private fun LayoutNotes(value: String, change: (String) -> Unit, submit: () -> Unit) {
    OutlinedTextField(value, { if (it.length <= 240) change(it) },
        label = { Text("Layout notes (optional)") },
        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
        placeholder = { Text("For example, show today’s agenda first") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() }),
        maxLines = 3, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Layout notes" })
}

/** Keep edits private to the dialog until the user asks for a new preview. */
@Composable
private fun AdjustLayout(model: PhoneModel, initial: String, cancel: () -> Unit, preview: (String) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    val changed = draft.trim() != initial.trim()
    val submit = { if (changed) preview(draft.trim()) }
    AlertDialog(
        onDismissRequest = cancel, title = { Text("Adjust layout") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Keep the same app. ${model.label} will use your original request and the new notes to arrange the screen.")
                LayoutNotes(draft, { draft = it }, submit)
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
        confirmButton = { Button(onClick = submit, enabled = changed) { Text("Preview layout") } },
    )
}

private class PhoneCreation(private val model: PhoneModel) : CreationAssistant {
    override val example = "Make an appointment calendar to check events by day"
    // Remembered only for this unsaved app and model. Nothing is put in an Android saved-state bundle.
    override var enabled by mutableStateOf(true)
        private set
    private var notes by mutableStateOf("")

    @Composable
    override fun Options(work: Workspace, submit: () -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Let ${model.label} arrange the screen", color = White, style = MaterialTheme.typography.titleMedium)
                Text("Review the layout before saving.", color = Soft, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it },
                modifier = Modifier.semantics { contentDescription = "Design the layout" })
        }
        if (enabled) LayoutNotes(notes, { notes = it }) { if (work.prompt.isNotBlank()) submit() }
    }

    @Composable
    override fun ColumnScope.Review(work: Workspace, design: Definition) {
        val host = LocalActivity.current as? ComponentActivity ?: return
        val context = LocalContext.current.applicationContext
        val text = work.prompt
        val directions = notes
        val today = work.today
        fun current() = work.page == Page.Preview && work.proposal === design && work.current == null &&
            work.phone == model && work.prompt == text && notes == directions && !work.saving &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        var decision by remember(design, text, directions) { mutableStateOf<CreationResult?>(null) }
        GenerationDisplay(decision == null)
        if (decision == null) {
            // Removing this group cancels the native call on Back, Pause or Use default now.
            DisposableEffect(host) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_PAUSE && decision == null)
                        decision = CreationResult.Default("Layout paused. The default layout is ready.")
                }
                host.lifecycle.addObserver(observer)
                onDispose { host.lifecycle.removeObserver(observer) }
            }
            LaunchedEffect(design, text, directions) {
                if (!current()) {
                    decision = CreationResult.Default(LAYOUT_SKIPPED)
                    return@LaunchedEffect
                }
                val result = creationLayout(design, text, directions) { prompt, grammar ->
                    LocalInference.complete(context, model, prompt, grammar, CreationMenu(design).prompt("Example", ""))
                }
                ensureActive()
                if (decision == null && current()) decision = result
            }
        }

        val choice = decision
        var adjusting by remember(design, text, directions) { mutableStateOf(false) }
        if (adjusting) AdjustLayout(model, directions, { adjusting = false }) { revised ->
            if (adjusting && current() && decision === choice) {
                adjusting = false
                notes = revised
            }
        }
        val proposal = (choice as? CreationResult.Proposed)?.plan
        var showDefault by remember(proposal) { mutableStateOf(false) }
        val selectedDefault = showDefault
        val plan = proposal?.takeUnless { selectedDefault }
        val surface = remember(design, today, plan) {
            try {
                appSurface(design, AppData(), true, today, layout = plan)
            } catch (_: IllegalArgumentException) { null }
        }
        var failed by remember(surface) { mutableStateOf(false) }
        var rendered by remember(surface) { mutableStateOf(false) }
        val unavailable = failed || surface == null
        val ready = choice != null && !adjusting && if (unavailable) plan == null else rendered
        val scroll = rememberScrollState()
        LaunchedEffect(directions) { scroll.scrollTo(0) }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Design preview", color = Mint, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (choice != null) TextButton(onClick = {
                    if (current() && decision === choice) adjusting = true
                }, enabled = !work.saving) { Text("Adjust layout") }
            }
            when (choice) {
                null -> {
                    Text("${model.label} is arranging your app…", color = White,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    OutlinedButton(onClick = {
                        if (decision == null) decision = CreationResult.Default("Using the default layout.")
                    }) { Text("Use default now") }
                }
                is CreationResult.Default -> Text(choice.reason, color = Soft,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                is CreationResult.Proposed -> {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf(model.label, "Default").forEachIndexed { index, label ->
                            SegmentedButton(selected = showDefault == (index == 1),
                                onClick = { showDefault = index == 1 }, enabled = !work.saving,
                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = Mint.copy(alpha = .14f), activeContentColor = Mint,
                                    activeBorderColor = Mint.copy(alpha = .52f),
                                    inactiveBorderColor = Soft.copy(alpha = .38f), inactiveContentColor = Soft,
                                )) { Text(label) }
                        }
                    }
                    val opening = if (design.appointments != null) {
                        "Opens on ${design.appointments.label(bookStyle(design, plan).pages.first())}\n"
                    } else if (plan?.tabs == true) {
                        val agenda = design.form?.mode == "calendar"
                        val first = plan.order[if (agenda) 1 else 0].tabTitle(agenda)
                        "Opens on $first\n"
                    } else ""
                    Text(opening + (plan?.description() ?: "Default layout"), color = Soft,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
            if (unavailable && plan != null) {
                Text("This layout couldn’t be displayed. Choose Default to continue.", color = Color(0xffffd4ad))
            } else if (surface == null || failed) {
                NativeAppBody(work, design, AppData(), true)
            } else {
                val timer = design.form?.takeIf { it.mode == "timer" }
                val live = if (timer == null) emptyMap() else
                    timerValues(IntervalTimer(timer.workSeconds, timer.breakSeconds), emptyMap())
                SurfaceContent(surface, plan?.compact ?: (design.layout == "compact"), enabled = false,
                    live = live, fail = { failed = true }, edit = { _, _ -> },
                    ready = { rendered = true }, send = { _, _ -> })
            }
            HorizontalDivider(color = Hairline)
            PreviewDetails(work, design)
            Text("Stored on this device · No permissions", color = Soft, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }
        Button(onClick = {
            if (ready && !adjusting && current() && decision === choice && showDefault == selectedDefault &&
                (plan == null || !failed)) {
                work.confirmCreation(design) { checked ->
                    if (plan == null) create(checked) else createWithLayout(checked, plan)
                }
            }
        }, enabled = ready && !work.saving,
            modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth().height(54.dp)) {
            Text(if (work.saving) "Saving…" else "Create app")
        }
    }
}
