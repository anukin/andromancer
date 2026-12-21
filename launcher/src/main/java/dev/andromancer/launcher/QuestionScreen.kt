package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun AskRecordsButton(enabled: Boolean, ask: () -> Unit) {
    Surface(onClick = ask, enabled = enabled, color = Mint.copy(.07f),
        shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Symbol.Totals, Mint)
            Column(Modifier.weight(1f)) {
                Text("Ask my apps", color = White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text("Manage appointments, check stock and totals", color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Glyph(Symbol.Arrow, Mint)
        }
    }
}

private fun String.caption() = replace('_', ' ').replaceFirstChar { it.uppercase() }

private val shortDate = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)
private val RecordQuery.formula get() = when (intent.measure) {
    QuestionMeasure.COUNT -> "Count entries"
    QuestionMeasure.EXPENSES -> "Total spending"
    QuestionMeasure.INVOICE -> "Invoiced amount"
    QuestionMeasure.SUM -> "Total " + metric.args.single().replace('_', ' ')
    QuestionMeasure.TOP_CUSTOMER -> "Top customer by billing"
    QuestionMeasure.MONTHLY_BILLING -> "Monthly billing"
    QuestionMeasure.UNPAID -> "Marked unpaid"
    QuestionMeasure.COMPARE_EXPENSES -> "Change in spending"
    QuestionMeasure.CYCLE_LENGTH -> "Average cycle length"
}
private val RecordQuery.appName get() = source.definition.title + " · #" + source.id
private val RecordQuery.periodText get() = dates?.let {
    val start = it.start.format(shortDate)
    if (it.start == it.endInclusive) start else "$start – " + it.endInclusive.format(shortDate)
} ?: "All saved entries"

@Composable
internal fun QuestionScreen(
    questions: RecordQuestions, datedInvoices: () -> Unit, suggestReminder: () -> Unit, hasAppointments: Boolean,
) {
    val step = questions.step ?: return
    BackHandler { if (step !is BookingStep.Saving) questions.cancel() }
    Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = questions::cancel, enabled = step !is BookingStep.Saving) { Text("‹  Home") }
            Spacer(Modifier.weight(1f))
            Row(Modifier.background(Mint.copy(.09f), CircleShape).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Glyph(Symbol.Totals, Mint, 16)
                Text(questions.model?.takeUnless { questions.localOnly }?.label ?: "On device", color = Mint, fontSize = 13.sp)
            }
        }
        key(step) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val title = when (step) {
                    QuestionStep.Entry -> "Ask my apps"
                    is QuestionStep.Planning -> "Checking your question"
                    is QuestionStep.Review -> if (step.selected == null) "Choose a source" else "Review access"
                    is QuestionStep.StockReview -> if (step.selected == null) "Choose an inventory" else "Review access"
                    is QuestionStep.CheckingStock -> "Checking stock…"
                    is QuestionStep.AppointmentReview -> if (step.selected == null) "Choose an appointment book" else "Review access"
                    is QuestionStep.CheckingAppointments -> "Checking appointments…"
                    is BookingStep -> step.title
                    is BookingResult -> "Change saved"
                    is QuestionStep.Reading -> "Calculating…"
                    is QuestionStep.Result -> "Your answer"
                }
                Text(title, color = White, fontSize = 29.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                if (step !is QuestionStep.Entry) Text(questions.text, color = Soft, fontSize = 17.sp, lineHeight = 24.sp)
                when (step) {
                    QuestionStep.Entry -> AskEntry(questions, datedInvoices, hasAppointments)
                    is QuestionStep.Planning -> {
                        Text(if (looksLikeBookingChange(questions.text))
                            "Checking the request on this device. No appointments have been read."
                            else "Checking the calculation and dates on this device. No entries have been read.",
                            color = Mint, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        OutlinedButton(onClick = questions::revise) { Text("Cancel request") }
                    }
                    is QuestionStep.Review -> Review(questions, step)
                    is QuestionStep.StockReview -> StockReview(questions, step)
                    is QuestionStep.AppointmentReview -> AppointmentAccess(step.options, step.selected,
                        { questions.select(step, it) }, { questions.select(step, null) },
                        { questions.allowOnce(step) }, questions::revise, questions::cancel)
                    is QuestionStep.Reading, is QuestionStep.CheckingStock, is QuestionStep.CheckingAppointments ->
                        Text("Reading one app on this device…", color = Soft)
                    is QuestionStep.AppointmentResult -> AppointmentResult(step.answer)
                    is BookingStep.Access -> BookingAccess(step.options, step.selected, step.request,
                        { questions.select(step, it) }, { questions.allowOnce(step) }, questions::revise, questions::cancel)
                    is BookingStep.Lookup -> Text("Reading one appointment book on this device…", color = Soft)
                    is BookingStep.Preview -> BookingPreview(step.review, step.selected,
                        { questions.select(step, it) }, { questions.confirm(step, it) }, questions::revise, questions::cancel)
                    is BookingStep.Saving -> Text("Applying the reviewed change on this device…", color = Mint)
                    is BookingResult -> BookingReceipt(step.receipt)
                    is QuestionStep.StockResult -> StockResult(step.answer)
                    is QuestionStep.Answer -> {
                        SourceCard(step.query, step.result)
                        if (step.query.intent.measure == QuestionMeasure.UNPAID) {
                            OutlinedButton(onClick = suggestReminder, modifier = Modifier.fillMaxWidth()) {
                                Text("Set a Monday follow-up")
                            }
                        }
                    }
                }
                if (step is QuestionStep.Result) AnswerActions(questions, step)
            }
        }
    }
}

@Composable
private fun AnswerActions(questions: RecordQuestions, step: QuestionStep.Result) {
    var followUp by remember(step) { mutableStateOf(step.followUp) }
    LaunchedEffect(step) {
        followUp?.let {
            delay(it.remaining.inWholeMilliseconds.coerceAtLeast(0) + 1)
            followUp = null
        }
    }
    val hint = when (followUp) {
        is BookingFollowUp -> "Try “Move it to next Thursday” or “Cancel it”. Each change needs your confirmation."
        is AppointmentFollowUp -> "Try “What about tomorrow?” to check another day with fresh approval."
        is StockOrder -> "You can draft an invoice for this quantity. You’ll review both apps before saving."
        is QuestionFollowUp -> "Try “What about last month?” to repeat this calculation with fresh approval."
        null -> null
    }
    if (hint != null) Text(hint, color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
    Button(onClick = { questions.askAnother(step) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(when {
            followUp is StockOrder -> "Prepare invoice"
            step is BookingResult -> "Another request"
            else -> "Ask another question"
        })
    }
    TextButton(onClick = questions::close) { Text("Done") }
}

@Composable
internal fun FollowUpHint(previous: QuestionContext, forget: () -> Unit) {
    val clear by rememberUpdatedState(forget)
    LaunchedEffect(previous) {
        delay(previous.remaining.inWholeMilliseconds.coerceAtLeast(0) + 1)
        clear()
    }
    val hint = when (previous) {
        is BookingFollowUp -> "Try “Move it to next Thursday” or “Cancel it”"
        is AppointmentFollowUp -> "Try “What about tomorrow?”"
        is QuestionFollowUp -> "Try “What about last month?”"
        is StockOrder -> if (previous.customer == null) "Name a customer. Try “Invoice Reed at 12.50 each and deduct from stock”."
            else "Try “Bill them at 12.50 each and deduct from stock”."
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).background(Panel, RoundedCornerShape(18.dp))
        .padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(previous.calculation + " · " + previous.source.label(), color = Mint, fontWeight = FontWeight.Medium)
            Text(hint, color = White, lineHeight = 20.sp, fontSize = 14.sp)
            Text(if (previous is BookingFollowUp) "Available for 5 minutes after saving"
                else "Available for 5 minutes after the answer", color = Soft, fontSize = 12.sp)
        }
        TextButton(onClick = forget) { Text("Clear") }
    }
}

@Composable

private fun AskEntry(questions: RecordQuestions, datedInvoices: () -> Unit, hasAppointments: Boolean) {
    val focus = LocalFocusManager.current
    val submit = { focus.clearFocus(); questions.propose() }
    val previous = questions.previous
    if (previous == null) {
        Text(when {
            looksLikeBookingChange(questions.text) ->
                "Booking changes use local rules. Review the details before you save."
            hasAppointments && questions.text.isBlank() ->
                "Ask a question or manage an appointment. You approve each lookup and confirm any change."
            questions.model == null || questions.localOnly ->
                "Use built-in rules to check one saved app. Review each read before it runs."
            else -> "Only your question goes to the local model. You choose the app and approve each read."
        },
            color = Soft, lineHeight = 22.sp)
    } else FollowUpHint(previous, questions::forgetPrevious)
    OutlinedTextField(questions.text, questions::edit,
        label = { Text(if (previous is BookingFollowUp) "Your request" else "Your question") },
        minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() }))
    questions.issue?.let { issue ->
        Text(issue, color = Color(0xffffd4ad), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    Button(onClick = submit, enabled = questions.text.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Review request") }
    if (questions.needsInvoice) {
        OutlinedButton(onClick = datedInvoices, modifier = Modifier.fillMaxWidth()) {
            Text(if (questions.invoiceTemplate == PAYMENT_INVOICE) "Preview invoice status app" else "Preview dated invoice app")
        }
    } else if (questions.issue != null && questions.model != null && !questions.localOnly) {
        OutlinedButton(onClick = questions::useRules) { Text("Use built-in rules") }
    }
    Text(if (hasAppointments) "Try a request" else "Try a question", fontWeight = FontWeight.Medium, color = Mint)
    for (example in listOfNotNull(if (previous is QuestionFollowUp) "What about this month?" else null,
        if (previous is BookingFollowUp) "Move it to next Thursday" else null,
        if (previous is BookingFollowUp) "Change its fee to 35.50" else null,
        if (previous is BookingFollowUp) "Cancel it" else null,
        if (previous is AppointmentFollowUp) "What about tomorrow?" else null,
        if (hasAppointments) "How many appointments do I have tomorrow?" else null,
        if (hasAppointments) "Book a haircut for Sarah tomorrow at 3 pm" else null,
        "How much did I invoice last month?", "How many entries this week?",
        "Do we have enough stock for 3 Prints?",
        if (hasAppointments) "When is my next appointment?" else null,
        if (hasAppointments) "Move Sarah’s appointment to Thursday" else null,
        if (hasAppointments) "Is 3 pm free tomorrow?" else null,
        if (hasAppointments) "What are today’s appointment fees?" else null,
        "Show monthly revenue as a chart", "Compare this month’s expenses with last month",
        "Which customer generated the most revenue?", "Which invoices remain unpaid?",
        "What is my average cycle length over the last six months?",
        "How much did I spend today?", "What is the total amount this year?")) {
        OutlinedButton(onClick = { questions.edit(example) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(example) }
    }
}

@Composable
private fun Review(questions: RecordQuestions, review: QuestionStep.Review) {
    val query = review.selected
    if (review.options.missingDates) Text("Apps without a matching date field are excluded.", color = Soft)
    if (query == null) {
        Text("Choose one saved app and calculation.", color = Mint)
        for (option in review.options.choices) {
            Surface(onClick = { questions.select(review, option) }, shape = RoundedCornerShape(18.dp),
                color = Panel, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(option.appName, color = White, fontWeight = FontWeight.SemiBold)
                        Text(option.formula + (option.dateField?.let { " · " + it.caption() } ?: ""), color = Soft)
                    }
                    Glyph(Symbol.Arrow, Mint)
                }
            }
        }
    } else {
        SourceCard(query)
        if (review.options.choices.size > 1) {
            TextButton(onClick = { questions.chooseAgain(review) }) { Text("Change source") }
        }
        Text("Allow one local calculation. Results stay on this screen. This won’t save a permission or change any records.",
            color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        Button(onClick = { questions.allowOnce(review) }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Text("Allow once")
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = questions::revise) { Text("Edit question") }
        TextButton(onClick = questions::cancel) { Text("Cancel") }
    }
}

@Composable
private fun StockReview(questions: RecordQuestions, step: QuestionStep.StockReview) {
    val query = step.selected
    if (query == null) {
        Text("Choose one app to check. No products have been read.", color = Soft)
        for (option in step.options) {
            OutlinedButton(onClick = { questions.select(step, option) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(option.source.label() + " · Version " + option.source.revision)
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Check stock", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Detail("Source", query.source.label() + " · Version " + query.source.revision)
            Detail("Product", query.question.product)
            query.question.quantity?.let { Detail("Requested units", it.toString()) }
        }
        if (step.options.size > 1) {
            TextButton(onClick = { questions.select(step, null) }) { Text("Change source") }
        }
        Text("Read the matching product name and available units once on this device. Stock stays unchanged.",
            color = Soft, lineHeight = 22.sp)
        Button(onClick = { questions.allowOnce(step) }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Text("Allow once")
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = questions::revise) { Text("Edit question") }
        TextButton(onClick = questions::cancel) { Text("Cancel") }
    }
}

@Composable
private fun StockResult(answer: StockAnswer) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Stock check", color = Soft, fontWeight = FontWeight.Medium)
        Text(answer.message, color = Mint, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HorizontalDivider(color = Hairline)
        Detail("Source", answer.query.source.label() + " · Version " + answer.query.source.revision)
        Text("No stock was reserved or deducted.", color = Soft, lineHeight = 22.sp)
    }
}

@Composable

private fun SourceCard(query: RecordQuery, result: Aggregate? = null) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(query.formula, color = if (result == null) Mint else Soft, fontWeight = FontWeight.Medium, fontSize = 18.sp)
        if (result != null) {
            val value = result.headline(query.intent.measure)
            val size = when {
                value.length > 12 -> 25.sp
                value.length > 8 -> 34.sp
                else -> 46.sp
            }
            Text(value, color = Mint, fontSize = size, lineHeight = size * 1.2f, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (query.intent.measure != QuestionMeasure.COUNT && result.entries > 0) {
                Text(result.entryLabel(query.intent.measure), color = Soft)
            }
            if (result.items.isNotEmpty()) ReportRows(query.intent.measure, result.items)
            HorizontalDivider(color = Hairline)
        }
        Detail("Source", query.appName + " · Version " + query.source.revision)
        val field = query.dateField?.let { " · " + it.caption() } ?: ""
        Detail(query.intent.period.label + field, query.periodText)
        query.intent.category?.let { Detail("Category", it) }
        when (query.metric.op) {
            "product" -> Detail("Sum of line totals", query.metric.args.joinToString(" × ") { it.caption() })
            "sum" -> Detail("Field to add", query.metric.args.single().caption())
        }
        ReportScope(query)
        if (query.intent.measure.billing) {
            Text("This shows gross billing. Payments received and profit can differ.", color = Soft, fontSize = 14.sp,
                lineHeight = 20.sp)
        }
    }
}

@Composable
internal fun Detail(label: String, body: String) {
    Column {
        Text(label, color = Soft, fontSize = 13.sp)
        Text(body, color = White, fontSize = 17.sp, lineHeight = 23.sp)
    }
}
