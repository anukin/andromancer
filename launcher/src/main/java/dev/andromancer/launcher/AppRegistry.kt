package dev.andromancer.launcher

/** Discovery includes the call contract, never a copy of the user's data. */
internal data class RegisteredApp(
    val id: Long,
    val revision: Int,
    val title: String,
    val kind: String,
    val actions: List<ActionSpec>,
    // Discovery is safe. These actions require a separate review and never run through invoke or act.
    val reviewedActions: List<ActionSpec> = emptyList(),
)

internal enum class ArgumentType { TEXT, POSITION, DECIMAL, DATE }

internal data class ActionSpec(
    val name: String,
    val writes: Boolean,
    val required: Map<String, ArgumentType> = emptyMap(),
    val optional: Map<String, ArgumentType> = emptyMap(),
) {
    fun checkArguments(arguments: Map<String, String>) {
        require(arguments.keys.containsAll(required.keys) &&
            arguments.keys.all { it in required || it in optional }) { "Check the action arguments." }
    }
}

internal data class AppCall(
    val id: Long,
    val revision: Int,
    val action: String,
    val arguments: Map<String, String> = emptyMap(),
)

internal sealed interface ActionResult {
    data class Count(val value: Int) : ActionResult
    data class Rows(val values: List<Record>) : ActionResult
    data class Sum(val field: String, val value: String) : ActionResult
    data class Items(val values: List<String>) : ActionResult
}

internal fun registerApp(id: Long, revision: Int, definition: Definition): RegisteredApp {
    val design = validateDefinition(definition)
    if (design.linked != null) return RegisteredApp(id, revision, design.title, design.kind, emptyList())
    if (design.appointments != null) return RegisteredApp(id, revision, design.title, design.kind,
        actions = emptyList(), reviewedActions = appointmentActions + bookingActions)
    design.form?.let {
        return RegisteredApp(id, revision, design.title, design.kind, formActions(design.fields, it))
    }
    if (design.kind == "records") {
        return RegisteredApp(id, revision, design.title, design.kind,
            recordActions(design.fields, cycle = isPeriodTracker(design)))
    }
    val actions = design.actions.map { name ->
        when (name) {
            "increment", "undo" -> ActionSpec(name, true)
            "append" -> ActionSpec(name, true, mapOf("value" to ArgumentType.TEXT))
            "remove" -> ActionSpec(name, true, mapOf(
                "value" to ArgumentType.TEXT, "position" to ArgumentType.POSITION
            ))
            else -> throw IllegalArgumentException("Unsupported action.")
        }
    } + ActionSpec("read", false)
    return RegisteredApp(id, revision, design.title, design.kind, actions)
}

internal data class Execution(val data: AppData, val result: ActionResult, val writes: Boolean)

internal fun SavedDesign.checkedReview(call: AppCall, writes: Boolean) {
    require(id == call.id && revision == call.revision) { "Reopen the current app version." }
    val contract = registerApp(id, revision, definition)
    val action = requireNotNull(contract.reviewedActions.singleOrNull {
        it.name == call.action && it.writes == writes
    }) { "That review is unavailable." }
    action.checkArguments(call.arguments)
}

/** Recheck the actual saved version, including for direct SQL reads. */
internal fun SavedDesign.checkedAction(call: AppCall): ActionSpec {
    require(id == call.id && revision == call.revision) { "Reopen the current app version." }
    val contract = registerApp(id, revision, definition)
    val action = requireNotNull(contract.actions.singleOrNull { it.name == call.action }) {
        "That action is unavailable."
    }
    action.checkArguments(call.arguments)
    return action
}

internal fun executeAction(app: SavedApp, call: AppCall): Execution {
    require(app.overview == null) { "Use the saved app to work with paged entries." }
    val action = app.design().checkedAction(call)
    val current = validateData(app.definition, app.data)
    if (app.definition.kind == "form") return executeForm(app.definition, current, action.name, call.arguments)
    if (app.definition.kind == "records") {
        return executeRecords(app.definition.fields, current, action, call.arguments,
            cycle = isPeriodTracker(app.definition))
    }
    val next = when (action.name) {
        "read" -> current
        "remove" -> {
            val position = call.arguments.getValue("position")
            val number = position.toIntOrNull()
            require(number != null && number in 1..current.items.size && number.toString() == position &&
                current.items[number - 1] == call.arguments["value"]) { "Check the item and its position." }
            current.copy(items = current.items.filterIndexed { index, _ -> index != number - 1 })
        }
        else -> applyAction(app.definition, current, action.name, call.arguments["value"].orEmpty())
    }
    val checked = validateData(app.definition, next)
    val result = if (app.definition.kind == "counter") ActionResult.Count(checked.count)
        else ActionResult.Items(checked.items)
    return Execution(checked, result, action.writes)
}
