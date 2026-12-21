package dev.andromancer.launcher

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val LIST_PAGE = 8
internal val calculatorKeys = keypadRows.flatten() + "Clear"
private val shortDay = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)
private val agendaDay = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.ENGLISH)

/** Only the requested page crosses from SQLite into a local rendering session. */
internal data class RecordView(
    val filters: Record = emptyMap(), val editingFilters: Boolean = false,
    val day: LocalDate? = null, val page: RecordPage? = null,
    val groupOffset: Int? = null, val groups: Map<String, List<String>> = emptyMap(),
)

internal fun appSurface(
    design: Definition, data: AppData, preview: Boolean, today: LocalDate,
    overview: RecordOverview? = null, entering: Boolean = false, offset: Int = 0,
    timer: IntervalTimer? = null, item: String = "", view: RecordView = RecordView(), draft: Record = emptyMap(),
    layout: LayoutPlan? = null, readOnly: Boolean = false,
): AppSurface {
    val checked = validateDefinition(design)
    val saved = validateData(checked, data)
    val spec = checked.form
    layout?.checkFor(checked)
    return SurfaceBuilder(preview || readOnly, if (preview) emptyMap() else draft, layout).build {
        text(checked.title, "h2")
        when {
            checked.appointments != null -> {
                val style = bookStyle(checked, layout)
                style.pages.forEachIndexed { index, page ->
                    section(page.part()) {
                        bookPanel(checked.appointments.sample(page, today), style.cards, index)
                    }
                }
            }
            checked.kind == "counter" -> counter(checked, saved.count)
            checked.kind == "list" -> checklist(checked, saved.items, offset, item)
            spec?.mode == "keypad" -> keypad()
            spec?.mode == "timer" -> clock(timer ?: IntervalTimer(spec.workSeconds, spec.breakSeconds))
            else -> tracker(checked, saved, overview, today, entering, preview, view)
        }
    }
}

private fun SurfaceBuilder.counter(design: Definition, count: Int) {
    val content: SurfaceBuilder.() -> Unit = {
        section(LayoutPart.COUNT) {
            framed {
                column(center = true) {
                    text(count.toString(), "h1")
                    text("Count", "caption")
                }
            }
        }
        section(LayoutPart.BUTTONS) {
            framed {
                row {
                    if ("undo" in design.actions) {
                        button("Undo", AppEvent.Undo, "default", weight = 1, enabled = count > 0)
                    }
                    button("+1", AppEvent.Increment, weight = 2, enabled = count < MAX_COUNT, description = "Add one")
                }
            }
        }
    }
    if (layout == null) card(content) else content()
}

private fun SurfaceBuilder.checklist(design: Definition, items: List<String>, page: Int, draft: String) {
    val start = page.coerceIn(0, (items.lastIndex.coerceAtLeast(0) / LIST_PAGE) * LIST_PAGE)
    section(LayoutPart.ADD) {
        if (items.size < MAX_ITEMS) {
            row {
                input("value", "New item", draft, weight = 1)
                button("Add", AppEvent.Append, fields = listOf("value"))
            }
        } else text("List full", "caption")
    }
    section(LayoutPart.ITEMS) {
        if (items.isEmpty()) {
            text("No items yet", "caption")
            return@section
        }
        val end = minOf(start + LIST_PAGE, items.size)
        column {
            text(when {
                items.size > LIST_PAGE && start + 1 == end -> "$end of ${items.size} items"
                items.size > LIST_PAGE -> "${start + 1}–$end of ${items.size} items"
                items.size == 1 -> "1 item"
                else -> "${items.size} items"
            }, "caption")
            for (index in start until end) {
                if (layout?.cards != true) divider()
                framed {
                    row {
                        text(items[index], weight = 1)
                        if ("remove" in design.actions) {
                            button("Remove", AppEvent.RemoveItem, "borderless", index = index,
                                description = "Remove item ${index + 1}")
                        }
                    }
                }
            }
        }
        if (items.size > LIST_PAGE) row {
            button("Previous", AppEvent.Previous, "default", weight = 1, index = start - LIST_PAGE, enabled = start > 0)
            button("Next", AppEvent.Next, "default", weight = 1, index = end, enabled = end < items.size)
        }
    }
}

private fun SurfaceBuilder.keypad() {
    section(LayoutPart.RESULT) {
        panel {
            column(end = true) {
                text("Result", "caption", liveKey = "pending")
                text("0", "h1", liveKey = "display")
            }
        }
    }
    section(LayoutPart.KEYS) {
        column {
            for ((i, keys) in keypadRows.withIndex()) {
                row {
                    keys.forEachIndexed { j, key ->
                        button(keypadSymbols[key] ?: key, AppEvent.Key, if (key == "=") "primary" else "default",
                            weight = 1, index = i * 4 + j, description = keypadDescriptions[key])
                    }
                }
            }
            if (layout == null) clearKey()
        }
    }
    if (layout != null) section(LayoutPart.CLEAR) { clearKey() }
}

private fun SurfaceBuilder.clearKey() {
    button("Clear", AppEvent.Key, "borderless", index = calculatorKeys.lastIndex)
}

private fun SurfaceBuilder.clock(timer: IntervalTimer) {
    val content: SurfaceBuilder.() -> Unit = {
        section(LayoutPart.CLOCK) {
            framed {
                column(center = true) {
                    text("Work", "caption", liveKey = "phase")
                    text(timer.workSeconds.clockLabel(), "h1", liveKey = "time")
                }
            }
        }
        if (timer.ready) section(LayoutPart.INTERVALS) {
            framed {
                row {
                    input("work", "Work seconds", timer.workSeconds.toString(), ArgumentType.DECIMAL, true, weight = 1)
                    input("rest", "Break seconds", timer.breakSeconds.toString(), ArgumentType.DECIMAL, true, weight = 1)
                }
            }
        }
        section(LayoutPart.CONTROLS) {
            row {
                when {
                    timer.ready -> button("Start", AppEvent.Start, weight = 1, fields = listOf("work", "rest"))
                    timer.running -> button("Pause", AppEvent.Pause, weight = 1)
                    else -> button("Resume", AppEvent.Resume, weight = 1)
                }
                button("Reset", AppEvent.Reset, "default", weight = 1)
            }
        }
    }
    if (layout == null) card(content) else content()
    text("Work and break repeat until reset. The timer catches up when you return.", "caption")
}

private fun SurfaceBuilder.tracker(
    design: Definition, data: AppData, overview: RecordOverview?, today: LocalDate, entering: Boolean, preview: Boolean,
    view: RecordView,
) {
    val count = overview?.count ?: data.records.size
    val cycle = isPeriodTracker(design)
    val spec = design.form
    val error = spec?.let { invoiceIssue(design) }
    val filterable = !preview && !cycle && spec == null && count > 0
    if (filterable && view.editingFilters) {
        filters(design, view.filters)
        return
    }
    val date = design.fields.firstOrNull { it.type == ArgumentType.DATE }?.name
    val day = if (spec?.mode == "calendar") view.day ?: today else null
    val filtered = filterable && view.filters.isNotEmpty()
    // Small apps have complete rows and no RecordOverview. Never substitute an unfiltered
    // first page while a filtered or day-specific page is pending.
    val page = when {
        overview == null -> null
        filtered || (day != null && !preview) -> requireNotNull(view.page)
        else -> overview.first
    }
    val shown = if (filtered && page == null)
        data.copy(records = filterRecords(design.fields, data.records, view.filters)) else data
    val matches = if (filtered) page?.total ?: shown.records.size else count
    val inline = layout?.openEntry ?: (cycle || design.fields.size == 1 && spec?.budgetField == null)
    // New-app previews show the exact initial arrangement, including a closed entry form.
    val entryOpen = inline || entering || (layout == null && (count == 0 || preview))
    val canInsert = count < MAX_STORED_ROWS
    val names = design.fields.map { it.name }
    val budget = spec?.budgetField
    val calendarCount = day != null && spec?.metrics?.singleOrNull()?.op == "count"
    val agenda = day != null && layout?.dateInput != null
    val browseLabel = if (agenda) "All dates" else "Browse entries"
    val browseInHistory = layout?.tabs == true && matches > 0 && !preview
    if (agenda) agendaHeader()
    section(LayoutPart.SUMMARY) {
        if (!entering || inline) {
            when {
                cycle -> cycleSummary(count, if (overview == null) nextPeriodEstimate(data.records) else overview.estimate, today)
                error != null -> text("Invoice totals and PDF export are unavailable. $error", "caption")
                !calendarCount -> totals(design, shown, overview, today, matches, page, filterable)
            }
            if (filtered) {
                row {
                    text(view.filters.entries.joinToString("  ·  ") { (key, value) ->
                        val op = key.substringBefore('.')
                        val name = key.substringAfter('.').fieldLabel()
                        if (op == "eq") "$name  $value" else "$name $op $value"
                    }, "caption", weight = 1)
                    button("Clear", AppEvent.ClearFilters, "borderless")
                }
            }
            if (day != null && agenda) {
                row {
                    button("Previous day", AppEvent.PreviousDay, "default", description = "Previous day",
                        enabled = day > LocalDate.of(1, 1, 1))
                    button(day.format(agendaDay), AppEvent.ChooseDay, "default", weight = 1,
                        description = "Choose day")
                    button("Next day", AppEvent.NextDay, "default", description = "Next day",
                        enabled = day < LocalDate.of(9999, 12, 31))
                }
                if (calendarCount) text(if (count == 1) "1 event in calendar" else "$count events in calendar", "caption")
            } else if (day != null) panel {
                row {
                    column(weight = 1) {
                        text(day.format(shortDay), "h4")
                        if (calendarCount) text(if (count == 1) "1 entry" else "$count entries", "caption")
                    }
                    button("Choose day", AppEvent.ChooseDay, "default")
                }
            }
        }
    }
    section(LayoutPart.ENTRY) {
        if (entryOpen && canInsert && !filtered) {
            column {
                if (!inline) text("New entry", "h4")
                for ((name, type) in design.fields) {
                    val initial = when {
                        name == budget -> data.budget.orEmpty()
                        type == ArgumentType.DATE -> (if (name == date) day ?: today else today).toString()
                        else -> ""
                    }
                    input(name, name.fieldLabel(), initial, type, name in spec?.whole.orEmpty())
                    if (name == budget) button("Set budget", AppEvent.Budget, "default", fields = listOf(name))
                }
                row {
                    if (entering && !inline) button("Cancel", AppEvent.CancelEntry, "default", weight = 1)
                    button(if (cycle) "Mark period start" else "Add entry", AppEvent.Insert, weight = 2, fields = names)
                }
            }
        } else if (!canInsert && !filtered) text("Entry limit reached", "caption")
        if (entering && !inline) return@section
        if (!entryOpen && canInsert && !filtered) row {
            button("New entry", AppEvent.NewEntry, weight = 1)
            button(browseLabel, AppEvent.Browse, "default", weight = 1)
        } else if (matches > 0 && !preview && !browseInHistory) {
            button(browseLabel, AppEvent.Browse, "default")
        }
    }
    if (entering && !inline) return
    section(LayoutPart.HISTORY) {
        if (preview && overview != null) {
            text("$count saved entries", "caption")
            return@section
        }
        if (count == 0) {
            text(when {
                cycle -> "No period starts logged yet"
                agenda -> "No events on this day"
                else -> "No entries yet"
            }, "caption")
            return@section
        }
        if (spec?.group != null && error == null && !preview) {
            if (view.groupOffset != null) {
                val groups = if (overview == null) spec.breakdown(data.records, today) else view.groups
                breakdown(spec.group, view.groupOffset, groups)
                return@section
            }
            button("Totals by ${spec.group.fieldLabel()}", AppEvent.GroupPage, "default")
        }
        val recent = page?.rows?.map { it.value }
            ?: formRows(shown.records, "", date.takeIf { cycle || spec != null }, day).map { it.value }
        if (recent.isEmpty()) {
            text(when {
                day == null -> "No matching entries"
                agenda -> "No events on this day"
                else -> "No entries on ${day.format(shortDay)}"
            }, "caption")
            if (browseInHistory) button(browseLabel, AppEvent.Browse, "default")
            return@section
        }
        val dayCount = page?.total ?: recent.size
        column {
            text(when {
                cycle -> "Period starts"
                agenda -> if (dayCount == 1) "1 event" else "$dayCount events"
                day != null -> "Selected day"
                filtered -> "Matching entries"
                else -> "Recent entries"
            }, "h4")
            recent.take(RECENT_ENTRIES).forEachIndexed { i, row ->
                if (layout?.cards != true) divider()
                framed {
                    if (cycle) row {
                        text(row.getValue(PERIOD_START), weight = 1)
                        button("Remove", AppEvent.RemoveStart, "borderless", index = i,
                            description = "Remove start ${row.getValue(PERIOD_START)}")
                    } else entryLine(design, row, date, error == null, day != null)
                }
            }
        }
        if (agenda) row {
            button(if (dayCount > RECENT_ENTRIES) "See all $dayCount events" else "View day",
                AppEvent.BrowseDay, "default", weight = 1)
            if (browseInHistory) button(browseLabel, AppEvent.Browse, "default", weight = 1)
        } else if (browseInHistory) button(browseLabel, AppEvent.Browse, "default")
    }
}

private fun SurfaceBuilder.filters(design: Definition, current: Record) {
    text("Filter entries", "h4")
    val keys = mutableListOf<String>()
    for ((name, type) in design.fields) {
        val operations = if (type == ArgumentType.DATE) listOf("from", "to") else listOf("eq")
        for (op in operations) {
            val key = "$op.$name"
            keys += key
            val label = if (op == "eq") name.fieldLabel() else "${name.fieldLabel()} $op"
            input(key, label, current[key].orEmpty(), type)
        }
    }
    row {
        button("Cancel", AppEvent.CancelFilters, "default", weight = 1)
        button("Apply filters", AppEvent.ApplyFilters, fields = keys, weight = 2)
    }
}

private fun SurfaceBuilder.breakdown(group: String, offset: Int, rows: Map<String, List<String>>) {
    row {
        text("By ${group.fieldLabel()}", "h4", weight = 1)
        button("Hide breakdown", AppEvent.CloseGroups, "borderless")
    }
    if (rows.isEmpty()) text("No more groups", "caption")
    column {
        for ((label, measures) in rows.entries.take(RECORD_PAGE_SIZE)) {
            divider()
            row {
                text(label, weight = 2)
                text(measures.joinToString("  ·  "), "h5", weight = 3)
            }
        }
    }
    if (offset > 0 || rows.size > RECORD_PAGE_SIZE) row {
        button("Previous", AppEvent.GroupPage, "default", weight = 1,
            index = offset - RECORD_PAGE_SIZE, enabled = offset > 0)
        button("Next", AppEvent.GroupPage, "default", weight = 1,
            index = offset + RECORD_PAGE_SIZE, enabled = rows.size > RECORD_PAGE_SIZE)
    }
}

private fun SurfaceBuilder.cycleSummary(count: Int, date: LocalDate?, today: LocalDate) {
    val upcoming = date?.takeIf { count >= 2 && !it.isBefore(today) }
    panel {
        text("Next period")
        text(upcoming?.format(shortDay) ?: "No estimate yet", "h3")
        text(when {
            count < 2 -> "Log at least two period starts for a rough estimate."
            upcoming == null -> "There is no upcoming estimate from your logged starts."
            else -> "Based on the average interval between your logged starts."
        }, "caption")
        text("Dates may vary. Do not use for contraception.", "caption")
    }
}

private fun SurfaceBuilder.totals(
    design: Definition, data: AppData, overview: RecordOverview?, today: LocalDate, count: Int,
    page: RecordPage?, filterable: Boolean,
) {
    val spec = design.form
    val figures = if (spec != null) {
        spec.metrics.filterNot { spec.group != null && it.op == "streak" }
            .sortedBy { if (spec.pdf != null && it.op == "product") 0 else 1 }
            .map { metric ->
                val value = if (overview == null) displayValue(metric, data.records, data.budget, today)
                    else overview.metrics[metric] ?: "Unavailable"
                val label = if (spec.pdf != null && metric.op == "product") "Invoice total" else metric.label
                label to value
            }
    } else design.fields.filter { it.type == ArgumentType.DECIMAL }.map { field ->
        val value = if (page == null) total(data.records, field.name)
            else page.sums[field.name] ?: "Unavailable"
        "Total ${field.name.replace('_', ' ')}" to value
    }
    val entries = if (count == 1) "1 entry" else "$count entries"
    if (figures.isEmpty()) {
        row {
            text(entries, "caption", weight = 1)
            if (filterable) button("Filter", AppEvent.EditFilters, "default")
        }
        return
    }
    panel {
        row {
            text(figures.first().first, weight = 1)
            text(entries, "caption")
        }
        if (filterable) row {
            text(figures.first().second, "h3", weight = 1)
            button("Filter", AppEvent.EditFilters, "default")
        } else text(figures.first().second, "h3")
        for ((label, value) in figures.drop(1)) {
            divider()
            row {
                text(label, weight = 1)
                text(value, "h5")
            }
        }
        spec?.budgetField?.let { if (data.budget != null) text("${it.fieldLabel()}  ·  ${data.budget}", "caption") }
        if (spec?.metrics?.any { it.op == "forecast" } == true) {
            text("Estimates use the average interval between saved dates. Actual dates may vary.", "caption")
        }
    }
}

private fun SurfaceBuilder.entryLine(
    design: Definition, record: Record, date: String?, validInvoice: Boolean, selectedDay: Boolean,
) {
    val names = design.fields
    val label = names.firstOrNull { it.type == ArgumentType.TEXT }?.name ?: date ?: names.first().name
    val product = design.form?.metrics?.firstOrNull { it.op == "product" && validInvoice }
    val numeric = names.firstOrNull { it.type == ArgumentType.DECIMAL && it.name != label }?.name
    val value = product?.let { displayValue(it, listOf(record)) } ?: numeric?.let { record.getValue(it) }
    val hidden = if (product == null) numeric else null
    val factors = product?.args.orEmpty()
    val detail = buildList {
        for (field in names) {
            if (field.name == label || field.name == hidden || field.name == design.form?.budgetField ||
                (selectedDay && field.name == date) ||
                field.name in factors) continue
            val raw = record.getValue(field.name)
            add(if (field.type == ArgumentType.DATE) LocalDate.parse(raw).format(shortDay) else raw)
        }
        if (product != null) add(factors.joinToString(" × ") { name ->
            val raw = record.getValue(name)
            if (name in design.form?.whole.orEmpty()) raw.removeSuffix(".00") else raw
        })
    }.joinToString("  ·  ")
    row {
        column(weight = 1) {
            text(record.getValue(label))
            if (detail.isNotEmpty()) text(detail, "caption")
        }
        if (value != null) text(value, "h5")
    }
}
