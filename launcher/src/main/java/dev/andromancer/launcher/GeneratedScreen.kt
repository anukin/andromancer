package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*

internal val creationExamples = listOf(
    "Make a shopping list", "Make an expense tracker", "Make a reading log",
    "Make a period tracker", "Make a lap counter", BOOK_EXAMPLE,
)

internal const val DATED_INVOICE =
    "Dated invoices|log|customer:text,job:text,date:date,quantity:whole,price:decimal|product(quantity,price)|positive(quantity) group(customer) pdf(customer)"

internal const val PAYMENT_INVOICE =
    "Invoice status|log|customer:text,job:text,date:date,quantity:whole,price:decimal,payment_status:text|product(quantity,price)|positive(quantity) group(customer) pdf(customer)"

internal val designExamples = listOf(
    "Period Tracker|log|start:date|forecast(start) meanDays(start)|unique(start)",
    "Costs|log|category:text,amount:decimal,budget:decimal|sum(amount) remaining(budget,amount)|group(category) positive(amount)",
    "Habits|compact|habit:text,day:date|streak(day)|group(habit) unique(habit,day)",
    "Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)",
    "Loan|log|principal:decimal,rate:decimal,months:whole|payment(principal,rate,months) interest(principal,rate,months)|-",
    "Focus|timer|1500,300",
    "Notes|compact|title:text,body:text|count()|-",
    "Calculator|keypad",
    "Invoice|log|customer:text,description:text,quantity:whole,price:decimal|product(quantity,price)|positive(quantity) pdf(customer)",
    "Events|calendar|day:date,event:text|count()|-",
    DATED_INVOICE,
    PAYMENT_INVOICE,
)

/** Only the interactive renderer supplies a layout assistant. Edits, restores and literal samples bypass it. */
internal interface CreationAssistant {
    val enabled: Boolean
    val example: String
    @Composable fun Options(work: Workspace, submit: () -> Unit)
    @Composable fun ColumnScope.Review(work: Workspace, design: Definition)
}

@Composable
internal fun GeneratedScreen(work: Workspace, mac: Boolean, chooseModel: () -> Unit) {
    GenerationDisplay(work.waiting && work.phone != null && !mac)
    val focus = LocalFocusManager.current
    val app = work.current
    if (work.page == Page.Running && app?.definition?.linked != null) {
        // Keep the destination across dashboard saves. Forms and previews still belong to one revision.
        var dashboard by remember(app.id) { mutableStateOf(false) }
        var automation by remember(app.id) { mutableStateOf(false) }
        key(app.id, app.revision) {
            if (work.editingLinked) LinkedEditScreen(work, app)
            else if (dashboard) LinkedDashboardScreen(work, app) { dashboard = false }
            else if (automation) LinkedAutomationScreen(work, app) { automation = false }
            else LinkedRuntime(work, app, openDashboard = { dashboard = true }, openAutomation = { automation = true })
        }
        return
    }
    val preview = work.page == Page.Preview
    val model = work.phone
    val assistant = if (app == null && model != null && !mac)
        remember(work, model) { creationAssistant(model) } else null
    BackHandler { work.back() }
    Column(Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { work.back() }, enabled = !work.saving) {
                Text(if (work.page == Page.Running) "‹  All apps" else "‹  Back")
            }
            Spacer(Modifier.weight(1f))
            if (work.page == Page.Running) {
                TextButton(onClick = work::history, enabled = !work.saving) { Text("History") }
                OutlinedButton(onClick = work::edit, enabled = !work.saving) { Text("Edit app") }
                if (app != null) AppOptions(work, app)
            } else if (work.page == Page.Prompt) {
                OutlinedButton(onClick = chooseModel, enabled = !work.waiting) {
                    Text(work.phone?.label ?: if (mac) "Mac model" else "On device")
                }
            }
        }
        work.error?.let {
            Text(it, color = Color(0xffffd4ad),
                modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (preview && assistant != null && assistant.enabled && '|' !in work.prompt) {
            with(assistant) { Review(work, requireNotNull(work.proposal)) }
            return@Column
        }
        key(work.page) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(4.dp))
                when (work.page) {
                    Page.Prompt -> {
                        val creating = app == null
                        Title(if (creating) "Create an app" else "Edit ${app!!.definition.title}")
                        val hasModel = work.phone != null || mac
                        if (creating) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(selected = work.custom, onClick = { work.custom = !work.custom },
                                    enabled = !work.waiting, label = { Text("Custom design") })
                                TextButton(onClick = { focus.clearFocus(); work.showTool(LinkedTool()) },
                                    enabled = !work.waiting && !work.saving) { Text("Linked screens") }
                            }
                        }
                        if (creating && !work.custom) {
                            OutlinedButton(onClick = {
                                focus.clearFocus()
                                val builder = BusinessBuilder()
                                builder.revise(work.prompt)
                                work.showTool(builder)
                            }, enabled = !work.waiting && !work.saving, modifier = Modifier.fillMaxWidth()) {
                                Text("Build a business app")
                            }
                        }
                        Text(if (creating && work.custom && hasModel)
                            "Describe a form, calendar, calculator or timer. We’ll check the design before preview."
                            else if (creating && work.custom)
                            "Preview a sample and edit its design line, or choose a model to describe your own app."
                            else if (creating && work.phone != null) "Describe an app, like an invoice or a timer. Counters, lists and simple trackers use built-in designs."
                            else if (creating) "Describe a counter, list, expense tracker, period tracker, reading log or appointment book." else
                            "Preview your changes with your current data.", color = Soft)
                        val submit = { focus.clearFocus(); work.propose(mac) }
                        if (creating && work.custom) {
                            OutlinedTextField(work.prompt, { if (it.length <= 512) work.prompt = it },
                                enabled = !work.waiting, label = { Text("Request or design line") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { if (work.prompt.isNotBlank()) submit() }),
                                minLines = 2, maxLines = 8, modifier = Modifier.fillMaxWidth())
                        } else {
                            Input("Describe your app", work.prompt, !work.waiting, 512, submit,
                                maxLines = if (assistant == null) 1 else 4) { work.prompt = it }
                        }
                        if ('|' !in work.prompt && !work.waiting) assistant?.Options(work, submit)
                        if (work.waiting) {
                            if (work.designingForm && work.phone != null) {
                                // Avoid redrawing the whole wait while the model occupies the CPU.
                                Text(if (work.corrected) "Checking a revised design…" else "Designing your app on this device…",
                                    color = Mint, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (work.corrected) Text("Checking a revised design…", color = Soft)
                            }
                            OutlinedButton(onClick = work::cancelRequest) { Text("Cancel request") }
                        } else {
                            Button(onClick = submit, enabled = work.prompt.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Preview") }
                            val examples = when {
                                creating && work.custom && !hasModel -> emptyList()
                                creating && work.custom -> listOf("Make a notes app with title and body",
                                    "Track period starts and estimate the next date. Prevent duplicate dates.",
                                    "Make a Pomodoro timer")
                                creating -> listOfNotNull(assistant?.example) + creationExamples
                                app!!.definition.kind == "counter" && "undo" !in app.definition.actions ->
                                    listOf("Add a button to undo the last lap")
                                app.definition.kind == "list" && "remove" !in app.definition.actions ->
                                    listOf("Add remove buttons", "Make it " +
                                        if (app.definition.layout == "comfortable") "compact" else "comfortable")
                                else -> app.definition.editExamples()
                            }
                            if (examples.isNotEmpty()) Text("Try a request", color = Soft, fontSize = 14.sp)
                            examples.forEach { example ->
                                OutlinedButton(onClick = { work.prompt = example }) { Text(example) }
                            }
                            if (creating && work.custom) {
                                Text("Sample designs · No model needed", color = Soft, fontSize = 14.sp)
                                designExamples.forEach { line ->
                                    OutlinedButton(onClick = { work.prompt = line; submit() }) { Text(line.substringBefore('|')) }
                                }
                            }
                        }
                    }
                    Page.History -> {
                        Title("Design history")
                        Text("Restoring a design keeps your latest data.", color = Soft)
                        work.revisions.forEach { revision ->
                            val current = revision == app!!.revision
                            OutlinedButton(onClick = { work.previewVersion(revision) },
                                modifier = Modifier.fillMaxWidth(), enabled = !work.saving && !current) {
                                Text(if (current) "Version $revision · Current" else "Preview version $revision")
                            }
                        }
                    }
                    Page.Running, Page.Preview -> {
                        val definition = if (preview) work.proposal!! else app!!.definition
                        val change = work.evolution.takeIf { preview }
                        val data = remember(app, change) {
                            if (app == null) AppData() else change?.preview(app.data) ?: app.data
                        }
                        if (preview) {
                            Text(work.restoring?.let { "Restore version $it" } ?: "Design preview",
                                color = Mint, fontWeight = FontWeight.Medium)
                            if (change != null && app != null) FieldReview(app.entryCount, change)
                            PreviewDetails(work, definition)
                            Text(if (app == null) "Stored on this device · No permissions" else
                                "Your current data will be kept.", color = Soft)
                        }
                        if (!preview && app != null && definition.stockKey() != null) {
                            StockActivityButton(work, app)
                        }
                        AppRenderer(work, definition, data, preview, chooseModel)
                    }
                    Page.Home -> Unit
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (preview) {
            Button(onClick = work::confirm, enabled = !work.saving,
                modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth().height(54.dp)) {
                Text(when {
                    app == null -> "Create app"
                    work.restoring != null -> "Restore design"
                    else -> "Save changes"
                })
            }
        }
    }
}

@Composable
internal fun PreviewDetails(work: Workspace, definition: Definition) {
    definition.appointments?.let {
        Text("Local appointment book · One calendar · No messages or alerts", color = Soft)
    }
    if (work.restoring == null && work.phone != null && definition.kind == "records") {
        Text("Built-in tracker · Saved inside Andromancer", color = Soft)
    }
    if (work.current == null && work.phone != null && definition.kind in setOf("counter", "list")) {
        Text("Built-in design · Saved inside Andromancer", color = Soft)
    }
    if (definition.form != null && work.current == null) {
        Text(when {
            '|' in work.prompt -> "Design line · Checks passed"
            work.corrected -> "Revised by model · Checks passed"
            else -> "Model design · Checks passed"
        }, color = Soft)
        if (work.adjustments.isNotEmpty()) {
            Text("Adjusted by Andromancer", color = Mint, fontWeight = FontWeight.Medium)
            work.adjustments.forEach { change -> Text(change, color = Soft) }
        }
        TextButton(onClick = work::editDesignLine) {
            Text("Edit design line")
        }
    }
}

@Composable
internal fun NativeAppBody(work: Workspace, definition: Definition, data: AppData, preview: Boolean) {
    if (definition.appointments != null) return AppointmentScreen(work, definition, preview)
    val app = work.current
    Title(definition.title)
    Text(listOfNotNull(if (!preview) "Version ${app!!.revision}" else null,
        if (definition.layout == "compact") "Compact" else "Comfortable",
        if (definition.kind == "list") {
            if (data.items.size == 1) "1 item" else "${data.items.size} items"
        } else null
    ).joinToString("   ·   "), color = Soft, fontSize = 14.sp)
    when (definition.kind) {
        "counter" -> CounterPanel(definition, data, work, preview)
        "list" -> ListPanel(definition, data, work, preview)
        "form" -> {
            val spec = requireNotNull(definition.form)
            when (spec.mode) {
                "timer" -> TimerPanel(app?.id, preview, spec.workSeconds, spec.breakSeconds)
                "keypad" -> KeypadPanel(preview)
                else -> FormPanel(definition, data, work, preview)
            }
        }
        "records" -> RecordsPanel(definition, data, work, preview)
    }
}

@Composable
private fun FieldReview(count: Int, change: FormEvolution) {
    val field = change.field
    val entries = if (count == 1) "1 saved entry" else "$count saved entries"
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Add " + field.name.replace('_', ' ') + " · " + field.type.name.lowercase(),
            color = Mint, fontWeight = FontWeight.Medium)
        if (count > 0) Text("Initial value for $entries · “${change.defaultValue}”", color = White)
        Text("New entries will require a value. Earlier designs without this field can’t be restored.",
            color = Soft)
        if (change.design.form?.pdf != null) Text("New PDFs will include this field.", color = Soft)
    }
}

@Composable
internal fun Title(text: String) {
    Text(text, fontSize = 31.sp, lineHeight = 36.sp, color = White, fontWeight = FontWeight.Medium)
}

@Composable
private fun Input(label: String, value: String, enabled: Boolean, max: Int,
                  submit: () -> Unit, maxLines: Int = 1, edit: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= max) edit(it) }, enabled = enabled,
        label = { Text(label) }, singleLine = maxLines == 1, maxLines = maxLines, shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (value.isNotBlank()) submit() }),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
}

@Composable
private fun CounterPanel(definition: Definition, data: AppData, work: Workspace, preview: Boolean) {
    val compact = definition.layout == "compact"
    val shape = RoundedCornerShape(32.dp)
    val enabled = !preview && !work.saving
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xff224747), Panel)), shape)
        .border(1.dp, Hairline, shape).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (!compact) {
            Orbit(Modifier.size(120.dp, 84.dp))
            Text("COUNT", fontSize = 12.sp, color = Mint, letterSpacing = 2.sp)
        }
        Text(data.count.toString(), color = White, fontWeight = FontWeight.Light,
            fontSize = if (compact || data.count > 9999) 56.sp else 94.sp,
            modifier = Modifier.padding(vertical = if (compact) 8.dp else 24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if ("undo" in definition.actions) {
                OutlinedButton(onClick = { work.act("undo") }, enabled = enabled && data.count > 0,
                    modifier = Modifier.weight(1f).height(60.dp)) { Text("Undo", fontSize = 18.sp) }
            }
            Button(onClick = { work.act("increment") }, enabled = enabled && data.count < MAX_COUNT,
                modifier = Modifier.weight(1f).height(60.dp)) { Text("+1", fontSize = 24.sp) }
        }
    }
}

@Composable
private fun ListPanel(definition: Definition, data: AppData, work: Workspace, preview: Boolean) {
    val compact = definition.layout == "compact"
    val enabled = !preview && !work.saving && data.items.size < MAX_ITEMS
    val focus = LocalFocusManager.current
    val submit = { focus.clearFocus(); work.act("append") }
    if (data.items.size == MAX_ITEMS) Text("List full", color = Soft)
    else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Input("New item", if (preview) "" else work.item, enabled, MAX_ITEM_LENGTH, submit) { work.item = it }
        }
        Button(onClick = submit, enabled = enabled && work.item.isNotBlank()) { Text("Add") }
    }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(horizontal = 16.dp)) {
        if (data.items.isEmpty()) Text("No items yet", color = Soft, modifier = Modifier.padding(vertical = 20.dp))
        data.items.forEachIndexed { index, value ->
            if (index > 0) HorizontalDivider(color = Hairline)
            Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 8.dp else 19.dp)) {
                Text((index + 1).toString().padStart(2, '0'), color = Mint,
                    modifier = Modifier.width(38.dp), fontSize = 14.sp)
                Text(value, color = White, fontSize = if (compact) 15.sp else 19.sp,
                    modifier = Modifier.weight(1f).align(Alignment.CenterVertically))
                if ("remove" in definition.actions) {
                    TextButton(onClick = {
                        work.act("remove", mapOf("position" to (index + 1).toString(), "value" to value))
                    }, enabled = !preview && !work.saving, modifier = Modifier.semantics {
                        contentDescription = "Remove item ${index + 1}"
                    }) { Text("Remove") }
                }
            }
        }
    }
}
