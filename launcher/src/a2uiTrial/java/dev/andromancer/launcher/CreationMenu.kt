package dev.andromancer.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** The layout pass sees only the original words and a fixed menu for the validated design.
 * It cannot choose fields, record values, computations, event names or Android permissions. */
internal class CreationMenu(private val design: Definition) {
    private val kind = LayoutKind.forApp(design)
    private val calendar = design.form?.mode == "calendar"
    private val tracker = kind == LayoutKind.TRACKER
    private val dated = tracker && design.fields.any { it.type == ArgumentType.DATE }
    private val first = when {
        calendar -> linkedMapOf("agenda" to LayoutPart.HISTORY, "entry" to LayoutPart.ENTRY)
        else -> kind.parts.associateBy { it.token }
    }
    // Each position has a finite vocabulary. There are no request-derived grammar literals.
    val choices: List<List<String>> = buildList {
        add(first.keys.toList())
        if (tracker) add(listOf("tabs", "open", "button"))
        if (dated) add(listOf("picker", "typed"))
        add(listOf("compact", "roomy"))
        add(listOf("cards", "flat"))
    }
    val grammar = "root ::= \"unsupported\" | " + choices.mapIndexed { index, options ->
        val separator = if (index == 0) "" else "|"
        options.joinToString(" | ", "(", ")") { "\"$separator$it\"" }
    }.joinToString(" ") + "\n"

    fun prompt(request: String, notes: String): String {
        val text = request.trim()
        val directions = notes.trim()
        require(text.isDisplayText(512) && (directions.isEmpty() || directions.isDisplayText(240)) &&
            listOf(request, notes).none { "|" in it || it.any(Char::isISOControl) } &&
            text.toByteArray().size + directions.toByteArray().size <= 800) { INVALID_LAYOUT_TEXT }
        // Notes must never become a second, unchecked app request.
        requireLocalForm(directions)
        val names = when {
            calendar -> "agenda for looking up events and entry for adding events"
            tracker -> "summary for totals or estimates, history for past entries and entry for recording data"
            else -> first.entries.joinToString(", ") { (token, part) -> "$token = ${part.meaning}" }
        }
        val format = listOfNotNull("first", "view".takeIf { tracker }, "date".takeIf { dated },
            "space", "style").joinToString("|")
        val view = if (tracker) "\nView: tabs for separate pages, open for a visible form, button for a hidden form." else ""
        val date = if (dated) "\nDate: picker (calendar) or typed (keyboard). Prefer picker." else ""
        val picker = if (dated) "|picker" else ""
        val examples = when {
            kind == LayoutKind.BOOK -> """
Examples:
Schedule appointments -> day|compact|cards
Review a client's history -> people|roomy|flat
Check monthly revenue -> reports|compact|flat"""
            calendar -> """
Examples:
Review the schedule -> agenda|tabs|picker|compact|cards
Register visits -> entry|open|picker|roomy|flat"""
            tracker -> """
Examples:
Calculate a total -> summary|tabs$picker|compact|cards
Review earlier records -> history|button$picker|compact|flat
Log data -> entry|open$picker|roomy|cards"""
            else -> ""
        }
        val notesLine = if (directions.isEmpty()) "" else "\nLayout notes: $directions"
        return """<|im_start|>system
Choose the opening layout of an app from its main use. Reply only $format
First: $names.$view$date
Space: compact (tight) or roomy (spacious). Style: cards (panels) or flat (rows).$examples
Layout notes override examples and the app description. Reply unsupported for notes about actions, new features or data changes.<|im_end|>
<|im_start|>user
$text$notesLine<|im_end|>
<|im_start|>assistant
"""
    }

    fun parse(raw: String): LayoutPlan {
        require(raw.length in 1..96) { LAYOUT_INVALID }
        val values = raw.split('|')
        require(values.size == choices.size && values.indices.all { values[it] in choices[it] }) { LAYOUT_INVALID }
        val focus = first.getValue(values.first())
        val ordered = when {
            calendar -> listOf(LayoutPart.SUMMARY, focus) + (first.values - focus)
            else -> listOf(focus) + (kind.parts - focus)
        }
        val code = buildString {
            append(ordered.joinToString(",") { it.token })
            append("|${values[values.lastIndex - 1]}|${values.last()}")
            if (tracker) append("|${values[1]}")
            if (dated) append("|${values[2]}")
        }
        return LayoutPlan.parse(kind, code).checkFor(design)
    }
}

internal const val INVALID_LAYOUT_TEXT = "Use short, single-line layout notes."
internal const val LAYOUT_SKIPPED = "Couldn’t design this layout. You can create the app with its default layout."
internal const val LAYOUT_TIMEOUT = "Layout timed out. The default layout is ready."
internal const val LAYOUT_DECLINED = "The layout request wasn’t supported. Only the default layout is available."

internal sealed interface CreationResult {
    class Proposed(val plan: LayoutPlan) : CreationResult
    class Default(val reason: String) : CreationResult
}

/** No correction loop. One optional, bounded layout call follows successful app validation. */
internal suspend fun creationLayout(
    design: Definition, request: String, notes: String,
    generate: suspend (prompt: String, grammar: String) -> String,
): CreationResult {
    val menu = CreationMenu(design)
    return try {
        val prompt = menu.prompt(request, notes)
        val output = withTimeoutOrNull(60_000L) { generate(prompt, menu.grammar) }
        currentCoroutineContext().ensureActive()
        when (output) {
            null -> CreationResult.Default(LAYOUT_TIMEOUT)
            "unsupported" -> CreationResult.Default(LAYOUT_DECLINED)
            else -> CreationResult.Proposed(menu.parse(output))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        CreationResult.Default("Low memory. The default layout is ready.")
    } catch (_: Exception) {
        // Inference errors can include file or provider details. Keep the original design usable.
        currentCoroutineContext().ensureActive()
        CreationResult.Default(LAYOUT_SKIPPED)
    }
}
