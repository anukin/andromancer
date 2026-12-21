package dev.andromancer.launcher

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import java.time.LocalDate

private val checkoutStart = Regex("""(?i)^(?:please,? +)?check ?out\b""")
private val checkoutName = Regex("""[\p{L}][\p{M}\p{L}.'’-]*(?: [\p{L}][\p{M}\p{L}.'’-]*){0,5}""")
private val reservedTerms = Regex(
    """(?i)\b(?:and|then|all|or|also|if|unless|email|call|charge|send|notify|text|share|pay|book|cancel|delete|today|tomorrow|it|her|him|them|everyone)\b""",
)

internal fun checkoutCommand(input: String): LocalTool? {
    val text = input.trim()
    val rest = checkoutStart.find(text)?.let { text.drop(it.value.length).trim().trimEnd('.', '!', '?') } ?: return null
    val parts = rest.split(Regex("(?i) in "))
    val name = parts.first()
    val title = parts.getOrNull(1)
    if (parts.size > 2 || !name.isDisplayText(80) || !checkoutName.matches(name) ||
        title != null && !title.isDisplayText(48) || reservedTerms.containsMatchIn(rest)) {
        return LocalNotice("Check out one visit", "Try “Check out Nora Vale in Willow Studio”. Pick one appointment and review its invoice.")
    }
    return CheckoutTool(name, title)
}

internal class CheckoutTool(private val name: String, private val title: String?) : LocalTool {
    companion object {
        fun fromBook(book: SavedApp, visit: Visit): CheckoutTool {
            require(visit.status == VisitStatus.BOOKED)
            return CheckoutTool(visit.person.name, book.definition.title).apply {
                source = book
                chosen = visit.copy(person = visit.person.copy(note = ""))
            }
        }
    }

    private var source by mutableStateOf<SavedApp?>(null)
    private var matches by mutableStateOf(emptyList<Visit>())
    private var chosen by mutableStateOf<Visit?>(null)
    var draft by mutableStateOf<VisitCheckout?>(null)
        private set
    private var receipt by mutableStateOf<String?>(null)
    private var pricingSettings by mutableStateOf<CheckoutPricingSettings?>(null)
    private var pricingReview by mutableStateOf<CheckoutPricingReview?>(null)

    override fun dispose() {
        draft?.revoke()
        draft = null
        pricingSettings = null
        pricingReview = null
    }

    fun lookup(work: Workspace, book: SavedDesign) {
        if (source != null || book !in books(work)) return
        work.toolAccess(this, { work.store.checkoutMatches(book, name) }) { (app, visits) ->
            source = app
            matches = visits
            chosen = visits.singleOrNull()
        }
    }

    fun review(work: Workspace, invoice: SavedDesign, next: LocalDate?) {
        val book = source ?: return
        val visit = chosen ?: return
        if (draft != null || receipt != null || pricingSettings != null || invoice !in destinations(work)) return
        work.toolAccess(this, {
            work.store.reviewCheckout(book, visit.id, invoice, next).also { require(it.visit == visit) { BOOK_CHANGED } }
        }) { draft = it }
    }

    private fun openPricing(work: Workspace) {
        val book = source ?: return
        if (chosen == null || draft != null || receipt != null || pricingSettings != null) return
        work.toolAccess(this, { work.store.checkoutPricing(book.design()) }) { pricingSettings = it }
    }

    private fun reviewPricing(work: Workspace, policy: CheckoutPricingPolicy?) {
        val book = source ?: return
        val settings = pricingSettings ?: return
        if (pricingReview != null) return
        work.toolAccess(this, { work.store.reviewCheckoutPricing(book.design(), settings, policy) }) { pricingReview = it }
    }

    private fun backPricing() {
        if (pricingReview != null) pricingReview = null else pricingSettings = null
    }

    private fun savePricing(work: Workspace) {
        val review = pricingReview ?: return
        work.toolAccess(this, { review.save(work.store) }) {
            pricingReview = null
            pricingSettings = null
        }
    }

    fun saving() { draft = null }

    fun saved(updated: SavedApp, checkout: VisitCheckout, published: Boolean) {
        source = updated
        receipt = buildString {
            append("Added ").append(checkout.visit.fee).append(" to completed fees and saved one line in ")
            append(checkout.invoice.label()).append(".")
            if (checkout.pricing.settings.policy != null) {
                append("\nNet invoice amount was ").append(bookMoney(checkout.pricing.netCents)).append(".")
            }
            checkout.followUp?.let { append("\nFollow-up booked for ").append(it.bookLabel()).append(" at ")
                .append(bookingTime(checkout.visit.start)).append(" with an in-app reminder.") }
            if (!published) append("\nSaved. The Home widget may need a refresh.")
        }
    }

    private fun books(work: Workspace): List<SavedDesign> {
        val books = work.apps.filter { it.definition.appointments != null }
        if (title != null) return books.filter { it.definition.title.equals(title, true) }
        val preferred = try { work.business.read().book } catch (_: IllegalStateException) { return emptyList() }
        return if (preferred == null) books else books.filter(preferred::matches)
    }
    private fun destinations(work: Workspace) = work.apps.filter { it.acceptsVisitInvoice() }

    @Composable override fun Screen(work: Workspace) {
        val book = source
        val visit = chosen
        val message = receipt
        val settings = pricingSettings
        val editor: (@Composable () -> Unit)? = if (settings == null) null else ({
            CheckoutPricingEditor(settings, pricingReview, work.saving, { reviewPricing(work, it) }, { savePricing(work) })
        })
        val close = { work.showTool(null) }
        when {
            message != null -> ToolPage("Checkout saved", work) {
                ToolCard { Text(message, color = White) }
                Text("No payment was collected.", color = Soft)
                ToolButton("Done", primary = true, click = close)
            }
            book == null -> ToolPage("Find a booked visit", work) {
                Text("Allow one lookup for “$name”. Choose a book to see matching visits. Private notes stay out of checkout.", color = Soft)
                val choices = books(work)
                if (choices.isEmpty()) Text("Check the book title or your preferred book under Tools. Create an appointment book first if needed.", color = Soft)
                choices.forEach { option ->
                    ToolButton("Allow once · " + option.label(), !work.saving) { lookup(work, option) }
                }
            }
            visit == null -> ToolPage("Choose a booked visit", work) {
                Text(book.design().label(), color = Mint)
                matches.forEach { item ->
                    ToolButton(item.person.label + " · Visit #" + item.id + "\n" + item.day.bookLabel() +
                        " · " + item.range + "\n" + item.service + " · " + item.fee) { chosen = item }
                }
            }
            else -> VisitCheckoutScreen(book, visit, destinations(work), work.today, draft, work.saving, work.error,
                { invoice, date -> review(work, invoice, date) }, { dispose() }, { work.saveCheckout(this, it) }, close,
                { openPricing(work) }, { backPricing() }, editor)
        }
    }
}
