package dev.andromancer.launcher

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun routineTool(input: String): LocalTool? = when (val command = routineCommand(input)) {
    null -> null
    is RoutineCommand.Invalid -> LocalNotice("Check the routine", command.message)
    is RoutineCommand.Schedule -> RoutineTool(command)
    RoutineCommand.Manage -> RoutineTool()
}

private fun Routine.nextLabel(): String = next.atZone(zone).format(
    DateTimeFormatter.ofPattern("EEE, MMM d, uuuu · HH:mm", Locale.ENGLISH)) + " · " + zone.id

/** On resume or a time boundary, only inspect the schedule. Missed runs stay due until reviewed. */
@Composable
internal fun DueRoutine(work: Workspace) {
    var ready by remember(work, work.reminderEpoch) { mutableStateOf(false) }
    var failed by remember(work, work.reminderEpoch) { mutableStateOf(false) }
    LaunchedEffect(work, work.reminderEpoch) {
        try {
            val first = withContext(Dispatchers.IO) { work.store.routines().firstOrNull() } ?: return@LaunchedEffect
            while (true) {
                val remaining = first.next.toEpochMilli() - System.currentTimeMillis()
                if (remaining <= 0L) break
                delay(remaining.coerceAtMost(60_000L))
            }
            ready = true
        } catch (_: IllegalArgumentException) { failed = true }
        catch (_: IllegalStateException) { failed = true }
    }
    if (ready || failed) ToolButton(if (failed) "Check saved routines" else "Review due routines", !work.saving) {
        work.showTool(RoutineTool())
    }
}

private sealed interface RoutinePage {
    data object Loading : RoutinePage
    data object ListAll : RoutinePage
    data class Edit(val preset: RoutineCommand.Schedule?, val original: Routine? = null) : RoutinePage
    data class Save(val review: Routine) : RoutinePage
    data class Created(val routine: Routine) : RoutinePage
    data class Read(val routine: Routine, val started: ZonedDateTime) : RoutinePage
    data class Answer(val result: RoutineResult) : RoutinePage
    data class Cancel(val routine: Routine) : RoutinePage
    data object Cancelled : RoutinePage
}

internal class RoutineTool(start: RoutineCommand.Schedule? = null) : LocalTool {
    private var page by mutableStateOf<RoutinePage>(start?.let { RoutinePage.Edit(it) } ?: RoutinePage.Loading)
    private var items by mutableStateOf(emptyList<Routine>())
    private var permit: RoutinePermit? = null

    override fun dispose() {
        permit?.revoke()
        permit = null
        items = emptyList()
        page = RoutinePage.Loading
    }

    @Composable override fun Screen(work: Workspace) {
        val list = { work.showTool(RoutineTool()) }
        val close = { work.showTool(null) }
        val stop = !work.saving
        val owner = this
        when (val here = page) {
            RoutinePage.Loading -> ToolPage("Routines", work) {
                LaunchedEffect(owner) {
                    work.toolAccess(owner, { work.store.routines() }) {
                        items = it
                        page = RoutinePage.ListAll
                    }
                }
            }
            RoutinePage.ListAll -> ToolPage("Routines", work, { work.showTool(ToolMenu) }) {
                ToolButton("New routine", stop, true) { page = RoutinePage.Edit(null) }
                var now by remember(items) { mutableStateOf(Instant.now()) }
                LaunchedEffect(items) {
                    while (true) {
                        val until = items.firstOrNull { it.next.isAfter(now) }?.next ?: return@LaunchedEffect
                        delay((until.toEpochMilli() - now.toEpochMilli()).coerceIn(1L, 60_000L))
                        now = Instant.now()
                    }
                }
                if (items.isEmpty()) Text("Try “Every evening show tomorrow’s appointments and unpaid invoices”.", color = Soft)
                for (item in items) ToolCard {
                    val due = item.due(now)
                    Text(item.description, color = White)
                    Text(item.time.label(), color = Mint)
                    Text((if (due) "Due since " else "Next · ") + item.nextLabel(), color = Soft)
                    if (item.current(work.apps)) {
                        ToolButton((if (due) "Review now" else "Preview now") + " · #" + item.id, stop, due) {
                            page = RoutinePage.Read(item, ZonedDateTime.now(item.zone))
                        }
                    } else Text("A design changed. Create a new routine to use that version.", color = Soft)
                    ToolButton("Cancel routine · #" + item.id, stop) { page = RoutinePage.Cancel(item) }
                }
            }
            is RoutinePage.Edit -> RoutineEditor(work, here.preset, here.original, { time, book, invoices ->
                page = RoutinePage.Save(planRoutine(time, book, invoices, ZonedDateTime.now()))
            }, list)
            is RoutinePage.Save -> ToolPage("Review routine", work, list) {
                val item = here.review
                RoutineDetails(item)
                Text("The reminder appears on Andromancer Home at the scheduled time or when you next open it. " +
                    "You approve each read. No notification or message is sent.", color = Soft)
                ToolButton("Save routine", stop, true) {
                    work.toolAccess(owner, { work.store.addRoutine(item, ZonedDateTime.now()) }) {
                        page = RoutinePage.Created(it)
                    }
                }
                ToolButton("Change schedule", stop) {
                    page = RoutinePage.Edit(RoutineCommand.Schedule(item.time, item.book != null, item.invoices != null), item)
                }
            }
            is RoutinePage.Created -> ToolPage("Routine saved", work) {
                RoutineDetails(here.routine)
                ToolButton("See routines", stop, true, list)
                ToolButton("Done", click = close)
            }
            is RoutinePage.Cancel -> ToolPage("Cancel routine?", work, list) {
                RoutineDetails(here.routine)
                Text("This removes only the schedule. Saved apps keep their data.", color = Soft)
                ToolButton("Confirm cancellation", stop) {
                    work.toolAccess(owner, { work.store.cancelRoutine(here.routine) }) { page = RoutinePage.Cancelled }
                }
            }
            RoutinePage.Cancelled -> ToolPage("Routine cancelled", work) {
                Text("Your saved records are unchanged.", color = Soft)
                ToolButton("See routines", click = list)
                ToolButton("Done", primary = true, click = close)
            }
            is RoutinePage.Read -> ToolPage("Review access", work, list) {
                val item = here.routine
                val today = here.started.toLocalDate()
                RoutineDetails(item, today.plusDays(1).bookLabel())
                Text("Only totals appear. Approving a due review sets its next date. An early preview keeps the scheduled time.", color = Soft)
                ToolButton("Allow once", stop && work.error == null, true) {
                    val access = RoutinePermit(item.book, item.invoices, today)
                    permit = access
                    work.toolAccess(owner, { work.store.runRoutine(item, access, Instant.now()) }) {
                        permit = null
                        page = RoutinePage.Answer(it)
                    }
                }
                ToolButton("Dismiss", stop, click = close)
            }
            is RoutinePage.Answer -> ToolPage("Routine summary", work) {
                val result = here.result
                val answer = result.answer
                answer.visits?.let { count ->
                    ToolCard {
                        Text("Appointments · " + answer.tomorrow.bookLabel(), color = Mint)
                        Detail(requireNotNull(result.current.book).label(), count.toString())
                    }
                }
                answer.unpaidCount?.let { count ->
                    ToolCard {
                        Text("Unpaid · All dates", color = Mint)
                        Detail(requireNotNull(result.current.invoices).label(), requireNotNull(answer.amount))
                        Text(if (count == 1L) "1 unpaid line" else "$count unpaid lines", color = Soft)
                    }
                }
                Text((if (result.advanced) "Next review · " else "Preview only · ") + result.current.nextLabel(), color = Soft)
                ToolButton("Done", primary = true, click = close)
            }
        }
    }
}

@Composable
private fun RoutineDetails(item: Routine, date: String? = null) {
    ToolCard {
        Text(item.time.label(), color = Mint)
        if (date == null) Detail("Scheduled for", item.nextLabel())
        else Text(item.zone.id, color = Soft)
        item.book?.let { Detail("Appointment count · " + (date ?: "Tomorrow"), it.label() + " · Version " + it.revision) }
        item.invoices?.let { Detail("Unpaid total and line count · All dates", it.label() + " · Version " + it.revision) }
    }
}
