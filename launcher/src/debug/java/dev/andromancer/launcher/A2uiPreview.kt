package dev.andromancer.launcher

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.LocalDate

// The 0.9.1 Basic Catalog and AndroidX A2uiBasicCatalogV1 both use this 0.9 identifier.
internal const val A2UI_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"

/**
 * Isolated, read-only experiment. Each preview owns one surface. No storage, action dispatch,
 * transport or supplied record data is available to this adapter.
 */
internal fun a2uiPreview(definition: Definition): List<String> {
    val design = validateDefinition(definition)
    val spec = requireNotNull(design.form)
    require(spec.mode == "log" || spec.mode == "calendar") { "Preview requires a form." }
    val today = LocalDate.of(2024, 2, 29)
    val rows = List(2) { index ->
        val values = design.fields.associate { field ->
            field.name to when {
                field.type == ArgumentType.DATE -> if (index == 0) today.minusDays(28).toString() else today.toString()
                field.type == ArgumentType.TEXT -> "Example ${index + 1}"
                field.name == spec.budgetField -> if (index == 0) "90" else "100"
                else -> if (index == 0) "12" else "8"
            }
        }
        normalizeRecord(design.fields, values)
    }
    val sample = validateData(design, AppData(records = rows))
    val components = JsonArray()
    val values = JsonObject()
    val children = JsonArray()
    components.add(JsonObject().apply {
        addProperty("component", "Column")
        addProperty("id", "root")
        add("children", children)
    })
    fun line(id: String, text: String, variant: String) {
        children.add(id)
        values.addProperty(id, text)
        components.add(JsonObject().apply {
            addProperty("component", "Text")
            addProperty("id", id)
            addProperty("variant", variant)
            add("text", JsonObject().apply { addProperty("path", "/$id") })
        })
    }
    line("title", design.title, "h2")
    line("notice", "Read-only preview · Sample data", "caption")
    spec.metrics.forEachIndexed { index, metric ->
        line("label$index", metric.label, "caption")
        line("metric$index", metricValue(metric, sample.records, today, sample.budget), "h4")
    }
    sample.records.forEachIndexed { index, row ->
        val description = design.fields.joinToString(" · ") { field ->
            field.name.replace('_', ' ') + "  " + row.getValue(field.name)
        }
        line("entry$index", description, "body")
    }

    fun message(name: String, content: JsonObject.() -> Unit) = JsonObject().apply {
        addProperty("version", "v0.9.1")
        add(name, JsonObject().apply {
            addProperty("surfaceId", "form-preview")
            content()
        })
    }.toString()

    return listOf(
        message("createSurface") {
            addProperty("catalogId", A2UI_CATALOG)
            addProperty("sendDataModel", false)
        },
        message("updateDataModel") {
            addProperty("path", "/")
            add("value", values)
        },
        message("updateComponents") { add("components", components) },
    )
}
