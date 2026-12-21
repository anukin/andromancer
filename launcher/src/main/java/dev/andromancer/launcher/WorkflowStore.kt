package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal data class Workflow(
    val id: Long,
    val name: String,
    val source: SavedDesign,
    val target: SavedDesign,
    val mapping: Map<String, String>,
    val constants: Record = emptyMap(),
)

internal data class WorkflowSelection(
    val sourceVersion: Long,
    val targetVersion: Long,
    val rowId: Long,
    val values: Record,
    val line: Record,
)

internal class WorkflowDraft private constructor(
    val link: Workflow,
    val position: Int,
    private val selection: WorkflowSelection,
) {
    private val available = AtomicBoolean(true)
    val values: Record get() = selection.values
    val line: Record get() = selection.line

    fun revoke() = available.set(false)

    internal fun consume(): WorkflowSelection {
        require(available.compareAndSet(true, false)) { "Review the workflow again." }
        return selection
    }

    companion object {
        internal fun read(db: SQLiteDatabase, link: Workflow, position: Int) =
            WorkflowDraft(link, position, db.workflowSelection(link, position))
    }
}

internal const val MAX_WORKFLOWS = 32
private const val WORKFLOW_CHANGED = "The workflow changed. Review it again."
private const val WORKFLOW_COPIED = "This source entry was already copied by this workflow."

internal fun SavedDesign.canCopyRows() = definition.fields.isNotEmpty() &&
    (definition.form != null || definition.kind == "records") &&
    registerApp(id, revision, definition).actions.any { it.name == "insert" && it.writes }

/** One entry per target field, with the compatible source field names for that slot. */
internal fun SavedDesign.workflowFieldsFor(target: SavedDesign): Map<String, List<String>> {
    if (id == target.id || !canCopyRows() || !target.canCopyRows() ||
        target.definition.form?.budgetField != null) return emptyMap()
    return target.definition.fields.associate { field ->
        field.name to definition.fields.filter { it.type == field.type }.map { it.name }
    }
}

internal fun validateWorkflow(
    name: String,
    source: SavedDesign,
    target: SavedDesign,
    mapping: Map<String, String>,
    constants: Record = emptyMap(),
): Workflow {
    require(name.isDisplayText(80) && workflowIntent("Run $name for entry 1") == WorkflowIntent.Run(name, 1)) {
        "Choose a short workflow name with letters or numbers, like Copy order."
    }
    val choices = source.workflowFieldsFor(target)
    require(choices.isNotEmpty()) { "Choose two different entry apps with a destination that only adds a row." }
    require(mapping.isNotEmpty() && mapping.keys.intersect(constants.keys).isEmpty() &&
        mapping.keys + constants.keys == choices.keys) {
        "Map at least one source field and set exactly one value for each destination field."
    }
    require(mapping.all { (key, sourceField) -> sourceField in choices.getValue(key) }) {
        "Map fields with matching types."
    }
    val normalized = target.definition.fields.filter { it.name in constants }.associate {
        it.name to it.normalize(constants.getValue(it.name))
    }
    return Workflow(0, name, source, target, immutableFields(mapping), immutableFields(normalized))
}

private fun immutableFields(fields: Record): Record = Collections.unmodifiableMap(fields.toMap())

private fun SQLiteDatabase.hasWorkflows(): Boolean = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='workflows'", null,
).use { it.moveToFirst() }

internal fun SQLiteDatabase.installWorkflows() {
    execSQL("""CREATE TABLE IF NOT EXISTS workflows (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        name TEXT NOT NULL,
        source_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        source_revision INTEGER NOT NULL,
        target_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        target_revision INTEGER NOT NULL,
        mapping TEXT NOT NULL,
        constants TEXT NOT NULL,
        CHECK(source_id<>target_id))""")
    execSQL("CREATE INDEX IF NOT EXISTS workflows_source ON workflows(source_id)")
    execSQL("CREATE INDEX IF NOT EXISTS workflows_target ON workflows(target_id)")
    // record_rows IDs may be reused. Delete the receipt with the original source row,
    // but retain it if a copy is deleted from the destination app.
    execSQL("""CREATE TABLE IF NOT EXISTS workflow_copies (
        workflow_id INTEGER NOT NULL REFERENCES workflows(id) ON DELETE CASCADE,
        source_row_id INTEGER NOT NULL REFERENCES record_rows(id) ON DELETE CASCADE,
        PRIMARY KEY(workflow_id, source_row_id))""")
    execSQL("CREATE INDEX IF NOT EXISTS workflow_copies_source ON workflow_copies(source_row_id)")
}

internal fun encodeWorkflowFields(fields: Record): String = JSONObject(fields.toSortedMap()).toString()

private fun decodeWorkflowFields(payload: String): Record {
    val json = JSONObject(payload)
    return buildMap {
        for (key in json.keys()) put(key, requireNotNull(json.get(key) as? String))
    }
}

internal fun SQLiteDatabase.currentWorkflows(id: Long? = null, includeChanged: Boolean = false): List<Workflow> {
    if (!hasWorkflows()) return emptyList()
    val key = (id ?: 0).toString()
    return rawQuery(
        """SELECT w.id,w.name,w.source_id,w.source_revision,s.definition,w.target_id,w.target_revision,
                  t.definition,w.mapping,w.constants
           FROM workflows w
           JOIN revisions s ON s.app_id=w.source_id AND s.revision=w.source_revision
           JOIN revisions t ON t.app_id=w.target_id AND t.revision=w.target_revision
           WHERE (?='1' OR (s.revision=(SELECT max(revision) FROM revisions WHERE app_id=w.source_id)
           AND t.revision=(SELECT max(revision) FROM revisions WHERE app_id=w.target_id)))
           AND (?='0' OR w.id=?)
           ORDER BY w.id LIMIT ?""", arrayOf(if (includeChanged) "1" else "0", key, key, (MAX_WORKFLOWS + 1).toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val source = SavedDesign(rows.getLong(2), rows.getInt(3), parseDefinition(rows.getString(4)))
                val target = SavedDesign(rows.getLong(5), rows.getInt(6), parseDefinition(rows.getString(7)))
                add(validateWorkflow(rows.getString(1), source, target, decodeWorkflowFields(rows.getString(8)),
                    decodeWorkflowFields(rows.getString(9))).copy(id = rows.getLong(0)))
            }
            check(size <= MAX_WORKFLOWS)
        }
    }
}

internal fun AppStore.allWorkflows(): List<Workflow> = transaction(false) { currentWorkflows(includeChanged = true) }

internal fun AppStore.workflows(): List<Workflow> = transaction(false) { currentWorkflows() }

internal fun AppStore.saveWorkflow(
    name: String,
    source: SavedDesign,
    target: SavedDesign,
    mapping: Map<String, String>,
    constants: Record = emptyMap(),
): Workflow {
    val link = validateWorkflow(name, source, target, mapping, constants)
    return forDesign(source, writing = true, related = target) {
        val existing = currentWorkflows()
        require(currentWorkflows(includeChanged = true).size < MAX_WORKFLOWS) { "Forget an old workflow to make room for another." }
        require(existing.none { it.name.equals(link.name, ignoreCase = true) }) { "Choose a different workflow name." }
        installWorkflows()
        val values = ContentValues().apply {
            put("name", link.name)
            put("source_id", source.id)
            put("source_revision", source.revision)
            put("target_id", target.id)
            put("target_revision", target.revision)
            put("mapping", encodeWorkflowFields(link.mapping))
            put("constants", encodeWorkflowFields(link.constants))
        }
        link.copy(id = insertOrThrow("workflows", null, values))
    }
}

internal fun AppStore.forgetWorkflow(link: Workflow) {
    transaction(true) {
        require(hasWorkflows() && delete("workflows",
            "id=? AND name=? AND source_id=? AND source_revision=? AND target_id=? AND target_revision=? " +
                "AND mapping=? AND constants=?",
            arrayOf(link.id.toString(), link.name, link.source.id.toString(), link.source.revision.toString(),
                link.target.id.toString(), link.target.revision.toString(), encodeWorkflowFields(link.mapping),
                encodeWorkflowFields(link.constants))) == 1) { WORKFLOW_CHANGED }
    }
}

private fun SQLiteDatabase.workflowSelection(link: Workflow, position: Int): WorkflowSelection {
    require(link.id > 0) { WORKFLOW_CHANGED }
    val saved = currentWorkflows(link.id).singleOrNull()
    require(saved == link) { WORKFLOW_CHANGED }
    val row = entryAt(link.source, position)
    require(rawQuery(
        "SELECT 1 FROM workflow_copies WHERE workflow_id=? AND source_row_id=?",
        arrayOf(link.id.toString(), row.id.toString()),
    ).use { !it.moveToFirst() }) { WORKFLOW_COPIED }
    val selectedFields = link.mapping.values.toSet()
    val values = row.value.filterKeys { it in selectedFields }
    val target = link.target
    require(recordCount(target.id) < MAX_STORED_ROWS) { "Entry limit reached." }
    val input = link.mapping.mapValues { (_, key) -> values.getValue(key) } + link.constants
    val line = normalizeRecord(target.definition.fields, input)
    val data = AppData(budget = savedBudget(target.id))
    val sample = SavedApp(target.id, target.revision, target.definition, data)
    val result = executeAction(sample, AppCall(target.id, target.revision, "insert", line))
    check(result.data.records.single() == line)
    checkUnique(target, RecordColumns(target.definition.fields), line, null)
    return WorkflowSelection(recordVersion(link.source.id), recordVersion(target.id), row.id,
        immutableFields(values), immutableFields(line))
}

internal fun AppStore.reviewWorkflow(link: Workflow, position: Int): WorkflowDraft =
    forDesign(link.source, writing = false, related = link.target) { WorkflowDraft.read(this, link, position) }

internal fun AppStore.confirmWorkflow(draft: WorkflowDraft): SavedApp {
    val previous = draft.consume()
    val link = draft.link
    val target = link.target
    return forDesign(link.source, writing = true, related = target) {
        val selected = workflowSelection(link, draft.position)
        require(selected == previous) { "The entries changed. Review the workflow again." }
        val written = writeEntry(target, AppCall(target.id, target.revision, "insert", selected.line))
        check(written.changed == selected.line)
        insertOrThrow("workflow_copies", null, ContentValues().apply {
            put("workflow_id", link.id)
            put("source_row_id", selected.rowId)
        })
        val db = this
        with(this@confirmWorkflow) { db.current(target.id, target.revision) }
    }
}
