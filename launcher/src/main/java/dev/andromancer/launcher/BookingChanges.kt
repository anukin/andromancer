package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean

internal enum class BookingOperation { BOOK, MOVE, EDIT, CANCEL }

private val visitSelector = mapOf("name" to ArgumentType.TEXT, "visit" to ArgumentType.POSITION,
    "version" to ArgumentType.POSITION)
internal val bookingActions = listOf(
    ActionSpec("book_appointment", writes = true, required = mapOf(
        "name" to ArgumentType.TEXT, "service" to ArgumentType.TEXT, "day" to ArgumentType.DATE,
        "start" to ArgumentType.TEXT, "cents" to ArgumentType.DECIMAL)),
    ActionSpec("move_appointment", writes = true, required = mapOf("day" to ArgumentType.DATE),
        optional = visitSelector + ("start" to ArgumentType.TEXT)),
    ActionSpec("edit_appointment", writes = true, optional = visitSelector +
        mapOf("service" to ArgumentType.TEXT, "cents" to ArgumentType.DECIMAL)),
    ActionSpec("cancel_appointment", writes = true, optional = visitSelector),
)

internal data class BookingReference(val source: SavedDesign, val visitId: Long, val version: Long)

internal data class BookingRequest(
    val operation: BookingOperation,
    val name: String? = null,
    val service: String? = null,
    val day: LocalDate? = null,
    val start: Int? = null,
    val cents: Long? = null,
    val reference: BookingReference? = null,
    val rememberedPrice: Boolean = false,
)

internal data class BookingVisit(
    val reference: BookingReference,
    val name: String,
    val personId: Long,
    val service: String,
    val day: LocalDate,
    val start: Int,
    val duration: Int,
    val cents: Long,
    val remind: Boolean,
)

internal data class BookingChoice(
    val name: String,
    val personId: Long?,
    val visit: BookingVisit?,
    val targetStart: Int?,
    val free: Boolean,
) {
    fun unchanged(request: BookingRequest) = visit != null && when (request.operation) {
        BookingOperation.MOVE -> visit.day == request.day && visit.start == targetStart
        BookingOperation.EDIT -> request.service == visit.service || request.cents == visit.cents
        else -> false
    }
}

private fun AtomicBoolean.spend() {
    require(compareAndSet(true, false)) { "This approval has expired. Review the booking again." }
}

internal class BookingLookupPermit(private val source: SavedDesign, private val request: BookingRequest) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    fun consume(): Pair<SavedDesign, BookingRequest> {
        available.spend()
        return source to request
    }
}

internal class BookingReview(
    val source: SavedDesign,
    val request: BookingRequest,
    val choices: List<BookingChoice>,
    private val version: Long,
) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    fun confirm(choice: BookingChoice): BookingConfirmation {
        available.spend()
        require(choices.any { it === choice }) { "Select an appointment from this review." }
        val selected = choice.visit?.let { request.copy(name = null, reference = it.reference) } ?: request
        return BookingConfirmation { store, now -> store.saveReviewedBooking(source, selected, choice, version, now) }
    }
}

internal class BookingConfirmation(private val commit: (AppStore, LocalDateTime?) -> BookingReference) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    internal fun consume(store: AppStore, now: LocalDateTime?): BookingReference {
        available.spend()
        return commit(store, now)
    }
}

internal fun BookingRequest.checked(source: SavedDesign): AppointmentSpec {
    val spec = requireNotNull(source.definition.appointments) { "Select an appointment book." }
    require(name == null || name.isDisplayText(80)) { "Enter a name of up to 80 characters." }
    require(day == null || day.year in 1..9999) { "Select a valid date." }
    require(start == null || (start in 0..1425 && start % 15 == 0)) { "Select a quarter-hour start." }
    require(reference == null || (reference.source == source && reference.visitId > 0 && reference.version >= 0)) {
        BOOK_CHANGED
    }
    if (operation != BookingOperation.BOOK) {
        require((name == null) != (reference == null)) { "Select a name or a reviewed appointment." }
    }
    require(cents == null || cents in 0L..999_999_999L) { "Check the appointment fee." }
    require(service == null || service.isDisplayText(80)) { "Choose one short service name." }
    val action = when (operation) {
        BookingOperation.BOOK -> {
            require(name != null && service != null && day != null && start != null && cents != null && reference == null) {
                "Review a name, service, date, time, and fee for the booking."
            }
            "book_appointment"
        }
        BookingOperation.MOVE -> {
            require(day != null && service == null && cents == null) { "Select a new date or time." }
            "move_appointment"
        }
        BookingOperation.EDIT -> {
            require(day == null && start == null && (service == null) != (cents == null)) {
                "Change one service or fee at a time."
            }
            "edit_appointment"
        }
        BookingOperation.CANCEL -> {
            require(day == null && start == null && service == null && cents == null) { "Select the appointment to cancel." }
            "cancel_appointment"
        }
    }
    val arguments = buildMap {
        name?.let { put("name", it) }
        service?.let { put("service", it) }
        day?.let { put("day", it.toString()) }
        start?.let { put("start", bookingTime(it)) }
        cents?.let { put("cents", it.toString()) }
        reference?.let {
            put("visit", it.visitId.toString())
            put("version", it.version.toString())
        }
    }
    source.checkedReview(AppCall(source.id, source.revision, action, arguments), writes = true)
    return spec
}

private const val CHOICE_LIMIT = 20

// Shared by profile and visit lookup. Do not treat a partial name or a SQL wildcard as a match.
private const val SAME_NAME = "replace(name, '’', char(39)) = replace(?, '’', char(39)) COLLATE NOCASE"
private fun SQLiteDatabase.matchingPeople(source: SavedDesign, name: String): List<Profile> = rawQuery(
    """SELECT id,name FROM booking_profiles WHERE app_id=? AND $SAME_NAME ORDER BY id LIMIT ?""",
    arrayOf(source.id.toString(), name, (CHOICE_LIMIT + 1).toString()),
).use { rows ->
    buildList { while (rows.moveToNext()) add(Profile(rows.getLong(0), rows.getString(1), "")) }.also {
        require(it.size <= CHOICE_LIMIT) { "Too many profiles match. Open the book to choose a client." }
    }
}

private fun SQLiteDatabase.matchingVisits(
    source: SavedDesign, request: BookingRequest, version: Long, now: LocalDateTime,
): List<BookingVisit> {
    val ref = request.reference
    require(ref == null || ref.version == version) { BOOK_CHANGED }
    val selector = if (ref == null) SAME_NAME else "b.id=?"
    val identity = ref?.visitId?.toString() ?: requireNotNull(request.name)
    val earliest = now.firstBookableMinute()
    val today = now.toLocalDate().toString()
    return rawQuery(
        """SELECT b.id,p.name,b.profile_id,b.service,b.day,b.start,b.duration,b.fee,b.remind
           FROM bookings b JOIN booking_profiles p ON p.app_id=b.app_id AND p.id=b.profile_id
           WHERE b.app_id=? AND b.status='BOOKED' AND $selector
           AND (b.day>? OR (b.day=? AND b.start>=?))
           ORDER BY b.day,b.start,b.id LIMIT ?""",
        arrayOf(source.id.toString(), identity, today, today, earliest.toString(), (CHOICE_LIMIT + 1).toString()),
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) add(BookingVisit(
                BookingReference(source, rows.getLong(0), version), rows.getString(1), rows.getLong(2),
                rows.getString(3), LocalDate.parse(rows.getString(4)), rows.getInt(5), rows.getInt(6),
                rows.getLong(7), rows.getInt(8) != 0,
            ))
        }.also {
            require(it.size <= CHOICE_LIMIT) { "Too many appointments match. Open the book to choose one." }
            require(ref == null || it.size == 1) { BOOK_CHANGED }
        }
    }
}

private fun LocalDate.atMinute(start: Int) = atStartOfDay().plusMinutes(start.toLong())

private fun SQLiteDatabase.slotFree(
    source: SavedDesign, day: LocalDate, start: Int, duration: Int, moving: Long?,
): Boolean = firstFreeStart(arrayOf(source.id.toString(), day.toString()), start, start, duration, moving) != null

internal fun AppStore.reviewBooking(permit: BookingLookupPermit, now: LocalDateTime? = null): BookingReview {
    val (source, request) = permit.consume()
    val spec = request.checked(source)
    return forDesign(source, false) {
        val reading = now ?: LocalDateTime.now()
        val version = recordVersion(source.id)
        val day = request.day
        require(day == null || day >= reading.toLocalDate()) { "Choose a date that has not passed." }
        require(day == null || request.start == null || day.atMinute(request.start) >= reading) { "Choose a future time." }
        val choices = if (request.operation == BookingOperation.BOOK) {
            val name = requireNotNull(request.name)
            val start = requireNotNull(request.start)
            require(start in spec.opens..(spec.closes - spec.minutes)) { BOOK_LIMIT }
            val free = slotFree(source, requireNotNull(day), start, spec.minutes, null)
            val people = matchingPeople(source, name)
            if (people.isEmpty()) listOf(BookingChoice(name, null, null, start, free))
            else people.map { BookingChoice(it.name, it.id, null, start, free) }
        } else {
            matchingVisits(source, request, version, reading).map { visit ->
                val target = day?.let { request.start ?: visit.start }
                val free = if (day == null || target == null) true else {
                    target in spec.opens..(spec.closes - visit.duration) && day.atMinute(target) >= reading &&
                        slotFree(source, day, target, visit.duration, visit.reference.visitId)
                }
                BookingChoice(visit.name, visit.personId, visit, target, free)
            }
        }
        BookingReview(source, request, choices, version)
    }
}

internal fun AppStore.confirmBooking(
    confirmation: BookingConfirmation, now: LocalDateTime? = null,
): BookingReference = confirmation.consume(this, now)

private fun AppStore.saveReviewedBooking(
    source: SavedDesign, request: BookingRequest, choice: BookingChoice, version: Long, now: LocalDateTime?,
): BookingReference {
    val spec = request.checked(source)
    return forDesign(source, true) {
        require(recordVersion(source.id) == version) { BOOK_CHANGED }
        require(!choice.unchanged(request)) { "The appointment already has those details." }
        val reading = now ?: LocalDateTime.now()
        var app = SavedApp(source.id, source.revision, source.definition, AppData(), recordVersion = version)
        val existing = choice.visit?.let { reviewed ->
            matchingVisits(source, request, version, reading).single().also {
                require(it == reviewed) { BOOK_CHANGED }
            }
        }
        val day = request.day
        val start = choice.targetStart
        val duration = existing?.duration ?: spec.minutes
        if (day != null && start != null) {
            require(day.atMinute(start) >= reading) { "Choose a future time." }
            require(start in spec.opens..(spec.closes - duration)) { BOOK_LIMIT }
            require(slotFree(source, day, start, duration, existing?.reference?.visitId)) { SLOT_BUSY }
        }
        val change = when (request.operation) {
            BookingOperation.BOOK -> {
                val name = requireNotNull(request.name)
                val people = matchingPeople(source, name)
                val person = choice.personId?.also { id ->
                    require(people.any { it.id == id && it.name == choice.name }) { BOOK_CHANGED }
                } ?: run {
                    require(people.isEmpty()) { BOOK_CHANGED }
                    val id = applyBooking(app, BookChange.Person(null, name, ""))
                    app = app.copy(recordVersion = recordVersion(source.id))
                    id
                }
                BookChange.Slot(null, person, requireNotNull(day), requireNotNull(start), duration,
                    requireNotNull(request.service), requireNotNull(request.cents))
            }
            BookingOperation.MOVE, BookingOperation.EDIT -> {
                val visit = requireNotNull(existing)
                BookChange.Slot(visit.reference.visitId, visit.personId, day ?: visit.day, start ?: visit.start,
                    duration, request.service ?: visit.service, request.cents ?: visit.cents, visit.remind)
            }
            BookingOperation.CANCEL -> BookChange.Finish(requireNotNull(existing).reference.visitId, VisitStatus.CANCELLED)
        }
        val id = applyBooking(app, change)
        BookingReference(source, id, recordVersion(source.id))
    }
}
