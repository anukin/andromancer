package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import org.json.JSONArray

internal fun AppStore.exportArchive(): ByteArray {
    val snapshot = transaction(false) { captureArchive() }
    return encodeArchive(snapshot)
}

internal fun AppStore.restoreArchive(bytes: ByteArray): ArchiveSummary {
    val archive = decodeArchive(bytes)
    return transaction(true) {
        val planned = archive.withAvailableNames(this)
        val installed = planned.apps.associate { it.key to restoreArchivedApp(it) }
        if (planned.workflows.isNotEmpty()) installWorkflows()
        for (workflow in planned.workflows) restoreArchivedWorkflow(workflow, installed)
        // Validate and size the combined library inside this transaction. A failed check
        // rolls back every inserted row and receipt, including identity allocations.
        try {
            checkArchiveCapacity(captureArchive())
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("The combined library would exceed backup limits or contain incompatible data.")
        }
        planned.summary()
    }
}

private data class CapturedApp(val id: Long, val app: ArchivedApp, val rowKeys: Map<Long, Int>)

private fun SQLiteDatabase.captureArchive(): AppArchive {
    val limits = ArchiveLimits()
    val apps = rawQuery(
        "SELECT id,count,items,budget FROM apps ORDER BY id LIMIT ?", arrayOf((ARCHIVE_APP_LIMIT + 1).toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                require(size < ARCHIVE_APP_LIMIT) { BAD_ARCHIVE }
                val id = rows.getLong(0)
                val items = JSONArray(rows.getString(2)).let { entries ->
                    require(entries.length() <= MAX_ITEMS) { BAD_ARCHIVE }
                    List(entries.length()) { requireNotNull(entries.get(it) as? String) { BAD_ARCHIVE } }
                }
                add(captureApp(id, size + 1, rows.getInt(1), items, rows.getString(3), limits))
            }
        }
    }
    val byId = apps.associateBy { it.id }
    val workflows = currentWorkflows(includeChanged = true).map { link ->
        val source = byId.getValue(link.source.id)
        val target = byId.getValue(link.target.id)
        val copied = rawQuery(
            """SELECT source_row_id FROM workflow_copies WHERE workflow_id=? ORDER BY source_row_id LIMIT ?""",
            arrayOf(link.id.toString(), (MAX_STORED_ROWS + 1).toString()),
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) add(source.rowKeys.getValue(rows.getLong(0)))
            }
        }
        limits.receipts(copied.size)
        ArchivedWorkflow(link.name, source.app.key, link.source.revision, target.app.key, link.target.revision,
            link.mapping, link.constants, copied)
    }
    return AppArchive(apps.map { it.app }, workflows)
}

private fun SQLiteDatabase.captureApp(
    id: Long, key: Int, count: Int, items: List<String>, budget: String?, limits: ArchiveLimits,
): CapturedApp {
    val revisions = rawQuery(
        "SELECT revision,definition FROM revisions WHERE app_id=? ORDER BY revision LIMIT ?",
        arrayOf(id.toString(), (ARCHIVE_REVISION_LIMIT + 1).toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                require(rows.getInt(0) == size + 1) { BAD_ARCHIVE }
                add(parseDefinition(rows.getString(1)))
            }
        }
    }
    limits.revisions(revisions.size)
    val definition = revisions.last()
    val entries = recordCount(id)
    limits.rows(entries)
    val rowKeys = mutableMapOf<Long, Int>()
    val records = if (definition.fields.isEmpty()) {
        require(entries == 0) { BAD_ARCHIVE }
        emptyList()
    } else {
        val columns = RecordColumns(definition.fields)
        // The projection contains only numbered SQLite columns from the validated definition.
        rawQuery("SELECT ${columns.projection},id FROM record_rows WHERE app_id=? ORDER BY id",
            arrayOf(id.toString())).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val rowKey = size + 1
                    rowKeys[rows.getLong(definition.fields.size)] = rowKey
                    add(ArchivedRow(rowKey, columns.read(rows)))
                }
            }
        }
    }
    val peopleKeys = mutableMapOf<Long, Int>()
    val people: List<ArchivedPerson>
    val visits: List<ArchivedVisit>
    if (definition.appointments == null) {
        people = emptyList()
        visits = emptyList()
    } else {
        val counts = bookCounts(id)
        limits.people(counts.people)
        limits.visits(counts.visits)
        people = rawQuery("SELECT id,name,note FROM booking_profiles WHERE app_id=? ORDER BY id",
            arrayOf(id.toString())).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val personKey = size + 1
                    peopleKeys[rows.getLong(0)] = personKey
                    add(ArchivedPerson(personKey, rows.getString(1), rows.getString(2)))
                }
            }
        }
        visits = rawQuery(
            """SELECT profile_id,day,start,duration,service,fee,status,remind
               FROM bookings WHERE app_id=? ORDER BY id""", arrayOf(id.toString()),
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) add(ArchivedVisit(
                    peopleKeys.getValue(rows.getLong(0)), LocalDate.parse(rows.getString(1)), rows.getInt(2),
                    rows.getInt(3), rows.getString(4), rows.getLong(5), VisitStatus.valueOf(rows.getString(6)),
                    rows.getInt(7) != 0,
                ))
            }
        }
    }
    val linked = definition.linked?.let { spec ->
        val counts = linkedCounts(id, spec.details != null)
        limits.linked(counts.parents, counts.children.toLong(), counts.details.toLong())
        captureLinked(id, spec)
    }.orEmpty()
    val related = definition.linked?.let { captureRelated(id, it) }.orEmpty()
    limits.related(related.map { it.size })
    val payments = capturePayments(id, definition.linked, linked)
    limits.payments(payments.size)
    val stock = captureStock(id, rowKeys)
    for (item in stock) limits.stockMoves(item.movements.size)
    val contents = ArchivedApp(key, revisions, count, items, budget, records, people, visits, linked, related, payments, stock)
    return CapturedApp(id, contents, rowKeys)
}

private fun AppArchive.withAvailableNames(db: SQLiteDatabase): AppArchive {
    val appNames = db.rawQuery(
        """SELECT definition FROM revisions r
           WHERE revision=(SELECT max(revision) FROM revisions WHERE app_id=r.app_id)""", null,
    ).use { rows -> buildList { while (rows.moveToNext()) add(parseDefinition(rows.getString(0)).title) } }
        .toMutableList()
    require(appNames.size + apps.size <= ARCHIVE_APP_LIMIT) {
        "The restored library would exceed the backup limit of $ARCHIVE_APP_LIMIT apps."
    }
    val plannedApps = apps.map { app ->
        val titles = app.revisions.map { it.title }
        val renamed = uniqueArchiveNames(titles, appNames, 48)
        appNames.addAll(renamed.distinct())
        app.copy(revisions = app.revisions.zip(renamed).map { (definition, title) -> definition.copy(title = title) })
    }
    val byKey = plannedApps.associateBy { it.key }
    val existing = db.currentWorkflows(includeChanged = true)
    require(existing.size + workflows.size <= MAX_WORKFLOWS) { "There is not enough room for the restored workflows." }
    val workflowNames = db.currentWorkflows().map { it.name }.toMutableList()
    val plannedWorkflows = workflows.map { link ->
        val source = byKey.getValue(link.source)
        val target = byKey.getValue(link.target)
        if (link.sourceRevision == source.revisions.size && link.targetRevision == target.revisions.size) {
            val name = uniqueArchiveNames(listOf(link.name), workflowNames, 80).single()
            workflowNames.add(name)
            link.copy(name = name)
        } else link
    }
    return AppArchive(plannedApps, plannedWorkflows).checkedArchive()
}

private fun uniqueArchiveNames(original: List<String>, used: List<String>, limit: Int): List<String> {
    if (original.none { incoming -> used.any { it.equals(incoming, ignoreCase = true) } }) return original
    // One name per distinct historical title. Titles differing only after truncation
    // must remain distinguishable, and repeated titles must remain equal for evolution.
    val reserved = used.mapTo(mutableSetOf()) { it.lowercase() }
    val labels = mutableMapOf<String, String>()
    return original.map { title ->
        labels.getOrPut(title) {
            var number = 2
            var candidate: String
            do {
                val suffix = " - copy " + number++
                candidate = title.take(limit - suffix.length).dropLastWhile(Char::isHighSurrogate).trimEnd() + suffix
            } while (candidate.lowercase() in reserved || used.any { it.equals(candidate, ignoreCase = true) })
            reserved += candidate.lowercase()
            candidate
        }
    }
}

private data class InstalledApp(val id: Long, val rows: Map<Int, Long>)

private fun SQLiteDatabase.restoreArchivedApp(app: ArchivedApp): InstalledApp {
    // Use the same deferred identity allocator as AppStore.createConfigured.
    val id = insertOrThrow("app_identities", "shortcut", ContentValues())
    check(insertOrThrow("apps", null, ContentValues().apply {
        put("id", id)
        put("count", app.count)
        put("items", JSONArray(app.items).toString())
        put("budget", app.budget)
    }) == id)
    for ((index, definition) in app.revisions.withIndex()) {
        insertOrThrow("revisions", null, ContentValues().apply {
            put("app_id", id)
            put("revision", index + 1)
            put("definition", encodeDefinition(definition))
        })
    }
    val rows = if (app.rows.isEmpty()) emptyMap() else {
        val columns = RecordColumns(app.current.fields)
        app.rows.associate { row ->
            row.key to insertOrThrow("record_rows", null, columns.values(row.values).apply { put("app_id", id) })
        }
    }
    if (app.stock.isNotEmpty()) restoreStock(id, rows, app.stock)
    if (app.current.appointments != null) restoreArchivedBook(id, app)
    app.current.linked?.let {
        insertLinkedArchive(id, it, app.linkedGroups)
        restoreRelated(id, it, app.linkedGroups, app.related)
        restorePayments(id, it, app.linkedGroups, app.payments)
    }
    return InstalledApp(id, rows)
}

private fun SQLiteDatabase.restoreArchivedBook(id: Long, app: ArchivedApp) {
    installBooks()
    val people = app.people.associate { person ->
        person.key to insertOrThrow("booking_profiles", null, ContentValues().apply {
            put("app_id", id)
            put("name", person.name)
            put("note", person.note)
        })
    }
    for (visit in app.visits) {
        insertOrThrow("bookings", null, ContentValues().apply {
            put("app_id", id)
            put("profile_id", people.getValue(visit.person))
            put("day", visit.day.toString())
            put("start", visit.start)
            put("duration", visit.minutes)
            put("service", visit.service)
            put("fee", visit.cents)
            put("status", visit.status.name)
            put("remind", if (visit.remind) 1 else 0)
        })
    }
}

private fun SQLiteDatabase.restoreArchivedWorkflow(link: ArchivedWorkflow, installed: Map<Int, InstalledApp>) {
    val source = installed.getValue(link.source)
    val target = installed.getValue(link.target)
    val id = insertOrThrow("workflows", null, ContentValues().apply {
        put("name", link.name)
        put("source_id", source.id)
        put("source_revision", link.sourceRevision)
        put("target_id", target.id)
        put("target_revision", link.targetRevision)
        put("mapping", encodeWorkflowFields(link.mapping))
        put("constants", encodeWorkflowFields(link.constants))
    })
    for (key in link.copiedRows) {
        insertOrThrow("workflow_copies", null, ContentValues().apply {
            put("workflow_id", id)
            put("source_row_id", source.rows.getValue(key))
        })
    }
}
