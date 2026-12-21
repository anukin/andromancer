package dev.andromancer.launcher

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.LocalDate

private const val STOCK_VERSION = 15L
private const val OFFER_VERSION = 16L
private const val PRESENTATION_VERSION = 14L
private const val FORMULA_RULE_VERSION = 13L
private const val PAYMENT_VERSION = 12L
private const val RELATED_VERSION = 11L
private const val FORMAT = "andromancer-app-backup"
private const val DERIVED_VERSION = 9L
private const val PERIOD_VERSION = 10L
private const val AUTOMATION_VERSION = 8L
private const val DASHBOARD_VERSION = 7L
private const val CONNECTION_VERSION = 6L
private const val RULE_VERSION = 5L
private const val DETAIL_VERSION = 4L
private const val EDITED_LINKED_VERSION = 3L
private const val LINKED_VERSION = 2L
private const val LEGACY_VERSION = 1L

internal fun inspectArchive(bytes: ByteArray): ArchiveSummary = decodeArchive(bytes).summary()

internal fun encodeArchive(archive: AppArchive): ByteArray {
    val output = ByteArrayOutputStream()
    writeArchive(archive, output)
    return output.toByteArray()
}

/** Run the same validation and byte limit without allocating a second copy of the database. */
internal fun checkArchiveCapacity(archive: AppArchive) = writeArchive(archive, null)

private class ArchiveOutput(private val target: OutputStream?) : OutputStream() {
    private var remaining = MAX_ARCHIVE_BYTES
    override fun write(byte: Int) {
        require(remaining > 0) { BAD_ARCHIVE }
        remaining--
        target?.write(byte)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        require(length <= remaining) { BAD_ARCHIVE }
        remaining -= length
        target?.write(bytes, offset, length)
    }
}

private fun AppArchive.hasPresentation() = apps.any { app -> app.revisions.any { !it.linked?.presentation.isNullOrEmpty() } }
private fun AppArchive.hasFormulaRules() = apps.any { app -> app.revisions.any { it.linked?.hasFormulaRule == true } }

private fun AppArchive.hasPayments() = apps.any { it.payments.isNotEmpty() }
private fun AppArchive.hasStock() = apps.any { it.stock.isNotEmpty() }
private fun AppArchive.hasOfferSetup() = apps.any { app ->
    app.revisions.zipWithNext().any { (old, new) ->
        val after = new.linked
        after != null && old.linked?.startsOffer(after) == true
    }
}

private fun AppArchive.hasRelated() = apps.any { app -> app.revisions.any { !it.linked?.related.isNullOrEmpty() } }

private fun AppArchive.hasDetails() = apps.any { it.current.linked?.details != null }

private fun AppArchive.hasRules() = apps.any { app -> app.revisions.any { it.linked?.hasRule == true } }
private fun AppArchive.hasConnections() = apps.any { app -> app.revisions.any { it.linked?.hasConnection == true } }
private fun AppArchive.hasCharts() = apps.any { app -> app.revisions.any { !it.linked?.charts.isNullOrEmpty() } }
private fun AppArchive.hasPeriodChart() = apps.any { app -> app.revisions.any { it.linked?.hasPeriodChart == true } }
private fun AppArchive.hasDerivedAmount() = apps.any { app -> app.revisions.any { it.linked?.hasDerivedAmount == true } }
private fun AppArchive.hasAutomation() = apps.any { app -> app.revisions.any { it.linked?.automation != null } }

private fun AppArchive.hasLinkedEdits() = apps.any { app ->
    app.revisions.any { it.linked != app.revisions.first().linked }
}

private fun writeArchive(archive: AppArchive, target: OutputStream?) {
    archive.checkedArchive()
    val version = when {
        archive.hasOfferSetup() -> OFFER_VERSION
        archive.hasStock() -> STOCK_VERSION
        archive.hasPresentation() -> PRESENTATION_VERSION
        archive.hasFormulaRules() -> FORMULA_RULE_VERSION
        archive.hasPayments() -> PAYMENT_VERSION
        archive.hasRelated() -> RELATED_VERSION
        archive.hasPeriodChart() -> PERIOD_VERSION
        archive.hasDerivedAmount() -> DERIVED_VERSION
        archive.hasAutomation() -> AUTOMATION_VERSION
        archive.hasCharts() -> DASHBOARD_VERSION
        archive.hasConnections() -> CONNECTION_VERSION
        archive.hasRules() -> RULE_VERSION
        archive.hasDetails() -> DETAIL_VERSION
        archive.hasLinkedEdits() -> EDITED_LINKED_VERSION
        archive.apps.any { it.current.linked != null } -> LINKED_VERSION
        else -> LEGACY_VERSION
    }
    JsonWriter(OutputStreamWriter(ArchiveOutput(target), Charsets.UTF_8)).use { writer ->
        writer.strictness = Strictness.STRICT
        writer.serializeNulls = true
        writer.beginObject().name("format").value(FORMAT).name("version").value(version)
        writer.name("apps").beginArray()
        for (app in archive.apps) writer.app(app, version)
        writer.endArray().name("workflows").beginArray()
        for (link in archive.workflows) with(writer) {
            beginObject().name("name").value(link.name)
            name("source").value(link.source).name("sourceRevision").value(link.sourceRevision)
            name("target").value(link.target).name("targetRevision").value(link.targetRevision)
            name("mapping").record(link.mapping)
            name("constants").record(link.constants)
            name("copiedRows").beginArray()
            link.copiedRows.forEach { value(it) }
            endArray().endObject()
        }
        writer.endArray().endObject()
    }
}

private fun JsonWriter.record(fields: Record) {
    beginObject()
    for ((key, content) in fields) name(key).value(content)
    endObject()
}

private fun JsonWriter.app(app: ArchivedApp, version: Long) {
    beginObject().name("key").value(app.key).name("revisions").beginArray()
    for (revision in app.revisions) value(encodeDefinition(revision))
    endArray().name("count").value(app.count).name("items").beginArray()
    app.items.forEach { value(it) }
    endArray().name("budget").value(app.budget)
    name("rows").beginArray()
    for (row in app.rows) {
        beginObject().name("key").value(row.key).name("values").record(row.values)
        endObject()
    }
    endArray().name("people").beginArray()
    for (person in app.people) {
        beginObject().name("key").value(person.key).name("name").value(person.name)
        name("note").value(person.note).endObject()
    }
    endArray().name("visits").beginArray()
    for (visit in app.visits) {
        beginObject().name("person").value(visit.person).name("day").value(visit.day.toString())
        name("start").value(visit.start).name("minutes").value(visit.minutes)
        name("service").value(visit.service).name("cents").value(visit.cents)
        name("status").value(visit.status.name).name("remind").value(visit.remind).endObject()
    }
    endArray()
    if (version >= LINKED_VERSION) {
        val trackActivity = app.revisions.any { it.linked?.automation != null }
        name("linkedGroups").beginArray()
        for (group in app.linkedGroups) {
            beginObject().name("parent").record(group.parent)
            name("children").beginArray()
            for ((index, child) in group.children.withIndex()) {
                if (app.current.linked?.details == null) record(child)
                else {
                    beginObject().name("values").record(child)
                    name("details").beginArray()
                    for (detail in group.details[index]) record(detail)
                    endArray().endObject()
                }
            }
            endArray()
            if (app.current.linked?.reference != null) {
                name("references").beginArray()
                for (position in group.references) value(position.toLong())
                endArray()
            }
            if (trackActivity) {
                name("automationHistory").beginArray()
                for (item in group.history) {
                    beginObject().name("order").value(item.order)
                    name("revision").value(item.revision)
                    name("child").value(item.child)
                    name("detail").value(item.detail)
                    endObject()
                }
                endArray()
            }
            endObject()
        }
        endArray()
    }
    if (version >= RELATED_VERSION) {
        name("related").beginArray()
        for (screen in app.related) {
            beginArray()
            for (row in screen) {
                beginObject().name("owner").value(row.owner)
                name("values").record(row.values)
                endObject()
            }
            endArray()
        }
        endArray()
    }
    if (version >= PAYMENT_VERSION) {
        name("payments").beginArray()
        for (payment in app.payments) {
            beginObject().name("invoice").value(payment.invoice)
            name("kind").value(payment.entry.kind.name)
            name("method").value(payment.entry.method.name)
            name("date").value(payment.entry.date)
            name("amount").value(payment.entry.amount)
            endObject()
        }
        endArray()
    }
    if (version >= STOCK_VERSION) {
        name("stock").beginArray()
        for (item in app.stock) {
            beginObject().name("row").value(item.row)
            name("reorder").value(item.reorder)
            name("movements").beginArray()
            for (movement in item.movements) {
                beginObject().name("kind").value(movement.kind.name)
                name("day").value(movement.day?.toString())
                name("delta").value(movement.delta)
                name("balance").value(movement.balance)
                endObject()
            }
            endArray().endObject()
        }
        endArray()
    }
    endObject()
}

/** The backup is produced by this app alone. Require its exact field order and primitive types.
 * Only create the expected, bounded collections, never a generic tree of arbitrary input. */
internal fun decodeArchive(bytes: ByteArray): AppArchive {
    require(bytes.size in 1..MAX_ARCHIVE_BYTES) { BAD_ARCHIVE }
    return try {
        JsonReader(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8.newDecoder())).use { reader ->
            reader.strictness = Strictness.STRICT
            reader.beginObject()
            require(reader.field("format").text() == FORMAT)
            val version = reader.field("version").number()
            require(version in LEGACY_VERSION..OFFER_VERSION)
            val limits = ArchiveLimits()
            val apps = reader.field("apps").entries(ARCHIVE_APP_LIMIT) { app(limits, version) }
            val links = reader.field("workflows").entries(MAX_WORKFLOWS) { workflow(limits) }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            val archive = AppArchive(apps, links)
            // A removed rule still needs the new decoder for its historical revision.
            require((version == OFFER_VERSION) == archive.hasOfferSetup())
            if (version < OFFER_VERSION) require((version == STOCK_VERSION) == archive.hasStock())
            if (version < STOCK_VERSION) require((version == PRESENTATION_VERSION) == archive.hasPresentation())
            if (version < PRESENTATION_VERSION) require((version == FORMULA_RULE_VERSION) == archive.hasFormulaRules())
            if (version < FORMULA_RULE_VERSION) require((version == PAYMENT_VERSION) == archive.hasPayments())
            if (version < PAYMENT_VERSION) require((version == RELATED_VERSION) == archive.hasRelated())
            if (version < RELATED_VERSION) require((version == PERIOD_VERSION) == archive.hasPeriodChart())
            if (version < PERIOD_VERSION) require((version == DERIVED_VERSION) == archive.hasDerivedAmount())
            if (version < DERIVED_VERSION) require((version == AUTOMATION_VERSION) == archive.hasAutomation())
            if (version < AUTOMATION_VERSION) require((version == DASHBOARD_VERSION) == archive.hasCharts())
            if (version < DASHBOARD_VERSION) require((version == CONNECTION_VERSION) == archive.hasConnections())
            if (version < CONNECTION_VERSION) require((version == RULE_VERSION) == archive.hasRules())
            if (version < RULE_VERSION) require((version == DETAIL_VERSION) == archive.hasDetails())
            if (version < DETAIL_VERSION) require((version == EDITED_LINKED_VERSION) == archive.hasLinkedEdits())
            archive.checkedArchive()
        }
    } catch (_: Exception) {
        throw IllegalArgumentException(BAD_ARCHIVE)
    }
}

private fun JsonReader.field(name: String) = apply { require(nextName() == name) }

private fun JsonReader.number(signed: Boolean = false): Long {
    require(peek() == JsonToken.NUMBER)
    val token = nextString()
    val digits = if (signed) token.removePrefix("-") else token
    require(digits.length in 1..19 && digits.all { it in '0'..'9' })
    require(!signed || token != "-0")
    return requireNotNull(token.toLongOrNull())
}

private fun JsonReader.integer() = number().also { require(it <= Int.MAX_VALUE) }.toInt()

private fun JsonReader.text(maximum: Int = MAX_ITEM_LENGTH): String {
    require(peek() == JsonToken.STRING)
    return nextString().also { require(it.length <= maximum) }
}

private fun JsonReader.record(): Record {
    beginObject()
    val fields = mutableMapOf<String, String>()
    while (hasNext()) {
        val key = nextName()
        require(fields.size < MAX_FIELDS && key.length <= 24 && key !in fields)
        fields[key] = text()
    }
    endObject()
    return fields
}

private inline fun <T> JsonReader.entries(limit: Int, read: JsonReader.() -> T): List<T> {
    val result = mutableListOf<T>()
    beginArray()
    while (hasNext()) {
        require(result.size < limit)
        result.add(read())
    }
    endArray()
    return result
}

private fun JsonReader.app(limits: ArchiveLimits, version: Long): ArchivedApp {
    beginObject()
    val key = field("key").integer()
    val revisions = field("revisions").entries(ARCHIVE_REVISION_LIMIT) {
        val encoded = text(4096)
        parseDefinition(encoded).also { definition ->
            require(encodeDefinition(definition) == encoded)
            require(version != LEGACY_VERSION || (definition.linked == null && definition.kind != "linked"))
            require(version >= DETAIL_VERSION || definition.linked?.details == null)
            require(version >= RULE_VERSION || definition.linked?.hasRule != true)
            require(version >= CONNECTION_VERSION || definition.linked?.hasConnection != true)
            require(version >= DASHBOARD_VERSION || definition.linked?.charts.isNullOrEmpty())
            require(version >= AUTOMATION_VERSION || definition.linked?.automation == null)
            require(version >= DERIVED_VERSION || definition.linked?.hasDerivedAmount != true)
            require(version >= PERIOD_VERSION || definition.linked?.hasPeriodChart != true)
            require(version >= RELATED_VERSION || definition.linked?.related.isNullOrEmpty())
            require(version >= FORMULA_RULE_VERSION || definition.linked?.hasFormulaRule != true)
            require(version >= PRESENTATION_VERSION || definition.linked?.presentation.isNullOrEmpty())
        }
    }
    limits.revisions(revisions.size)
    val count = field("count").integer()
    val items = field("items").entries(MAX_ITEMS) { text() }
    val budget = if (field("budget").peek() == JsonToken.NULL) {
        nextNull()
        null
    } else text()
    val rows = field("rows").entries(MAX_STORED_ROWS) {
        beginObject()
        val row = ArchivedRow(field("key").integer(), field("values").record())
        endObject()
        row
    }
    limits.rows(rows.size)
    val people = field("people").entries(BOOK_MAX_PROFILES) {
        beginObject()
        val person = ArchivedPerson(field("key").integer(), field("name").text(80), field("note").text(160))
        endObject()
        person
    }
    limits.people(people.size)
    val visits = field("visits").entries(BOOK_MAX_VISITS) {
        beginObject()
        val person = field("person").integer()
        val date = field("day").text()
        val day = LocalDate.parse(date).also { require(it.toString() == date) }
        val visit = ArchivedVisit(person, day, field("start").integer(), field("minutes").integer(),
            field("service").text(80), field("cents").number(), VisitStatus.valueOf(field("status").text()),
            field("remind").nextBoolean())
        endObject()
        visit
    }
    limits.visits(visits.size)
    var children = 0
    var detailCount = 0
    val nested = revisions.last().linked?.details != null
    val trackActivity = revisions.any { it.linked?.automation != null }
    val linked = if (version >= LINKED_VERSION) field("linkedGroups").entries(MAX_LINKED_PARENTS) {
        beginObject()
        val parent = field("parent").record()
        val details = mutableListOf<List<Record>>()
        val rows = field("children").entries(MAX_LINKED_CHILDREN - children) {
            if (!nested) record()
            else {
                beginObject()
                val child = field("values").record()
                val items = field("details").entries(MAX_LINKED_DETAILS - detailCount) { record() }
                detailCount += items.size
                details.add(items)
                endObject()
                child
            }
        }
        children += rows.size
        val references = if (revisions.last().linked?.reference != null)
            field("references").entries(rows.size) { integer() } else emptyList()
        val history = if (trackActivity) field("automationHistory").entries(rows.size) {
            beginObject()
            val event = ArchivedAutomation(field("order").integer(), field("revision").integer(),
                field("child").integer(), field("detail").integer())
            endObject()
            event
        } else emptyList()
        endObject()
        LinkedGroup(parent, rows, details, references, history)
    } else emptyList()
    limits.linked(linked.size, children.toLong(), detailCount.toLong())
    val related = if (version >= RELATED_VERSION) field("related").entries(3) {
        entries(MAX_RELATED_ROWS) {
            beginObject()
            val row = ArchivedRelated(field("owner").integer(), field("values").record())
            endObject()
            row
        }
    } else emptyList()
    limits.related(related.map { it.size })
    val payments = if (version >= PAYMENT_VERSION) field("payments").entries(MAX_PAYMENT_EVENTS) {
        beginObject()
        val invoice = field("invoice").integer()
        val kind = PaymentKind.valueOf(field("kind").text(16))
        val method = PaymentMethod.valueOf(field("method").text(16))
        val date = field("date").text(10)
        val amount = field("amount").text(32)
        endObject()
        ArchivedPayment(invoice, PaymentEntry(kind, method, date, amount))
    } else emptyList()
    limits.payments(payments.size)
    val stock = if (version >= STOCK_VERSION) field("stock").entries(rows.size) {
        beginObject()
        val row = field("row").integer()
        val reorder = field("reorder").let {
            if (peek() == JsonToken.NULL) {
                nextNull()
                null
            } else number()
        }
        val movements = field("movements").entries(MAX_STOCK_MOVES) {
            limits.stockMoves(1)
            beginObject()
            val kind = StockKind.valueOf(field("kind").text(8))
            val day = field("day").let {
                if (peek() == JsonToken.NULL) {
                    nextNull()
                    null
                } else {
                    val date = text(10)
                    LocalDate.parse(date).also { require(it.toString() == date) }
                }
            }
            val movement = StockMovement(kind, day, field("delta").number(signed = true), field("balance").number())
            endObject()
            movement
        }
        endObject()
        ArchivedStock(row, reorder, movements)
    } else emptyList()
    endObject()
    return ArchivedApp(key, revisions, count, items, budget, rows, people, visits, linked, related, payments, stock)
}

private fun JsonReader.workflow(limits: ArchiveLimits): ArchivedWorkflow {
    beginObject()
    val link = ArchivedWorkflow(field("name").text(80), field("source").integer(), field("sourceRevision").integer(),
        field("target").integer(), field("targetRevision").integer(), field("mapping").record(),
        field("constants").record(), field("copiedRows").entries(MAX_STORED_ROWS) { integer() })
    limits.receipts(link.copiedRows.size)
    endObject()
    return link
}
