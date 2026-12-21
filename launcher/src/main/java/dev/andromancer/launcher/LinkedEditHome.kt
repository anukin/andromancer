package dev.andromancer.launcher

/** Require an explicit target and a separator so record commands keep their existing routing. */
internal data class LinkedEditHome(val title: String, val request: String)

internal fun linkedEditHome(text: String): LinkedEditHome? {
    val line = text.trim()
    val match = Regex("""(?:edit|change app) (.{1,48}?)(?:\s*[:,] +|\. +)(.+)""",
        RegexOption.IGNORE_CASE).matchEntire(line) ?: return null
    val (title, request) = match.destructured
    return LinkedEditHome(title.trim(), request.trim())
}

internal fun LinkedEditHome.choose(saved: List<SavedDesign>): SavedDesign {
    val targets = saved.filter { it.definition.title.equals(title, ignoreCase = true) }
    require(targets.isNotEmpty()) { "No app has that exact name. Open the saved app to edit it." }
    require(targets.size == 1) { "More than one app has that name. Open the specific app to edit it." }
    return targets.single().also {
        require(it.definition.linked != null) { "Open this app to see its available changes." }
        require(request.isDisplayText(512)) { "Describe one change in up to 512 characters." }
    }
}
