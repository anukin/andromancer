package dev.andromancer.launcher

import java.time.LocalDate

internal const val MAX_ARCHIVE_BYTES = 16 * 1024 * 1024
internal const val ARCHIVE_APP_LIMIT = 256
internal const val ARCHIVE_REVISION_LIMIT = 256
internal const val ARCHIVE_TOTAL_REVISIONS = 4096
internal const val ARCHIVE_TOTAL_ROWS = 50_000
internal const val ARCHIVE_TOTAL_PEOPLE = 10_000
internal const val ARCHIVE_TOTAL_VISITS = 50_000
internal const val ARCHIVE_TOTAL_COPIES = 50_000
internal const val BAD_ARCHIVE = "This backup is invalid or exceeds the supported limits."

internal data class ArchiveSummary(
    val totalApps: Int,
    val entries: Int,
    val people: Int,
    val visits: Int,
    val workflows: Int,
    val titles: List<String>,
    val linkedParents: Int = 0,
    val linkedChildren: Int = 0,
    val linkedDetails: Int = 0,
    val related: Int = 0,
    val payments: Int = 0,
    val stockMoves: Int = 0,
    val reorderLevels: Int = 0,
)

internal data class AppArchive(val apps: List<ArchivedApp>, val workflows: List<ArchivedWorkflow>) {
    fun summary() = ArchiveSummary(
        apps.size, apps.sumOf { it.rows.size }, apps.sumOf { it.people.size }, apps.sumOf { it.visits.size },
        workflows.size, apps.map { it.current.title },
        linkedParents = apps.sumOf { it.linkedGroups.size },
        linkedChildren = apps.sumOf { app -> app.linkedGroups.sumOf { it.children.size } },
        linkedDetails = apps.sumOf { it.linkedGroups.detailCount().toInt() },
        related = apps.sumOf { app -> app.related.sumOf { it.size } },
        payments = apps.sumOf { it.payments.size },
        stockMoves = apps.sumOf { app -> app.stock.sumOf { it.movements.size } },
        reorderLevels = apps.sumOf { app -> app.stock.count { it.reorder != null } },
    )
}

internal data class ArchivedApp(
    val key: Int,
    val revisions: List<Definition>,
    val count: Int,
    val items: List<String>,
    val budget: String?,
    val rows: List<ArchivedRow>,
    val people: List<ArchivedPerson>,
    val visits: List<ArchivedVisit>,
    val linkedGroups: List<LinkedGroup> = emptyList(),
    val related: List<List<ArchivedRelated>> = emptyList(),
    val payments: List<ArchivedPayment> = emptyList(),
    val stock: List<ArchivedStock> = emptyList(),
) {
    val current get() = revisions.last()
    fun design(revision: Int) = SavedDesign(key.toLong(), revision,
        requireNotNull(revisions.getOrNull(revision - 1)) { BAD_ARCHIVE })
}

internal data class ArchivedPayment(val invoice: Int, val entry: PaymentEntry)

internal data class ArchivedRelated(val owner: Int, val values: Record)

internal data class ArchivedRow(val key: Int, val values: Record)
internal data class ArchivedPerson(val key: Int, val name: String, val note: String)
internal data class ArchivedVisit(
    val person: Int,
    val day: LocalDate,
    val start: Int,
    val minutes: Int,
    val service: String,
    val cents: Long,
    val status: VisitStatus,
    val remind: Boolean,
)

internal data class ArchivedWorkflow(
    val name: String,
    val source: Int,
    val sourceRevision: Int,
    val target: Int,
    val targetRevision: Int,
    val mapping: Map<String, String>,
    val constants: Record,
    val copiedRows: List<Int>,
)

internal class ArchiveLimits {
    private var revisions = 0
    private var rows = 0
    private var people = 0
    private var visits = 0
    private var receipts = 0

    fun revisions(count: Int) {
        require(count in 1..ARCHIVE_REVISION_LIMIT && revisions + count <= ARCHIVE_TOTAL_REVISIONS) { BAD_ARCHIVE }
        revisions += count
    }

    fun rows(count: Int) {
        require(count in 0..MAX_STORED_ROWS) { BAD_ARCHIVE }
        addRows(count)
    }

    fun linked(parents: Int, children: Long, details: Long = 0) {
        require(parents in 0..MAX_LINKED_PARENTS && children in 0L..MAX_LINKED_CHILDREN.toLong() &&
            details in 0L..MAX_LINKED_DETAILS.toLong()) { BAD_ARCHIVE }
        addRows(parents + children.toInt() + details.toInt())
    }

    fun related(counts: List<Int>) {
        require(counts.size <= 3 && counts.all { it in 0..MAX_RELATED_ROWS }) { BAD_ARCHIVE }
        addRows(counts.sum())
    }

    fun payments(count: Int) {
        require(count in 0..MAX_PAYMENT_EVENTS) { BAD_ARCHIVE }
        addRows(count)
    }

    fun stockMoves(count: Int) {
        require(count in 0..MAX_STOCK_MOVES) { BAD_ARCHIVE }
        addRows(count)
    }

    private fun addRows(count: Int) {
        require(rows + count <= ARCHIVE_TOTAL_ROWS) { BAD_ARCHIVE }
        rows += count
    }

    fun people(count: Int) {
        require(count in 0..BOOK_MAX_PROFILES && people + count <= ARCHIVE_TOTAL_PEOPLE) { BAD_ARCHIVE }
        people += count
    }

    fun visits(count: Int) {
        require(count in 0..BOOK_MAX_VISITS && visits + count <= ARCHIVE_TOTAL_VISITS) { BAD_ARCHIVE }
        visits += count
    }

    fun receipts(count: Int) {
        require(count in 0..MAX_STORED_ROWS && receipts + count <= ARCHIVE_TOTAL_COPIES) { BAD_ARCHIVE }
        receipts += count
    }
}

internal fun AppArchive.checkedArchive(): AppArchive {
    require(apps.size <= ARCHIVE_APP_LIMIT && workflows.size <= MAX_WORKFLOWS) { BAD_ARCHIVE }
    val limits = ArchiveLimits()
    val byKey = apps.associateBy { it.key }
    require(byKey.size == apps.size) { BAD_ARCHIVE }
    for (app in apps) app.check(limits)
    val activeNames = mutableListOf<String>()
    for (link in workflows) {
        val source = requireNotNull(byKey[link.source]) { BAD_ARCHIVE }
        val target = requireNotNull(byKey[link.target]) { BAD_ARCHIVE }
        require(link.sourceRevision > 0 && link.targetRevision > 0) { BAD_ARCHIVE }
        val validated = validateWorkflow(link.name, source.design(link.sourceRevision), target.design(link.targetRevision),
            link.mapping, link.constants)
        require(validated.constants == link.constants) { BAD_ARCHIVE }
        if (link.sourceRevision == source.revisions.size && link.targetRevision == target.revisions.size) {
            require(activeNames.none { it.equals(link.name, ignoreCase = true) }) { BAD_ARCHIVE }
            activeNames.add(link.name)
        }
        limits.receipts(link.copiedRows.size)
        val rowKeys = source.rows.mapTo(hashSetOf()) { it.key }
        require(link.copiedRows.toSet().size == link.copiedRows.size &&
            link.copiedRows.all { it in rowKeys }) { BAD_ARCHIVE }
    }
    return this
}

private fun ArchivedApp.check(limits: ArchiveLimits) {
    require(key > 0) { BAD_ARCHIVE }
    limits.revisions(revisions.size)
    limits.rows(rows.size)
    limits.people(people.size)
    limits.visits(visits.size)
    limits.linked(linkedGroups.size, linkedGroups.sumOf { it.children.size.toLong() }, linkedGroups.detailCount())
    limits.related(related.map { it.size })
    limits.payments(payments.size)
    require(revisions.all { validateDefinition(it) == it }) { BAD_ARCHIVE }
    for ((previous, next) in revisions.zipWithNext()) checkArchivedRevision(previous, next)
    val values = rows.map { it.values }
    require(rows.all { it.key > 0 } && rows.map { it.key }.toSet().size == rows.size) { BAD_ARCHIVE }
    validateData(current, AppData(count = count, items = items, budget = budget))
    require(current.fields.isNotEmpty() || rows.isEmpty()) { BAD_ARCHIVE }
    require(values.all { normalizeRecord(current.fields, it) == it }) { BAD_ARCHIVE }
    current.form?.let { validateFormRows(it, values, budget) }
    validateStockArchive(current, rows, stock, limits)
    if (isPeriodTracker(current)) {
        require(values.map { it.getValue(PERIOD_START) }.distinct().size == values.size) { BAD_ARCHIVE }
    }

    val linkedSpec = current.linked
    require(linkedSpec != null || (linkedGroups.isEmpty() && related.isEmpty() && payments.isEmpty())) { BAD_ARCHIVE }
    if (linkedSpec != null) {
        require(current.kind == "linked" && rows.isEmpty() && people.isEmpty() && visits.isEmpty()) { BAD_ARCHIVE }
        validateLinkedGroups(linkedSpec, linkedGroups)
        validateRelatedArchive(linkedSpec, linkedGroups, related)
        validatePaymentArchive(linkedSpec, linkedGroups, payments)
        for (group in linkedGroups) for (event in group.history) {
            require(revisions.getOrNull(event.revision - 1)?.linked?.automation != null) { BAD_ARCHIVE }
        }
    }

    val spec = current.appointments
    require(spec != null || (people.isEmpty() && visits.isEmpty())) { BAD_ARCHIVE }
    if (spec != null) {
        require(people.all { it.key > 0 && it.name.isDisplayText(80) &&
            (it.note.isEmpty() || it.note.isDisplayText(160)) }) { BAD_ARCHIVE }
        val profiles = people.mapTo(hashSetOf()) { it.key }
        require(profiles.size == people.size) { BAD_ARCHIVE }
        for (visit in visits) {
            require(visit.person in profiles) { BAD_ARCHIVE }
            BookChange.Slot(null, visit.person.toLong(), visit.day, visit.start, visit.minutes,
                visit.service, visit.cents, visit.remind).validate(spec)
        }
        val occupied = visits.filter { it.status != VisitStatus.CANCELLED }
            .sortedWith(compareBy(ArchivedVisit::day, ArchivedVisit::start))
        require(occupied.zipWithNext().none { (first, second) ->
            first.day == second.day && first.start + first.minutes > second.start
        }) { BAD_ARCHIVE }
    }
}

private fun checkArchivedRevision(previous: Definition, next: Definition) {
    if (previous.linked != next.linked) {
        checkLinkedProgression(previous, next)
    } else if (previous.form != null && next.form != null && next.fields.size == previous.fields.size + 1) {
        val field = next.fields.last()
        val sample = when (field.type) {
            ArgumentType.TEXT -> "Unknown"
            ArgumentType.DECIMAL -> "0.00"
            ArgumentType.DATE -> "2000-01-01"
            ArgumentType.POSITION -> throw IllegalArgumentException(BAD_ARCHIVE)
        }
        validateEvolution(previous, FormEvolution(next, field, sample))
    } else validateDefinition(next, previous)
}
