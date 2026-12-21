package dev.andromancer.launcher

internal const val CALCULATED_AMOUNT = "@total"

internal data class AutomationMapping(val target: String, val source: String)

internal fun LinkedSpec.automationSources(type: ArgumentType): List<String> {
    val fields = childFields.filter { it.type == type }.map { it.name }
    return if (type == ArgumentType.DECIMAL && formula != null) fields + CALCULATED_AMOUNT else fields
}

internal fun String.automationSourceLabel(): String =
    if (this == CALCULATED_AMOUNT) "Calculated total" else linkedCaption()

/** An inert design. Only the current app revision's device permission can authorize the action. */
internal data class LinkedAutomation(val condition: RuleCondition, val mappings: List<AutomationMapping>) {
    fun checked(spec: LinkedSpec): LinkedAutomation {
        val detail = requireNotNull(spec.details) { "Add a third screen for the new record first." }
        require(detail.rule == null) { "Remove the rule on ${detail.label} or the automation first." }
        require(mappings.size == detail.fields.size && mappings.map { it.target }.toSet().size == mappings.size) {
            "Choose one source for each field in ${detail.label}. Remove the automation before adding a destination field."
        }
        val ordered = detail.fields.map { field ->
            val mapping = requireNotNull(mappings.singleOrNull { it.target == field.name }) {
                "Choose a source for ${field.name} in ${detail.label}."
            }
            require(mapping.source in spec.automationSources(field.type)) {
                "Choose a ${field.type.name.lowercase()} source from ${spec.children} for ${field.name}."
            }
            mapping
        }
        return LinkedAutomation(condition.checked(spec.childFields), java.util.Collections.unmodifiableList(ordered))
    }

    fun destinationRecord(spec: LinkedSpec, values: Record): Record {
        val detail = requireNotNull(spec.details)
        val mapped = mappings.associate { mapping ->
            val value = if (mapping.source == CALCULATED_AMOUNT) requireNotNull(spec.value(values))
                else values.getValue(mapping.source)
            mapping.target to value
        }
        return normalizeRecord(detail.fields, mapped)
    }

    fun renamed(level: LinkedLevel, from: String, to: String): LinkedAutomation {
        fun key(value: String) = if (value == from) to else value
        return when (level) {
            LinkedLevel.PARENTS -> this
            LinkedLevel.CHILDREN -> copy(condition = condition.copy(field = key(condition.field)),
                mappings = mappings.map { it.copy(source = key(it.source)) })
            LinkedLevel.DETAILS -> copy(mappings = mappings.map { it.copy(target = key(it.target)) })
        }
    }

    fun describe(spec: LinkedSpec): String {
        val destination = requireNotNull(spec.details).label
        val fields = mappings.joinToString(", ") { "${it.target.linkedCaption()} from ${it.source.automationSourceLabel()}" }
        return "${spec.children} · ${condition.description()}. Create one record in $destination. $fields."
    }

    // Mapping keys are validated against the schema or the reserved calculated-total source.
    fun code() = listOf(condition.field, condition.comparison.name,
        mappings.joinToString(",") { "${it.target}:${it.source}" }, condition.operand).joinToString("|")

    companion object {
        fun parse(code: String): LinkedAutomation {
            val parts = code.split('|', limit = 4)
            require(parts.size == 4) { "Invalid automation." }
            val actions = parts[2].split(',').map {
                val pair = it.split(':', limit = 3)
                require(pair.size == 2) { "Invalid field mapping." }
                AutomationMapping(pair[0], pair[1])
            }
            return LinkedAutomation(RuleCondition(parts[0], RuleComparison.valueOf(parts[1]), parts[3]), actions)
                .also { require(it.code() == code) { "Invalid automation." } }
        }
    }
}

private val fieldCopy = Regex("""([a-z][a-z0-9_]{0,23}) from ([a-z][a-z0-9_]{0,23})""")
private const val EVENT_HINT =
    "Try “When Visits.status becomes completed create Invoices with label from service and amount from net”."

internal fun LinkedSpec.automationRequest(text: String): LinkedEdit.Automation? {
    if (text.equals("Remove automation", true)) {
        require(automation != null) { "This app has no automation." }
        return LinkedEdit.Automation(null)
    }
    if (!text.startsWith("When ", true)) return null
    val detail = requireNotNull(details) { "Add a third screen for the new record first." }
    val pattern = Regex(
        """When ${Regex.escape(children)}\.([a-z][a-z0-9_]{0,23}) becomes ("[^"]{1,120}"|[a-z0-9_.-]{1,120}) create ${Regex.escape(detail.label)} with (.+)""",
        RegexOption.IGNORE_CASE,
    )
    val (key, match, fields) = requireNotNull(pattern.matchEntire(text)) { EVENT_HINT }.destructured
    val copies = fields.lowercase().split(" and ").map { clause ->
        val (target, source) = requireNotNull(fieldCopy.matchEntire(clause)) { EVENT_HINT }.destructured
        AutomationMapping(target, source)
    }
    val condition = RuleCondition(key.lowercase(), RuleComparison.EQ, match.removeSurrounding("\""))
    return LinkedEdit.Automation(LinkedAutomation(condition, copies).checked(this))
}
