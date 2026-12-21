package dev.andromancer.launcher

/** Ephemeral references are scoped to one conversation on Home. */
internal sealed interface Prompt {
    data class InvoiceChoice(val request: InvoiceReminderRequest, val options: List<SavedDesign>) : Prompt
    data class InvoiceReview(val source: SavedDesign, val reminder: InvoiceReminder?) : Prompt
    data class Edit(val request: String, val options: List<SavedDesign>) : Prompt
    data class Approve(val schedule: Schedule) : Prompt
    data class Create(val design: Definition) : Prompt
    data class Choose(val request: AppRequest, val options: List<RegisteredApp>) : Prompt
}

internal fun inlineList(text: String): Definition? {
    if (!text.trim().startsWith("create ", true)) return null
    val design = try { localDefinition(text) } catch (_: IllegalArgumentException) { return null }
    return if (design.kind == "list") localDefinition("enable removal", design) else null
}

internal fun followUp(input: String): AppRequest? {
    val text = input.trim().trimEnd('?', '.', '!').replace('’', '\'')
    val lower = text.lowercase()
    return when {
        lower in listOf("what's left", "what is left", "what remains", "what's on it", "read it") ->
            AppRequest("list", "read")
        lower in listOf("increment it", "one more", "undo", "what's the count", "what is the count") ->
            AppRequest("counter", when (lower) {
                "increment it", "one more" -> "increment"
                "undo" -> "undo"
                else -> "read"
            })
        lower.startsWith("add ") && " to " !in lower && " for " !in lower ->
            parseCommand("$text to list")?.copy(target = null)
        lower.startsWith("remove ") && " from " !in lower ->
            parseCommand("$text from list")?.copy(target = null)
        else -> null
    }
}

internal fun resolveTargets(
    command: AppRequest, registry: List<RegisteredApp>, context: RegisteredApp?,
): List<RegisteredApp> {
    val eligible = registry.filter(command::matches)
    if (command.target == null && context != null && command.kind == context.kind) {
        require(context in eligible) { "The previous app changed or lacks that action. Name the app again." }
        return listOf(context)
    }
    require(eligible.isNotEmpty()) { "No matching app supports this action." }
    return eligible
}

internal fun RegisteredApp.label() = "$title · #$id"

internal fun SavedDesign.label() = "${definition.title} · #$id"

internal fun List<SavedDesign>.chooseDesign(text: String): SavedDesign? {
    val choice = text.trim()
    val index = choice.toIntOrNull()
    return if (index != null) getOrNull(index - 1)
        else singleOrNull { it.label().equals(choice, true) || it.definition.title.equals(choice, true) }
}

internal fun Prompt.Choose.select(text: String): RegisteredApp? {
    val key = text.trim()
    val number = key.toIntOrNull()
    if (number != null && number in 1..options.size) return options[number - 1]
    return options.singleOrNull { it.title.equals(key, true) || it.label().equals(key, true) }
}
