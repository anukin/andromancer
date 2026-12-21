package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

// Compatibility is a property of the invoice design. prepareEntry validates the actual values.
private val checkoutInvoice = EntryRequest.Invoice("", "", "1", "", "", null)

internal fun SavedDesign.acceptsVisitInvoice(): Boolean = checkoutInvoice.supports(this)

internal class VisitCheckout private constructor(
    private val issuer: AppStore,
    val book: SavedApp,
    val visit: Visit,
    val invoice: SavedDesign,
    private val entry: EntryChange,
    val pricing: CheckoutPrice,
    val followUp: LocalDate?,
) {
    private val available = AtomicBoolean(true)
    val line: Record = Collections.unmodifiableMap(entry.after.toMap())

    fun revoke() = available.set(false)

    internal fun consume(store: AppStore): EntryChange {
        require(issuer === store && available.compareAndSet(true, false)) { "Review the checkout again." }
        return entry
    }

    companion object {
        internal fun read(
            store: AppStore, db: SQLiteDatabase, book: SavedApp, visitId: Long, invoice: SavedDesign, followUp: LocalDate?,
        ): VisitCheckout {
            val visit = db.checkoutVisit(book, visitId)
            db.checkoutFollowUp(book, visit, followUp)
            val pricing = db.quoteCheckout(book.id, visit)
            return VisitCheckout(store, book, visit, invoice, db.checkoutLine(invoice, visit, pricing.netCents),
                pricing, followUp)
        }
    }
}

internal fun AppStore.reviewCheckout(
    book: SavedApp, visitId: Long, invoice: SavedDesign, followUp: LocalDate?,
): VisitCheckout {
    require(invoice.id != book.id && invoice.acceptsVisitInvoice()) { "Choose a compatible dated invoice app." }
    return forDesign(book.design(), writing = false, related = invoice) {
        VisitCheckout.read(this@reviewCheckout, this, book, visitId, invoice, followUp)
    }
}

internal fun AppStore.confirmCheckout(draft: VisitCheckout): SavedApp {
    val reviewedLine = draft.consume(this)
    val book = draft.book
    val invoice = draft.invoice
    return forDesign(book.design(), writing = true, related = invoice) {
        val visit = checkoutVisit(book, draft.visit.id)
        require(visit == draft.visit) { BOOK_CHANGED }
        val next = checkoutFollowUp(book, visit, draft.followUp)
        val pricing = quoteCheckout(book.id, visit)
        require(pricing == draft.pricing) { "Checkout pricing changed. Review the checkout again." }
        val entry = checkoutLine(invoice, visit, pricing.netCents)
        require(entry == reviewedLine) { "The invoice app changed. Review the checkout again." }

        applyBooking(book, BookChange.Finish(visit.id, VisitStatus.COMPLETED))
        check(writeEntry(invoice, entry.call()).changed == draft.line)
        if (next != null) {
            val updated = book.copy(recordVersion = recordVersion(book.id))
            applyBooking(updated, next)
        }
        val db = this
        with(this@confirmCheckout) { db.current(book.id, book.revision) }
    }
}

private fun SQLiteDatabase.checkoutVisit(book: SavedApp, visitId: Long): Visit {
    require(book.definition.appointments != null && recordVersion(book.id) == book.recordVersion) { BOOK_CHANGED }
    require(visitId > 0) { "Select a booked appointment." }
    return rawQuery(
        """SELECT p.id,p.name,b.day,b.start,b.duration,b.service,b.fee,b.remind
           FROM bookings b JOIN booking_profiles p ON p.app_id=b.app_id AND p.id=b.profile_id
           WHERE b.app_id=? AND b.id=? AND b.status='BOOKED'""",
        arrayOf(book.id.toString(), visitId.toString()),
    ).use { row ->
        require(row.moveToFirst()) { "Select a booked appointment from this book." }
        Visit(visitId, Profile(row.getLong(0), row.getString(1), ""), LocalDate.parse(row.getString(2)),
            row.getInt(3), row.getInt(4), row.getString(5), row.getLong(6), VisitStatus.BOOKED, row.getInt(7) != 0)
    }
}

/** Resolve just the selected name inside one approved book, without fetching profile notes. */
internal fun AppStore.checkoutMatches(source: SavedDesign, name: String): Pair<SavedApp, List<Visit>> =
    forDesign(source, false) {
        require(source.definition.appointments != null && name.isDisplayText(80)) { "Select a book and client." }
        val db = this
        val book = with(this@checkoutMatches) { db.current(source.id, source.revision) }
        val ids = rawQuery("""SELECT b.id FROM bookings b JOIN booking_profiles p
            ON b.profile_id=p.id AND b.app_id=p.app_id WHERE b.app_id=? AND b.status='BOOKED'
            AND replace(p.name, '’', char(39))=replace(?, '’', char(39)) COLLATE NOCASE
            ORDER BY b.day,b.start,b.id LIMIT 21""", arrayOf(source.id.toString(), name)).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
        }
        require(ids.isNotEmpty()) { "No booked visits matched this client. Check the spelling or open the book." }
        require(ids.size <= 20) { "More than 20 visits match. Open the appointment book to pick one." }
        book to ids.map { checkoutVisit(book, it) }
    }

private fun SQLiteDatabase.checkoutLine(invoice: SavedDesign, visit: Visit, netCents: Long): EntryChange =
    prepareEntry(EntryPlan(invoice, checkoutInvoice.copy(
        customer = visit.person.name, job = visit.service, price = bookMoney(netCents), date = visit.day.toString(),
    )))

private fun SQLiteDatabase.checkoutFollowUp(book: SavedApp, visit: Visit, day: LocalDate?): BookChange.Slot? {
    if (day == null) return null
    require(day.year in 1..9999 && day > visit.day &&
        day.atStartOfDay().plusMinutes(visit.start.toLong()) >= LocalDateTime.now()) {
        "Choose a later date with a start time that has not passed."
    }
    val next = BookChange.Slot(null, visit.person.id, day, visit.start, visit.minutes, visit.service, visit.cents,
        remind = true)
    next.validate(requireNotNull(book.definition.appointments))
    require(firstFreeStart(arrayOf(book.id.toString(), day.toString()), next.start, next.start, next.minutes) != null) {
        SLOT_BUSY
    }
    return next
}
