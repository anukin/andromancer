package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiComponentScope
import androidx.a2ui.compose.runtime.observeA2uiComponentState
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1 as Basic
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Tabs only change which existing child is visible. The A2UI session and all bindings stay alive. */
internal object AppTabs : Basic.Tabs {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        tabs: List<Basic.Tabs.Tab>, accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        var selected by remember(tabs) { mutableIntStateOf(0) }
        val focus = LocalFocusManager.current
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PrimaryTabRow(
                selectedTabIndex = selected, containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = Mint, divider = { HorizontalDivider(color = Hairline) },
            ) {
                tabs.forEachIndexed { index, tab ->
                    Tab(selected = selected == index, onClick = { focus.clearFocus(); selected = index },
                        selectedContentColor = Mint, unselectedContentColor = Soft,
                        text = { Text(tab.title) })
                }
            }
            val id = tabs[selected].childId
            key(id) { SurfaceNode(id, this@TypedContent.observeA2uiComponentState(id)) }
        }
    }
}

/** Day arrows are local vector strokes. No SVG input, assets or remote URLs are accepted. */
internal object DayIcon : Basic.Icon {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        source: Basic.Icon.Source, accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        val direction = when (source) {
            Basic.Icon.BuiltIn.ArrowBack -> -1f
            Basic.Icon.BuiltIn.ArrowForward -> 1f
            else -> {
                val fail = LocalSurfaceError.current
                LaunchedEffect(source) { fail() }
                return
            }
        }
        val ink = LocalContentColor.current
        Canvas(modifier.size(20.dp)) {
            val point = center + Offset(direction * 3.dp.toPx(), 0f)
            for (sign in listOf(1f, -1f)) {
                drawLine(ink, point, point + Offset(-direction * 6.dp.toPx(), sign * 6.dp.toPx()),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
        }
    }
}

// A2UI date-only bindings use UTC midnight. Converting via the system zone can change the day.
private const val DAY_MS = 86_400_000L
internal fun dateMillis(day: LocalDate): Long = day.toEpochDay() * DAY_MS
internal fun dateAtUtc(value: Long): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(value, DAY_MS))
private val pickerDate = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.ENGLISH)

internal object AppDatePicker : Basic.DateTimeInput {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        value: Long?, onValueChange: ((Long?) -> Unit)?, enableDate: Boolean, enableTime: Boolean,
        min: Long?, max: Long?, label: String?, accessibility: Basic.AccessibilityAttributes?,
        checks: List<Basic.CheckRule>, modifier: Modifier,
    ) {
        val controls = LocalControls.current
        val input = controls.screen.inputs.getValue(LocalNode.current)
        val editable = LocalEnabled.current && input.editable && onValueChange != null
        val day = value?.let(::dateAtUtc) ?: LocalDate.now()
        val name = label ?: "Date"
        val focus = LocalFocusManager.current
        var choosing by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { focus.clearFocus(); choosing = true }, enabled = editable,
            modifier = modifier.fillMaxWidth().heightIn(min = 56.dp)
                .semantics { contentDescription = "Pick date for $name" },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = White, disabledContentColor = Soft),
            shape = MaterialTheme.shapes.large) {
            Column(horizontalAlignment = Alignment.Start, modifier = Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.labelMedium, color = Soft)
                Text(day.format(pickerDate), style = MaterialTheme.typography.bodyLarge)
            }
            Text("Pick date", color = if (editable) Mint else Soft)
        }
        if (choosing && editable) {
            var next by remember { mutableStateOf(day) }
            Dialog(onDismissRequest = { choosing = false }) {
                Surface(shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp)) {
                        MonthPicker(next, emptySet(), true) { next = it }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { next = LocalDate.now() }) { Text("Today") }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { choosing = false }) { Text("Cancel") }
                            Button(onClick = {
                                if (editable) {
                                    onValueChange?.invoke(dateMillis(next))
                                    controls.edit(input.key, next.toString())
                                    controls.filled[input.key] = true
                                }
                                choosing = false
                            }) { Text("Set date") }
                        }
                    }
                }
            }
        }
    }
}
