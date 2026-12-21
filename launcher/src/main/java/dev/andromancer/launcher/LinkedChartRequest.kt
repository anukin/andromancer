package dev.andromancer.launcher

private val chartCommand = Regex(
    """chart ([\p{L}][\p{L}\p{M}\p{N} '-]{0,31}) as (count|sum|average|min|max) (.+)""", RegexOption.IGNORE_CASE,
)
private val chartTail = Regex(
    """(?: by (owner|root|reference|(?:week |month |field )?[a-z][a-z0-9_]{0,23}))?(?: where ([a-z][a-z0-9_]{0,23}) (is not|is|at least|at most|above|below) ("[^"]{1,120}"|[a-z0-9_.-]{1,120}))?""",
    RegexOption.IGNORE_CASE,
)
private val unsafeTitle = Regex("""\b(?:and then|also|then|delete|send|share|call|execute|upload|export|open)\b""",
    RegexOption.IGNORE_CASE)
private const val CHART_EXAMPLE = "Try “Chart Sales as sum Visits.net by service where status is completed”."

internal fun LinkedSpec.chartRequest(command: String): LinkedEdit.Chart? {
    if (command.startsWith("Remove chart ", true)) {
        val index = charts.indexOfFirst { it.name.equals(command.drop("Remove chart ".length), true) }
        require(index >= 0) { "Use the exact name of a saved chart." }
        return LinkedEdit.Chart(index, null)
    }
    if (!command.startsWith("Chart ", true)) return null
    val (name, operation, source) = requireNotNull(chartCommand.matchEntire(command)) { CHART_EXAMPLE }.destructured
    require(!unsafeTitle.containsMatchIn(name)) { CHART_EXAMPLE }
    val metric = ChartMetric.valueOf(operation.uppercase())
    val choices = screenLevels().flatMap { (level, screen) ->
        val measures = if (metric == ChartMetric.COUNT) listOf(null) else chartMeasures(level)
        measures.mapNotNull { field ->
            val prefix = screen + (field?.let { ".$it" } ?: "")
            if (!source.startsWith(prefix, true)) return@mapNotNull null
            val parts = chartTail.matchEntire(source.drop(prefix.length)) ?: return@mapNotNull null
            val (by, key, comparison, operand) = parts.destructured
            val label = by.lowercase()
            val (group, groupField) = when {
                label.isEmpty() -> ChartGroup.ALL to null
                label == "owner" -> ChartGroup.OWNER to null
                label == "root" -> ChartGroup.ROOT to null
                label == "reference" -> ChartGroup.REFERENCE to null
                label.startsWith("week ") -> ChartGroup.WEEK to label.removePrefix("week ")
                label.startsWith("month ") -> ChartGroup.MONTH to label.removePrefix("month ")
                else -> ChartGroup.FIELD to label.removePrefix("field ")
            }
            val where = if (key.isEmpty()) null else RuleCondition(key.lowercase(),
                RuleComparison.entries.single { it.label.equals(comparison, true) }, operand.removeSurrounding("\""))
            LinkedChart(name, level, metric, field, group, groupField, where).checked(this)
        }
    }
    val candidate = requireNotNull(choices.singleOrNull()) { CHART_EXAMPLE }
    return LinkedEdit.Chart(charts.size, candidate).also { linkedDefinition("Chart", this).editedLinkedDesign(it) }
}
