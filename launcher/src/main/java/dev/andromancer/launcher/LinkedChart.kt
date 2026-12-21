package dev.andromancer.launcher

import java.util.Base64

internal const val MAX_LINKED_CHARTS = 4

internal enum class ChartMetric(val label: String) {
    COUNT("Count"), SUM("Sum"), AVERAGE("Average"), MIN("Minimum"), MAX("Maximum")
}

internal enum class ChartGroup(val label: String) {
    ALL("All records"), FIELD("Field"), WEEK("Week"), MONTH("Month"), OWNER("Owner"), ROOT("First screen"), REFERENCE("Extra link");

    val isPeriod get() = this == WEEK || this == MONTH
}

internal enum class ChartStyle(val label: String) { BARS("Bars"), TABLE("Table") }

internal data class ChartBucket(val key: String, val label: String, val value: String, val count: Int)
internal data class ChartResult(val total: String, val count: Int, val buckets: List<ChartBucket>)
internal data class ChartRecord(val row: LinkedRow, val owner: LinkedRow? = null, val root: LinkedRow? = null)
internal data class ChartPage(val rows: List<ChartRecord>, val count: Int)

internal fun LinkedSpec.chartMeasures(level: LinkedLevel): List<String> {
    val fields = fieldsAt(level).filter { it.type == ArgumentType.DECIMAL }.map { it.name }
    val calculation = when (level) {
        LinkedLevel.PARENTS -> null
        LinkedLevel.CHILDREN -> formula
        LinkedLevel.DETAILS -> details?.formula
    }
    return if (calculation != null) fields + CALCULATED_AMOUNT else fields
}

/** A saved chart contains the query and display settings. Results are read from the current app. */
internal data class LinkedChart(
    val name: String, val level: LinkedLevel, val metric: ChartMetric, val field: String? = null,
    val group: ChartGroup = ChartGroup.ALL, val groupField: String? = null, val filter: RuleCondition? = null,
    val style: ChartStyle = ChartStyle.BARS,
) {
    fun checked(spec: LinkedSpec): LinkedChart {
        require(name.isDisplayText(32)) { "Name the chart in up to 32 characters." }
        val fields = spec.fieldsAt(level)
        require(if (metric == ChartMetric.COUNT) field == null
            else field != null && field in spec.chartMeasures(level)) {
            "Choose a decimal field or calculated total to measure, or count records."
        }
        val dimension = fields.singleOrNull { it.name == groupField }
        require(when (group) {
            ChartGroup.ALL -> groupField == null
            ChartGroup.FIELD -> dimension != null && dimension.type in listOf(ArgumentType.TEXT, ArgumentType.DATE)
            ChartGroup.WEEK, ChartGroup.MONTH -> dimension?.type == ArgumentType.DATE
            ChartGroup.OWNER -> groupField == null && level != LinkedLevel.PARENTS
            ChartGroup.ROOT -> groupField == null && level == LinkedLevel.DETAILS
            ChartGroup.REFERENCE -> groupField == null && level == LinkedLevel.CHILDREN && spec.reference != null
        }) { "Choose a grouping available on this screen. Change charts that use a link before removing it." }
        return copy(filter = filter?.checked(fields))
    }

    fun renamed(screen: LinkedLevel, from: String, to: String): LinkedChart {
        if (screen != level) return this
        fun rename(key: String?) = if (key == from) to else key
        return copy(field = rename(field), groupField = rename(groupField),
            filter = filter?.let { if (it.field == from) it.copy(field = to) else it })
    }

    fun describe(spec: LinkedSpec): String {
        val screen = spec.screenLevels().single { it.first == level }.second
        val measure = if (field == null) "Count" else "${metric.label} of ${field.automationSourceLabel()}"
        val grouping = when (group) {
            ChartGroup.ALL -> ""
            ChartGroup.FIELD -> " by ${requireNotNull(groupField).linkedCaption()}"
            ChartGroup.WEEK -> " by week (${requireNotNull(groupField).linkedCaption()})"
            ChartGroup.MONTH -> " by month (${requireNotNull(groupField).linkedCaption()})"
            ChartGroup.OWNER -> " by ${if (level == LinkedLevel.CHILDREN) spec.parents else spec.children}"
            ChartGroup.ROOT -> " by ${spec.parents}"
            ChartGroup.REFERENCE -> " by ${spec.reference}"
        }
        return "$screen · $measure$grouping" + (filter?.let { " · ${it.description()}" } ?: "")
    }

    fun code(): String = listOf(encode(name), level.name, metric.name, field.orEmpty(), group.name, groupField.orEmpty(),
        style.name, filter?.field.orEmpty(), filter?.comparison?.name.orEmpty(), encode(filter?.operand.orEmpty()))
        .joinToString("|")

    companion object {
        private fun encode(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        private fun decode(s: String) = String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

        fun parse(code: String): LinkedChart {
            val parts = code.split('|', limit = 11)
            require(parts.size == 10) { "Invalid chart definition." }
            val condition = if (parts[7].isEmpty()) null else
                RuleCondition(parts[7], RuleComparison.valueOf(parts[8]), decode(parts[9]))
            return LinkedChart(decode(parts[0]), LinkedLevel.valueOf(parts[1]), ChartMetric.valueOf(parts[2]),
                parts[3].ifEmpty { null }, ChartGroup.valueOf(parts[4]), parts[5].ifEmpty { null },
                condition, ChartStyle.valueOf(parts[6])).also { require(it.code() == code) { "Invalid chart definition." } }
        }
    }
}

internal fun LinkedSpec.editChart(index: Int, chart: LinkedChart?): LinkedSpec {
    val next = charts.toMutableList()
    if (chart == null) {
        require(index in charts.indices) { "Choose a saved chart." }
        next.removeAt(index)
    } else {
        require(index in 0..charts.size) { "Choose a chart in this dashboard." }
        val value = chart.checked(this)
        if (index == charts.size) next.add(value) else next[index] = value
    }
    return copy(charts = next)
}

internal fun LinkedSpec.moveChart(index: Int, step: Int): LinkedSpec {
    require(index in charts.indices && step in listOf(-1, 1) && index + step in charts.indices) {
        "Choose a neighbouring position for this chart."
    }
    val moved = charts.toMutableList()
    moved.add(index + step, moved.removeAt(index))
    return copy(charts = moved)
}

/** An archived revision can add one chart at the end, edit or remove one, or swap neighbours. */
internal fun chartProgression(before: List<LinkedChart>, after: List<LinkedChart>): Boolean = when {
    after.size == before.size + 1 -> after.dropLast(1) == before
    after.size + 1 == before.size -> before.indices.any { index -> before.filterIndexed { i, _ -> i != index } == after }
    after.size == before.size -> {
        val changed = before.indices.filter { before[it] != after[it] }
        changed.size == 1 || changed.size == 2 && changed[1] == changed[0] + 1 &&
            before[changed[0]] == after[changed[1]] && before[changed[1]] == after[changed[0]]
    }
    else -> false
}
