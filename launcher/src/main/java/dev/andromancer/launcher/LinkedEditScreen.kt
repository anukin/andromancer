package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class ChangeMode(val title: String) {
    REQUEST("Describe a change"), LAYOUT("Layout"), ADD("Add field"), RENAME("Rename field"), FORMULA("Formula"), ATTACH("Add screen"),
    RULE("Business rule"), CONNECTIONS("Connections"), AUTOMATION("Automation"), RELATED("Add related list")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkedEditScreen(work: Workspace, app: SavedApp) {
    val spec = requireNotNull(app.definition.linked)
    var mode by remember { mutableStateOf(ChangeMode.REQUEST) }
    var command by remember { mutableStateOf(work.editRequest) }
    var prompts by remember { mutableStateOf(emptyList<LinkedEditConversation>()) }
    val step = prompts.lastOrNull()
    var level by remember { mutableStateOf(LinkedLevel.PARENTS) }
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(ArgumentType.TEXT) }
    var value by remember { mutableStateOf("") }
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var formulaLevel by remember { mutableStateOf(LinkedLevel.CHILDREN) }
    val formulaPair = if (formulaLevel == LinkedLevel.DETAILS) spec.detailSpec() else spec
    var formula by remember(formulaLevel) { mutableStateOf(formulaPair.formula.orEmpty()) }
    var draft by remember { mutableStateOf(LinkedDetailDraft()) }
    var list by remember { mutableStateOf(LinkedDetailDraft()) }
    var owner by remember { mutableIntStateOf(1) }
    var panels by remember(app.id, app.revision) { mutableStateOf(spec.screens()) }
    var problem by remember { mutableStateOf<String?>(null) }
    val review = work.linkedReview
    val enabled = !work.saving
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    val error = problem ?: work.error
    fun close() { work.dismissLinkedReview(close = true) }
    fun back() {
        if (review == null && step != null) {
            problem = null
            prompts = prompts.dropLast(1)
        } else if (review == null && mode == ChangeMode.LAYOUT) {
            mode = ChangeMode.REQUEST
            problem = null
            work.dismissLinkedReview(close = false)
        } else work.dismissLinkedReview(close = review == null)
    }
    fun resetIssue() {
        problem = null
        work.dismissLinkedReview(close = false)
    }
    fun continueEdit(next: LinkedEditConversation) {
        val change = next.edit
        if (change == null) prompts = prompts + next
        else work.reviewLinkedEdit(app, change)
    }
    fun answer(prompt: LinkedEditConversation, reply: String) {
        if (prompts.lastOrNull() !== prompt || work.saving || work.linkedReview != null) return
        focus.clearFocus()
        resetIssue()
        try {
            continueEdit(prompt.answer(reply))
        } catch (invalid: IllegalArgumentException) {
            problem = invalid.message ?: "Check this answer."
        }
    }
    fun requestReview() {
        focus.clearFocus()
        resetIssue()
        try {
            val edit = when (mode) {
                ChangeMode.REQUEST -> {
                    continueEdit(LinkedEditConversation.begin(spec, command, work.priorEdit))
                    return
                }
                ChangeMode.LAYOUT -> LinkedEdit.Layout(panels)
                ChangeMode.ADD -> LinkedEdit.Add(level, RecordField(name.trim(), type), value)
                ChangeMode.RENAME -> LinkedEdit.Rename(level, from, to.trim())
                ChangeMode.FORMULA -> LinkedEdit.Formula(formula.trim().ifBlank { null }, formulaLevel)
                ChangeMode.ATTACH -> LinkedEdit.Attach(draft.checked())
                ChangeMode.RELATED -> list.checked().let { LinkedEdit.Related(RelatedScreen(it.label, owner, it.fields, it.formula)) }
                ChangeMode.RULE, ChangeMode.CONNECTIONS, ChangeMode.AUTOMATION -> return
            }
            work.reviewLinkedEdit(app, edit)
        } catch (invalid: IllegalArgumentException) {
            problem = invalid.message ?: "Check this change."
        }
    }
    BackHandler { if (enabled) back() }
    LaunchedEffect(app) {
        if (work.editRequest.isNotEmpty() && review == null && enabled) requestReview()
    }
    LaunchedEffect(review, mode, step, error) { scroll.scrollTo(0) }
    Column(Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = ::back, enabled = enabled) { Text("‹  Back") }
            TextButton(onClick = ::close, enabled = enabled) { Text("Close") }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(when {
                review != null -> "Review changes"
                mode == ChangeMode.LAYOUT -> "Arrange screens"
                else -> "Edit ${app.definition.title}"
            }, color = White,
                fontSize = 29.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() })
            error?.let { Text(it, color = Color(0xffffd4ad)) }
            if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (review != null) {
                LinkedChangeSummary(review)
                ToolButton("Apply changes", enabled, primary = true) { work.applyLinkedEdit(review) }
                ToolButton("Edit changes", enabled) { back() }
                ToolButton("Apply and keep editing", enabled) { work.applyLinkedEdit(review, continueEditing = true) }
            } else if (step != null) {
                Text(command, color = White, lineHeight = 22.sp)
                key(step) { LinkedEditQuestion(step, enabled) { answer(step, it) } }
                ToolButton("Change request", enabled) { prompts = emptyList(); resetIssue() }
            } else {
                if (work.priorEdit != null) {
                    Text("Version ${app.revision} saved", color = Mint, fontWeight = FontWeight.SemiBold)
                    val previous = work.priorEdit
                    val field = when (previous) {
                        is LinkedEdit.Add -> previous.field.name
                        is LinkedEdit.Rename -> previous.to
                        else -> null
                    }
                    if (field != null) Text("You can refer to ${field.linkedCaption()} as “it” in your next change.", color = Soft)
                }
                if (mode != ChangeMode.LAYOUT) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in ChangeMode.entries) {
                        if (choice == ChangeMode.ATTACH && spec.details != null) continue
                        if (choice == ChangeMode.AUTOMATION && spec.details == null) continue
                        if (choice == ChangeMode.RELATED && spec.related.size >= MAX_RELATED_SCREENS) continue
                        FilterChip(selected = mode == choice, onClick = {
                            mode = choice
                            resetIssue()
                        }, enabled = enabled, label = { Text(choice.title) })
                    }
                }
                if (mode == ChangeMode.ADD || mode == ChangeMode.RENAME) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((option, label) in spec.screenLevels()) {
                            FilterChip(level == option, {
                                level = option
                                from = ""
                                resetIssue()
                            }, enabled = enabled, label = { Text(label) })
                        }
                    }
                }
                when (mode) {
                    ChangeMode.LAYOUT -> LinkedLayoutEditor(spec, panels, enabled, "Review changes",
                        change = { panels = it; resetIssue() }, submit = ::requestReview)
                    ChangeMode.AUTOMATION -> LinkedAutomationEditor(spec, enabled) {
                        focus.clearFocus()
                        resetIssue()
                        work.reviewLinkedEdit(app, it)
                    }
                    ChangeMode.CONNECTIONS -> LinkedConnectionEditor(spec, enabled) {
                        focus.clearFocus()
                        resetIssue()
                        work.reviewLinkedEdit(app, it)
                    }
                    ChangeMode.RULE -> {
                        if (spec.details != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((option, label) in spec.screenLevels().drop(1)) {
                                FilterChip(formulaLevel == option, { formulaLevel = option; resetIssue() },
                                    enabled = enabled, label = { Text(label) })
                            }
                        }
                        LinkedRuleEditor(spec, formulaLevel, enabled) {
                            focus.clearFocus()
                            resetIssue()
                            work.reviewLinkedEdit(app, LinkedEdit.Rule(formulaLevel, it))
                        }
                    }
                    ChangeMode.ATTACH -> LinkedDetailInputs(spec.children, draft, enabled) { draft = it }
                    ChangeMode.RELATED -> {
                        Text("Which records should have this list?", color = Mint)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((index, label) in spec.listNames()) FilterChip(owner == index, { owner = index; resetIssue() },
                                enabled = enabled, label = { Text(label) })
                        }
                        LinkedDetailInputs(spec.listNames().getValue(owner), list, enabled, related = true) { list = it }
                    }
                    ChangeMode.REQUEST -> {
                        Text("Describe one change. I’ll ask for missing details and show how it affects saved records before you approve.",
                            color = Soft, lineHeight = 22.sp)
                        OutlinedTextField(command, { if (it.length <= 512) command = it }, label = { Text("Change request") },
                            enabled = enabled, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        val field = spec.childFields.first().name
                        val next = listOf("label", "title", "description", "name", "item", "service", "reference")
                            .first { key -> spec.childFields.none { it.name == key } }
                        Text("Try “Rename $field to $next in ${spec.children}” or “Add notes”.", color = Soft, lineHeight = 22.sp)
                        if (spec.details != null) {
                            Text("To change a total, name its screen and use decimal fields from that screen.", color = Soft)
                        }
                    }
                    ChangeMode.ADD -> {
                        OutlinedTextField(name, { if (it.length <= 24) name = it }, label = { Text("Field name") },
                            enabled = enabled, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("Use lowercase letters, numbers and underscores. Start with a letter.", color = Soft)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (choice in listOf(ArgumentType.TEXT, ArgumentType.DECIMAL, ArgumentType.DATE)) {
                                FilterChip(type == choice, { if (type != choice) { type = choice; value = "" } }, enabled = enabled,
                                    label = { Text(choice.name.lowercase().replaceFirstChar(Char::uppercaseChar)) })
                            }
                        }
                        OutlinedTextField(value, { if (it.length <= MAX_ITEM_LENGTH) value = it },
                            label = { Text("Initial value for existing records") }, enabled = enabled,
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        if (type == ArgumentType.DATE) Text("Use YYYY-MM-DD.", color = Soft)
                    }
                    ChangeMode.RENAME -> {
                        Text("Choose a field", color = Soft)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (field in spec.fieldsAt(level)) {
                                FilterChip(from == field.name, { from = field.name }, enabled = enabled,
                                    label = { Text(field.name + " (" + field.type.name.lowercase() + ")") })
                            }
                        }
                        OutlinedTextField(to, { if (it.length <= 24) to = it }, label = { Text("New field name") },
                            enabled = enabled, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    }
                    ChangeMode.FORMULA -> {
                        if (spec.details != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((option, label) in spec.screenLevels().drop(1)) {
                                FilterChip(formulaLevel == option, { formulaLevel = option; resetIssue() },
                                    enabled = enabled, label = { Text(label) })
                            }
                        }
                        val decimals = formulaPair.childFields.filter { it.type == ArgumentType.DECIMAL }
                        Text(if (decimals.isEmpty()) "Add a decimal field to ${formulaPair.children} first."
                            else "Use ${decimals.joinToString { it.name }} with +, -, *, / or parentheses. Clear the formula to remove the total.",
                            color = Soft)
                        OutlinedTextField(formula, { if (it.length <= 120) formula = it }, label = { Text("Calculation") },
                            enabled = enabled, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    }
                }
                if (mode != ChangeMode.LAYOUT && mode != ChangeMode.RULE && mode != ChangeMode.CONNECTIONS && mode != ChangeMode.AUTOMATION)
                    ToolButton("Review changes", enabled, primary = true) { requestReview() }
            }
            ToolButton("Cancel", enabled) { close() }
        }
    }
}

@Composable
private fun LinkedEditQuestion(turn: LinkedEditConversation, enabled: Boolean, submit: (String) -> Unit) {
    ToolCard {
        Text(turn.summary, color = Mint, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
        if (turn.question == EditQuestion.DEFAULT) {
            var reply by remember(turn) { mutableStateOf("") }
            OutlinedTextField(reply, { if (it.length <= MAX_ITEM_LENGTH + 2) reply = it },
                label = { Text("Value for existing records") }, singleLine = true, enabled = enabled,
                modifier = Modifier.fillMaxWidth())
            ToolButton("Review changes", enabled && reply.isNotBlank(), primary = true) { submit(reply) }
        } else for (choice in turn.choices) ToolButton(choice, enabled) { submit(choice) }
    }
}

@Composable
private fun LinkedChangeSummary(review: LinkedRevision) {
    val before = requireNotNull(review.before.definition.linked)
    val after = requireNotNull(review.after.linked)
    val level = review.edit.target
    val target = after.screenLevels().single { it.first == level }.second
    val previousFormula = if (level == LinkedLevel.DETAILS) before.details?.formula else before.formula
    val nextFormula = if (level == LinkedLevel.DETAILS) after.details?.formula else after.formula
    ToolCard {
        Text(review.before.definition.title, color = White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        Text("Version ${review.before.revision} → ${review.before.revision + 1}", color = Mint)
        when (val edit = review.edit) {
            is LinkedEdit.Layout -> {
                Text(if (after.presentation.isEmpty()) "Restore the original layout" else "New screen and field order", color = White)
                Text("Your records, totals and links stay the same.", color = Soft)
                LinkedLayoutSummary(after)
            }
            is LinkedEdit.Automation -> {
                Text(if (edit.automation == null) "Remove automation" else "Local automation", color = White)
                Detail("Previous automation", before.automation?.describe(before) ?: "None")
                Detail("New automation", after.automation?.describe(after) ?: "None")
                Text(if (after.automation == null) "All records and past activity stay in this app."
                    else "This saves the design only. Open Automation to allow it on this device. Existing records stay as they are.",
                    color = Soft, lineHeight = 22.sp)
            }
            is LinkedEdit.Chart -> {
                Text(if (edit.chart == null) "Remove chart" else "Dashboard chart", color = White)
                val old = before.charts.getOrNull(edit.index)
                if (old != null) Detail("Previous chart", old.name + " · " + old.describe(before))
                edit.chart?.let { Detail(it.name, it.describe(after)) }
                Text("This changes the dashboard in this app. All source records stay in place.", color = Soft)
            }
            is LinkedEdit.MoveChart -> Detail("Chart order", after.charts.joinToString(" → ") { it.name })
            is LinkedEdit.Reference -> {
                Text("Extra link from ${before.children} to ${before.parents}", color = White)
                Detail("Previous link", before.reference ?: "None")
                Detail("New link", edit.label ?: "None")
                Text("Each record keeps its original owner. Choose a second record separately on each entry.", color = Soft)
            }
            is LinkedEdit.Rollup -> {
                Text("Cross-screen total", color = White)
                Detail("Previous calculation", before.rollup?.describe(before) ?: "None")
                Detail("New calculation", edit.calculation?.describe(after) ?: "None")
                Text("The total updates when you save a record. Each entry counts once under its original owner.", color = Soft)
            }
            is LinkedEdit.Offer -> {
                val discount = requireNotNull(after.rule)
                Text("Repeat discount · $target", color = White)
                Detail("New rule", discount.describe())
                Text("Existing totals become the Net value of each record. No past price or invoice changes. " +
                    "Each ${before.parents} record has its own count. Future matches use the new rule, including edits to a price or status.",
                    color = Soft, lineHeight = 22.sp)
                val charts = after.charts.filter { it !in before.charts }
                if (charts.isNotEmpty()) Detail("Charts switching to Net", charts.joinToString { it.name })
                if (before.rollup != after.rollup) Detail("Updated total", requireNotNull(after.rollup).describe(after))
                if (after.automation != null) Detail("Automation", after.automation.describe(after))
            }
            is LinkedEdit.Rule -> {
                Text("$target · business rule", color = White)
                Detail("Previous rule", before.ruleAt(level)?.describe() ?: "None")
                Detail("New rule", edit.rule?.describe() ?: "None")
                Text("Count matches in saved order for each ${if (level == LinkedLevel.CHILDREN) before.parents else before.children} record. New entries and changes to the source or condition use the current rule. Past entries keep their amounts.", color = Soft)
            }
            is LinkedEdit.Add -> {
                Text("Add ${edit.field.name} (${edit.field.type.name.lowercase()}) to $target", color = White)
                Detail("Initial value", edit.initial)
            }
            is LinkedEdit.Rename -> Text("Rename ${edit.from} to ${edit.to} in $target", color = White)
            is LinkedEdit.Formula -> Text("Change the total for $target", color = White)
            is LinkedEdit.Related -> {
                val list = edit.screen
                Text("Add ${list.label} under ${before.listNames().getValue(list.owner)}", color = White)
                for (field in list.fields) Detail(field.name.linkedCaption(), field.type.name.lowercase())
                list.formula?.let { Detail("Total per owner", it) }
                Text("Each owner starts with an empty list. This keeps existing totals separate.", color = Soft)
            }
            is LinkedEdit.Attach -> {
                Text("Add $target under ${before.children}", color = White)
                Text("Each existing record in ${before.children} starts with an empty list.", color = Soft)
                for (field in edit.details.fields) Detail(field.name.linkedCaption(), field.type.name.lowercase())
            }
        }
        Detail("Affected records", review.affected.toString())
        if (review.edit is LinkedEdit.Layout || review.edit is LinkedEdit.Related || review.edit is LinkedEdit.Rule ||
            review.edit is LinkedEdit.Reference || review.edit is LinkedEdit.Rollup ||
            review.edit is LinkedEdit.Chart || review.edit is LinkedEdit.MoveChart || review.edit is LinkedEdit.Automation)
            return@ToolCard
        HorizontalDivider(color = Hairline)
        Detail("Previous formula", previousFormula ?: "None")
        Detail("New formula", nextFormula ?: "None")
        Text("Across all ${if (level == LinkedLevel.DETAILS) target else before.children}", color = Soft)
        Detail("Previous total", review.oldTotal ?: "None")
        Detail("New total", review.newTotal ?: "None")
    }
    if (before.automation != null && review.edit !is LinkedEdit.Automation)
        Text("Automation will be off in the new version. Review it again before allowing it.", color = Mint)
    Text("Existing records keep their links. If this app has a Home card or count widget, select the updated version again to show its count.",
        color = Soft, lineHeight = 22.sp)
}
