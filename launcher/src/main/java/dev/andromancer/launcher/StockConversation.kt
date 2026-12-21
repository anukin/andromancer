package dev.andromancer.launcher

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeMark

private const val STOCK_HINT = "Ask about one product. Try “Do we have enough stock for 3 Prints in Paper Stock?”"
private const val BILL_HINT = "Name one customer and give a unit price, not a total. " +
    "Try “Invoice Reed at 12.50 each and deduct from stock”."
internal const val CHECK_AGAIN = "Check stock again for the requested quantity."

internal data class StockQuestion(
    val product: String, val quantity: Int?, val customer: String? = null, val target: String? = null,
) {
    /** Choosing a source must never depend on which inventory happens to contain this product. */
    fun queries(designs: List<SavedDesign>): List<StockQuery> = designs.filter {
        (target == null || it.definition.title.equals(target, true)) && it.definition.stockKey() != null
    }.map { StockQuery(it, this) }.also { require(it.isNotEmpty()) { STOCK_KEY_HINT } }
}

internal data class StockQuery(val source: SavedDesign, val question: StockQuestion)

internal class StockPermit(private val query: StockQuery) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    fun consume(): StockQuery {
        require(available.compareAndSet(true, false)) { "This approval has expired. Ask again." }
        return query
    }
}

/** Only read the unique product key and adjustable whole units, even if the form has a price or notes. */
internal fun SQLiteDatabase.readStock(query: StockQuery, actual: SavedDesign): StockAnswer {
    val question = query.question
    require(query.source == actual && query == question.queries(listOf(actual)).single()) { CHECK_AGAIN }
    val design = actual.definition
    val key = requireNotNull(design.stockKey())
    val columns = RecordColumns(design.fields)
    val name = columns.column(key.name, key.type)
    val units = columns.column(requireNotNull(design.form?.adjust), ArgumentType.DECIMAL)
    val product = key.normalize(question.product).lowercase()
    val sql = "SELECT $name, $units FROM record_rows WHERE app_id = ? AND ${columns.folded(key.name)} = ? LIMIT 2"
    return rawQuery(sql, arrayOf(actual.id.toString(), product)).use { rows ->
        require(rows.count == 1 && rows.moveToFirst() && !rows.isNull(0) && rows.getString(0).lowercase() == product) {
            "No single matching product. Check the exact item name and app."
        }
        require(rows.getType(1) == Cursor.FIELD_TYPE_INTEGER) { "Invalid stock amount." }
        val amount = rows.getLong(1)
        require(amount in 0L..99_999_999_900L && amount % 100 == 0L) { "Invalid stock amount." }
        StockAnswer(query, rows.getString(0), (amount / 100).toInt(), recordVersion(actual.id))
    }
}

internal data class StockAnswer(val query: StockQuery, val product: String, val available: Int, val version: Long) {
    private val requested = query.question.quantity
    val canInvoice get() = requested != null && requested in 1..available
    val message: String get() = when {
        requested == null -> "$product · $available in stock."
        canInvoice -> "Yes. $product · $available in stock. ${available - requested} would remain after $requested."
        else -> "No. $product · $available in stock. Short by ${requested - available}."
    }
}

/** Keep the requested order and inventory identity. The balance stays on the answer screen. */
internal class StockOrder private constructor(
    source: SavedDesign, val version: Long, val product: String, val quantity: Int, val customer: String?,
    answeredAt: TimeMark,
) : QuestionContext(source, answeredAt) {
    override val calculation get() = "Stock check"

    companion object {
        fun fromAnswer(answer: StockAnswer, answeredAt: TimeMark): StockOrder? {
            if (!answer.canInvoice) return null
            val request = answer.query.question
            return StockOrder(answer.query.source, answer.version, answer.product, requireNotNull(request.quantity),
                request.customer, answeredAt)
        }
    }

    fun validate(stock: SavedDesign?, request: EntryRequest) {
        require(isCurrent && source == stock && request is EntryRequest.Invoice && request.job == product &&
            request.quantity == quantity.toString() && (customer == null || customer == request.customer)) { CHECK_AGAIN }
    }

    fun plans(request: EntryRequest.Invoice, designs: List<SavedDesign>, preferred: InvoiceTarget? = null): List<EntryPlan> {
        validate(source, request)
        require(source in designs) { CHECK_AGAIN }
        val invoices = if (request.target == null) designs.withPreferredInvoice(preferred) else designs
        return entryPlans(request, invoices).map { it.copy(stock = source, order = this) }
    }
}

private val small = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen " +
    "fifteen sixteen seventeen eighteen nineteen").split(" ")
private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
private val numbers = buildMap {
    small.forEachIndexed { i, word -> put(word, i) }
    tens.forEachIndexed { i, word ->
        val n = 20 + i * 10
        put(word, n)
        for (j in 1..9) put("$word ${small[j]}", n + j)
    }
}

private fun whole(text: String): Int? {
    if (Regex("""0|[1-9][0-9]{0,8}""").matches(text)) return text.toInt()
    val words = text.lowercase().replace('-', ' ')
    val parts = words.split(" hundred", limit = 2)
    if (parts.size == 1) return numbers[words]
    val hundreds = numbers[parts.first()]?.takeIf { it in 1..9 } ?: return null
    val tail = parts.last()
    if (tail.isEmpty()) return hundreds * 100
    if (!tail.startsWith(' ')) return null
    val rest = numbers[tail.drop(1).removePrefix("and ")]?.takeIf { it > 0 } ?: return null
    return hundreds * 100 + rest
}

private val blocked = Regex(
    """\b(?:and|or|nor|then|also|if|unless|except|instead|without|not|never|no|\p{L}+n['’]t|""" +
        """sell|receive|deduct|delete|remove|update|add|send|bill|charge|transfer|pay|cancel)\b""",
    RegexOption.IGNORE_CASE,
)
private val label = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N} '’-]{0,119}""")
private val reserved = Regex(
    """\b(?:for|at|in|on|to|each|per|every|all|both|everyone|invoice|it|them|him|her|customer|client)\b""",
    RegexOption.IGNORE_CASE,
)

private fun String.checkedName(hint: String) = also {
    require(label.matches(it) && it == it.trim() && !blocked.containsMatchIn(it) && !reserved.containsMatchIn(it)) { hint }
}

private val anonymous = setOf("a customer", "the customer", "a client", "the client", "someone", "somebody")

private fun String.customerName(): String {
    val words = lowercase().split(' ')
    require(lowercase() !in anonymous && words.none { word ->
        whole(word) != null || word.any { it.isDigit() } ||
            word in setOf("i", "me", "they", "he", "she", "we", "us", "you", "someone", "somebody",
                "dollars", "dollar", "cent", "cents", "total", "price", "hundred", "thousand")
    }) { BILL_HINT }
    return checkedName(BILL_HINT)
}

private fun String.checkedTitle(hint: String) = also {
    require(Regex("""[A-Za-z][A-Za-z0-9 '-]{0,47}""").matches(it) && it == it.trim() &&
        !blocked.containsMatchIn(it) && !it.contains(" in ", true)) { hint }
}

private val enough = """(?:do (?:we|i|you) have|is there) enough (?:stock|inventory)"""
private val appSuffix = """(?: in (.+))?"""
private val haveStock = Regex("""do (?:we|i|you) have (.+?) in stock$appSuffix""", RegexOption.IGNORE_CASE)
private val direct = Regex("""$enough for (.+?)$appSuffix""", RegexOption.IGNORE_CASE)
private val customerOrder = Regex("""(.+?) (?:wants|needs) (.+?)[.,]? $enough$appSuffix""", RegexOption.IGNORE_CASE)
private val countStock = Regex(
    """how many (.+?) (?:do (?:we|i|you) have|are there|are) (?:in stock|on hand)$appSuffix""", RegexOption.IGNORE_CASE,
)
private val stockQuestion = Regex("""\b$enough\b|\b(?:how many|do (?:we|i|you) have)\b.*\b(?:in stock|on hand)\b""",
    RegexOption.IGNORE_CASE)
private val pleaseStock = Regex("""^please,? +""", RegexOption.IGNORE_CASE)

internal fun looksLikeStockQuestion(input: String): Boolean {
    val normalized = input.trim().replace(Regex(" +"), " ")
    if (!stockQuestion.containsMatchIn(normalized) || creationRequest.containsMatchIn(normalized) ||
        isEntryCorrection(normalized)) return false
    // The question can itself be the value of a named list item or form field.
    return !isLiteralEntry(normalized)
}

internal fun parseStockQuestion(input: String): StockQuestion? {
    val normalized = input.trim().replace(Regex(" +"), " ")
    if (!looksLikeStockQuestion(input)) return null
    require(input.length <= 512 && input.trim().isDisplayText(512)) { STOCK_HINT }
    val text = normalized.trimEnd('?', '.').replaceFirst(pleaseStock, "")
    countStock.matchEntire(text)?.let {
        val target = it.groups[2]?.value?.checkedTitle(STOCK_HINT)
        return StockQuestion(it.groupValues[1].checkedName(STOCK_HINT), null, target = target)
    }
    val order = customerOrder.matchEntire(text)
    val customer = order?.groupValues?.get(1)?.takeUnless { it.lowercase() in anonymous }?.customerName()
    val match = requireNotNull(order ?: direct.matchEntire(text) ?: haveStock.matchEntire(text)) { STOCK_HINT }
    val target = match.groups[match.groups.size - 1]?.value?.checkedTitle(STOCK_HINT)
    val items = match.groupValues[if (order == null) 1 else 2]
    val words = items.split(' ')
    // Longest valid quantity first. Reject an extra number instead of treating it as part of the product.
    for (n in minOf(words.size - 1, 5) downTo 1) {
        val quantity = whole(words.take(n).joinToString(" ")) ?: continue
        val next = words[n].lowercase()
        require(quantity > 0 && whole(next) == null &&
            next !in setOf("hundred", "thousand", "million", "point", "dozen", "half")) { STOCK_HINT }
        return StockQuestion(words.drop(n).joinToString(" ").checkedName(STOCK_HINT), quantity, customer, target)
    }
    throw IllegalArgumentException(STOCK_HINT)
}

private val dollars = Regex("""(.+?) dollars?(?: (?:and )?(.+) cents?)?""")
private val cents = Regex("""(.+) cents?""")
private val numeric = Regex("""[$]?((?:0|[1-9][0-9]{0,8})(?:\.[0-9]{1,2})?)(?: dollars?)?""")

private fun price(text: String): String {
    val value = text.lowercase()
    fun number(s: String) = requireNotNull(whole(s)) { BILL_HINT }
    fun withCents(d: Int, c: Int): String {
        require(c in 0..99) { BILL_HINT }
        return "$d.${c.toString().padStart(2, '0')}"
    }
    val decimal = numeric.matchEntire(value)?.groupValues?.get(1)
        ?: dollars.matchEntire(value)?.let {
            withCents(number(it.groupValues[1]), it.groups[2]?.value?.let(::number) ?: 0)
        }
        ?: cents.matchEntire(value)?.let { withCents(0, number(it.groupValues[1])) }
        ?: if (" point " in value) {
            val digits = value.substringAfter(" point ").split(' ')
            val fraction = if (digits.size == 2 && digits.all { it == "oh" || it in small.take(10) }) {
                digits.joinToString("") { if (it == "oh") "0" else number(it).toString() }
            } else number(digits.joinToString(" ")).toString()
            "${number(value.substringBefore(" point "))}.$fraction"
        } else number(value).toString()
    return RecordField("price", ArgumentType.DECIMAL).normalize(decimal).also { require(it != "0.00") { BILL_HINT } }
}

private val billStart = Regex("""^(?:invoice|bill)\b""", RegexOption.IGNORE_CASE)
private val billLine = Regex(
    """(?:invoice|bill) (.+?) (?:each|per unit|per item)""" +
        """(?: on (\S+))?(?: in (.+?))?,? and deduct (?:it |them )?(?:from (?:the )?|the )?stock""",
    RegexOption.IGNORE_CASE,
)

private val contextualBill = Regex(
    """^(?:bill +|invoice +(?:them\b|.+?\b(?:each|per unit|per item|deduct|stock)\b))""", RegexOption.IGNORE_CASE,
)

internal fun looksLikeStockInvoice(input: String): Boolean {
    if (!contextualBill.containsMatchIn(input.trim().replaceFirst(pleaseStock, ""))) return false
    // A complete invoice can contain "per unit" or "stock" in its job or app name.
    return try { parseEntryOrder(input) == null } catch (_: IllegalArgumentException) { true }
}

internal fun parseStockInvoice(input: String, order: StockOrder?, today: LocalDate): EntryRequest.Invoice? {
    val raw = input.trim().replaceFirst(pleaseStock, "")
    if (!billStart.containsMatchIn(raw)) return null
    require(order != null && order.isCurrent) { CHECK_AGAIN }
    require(input.length <= 512 && raw.isDisplayText(512)) { BILL_HINT }
    val line = requireNotNull(billLine.matchEntire(raw.removeSuffix(".").replace(Regex(" +"), " "))) { BILL_HINT }
    val (details, date, target) = line.destructured
    // Without a separator only a single-word name or pronoun is unambiguous.
    val parts = details.split(Regex(" (?:at|for) ", RegexOption.IGNORE_CASE))
    require(parts.size <= 2) { BILL_HINT }
    val name = if (parts.size == 2) parts.first() else details.substringBefore(' ')
    val amount = if (parts.size == 2) parts.last() else details.substringAfter(' ', "")
    val known = order.customer
    val customer = if (name.equals("them", true)) requireNotNull(known) { BILL_HINT } else name.customerName()
    require(known == null || customer == known) { "Use the same customer or check stock again." }
    val day = if (date.isEmpty() || date.equals("today", true)) today.toString() else date
    RecordField("date", ArgumentType.DATE).normalize(day)
    return EntryRequest.Invoice(customer, order.product, order.quantity.toString(),
        price(amount), day, target.takeIf { it.isNotEmpty() }?.checkedTitle(BILL_HINT))
}
