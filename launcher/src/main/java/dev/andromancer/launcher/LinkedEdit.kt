package dev.andromancer.launcher

internal enum class LinkedLevel { PARENTS, CHILDREN, DETAILS }

internal sealed interface LinkedEdit {
    data class Layout(val panels: List<ScreenLayout>) : LinkedEdit
    data class Add(val level: LinkedLevel, val field: RecordField, val initial: String) : LinkedEdit
    data class Rename(val level: LinkedLevel, val from: String, val to: String) : LinkedEdit
    data class Formula(val expression: String?, val level: LinkedLevel = LinkedLevel.CHILDREN) : LinkedEdit
    data class Attach(val details: LinkedDetails) : LinkedEdit
    data class Related(val screen: RelatedScreen) : LinkedEdit
    data class Rule(val level: LinkedLevel, val rule: LinkedRule?) : LinkedEdit
    data class Offer(val every: Int, val percent: String) : LinkedEdit
    data class Reference(val label: String?) : LinkedEdit
    data class Rollup(val calculation: LinkedRollup?) : LinkedEdit
    data class Chart(val index: Int, val chart: LinkedChart?) : LinkedEdit
    data class MoveChart(val index: Int, val step: Int) : LinkedEdit
    data class Automation(val automation: LinkedAutomation?) : LinkedEdit
}

internal val LinkedEdit.target: LinkedLevel get() = when (this) {
    is LinkedEdit.Layout -> LinkedLevel.PARENTS
    is LinkedEdit.Add -> level
    is LinkedEdit.Rename -> level
    is LinkedEdit.Formula -> level
    is LinkedEdit.Attach -> LinkedLevel.DETAILS
    is LinkedEdit.Related -> LinkedLevel.PARENTS
    is LinkedEdit.Rule -> level
    is LinkedEdit.Offer -> LinkedLevel.CHILDREN
    is LinkedEdit.Reference -> LinkedLevel.CHILDREN
    is LinkedEdit.Rollup -> LinkedLevel.PARENTS
    is LinkedEdit.Chart, is LinkedEdit.MoveChart -> LinkedLevel.PARENTS
    is LinkedEdit.Automation -> LinkedLevel.CHILDREN
}

internal fun LinkedSpec.fieldsAt(level: LinkedLevel) = when (level) {
    LinkedLevel.PARENTS -> parentFields
    LinkedLevel.CHILDREN -> childFields
    LinkedLevel.DETAILS -> requireNotNull(details) { "Add a third screen first." }.fields
}

private fun LinkedSpec.withFields(level: LinkedLevel, fields: List<RecordField>) = when (level) {
    LinkedLevel.PARENTS -> copy(parentFields = fields)
    LinkedLevel.CHILDREN -> copy(childFields = fields)
    LinkedLevel.DETAILS -> copy(details = requireNotNull(details).copy(fields = fields))
}

private fun LinkedSpec.withFormula(level: LinkedLevel, expression: String?) = when (level) {
    LinkedLevel.PARENTS -> throw IllegalArgumentException("Choose a child screen for the formula.")
    LinkedLevel.CHILDREN -> copy(formula = expression)
    LinkedLevel.DETAILS -> copy(details = requireNotNull(details) { "Add a third screen first." }.copy(formula = expression))
}

// Valid formula identifiers are exactly the lowercase record field tokens.
private val identifier = Regex("[a-z][a-z0-9_]*")

private fun LinkedSpec.renamed(level: LinkedLevel, from: String, to: String): LinkedSpec {
    val fields = fieldsAt(level)
    require(fields.any { it.name == from }) { "Choose a field from this screen." }
    val renamed = fields.map { if (it.name == from) it.copy(name = to) else it }
    recordActions(renamed)
    val result = withFields(level, renamed).copy(rollup = rollup?.renamed(level, from, to),
        charts = charts.map { it.renamed(level, from, to) }, automation = automation?.renamed(level, from, to))
    if (level == LinkedLevel.PARENTS) return result
    val expression = if (level == LinkedLevel.CHILDREN) formula else details?.formula
    return result.withFormula(level, expression?.replace(identifier) { if (it.value == from) to else it.value })
        .withRule(level, ruleAt(level)?.renamed(from, to))
}

internal fun Definition.editedLinkedDesign(edit: LinkedEdit): Definition {
    val original = requireNotNull(linked) { "Select a linked records app." }
    val updated = when (edit) {
        is LinkedEdit.Layout -> original.arranged(edit.panels)
        is LinkedEdit.Add -> original.appendToLayout(original.withFields(edit.level, original.fieldsAt(edit.level) + edit.field))
        is LinkedEdit.Rename -> original.renamed(edit.level, edit.from, edit.to)
        is LinkedEdit.Formula -> original.withFormula(edit.level, edit.expression)
        is LinkedEdit.Rule -> original.withRule(edit.level, edit.rule?.checked(original.fieldsAt(edit.level)))
        is LinkedEdit.Offer -> original.installOffer(edit)
        is LinkedEdit.Reference -> original.copy(reference = edit.label)
        is LinkedEdit.Rollup -> original.copy(rollup = edit.calculation)
        is LinkedEdit.Chart -> original.editChart(edit.index, edit.chart)
        is LinkedEdit.MoveChart -> original.moveChart(edit.index, edit.step)
        is LinkedEdit.Automation -> original.copy(automation = edit.automation?.checked(original))
        is LinkedEdit.Related -> original.appendToLayout(original.copy(related = original.related + edit.screen))
        is LinkedEdit.Attach -> {
            require(original.details == null) { "This app already has three screens." }
            require(edit.details.rule == null) { "Add the screen first and then review its rule." }
            original.appendToLayout(original.copy(details = edit.details))
        }
    }
    require(updated != original) { "Choose a different setting or field name." }
    return validateDefinition(copy(linked = updated))
}

/** Archive history contains designs, never defaults. Reconstruct exactly one supported change
 * between two independently validated designs, including its effect on formula tokens. */
internal fun checkLinkedProgression(previous: Definition, next: Definition) {
    val before = requireNotNull(previous.linked) { BAD_ARCHIVE }
    val after = requireNotNull(next.linked) { BAD_ARCHIVE }
    require(previous.copy(linked = after) == next) { BAD_ARCHIVE }
    if (before.startsOffer(after)) {
        val rule = requireNotNull(after.rule) { BAD_ARCHIVE }
        require(before.installOffer(LinkedEdit.Offer(rule.every, rule.amount)) == after) { BAD_ARCHIVE }
        return
    }
    if (before.related != after.related) {
        require(after.related.size == before.related.size + 1 &&
            before.appendToLayout(before.copy(related = before.related + after.related.last())) == after) { BAD_ARCHIVE }
        return
    }
    if (before.details == null && after.details != null) {
        require(after.details.rule == null) { BAD_ARCHIVE }
        require(before.appendToLayout(before.copy(details = after.details)) == after) { BAD_ARCHIVE }
        return
    }
    require((before.details == null) == (after.details == null)) { BAD_ARCHIVE }
    val level = LinkedLevel.entries.firstOrNull {
        (it != LinkedLevel.DETAILS || before.details != null) && before.fieldsAt(it) != after.fieldsAt(it)
    }
    val expected = if (level == null) {
        when {
            before.presentation != after.presentation -> before.copy(presentation = after.presentation)
            before.automation != after.automation -> before.copy(automation = after.automation)
            before.charts != after.charts -> {
                require(chartProgression(before.charts, after.charts)) { BAD_ARCHIVE }
                before.copy(charts = after.charts)
            }
            before.reference != after.reference -> before.copy(reference = after.reference)
            before.rollup != after.rollup -> before.copy(rollup = after.rollup)
            before.rule != after.rule -> before.copy(rule = after.rule)
            before.details?.rule != after.details?.rule -> before.withRule(LinkedLevel.DETAILS, after.details?.rule)
            before.formula != after.formula -> before.copy(formula = after.formula)
            else -> before.withFormula(LinkedLevel.DETAILS, after.details?.formula)
        }
    } else {
        val old = before.fieldsAt(level)
        val new = after.fieldsAt(level)
        if (new.size == old.size + 1) before.appendToLayout(before.withFields(level, old + new.last()))
        else {
            require(old.size == new.size) { BAD_ARCHIVE }
            val index = old.indices.first { old[it] != new[it] }
            before.renamed(level, old[index].name, new[index].name)
        }
    }
    require(expected == after) { BAD_ARCHIVE }
}
