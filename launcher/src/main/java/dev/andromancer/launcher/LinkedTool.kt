package dev.andromancer.launcher

import androidx.compose.runtime.Composable

internal fun linkedTool(text: String, model: PhoneModel? = null): LocalTool? {
    if (text.trim().lowercase() in setOf("new business app", "business app")) return BusinessBuilder()
    if (businessRequest(text)) return BusinessBuilder(text.trim(), model)
    if (text.trim().lowercase().trimEnd('.', '!', '?') in setOf(
        "linked apps", "new linked app", "create linked app", "make a linked app", "design linked app"
    )) return LinkedTool()
    // Fully specified, familiar commands keep their instant local path even when Qwen is selected.
    var reason: String? = null
    try {
        linkedChainRequest(text)?.let { return LinkedTool(it) }
        linkedRequest(text)?.let { return LinkedTool(it) }
    } catch (invalid: IllegalArgumentException) {
        reason = invalid.message ?: "Check the field names and calculation."
    }
    if (!mentionsLinkedDesign(text)) return reason?.let { LinkedTool(message = it) }
    val plan = try {
        planLinked(text.trim())
    } catch (invalid: IllegalArgumentException) {
        return LinkedTool(message = reason ?: invalid.message)
    }
    if (model?.isQwen != true) return LinkedTool(
        message = "Select a Qwen3 model for this request or enter the screens below."
    )
    return LinkedModelTool(text.trim(), plan, model)
}

internal class LinkedTool(
    val initial: Definition? = null,
    val message: String? = null,
    private val generatedBy: PhoneModel? = null,
    private val manual: Boolean = false,
) : LocalTool {
    var reviewed: Definition? = initial
        private set

    fun review(design: Definition?) {
        reviewed = design?.also { require(it.linked != null) }
    }

    override fun dispose() { reviewed = null }

    @Composable override fun Screen(work: Workspace) {
        if (initial == null && message == null && !manual && work.phone?.isQwen == true) {
            LinkedRequestScreen(work)
        } else {
            LinkedEditor(work, initial, ::review, { work.createLinked(this, it) },
                { work.showTool(null) }, message, generatedBy)
        }
    }
}
