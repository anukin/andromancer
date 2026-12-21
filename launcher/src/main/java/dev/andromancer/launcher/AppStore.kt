package dev.andromancer.launcher

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.time.LocalDate
import java.util.UUID

/** Home and question planning can work from designs without opening any app's records. */
internal data class SavedDesign(val id: Long, val revision: Int, val definition: Definition)

internal data class CommandResponse(val source: SavedDesign, val result: ActionResult, val message: String)

internal data class SavedApp(
    val id: Long,
    val revision: Int,
    val definition: Definition,
    val data: AppData,
    val overview: RecordOverview? = null,
    val recordVersion: Long = 0,
    val bookCounts: BookCounts? = null,
    val linkedCounts: LinkedCounts? = null,
) {
    fun design() = SavedDesign(id, revision, definition)
    val entryCount get() = overview?.count ?: data.records.size
}

/** Synchronous storage. Call from an IO dispatcher. A null name selects an in-memory test database. */
internal class AppStore(context: Context, databaseName: String? = "generated-apps.db") :
    SQLiteOpenHelper(
        context.applicationContext, databaseName, null, 6,
        // Android's default corruption handler can delete the database. Keep the original intact.
        DatabaseErrorHandler { throw SQLiteException("Saved apps need recovery.") },
    ) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE apps (
                id INTEGER PRIMARY KEY,
                count INTEGER NOT NULL CHECK (count BETWEEN 0 AND 2147483647),
                items TEXT NOT NULL,
                records TEXT NOT NULL DEFAULT '[]',
                budget TEXT
            )"""
        )
        db.execSQL(
            """CREATE TABLE revisions (
                app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL CHECK (revision BETWEEN 1 AND 2147483647),
                definition TEXT NOT NULL,
                PRIMARY KEY (app_id, revision)
            )"""
        )
        db.createRecordRows()
        db.trackRecordChanges()
        db.createAppIdentities()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion !in 1..5 || newVersion != 6) {
            throw SQLiteException("Saved apps need a database migration.")
        }
        if (oldVersion < 5) {
            if (oldVersion == 4) db.addFoldedKeys() else db.migrateRecordPayloads(oldVersion)
            db.trackRecordChanges()
        }
        db.createAppIdentities()
    }

    // Preserve existing foreign keys and never recycle an app ID, even after deleting the last
    // app. The key is allocated just before its parent in the same write transaction.
    private fun SQLiteDatabase.createAppIdentities() {
        execSQL("""CREATE TABLE app_identities (
            id INTEGER PRIMARY KEY AUTOINCREMENT REFERENCES apps(id)
                ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
            shortcut TEXT UNIQUE
        )""")
        execSQL("INSERT INTO app_identities (id) SELECT id FROM apps")
    }

    private fun SQLiteDatabase.migrateRecordPayloads(oldVersion: Int) {
        val db = this
        if (oldVersion < 2) db.execSQL("ALTER TABLE apps ADD COLUMN records TEXT NOT NULL DEFAULT '[]'")
        if (oldVersion < 3) db.execSQL("ALTER TABLE apps ADD COLUMN budget TEXT")
        // SQLiteOpenHelper owns one transaction for DDL, all apps and user_version.
        // Visit every parent, including any with a missing or invalid revision.
        db.createRecordRows()
        val ids = db.rawQuery("SELECT id FROM apps ORDER BY id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
        for (id in ids) {
            val app = requireNotNull(db.load(id, legacy = true).singleOrNull()) { "Missing saved design." }
            val rows = app.data.records
            if (rows.isNotEmpty()) {
                val columns = RecordColumns(app.definition.fields)
                for (row in rows) db.insertRecord(id, columns, row)
                check(db.readRecords(id, columns.fields) == rows)
            }
            // Only retire the old payload after an exact round trip. An exception
            // anywhere, even on a later app, restores the original database.
            val values = ContentValues().apply {
                put("records", "[]")
                put("budget", app.data.budget)
            }
            check(db.update("apps", values, "id = ?", arrayOf(id.toString())) == 1)
        }
    }

    fun all(): List<SavedApp> = snapshot { load() }

    fun get(id: Long): SavedApp = snapshot { current(id) }

    fun changeBook(app: SavedApp, change: BookChange): Pair<SavedApp, Long> = forDesign(app.design(), true) {
        val row = applyBooking(app, change)
        current(app.id, app.revision) to row
    }

    private fun <T> readEntries(app: SavedApp, read: SQLiteDatabase.(SavedDesign) -> T) = snapshot {
        val source = currentDesign(app.id, app.revision)
        require(recordVersion(app.id) == app.recordVersion) { RECORDS_CHANGED }
        read(source)
    }

    fun recordPage(app: SavedApp, after: PageCursor? = null, search: String = "", day: LocalDate? = null,
        filters: Record = emptyMap()) = readEntries(app) {
        readPage(it, app.recordVersion, after, search, day, filters)
    }

    fun metricsOn(app: SavedApp, day: LocalDate) = readEntries(app) { storedMetrics(it, app.data.budget, day) }
    fun groupPage(app: SavedApp, offset: Int, lookAhead: Boolean = false, today: LocalDate = LocalDate.now()) =
        readEntries(app) { groupPage(it, offset, lookAhead, today) }
    fun recipients(app: SavedApp, search: String, offset: Int, lookAhead: Boolean = false) =
        readEntries(app) { recipients(it, search, offset, lookAhead) }
    fun invoiceRows(app: SavedApp, customer: String) = readEntries(app) { invoiceRows(it, customer) }

    fun create(definition: Definition): SavedApp = createConfigured(definition) {}

    /** The optional renderer can attach settings to revision one in this same transaction. */
    internal fun createConfigured(
        definition: Definition, initialize: SQLiteDatabase.(SavedDesign) -> Unit,
    ): SavedApp = write {
        val initial = validateDefinition(definition)
        val data = validateData(initial, AppData())
        val id = insertOrThrow("app_identities", "shortcut", ContentValues())
        check(insertOrThrow("apps", null, data.values().apply { put("id", id) }) == id)
        appendRevision(id, 1, initial, data).also { initialize(it.design()) }
    }

    /** A user chooses an app to pin. Neither its name nor its numeric ID is a launch credential. */
    fun shortcutFor(source: SavedDesign): String = write {
        require(currentDesign(source.id, source.revision) == source) { "Reopen the app to pin it." }
        val args = arrayOf(source.id.toString())
        val existing = rawQuery("SELECT shortcut FROM app_identities WHERE id = ?", args).use {
            check(it.moveToFirst())
            it.getString(0)
        }
        existing ?: UUID.randomUUID().toString().also { key ->
            val values = ContentValues().apply { put("shortcut", key) }
            check(update("app_identities", values, "id = ? AND shortcut IS NULL", args) == 1)
        }
    }

    fun openShortcut(key: String): SavedApp = snapshot {
        val id = rawQuery("SELECT id FROM app_identities WHERE shortcut = ?", arrayOf(key)).use {
            require(it.moveToFirst()) { SHORTCUT_UNAVAILABLE }
            it.getLong(0)
        }
        current(id)
    }

    /** Confirm the exact open app before removing any rows. The shortcut key cascades with its parent. */
    fun deleteApp(reviewed: SavedApp): String? = write {
        val app = current(reviewed.id)
        // The day-dependent metrics in a paged overview can change without a write.
        require(app.design() == reviewed.design() && app.data == reviewed.data &&
            app.recordVersion == reviewed.recordVersion && app.entryCount == reviewed.entryCount &&
            app.bookCounts == reviewed.bookCounts && app.linkedCounts == reviewed.linkedCounts) {
            "This app changed. Reopen it before deleting."
        }
        val args = arrayOf(app.id.toString())
        val key = rawQuery("SELECT shortcut FROM app_identities WHERE id = ?", args).use {
            check(it.moveToFirst())
            it.getString(0)
        }
        check(delete("record_rows", "app_id = ?", args) == app.entryCount)
        check(delete("revisions", "app_id = ?", args) == app.revision)
        check(delete("apps", "id = ?", args) == 1)
        key
    }

    fun edit(id: Long, expected: Int, definition: Definition): SavedApp =
        revise(id, expected) { definition }

    /** A reviewed field addition is the only path that can extend a populated schema. */
    fun evolve(app: SavedApp, requested: FormEvolution): SavedApp = write {
        val source = currentDesign(app.id, app.revision)
        require(source == app.design() && app.revision < Int.MAX_VALUE) { "Reopen the saved app." }
        require(recordVersion(app.id) == app.recordVersion && recordCount(app.id) == app.entryCount) {
            "The entries changed. Preview the new field again."
        }
        val change = validateEvolution(source.definition, requested)
        val field = change.field
        val columns = RecordColumns(change.design.fields)
        val initial = columns.initialValue(field, change.defaultValue)
        // Never overwrite a slot that already holds data. Any failure also rolls back the revision.
        val unused = initial.keySet().joinToString(" AND ") { "$it IS NULL" }
        val count = update("record_rows", initial, "app_id = ? AND $unused", arrayOf(app.id.toString()))
        require(count == app.entryCount) { "An existing field conflicts with the new one." }
        appendRevision(app.id, app.revision + 1, change.design, app.data)
    }

    fun restore(id: Long, expected: Int, revision: Int): SavedApp =
        revise(id, expected) { readVersion(id, revision) }

    fun history(id: Long): List<Int> = safely {
        readableDatabase.rawQuery(
            "SELECT revision FROM revisions WHERE app_id = ? ORDER BY revision DESC",
            arrayOf(id.toString()),
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) add(rows.getInt(0))
            }.also { require(it.isNotEmpty()) { "Saved app not found." } }
        }
    }

    fun version(id: Long, revision: Int): Definition = safely {
        readableDatabase.readVersion(id, revision)
    }

    fun registry(): List<RegisteredApp> = designs().map { registerApp(it.id, it.revision, it.definition) }

    fun reviewEntry(plan: EntryPlan) = snapshot { EntryDraft(plan, entryChanges(plan)) }

    fun checkStock(permit: StockPermit): StockAnswer {
        val query = permit.consume()
        return snapshot { readStock(query, currentDesign(query.source.id, query.source.revision)) }
    }

    fun stockPlans(order: StockOrder, request: EntryRequest.Invoice, preferred: InvoiceTarget?) = snapshot {
        order.validate(order.source, request)
        checkInventory(order.source, order.version)
        order.plans(request, designs(), preferred)
    }

    private fun SQLiteDatabase.checkInventory(stock: SavedDesign, expected: Long?) {
        require(currentDesign(stock.id, stock.revision) == stock) { "The stock app changed. Ask again." }
        require(expected == null || recordVersion(stock.id) == expected) {
            "Inventory changed. Check stock again before invoicing."
        }
    }

    private fun SQLiteDatabase.entryChanges(plan: EntryPlan): List<EntryChange> {
        val source = plan.source
        require(currentDesign(source.id, source.revision) == source) {
            "The app changed. Ask again."
        }
        val stock = plan.stock ?: return listOf(prepareEntry(plan))
        require(stock.id != source.id) { "Choose separate invoice and stock apps." }
        plan.order?.validate(stock, plan.request)
        checkInventory(stock, plan.order?.version)
        return listOf(prepareEntry(plan), prepareSale(stock, plan.request))
    }

    /** A tap applies exactly the previewed results once. Re-resolve the target in the write transaction. */
    fun confirmEntry(draft: EntryDraft): SavedDesign {
        draft.consume()
        return write {
            val current = entryChanges(draft.plan)
            require(current == draft.changes) { "The entries changed. Review the request again." }
            for (change in current) {
                val day = if (change.soldUnits != null)
                    LocalDate.parse((draft.plan.request as EntryRequest.Invoice).date) else LocalDate.now()
                val written = writeEntry(change.source, change.call(), change.rowId, day)
                check(written.changed == change.after)
            }
            draft.plan.source
        }
    }

    /** Spend the approval before opening the database. Pin the design and read in one snapshot. */
    fun answer(permit: RecordPermit): Aggregate {
        val query = permit.consume()
        return snapshot {
            val actual = currentDesign(query.source.id, query.source.revision)
            query.checkSource(actual)
            if (query.intent.measure.reportPeriod != null) readReport(query)
            else aggregateRecords(actual, query.metric, query.filters())
        }
    }

    /** Check the exact design and any related design in the transaction that uses them. */
    internal fun <T> forDesign(
        source: SavedDesign,
        writing: Boolean,
        related: SavedDesign? = null,
        operation: SQLiteDatabase.() -> T,
    ): T =
        transaction(writing) {
            require(currentDesign(source.id, source.revision) == source) { "The app changed. Reopen it." }
            if (related != null) {
                require(currentDesign(related.id, related.revision) == related) { "The related app changed. Reopen it." }
            }
            operation()
        }

    private fun SQLiteDatabase.currentDesign(id: Long, revision: Int): SavedDesign = rawQuery(
        """SELECT r.definition, a.records = '[]' FROM apps a JOIN revisions r ON a.id = r.app_id
           WHERE a.id = ? AND r.revision = ?
           AND r.revision = (SELECT MAX(revision) FROM revisions WHERE app_id = a.id)""",
        arrayOf(id.toString(), revision.toString()),
    ).use { rows ->
        require(rows.moveToFirst()) { "The app changed. Ask again." }
        require(rows.getInt(1) == 1) { "Invalid saved record data." }
        SavedDesign(id, revision, parseDefinition(rows.getString(0)))
    }

    fun designs(): List<SavedDesign> = safely {
        readableDatabase.rawQuery(
            """SELECT app_id, revision, definition FROM revisions r
               WHERE revision = (SELECT MAX(revision) FROM revisions WHERE app_id = r.app_id)
               ORDER BY app_id DESC""", null
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(SavedDesign(rows.getLong(0), rows.getInt(1), parseDefinition(rows.getString(2))))
                }
            }
        }
    }

    // Programmatic clients only receive the requested result. Compose also needs the new snapshot.
    fun invoke(call: AppCall): ActionResult {
        return transaction(call.action !in recordReads) {
            val source = currentDesign(call.id, call.revision)
            when {
                call.action in recordReads -> readAction(source, call)
                source.definition.fields.isNotEmpty() -> writeEntry(source, call).result
                else -> perform(current(call.id, call.revision), call).second
            }
        }
    }

    fun act(call: AppCall, rowId: Long? = null, version: Long? = null): SavedApp = write {
        val source = currentDesign(call.id, call.revision)
        if (source.definition.fields.isEmpty()) return@write perform(current(call.id, call.revision), call).first
        require(version == null || version == recordVersion(call.id)) { RECORDS_CHANGED }
        if (call.action in recordReads) readAction(source, call) else writeEntry(source, call, rowId)
        current(call.id, call.revision)
    }

    fun act(id: Long, expected: Int, action: String, value: String = ""): SavedApp =
        act(AppCall(id, expected, action, if (action == "append" || value.isNotEmpty())
            mapOf("value" to value) else emptyMap()))

    fun runCommand(target: RegisteredApp, request: AppRequest): CommandResponse = transaction(request.action !in recordReads) {
        val source = currentDesign(target.id, target.revision)
        if (request.action in recordReads) {
            require(request.matches(registerApp(source.id, source.revision, source.definition))) {
                "Check the app and its actions."
            }
            val call = AppCall(source.id, source.revision, request.action, request.args)
            val result = readAction(source, call)
            return@transaction CommandResponse(source, result, answer(result))
        }
        if (source.definition.fields.isNotEmpty()) return@transaction recordCommand(source, request)
        var app = current(target.id, target.revision)
        // A multi-item request succeeds or rolls back as a unit.
        val calls = request.calls(app)
        var result = perform(app, calls.first())
        for (call in calls.drop(1)) {
            app = result.first
            result = perform(app, call)
        }
        CommandResponse(result.first.design(), result.second, request.reply(result.first, result.second))
    }

    private fun SQLiteDatabase.perform(app: SavedApp, call: AppCall): Pair<SavedApp, ActionResult> {
        val execution = executeAction(app, call)
        if (execution.writes) {
            val next = execution.data
            check(app.definition.fields.isEmpty())
            if (next.count != app.data.count || next.items != app.data.items || next.budget != app.data.budget) {
                check(update("apps", next.values(), "id = ?", arrayOf(app.id.toString())) == 1)
            }
        }
        return app.copy(data = execution.data) to execution.result
    }

    // Layout edits and restores append definitions only. Even a preview opened before a newer
    // tap must validate against the latest committed data and leave it untouched.
    private fun revise(id: Long, expected: Int, proposal: SQLiteDatabase.() -> Definition): SavedApp = write {
        val app = current(id, expected)
        val next = validateDefinition(proposal(), app.definition)
        require(expected < Int.MAX_VALUE) { "This app has reached its revision limit." }
        appendRevision(id, expected + 1, next, validateData(next, app.data))
    }

    internal fun SQLiteDatabase.appendRevision(
        id: Long, revision: Int, definition: Definition, data: AppData,
    ): SavedApp {
        insertOrThrow("revisions", null, ContentValues().apply {
            put("app_id", id)
            put("revision", revision)
            put("definition", encodeDefinition(definition))
        })
        if (definition.appointments != null && revision == 1) installBooks()
        if (definition.linked != null && revision == 1) installLinkedRows()
        if (definition.linked?.reference != null && (revision == 1 || readVersion(id, revision - 1).linked?.reference == null)) {
            installLinkedReferences()
        }
        if (definition.linked?.details != null && (revision == 1 || readVersion(id, revision - 1).linked?.details == null)) {
            installLinkedDetails(id)
        }
        definition.linked?.let { ensureRelated(id, it) }
        return if (definition.fields.isEmpty() && definition.appointments == null && definition.linked == null)
            SavedApp(id, revision, definition, data)
            else current(id, revision)
    }

    private fun SQLiteDatabase.readVersion(id: Long, revision: Int): Definition = rawQuery(
        "SELECT definition FROM revisions WHERE app_id = ? AND revision = ?",
        arrayOf(id.toString(), revision.toString()),
    ).use { rows ->
        require(rows.moveToFirst()) { "Saved version not found." }
        parseDefinition(rows.getString(0))
    }

    internal fun SQLiteDatabase.current(id: Long, expected: Int? = null): SavedApp {
        val app = requireNotNull(load(id).singleOrNull()) { "Saved app not found." }
        require(expected == null || expected == app.revision) {
            "This app has changed. Reopen it before editing."
        }
        return app
    }

    private fun SQLiteDatabase.load(id: Long? = null, legacy: Boolean = false): List<SavedApp> {
        val payload = if (legacy) "a.records" else "a.records = '[]'"
        val sql = """SELECT a.id, r.revision, r.definition, a.count, a.items, $payload, a.budget
            FROM apps a JOIN revisions r ON r.app_id = a.id
            WHERE r.revision = (SELECT MAX(revision) FROM revisions WHERE app_id = a.id)"""
        val filter = if (id == null) "" else " AND a.id = ?"
        return rawQuery(sql + filter + " ORDER BY a.id DESC", id?.let { arrayOf(it.toString()) }).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val definition = parseDefinition(rows.getString(2))
                    val items = JSONArray(rows.getString(4))
                    val appId = rows.getLong(0)
                    val revision = rows.getInt(1)
                    val book = definition.appointments?.let { bookCounts(appId) }
                    val linked = definition.linked?.let { linkedCounts(appId, it.details != null) }
                    val version = if (legacy || (definition.fields.isEmpty() && book == null && linked == null))
                        0L else recordVersion(appId)
                    var overview: RecordOverview? = null
                    val records = if (legacy) decodeRecords(rows.getString(5)) else {
                        require(rows.getInt(5) == 1) { "Invalid saved record data." }
                        if (definition.fields.isEmpty() || recordCount(appId) <= RECORD_PAGE_SIZE) {
                            readRecords(appId, definition.fields)
                        } else {
                            val source = SavedDesign(appId, revision, definition)
                            val page = readPage(source, version)
                            val today = LocalDate.now()
                            overview = RecordOverview(page.total, storedMetrics(source, rows.getString(6), today),
                                periodEstimate(source), page, today)
                            emptyList()
                        }
                    }
                    val data = AppData(rows.getInt(3), List(items.length()) { items.get(it) as String },
                        records, rows.getString(6))
                    add(SavedApp(appId, revision, definition, validateData(definition, data), overview, version, book, linked))
                }
            }
        }
    }

    private fun AppData.values() = ContentValues().also {
        it.put("count", count)
        it.put("items", JSONArray(items).toString())
        it.put("budget", budget)
    }

    private fun <T> snapshot(operation: SQLiteDatabase.() -> T) = transaction(false, operation)

    private fun <T> write(operation: SQLiteDatabase.() -> T) = transaction(true, operation)

    internal fun <T> transaction(write: Boolean, operation: SQLiteDatabase.() -> T): T = safely {
        val db = if (write) writableDatabase else readableDatabase
        if (write) db.beginTransaction() else db.beginTransactionNonExclusive()
        try {
            val result = db.operation()
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private inline fun <T> safely(operation: () -> T): T = try {
        operation()
    } catch (invalid: IllegalArgumentException) {
        // Validation and revision checks use fixed, user-facing messages.
        throw invalid
    } catch (_: Exception) {
        throw IllegalStateException("Could not access saved apps. Please try again.")
    }
}
