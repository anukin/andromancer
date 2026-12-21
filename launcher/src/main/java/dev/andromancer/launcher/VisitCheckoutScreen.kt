package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val checkoutDate = DateTimeFormatter.ofPattern("EEEE, MMM d, uuuu", Locale.ENGLISH)
private fun LocalDate.checkoutLabel() = format(checkoutDate)
private fun String.checkoutField() = replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
internal fun VisitCheckoutScreen(book: SavedApp, visit: Visit, destinations: List<SavedDesign>, today: LocalDate,
    draft: VisitCheckout?, busy: Boolean, issue: String?, review: (SavedDesign, LocalDate?) -> Unit,
    edit: () -> Unit, save: (VisitCheckout) -> Unit, close: () -> Unit, openPricing: () -> Unit,
    backPricing: () -> Unit, pricingEditor: (@Composable () -> Unit)?) {
    var destination by remember(book.id, visit.id, destinations) { mutableStateOf(destinations.singleOrNull()) }
    var followUp by remember(book.id, visit.id) { mutableStateOf<LocalDate?>(null) }
    val baseDay = maxOf(today, visit.day)
    val back = when {
        pricingEditor != null -> backPricing
        draft != null -> edit
        else -> close
    }
    BackHandler(enabled = !busy, onBack = back)
    Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        TextButton(onClick = back, enabled = !busy) { Text("‹  Back") }
        val scroll = rememberScrollState()
        LaunchedEffect(draft, issue, pricingEditor != null) { scroll.scrollTo(if (issue == null) 0 else scroll.maxValue) }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val heading = when {
                pricingEditor != null -> "Checkout pricing"
                draft != null -> "Review checkout"
                else -> "Complete and invoice"
            }
            Text(heading, color = White,
                fontSize = 29.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() })
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Appointment", color = Mint, fontWeight = FontWeight.Medium, fontSize = 18.sp)
                Detail("Book", book.definition.title + " · #" + book.id)
                Detail("Client", visit.person.name + " · #" + visit.person.id)
                Detail("Visit", visit.day.checkoutLabel() + " · " + visit.range)
                Detail("Service and standard fee", visit.service + " · " + visit.fee)
            }
            if (pricingEditor != null) {
                pricingEditor()
            } else if (draft == null) {
                if (destinations.isEmpty()) {
                    Text("No compatible invoice app is available. Create a dated invoice app, then return to this appointment.",
                        color = Soft, lineHeight = 22.sp)
                } else {
                    Text("Invoice destination", color = Mint, fontWeight = FontWeight.Medium)
                    Text("The selected invoice app receives the client, service, date and net amount shown in the review.",
                        color = Soft, lineHeight = 22.sp)
                    for (option in destinations) {
                        OutlinedButton(onClick = { destination = option }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                            Text((if (destination == option) "Selected · " else "Select · ") + option.label() + " · Version " + option.revision)
                        }
                    }
                }
                TextButton(onClick = openPricing, enabled = !busy) { Text("Checkout pricing policy") }
                if (destinations.isNotEmpty()) {
                    Text("Optional follow-up", color = Mint, fontWeight = FontWeight.Medium)
                    Text("Create another appointment at the same time, duration and fee, with an in-app reminder. Off by default.",
                        color = Soft, lineHeight = 22.sp)
                    val dates = listOf(null, baseDay.plusWeeks(4), baseDay.plusWeeks(6))
                    for (date in dates) {
                        OutlinedButton(onClick = { followUp = date }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text((if (followUp == date) "Selected · " else "Select · ") +
                                (date?.checkoutLabel() ?: "No follow-up"))
                        }
                    }
                    Button(onClick = { destination?.let { review(it, followUp) } }, enabled = !busy && destination != null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Review checkout") }
                }
            } else {
                val pricing = draft.pricing
                val policy = pricing.settings.policy
                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Invoice line", color = Mint, fontWeight = FontWeight.Medium, fontSize = 18.sp)
                    Detail("Destination", draft.invoice.label() + " · Version " + draft.invoice.revision)
                    for ((field, value) in draft.line) Detail(field.checkoutField(), value)
                }
                policy?.let { Text(it.label(), color = Mint) }
                val countScope = policy?.service?.let { " for $it" }.orEmpty()
                Text("${pricing.completed} completed visits$countScope before checkout · " +
                    "Standard fee ${bookMoney(pricing.originalCents)} · Discount ${bookMoney(pricing.discountCents)} · " +
                    "Net invoice amount ${bookMoney(pricing.netCents)}", color = Soft, lineHeight = 22.sp)
                Text("The appointment book counts the standard fee when you complete this visit.", color = Soft, lineHeight = 22.sp)
                draft.followUp?.let {
                    Detail("Follow-up", it.checkoutLabel() + " · " + visit.range + " · " + visit.service + " · " + visit.fee + " · In-app reminder")
                } ?: Text("No follow-up appointment.", color = Soft)
                Text("No payment, message or PDF will be sent.", color = Soft, lineHeight = 22.sp)
                Button(onClick = { save(draft) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Confirm checkout") }
                OutlinedButton(onClick = edit, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Edit checkout")
                }
            }
            issue?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xffffd4ad),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            TextButton(onClick = close, enabled = !busy) { Text("Dismiss") }
        }
    }
}
