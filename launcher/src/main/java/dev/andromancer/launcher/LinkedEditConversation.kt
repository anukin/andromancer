package dev.andromancer.launcher

internal enum class EditQuestion { SCREEN, TYPE, DEFAULT }

/** Resolves one proposed edit against the design that opened the conversation. */
internal class LinkedEditConversation private constructor(
    private val spec: LinkedSpec,
    private val pending: PendingEdit?,
    val question: EditQuestion?,
    val choices: List<String>,
    val edit: LinkedEdit?,
    val summary: String,
) {
    fun answer(text: String): LinkedEditConversation {
        val reply = editLine(text)
        return when (val step = pending) {
            is PendingAdd -> when (question) {
                EditQuestion.SCREEN -> advance(spec, step.copy(level = spec.chooseScreen(reply, choices)))
                EditQuestion.TYPE -> advance(spec, step.copy(type = editType(reply)))
                EditQuestion.DEFAULT -> advance(spec, step.copy(initial = reply))
                null -> error("Missing clarification.")
            }
            is PendingRename -> completeRename(spec, spec.chooseScreen(reply, choices), step.from, step.to)
            null -> throw IllegalArgumentException("This change is ready for review. Start a new request for another change.")
        }
    }

    companion object {
        fun begin(spec: LinkedSpec, request: String, previous: LinkedEdit? = null): LinkedEditConversation {
            val line = editLine(request)
            val strictFailure = try {
                return complete(spec, linkedEditRequest(spec, line))
            } catch (invalid: IllegalArgumentException) {
                invalid
            }
            val natural = line.replaceFirst(politeEdit, "")
            val command = if (explicitDefault.containsMatchIn(natural)) natural
                else natural.removeSuffix("?").removeSuffix(".").trimEnd(' ')
            if (command != line) spec.layoutRequest(command)?.let {
                linkedDefinition("Linked design", spec).editedLinkedDesign(it)
                return complete(spec, it)
            }
            spec.businessEdit(command)?.let { return complete(spec, it) }
            followupName(command)?.let { return followup(spec, previous, it) }
            renameEdit.matchEntire(command)?.let { return rename(spec, it.groupValues[1]) }
            addEdit.matchEntire(command)?.let { return advance(spec, spec.add(it.groupValues[1])) }
            throw strictFailure
        }

        private fun advance(spec: LinkedSpec, add: PendingAdd): LinkedEditConversation {
            val level = add.level
            val type = add.type
            val initial = add.initial
            val name = add.name.linkedCaption()
            val available = spec.screenLevels().filter { (screen, _) -> (level == null || screen == level) && spec.canAdd(screen, add.name) }
            require(available.isNotEmpty()) { "The field already exists or there is no room for it on the selected screens." }
            if (initial != null && (level == null || type == null)) {
                val types = if (type == null) editTypes.values else listOf(type)
                require(available.any { (screen, _) -> types.any { candidate ->
                    try {
                        addWithDefault(spec, add.name, screen, candidate, initial)
                        true
                    } catch (_: IllegalArgumentException) { false }
                } }) { "Enter one valid default. Put text with punctuation in double quotes." }
            }
            if (level == null) {
                return question(spec, add, EditQuestion.SCREEN, available.map { it.second }, "Which screen needs $name?")
            }
            val screen = spec.screenTitle(level)
            if (type == null) return question(spec, add, EditQuestion.TYPE, editTypes.keys.toList(), "What type is $name in $screen?")
            if (initial == null) {
                val hint = when (type) {
                    ArgumentType.DATE -> "Use YYYY-MM-DD."
                    ArgumentType.DECIMAL -> "Use a non-negative number with up to two decimal places."
                    else -> "Put text with punctuation or words like ‘and’ in double quotes."
                }
                return question(spec, add, EditQuestion.DEFAULT, emptyList(), "What value should existing $screen records use for $name? $hint")
            }
            return complete(spec, addWithDefault(spec, add.name, level, type, initial))
        }

        private fun addWithDefault(spec: LinkedSpec, name: String, level: LinkedLevel, type: ArgumentType, initial: String) =
            linkedEditRequest(spec, "Add ${type.name.lowercase()} field $name to ${spec.screenTitle(level)} with default $initial")

        private fun rename(spec: LinkedSpec, command: String): LinkedEditConversation {
            val scope = renameScope.matchEntire(command)
            val body = scope?.groupValues?.get(1) ?: command
            val level = scope?.groupValues?.get(2)?.let(spec::resolveScreen)
            val matches = spec.screenLevels().filter { level == null || it.first == level }.flatMap { (screen, _) ->
                spec.fieldsAt(screen).mapNotNull { field ->
                    val key = Regex.escape(field.name)
                    val label = Regex.escape(field.name.replace('_', ' '))
                    val match = Regex("(?:$key|$label) +to +(.+)", RegexOption.IGNORE_CASE).matchEntire(body)
                        ?: return@mapNotNull null
                    screen to PendingRename(field.name, match.groupValues[1])
                }
            }
            require(matches.isNotEmpty()) { "Use the current name of a field on the selected screen." }
            val edit = requireNotNull(matches.map { it.second }.distinct().singleOrNull()) {
                "Use the exact current field name with underscores."
            }
            val target = edit.copy(to = conversationField(edit.to))
            if (matches.size == 1) return completeRename(spec, matches.single().first, target.from, target.to)
            return question(spec, target, EditQuestion.SCREEN, matches.map { spec.screenTitle(it.first) },
                "Which screen has the ${target.from.linkedCaption()} field you want to rename?")
        }

        private fun followup(spec: LinkedSpec, previous: LinkedEdit?, to: String): LinkedEditConversation {
            val (level, from) = when (previous) {
                is LinkedEdit.Add -> previous.level to previous.field.name
                is LinkedEdit.Rename -> previous.level to previous.to
                else -> throw IllegalArgumentException("Name the field you want to rename.")
            }
            require(spec.screenLevels().any { it.first == level } && spec.fieldsAt(level).any { it.name == from }) {
                "The previous field is no longer available. Name the field you want to rename."
            }
            return completeRename(spec, level, from, conversationField(to))
        }

        private fun completeRename(spec: LinkedSpec, level: LinkedLevel, from: String, to: String) =
            complete(spec, linkedEditRequest(spec, "Rename $from to $to in ${spec.screenTitle(level)}"))

        private fun question(spec: LinkedSpec, edit: PendingEdit, question: EditQuestion, choices: List<String>, summary: String) =
            LinkedEditConversation(spec, edit, question, choices, null, summary)

        private fun complete(spec: LinkedSpec, edit: LinkedEdit): LinkedEditConversation {
            val summary = when (edit) {
                is LinkedEdit.Add -> "Add ${edit.field.name.linkedCaption()} to ${spec.screenTitle(edit.level)}."
                is LinkedEdit.Rename -> "Rename ${edit.from.linkedCaption()} to ${edit.to.linkedCaption()} in ${spec.screenTitle(edit.level)}."
                else -> "Review the requested design change."
            }
            return LinkedEditConversation(spec, null, null, emptyList(), edit, summary)
        }
    }
}

private sealed interface PendingEdit
private data class PendingAdd(val name: String, val level: LinkedLevel?, val type: ArgumentType?, val initial: String?) : PendingEdit
private data class PendingRename(val from: String, val to: String) : PendingEdit

private val politeEdit = Regex("""^(?:please +)?(?:(?:can|could|would) +you +(?:please +)?|i +(?:want|would +like) +to +)?""",
    RegexOption.IGNORE_CASE)
private val addEdit = Regex("(?:add|track) +(.+)", RegexOption.IGNORE_CASE)
private val renameEdit = Regex("rename +(.+)", RegexOption.IGNORE_CASE)
private val renameScope = Regex("(.+? +to +.+?) +(?:in|on) +(.+)", RegexOption.IGNORE_CASE)
private val addScope = Regex("(.+?) +(?:to|for|in|on) +(.+)", RegexOption.IGNORE_CASE)
private val explicitDefault = Regex(" +with +default(?: +|$)", RegexOption.IGNORE_CASE)
private val typedField = Regex("([a-z]+) +field +(?:(?:called|named) +)?(.+)", RegexOption.IGNORE_CASE)
private val untypedField = Regex("field +(?:called|named) +(.+)", RegexOption.IGNORE_CASE)
private val article = Regex("^(?:a|an|the|each|every) +", RegexOption.IGNORE_CASE)
private val fieldSuffix = Regex(" +field$", RegexOption.IGNORE_CASE)
private val fieldSyntax = Regex("[a-z][a-z0-9_]{0,23}")
private val wordSpace = Regex(" +")
private val unsupportedNameWords = Regex(
    """\b(?:and|or|but|then|also|after|before|not|never|no|nothing|without|to|for|in|on|with|field|called|named|instead|please|add|change|delete|edit|erase|execute|export|merge|open|remove|rename|replace|run|send|share|sync|track|upload)\b""",
)
private val editTypes = mapOf("Text" to ArgumentType.TEXT, "Decimal" to ArgumentType.DECIMAL, "Date" to ArgumentType.DATE)
private val callIt = Regex("call +it +(.+?) +instead", RegexOption.IGNORE_CASE)
private val renameIt = Regex("rename +it +to +(.+)", RegexOption.IGNORE_CASE)

private fun followupName(command: String) = (callIt.matchEntire(command) ?: renameIt.matchEntire(command))?.groupValues?.get(1)

private fun editLine(text: String) = text.trim(' ').also {
    require(it.isDisplayText(512)) { "Enter one change on a single line, up to 512 characters." }
}

private fun editType(text: String) = requireNotNull(editTypes.entries.singleOrNull { it.key.equals(text, true) }?.value) {
    "Choose Text, Decimal, or Date."
}

private fun conversationField(text: String): String {
    val label = text.trim(' ').lowercase()
    val field = label.replace(wordSpace, "_")
    require(fieldSyntax.matches(field) && !unsupportedNameWords.containsMatchIn(label)) {
        "Enter one field name, up to 24 letters, numbers, spaces or underscores, starting with a letter."
    }
    return field
}

private fun LinkedSpec.add(body: String): PendingAdd {
    val exact = addScope.matchEntire(body)?.groupValues?.get(2)?.let { findScreen(it) }
    val default = if (exact != null) null else explicitDefault.findAll(body).firstOrNull { marker ->
        val scope = addScope.matchEntire(body.substring(0, marker.range.first))
        scope == null || findScreen(scope.groupValues[2]) != null
    }
    val initial = default?.let { body.substring(it.range.last + 1).trim(' ').also { value ->
        require(value.isNotEmpty()) { "Enter an explicit default value." }
    } }
    val fieldPart = body.substring(0, default?.range?.first ?: body.length)
    val scope = addScope.matchEntire(fieldPart)
    val level = scope?.groupValues?.get(2)?.let { resolveScreen(it) }
    val label = (scope?.groupValues?.get(1) ?: fieldPart).replaceFirst(article, "")
    val typed = typedField.matchEntire(label)
    val type = typed?.groupValues?.get(1)?.let(::editType)
    val name = typed?.groupValues?.get(2) ?: untypedField.matchEntire(label)?.groupValues?.get(1)
        ?: label.replace(fieldSuffix, "")
    require(typed != null || !fieldSuffix.containsMatchIn(label) || editTypes.keys.none { it.equals(name, true) }) {
        "Enter a name for the new field."
    }
    return PendingAdd(conversationField(name), level, type, initial)
}

private fun LinkedSpec.canAdd(level: LinkedLevel, key: String) =
    fieldsAt(level).let { fields -> fields.size < MAX_FIELDS && fields.none { it.name == key } }

private fun LinkedSpec.screenTitle(level: LinkedLevel) = screenLevels().single { it.first == level }.second

private fun LinkedSpec.chooseScreen(answer: String, choices: List<String>) = requireNotNull(screenLevels().singleOrNull { (_, title) ->
    title.equals(answer, true) && title in choices
}?.first) { "Choose one of the listed screens." }

private fun LinkedSpec.resolveScreen(raw: String) = requireNotNull(findScreen(raw)) { "Use the name of a screen in this app." }

private fun LinkedSpec.findScreen(raw: String): LinkedLevel? {
    val label = raw.trim(' ')
    val bare = label.replaceFirst(article, "")
    val screens = screenLevels()
    return screens.singleOrNull { (_, title) -> title.equals(label, true) }?.first
        ?: screens.singleOrNull { (_, title) -> title.equals(bare, true) }?.first
        ?: screens.singleOrNull { (_, title) -> singularScreenLabel(title).equals(bare, true) }?.first
}

private fun singularScreenLabel(title: String): String {
    val lower = title.lowercase()
    return when {
        lower.endsWith("ies") -> title.dropLast(3) + "y"
        listOf("ches", "shes", "sses", "xes", "zes").any(lower::endsWith) -> title.dropLast(2)
        lower.endsWith('s') && !lower.endsWith("ss") -> title.dropLast(1)
        else -> title
    }
}
