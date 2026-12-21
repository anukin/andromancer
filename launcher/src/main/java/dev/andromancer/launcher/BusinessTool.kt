package dev.andromancer.launcher

import androidx.compose.material3.Text
import androidx.compose.runtime.*

internal fun PreferredBook.matches(design: SavedDesign) =
    design.id == id && design.revision == revision && design.definition.appointments != null

internal fun BusinessSettings.describe(apps: List<SavedDesign>) = buildList {
    hours?.let { add("New books · " + bookingTime(it.opens) + "–" + bookingTime(it.closes) + " · " + it.minutes + " min") }
    book?.let { target ->
        add("Preferred book · " + (apps.singleOrNull { target.matches(it) }?.label() ?: "Changed · choose again"))
    }
    rates.forEach { add("Service · " + it.service + " · " + bookMoney(it.cents)) }
}.joinToString("\n").ifEmpty { null }

internal fun BusinessSettings.propose(command: BusinessCommand, apps: List<SavedDesign>): BusinessSettings? =
    when (command) {
        BusinessCommand.Show -> null
        is BusinessCommand.Rate -> copy(rates = rates.filterNot {
            it.service.equals(command.rate.service, ignoreCase = true)
        } + command.rate)
        is BusinessCommand.Book -> {
            val book = requireNotNull(apps.singleOrNull {
                it.definition.appointments != null && it.definition.title.equals(command.title, true)
            }) { "Choose one appointment book under Tools → Business preferences." }
            copy(book = PreferredBook(book.id, book.revision))
        }
        is BusinessCommand.Hours -> copy(hours = command.hours)
        BusinessCommand.ForgetHours -> copy(hours = null)
        BusinessCommand.ForgetBook -> copy(book = null)
        BusinessCommand.ForgetAll -> BusinessSettings()
        is BusinessCommand.ForgetRate -> copy(rates = rates.filterNot { it.service.equals(command.service, true) })
        is BusinessCommand.Invalid -> throw IllegalArgumentException(command.message)
    }

internal fun businessTool(input: String): LocalTool? = when (val command = businessCommand(input)) {
    null -> null
    is BusinessCommand.Invalid -> LocalNotice("Check the preference", command.message)
    else -> BusinessTool(command)
}

internal class BusinessTool(private val request: BusinessCommand = BusinessCommand.Show) : LocalTool {
    private var original by mutableStateOf<BusinessSettings?>(null)
    private var proposed by mutableStateOf<BusinessSettings?>(null)
    private var saved by mutableStateOf<BusinessSettings?>(null)

    @Composable override fun Screen(work: Workspace) {
        val close = { work.showTool(null) }
        LaunchedEffect(this) {
            if (original == null) work.toolAccess(this@BusinessTool, {
                val prefs = work.business.read()
                prefs to prefs.propose(request, work.store.designs())
            }) { (before, after) ->
                original = before
                proposed = after
            }
        }
        val before = original
        val after = saved
        when {
            after != null -> ToolPage("Preferences saved", work) {
                ToolCard {
                    Text(after.describe(work.apps) ?: "No saved business preferences.", color = White)
                    Text("Existing books and visits are unchanged.", color = Soft)
                }
                ToolButton("Done", primary = true, click = close)
            }
            before == null -> ToolPage("Business preferences", work) {
                if (work.error == null) Text("Reading settings…", color = Soft)
                else ToolButton("Open preferences") { work.showTool(BusinessTool()) }
            }
            proposed == before -> ToolPage("No changes needed", work) {
                Text("These settings already match your request.", color = White)
                ToolButton("Open preferences") { work.showTool(BusinessTool()) }
            }
            else -> BusinessEditor(work, before, proposed, { change ->
                work.toolAccess(this@BusinessTool, {
                    work.business.save(before, change, work.store.designs())
                    change
                }) { saved = it }
            }, close)
        }
    }
}
