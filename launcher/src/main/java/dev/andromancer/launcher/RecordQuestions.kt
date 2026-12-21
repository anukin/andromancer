package dev.andromancer.launcher

import androidx.compose.runtime.*
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.time.TimeSource
import kotlinx.coroutines.*

/** Each review is a new identity, including when the text and app happen to be identical. */
internal sealed interface QuestionStep {
    data object Entry : QuestionStep
    class Planning : QuestionStep
    class Review(val options: QueryOptions, val selected: RecordQuery?) : QuestionStep
    class Reading(val permit: RecordPermit) : QuestionStep
    class StockReview(val options: List<StockQuery>, val selected: StockQuery?) : QuestionStep
    class CheckingStock(val permit: StockPermit) : QuestionStep
    class AppointmentReview(
        val options: List<AppointmentQuery>, val selected: AppointmentQuery?, val plannedOn: LocalDate,
    ) : QuestionStep
    class CheckingAppointments(val permit: AppointmentPermit) : QuestionStep
    sealed interface Result : QuestionStep {
        val followUp: QuestionContext?
    }
    class StockResult(val answer: StockAnswer, private val order: StockOrder?) : Result {
        override val followUp get() = order?.takeIf { it.isCurrent }
    }
    class AppointmentResult(val answer: AppointmentAnswer, private val context: AppointmentFollowUp) : Result {
        override val followUp get() = context.takeIf { it.isCurrent }
    }
    class Answer(val query: RecordQuery, val result: Aggregate, private val context: QuestionFollowUp? = null) : Result {
        override val followUp get() = context?.takeIf { it.isCurrent }
    }
}

private fun QuestionStep?.revokeAccess() {
    when (this) {
        is QuestionStep.Reading -> permit.revoke()
        is QuestionStep.CheckingStock -> permit.revoke()
        is QuestionStep.CheckingAppointments -> permit.revoke()
        is BookingStep -> revoke()
        else -> Unit
    }
}

/** Transient screen state. There is no yes/no text command, reusable grant or persisted history. */
internal class RecordQuestions(
    private val scope: CoroutineScope,
    private val designs: () -> List<SavedDesign>,
    private val weekStart: () -> DayOfWeek,
    private val read: (RecordPermit) -> Aggregate,
    private val predict: suspend (PhoneModel, String) -> String,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val preferredInvoice: () -> InvoiceTarget? = { null },
    private val followUpTime: TimeSource = TimeSource.Monotonic,
    private val readStock: (StockPermit) -> StockAnswer = { error("Inventory is unavailable") },
    private val readAppointments: (AppointmentPermit) -> AppointmentAnswer = { error("Appointments are unavailable") },
    private val reviewBooking: (BookingLookupPermit) -> BookingReview = { error("Appointments are unavailable") },
    private val commitBooking: (BookingConfirmation) -> Pair<BookingReference, Boolean> = {
        error("Appointments are unavailable")
    },
    private val prepareSale: (StockOrder, EntryRequest.Invoice) -> Unit = { _, _ -> error("Sales are unavailable") },
    private val onFollowUp: (QuestionContext?) -> Unit = {},
    private val onUnpaidResult: (SavedDesign?) -> Unit = {},
    private val business: () -> BusinessSettings = { BusinessSettings() },
) {
    var step by mutableStateOf<QuestionStep?>(null)
        private set
    var text by mutableStateOf("")
        private set
    var model by mutableStateOf<PhoneModel?>(null)
        private set
    var issue by mutableStateOf<String?>(null)
        private set
    var invoiceTemplate by mutableStateOf<String?>(null)
        private set
    val needsInvoice get() = invoiceTemplate != null
    private var job: Job? = null
    var previous by mutableStateOf<QuestionContext?>(null)
        private set
    val localOnly get() = when {
        looksLikeBookingChange(text) -> true
        looksLikeAppointmentQuestion(text) -> issue != null && !appointmentModelUsed
        else -> looksLikeStockQuestion(text) || looksLikeStockInvoice(text) || looksLikeQuestionFollowUp(text) ||
            appointmentFollowUp(text)
    }
    private var appointmentModelUsed = false

    fun start(input: String, phone: PhoneModel?, followUp: QuestionContext? = null) {
        cancel()
        previous = followUp?.takeIf { it.isCurrent }
        text = input
        model = phone
        step = QuestionStep.Entry
        if (input.isNotBlank()) propose()
    }

    fun close() = finish(keepFollowUp = true)

    fun cancel() = finish(keepFollowUp = false)

    private fun finish(keepFollowUp: Boolean) {
        val answer = (step as? QuestionStep.Result)?.takeIf { keepFollowUp }
        val last = (answer as? QuestionStep.Answer)?.query
        onUnpaidResult(last?.takeIf { it.intent.measure == QuestionMeasure.UNPAID }?.source)
        onFollowUp(answer?.followUp)
        previous = null
        step.revokeAccess()
        step = null
        job?.cancel()
        job = null
        text = ""
        issue = null
        invoiceTemplate = null
        model = null
    }

    fun askAnother(answer: QuestionStep.Result) {
        if (step === answer) start("", model, answer.followUp)
    }

    fun forgetPrevious() {
        if (step == QuestionStep.Entry) previous = null
    }

    fun reviewReminder(options: QueryOptions) {
        val query = options.choices.single()
        require(query.intent.measure == QuestionMeasure.UNPAID)
        cancel()
        text = "Show unpaid invoices"
        step = QuestionStep.Review(options, query)
    }

    fun edit(value: String) {
        if (step != QuestionStep.Entry || value.length > 320) return
        text = value
        issue = null
        invoiceTemplate = null
    }

    fun revise() {
        if (step == null) return
        val input = text
        start("", model, previous)
        text = input
    }

    fun useRules() {
        if (step == QuestionStep.Entry) {
            model = null
            issue = null
        }
    }

    fun propose() {
        if (step != QuestionStep.Entry || text.isBlank()) return
        val question = text.trim()
        val phone = model
        val date = today()
        issue = null
        invoiceTemplate = null
        appointmentModelUsed = false
        if (looksLikeBookingChange(question)) {
            val original = (previous as? BookingFollowUp)?.takeIf { it.isCurrent }
            previous = null
            perform(QuestionStep.Planning()) {
                val settings = withContext(Dispatchers.IO) { business() }
                val parsed = parseBookingChange(question, date, original?.reference, settings)
                if (parsed.request.reference != null) previous = original
                withContext(Dispatchers.IO) { parsed.access(designs(), date, settings.book) }
            }
            return
        }
        if (looksLikeAppointmentQuestion(question)) {
            previous = null
            perform(QuestionStep.Planning()) {
                val (books, preferred) = withContext(Dispatchers.IO) { designs() to business().book }
                val options = planBookQuestion(question, date, books, preferred, if (phone == null) null else { cue ->
                    appointmentModelUsed = true
                    predict(phone, cue)
                })
                QuestionStep.AppointmentReview(options, options.singleOrNull(), date)
            }
            return
        }
        if ((previous is AppointmentFollowUp && looksLikeQuestionFollowUp(question)) ||
            (appointmentFollowUp(question) && previous !is QuestionFollowUp)) {
            val original = previous as? AppointmentFollowUp
            previous = original
            perform(QuestionStep.Planning()) {
                requireNotNull(original) { NO_QUESTION_FOLLOW_UP }
                val query = withContext(Dispatchers.IO) { original.rebind(question, designs(), date) }
                require(original.isCurrent) { NO_QUESTION_FOLLOW_UP }
                QuestionStep.AppointmentReview(listOf(query), query, date)
            }
            return
        }
        if (looksLikeStockInvoice(question)) {
            if (previous !is StockOrder) previous = null
            try {
                val order = requireNotNull(previous as? StockOrder) { CHECK_AGAIN }
                val invoice = requireNotNull(parseStockInvoice(question, order, date)) { CHECK_AGAIN }
                cancel()
                prepareSale(order, invoice)
            } catch (bad: IllegalArgumentException) {
                issue = bad.message ?: CHECK_AGAIN
            }
            return
        }
        if (looksLikeStockQuestion(question)) {
            previous = null
            perform(QuestionStep.Planning()) {
                val stock = requireNotNull(parseStockQuestion(question))
                val options = withContext(Dispatchers.IO) { stock.queries(designs()) }
                QuestionStep.StockReview(options, options.singleOrNull())
            }
            return
        }
        if (looksLikeQuestionFollowUp(question)) {
            val original = previous as? QuestionFollowUp
            previous = original
            perform(QuestionStep.Planning()) {
                val period = questionFollowUpPeriod(question)
                val context = requireNotNull(original?.takeIf { it.isCurrent }) { NO_QUESTION_FOLLOW_UP }
                val query = withContext(Dispatchers.IO) { context.rebind(designs(), period, date, weekStart()) }
                require(context.isCurrent) { NO_QUESTION_FOLLOW_UP }
                QuestionStep.Review(QueryOptions(listOf(query), missingDates = false), query)
            }
            return
        }
        previous = null
        perform(QuestionStep.Planning()) {
            val infer: (suspend (String) -> String)? =
                if (phone == null) null else { prompt -> predict(phone, prompt) }
            val intent = planQuestion(question, infer)
            currentCoroutineContext().ensureActive()
            val options = withContext(Dispatchers.IO) {
                val sources = designs()
                val eligible = if (intent.measure.billing) sources.withPreferredInvoice(preferredInvoice()) else sources
                recordQueries(eligible, intent, date, weekStart())
            }
            if (options.choices.isEmpty()) {
                invoiceTemplate = when {
                    intent.measure == QuestionMeasure.UNPAID -> PAYMENT_INVOICE
                    intent.measure.billing -> DATED_INVOICE
                    else -> null
                }
                issue = when {
                    intent.measure == QuestionMeasure.UNPAID ->
                        "Use a dated invoice app with a text field called payment_status or status. Mark unpaid lines “unpaid”."
                    intent.measure == QuestionMeasure.MONTHLY_BILLING ->
                        "A monthly chart needs invoices with a billing date, quantity and unit price."
                    intent.measure == QuestionMeasure.CYCLE_LENGTH ->
                        "Save a period tracker and log at least two starts within the last six months."
                    intent.measure == QuestionMeasure.COMPARE_EXPENSES ->
                        "Save an expense tracker to compare this month with last month."
                    options.missingDates && needsInvoice ->
                        "A monthly or daily total needs an invoice date. Try “How much did I invoice all time?” or create a dated invoice app."
                    options.missingDates -> "No matching app has a date field. Try asking about all time."
                    needsInvoice -> "Create an invoice app with a date, quantity and unit price to ask about billing."
                    else -> "No saved app has the fields needed for this calculation."
                }
                QuestionStep.Entry
            } else QuestionStep.Review(options, options.choices.singleOrNull())
        }
    }

    fun select(review: QuestionStep.Review, option: RecordQuery) {
        if (step === review && review.options.choices.any { it === option }) {
            step = QuestionStep.Review(review.options, option)
        }
    }

    fun chooseAgain(review: QuestionStep.Review) {
        if (step === review) step = QuestionStep.Review(review.options, null)
    }

    fun select(review: QuestionStep.StockReview, option: StockQuery?) {
        if (step === review && (option == null || review.options.any { it === option })) {
            step = QuestionStep.StockReview(review.options, option)
        }
    }

    fun allowOnce(review: QuestionStep.StockReview) {
        if (step !== review) return
        val query = review.selected ?: return
        val permit = StockPermit(query)
        perform(QuestionStep.CheckingStock(permit)) {
            val answer = withContext(Dispatchers.IO) { readStock(permit) }
            require(answer.query == query) { CHECK_AGAIN }
            QuestionStep.StockResult(answer, StockOrder.fromAnswer(answer, followUpTime.markNow()))
        }
    }

    fun select(review: QuestionStep.AppointmentReview, option: AppointmentQuery?) {
        if (step === review && (option == null || review.options.any { it === option })) {
            step = QuestionStep.AppointmentReview(review.options, option, review.plannedOn)
        }
    }

    fun allowOnce(review: QuestionStep.AppointmentReview) {
        if (step !== review) return
        val query = review.selected ?: return
        if (previous?.isCurrent == false || today() != review.plannedOn) {
            revise()
            issue = "The date or follow-up expired. Ask the question again."
            return
        }
        previous = null
        val permit = AppointmentPermit(query)
        perform(QuestionStep.CheckingAppointments(permit)) {
            val result = withContext(Dispatchers.IO) { readAppointments(permit) }
            require(result.query == query) { "Review the book and date again." }
            QuestionStep.AppointmentResult(result, AppointmentFollowUp(query, followUpTime.markNow()))
        }
    }

    fun allowOnce(review: QuestionStep.Review) {
        if (step !== review) return
        val query = review.selected ?: return
        val context = previous as? QuestionFollowUp
        if (context != null && !context.isCurrent) {
            revise()
            issue = NO_QUESTION_FOLLOW_UP
            return
        }
        previous = null
        val permit = RecordPermit(query)
        perform(QuestionStep.Reading(permit)) {
            val result = withContext(Dispatchers.IO) { read(permit) }
            QuestionStep.Answer(query, result, QuestionFollowUp.fromAnswer(query, followUpTime.markNow(), context))
        }
    }

    fun select(access: BookingStep.Access, option: SavedDesign?) {
        if (step === access && (option == null || access.options.any { it === option })) {
            step = BookingStep.Access(access.options, option, access.request, access.plannedOn)
        }
    }

    private fun currentBooking(request: BookingRequest, date: LocalDate): Boolean {
        val reference = request.reference
        val last = (previous as? BookingFollowUp)?.takeIf { it.isCurrent }
        if (today() == date && (reference == null || reference == last?.reference)) return true
        revise()
        issue = if (reference != null) NO_BOOKING_REFERENCE else "The day changed. Review the request again."
        return false
    }

    fun allowOnce(access: BookingStep.Access) {
        if (step !== access) return
        val book = access.selected ?: return
        if (!currentBooking(access.request, access.plannedOn)) return
        val permit = BookingLookupPermit(book, access.request)
        perform(BookingStep.Lookup(permit)) {
            val review = withContext(Dispatchers.IO) { reviewBooking(permit) }
            require(review.source == book && review.request == access.request) { BOOK_CHANGED }
            BookingStep.Preview(review, review.choices.singleOrNull(), access.plannedOn)
        }
    }

    fun select(preview: BookingStep.Preview, option: BookingChoice?) {
        if (step === preview && (option == null || preview.review.choices.any { it === option })) {
            step = BookingStep.Preview(preview.review, option, preview.plannedOn)
        }
    }

    fun confirm(preview: BookingStep.Preview, choice: BookingChoice) {
        if (step !== preview || preview.selected !== choice || !choice.free || choice.unchanged(preview.review.request)) return
        val review = preview.review
        if (!currentBooking(review.request, preview.plannedOn)) return
        previous = null
        val confirmation = review.confirm(choice)
        perform(BookingStep.Saving(confirmation)) {
            val (reference, published) = withContext(Dispatchers.IO) { commitBooking(confirmation) }
            BookingResult(SavedBooking(review.source, review.request, choice, reference, published), followUpTime.markNow())
        }
    }

    private fun perform(active: QuestionStep, operation: suspend () -> QuestionStep) {
        step = active
        val running = scope.launch(start = CoroutineStart.LAZY) {
            fun failed(message: String) {
                if (step !== active) return
                issue = message
                step = QuestionStep.Entry
            }
            try {
                // A model deadline must never report a committed write as a failed request.
                val next = if (active is BookingStep.Saving) operation() else withTimeout(60_000L) { operation() }
                ensureActive()
                if (step === active) step = next
            } catch (_: TimeoutCancellationException) {
                failed("The request timed out. Try On device.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (bad: IllegalArgumentException) {
                failed(if (active is QuestionStep.Reading || active is QuestionStep.CheckingAppointments)
                    "The app or its data changed. Review a new question."
                    else bad.message ?: "Check the question and try again.")
            } catch (_: IOException) {
                failed("The model is unavailable. Import it again or use On device.")
            } catch (_: IllegalStateException) {
                failed(if (active is BookingStep.Saving) "Couldn’t save that change. Check the appointment book."
                    else "Couldn't read the saved app. Your records are unchanged.")
            } catch (_: OutOfMemoryError) {
                failed("Low memory. Try On device.")
            } finally {
                active.revokeAccess()
                if (job === coroutineContext.job) job = null
            }
        }
        job = running
        running.start()
    }
}
