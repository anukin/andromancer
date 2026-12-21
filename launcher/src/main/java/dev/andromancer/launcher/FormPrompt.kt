package dev.andromancer.launcher

// The offline comparison reads these same two constants. Never include stored rows.
internal const val FORM_INSTRUCTIONS = """Design one private Android app. Output ONLY a compact design using this exact syntax:
Title|log|field:type,field:type|metric metric|rule rule
Use compact instead of log for dense lists or calendar for a month view with a date field. Up to six fields, lowercase names. Types: text,date,decimal,whole. All forms support add, edit, delete, search and local storage. Dates have a Today button. Use - for no metrics or rules.
Metrics: count() sum(amount) product(quantity,price) for sum of line values, remaining(budget,amount) for last budget minus spending, forecast(date) for next date by average interval, meanDays(date), streak(date), payment(principal,rate,months) and interest(principal,rate,months) for amortization at annual percentage rate.
Rules: unique(field) or unique(field,date) for duplicate checks, group(field) for subtotals or streaks, adjust(whole_field) for receive and sell, positive(field), pdf(customer) for a PDF of line items. Use your actual field names in every function. Never invent operations.
Other formats: Title|timer|1500,300 for repeating work and break in seconds with editable durations. Title|keypad for arithmetic calculator. Return unsupported if impossible.
Examples:
Mileage Book|log|trip:text,km:decimal|sum(km)|positive(km)
Visitor Book|compact|guest:text,day:date|count()|group(guest) unique(guest,day)
Maintenance|log|service:date|forecast(service) meanDays(service)|unique(service)"""

internal const val FORM_GRAMMAR = """root ::= "unsupported" | title "|" ( "keypad" | "timer|" seconds "," seconds | form )
title ::= [A-Za-z] [A-Za-z0-9 '-]{0,47}
seconds ::= [1-9] [0-9]{0,4}
form ::= ("log" | "compact" | "calendar") "|" field ("," field){0,5} "|" ("-" | metric (" " metric){0,3}) "|" ("-" | rule (" " rule){0,5})
field ::= name ":" ("text" | "date" | "decimal" | "whole")
name ::= [a-z] [a-z0-9_]{0,23}
one ::= "(" name ")"
two ::= "(" name "," name ")"
three ::= "(" name "," name "," name ")"
metric ::= "count()" | ("sum" | "forecast" | "meanDays" | "streak") one | ("product" | "remaining") two | ("payment" | "interest") three
rule ::= "unique(" name ("," name)? ")" | ("group" | "adjust" | "positive" | "pdf") one"""

internal fun formMessage(request: String, issue: String? = null): String {
    require(request.isNotBlank() && request.length <= 512 && "<|" !in request && "|>" !in request) {
        "Enter a short plain text request."
    }
    requireLocalForm(request)
    return request + if (issue == null) "" else "\nRewrite once. Validation failed. $issue"
}

// Keep the Android CPU prompt small. The full Mac comparison above stays reproducible.
internal const val PHONE_FORM_INSTRUCTIONS = """Design one offline app. Return only Name|log|fields|metrics|rules using actual field names. Use - for none. Examples:
Mileage|log|trip:text,km:decimal|sum(km)|positive(km)
Maintenance|log|service:date|forecast(service) meanDays(service)|unique(service)
Also compact or calendar. Other metrics: count(), product(qty,price), remaining(budget,cost), streak(day), payment and interest(principal,rate,months). Rules: group(name), adjust(qty) for whole stock, pdf(customer). Alternatives: Focus|timer|1500,300 or Calculator|keypad or unsupported."""

// Scope the model's reference material only. The same grammar, parser, action
// checks and preview still apply. Never infer a design from these keywords.
internal const val RECURRING_DATE_INSTRUCTIONS = """Design one private Android app for recurring events. Output ONLY one compact line:
Title|log|field:type,field:type|metric metric|rule
Use the fewest fields possible. Lowercase names. Types: date,text,whole,decimal. Use actual field names. Dates support a Today button, editing, history and storage.
Use forecast(date) for next date by average interval. meanDays(date) shows the interval. unique(date) prevents duplicates. Leave unused sections as -.
Example:
Maintenance|log|service:date|forecast(service) meanDays(service)|unique(service)"""

// These are operation references, not draft designs. The model still chooses the
// title, inputs, calculations and rules. Use the full reference for mixed requests.
internal const val INVOICE_INSTRUCTIONS = """Design an offline invoicing app. Each line needs recipient text, item description text, quantity (whole or decimal) and decimal price. Store only inputs. product calculates all amounts, group gives subtotals, pdf saves one customer's bill privately and displays the filename.
Use your own title and field names. Output ONLY one line like this:
Consulting|log|client:text,service:text,hours:decimal,rate:decimal|product(hours,rate)|group(client) pdf(client)"""

internal const val PAYMENT_INSTRUCTIONS = """Design a private Android log. Include only the requested inputs. Use text for names and identifiers, decimal for money and date for dates. sum totals an amount. group shows subtotals. positive rejects zero. Use unique only if the request forbids duplicates, on the field or pair specified.
Choose your own title and field names. Output ONLY one line like these examples:
Toll Book|log|route:text,day:date,toll:decimal|sum(toll)|group(route) positive(toll)
Tickets|log|venue:text,code:text,price:decimal|sum(price)|unique(venue,code)"""

internal const val RECORD_INSTRUCTIONS = """Design one private Android app. Output ONLY one line like these examples:
Mileage|log|trip:text,km:decimal|sum(km)|group(trip) positive(km)
Visitors|calendar|guest:text,day:date|count()|unique(guest,day)
Supplies|log|sku:text,qty:whole,cost:decimal|product(qty,cost)|unique(sku) adjust(qty)
Choose your own title and fields. Use actual field names in functions. Use - for none. Use calendar only for a month view. group shows subtotals, unique requires distinct keys or pairs, product totals line values, adjust receives and sells whole units. Allow repeats unless explicitly forbidden."""

internal const val CALENDAR_INSTRUCTIONS = """Create a private calendar. Use a short descriptive title based on the request. Each event needs text describing it and one date. Add other fields only when requested. Allow multiple events per day unless explicitly limited. Output only one line, replacing the title and field names as needed:
Event Title|calendar|event:text,day:date|count()|-"""

internal const val INTERVAL_INSTRUCTIONS = """Design one repeating interval timer. Output ONLY a line like this example:
Study Break|timer|1500,300
Choose a relevant title. Convert the first activity and break to integer seconds. Start, pause, resume, reset and duration controls are built in."""

internal fun phoneCatalogInstructions(message: String): String {
    // A rejected draft may mention unrelated operations. Route on the request only.
    val request = message.substringBefore("\nPrevious design: ").substringBefore("\nRewrite once.")
    val words = request.lowercase().split(Regex("[^a-z]+")).toSet()
    fun asks(vararg terms: String) = terms.any { it in words }
    val recurring = asks("date", "dates", "period", "periods", "cycle", "cycles") &&
        asks("next", "upcoming", "forecast") &&
        asks("estimate", "predict", "forecast", "mean", "average")
    val otherFeatures = asks("budget", "money", "expense", "expenses", "loan", "payment", "payments",
        "stock", "inventory", "invoice", "price", "cost", "amount", "total", "sum", "group", "grouped",
        "calendar", "streak", "count", "timer", "keypad", "calculator", "pdf", "interest", "rate")
    if (recurring && !otherFeatures) return RECURRING_DATE_INSTRUCTIONS
    val intent = FormRequest(request)
    // A request to prevent double bookings can need a composite key, such as person and date.
    val simpleSchedule = intent.namedCalendar && !intent.money && !intent.totals &&
        !asks("group", "grouped", "sum", "price", "product", "quantity", "unique", "duplicate", "duplicates", "double")
    // Looking up the next booking is a calendar task. An explicit forecast still needs the full catalog.
    if (recurring || (!simpleSchedule && asks("next", "upcoming")) ||
        asks("predict", "estimate", "forecast", "average", "mean", "streak", "loan", "budget",
            "mortgage", "amortized", "interest", "keypad", "calculator", "arithmetic")) return FORM_INSTRUCTIONS
    val invoice = asks("invoice", "invoices", "pdf", "pdfs")
    val stock = asks("stock", "inventory") ||
        (asks("sell", "receive") && asks("units", "items", "quantity", "goods"))
    val calendar = asks("calendar")
    val timer = asks("timer", "timers", "pomodoro")
    if (listOf(invoice, stock, calendar, timer).count { it } > 1) return FORM_INSTRUCTIONS
    return when {
        invoice && asks("pdf", "pdfs") -> INVOICE_INSTRUCTIONS
        invoice -> FORM_INSTRUCTIONS
        timer && !intent.money && asks("second", "seconds", "minute", "minutes", "hour", "hours") ->
            INTERVAL_INSTRUCTIONS
        timer -> FORM_INSTRUCTIONS
        simpleSchedule -> CALENDAR_INSTRUCTIONS
        !stock && !calendar && intent.totals && intent.money &&
            !asks("quantity", "units", "unit", "pieces", "product", "multiply") -> PAYMENT_INSTRUCTIONS
        stock || (intent.totals && intent.money) ||
            (calendar && asks("day", "date", "dates", "record", "book", "save")) -> RECORD_INSTRUCTIONS
        else -> FORM_INSTRUCTIONS
    }
}

internal fun formPrompt(message: String, instructions: String = FORM_INSTRUCTIONS) = """<|im_start|>system
$instructions<|im_end|>
<|im_start|>user
$message<|im_end|>
<|im_start|>assistant
"""
