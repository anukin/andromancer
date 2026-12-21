package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun HomeTint.dashboardColor() = when (this) {
    HomeTint.MINT -> Mint
    HomeTint.SKY -> Color(0xffa7dfeb)
    HomeTint.LILAC -> Color(0xffd5c4f5)
    HomeTint.AMBER -> Color(0xffffd59d)
}
private fun HomeTint.dashboardName() = name.lowercase().replaceFirstChar(Char::uppercaseChar)

@Composable
internal fun DashboardEditor(work: Workspace, original: List<HomeCard>, save: (List<HomeCard>) -> Unit, close: () -> Unit) {
    val cards = remember { mutableStateListOf<HomeCard>().apply { addAll(original) } }
    var reviewing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val enabled = !work.saving
    val options = work.apps.filter { it.homeMetric() != null && cards.none { card -> card.source.id == it.id } }
    val changed = cards.toList() != original
    val valid = cards.all { it.source in work.apps && it.source.homeMetric() != null }
    val title = when {
        picking -> "Add a card"
        reviewing -> "Review dashboard"
        else -> "Edit dashboard"
    }
    ToolPage(title, work, back = { if (reviewing || picking) { reviewing = false; picking = false } else close() }) {
        if (picking) {
            var filter by remember { mutableStateOf("") }
            OutlinedTextField(filter, { if (it.length <= 48) filter = it }, label = { Text("Find saved app") },
                singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
            val choices = options.filter { it.definition.title.contains(filter.trim(), ignoreCase = true) }
            if (choices.isEmpty()) Text("No matching apps.", color = Soft)
            for (option in choices) {
                ToolButton("Add · " + option.label() + " · " + option.homeMetric()?.label, enabled) {
                    cards.add(HomeCard(option, HomeTint.MINT))
                    picking = false
                }
            }
        } else if (reviewing) {
            Text(if (cards.isEmpty()) "Remove all cards from Andromancer Home?" else
                "Andromancer Home will show these app names and current counts each time it opens.", color = White, lineHeight = 22.sp)
            Text("Android Home widgets have separate sharing settings.", color = Soft, lineHeight = 22.sp)
            for (card in cards) ToolCard {
                Detail("App", card.source.label() + " · Version " + card.source.revision)
                Detail("Count", card.source.homeMetric()?.label ?: "Unavailable")
                Detail("Color", card.tint.dashboardName())
            }
            if (!valid) Text("Remove the unavailable card and select its current version.", color = Soft)
            ToolButton("Save dashboard", enabled && valid && changed, primary = true) { save(cards.toList()) }
            ToolButton("Edit cards", enabled) { reviewing = false }
        } else {
            Text("Choose up to $MAX_HOME_CARDS cards for Andromancer Home. The first card appears on the left.",
                color = Soft, lineHeight = 22.sp)
            if (cards.isEmpty() && options.isEmpty()) Text("Create a counter, list, book or tracker to add a card.", color = Soft)
            if (cards.size < MAX_HOME_CARDS && options.isNotEmpty()) ToolButton("Add a card", enabled, cards.isEmpty()) {
                picking = true
            }
            if (changed) ToolButton("Review dashboard", enabled && valid, true) { reviewing = true }
            cards.forEachIndexed { index, card ->
                val id = card.source.label()
                val current = card.source in work.apps && card.source.homeMetric() != null
                ToolCard {
                    Text(id + " · Version " + card.source.revision, color = White, fontWeight = FontWeight.Medium)
                    Text(if (current) card.source.homeMetric()?.label.orEmpty() else "Unavailable · Remove and select again", color = Soft)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        @Composable fun Action(label: String, can: Boolean, click: () -> Unit) {
                            TextButton(onClick = click, enabled = enabled && can,
                                modifier = Modifier.semantics { contentDescription = "$label · $id" }) { Text(label) }
                        }
                        Action("Move up", index > 0) { cards.add(index - 1, cards.removeAt(index)) }
                        Action("Move down", index < cards.lastIndex) { cards.add(index + 1, cards.removeAt(index)) }
                        Action("Remove", true) { cards.removeAt(index) }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (tint in HomeTint.entries) {
                            val name = tint.dashboardName()
                            FilterChip(selected = card.tint == tint, enabled = enabled,
                                onClick = { cards[index] = card.copy(tint = tint) },
                                label = { Text(name) },
                                modifier = Modifier.semantics { contentDescription = "$name · $id" },
                                colors = FilterChipDefaults.filterChipColors(
                                    labelColor = tint.dashboardColor(), selectedContainerColor = tint.dashboardColor(),
                                    selectedLabelColor = Color(0xff162926)))
                        }
                    }
                }
            }
        }
        TextButton(onClick = close, enabled = enabled) { Text("Discard and close") }
    }
}

@Composable
internal fun DashboardStrip(values: List<HomeValue>, open: (SavedDesign) -> Unit, edit: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Dashboard", color = White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            TextButton(onClick = edit, modifier = Modifier.semantics { contentDescription = "Edit dashboard" }) { Text("Edit") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in values) {
                val card = item.card
                val metric = card.source.homeMetric()?.label ?: "Unavailable"
                val number = item.value?.toString() ?: "Unavailable"
                Surface(onClick = { open(card.source) }, enabled = item.value != null,
                    color = Panel, shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.width(150.dp).semantics { contentDescription = "${card.source.label()}, $metric, $number" }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(card.source.definition.title, color = White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(number, color = card.tint.dashboardColor(), fontSize = if (item.value == null) 16.sp else 25.sp,
                            lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(metric, color = Soft, fontSize = 12.sp, maxLines = 2)
                    }
                }
            }
        }
    }
}
