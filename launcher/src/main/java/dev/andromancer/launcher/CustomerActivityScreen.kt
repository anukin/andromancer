package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class CustomerBrowser {
    var group by mutableStateOf(CustomerSegment())
        private set
    var offset by mutableIntStateOf(0)
    fun show(filter: CustomerSegment) {
        offset = 0
        group = filter
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomerActivityScreen(
    work: Workspace, app: SavedApp, browser: CustomerBrowser, close: () -> Unit, select: (LinkedRow, Boolean) -> Unit,
) {
    val spec = requireNotNull(app.definition.linked)
    var activity by remember(app) { mutableStateOf<CustomerActivity?>(null) }
    var error by remember(app) { mutableStateOf<String?>(null) }
    var filtering by remember { mutableStateOf(false) }
    var pricing by remember { mutableStateOf(false) }
    val group = browser.group
    val offset = browser.offset
    val enabled = !work.saving
    val today = work.today
    LaunchedEffect(app) {
        try { activity = withContext(Dispatchers.IO) { work.store.customerActivity(app) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Couldn’t load activity. Reopen this app to see the latest records." }
    }

    val data = activity
    if (data == null) {
        ToolPage("Customers & offers", work, close, error, close) {
            if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    if (pricing) {
        RepeatOfferEditor(work, app, data, { pricing = false }, close)
        return
    }
    if (filtering) {
        CustomerFilterEditor(work, data, group, { filtering = false }, close) {
            browser.show(it)
            filtering = false
        }
        return
    }

    val page = remember(data, group, today, offset) { data.page(group, today, offset) }
    LaunchedEffect(page) {
        if (offset > 0 && page.customers.isEmpty()) browser.offset = 0
    }
    key(group, offset) {
        ToolPage("Customers & offers", work, close, error, close) {
            Text("${app.definition.title} · ${spec.parents}", color = White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            Text("Uses saved ${spec.children} with status “${data.status}”. Value is the recorded total and can include unpaid amounts.",
                color = Soft, lineHeight = 22.sp)
            val active = data.offer
            if (active != null) {
                ToolCard {
                    Text(active.discountLabel(), color = Mint, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                    Text("Due next · ${data.customers.count { it.offerDue }} of ${data.customers.size}", color = White)
                    Text("Counts each customer’s matching entries in save order, including future dates.", color = Soft, lineHeight = 21.sp)
                    TextButton({ pricing = true }, enabled = enabled) { Text("Edit repeat discount") }
                }
            } else {
                val issue = spec.offerUnavailable
                if (issue == null) ToolButton("Set repeat discount", enabled) { pricing = true }
                else Text(issue, color = Soft, lineHeight = 21.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = listOf("All" to CustomerSegment(), "Returning" to CustomerSegment(minimum = 2),
                    "Quiet 30 days" to CustomerSegment(quietDays = 30)) +
                    if (active != null) listOf("Offer due" to CustomerSegment(dueOnly = true)) else emptyList()
                for ((label, filter) in options) FilterChip(group == filter, { browser.show(filter) },
                    { Text(label) }, enabled = enabled)
                TextButton({ filtering = true }, enabled = enabled) { Text("Filters") }
            }
            Text(group.description(), color = Soft, lineHeight = 21.sp)
            if (page.total == 0) {
                Text(if (data.customers.isEmpty()) "Add a record in ${spec.parents} to get started."
                    else "No customers match this group.", color = White)
            } else {
                val end = offset + page.customers.size
                Text("${spec.parents} · ${offset + 1}–$end of ${page.total}", color = Mint)
                for (customer in page.customers) {
                    val name = customer.owner.referenceName(spec.parentFields)
                    ToolCard {
                        Text(name, color = White, fontSize = 19.sp, fontWeight = FontWeight.Medium)
                        Text("Matches · ${customer.count}     Value · ${customer.amount}", color = White)
                        Text(customer.last?.let { "Most recent date · $it" } ?: "No matching activity", color = Soft)
                        if (customer.offerDue) {
                            Text("Discount due on match #${customer.count + 1}", color = Mint,
                                fontWeight = FontWeight.SemiBold)
                            Button({ select(customer.owner, true) }, enabled = enabled,
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Start offer · $name" }) {
                                Text("Start qualifying record")
                            }
                        }
                        TextButton({ select(customer.owner, false) }, enabled = enabled,
                            modifier = Modifier.semantics { contentDescription = "Activity · $name" }) {
                            Text("View ${spec.children}")
                        }
                    }
                }
                if (page.total > LINKED_PAGE_SIZE) Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ browser.offset -= LINKED_PAGE_SIZE }, enabled = enabled && offset > 0) { Text("Previous") }
                    TextButton({ browser.offset += LINKED_PAGE_SIZE }, enabled = enabled && end < page.total) { Text("Next") }
                }
            }
        }
    }
}

private fun CustomerSegment.description() = buildList {
    if (search.isNotEmpty()) add("Name contains “$search”")
    if (minimum > 0) add("At least $minimum matches")
    if (amount != null) add("Value at least $amount")
    if (quietDays != null) add("Last match at least $quietDays days ago")
    if (dueOnly) add("Discount on the next match")
}.joinToString(" · ").ifEmpty { "All customers, including those with no matching activity" }

@Composable
private fun CustomerFilterEditor(work: Workspace, data: CustomerActivity, group: CustomerSegment,
    back: () -> Unit, close: () -> Unit, apply: (CustomerSegment) -> Unit) {
    var search by remember { mutableStateOf(group.search) }
    var count by remember { mutableStateOf(if (group.minimum == 0) "" else group.minimum.toString()) }
    var value by remember { mutableStateOf(group.amount.orEmpty()) }
    var quiet by remember { mutableStateOf(group.quietDays?.toString().orEmpty()) }
    var due by remember { mutableStateOf(group.dueOnly) }
    var problem by remember { mutableStateOf<String?>(null) }
    ToolPage("Filter customers", work, back, problem, close) {
        Text("Only customers meeting every condition will appear. Filters never change who gets a discount.",
            color = Soft, lineHeight = 22.sp)
        OutlinedTextField(search, { if (it.length <= MAX_ITEM_LENGTH) search = it }, Modifier.fillMaxWidth(),
            label = { Text("Name contains") }, singleLine = true)
        CustomerNumber("Minimum matching entries", count) { count = it }
        CustomerNumber("Minimum recorded value", value, true) { value = it }
        CustomerNumber("Days since last match", quiet) { quiet = it }
        if (data.offer != null) FilterChip(due, { due = !due }, { Text("Only offers due") })
        ToolButton("Show customers", primary = true) {
            try {
                val chosen = CustomerSegment(count.ifBlank { "0" }.toIntOrNull() ?: -1, value.ifBlank { null },
                    if (quiet.isBlank()) null else quiet.toIntOrNull() ?: -1, due, search.trim())
                data.page(chosen, work.today)
                apply(chosen)
            } catch (e: IllegalArgumentException) { problem = e.message }
        }
        TextButton({ apply(CustomerSegment()) }) { Text("Clear filters") }
    }
}

@Composable
private fun CustomerNumber(label: String, text: String, decimal: Boolean = false, input: (String) -> Unit) {
    OutlinedTextField(text, { if (it.length <= 12) input(it) }, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
}

@Composable
private fun RepeatOfferEditor(work: Workspace, app: SavedApp, data: CustomerActivity, back: () -> Unit, close: () -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    var every by remember { mutableStateOf(data.offer?.every?.toString().orEmpty()) }
    var percent by remember { mutableStateOf(data.offer?.amount.orEmpty()) }
    val interval = every.toIntOrNull()?.takeIf { it in 1..MAX_LINKED_CHILDREN }
    val eligible = remember(interval, data) {
        interval?.let { n -> data.customers.count { (it.count + 1) % n == 0 } }
    }
    val issue = if (percent.isBlank() || interval == null) null else try {
        spec.offerEdit(interval, percent)
        null
    } catch (bad: IllegalArgumentException) { bad.message }
    ToolPage("Repeat discount", work, back, work.error, close) {
        Text("Count each customer’s ${spec.children} with status “${data.status}” in save order. Existing matches count. Prior prices stay the same.",
            color = Soft, lineHeight = 22.sp)
        Text("Applies across ${spec.parents}, regardless of the filters you used.", color = White, lineHeight = 22.sp)
        CustomerNumber("Every how many matches?", every) { every = it }
        CustomerNumber("Discount (%)", percent, true) { percent = it }
        if (issue != null || (every.isNotEmpty() && interval == null)) {
            Text(issue ?: "Choose a frequency from 1 to 10000.", color = MaterialTheme.colorScheme.error)
        } else if (eligible != null) {
            Text("Due on the next match · $eligible of ${data.customers.size}", color = Mint, fontWeight = FontWeight.Medium)
        }
        Text("You’ll review the new rule first, then each price before saving a record. No customer will be contacted.",
            color = Soft, lineHeight = 22.sp)
        ToolButton("Review discount", !work.saving && interval != null && percent.isNotBlank() && issue == null,
            primary = true) { work.reviewOffer(app, requireNotNull(interval), percent) }
    }
}
