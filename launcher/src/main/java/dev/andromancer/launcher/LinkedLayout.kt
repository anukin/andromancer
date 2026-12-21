package dev.andromancer.launcher

import java.util.Collections

/**
 * Screen numbers are the existing storage identities. Field numbers are positions in the
 * append-only schema, never positions in a rendered form. An empty list uses the original UI.
 */
internal data class ScreenLayout(val screen: Int, val fields: List<Int>, val columns: Int = 1)

internal fun LinkedSpec.screenFields(screen: Int): List<RecordField> = when (screen) {
    0 -> parentFields
    1 -> childFields
    2 -> requireNotNull(details).fields
    else -> relatedScreen(screen).fields
}

internal fun LinkedSpec.defaultScreens() = listNames().keys.map { ScreenLayout(it, screenFields(it).indices.toList()) }

internal fun LinkedSpec.screens() = presentation.ifEmpty { defaultScreens() }

internal fun LinkedSpec.panel(screen: Int) = presentation.firstOrNull { it.screen == screen }
    ?: ScreenLayout(screen, screenFields(screen).indices.toList())

internal fun LinkedSpec.displayFields(screen: Int): List<RecordField> {
    val schema = screenFields(screen)
    return panel(screen).fields.map { schema[it] }
}

private const val BAD_LAYOUT = "Keep each screen and field exactly once. Choose one or two columns."

internal fun LinkedSpec.checkedPresentation(): List<ScreenLayout> {
    if (presentation.isEmpty()) return emptyList()
    val defaults = defaultScreens()
    require(presentation != defaults &&
        presentation.map { it.screen }.sorted() == defaults.map { it.screen }) { BAD_LAYOUT }
    return Collections.unmodifiableList(presentation.map { panel ->
        val indices = screenFields(panel.screen).indices.toList()
        require(panel.fields.sorted() == indices && panel.columns in 1..minOf(indices.size, 2)) { BAD_LAYOUT }
        panel.copy(fields = Collections.unmodifiableList(panel.fields.toList()))
    })
}

internal fun LinkedSpec.arranged(panels: List<ScreenLayout>): LinkedSpec =
    copy(presentation = panels.takeUnless { it == defaultScreens() }.orEmpty())

/** Called only by append edits. Decode never repairs incomplete or duplicated preferences. */
internal fun LinkedSpec.appendToLayout(updated: LinkedSpec): LinkedSpec {
    if (presentation.isEmpty()) return updated
    val additions = updated.defaultScreens().associateBy { it.screen }.toMutableMap()
    val kept = presentation.map { panel ->
        val schema = requireNotNull(additions.remove(panel.screen))
        panel.copy(fields = panel.fields + schema.fields.drop(panel.fields.size))
    }
    return updated.arranged(kept + additions.values)
}

// Up to six screens with six fields each. ASCII digits keep the design within its byte budget.
internal fun List<ScreenLayout>.layoutCode(): String = joinToString("|") {
    "${it.screen}:${it.columns}:" + it.fields.joinToString("")
}

internal fun parsePresentation(code: String): List<ScreenLayout> {
    require(code.length in 1..65) { BAD_LAYOUT }
    return code.split('|').map { token ->
        require(token.matches(Regex("[0-5]:[12]:[0-5]{1,6}"))) { BAD_LAYOUT }
        ScreenLayout(token[0].digitToInt(), token.substring(4).map { it.digitToInt() }, token[2].digitToInt())
    }
}

/** The path is a sequence of screen IDs. The owner at each hop must be selected by the user. */
internal fun LinkedSpec.pathTo(screen: Int): List<Int> {
    require(screen in listNames()) { BAD_LAYOUT }
    return when (screen) {
        0 -> listOf(0)
        1 -> listOf(0, 1)
        2 -> listOf(0, 1, 2)
        else -> pathTo(relatedScreen(screen).owner) + screen
    }
}

internal fun <T> List<T>.moveItem(index: Int, step: Int): List<T> {
    require(step in setOf(-1, 1) && index in indices && index + step in indices) { BAD_LAYOUT }
    return toMutableList().apply { add(index + step, removeAt(index)) }
}
