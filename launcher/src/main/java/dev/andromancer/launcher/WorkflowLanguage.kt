package dev.andromancer.launcher

/** A deliberately small local language. Nothing in this parser is sent to a model. */
internal sealed interface WorkflowIntent {
    data object Manage : WorkflowIntent
    data class Connect(val source: String, val target: String, val name: String) : WorkflowIntent
    data class Run(val name: String, val position: Int) : WorkflowIntent
    data class Invalid(val message: String) : WorkflowIntent
}

private const val TITLE = "[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M} &'’._-]{0,47}"
private const val WORKFLOW = "[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M} &'’._-]{0,79}"
private val spacing = Regex("\\s+")
private fun clean(input: String) = input.trim().trimEnd('.', '?', '!').replace(spacing, " ")

private val manage = Regex("""(?:show|manage|list) workflows""", RegexOption.IGNORE_CASE)
private val connect = Regex("""connect ($TITLE) to ($TITLE) as ($WORKFLOW)""", RegexOption.IGNORE_CASE)
private val chooseCopy = Regex(
    """when i choose (?:a |an )?record in ($TITLE),? copy it to ($TITLE) as ($WORKFLOW)""",
    RegexOption.IGNORE_CASE,
)
private val run = Regex("""run ($WORKFLOW) for (?:entry|record) ([0-9]+)""", RegexOption.IGNORE_CASE)
private val workflowWords = Regex(
    """^(?:show workflows?|list workflows?|manage workflows?|connect|copy|when i choose|automatically copy|""" +
        """whenever .+ copy|run workflow|run .+ for (?:entry|record))\b""",
    RegexOption.IGNORE_CASE,
)
private val unsafe = Regex(
        """\b(?:automatically|automatic|whenever|every time|always|email|send|share|sync|online|cloud|external|webhook|api|""" +
        """then|also|delete|remove|update all|all records|each record|every record)\b""",
    RegexOption.IGNORE_CASE,
)

private const val INVALID_WORKFLOW = "Use one local workflow with saved apps and one selected record."

internal fun workflowIntent(text: String): WorkflowIntent? {
    val input = clean(text)
    if (creationRequest.containsMatchIn(input)) return null
    if (input.isEmpty() || !workflowWords.containsMatchIn(input)) return null
    if (!input.isDisplayText(240)) return WorkflowIntent.Invalid(INVALID_WORKFLOW)
    if (unsafe.containsMatchIn(input) || Regex("""(?i) +(?:and +)?connect +""").containsMatchIn(input)) return WorkflowIntent.Invalid(INVALID_WORKFLOW)
    if (manage.matches(input)) return WorkflowIntent.Manage
    connect.matchEntire(input)?.let { m ->
        return WorkflowIntent.Connect(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }
    chooseCopy.matchEntire(input)?.let { m ->
        return WorkflowIntent.Connect(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }
    run.matchEntire(input)?.let { m ->
        val position = m.groupValues[2].toIntOrNull()
            ?: return WorkflowIntent.Invalid("Choose a positive entry number.")
        if (position < 1) return WorkflowIntent.Invalid("Choose a positive entry number.")
        return WorkflowIntent.Run(m.groupValues[1], position)
    }
    return WorkflowIntent.Invalid(INVALID_WORKFLOW)
}
