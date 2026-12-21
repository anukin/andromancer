package dev.andromancer.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.*

// Examples fill the request field. They go through the same model call as text typed by hand.
internal fun layoutExamples(kind: LayoutKind) = when (kind) {
    LayoutKind.BOOK -> listOf("Start with the day, then clients and reports. Compact cards.",
        "Reports first, then day and people. Roomy flat rows.")
    LayoutKind.TRACKER -> listOf(
        "Recent entries first, then totals. Keep the form hidden at the bottom. Compact cards.",
        "Start with an open form, then totals, then history. Use roomy plain rows.",
    )
    LayoutKind.LIST -> listOf("Show my items above the add field. Use compact cards.",
        "Put the input at the top and items underneath. Roomy rows without boxes.")
    LayoutKind.COUNTER -> listOf("Put buttons above the number. Use a tight flat layout.",
        "Show the count first. Use roomy cards for the number and buttons.")
    LayoutKind.TIMER -> listOf("Show time left, then controls, then interval settings. Compact cards.",
        "Put the durations first, the clock next and controls last. Spacious flat layout.")
    LayoutKind.CALCULATOR -> listOf("Answer on top, Clear next, keypad below. Compact flat layout.",
        "Put the number pad above the result and leave Clear last. Roomy cards.")
}

private class LayoutReview(val plan: LayoutPlan?, val origin: String)

internal fun LayoutPlan.description(): String = listOfNotNull(
    if (compact) "Compact" else "Roomy",
    if (cards) "Cards" else "Flat",
    if (kind != LayoutKind.TRACKER) null else if (tabs) "Tabs" else if (openEntry) "Open form" else "Entry button",
    dateInput?.let { if (it == "picker") "Date picker" else "Typed dates" },
).joinToString("  ·  ")

@Composable
internal fun LayoutDialog(
    work: Workspace, before: SavedLayout, live: Map<String, String>,
    chooseModel: () -> Unit, dismiss: () -> Unit,
    render: (LayoutPlan?) -> AppSurface, applied: (SavedLayout) -> Unit,
) {
    val app = before.source
    val kind = LayoutKind.forApp(app.definition)
    val context = LocalContext.current.applicationContext
    val host = LocalActivity.current as? ComponentActivity ?: return
    val scope = rememberCoroutineScope()
    var text by remember(before) { mutableStateOf("") }
    var review by remember(before) { mutableStateOf<LayoutReview?>(null) }
    var task by remember(before) { mutableStateOf<Job?>(null) }
    var saving by remember(before) { mutableStateOf(false) }
    var error by remember(before) { mutableStateOf<String?>(null) }
    val model = work.phone
    val current = review
    GenerationDisplay(task != null)

    fun active() = work.page == Page.Running && work.current?.design() == app &&
        !work.saving && work.deleteReview == null &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun back() {
        if (saving) return
        error = null
        when {
            task != null -> {
                task?.cancel()
                task = null
            }
            review != null -> review = null
            else -> dismiss()
        }
    }

    fun propose() {
        val selected = model ?: return
        if (task != null || text.isBlank() || !active()) return
        val request = text
        error = null
        task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val plan = withTimeout(60_000L) {
                    proposeLayout(kind, request) { prompt, grammar ->
                        LocalInference.complete(context, selected, prompt, grammar, layoutPrompt(kind, "Example"))
                    }
                }
                ensureActive()
                if (!active() || work.phone != selected) return@launch
                if (plan.code == before.code) error = "That’s the current layout. Try a different request."
                else review = LayoutReview(plan, selected.label)
            } catch (_: TimeoutCancellationException) {
                error = "The layout request timed out. Try a shorter request."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (invalid: IllegalArgumentException) {
                error = invalid.message ?: LAYOUT_INVALID
            } catch (_: OutOfMemoryError) {
                error = "Low memory. Close other apps before trying again."
            } catch (_: Exception) {
                error = "Couldn’t read the phone model. Check the imported file."
            } finally {
                if (task === coroutineContext.job) task = null
            }
        }
        task?.start()
    }

    fun save(choice: LayoutReview) {
        if (choice !== review || !active() || saving || task != null) return
        saving = true
        error = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { work.store.saveLayout(before, choice.plan) }
                if (work.current?.design() == app) applied(saved)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (changed: IllegalArgumentException) {
                error = changed.message ?: "Reopen this app to change the layout."
            } catch (_: Exception) {
                error = "Couldn’t save the layout. Reopen this app and try again."
            } finally { saving = false }
        }
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        val background = Brush.verticalGradient(listOf(Color(0xff192d31), Ink, Color(0xff0e1419)))
        Column(Modifier.fillMaxSize().background(background).safeDrawingPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back, enabled = !saving) {
                        Text(if (current != null) "‹  Adjust" else if (task != null) "Cancel request" else "‹  Back")
                    }
                    Spacer(Modifier.weight(1f))
                    if (current == null) {
                        OutlinedButton(enabled = task == null, onClick = { focus.clearFocus(); chooseModel() }) {
                            Text(model?.label ?: "Choose model")
                        }
                    } else Text(current.origin, color = Mint)
                }
                error?.let {
                    Text(it, color = Color(0xffffd4ad), modifier = Modifier.padding(vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (current == null) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Spacer(Modifier.height(4.dp))
                        Text("Design layout", color = White, style = MaterialTheme.typography.headlineLarge)
                        Text(app.definition.title + "  ·  " + (before.plan?.description() ?: "Default layout"),
                            color = Mint)
                        if (before.unreadable) Text("The saved layout is unavailable. Showing the default.", color = Soft)
                        Text("Choose what comes first, the spacing and the look of each section. Only this request and the available layout options go to the phone model.", color = Soft)
                        OutlinedTextField(value = text, onValueChange = {
                            if (it.length <= 240) { text = it; error = null }
                        }, enabled = task == null, label = { Text("Layout request") },
                            minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                        if (task != null) {
                            Text("Designing on this device…", color = Mint,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        } else {
                            if (model == null) Text("Select an imported model in Choose model.", color = Soft)
                            else Button(onClick = { focus.clearFocus(); propose() }, enabled = text.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Preview layout") }
                            if (before.code != null) {
                                TextButton(onClick = {
                                    focus.clearFocus()
                                    error = null
                                    review = LayoutReview(null, "Default layout")
                                }) { Text("Preview default layout") }
                            }
                            Text("Try a request", color = Soft)
                            layoutExamples(kind).forEach { example ->
                                OutlinedButton(onClick = { focus.clearFocus(); text = example; error = null },
                                    modifier = Modifier.fillMaxWidth()) { Text(example) }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                } else LayoutComparison(before, current, live, saving, render, dismiss) { save(current) }
            }
        }
    }
}

@Composable
private fun ColumnScope.LayoutComparison(
    before: SavedLayout, review: LayoutReview, live: Map<String, String>, saving: Boolean,
    render: (LayoutPlan?) -> AppSurface, dismiss: () -> Unit, apply: () -> Unit,
) {
    var proposed by remember(review) { mutableStateOf(true) }
    val plan = if (proposed) review.plan else before.plan
    val surface = remember(review, proposed) {
        try { render(plan) } catch (_: IllegalArgumentException) { null }
    }
    var rendered by remember(surface) { mutableStateOf(false) }
    var failed by remember(surface) { mutableStateOf(false) }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        listOf("Current", "Proposed").forEachIndexed { index, label ->
            SegmentedButton(selected = proposed == (index == 1), enabled = !saving,
                shape = SegmentedButtonDefaults.itemShape(index, 2),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = Mint.copy(alpha = .14f), activeContentColor = Mint,
                    activeBorderColor = Mint.copy(alpha = .52f), inactiveBorderColor = Soft.copy(alpha = .38f),
                    inactiveContentColor = Soft,
                ),
                onClick = { proposed = index == 1 }) { Text(label) }
        }
    }
    Text((plan?.description() ?: "Default layout") + "  ·  Preview only", color = Soft,
        style = MaterialTheme.typography.bodyMedium)
    key(surface) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            if (surface == null || failed) {
                Text("This layout couldn’t be displayed. Adjust your request.", color = Soft)
            } else SurfaceContent(surface, plan?.compact ?: (before.source.definition.layout == "compact"),
                enabled = false, live = live, fail = { failed = true }, edit = { _, _ -> },
                ready = { rendered = true }, send = { _, _ -> })
        }
    }
    HorizontalDivider(color = Soft.copy(alpha = .2f))
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = dismiss, enabled = !saving) { Text("Cancel") }
        Button(onClick = apply, enabled = proposed && rendered && !failed && !saving,
            modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
            Text(if (saving) "Saving…" else if (review.plan == null) "Restore default" else "Apply layout")
        }
    }
}
