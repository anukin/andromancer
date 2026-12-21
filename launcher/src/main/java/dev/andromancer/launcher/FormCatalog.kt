package dev.andromancer.launcher

/** The runtime owns the implementations. A model can name only these operations. */
internal enum class FormComponent(val wire: String, val fieldsRequired: Boolean) {
    LOG("log", true), COMPACT("compact", true), CALENDAR("calendar", true),
    TIMER("timer", false), KEYPAD("keypad", false)
}

internal enum class FieldKind(val wire: String, val type: ArgumentType) {
    TEXT("text", ArgumentType.TEXT), DATE("date", ArgumentType.DATE),
    DECIMAL("decimal", ArgumentType.DECIMAL), WHOLE("whole", ArgumentType.DECIMAL)
}

internal data class Calculation(val label: String, val inputs: List<ArgumentType>)

internal object FormCatalog {
    val components = FormComponent.entries.associateBy { it.wire }
    val fieldKinds = FieldKind.entries.associateBy { it.wire }
    private val number = ArgumentType.DECIMAL
    private val day = ArgumentType.DATE
    val calculations = mapOf(
        "count" to Calculation("Entries", emptyList()),
        "sum" to Calculation("Total", listOf(number)),
        "product" to Calculation("Total value", listOf(number, number)),
        "remaining" to Calculation("Remaining budget", listOf(number, number)),
        "forecast" to Calculation("Next estimated date", listOf(day)),
        "meanDays" to Calculation("Average interval (days)", listOf(day)),
        "streak" to Calculation("Current streak", listOf(day)),
        "payment" to Calculation("Monthly payment", List(3) { number }),
        "interest" to Calculation("Total interest", List(3) { number }),
    )
    val rules = mapOf("unique" to 1..2, "positive" to 1..1, "group" to 1..1,
        "pdf" to 1..1, "adjust" to 1..1)

    fun calculation(op: String) = requireNotNull(calculations[op]) { "Unknown calculation." }

    fun metric(op: String, args: List<String>): Metric {
        val descriptor = calculation(op)
        val suffix = if (op == "sum") " " + args.firstOrNull().orEmpty().replace('_', ' ') else ""
        return Metric(descriptor.label + suffix, op, args)
    }
}
