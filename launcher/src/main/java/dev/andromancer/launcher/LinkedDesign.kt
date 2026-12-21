package dev.andromancer.launcher

internal data class LinkedDetails(
    val label: String, val fields: List<RecordField>, val formula: String? = null,
    val rule: LinkedRule? = null,
)

internal data class LinkedSpec(
    val parents: String, val parentFields: List<RecordField>,
    val children: String, val childFields: List<RecordField>,
    val formula: String? = null,
    val details: LinkedDetails? = null,
    val rule: LinkedRule? = null,
    val reference: String? = null,
    val rollup: LinkedRollup? = null,
    val charts: List<LinkedChart> = emptyList(),
    val automation: LinkedAutomation? = null,
    val related: List<RelatedScreen> = emptyList(),
    val presentation: List<ScreenLayout> = emptyList(),
)

internal val LinkedSpec.hasConnection get() = reference != null || rollup != null

internal val LinkedSpec.hasDerivedAmount get() =
    listOfNotNull(rule, details?.rule).any { '*' in it.source || it.customSource } ||
        automation?.mappings?.any { it.source == CALCULATED_AMOUNT } == true

internal val LinkedSpec.hasFormulaRule get() = rule?.customSource == true || details?.rule?.customSource == true

internal val LinkedSpec.hasPeriodChart get() =
    charts.any { it.group == ChartGroup.WEEK || it.field == CALCULATED_AMOUNT }

internal val LinkedSpec.wireVersion: Int get() = when {
    presentation.isNotEmpty() -> 15
    hasFormulaRule -> 14
    related.isNotEmpty() -> 13
    hasPeriodChart -> 12
    hasDerivedAmount -> 11
    automation != null -> 10
    charts.isNotEmpty() -> 9
    hasConnection -> 8
    hasRule -> 7
    details != null -> 6
    else -> 5
}

internal fun LinkedSpec.detailSpec(): LinkedSpec {
    val detail = requireNotNull(details) { "Add a third screen first." }
    return LinkedSpec(children, childFields, detail.label, detail.fields, detail.formula, rule = detail.rule)
}

internal fun linkedDefinition(title: String, spec: LinkedSpec): Definition =
    validateDefinition(Definition("linked", title, "comfortable", emptyList(), linked = spec))

internal fun LinkedSpec.checked(): LinkedSpec {
    require(charts.size <= MAX_LINKED_CHARTS) { "Save up to $MAX_LINKED_CHARTS charts. Edit or remove one to make room." }
    require(charts.indices.all { i -> charts.take(i).none { it.name.equals(charts[i].name, true) } }) {
        "Give each chart a different name."
    }
    val schema = copy(parentFields = parentFields.toList(), childFields = childFields.toList(),
        charts = java.util.Collections.unmodifiableList(charts.toList()), related = checkedLists(),
        presentation = checkedPresentation())
    require(parents.isDisplayText(32) && children.isDisplayText(32) && !parents.equals(children, true)) {
        "Use two different screen names, up to 32 characters each."
    }
    for (fields in listOf(schema.parentFields, schema.childFields)) {
        recordActions(fields)
        require(fields.first().type == ArgumentType.TEXT) { "The first field on each screen must be text." }
    }
    schema.validateFormula()
    require(rule == rule?.checked(schema.childFields)) { "Review the business rule values." }
    require(reference == null || reference.isDisplayText(32)) { "Enter a link label of up to 32 characters." }
    rollup?.checked(schema)
    for (chart in schema.charts) require(chart.checked(schema) == chart) { "Review the chart settings." }
    if (details == null) {
        require(automation == null) { "An automation needs a third screen." }
        return schema
    }
    require(!parents.equals(details.label, true)) { "Choose three different screen names." }
    val nested = schema.detailSpec().checked()
    val result = schema.copy(details = details.copy(fields = nested.childFields))
    val checked = automation?.checked(result)
    require(checked == automation) { "Review the automation fields." }
    return result.copy(automation = checked)
}
