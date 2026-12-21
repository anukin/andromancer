package dev.andromancer.launcher

import androidx.compose.runtime.*
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import kotlin.time.TimeSource
import kotlinx.coroutines.*

internal val creationRequest = Regex(
    """^\s*(?:(?:can|could|would) you )?(?:please )?(?:create|make|build|generate)\s+""",
    RegexOption.IGNORE_CASE
)

internal fun SavedDesign.entry() = AppEntry("saved:$id:${definition.kind}", definition.title)

internal enum class Page { Home, Running, Prompt, Preview, History }

/** All navigation and preview state is transient. Only a confirmed write reaches the database. */
internal class Workspace(
    internal val store: AppStore, private val scope: CoroutineScope, private val memory: PreferenceMemory,
    private val schedules: ScheduleStore?,
    private val context: android.content.Context,
    private val reminders: InvoiceReminders = InvoiceReminders(context),
    private val clock: Clock? = null,
    followUpTime: TimeSource = TimeSource.Monotonic,
    internal val widgets: AppointmentWidgets? = null,
    predictQuestion: suspend (PhoneModel, String) -> String = { model, prompt ->
        LocalInference.question(context, model, prompt)
    },
) {
    // The workspace can outlive a change of time zone. Resolve the device clock for each turn.
    private val deviceClock get() = clock ?: Clock.systemDefaultZone()
    private val followUps get() = InvoiceFollowUps(reminders, deviceClock, store::designs)
    internal val business = BusinessMemory(context)
    private val deletion = AppDeletion(store, memory, reminders, schedules, context::timerSettings,
        context::disableSavedShortcut, business)
    var deleteReview by mutableStateOf<DeleteReview?>(null)
        private set
    private var recentUnpaid: SavedDesign? = null
    var recentQuestion by mutableStateOf<QuestionContext?>(null)
        private set
    val questions = RecordQuestions(scope, store::designs, { memory.weekStart }, store::answer, predictQuestion,
        today = { LocalDate.now(deviceClock) }, preferredInvoice = reminders::preferred, followUpTime = followUpTime,
        readStock = store::checkStock, prepareSale = ::prepareSale, onFollowUp = { recentQuestion = it },
        readAppointments = { store.readAppointments(it, java.time.LocalDateTime.now(deviceClock)) },
        reviewBooking = { permit -> store.reviewBooking(permit, clock?.let { java.time.LocalDateTime.now(it) }) },
        commitBooking = { confirmation ->
            val reference = store.confirmBooking(confirmation, clock?.let { java.time.LocalDateTime.now(it) })
            reference to publishHome()
        },
        onUnpaidResult = { recentUnpaid = it }, business = business::read)
    var reminderEpoch by mutableIntStateOf(0)
        private set
    var phone by mutableStateOf<PhoneModel?>(null)
    var apps by mutableStateOf(emptyList<SavedDesign>())
        private set
    var catalogLoaded by mutableStateOf(false)
        private set
    var current by mutableStateOf<SavedApp?>(null)
        private set
    var today by mutableStateOf(LocalDate.now(deviceClock))
        private set
    var bookMinute by mutableStateOf(currentBookMinute())
        private set
    var page by mutableStateOf(Page.Home)
        private set
    var proposal by mutableStateOf<Definition?>(null)
        private set
    var evolution by mutableStateOf<FormEvolution?>(null)
        private set
    var restoring by mutableStateOf<Int?>(null)
        private set
    var revisions by mutableStateOf(emptyList<Int>())
        private set
    var reply by mutableStateOf<String?>(null)
        private set

    fun clearReply() {
        reply = null
        if (!visible) error = null
    }

    var question by mutableStateOf<Prompt?>(null)
        private set
    var entryStep by mutableStateOf<EntryStep?>(null)
        private set
    var tool by mutableStateOf<LocalTool?>(null)
        private set
    private var lastApp: RegisteredApp? = null
    private var session = 0

    fun endConversation() {
        session++
        tool?.dispose()
        tool = null
        editRequest = ""
        priorEdit = null
        editingLinked = false
        linkedReview = null
        relatedReview = null
        paymentReview = null
        chartReview = null
        dismissAutomationAccess()
        dismissAutomationPreview()
        deleteReview = null
        questions.cancel()
        question = null
        entryStep = null
        lastApp = null
        recentUnpaid = null
        clearReply()
    }

    private fun showResult(app: SavedDesign, message: String) {
        apps = listOf(app) + apps.filterNot { it.id == app.id }
        lastApp = registerApp(app.id, app.revision, app.definition)
        reply = app.definition.title + "\n" + message
    }

    fun submitCommand(text: String): Boolean {
        if (saving || visible) return true
        linkedEditHome(text)?.let {
            editFromHome(it)
            return true
        }
        if (startLocalTool(text)) return true
        val reference = recentUnpaid
        val lastQuestion = recentQuestion
        recentQuestion = null
        recentUnpaid = null
        val setting = try { reminderRequest(text, reference) } catch (bad: IllegalArgumentException) {
            question = null
            error = bad.message
            return true
        }
        if (setting != null) {
            question = null
            clearReply()
            invoiceSetting { followUps.handle(setting) }
            return true
        }
        val requestText = recordQuestion(text)
        val input = requestText ?: text
        if (requestText != null || looksLikeQuestionFollowUp(input) || looksLikeBookingChange(input) ||
            looksLikeAppointmentQuestion(input) ||
            lastQuestion is AppointmentFollowUp && appointmentFollowUp(input) ||
            looksLikeStockQuestion(input) || looksLikeStockInvoice(input)) {
            startQuestion(input, lastQuestion)
            return true
        }
        val key = text.trim().lowercase().trimEnd('.', '?', '!')
        val pending = question
        question = null
        clearReply()
        if (key in listOf("cancel", "never mind", "no", "stop")) {
            endConversation()
            reply = "Conversation\nCleared."
            return true
        }
        if (pending is Prompt.InvoiceReview && key in setOf("yes", "confirm")) {
            invoiceSetting { followUps.confirm(pending) }
            return true
        }
        if (pending is Prompt.InvoiceChoice) {
            val app = pending.options.chooseDesign(text)
            if (app == null) error = "Choose an invoice app by number or ask again."
            else invoiceSetting { followUps.select(pending.request, app) }
            return true
        }
        try {
            parseEntryOrder(text)?.let { order ->
                val epoch = session
                access({
                    val designs = store.designs()
                    val preferred = if (order.request.target == null) reminders.preferred() else null
                    val options = order.plans(designs)
                    if (preferred == null) options else options.filter { preferred.matches(it.source) }
                        .also { require(it.isNotEmpty()) { PREFERENCE_CHANGED } }
                }) { options ->
                    if (epoch == session) entryStep = EntryStep.Choose(options)
                }
                return true
            }
        } catch (bad: IllegalArgumentException) {
            error = bad.message
            return true
        }
        if (pending is Prompt.Edit) {
            val design = pending.options.chooseDesign(text)
            if (design == null) error = "Choose an app by number or ask again."
            else previewEdit(design, pending.request)
            return true
        }
        designEdit(text)?.let { change ->
            val options = apps.filter {
                if (change.title != null) it.definition.title.equals(change.title, true)
                else it.definition.form?.pdf != null
            }
            when (options.size) {
                0 -> error = "Open a saved form and choose Edit app."
                1 -> previewEdit(options.single(), change.request)
                else -> question = Prompt.Edit(change.request, options)
            }
            return true
        }
        if (pending is Prompt.Create && key in listOf("yes", "confirm", "create it")) {
            access({ store.create(pending.design) }) { app ->
                showResult(app.design(), "Created. Try “Add milk and eggs”.")
            }
            return true
        }
        if (schedules == null && (pending is Prompt.Approve || isSchedule(key))) {
            error = "Scheduled reports are unavailable in Personal."
            return true
        }
        if (schedules != null && pending is Prompt.Approve && key in listOf("yes", "confirm", "schedule it")) {
            val epoch = session
            access({ schedules.add(pending.schedule, store) }) { id ->
                if (epoch == session) reply = "Schedules\nSchedule $id saved. Ask “Show schedules” or “Cancel schedule $id”."
            }
            return true
        }
        if (schedules != null && isSchedule(key)) {
            val epoch = session
            access({
                val cancel = cancelSchedule.matchEntire(key)
                when {
                    cancel != null -> {
                        val id = cancel.groupValues[1].toInt()
                        schedules.cancel(id)
                        CommandOutcome(message = "Schedule $id cancelled.")
                    }
                    key in listOf("schedules", "show schedules") -> {
                        schedules.deliver(store)
                        CommandOutcome(message = schedules.describe())
                    }
                    else -> CommandOutcome(question = Prompt.Approve(
                        planSchedule(key, store.registry(), memory.weekStart)))
                }
            }) { outcome ->
                if (epoch == session) {
                    question = outcome.question
                    if (question == null) reply = "Schedules\n" + outcome.message
                }
            }
            return true
        }
        if (isMemoryRequest(text)) {
            val current = lastApp
            val epoch = session
            access({
                val message = memory.handle(text, store.registry(), current)
                if (key == "forget my preferences") {
                    reminders.forget()
                    business.clear()
                }
                if (key in setOf("memory", "show memory", "what do you remember")) {
                    val invoice = followUps.describePreference()
                    val company = business.read().describe(store.designs())
                    listOfNotNull(message.takeUnless { (invoice != null || company != null) && it == "No saved preferences." }, invoice, company)
                        .joinToString("\n")
                } else message
            }) { result ->
                if (epoch == session) {
                    reply = "Memory\n$result"
                    lastApp = null
                }
            }
            return true
        }
        val selected = (pending as? Prompt.Choose)?.select(text)
        val request = try {
            if (selected != null) pending.request else {
                inlineList(text)?.let {
                    question = Prompt.Create(it)
                    return true
                }
                parseCommand(text) ?: followUp(text)
            }
        } catch (invalid: IllegalArgumentException) {
            error = invalid.message
            return true
        } ?: run {
            if (pending != null && (key.toIntOrNull() != null || key in listOf("yes", "confirm"))) {
                error = "No matching choice. Ask again."
                return true
            }
            return false
        }
        val context = lastApp
        val epoch = session
        access({
            val command = if (request.action == "sum" && selected == null)
                requireNotNull(parseCommand(text, weekStart = memory.weekStart)) else request
            val matches = if (selected == null) {
                val registry = store.registry()
                val reference = if (command.kind == "list" && command.target == null && context?.kind != "list")
                    memory.defaultList(registry) else context
                resolveTargets(command, registry, reference)
            } else listOf(selected)
            if (matches.size == 1) {
                val result = store.runCommand(matches.single(), command)
                val published = command.action in recordReads || command.action == "read" || publishHome()
                CommandOutcome(result.source, result.message + publicationNote(published))
            } else CommandOutcome(question = Prompt.Choose(command, matches))
        }) { outcome ->
            val app = outcome.app
            if (epoch == session) {
                question = outcome.question
                if (app != null) showResult(app, outcome.message)
            } else if (app != null) {
                apps = listOf(app) + apps.filterNot { it.id == app.id }
            }
        }
        return true
    }

    private data class CommandOutcome(
        val app: SavedDesign? = null,
        val message: String = "",
        val question: Prompt? = null,
    )

    private fun invoiceSetting(block: () -> InvoiceReply) {
        val epoch = session
        access(block) { result ->
            reminderEpoch++
            if (epoch == session) {
                question = result.prompt
                reply = result.message
            }
        }
    }

    fun suggestReminder() {
        val answer = questions.step as? QuestionStep.Answer ?: return
        if (answer.query.intent.measure != QuestionMeasure.UNPAID) return
        questions.close()
        submitCommand("Remind me every Monday to follow up with them")
    }

    suspend fun reminderForHome() = withContext(Dispatchers.IO) { reminders.reminder() }

    fun millisUntil(reminder: InvoiceReminder) = Duration.between(deviceClock.instant(), reminder.due).toMillis()

    fun reviewReminder(reminder: InvoiceReminder) {
        if (visible || saving) return
        endConversation()
        val epoch = session
        access({ followUps.reviewDue(reminder) }) { options ->
            if (epoch == session) questions.reviewReminder(options)
        }
    }

    fun acknowledgeReminder(reminder: InvoiceReminder) {
        if (visible || saving) return
        endConversation()
        invoiceSetting {
            val next = reminders.advance(reminder, deviceClock.instant())
            InvoiceReply(message = "Reminder acknowledged\n" + next.describe())
        }
    }

    var adjustments by mutableStateOf(emptyList<String>())
        private set
    var corrected by mutableStateOf(false)
        private set
    var custom by mutableStateOf(false)
    var designingForm by mutableStateOf(false)
        private set
    var prompt by mutableStateOf("")
    var item by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    private var request by mutableStateOf<Job?>(null)
    val waiting get() = request != null
    val visible get() = page != Page.Home || questions.step != null || entryStep != null || tool != null

    fun showTool(next: LocalTool?) {
        if (saving || waiting) return
        endConversation()
        error = null
        tool = next
    }

    fun <T> toolAccess(owner: LocalTool, read: () -> T, result: (T) -> Unit) {
        if (tool !== owner) return
        access(read) {
            if (tool === owner) result(it)
            else if (it is RestoreReview) it.revoke()
        }
    }

    private data class RestoredCopies(val summary: ArchiveSummary, val catalog: List<SavedDesign>)

    fun restoreCopies(owner: BackupTool, review: RestoreReview) {
        if (tool !== owner || saving || waiting) return
        access({
            store.transaction(true) {
                RestoredCopies(review.restore(store), store.designs())
            }
        }) { result ->
            if (tool === owner) owner.restored(result.summary)
        }
    }

    fun saveCheckout(owner: CheckoutTool, draft: VisitCheckout) {
        if (tool !== owner || owner.draft !== draft || saving || waiting) return
        owner.saving()
        access({ store.confirmCheckout(draft) to publishHome() }) { (book, published) ->
            if (current?.id == book.id) current = book
            if (tool === owner) owner.saved(book, draft, published)
            reminderEpoch++
        }
    }

    fun reviewEntry(plan: EntryPlan) {
        val step = entryStep as? EntryStep.Choose ?: return
        if (step.options.none { it === plan }) return
        access({ store.reviewEntry(plan) }) { draft ->
            if (entryStep === step) entryStep = EntryStep.Review(draft)
        }
    }

    fun saveEntry(draft: EntryDraft) {
        val step = entryStep as? EntryStep.Review ?: return
        if (step.draft !== draft) return
        access({ store.confirmEntry(draft) to publishHome() }) { (source, published) ->
            if (entryStep === step) {
                entryStep = null
                val position = draft.changes.first().position
                showResult(source, when {
                    draft.plan.stock != null -> "Saved the invoice line and updated ${draft.plan.stock.definition.title}."
                    position == null -> "Saved a new invoice line."
                    else -> "Saved changes to entry $position."
                } + publicationNote(published))
            }
        }
    }

    private fun prepareSale(order: StockOrder, invoice: EntryRequest.Invoice) {
        val epoch = session
        access({
            val preferred = if (invoice.target == null) reminders.preferred() else null
            store.stockPlans(order, invoice, preferred)
        }) { plans ->
            if (epoch == session) entryStep = EntryStep.Choose(plans)
        }
    }

    fun ask(input: String = "") = startQuestion(input, recentQuestion)

    private fun startQuestion(input: String, previous: QuestionContext?) {
        if (saving || visible) return
        endConversation()
        error = null
        questions.start(input, phone, previous)
    }

    init {
        if (schedules != null) scope.launch(Dispatchers.IO) {
            try {
                schedules.deliver(store)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { error = "Check scheduled reports." }
            }
        }
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { store.designs() }
                apps = (apps + loaded).distinctBy { it.id }
                catalogLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                error = "Couldn't open saved apps."
            } catch (e: IllegalArgumentException) {
                error = "Couldn't read a saved app."
            }
        }
    }

    fun home() {
        cancelRequest()
        endConversation()
        current = null
        page = Page.Home
        error = null
        proposal = null
        evolution = null
        restoring = null
        revisions = emptyList()
        custom = false
        prompt = ""
        item = ""
    }

    fun openHomeCard(design: SavedDesign) {
        if (visible || saving || waiting) return
        val epoch = session
        access({ store.openCard(design) }) { if (session == epoch) open(it) }
    }

    fun open(design: SavedDesign) {
        val epoch = session
        // A Home tile follows the app ID. Reviewed questions and writes still pin their revision.
        access({ store.get(design.id) }) { if (session == epoch) open(it) }
    }

    suspend fun shortcutFor(source: SavedDesign): String =
        withContext(Dispatchers.IO) { store.shortcutFor(source) }

    /** Check the live destination first. A rejected tap must leave Home input intact.
     * On confirmation this lookup runs again, including the platform ownership check. */
    fun openFromHome(
        launch: HomeLaunch,
        mayReplace: (SavedDesign) -> Boolean,
        pinned: (String) -> Boolean = context::hasSavedShortcut,
    ) {
        val epoch = session
        access({
            when (launch) {
                is ShortcutLaunch -> {
                    val key = requireNotNull(launch.key) { SHORTCUT_UNAVAILABLE }
                    require(pinned(key)) { SHORTCUT_UNAVAILABLE }
                    store.openShortcut(key)
                }
                is WidgetLaunch -> requireNotNull(widgets) { WIDGET_UNAVAILABLE }.open(context, store, launch)
            }
        }) { app ->
            if (session == epoch) {
                if (page == Page.Running && current?.id == app.id) refreshDate()
                else if (mayReplace(app.design())) open(app)
            }
        }
    }

    // Publication happens only after the database commit. The caller must still show the saved result.
    private fun saveAndRefresh(write: () -> SavedApp, changedDesign: Boolean = false, done: (SavedApp) -> Unit) {
        var published = true
        access({ write().also { published = publishHome() } }) { saved ->
            done(saved)
            if (!published) error = if (changedDesign)
                "Saved. Android couldn’t clear a Home widget. Remove it from Home if it still shows the old value."
            else "Saved. The Home widget may be out of date. Tap Refresh on the widget."
        }
    }

    internal fun publicationNote(published: Boolean) = if (published) "" else
        "\nThe Home widget may be out of date. Tap Refresh on the widget."

    internal fun publishHome(): Boolean = try {
        widgets?.refresh(context) != false
    } catch (_: RuntimeException) { false }

    private fun open(app: SavedApp) {
        refreshDate()
        home()
        current = app
        page = Page.Running
    }

    fun createBusiness(owner: BusinessBuilder, preview: BusinessDraft) {
        if (tool !== owner || current != null || !owner.eligible(preview) || preview.design.linked == null) return
        if (owner.failed || owner.checking || owner.changedExample) return
        val checked = owner.proof != null
        toolAccess(owner, {
            // A direct call before composition must pass the same isolated checks.
            if (!checked) {
                try {
                    probeBusiness(context, preview.design, preview.examples)
                } catch (_: IllegalStateException) {
                    throw IllegalArgumentException("The sample check failed. Revise this design.")
                }
            }
            require(tool === owner && owner.eligible(preview) && !owner.failed && !owner.changedExample) {
                "Review the current design first."
            }
            store.create(preview.design)
        }) { open(it) }
    }

    fun createLinked(owner: LinkedTool, definition: Definition) {
        if (tool !== owner || current != null || owner.reviewed !== definition || definition.linked == null) return
        toolAccess(owner, { store.create(definition) }) { open(it) }
    }

    var editRequest by mutableStateOf("")
        private set
    var priorEdit by mutableStateOf<LinkedEdit?>(null)
        private set

    private fun editFromHome(intent: LinkedEditHome) {
        endConversation()
        val opened = session
        val known = apps
        val loaded = catalogLoaded
        access({
            val target = intent.choose(store.designs())
            if (loaded) require(target == intent.choose(known)) { "The app changed. Open the latest version to edit it." }
            store.get(target.id).also {
                require(it.design() == target) { "The app changed. Open the latest version to edit it." }
            }
        }) { saved ->
            if (session == opened) {
                open(saved)
                editRequest = intent.request
                editingLinked = true
            }
        }
    }

    var editingLinked by mutableStateOf(false)
        private set
    var linkedReview by mutableStateOf<LinkedRevision?>(null)
        private set

    fun startLinkedEdit(app: SavedApp) {
        if (page != Page.Running || current !== app || app.definition.linked == null ||
            editingLinked || deleteReview != null || saving || waiting) return
        beginLinkedEdit()
    }

    private fun beginLinkedEdit() {
        endConversation()
        error = null
        editingLinked = true
    }

    fun dismissLinkedReview(close: Boolean) {
        if (saving || !editingLinked) return
        linkedReview = null
        error = null
        if (close) {
            editRequest = ""
            priorEdit = null
            editingLinked = false
        }
    }

    fun reviewOffer(app: SavedApp, every: Int, percent: String) {
        if (page != Page.Running || current !== app || editingLinked || deleteReview != null ||
            saving || waiting || linkedReview != null) return
        val epoch = session
        val spec = requireNotNull(app.definition.linked)
        access({ store.reviewLinkedEdit(app, spec.offerEdit(every, percent)) }) { preview ->
            if (epoch == session && current === app && !editingLinked && deleteReview == null) {
                beginLinkedEdit()
                linkedReview = preview
            }
        }
    }

    fun reviewLinkedEdit(app: SavedApp, edit: LinkedEdit) {
        if (!editingLinked || page != Page.Running || current !== app || linkedReview != null) return
        val epoch = session
        access({ store.reviewLinkedEdit(app, edit) }) { preview ->
            if (editingLinked && session == epoch) linkedReview = preview
        }
    }

    fun applyLinkedEdit(review: LinkedRevision, continueEditing: Boolean = false) {
        if (!editingLinked || page != Page.Running || saving || waiting || linkedReview !== review ||
            current != review.before) return
        linkedReview = null
        val opened = session
        saveAndRefresh({ store.applyLinkedEdit(review) }, changedDesign = true) { updated ->
            current = updated
            editRequest = ""
            editingLinked = continueEditing && opened == session
            priorEdit = if (editingLinked) review.edit else null
        }
    }

    suspend fun linkedPage(app: SavedApp, parentId: Long?, offset: Int, childId: Long? = null): LinkedPage =
        withContext(Dispatchers.IO) {
            if (childId == null) store.linkedPage(app, parentId, offset)
            else store.linkedDetailPage(app, requireNotNull(parentId), childId, offset)
        }

    var paymentReview by mutableStateOf<PaymentReview?>(null)
        private set

    fun dismissPayment() {
        if (!saving) {
            paymentReview = null
            error = null
        }
    }

    fun reviewPayment(app: SavedApp, path: InvoicePath, entry: PaymentEntry) {
        if (current !== app || page != Page.Running || editingLinked || paymentReview != null || saving || waiting) return
        val epoch = session
        access({ store.reviewPayment(app, path, entry) }) {
            if (session == epoch) paymentReview = it
        }
    }

    fun setReorder(app: SavedApp, item: StockItem, level: Long?, done: () -> Unit) {
        if (current !== app || page != Page.Running || saving || waiting) return
        saveAndRefresh({ store.setReorder(app, item, level) }) {
            current = it
            done()
        }
    }

    fun savePayment(review: PaymentReview, done: () -> Unit) {
        if (paymentReview !== review || current !== review.app || page != Page.Running ||
            editingLinked || saving || waiting) return
        paymentReview = null
        saveAndRefresh({ store.applyPayment(review) }) {
            current = it
            done()
        }
    }

    var relatedReview by mutableStateOf<RelatedReview?>(null)
        private set

    fun dismissRelated() {
        if (!saving) {
            relatedReview = null
            error = null
        }
    }

    fun reviewRelated(app: SavedApp, screen: Int, owner: RelatedOwner, before: LinkedRow?, values: Record?) {
        if (current !== app || page != Page.Running || editingLinked || relatedReview != null || saving || waiting) return
        val epoch = session
        val snapshot = values?.toMap()
        access({ store.reviewRelated(app, screen, owner, before, snapshot) }) {
            if (session == epoch) relatedReview = it
        }
    }

    fun saveRelated(preview: RelatedReview, done: () -> Unit) {
        if (relatedReview !== preview || current !== preview.app || page != Page.Running ||
            editingLinked || saving || waiting) return
        relatedReview = null
        saveAndRefresh({ store.applyRelated(preview) }) {
            current = it
            done()
        }
    }

    private var automationEpoch = 0L
    var automationAccessReview by mutableStateOf<AutomationAccessReview?>(null)
        private set
    var automationPreview by mutableStateOf<AutomationReview?>(null)
        private set

    fun dismissAutomationAccess() {
        automationEpoch++
        automationAccessReview = null
    }

    fun dismissAutomationPreview() {
        automationEpoch++
        automationPreview = null
    }

    fun reviewAutomationAccess(app: SavedApp, expected: AutomationAccess, allow: Boolean,
                               done: (AutomationAccessReview) -> Unit) {
        if (page != Page.Running || current !== app || editingLinked || saving || waiting ||
            automationAccessReview != null || automationPreview != null) return
        val epoch = automationEpoch
        access({ store.reviewAutomationAccess(app, expected, allow) }) {
            if (epoch == automationEpoch) {
                automationAccessReview = it
                done(it)
            }
        }
    }

    fun saveAutomationAccess(review: AutomationAccessReview, done: (AutomationAccess) -> Unit) {
        if (page != Page.Running || current != review.app || automationAccessReview !== review ||
            editingLinked || saving || waiting) return
        dismissAutomationAccess()
        access({ review.save(store) }, done)
    }

    fun previewLinkedRecord(app: SavedApp, parentId: Long, childId: Long?, before: LinkedRow?, input: Record,
                            done: (Record, RuleResult?, AutomationReview?) -> Unit) {
        if (page != Page.Running || current !== app || editingLinked || saving || waiting || automationAccessReview != null) return
        val original = requireNotNull(app.definition.linked)
        val spec = if (childId == null) original else original.detailSpec()
        val draft = input.toMap()
        dismissAutomationPreview()
        val epoch = automationEpoch
        access({
            val rule = spec.rule
            val price = rule?.let { store.previewLinkedRule(app, parentId, childId, before, draft) }
            val values = normalizeRecord(spec.childFields, if (rule == null) draft
                else draft + (rule.output to requireNotNull(price).proposed))
            val preview = if (spec.automation == null) null else store.previewAutomation(app, parentId, before, values)
            Triple(values, price, preview)
        }) { (values, price, preview) ->
            if (automationEpoch == epoch) {
                automationPreview = preview
                done(values, price, preview)
            }
        }
    }

    fun saveLinked(app: SavedApp, parentId: Long?, before: LinkedRow?, values: Record,
                   childId: Long? = null, automation: AutomationReview? = null, done: () -> Unit) {
        if (page != Page.Running || current !== app || editingLinked || saving || waiting) return
        if (parentId != null && childId == null && app.definition.linked?.automation != null) {
            if (automation == null || automation !== automationPreview || automation.app != app ||
                automation.parentId != parentId || automation.before != before || automation.input != values) return
        } else if (automation != null) return
        val draft = values.toMap()
        saveAndRefresh({
            if (automation != null) store.applyAutomation(automation)
            else if (childId == null) store.putLinked(app, parentId, before, draft)
            else store.putLinkedDetail(app, requireNotNull(parentId), childId, before, draft)
        }) { dismissAutomationPreview(); current = it; done() }
    }

    fun reviewReference(app: SavedApp, owner: Long, child: LinkedRow, target: LinkedRow?,
                        done: (LinkedReferenceReview) -> Unit) {
        if (page != Page.Running || current !== app || editingLinked || saving) return
        access({ store.reviewLinkedReference(app, owner, child, target) }, done)
    }

    fun saveReference(review: LinkedReferenceReview, done: () -> Unit) {
        if (page != Page.Running || current !== review.app || editingLinked || saving) return
        saveAndRefresh({ store.applyLinkedReference(review) }) { current = it; done() }
    }

    var chartReview by mutableStateOf<LinkedRevision?>(null)
        private set

    fun reviewChart(app: SavedApp, edit: LinkedEdit) {
        if (page != Page.Running || current !== app || editingLinked || saving || chartReview != null ||
            (edit !is LinkedEdit.Chart && edit !is LinkedEdit.MoveChart)) return
        val epoch = session
        access({ store.reviewLinkedEdit(app, edit) }) {
            if (session == epoch && current === app) chartReview = it
        }
    }

    fun dismissChartReview() {
        if (!saving) {
            chartReview = null
            error = null
        }
    }

    fun saveChart(review: LinkedRevision, done: () -> Unit) {
        if (page != Page.Running || current != review.before || editingLinked || saving || waiting ||
            chartReview !== review) return
        saveAndRefresh({ store.applyLinkedEdit(review) }, changedDesign = true) {
            chartReview = null
            current = it
            done()
        }
    }

    fun deleteLinked(app: SavedApp, parentId: Long?, before: LinkedRow, childId: Long? = null, done: () -> Unit) {
        if (page != Page.Running || current !== app || editingLinked) return
        saveAndRefresh({
            if (childId == null) store.removeLinked(app, parentId, before)
            else store.removeLinkedDetail(app, requireNotNull(parentId), childId, before)
        }) { current = it; done() }
    }

    fun create(text: String, mac: Boolean) {
        home()
        prompt = text
        page = Page.Prompt
        if (text.isNotBlank()) propose(mac)
    }

    fun datedInvoices() {
        if (questions.step != QuestionStep.Entry) return
        val template = questions.invoiceTemplate ?: return
        create("", false)
        custom = true
        prompt = template
        propose(false)
    }

    fun edit() {
        custom = current?.definition?.form != null
        prompt = ""
        page = Page.Prompt
        error = null
    }

    private fun previewEdit(design: SavedDesign, text: String) {
        val epoch = session
        access({
            val app = store.get(design.id)
            require(app.design() == design) { "The app changed. Ask again." }
            val change = if (design.definition.form == null) null else proposeEvolution(text, design.definition)
            val next = change?.design ?: localDefinition(text, design.definition)
            require(next != design.definition) { "This design already matches your request." }
            Triple(app, change, next)
        }) { (app, change, next) ->
            if (session == epoch) {
                open(app)
                edit()
                prompt = text
                evolution = change
                proposal = next
                page = Page.Preview
            }
        }
    }

    fun editDesignLine() {
        val design = proposal ?: return
        if (page != Page.Preview || current != null || design.form == null || saving || waiting) return
        back()
        custom = true
        prompt = formLine(design)
    }

    fun back() {
        if (saving) return
        if (editingLinked) return dismissLinkedReview(close = linkedReview == null)
        if (waiting) return cancelRequest()
        if (deleteReview != null) return cancelDeletion()
        error = null
        when (page) {
            Page.Preview -> page = if (restoring != null) Page.History else Page.Prompt
            Page.Prompt, Page.History -> if (current != null) page = Page.Running else home()
            else -> home()
        }
        proposal = null
        evolution = null
        restoring = null
    }

    fun cancelRequest() {
        val job = request ?: return
        request = null
        designingForm = false
        job.cancel()
        error = "Request cancelled"
    }

    fun propose(mac: Boolean) {
        if (saving || waiting || prompt.isBlank()) return
        val text = prompt
        val previous = current?.definition
        if (previous == null) linkedTool(text, phone.takeUnless { mac })?.let { showTool(it); return }
        evolution = null
        val booking = previous?.appointments != null || (previous == null && isBookingRequest(text))
        // This choice belongs to one request. Trying a form must not switch the
        // next built-in request, an edit, or an existing Mac connection to a model.
        val useForm = !booking && (custom || (previous == null && !mac && needsCustomDesign(text)))
        designingForm = useForm
        corrected = false
        adjustments = emptyList()
        error = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val model = phone
                val timeout = if (model != null) 60_000L else 30_000L
                val result = withTimeout(if (useForm) 2 * timeout else timeout) {
                    val draft = when {
                        booking && previous == null -> appointmentDefinition(text, business.read().hours)
                        booking -> localDefinition(text, previous)
                        previous?.form != null -> {
                            val change = proposeEvolution(text, previous)
                            evolution = change
                            change?.design ?: localDefinition(text, previous)
                        }
                        custom && '|' in text -> checkFormRequest("", text.trim())
                        useForm -> {
                            requireLocalForm(text)
                            require(model != null || mac) {
                                if (custom) "Choose a model or select a sample design below."
                                else "Choose a phone model above, or open Custom design for sample apps."
                            }
                            proposeCheckedForm(text) { message ->
                                corrected = message != text
                                if (model != null) LocalInference.form(context, model, message)
                                else macForm(message)
                            }.also { adjustments = it.changes }.design
                        }
                        // The counter/list grammar can only confirm the design we already
                        // parsed. Use it directly. A selected layout model still gets one turn.
                        model != null && previous == null -> localDefinition(text)
                        model != null -> phoneProposal(text, previous) {
                            LocalInference.design(context, model, text, previous)
                        }
                        mac -> macDefinition(text, previous)
                        else -> localDefinition(text, previous)
                    }
                    require(draft.form == null || useForm) { "Choose Custom design for this app." }
                    require(draft.appointments == null || booking) { "Describe a local appointment book." }
                    if (evolution == null) validateDefinition(draft, previous) else draft
                }
                ensureActive()
                require(previous != result) { "This design already matches your request." }
                proposal = result
                page = Page.Preview
            } catch (e: TimeoutCancellationException) {
                error = "Request timed out. Try On device."
            } catch (e: IOException) {
                error = if (mac) "Mac unavailable. Switch to On device to continue."
                    else "Cannot open the phone model. Import it again."
            } catch (_: OutOfMemoryError) {
                error = "Low memory. Switch to On device."
            } catch (e: IllegalArgumentException) {
                error = if (mac && !custom) "Invalid or incompatible design. Your data is unchanged."
                        else e.message ?: "Unsupported request."
            } finally {
                if (request == coroutineContext.job) {
                    request = null
                    designingForm = false
                    // Synchronize the debug UI probe without repeatedly starting UI Automator
                    // during inference. Never expose the request, draft or saved records.
                    if (BuildConfig.DEBUG && BuildConfig.QWEN_TRIAL && useForm && phone == PhoneModel.QWEN3) {
                        android.util.Log.i("AndromancerTrial", "Design finished revised=$corrected")
                    }
                }
            }
        }
        request = job
        job.start()
    }

    private fun <T> access(block: () -> T, done: (T) -> Unit) {
        if (saving || waiting) return
        saving = true
        error = null
        val original = current
        val from = page
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                if (result is SavedApp) {
                    val design = result.design()
                    apps = if (apps.any { it.id == design.id }) {
                        apps.map { if (it.id == design.id) design else it }
                    } else listOf(design) + apps
                } else if (result is RestoredCopies) {
                    apps = result.catalog
                } else if (result is DeletedApp) {
                    apps = apps.filterNot { it.id == result.id }
                    reminderEpoch++
                }
                if (page == from && current === original) done(result)
            } catch (e: IllegalArgumentException) {
                error = e.message ?: "Couldn't apply that change."
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                error = "Couldn't save changes. Check available storage."
            } finally {
                saving = false
            }
        }
    }

    fun history() {
        val app = current ?: return
        access({ store.history(app.id) }) {
            revisions = it
            page = Page.History
        }
    }

    fun reviewDeletion() {
        val app = current ?: return
        if (page != Page.Running || deleteReview != null || editingLinked) return
        val epoch = session
        access({ deletion.review(app) }) {
            if (epoch == session) deleteReview = it
        }
    }

    fun cancelDeletion() {
        deleteReview = null
    }

    fun confirmDeletion(review: DeleteReview) {
        if (deleteReview !== review || current !== review.app || page != Page.Running || saving) return
        deleteReview = null
        access({
            val removed = deletion.confirm(review)
            if (review.app.design().homeMetric() != null && !publishHome()) {
                removed.copy(issues = removed.issues + "the Home widget display. Remove the widget from Home")
            } else removed
        }) { removed ->
            home()
            reply = "App deleted\n" + if (removed.issues.isEmpty()) "Removed saved app #${removed.id} and its data."
                else "Couldn’t finish removing " + removed.issues.joinToString() + ". Check these separately."
        }
    }

    fun previewVersion(revision: Int) {
        val app = current ?: return
        access({ validateDefinition(store.version(app.id, revision), app.definition) }) {
            restoring = revision
            proposal = it
            page = Page.Preview
        }
    }

    /** Only the current, unsaved preview may authorize first-revision settings. */
    fun confirmCreation(reviewed: Definition, persist: AppStore.(Definition) -> SavedApp) {
        if (page != Page.Preview || current != null || proposal !== reviewed || restoring != null) return
        access({ store.persist(reviewed) }) { open(it) }
    }

    fun confirm() {
        val draft = proposal ?: return
        val app = current
        val revision = restoring
        val change = evolution
        if (app == null) {
            access({ store.create(draft) }) { open(it) }
            return
        }
        saveAndRefresh({
            when {
                revision != null -> store.restore(app.id, app.revision, revision)
                change != null -> store.evolve(app, change)
                else -> store.edit(app.id, app.revision, draft)
            }
        }, changedDesign = true) { open(it) }
    }

    suspend fun recordPage(app: SavedApp, after: PageCursor? = null, search: String = "",
        day: LocalDate? = null, filters: Record = emptyMap()) = withContext(Dispatchers.IO) {
        store.recordPage(app, after, search, day, filters)
    }

    fun refreshDate() {
        val now = currentBookMinute()
        today = now.toLocalDate()
        bookMinute = now
    }

    private fun currentBookMinute() = java.time.LocalDateTime.now(deviceClock).withSecond(0).withNano(0)

    internal fun dismissBookError() {
        if (current?.definition?.appointments != null && !saving) error = null
    }

    fun bookChange(app: SavedApp, change: BookChange, done: (Long) -> Unit) {
        if (page != Page.Running || current !== app || app.definition.appointments == null) return
        access({
            val (updated, row) = store.changeBook(app, change)
            Triple(updated, row, publishHome())
        }) { (updated, row, published) ->
            current = updated
            done(row)
            if (!published) error = "Saved. The Home widget may be out of date. Tap Refresh on the widget."
        }
    }

    suspend fun metricsOn(app: SavedApp, day: LocalDate) =
        withContext(Dispatchers.IO) { store.metricsOn(app, day) }

    suspend fun groupPage(app: SavedApp, offset: Int, day: LocalDate) =
        withContext(Dispatchers.IO) { store.groupPage(app, offset, lookAhead = true, today = day) }

    suspend fun recipients(app: SavedApp, search: String, offset: Int) =
        withContext(Dispatchers.IO) { store.recipients(app, search, offset, lookAhead = true) }

    suspend fun invoiceRows(app: SavedApp, customer: String) =
        withContext(Dispatchers.IO) { store.invoiceRows(app, customer) }

    fun formAction(action: String, args: Record, rowId: Long? = null, onSuccess: () -> Unit = {}) {
        val app = current ?: return
        if (page != Page.Running || app.definition.form == null) return
        val call = AppCall(app.id, app.revision, action, args.toMap())
        saveAndRefresh({ store.act(call, rowId, app.recordVersion) }) {
            current = it
            onSuccess()
        }
    }

    fun act(action: String, arguments: Map<String, String> = emptyMap(), onSuccess: () -> Unit = {}) {
        val app = current ?: return
        if (page != Page.Running) return
        val args = if (action == "append") mapOf("value" to item) else arguments
        saveAndRefresh({
            store.act(AppCall(app.id, app.revision, action, args), version = app.recordVersion)
        }) {
            current = it
            if (action == "append") item = ""
            onSuccess()
        }
    }
}
