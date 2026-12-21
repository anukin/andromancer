package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val reportMonth = DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH)
private val reportDay = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)

@Composable
internal fun ReportScope(query: RecordQuery) {
    val definition = query.source.definition
    when (query.intent.measure) {
        QuestionMeasure.TOP_CUSTOMER -> Detail("What appears",
            "Highest billed total and the matching " + definition.form?.pdf +
                " name. Exact spellings stay separate. Ties show all winners.")
        QuestionMeasure.UNPAID -> {
            Detail("Filter", requireNotNull(definition.paymentField()) + " equals “unpaid”, ignoring case")
            Detail("What appears", "Customer names, invoice dates and billed totals by customer and day. Other statuses are excluded.")
        }
        QuestionMeasure.MONTHLY_BILLING -> Detail("Chart", "Billed totals for months with entries. Each bar represents one month.")
        QuestionMeasure.COMPARE_EXPENSES -> Detail("Comparison",
            "This month through today minus the full previous month. A missing month stays empty.")
        QuestionMeasure.CYCLE_LENGTH -> Detail("Calculation",
            "Check that each date marks a period start. Average days between distinct starts in this range, rounded to a whole day.")
        else -> Unit
    }
}

internal fun Aggregate.headline(measure: QuestionMeasure): String = when {
    entries == 0 -> "No matching entries"
    measure == QuestionMeasure.CYCLE_LENGTH ->
        if (value == null) "Need two starts" else if (value == "1") "1 day" else "$value days"
    measure == QuestionMeasure.COMPARE_EXPENSES -> when {
        value == null -> "One month is empty"
        value == "0.00" -> "Same amount"
        value.startsWith('-') -> value.drop(1) + " less"
        else -> "$value more"
    }
    else -> requireNotNull(value)
}

internal fun Aggregate.entryLabel(measure: QuestionMeasure): String = when (measure) {
    QuestionMeasure.TOP_CUSTOMER -> if (entries == 1) "1 line compared" else "$entries lines compared"
    QuestionMeasure.CYCLE_LENGTH -> if (entries == 1) "1 logged start" else "$entries logged starts"
    else -> if (entries == 1) "1 matching entry" else "$entries matching entries"
}

@Composable
internal fun ReportRows(measure: QuestionMeasure, items: List<ReportItem>) {
    val bars = measure == QuestionMeasure.MONTHLY_BILLING || measure == QuestionMeasure.COMPARE_EXPENSES
    val peak = items.mapNotNull { it.value?.toBigDecimal() }.maxOrNull()
    var start by remember(items, measure) { mutableIntStateOf(0) }
    val end = minOf(start + RECORD_PAGE_SIZE, items.size)
    if (items.size > RECORD_PAGE_SIZE) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { start -= RECORD_PAGE_SIZE }, enabled = start > 0) { Text("Previous") }
            Text("${start + 1}–$end of ${items.size}", Modifier.padding(top = 14.dp), color = Soft)
            OutlinedButton(onClick = { start = end }, enabled = end < items.size) { Text("Next") }
        }
    }
    for (index in start until end) {
        val item = items[index]
        val value = item.value
        val day = item.date?.let { LocalDate.parse(it).format(reportDay) }
        if (bars) {
            val month = YearMonth.parse(item.label).format(reportMonth)
            val prior = measure == QuestionMeasure.COMPARE_EXPENSES && index == 0
            val color = if (prior) Color(0xff9fcce7) else Mint
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(month, color = White, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(value ?: "No entries", color = if (value == null) Soft else color,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.widthIn(max = 172.dp))
                }
                Box(Modifier.fillMaxWidth().height(10.dp).background(Hairline, CircleShape)) {
                    if (value != null && peak != null && peak.signum() > 0) {
                        val share = value.toBigDecimal().divide(peak, 6, RoundingMode.HALF_UP).toFloat()
                        Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(color, CircleShape))
                    }
                }
            }
        } else {
            if (index > 0) HorizontalDivider(color = Hairline)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (day != null) Text(day, color = Soft, fontSize = 14.sp)
                Text(item.label, color = White, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                val count = if (item.entries == 1) "1 line" else item.entries.toString() + " lines"
                Text(if (day != null) "$value · $count" else count, color = Mint)
            }
        }
    }
}
