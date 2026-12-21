package dev.andromancer.launcher

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

private fun SavedDesign.versionLabel() = label() + " · Version " + revision
private fun String.fieldTitle() = replace('_', ' ').replaceFirstChar { it.uppercase() }

internal object ToolMenu : LocalTool {
    @Composable override fun Screen(work: Workspace) {
        ToolPage("Tools", work) {
            ToolButton("Design linked app") { work.showTool(LinkedTool()) }
            ToolButton("Dashboard") { work.showTool(DashboardTool()) }
            ToolButton("Routines") { work.showTool(RoutineTool()) }
            ToolButton("Backups") { work.showTool(BackupTool()) }
            ToolButton("Business preferences") { work.showTool(BusinessTool()) }
            ToolCard {
                Text("Connect two saved apps", color = White)
                Text("Choose the fields to copy, then approve each new entry.", color = Soft)
                ToolButton("Workflows", primary = true) { work.showTool(WorkflowTool()) }
            }
        }
    }
}

private sealed interface WorkflowPage {
    data object ListLinks : WorkflowPage
    data class Editor(val source: SavedDesign?, val target: SavedDesign?, val name: String) : WorkflowPage
    data class Position(val link: Workflow, val initial: String) : WorkflowPage
    data class Review(val draft: WorkflowDraft) : WorkflowPage
    data class Forget(val link: Workflow) : WorkflowPage
    data class Receipt(val title: String, val message: String) : WorkflowPage
}

internal fun workflowCommand(input: String): LocalTool? = when (val command = workflowIntent(input)) {
    null -> null
    is WorkflowIntent.Invalid -> LocalNotice("Check the workflow", command.message)
    else -> WorkflowTool(command)
}

internal class WorkflowTool(private val intent: WorkflowIntent = WorkflowIntent.Manage) : LocalTool {
    private var links by mutableStateOf(emptyList<Workflow>())
    private var apps by mutableStateOf(emptyList<SavedDesign>())
    private var page by mutableStateOf<WorkflowPage?>(null)
    private var issue by mutableStateOf<String?>(null)
    private var disposed = false

    override fun dispose() {
        disposed = true
        (page as? WorkflowPage.Review)?.draft?.revoke()
        page = null
        links = emptyList()
    }

    private fun go(next: WorkflowPage) {
        issue = null
        (page as? WorkflowPage.Review)?.draft?.revoke()
        page = next
    }

    private fun active(link: Workflow) = link.source in apps && link.target in apps

    private fun load(work: Workspace, request: WorkflowIntent) {
        work.toolAccess(this@WorkflowTool, { work.store.designs() to work.store.allWorkflows() }) { (catalog, existing) ->
            if (disposed) return@toolAccess
            apps = catalog
            links = existing
            go(WorkflowPage.ListLinks)
            when (request) {
                is WorkflowIntent.Connect -> {
                    val source = apps.singleOrNull { it.definition.title.equals(request.source, true) }
                    val target = apps.singleOrNull { it.definition.title.equals(request.target, true) }
                    if (source == null || target == null || source.workflowFieldsFor(target).isEmpty()) {
                        issue = "Choose two different saved entry apps. Each title must match one app."
                    } else go(WorkflowPage.Editor(source, target, request.name))
                }
                is WorkflowIntent.Run -> {
                    val chosen = existing.singleOrNull { active(it) && it.name.equals(request.name, true) }
                    if (chosen == null) issue = "Choose a saved workflow with two current app designs."
                    else go(WorkflowPage.Position(chosen, request.position.toString()))
                }
                else -> Unit
            }
        }
    }

    @Composable override fun Screen(work: Workspace) {
        LaunchedEffect(this) { if (page == null && !disposed) load(work, intent) }
        val close = { work.showTool(null) }
        val list = { work.showTool(WorkflowTool()) }
        val here = page
        when (here) {
            null -> ToolPage("Opening workflows", work) { Text("Checking app designs…", color = Soft) }
            is WorkflowPage.ListLinks -> ToolPage("Workflows", work, { work.showTool(ToolMenu) }, issue ?: work.error) {
                Text("Copy one entry between apps. Each run needs your approval.", color = Soft)
                ToolButton("New workflow", !work.saving, primary = true) { go(WorkflowPage.Editor(null, null, "")) }
                if (links.isEmpty()) Text("Try “Connect Quotes to Jobs as Book job”.", color = Soft)
                for (link in links) ToolCard {
                    Text(link.name, color = Mint)
                    Text(link.source.versionLabel() + "\n→ " + link.target.versionLabel(), color = White)
                    if (active(link)) ToolButton("Run " + link.name) { go(WorkflowPage.Position(link, "")) }
                    else Text("An app design changed. Create a new mapping to run it again.", color = Soft)
                    ToolButton("Forget " + link.name + " · #" + link.id) { go(WorkflowPage.Forget(link)) }
                }
            }
            is WorkflowPage.Editor -> WorkflowEditor(apps, here.source, here.target, here.name, work.saving,
                work.error, { name, from, to, fields, fixed ->
                    work.toolAccess(this@WorkflowTool, { work.store.saveWorkflow(name, from, to, fields, fixed) }) { saved ->
                        go(WorkflowPage.Receipt("Workflow saved", "Try “Run " + saved.name +
                            " for entry 1”. You can also run it from Tools. No records have been copied."))
                    }
                }, close)
            is WorkflowPage.Position -> ToolPage("Run " + here.link.name, work, list) {
                val link = here.link
                var number by remember(here) { mutableStateOf(here.initial) }
                ToolCard {
                    Detail("From", link.source.versionLabel())
                    Detail("To", link.target.versionLabel())
                    Detail("Read once", link.mapping.values.distinct().joinToString { it.fieldTitle() })
                }
                Text("Enter the source entry number in the original order, starting at 1. A search or sort does not change it.", color = Soft)
                OutlinedTextField(number, { number = it }, label = { Text("Entry number") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !work.saving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                val position = number.toIntOrNull()
                ToolButton("Allow once and preview", !work.saving && position != null && position in 1..MAX_STORED_ROWS, true) {
                    if (position != null) work.toolAccess(this@WorkflowTool, { work.store.reviewWorkflow(link, position) }) {
                        go(WorkflowPage.Review(it))
                    }
                }
            }
            is WorkflowPage.Review -> {
                val draft = here.draft
                val link = draft.link
                fun change() {
                    work.showTool(WorkflowTool(WorkflowIntent.Run(link.name, draft.position)))
                }
                ToolPage("Review copy", work, ::change) {
                    Text(link.name, color = Mint)
                    ToolCard {
                        Text("Read · Entry " + draft.position, color = Mint)
                        Text(link.source.versionLabel(), color = White)
                        draft.values.forEach { (field, value) -> Detail(field.fieldTitle(), value) }
                    }
                    ToolCard {
                        Text("Add one entry", color = Mint)
                        Text(link.target.versionLabel(), color = White)
                        draft.line.forEach { (field, value) -> Detail(field.fieldTitle(), value) }
                    }
                    Text("The source stays unchanged. This workflow can copy that entry only once.", color = Soft)
                    if (work.error == null) ToolButton("Confirm copy", !work.saving, true) {
                        if (page === here) work.toolAccess(this@WorkflowTool, {
                            work.store.confirmWorkflow(draft)
                            work.publishHome()
                        }) { published ->
                            go(WorkflowPage.Receipt("Entry copied", "Added one entry to " +
                                link.target.label() + ". The original stays in " + link.source.label() + "." + work.publicationNote(published)))
                        }
                    }
                    ToolButton("Change entry", !work.saving, click = ::change)
                }
            }
            is WorkflowPage.Forget -> ToolPage("Forget workflow?", work, list) {
                val link = here.link
                ToolCard {
                    Text(link.name, color = White)
                    Text(link.source.versionLabel() + "\n→ " + link.target.versionLabel(), color = Soft)
                }
                Text("Removes this mapping and its copy history. Both apps keep every entry. A new workflow can copy those entries again.", color = Soft)
                ToolButton("Forget workflow", !work.saving) {
                    work.toolAccess(this@WorkflowTool, { work.store.forgetWorkflow(link) }) {
                        go(WorkflowPage.Receipt("Workflow forgotten", "Both apps kept their entries."))
                    }
                }
            }
            is WorkflowPage.Receipt -> ToolPage(here.title, work) {
                ToolCard { Text(here.message, color = White) }
                ToolButton("Done", primary = true, click = close)
                ToolButton("See workflows", click = list)
            }
        }
    }
}
