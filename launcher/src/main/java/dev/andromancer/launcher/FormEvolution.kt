package dev.andromancer.launcher

/** A one-time value for existing entries. New entries keep the form's normal required inputs. */
internal data class FormEvolution(val design: Definition, val field: RecordField, val defaultValue: String)

private val addFieldPrefix = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?add +""", RegexOption.IGNORE_CASE)
private val invoiceStatus = Regex(
    """(?:a )?payment[ _]status(?: field)?(?: to (?:(?:each|every) invoice|(?:my |all )?invoices))?[.?!]?""",
    RegexOption.IGNORE_CASE,
)
private val typedField = Regex(
    """(?:a )?(text|decimal|date) field (?:(?:called|named) )?([a-z][a-z0-9_]{0,23}) """ +
        """(?:with (?:a )?)?default (?:of )?("[^"]+"|[^\s"]+)""",
    RegexOption.IGNORE_CASE,
)

/** Match the entire edit locally. Only quoted text may contain spaces in the initial value. */
internal fun proposeEvolution(request: String, previous: Definition): FormEvolution? {
    val text = request.trim()
    require(text.isDisplayText(512)) { "Use a single line of up to 512 characters." }
    val prefix = addFieldPrefix.find(text) ?: return null
    val edit = text.substring(prefix.range.last + 1)
    if (invoiceStatus.matches(edit)) {
        require(previous.form?.pdf != null) { "Open an invoice form to add a payment status." }
        return appendField(previous, RecordField("payment_status", ArgumentType.TEXT), "Unknown")
    }
    val (type, name, value) = requireNotNull(typedField.matchEntire(edit)) {
        "Add one text, decimal or date field with an initial value. Try “Add a text field note with default None”."
    }.destructured
    val kind = requireNotNull(FormCatalog.fieldKinds[type.lowercase()]) { "Check the field type." }
    val field = RecordField(name.lowercase(), kind.type)
    return appendField(previous, field, value.removeSurrounding("\""))
}

/** Rebuild from the actual saved revision. A preview cannot change earlier fields, rules or actions. */
internal fun validateEvolution(previous: Definition, change: FormEvolution): FormEvolution {
    val checked = appendField(previous, change.field, change.defaultValue)
    require(change == checked) { "This field change no longer matches the app. Preview it again." }
    return checked
}

private fun appendField(previous: Definition, field: RecordField, initial: String): FormEvolution {
    val current = validateDefinition(previous)
    val spec = requireNotNull(current.form?.takeIf { current.fields.isNotEmpty() }) {
        "Open a saved form with fields to add another field."
    }
    require(current.fields.size < MAX_FIELDS) { "This form already has six fields." }
    require(current.fields.none { it.name == field.name }) { "That field already exists." }
    val fields = current.fields + field
    recordActions(fields)
    require(initial == initial.trim()) { "Remove spaces at either end of the initial value." }
    val value = field.normalize(initial)
    val next = current.copy(fields = fields, actions = formActions(fields, spec).map { it.name })
    if (spec.pdf != null && field.name in setOf("status", "payment_status")) {
        require(next.paymentField() == field.name && value == "Unknown") {
            "Use one text payment status. Existing invoices must start as Unknown."
        }
    }
    // A second date would remove an existing cycle report's single date binding.
    if (field.type == ArgumentType.DATE && spec.metrics.any { it.op == "forecast" }) {
        throw IllegalArgumentException("Keep a single date for the existing forecast.")
    }
    // Reuse the creation checks, including invoice roles, a serialization round trip and sample actions.
    val checked = checkFormRequest("", formLine(next)).copy(layout = current.layout)
    require(checked == next) { "This field would change the existing design." }
    return FormEvolution(checked, field, value)
}

internal data class DesignEdit(val title: String?, val request: String)

private val namedDesignEdit = Regex("""edit (?:app )?([a-z][a-z0-9 '-]{0,47}): *(.+)""", RegexOption.IGNORE_CASE)

/** Home can route an explicit title or a request that only makes sense for invoices. */
internal fun designEdit(input: String): DesignEdit? {
    val text = input.trim()
    if (text.startsWith("edit entry ", true)) return null
    namedDesignEdit.matchEntire(text)?.destructured?.let { (title, request) ->
        return DesignEdit(title.trim(), request)
    }
    val prefix = addFieldPrefix.find(text) ?: return null
    return if (invoiceStatus.matches(text.substring(prefix.range.last + 1))) DesignEdit(null, text) else null
}

internal fun FormEvolution.preview(data: AppData): AppData =
    data.copy(records = data.records.map { it + (field.name to defaultValue) })

internal fun Definition.editExamples(): List<String> = buildList {
    appointments?.let {
        add(if (it.first == BookPage.REPORTS) "Open on day" else "Open on reports")
        add(if (it.attendance) "Chart revenue" else "Chart attendance")
        if (it.closes - it.opens >= 45) add(if (it.minutes == 45) "Use 30 minute slots" else "Use 45 minute slots")
    }
    if (form != null && fields.size in 1 until MAX_FIELDS) {
        when {
            form.pdf != null && fields.none { it.name in setOf("payment_status", "status") } ->
                add("Add a payment status to each invoice")
            fields.none { it.name == "note" } -> add("Add a text field note with default None")
        }
    }
    add(if (layout == "comfortable") "Make it compact" else "Make it comfortable")
}
