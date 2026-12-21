package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface BookDialog {
    data class Person(val profile: Profile?, val book: Boolean = false) : BookDialog
    data class Slot(val profile: Profile?, val existing: Visit? = null) : BookDialog
    data class Details(val visit: Visit) : BookDialog
    data class Finish(val visit: Visit, val outcome: VisitStatus) : BookDialog
}

@Composable
internal fun <T : Any> bookRead(work: Workspace, app: SavedApp, vararg keys: Any?, read: AppointmentStore.() -> T): T? {
    val result = pageRead(app, *keys) {
        withContext(Dispatchers.IO) { AppointmentStore(work.store, app).read() }
    }
    result.Status()
    return result.value
}

@Composable
internal fun NativeBookPanel(
    panel: BookPanel, style: BookStyle, enabled: Boolean, action: (Int) -> Unit,
) {
    val spacing = if (style.compact) 6.dp else 12.dp
    val frame = if (style.cards) Modifier.background(Panel, RoundedCornerShape(20.dp)).padding(spacing + 6.dp)
        else Modifier
    Column(Modifier.fillMaxWidth().then(frame), verticalArrangement = Arrangement.spacedBy(spacing)) {
        Text(panel.title, color = White, style = MaterialTheme.typography.titleLarge)
        Text(panel.detail, color = Soft)
        panel.action?.let {
            Button(onClick = { action(0) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(it) }
        }
    }
    panel.rows.forEachIndexed { i, row ->
        HorizontalDivider(color = Soft.copy(alpha = .18f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
            Column(Modifier.weight(1f)) {
                Text(row.name, color = White, fontWeight = FontWeight.Medium)
                Text(row.detail, color = Soft)
            }
            TextButton(onClick = { action(i + 1) }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = row.description }) { Text(row.action) }
        }
    }
}

@Composable
internal fun AppointmentScreen(
    work: Workspace, design: Definition, preview: Boolean,
    style: BookStyle = BookStyle.default(design), active: Boolean = true,
    body: @Composable (BookPanel, Boolean, (Int) -> Unit) -> Unit = { panel, enabled, send ->
        NativeBookPanel(panel, style, enabled, send)
    },
) {
    val spec = requireNotNull(design.appointments)
    Title(design.title)
    if (preview) {
        style.pages.forEach { body(spec.sample(it, work.today), false) {} }
        return
    }
    val app = work.current ?: return
    key(app.id, app.revision, style) {
        var page by remember { mutableStateOf(style.pages.first()) }
        var selected by remember { mutableStateOf<LocalDate?>(null) }
        val day = selected ?: spec.daysFrom(work.today)
        var search by remember { mutableStateOf("") }
        var profile by remember { mutableStateOf<Profile?>(null) }
        var attendance by remember { mutableStateOf(spec.attendance) }
        var offset by remember { mutableIntStateOf(0) }
        var dialog by remember { mutableStateOf<BookDialog?>(null) }
        var calendar by remember { mutableStateOf(false) }
        val enabled = active && !work.saving && work.deleteReview == null && dialog == null
        fun show(next: BookDialog?) {
            work.dismissBookError()
            dialog = next
        }
        fun go(next: BookPage, person: Profile? = null) {
            page = next
            offset = 0
            calendar = false
            profile = person
            search = ""
            show(null)
        }
        fun select(date: LocalDate) {
            selected = date
            offset = 0
        }

        val now = work.bookMinute
        val reminders = bookRead(work, app, now) { listOfNotNull(reminder(now)) }
        reminders?.firstOrNull()?.let { reminder ->
            TextButton(enabled = enabled, onClick = { go(BookPage.DAY); select(reminder.day) }) {
                Text(reminder.label(now))
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            style.pages.forEachIndexed { index, next ->
                SegmentedButton(selected = page == next, onClick = { go(next) },
                    enabled = enabled, icon = {}, shape = SegmentedButtonDefaults.itemShape(index, style.pages.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = Mint.copy(alpha = .14f), activeContentColor = Mint,
                        activeBorderColor = Mint.copy(alpha = .52f), inactiveBorderColor = Soft.copy(alpha = .38f),
                        inactiveContentColor = Soft,
                    )) {
                    Text(spec.label(next))
                }
            }
        }
        when (page) {
            BookPage.DAY -> {
                val agenda = bookRead(work, app, day, offset) { day(day, offset) }
                BookDate(day, enabled, monthly = false, toggle = { calendar = !calendar }, change = ::select)
                if (calendar) {
                    MonthPicker(day, agenda?.marked.orEmpty(), enabled) { selected ->
                        if (YearMonth.from(selected) == YearMonth.from(day)) calendar = false
                        select(selected)
                    }
                }
                if (agenda != null) {
                    body(agenda.panel(spec, day, now), enabled) { position ->
                        if (position == 0) {
                            if (app.bookCounts?.people == 0) show(BookDialog.Person(null, true))
                            else show(BookDialog.Slot(null))
                        } else agenda.visits.rows.getOrNull(position - 1)?.let { show(BookDialog.Details(it)) }
                    }
                    if (agenda.visits.rows.isEmpty()) Text("No appointments on this day.", color = Soft)
                    BookPages(offset, agenda.visits.more, enabled) { offset = it }
                }
            }
            BookPage.PEOPLE -> {
                val person = profile
                if (person == null) {
                    BookSearch(spec, search, enabled) { search = it; offset = 0 }
                    val people = bookRead(work, app, search, offset) { profiles(search, offset) }
                    if (people != null) {
                        val rows = people.rows.map { BookLine(it.label, it.note.ifEmpty { "View appointments" }, "Open") }
                        body(BookPanel(spec.label(page), if (rows.isEmpty()) "No profiles to show."
                            else "Choose a profile to see its visits.", "Add ${spec.type.person.lowercase()}", rows),
                            enabled) { index ->
                            if (index == 0) show(BookDialog.Person(null))
                            else people.rows.getOrNull(index - 1)?.let { go(BookPage.PEOPLE, it) }
                        }
                        BookPages(offset, people.more, enabled) { offset = it }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = enabled, onClick = { go(BookPage.PEOPLE) }) { Text("All profiles") }
                        TextButton(enabled = enabled, onClick = { show(BookDialog.Person(person)) }) { Text("Edit profile") }
                    }
                    val history = bookRead(work, app, person.id, offset) { history(person.id, offset) }
                    if (history != null) {
                        body(BookPanel(person.label, person.note.ifEmpty { "Appointment history" },
                            "Book appointment", history.rows.map { it.line(true) }), enabled) { index ->
                            if (index == 0) show(BookDialog.Slot(person))
                            else history.rows.getOrNull(index - 1)?.let { show(BookDialog.Details(it)) }
                        }
                        if (history.rows.isEmpty()) Text("No appointments yet.", color = Soft)
                        BookPages(offset, history.more, enabled) { offset = it }
                    }
                }
            }
            BookPage.REPORTS -> {
                val month = YearMonth.from(day)
                BookDate(day, enabled, monthly = true, change = ::select)
                val report = bookRead(work, app, month) { report(month) }
                if (report != null) {
                    body(report.panel(attendance), enabled) { if (it == 0) attendance = !attendance }
                    BookingChart(report, attendance)
                }
            }
        }
        dialog?.let { current ->
            BookEditor(work, app, spec, current, day, ::show, { go(BookPage.PEOPLE, it) },
                { date -> go(BookPage.DAY); select(date) })
        }
    }
}

@Composable
private fun BookDate(
    day: LocalDate, enabled: Boolean, monthly: Boolean, toggle: () -> Unit = {}, change: (LocalDate) -> Unit,
) {
    val unit = if (monthly) "month" else "day"
    fun step(delta: Long) = if (monthly) day.plusMonths(delta) else day.plusDays(delta)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton(onClick = { change(step(-1)) }, enabled = enabled && step(-1).year >= 1,
            modifier = Modifier.semantics { contentDescription = "Previous $unit" }) {
            Text("‹", color = Mint, style = MaterialTheme.typography.headlineLarge)
        }
        if (monthly) Text(day.format(java.time.format.DateTimeFormatter.ofPattern("MMMM uuuu")), color = White,
            style = MaterialTheme.typography.titleMedium)
        else TextButton(onClick = toggle, enabled = enabled) { Text(day.bookLabel()) }
        IconButton(onClick = { change(step(1)) }, enabled = enabled && step(1).year <= 9999,
            modifier = Modifier.semantics { contentDescription = "Next $unit" }) {
            Text("›", color = Mint, style = MaterialTheme.typography.headlineLarge)
        }
    }
}

@Composable
internal fun BookSearch(spec: AppointmentSpec, search: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value = search, onValueChange = { if (it.length <= 80) change(it) },
        label = { Text("Find ${spec.type.person.lowercase()}") }, enabled = enabled,
        singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun BookPages(offset: Int, more: Boolean, enabled: Boolean, change: (Int) -> Unit) {
    if (offset == 0 && !more) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = enabled && offset > 0, onClick = { change(offset - BOOK_PAGE_SIZE) }) { Text("Previous") }
        Text("Page ${1 + offset / BOOK_PAGE_SIZE}", color = Soft)
        TextButton(enabled = enabled && more, onClick = { change(offset + BOOK_PAGE_SIZE) }) { Text("Next") }
    }
}

@Composable
private fun BookingChart(report: BookReport, attendance: Boolean) {
    fun measure(total: VisitTotals) = if (attendance) total.completed.toLong() else total.revenue
    fun label(value: Long) = if (attendance) value.toString() else bookMoney(value)
    val peak = report.periods.maxOf { measure(it.second) }
    Text(if (attendance) "Completed visits by week" else "Completed fees by week",
        color = White, style = MaterialTheme.typography.titleMedium)
    Text(if (peak == 0L) "No completed visits this month." else "Days of the month · 0 to ${label(peak)}", color = Soft)
    report.periods.forEach { (range, totals) ->
        val amount = measure(totals)
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${range.first}–${range.last}", modifier = Modifier.width(52.dp), color = Soft)
            Box(Modifier.weight(1f).height(10.dp).background(Panel, RoundedCornerShape(6.dp))) {
                if (amount > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(amount.toFloat() / peak.toFloat())
                    .background(Mint, RoundedCornerShape(6.dp)))
            }
            Text(label(amount), color = White, fontWeight = FontWeight.Medium)
        }
    }
}
