package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun chartRecordCount(count: Int) = if (count == 1) "1 record" else "$count records"

@Composable
internal fun LinkedChartCard(spec: LinkedSpec, chart: LinkedChart, result: ChartResult, enabled: Boolean,
    drill: ((ChartBucket?) -> Unit)?) {
    var page by remember(chart, result) { mutableIntStateOf(0) }
    val pages = ((result.buckets.size + 5) / 6).coerceAtLeast(1)
    val first = page * 6
    val visible = result.buckets.subList(first, minOf(first + 6, result.buckets.size))
    val style = remember(chart.style, result) { result.displayStyle(chart.style) }
    val maximum = remember(result) { result.buckets.maxOfOrNull { it.value.toDouble() } ?: 0.0 }
    val rounded = RoundedCornerShape(5.dp)
    ToolCard {
        Text(chart.name, color = White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() })
        Text(chart.describe(spec), color = Soft, lineHeight = 21.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(result.total, color = Mint, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            if (chart.metric != ChartMetric.COUNT) Text(chartRecordCount(result.count), color = Soft)
        }
        if (result.count == 0) Text("No matching records.", color = Soft)
        if (visible.isNotEmpty()) {
            if (style == ChartStyle.TABLE) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Group", color = Soft)
                    Text(chart.metric.label, color = Soft)
                }
                HorizontalDivider(color = Hairline)
            }
            for (bucket in visible) {
                val row = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                val action = if (drill == null) row else row.clickable(enabled) { drill(bucket) }.semantics {
                    contentDescription = "Show ${bucket.label} · ${chart.name} · ${bucket.value}"
                }
                Column(action.padding(vertical = 5.dp), verticalArrangement = Arrangement.Center) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(bucket.label, color = White, modifier = Modifier.weight(1f))
                        if (chart.metric != ChartMetric.COUNT)
                            Text(chartRecordCount(bucket.count), color = Soft, fontSize = 13.sp)
                        Text(bucket.value, color = White, fontWeight = FontWeight.SemiBold)
                    }
                    if (style == ChartStyle.BARS) {
                        // Negative formula results use a table. Only the drawn length uses floating point.
                        val fraction = if (maximum == 0.0) 0f else (bucket.value.toDouble() / maximum).toFloat().coerceIn(0f, 1f)
                        Spacer(Modifier.height(7.dp))
                        Box(Modifier.fillMaxWidth().height(9.dp).background(Soft.copy(alpha = .17f), rounded)) {
                            Box(Modifier.fillMaxWidth(fraction).height(9.dp).background(Mint, rounded))
                        }
                    } else HorizontalDivider(color = Hairline, modifier = Modifier.padding(top = 10.dp))
                }
            }
            if (pages > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { page-- }, enabled = enabled && page > 0) { Text("Previous groups") }
                    Text("${page + 1} / $pages", color = Soft)
                    TextButton(onClick = { page++ }, enabled = enabled && page + 1 < pages) { Text("Next groups") }
                }
            }
        }
        if (drill != null && result.count > 0) {
            TextButton(onClick = { drill(null) }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "All records · ${chart.name}" }) {
                Text("View all matching records")
            }
        }
    }
}
