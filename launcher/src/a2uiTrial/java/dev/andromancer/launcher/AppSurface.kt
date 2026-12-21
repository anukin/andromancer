package dev.andromancer.launcher

import com.google.gson.Gson

internal const val TRIAL_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"
private val json = Gson()

// The host chooses the event and target. Neither a record nor a model can name an app or an action.
internal enum class AppEvent {
    BookControl,
    Increment, Undo, Append, RemoveItem, Previous, Next, NewEntry, CancelEntry, Insert,
    Budget, Browse, BrowseDay, RemoveStart, Key, Start, Pause, Resume, Reset,
    EditFilters, ApplyFilters, ClearFilters, CancelFilters, ChooseDay, PreviousDay, NextDay, GroupPage, CloseGroups,
}

internal data class EventTarget(
    val event: AppEvent,
    val fields: List<String> = emptyList(),
    val index: Int = 0,
)

internal data class AppInput(
    val key: String, val type: ArgumentType, val whole: Boolean, val editable: Boolean, val initial: String,
    val original: String,
)

/** One immutable screen and a private table of permissible interactions. Never serialized to disk. */
internal class AppSurface(
    val id: String,
    val messages: List<String>,
    val targets: Map<String, EventTarget>,
    val inputs: Map<String, AppInput>,
) {
    // A newly bound field may start with a prior draft. Only a difference from the saved
    // value (or the empty form's default) needs protecting when changing layouts.
    fun recordEdit(draft: MutableMap<String, String>, key: String, value: String) {
        val field = inputs.values.single { it.key == key }
        if (value == field.original) draft.remove(key) else draft[key] = value
    }

    fun resolve(surface: String, component: String, type: String, context: Map<String, Any?>): Pair<EventTarget, Record>? {
        val target = targets[component] ?: return null
        if (id != surface || type != target.event.name || context.size != target.fields.size) return null
        val arguments = target.fields.mapIndexed { index, field ->
            val value = context["arg$index"] as? String ?: return null
            if ((target.event != AppEvent.ApplyFilters && value.isBlank()) || value.length > MAX_ITEM_LENGTH) return null
            field to value
        }.toMap()
        return target to arguments
    }
}

private fun message(name: String, id: String, vararg entries: Pair<String, Any>): String =
    json.toJson(mapOf("version" to "v0.9.1", name to mapOf("surfaceId" to id, *entries)))

internal fun dataMessage(id: String, path: String, value: Any): String =
    message("updateDataModel", id, "path" to path, "value" to value)

/**
 * Emit only local Basic Catalog nodes. Keep arbitrary strings in the data model, including
 * user-chosen field labels. Paths, component IDs, variants and edges are all generated here.
 */
internal class SurfaceBuilder(
    private val preview: Boolean,
    private val draft: Record = emptyMap(),
    val layout: LayoutPlan? = null,
) {
    private val nodes = mutableListOf<Map<String, Any>>()
    private val values = linkedMapOf<String, String>()
    private val targets = mutableMapOf<String, EventTarget>()
    private val inputs = mutableMapOf<String, AppInput>()
    private val paths = mutableMapOf<String, Map<String, String>>()
    private var children = mutableListOf<String>()
    private val sections = mutableMapOf<LayoutPart, List<String>>()
    private var sectionStart = 0
    private var agenda = false
    private val id = if (preview) "preview" else "app"

    private fun value(text: String, key: String = "v${values.size}"): Map<String, String> {
        check(values.put(key, text) == null)
        return mapOf("path" to "/$key")
    }

    private fun node(type: String, weight: Int = 0, properties: MutableMap<String, Any>.() -> Unit = {}): String {
        val name = if (nodes.isEmpty()) "root" else "n${nodes.size}"
        val node = mutableMapOf<String, Any>("component" to type, "id" to name)
        nodes.add(node)
        children.add(name)
        if (weight > 0) node["weight"] = weight
        node.properties()
        return name
    }

    private fun nested(body: SurfaceBuilder.() -> Unit): List<String> {
        val outer = children
        children = mutableListOf()
        body()
        return children.also { children = outer }
    }

    // Always build in dependency order (e.g. interval inputs before Start). Only rearrange
    // the root's references. This keeps event targets, indices and field paths intact.
    fun section(part: LayoutPart, body: SurfaceBuilder.() -> Unit) {
        if (layout == null) body() else {
            require(part in layout.kind.parts && part !in sections)
            if (sections.isEmpty()) sectionStart = children.size
            sections[part] = nested(body)
        }
    }

    fun panel(body: SurfaceBuilder.() -> Unit) {
        if (layout?.cards == false) column(body = body) else card(body)
    }

    fun framed(body: SurfaceBuilder.() -> Unit) {
        if (layout?.cards == true) card(body) else body()
    }

    fun column(weight: Int = 0, center: Boolean = false, end: Boolean = false, body: SurfaceBuilder.() -> Unit) {
        node("Column", weight) {
            put("children", nested(body))
            if (center) put("align", "center")
            if (end) put("align", "end")
        }
    }

    fun row(body: SurfaceBuilder.() -> Unit) {
        node("Row") {
            put("align", "center")
            put("children", nested(body))
        }
    }

    fun card(body: SurfaceBuilder.() -> Unit) {
        node("Card") { put("child", nested { column(body = body) }.single()) }
    }

    fun divider() { node("Divider") }

    fun text(text: String, variant: String = "body", weight: Int = 0, liveKey: String? = null) {
        node("Text", weight) {
            put("text", if (liveKey == null) value(text) else value(text, liveKey))
            put("variant", variant)
        }
    }

    fun input(key: String, label: String, initial: String, type: ArgumentType = ArgumentType.TEXT,
              whole: Boolean = false, editable: Boolean = true, weight: Int = 0) {
        val current = draft[key] ?: initial
        val binding = value(current)
        check(paths.put(key, binding) == null)
        // Filters keep their optional typed values and ranges, including blank bounds.
        val picker = type == ArgumentType.DATE && layout?.dateInput == "picker" && '.' !in key
        val name = node(if (picker) "DateTimeInput" else "TextField", weight) {
            put("label", value(label))
            put("value", binding)
            if (picker) put("enableDate", true)
            else put("variant", if (type == ArgumentType.DECIMAL) "number" else "shortText")
        }
        inputs[name] = AppInput(key, type, whole, !preview && editable, current, initial)
    }

    fun button(label: String, event: AppEvent, variant: String = "primary", weight: Int = 0,
               fields: List<String> = emptyList(), index: Int = 0, enabled: Boolean = true,
               description: String? = null) {
        val allowed = !preview && enabled
        val action = mutableMapOf<String, Any>("name" to if (allowed) event.name else "Inactive")
        if (allowed && fields.isNotEmpty()) {
            action["context"] = fields.mapIndexed { i, key -> "arg$i" to paths.getValue(key) }.toMap()
        }
        val name = node("Button", weight) {
            put("child", nested {
                when (event) {
                    AppEvent.PreviousDay -> node("Icon") { put("name", "arrowBack") }
                    AppEvent.NextDay -> node("Icon") { put("name", "arrowForward") }
                    else -> text(label)
                }
            }.single())
            put("variant", variant)
            put("action", mapOf("event" to action))
            if (description != null) put("accessibility", mapOf("label" to description))
        }
        if (allowed) targets[name] = EventTarget(event, fields, index)
    }

    /** The date belongs to both views of a calendar. Keep it above the tabs. */
    fun agendaHeader() { agenda = true }

    private fun assembleSections(plan: LayoutPlan) {
        val visible = plan.order.filter { !sections[it].isNullOrEmpty() }
        val pages = if (agenda) visible - LayoutPart.SUMMARY else visible
        if (!plan.tabs || pages.size < 2) {
            children.addAll(sectionStart, visible.flatMap { sections.getValue(it) })
            return
        }
        val tabs = nested {
            node("Tabs") {
                put("tabs", pages.map { part ->
                    val title = part.tabTitle(agenda)
                    val page = nested { column { children.addAll(sections.getValue(part)) } }.single()
                    mapOf("title" to value(title), "child" to page)
                })
            }
        }
        val header = if (agenda) sections[LayoutPart.SUMMARY].orEmpty() else emptyList()
        children.addAll(sectionStart, header + tabs)
    }

    fun build(body: SurfaceBuilder.() -> Unit): AppSurface {
        column {
            body()
            if (layout != null) assembleSections(layout)
        }
        return AppSurface(id, listOf(
            message("createSurface", id, "catalogId" to TRIAL_CATALOG, "sendDataModel" to false),
            dataMessage(id, "/", values),
            message("updateComponents", id, "components" to nodes),
        ), targets.toMap(), inputs.toMap())
    }
}
