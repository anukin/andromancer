package dev.andromancer.launcher

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.*

internal fun dashboardTool(input: String): LocalTool? = when (input.trim().lowercase().trimEnd('?', '!', '.')) {
    "show dashboard", "show my dashboard", "dashboard" -> DashboardTool(edit = false)
    "edit dashboard", "edit my dashboard", "customize home", "personalize home" -> DashboardTool()
    else -> null
}

/** Home only reads the reviewed projections. Unavailable revisions never supply a number. */
@Composable
internal fun HomeDashboard(work: Workspace) {
    var values by remember(work, work.apps) { mutableStateOf(emptyList<HomeValue>()) }
    var problem by remember(work) { mutableStateOf(false) }
    val edit = { work.showTool(DashboardTool()) }
    LaunchedEffect(work, work.apps, work.saving) {
        if (work.saving) return@LaunchedEffect
        try {
            problem = false
            do {
                val today = LocalDate.now()
                values = withContext(Dispatchers.IO) { work.store.dashboard(today) }
                if (values.none { it.card.source.homeMetric() == HomeMetric.TODAY }) break
                do { delay(30_000L) } while (today == LocalDate.now())
            } while (isActive)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: RuntimeException) {
            values = emptyList()
            problem = true
        }
    }
    if (problem) ToolButton("Check dashboard settings", !work.saving, click = edit)
    else if (values.isNotEmpty()) DashboardStrip(values, work::openHomeCard, edit)
}

internal class DashboardTool(private val edit: Boolean = true) : LocalTool {
    private var cards by mutableStateOf<List<HomeCard>?>(null)
    private var all by mutableStateOf<List<HomeValue>?>(null)
    private var saved by mutableStateOf(false)

    @Composable override fun Screen(work: Workspace) {
        val owner = this
        val close = { work.showTool(null) }
        val reopen = { work.showTool(DashboardTool()) }
        val original = cards
        val values = all
        when {
            saved -> ToolPage("Dashboard saved", work, close) {
                Text(if (original.isNullOrEmpty()) "All dashboard cards are hidden." else
                    "Your selected totals appear on Andromancer Home.", color = Mint)
                Text("Your Android widgets are unchanged.", color = Soft)
                ToolButton("Done", primary = true, click = close)
            }
            values != null -> ToolPage("Dashboard", work, close) {
                if (values.isEmpty()) Text("Choose a few apps to see their totals on Andromancer Home.",
                    color = Soft, lineHeight = 22.sp)
                for ((card, value) in values) ToolCard {
                    Text(card.source.label(), color = White)
                    Detail(card.source.homeMetric()?.label ?: "Unavailable", value?.toString() ?: "Unavailable")
                    if (value == null) Text("Remove this version and select the updated app.", color = Soft)
                }
                ToolButton("Edit dashboard", primary = true, click = reopen)
            }
            original != null -> DashboardEditor(work, original, { next ->
                work.toolAccess(owner, { work.store.saveHomeCards(original, next) }) {
                    cards = it
                    saved = true
                }
            }, close)
            else -> ToolPage("Dashboard", work) {
                LaunchedEffect(owner) {
                    if (edit) work.toolAccess(owner, { work.store.homeCards() }) { cards = it }
                    else work.toolAccess(owner, { work.store.dashboard(LocalDate.now()) }) { all = it }
                }
            }
        }
    }
}
