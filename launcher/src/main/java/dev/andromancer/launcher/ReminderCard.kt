package dev.andromancer.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Mounted only on a resumed, idle Home screen. No alarm, service or record read. */
@Composable
internal fun ReminderCard(work: Workspace) {
    if (!work.catalogLoaded) return
    var due by remember(work, work.reminderEpoch) { mutableStateOf<InvoiceReminder?>(null) }
    var issue by remember(work, work.reminderEpoch) { mutableStateOf<String?>(null) }
    LaunchedEffect(work, work.reminderEpoch) {
        try {
            val saved = work.reminderForHome() ?: return@LaunchedEffect
            while (true) {
                val remaining = work.millisUntil(saved)
                if (remaining <= 0L) break
                // Recheck the wall clock if it changes while the app stays in the foreground.
                delay(remaining.coerceAtMost(60_000L))
            }
            if (work.reminderForHome() == saved) due = saved
        } catch (bad: IllegalArgumentException) {
            issue = bad.message
        } catch (_: IllegalStateException) {
            issue = "Could not check the saved reminder."
        }
    }
    issue?.let { Text(it, color = Soft) }
    val reminder = due ?: return
    val app = work.apps.singleOrNull(reminder.target::matches)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).background(Panel, RoundedCornerShape(20.dp))
        .padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Follow up on unpaid invoices", color = Mint)
        Text(app?.label() ?: REMINDER_CHANGED, color = Soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (app != null) {
                OutlinedButton(onClick = { work.reviewReminder(reminder) }, enabled = !work.saving) {
                    Text("Review access")
                }
                TextButton(onClick = { work.acknowledgeReminder(reminder) }, enabled = !work.saving) {
                    Text("Done for now")
                }
            } else {
                TextButton(onClick = { work.submitCommand("Cancel reminder") }, enabled = !work.saving) {
                    Text("Cancel reminder")
                }
            }
        }
    }
}
