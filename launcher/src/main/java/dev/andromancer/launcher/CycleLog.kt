package dev.andromancer.launcher

import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal const val PERIOD_START = "period_start"

internal fun periodTracker(): Definition {
    val base = recordDefinition("Period Tracker", PERIOD_START to ArgumentType.DATE)
    return base.copy(actions = recordActions(base.fields, cycle = true).map { it.name })
}

internal fun isPeriodTracker(fields: List<RecordField>): Boolean =
    fields.singleOrNull() == RecordField(PERIOD_START, ArgumentType.DATE)

internal fun isPeriodTracker(definition: Definition): Boolean =
    definition.kind == "records" && isPeriodTracker(definition.fields) &&
        "remove_start" in definition.actions

internal fun nextPeriodEstimate(rows: List<Record>): LocalDate? {
    val starts = rows.mapNotNull { it[PERIOD_START] }.toSortedSet()
    val intervalCount = starts.size - 1
    if (intervalCount <= 0) return null

    val latest = LocalDate.parse(starts.last())
    val elapsedDays = ChronoUnit.DAYS.between(LocalDate.parse(starts.first()), latest)
    val averageDays = (elapsedDays + intervalCount / 2) / intervalCount
    return latest.plusDays(averageDays).takeIf { it.year in 1..9999 }
}
