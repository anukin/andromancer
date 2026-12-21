package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SavedDesign.shortName get() = definition.title + " · #" + id
private val SavedDesign.identity get() = "$shortName · Version $revision"
private fun String.fieldTitle() = replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
internal fun EntryReviewScreen(
    step: EntryStep, busy: Boolean, error: String?,
    choose: (EntryPlan) -> Unit, confirm: (EntryDraft) -> Unit, cancel: () -> Unit,
) {
    BackHandler { if (!busy) cancel() }
    val options = (step as? EntryStep.Choose)?.options.orEmpty()
    val single = options.singleOrNull()
    val draft = (step as? EntryStep.Review)?.draft
    val title = when {
        draft != null -> "Review changes"
        single != null -> "Review request"
        options.any { it.stock != null } -> "Choose linked apps"
        else -> "Choose an app"
    }
    Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (draft == null) "Step 1 of 2" else "Step 2 of 2", color = Soft, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text("On device", color = Mint, fontSize = 13.sp, modifier = Modifier
                .background(Mint.copy(.09f), CircleShape).padding(horizontal = 12.dp, vertical = 7.dp))
        }
        key(step) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(title, color = White, fontSize = 29.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                if (draft == null) {
                    val prompt = if (options.any { it.order != null })
                        "Check the invoice and inventory apps. You’ll see both changes before saving."
                        else "Check where to look before reading any entries. You’ll see the proposed values before saving."
                    Text(prompt, color = Soft, lineHeight = 22.sp)
                    for (plan in options) RequestCard(plan, single == null, busy, choose)
                } else {
                    val explanation = when {
                        draft.changes.size == 2 -> "Both changes save together on this device. No invoice is sent."
                        draft.changes.any { it.source.definition.form?.pdf != null } ->
                            "Only this invoice line will be saved. No invoice is sent."
                        else -> "Only this entry will change on this device."
                    }
                    Text(explanation, color = Soft, lineHeight = 22.sp)
                    for (change in draft.changes) ChangeCard(change)
                }
            }
        }
        if (error != null) {
            Text(if (draft == null) error else "$error Cancel and ask again.",
                color = Color(0xffffd4ad), lineHeight = 21.sp,
                modifier = Modifier.padding(vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider(color = Hairline)
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val label = when {
                single != null -> "Review entry"
                draft == null -> null
                draft.changes.size == 2 -> "Save both"
                draft.changes.single().before == null -> "Save entry"
                else -> "Save changes"
            }
            OutlinedButton(onClick = cancel, enabled = !busy,
                modifier = Modifier.heightIn(min = 52.dp).then(if (label == null) Modifier.fillMaxWidth() else Modifier)) {
                Text("Cancel")
            }
            if (label != null) {
                Button(onClick = {
                    if (draft != null) confirm(draft) else if (single != null) choose(single)
                }, enabled = !busy && (draft == null || error == null),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(label) }
            }
        }
    }
}

@Composable
private fun RequestCard(plan: EntryPlan, multiple: Boolean, busy: Boolean, choose: (EntryPlan) -> Unit) {
    val stock = plan.stock
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        AppHeading(plan.source)
        when (val request = plan.request) {
            is EntryRequest.Payment -> {
                Text("Latest invoice line by date", color = Mint)
                ReviewValue("Customer", request.customer)
                ReviewValue("Payment status", request.status)
                Text("If several lines share the latest date, use the entry number to choose one.",
                    color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
            }
            is EntryRequest.Correction -> {
                Text("Correct entry ${request.position}", color = Mint)
                for ((field, value) in request.changes) ReviewValue(field.fieldTitle(), value)
            }
            is EntryRequest.Invoice -> {
                Text("Add one invoice line", color = Mint)
                ReviewValue("Customer", request.customer)
                ReviewValue("Date", request.date)
                ReviewValue("Item", request.job)
                ReviewValue("Quantity", request.quantity)
                ReviewValue("Unit price", request.price)
                if (stock != null) {
                    HorizontalDivider(color = Hairline)
                    AppHeading(stock)
                    Text("Sell ${request.quantity} of ${request.job}", color = Mint)
                }
            }
        }
        if (multiple) {
            val label = "Review " + plan.source.shortName + (stock?.let { " + " + it.shortName } ?: "")
            OutlinedButton(onClick = { choose(plan) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(label, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun AppHeading(source: SavedDesign) {
    Text(source.identity, color = White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp,
        modifier = Modifier.semantics { heading() })
}

@Composable
private fun ChangeCard(change: EntryChange) {
    val definition = change.source.definition
    val spec = definition.form
    val invoice = spec?.pdf != null
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        AppHeading(change.source)
        val entry = change.position?.let { "Entry $it" } ?: "New entry"
        Text(if (invoice) "$entry · One invoice line" else entry, color = Mint)
        for (field in definition.fields) {
            ReviewValue(field.name.fieldTitle(), change.after.getValue(field.name), change.before?.getValue(field.name))
        }
        if (invoice && invoiceIssue(definition) == null) {
            val product = requireNotNull(spec).metrics.single { it.op == "product" }
            HorizontalDivider(color = Hairline)
            ReviewValue("Line total", metricValue(product, listOf(change.after)),
                change.before?.let { metricValue(product, listOf(it)) })
        }
    }
}

@Composable
private fun ReviewValue(label: String, value: String, before: String? = null) {
    if (before != null && before != value) {
        Column(Modifier.fillMaxWidth().background(Mint.copy(.07f), RoundedCornerShape(14.dp)).padding(12.dp)
            .semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = White, fontWeight = FontWeight.SemiBold)
            ValueRow("Before", before)
            ValueRow("After", value, Mint)
        }
    } else ValueRow(label, value)
}

@Composable
private fun ValueRow(label: String, value: String, color: Color = White) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, color = Soft, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 16.sp, lineHeight = 21.sp, modifier = Modifier.weight(1.6f))
    }
}
