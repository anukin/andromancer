package dev.andromancer.launcher

import android.appwidget.AppWidgetManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import java.time.LocalDateTime
import kotlinx.coroutines.*

@Composable
internal fun WidgetDialog(activity: ComponentActivity, work: Workspace, source: SavedDesign, close: () -> Unit) {
    val book = source.definition.appointments != null
    val scope = rememberCoroutineScope()
    var review by remember(source) { mutableStateOf<SharingReview?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        try {
            review = withContext(Dispatchers.IO) {
                val links = WidgetStore(work.store, AndroidInstances(activity))
                if (book) links.review(source, LocalDateTime.now())
                else links.reviewMetric(source, LocalDateTime.now())
            }
        } catch (_: RuntimeException) {
            error = "Couldn’t read this app. Reopen it and try again."
        }
    }
    fun active() = work.current?.design() == source && work.page == Page.Running && !work.saving &&
        work.deleteReview == null && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun confirm() {
        val current = review ?: return
        if (busy || !active()) return
        busy = true
        scope.launch {
            try {
                if (current.id != null) {
                    val published = withContext(Dispatchers.IO) {
                        HomeWidgets.hide(activity.applicationContext, work.store, source, current)
                    }
                    if (published) close() else error = "Sharing stopped. Remove the old display from Home."
                } else {
                    val supported = withContext(Dispatchers.IO) {
                        AppWidgetManager.getInstance(activity).isRequestPinAppWidgetSupported
                    }
                    if (!supported) {
                        error = "This launcher doesn’t support pinning a widget."
                        return@launch
                    }
                    if (!active()) return@launch
                    val ticket = withContext(Dispatchers.IO) {
                        val links = WidgetStore(work.store, AndroidInstances(activity))
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (book) links.request(source, now) else links.requestMetric(source, now)
                    }
                    if (active() && HomeWidgets.pin(activity, ticket, (current as? MetricReview)?.summary?.metric)) close()
                    else error = "Couldn’t request a widget. Try again from this app."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                error = "Couldn’t update the widget. Reopen the app and check your Home screen."
            } finally {
                busy = false
            }
        }
    }
    val linked = review?.id != null
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(when {
            book && linked -> "Appointment widget"
            book -> "Show appointments on Home?"
            linked -> "Home widget"
            else -> "Show this count on Home?"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(source.definition.title, style = MaterialTheme.typography.titleMedium)
                (review as? WidgetReview)?.summary?.let { data ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Today", color = Soft)
                            Text(data.count.toString(), style = MaterialTheme.typography.headlineLarge, color = Mint)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Next", color = Soft)
                            Text(data.time, style = MaterialTheme.typography.headlineLarge)
                        }
                    }
                    Text("Your launcher and anyone who sees Home can see today’s count, the next start and the update time. Names, services and fees stay in this app.")
                    Text("Cancellations don’t count. Android can delay updates. Tap Refresh to check now, or tap the card to open this book.", color = Soft)
                    if (linked) Text("Hiding clears the display. Remove the inactive widget from Home when you like. Your appointments stay here.", color = Soft)
                }
                (review as? MetricReview)?.summary?.let { data ->
                    Text(data.metric.label, color = Soft)
                    source.definition.linked?.let { spec ->
                        Text("This counts every record in " + spec.children + " across all of " + spec.parents + ".", color = Soft)
                    }
                    Text(data.value.toString(), style = MaterialTheme.typography.headlineLarge, color = Mint)
                    Text("Your launcher and anyone who sees Home can see this count, its label and the update time.")
                    Text("The app name and entries stay private. Tap the widget to open the app or Refresh to update the number.", color = Soft)
                    if (linked) Text("Hiding stops sharing. Remove the inactive card from Home when you like.", color = Soft)
                }
                if (review == null && error == null) Text("Reading the current count…", color = Soft)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (error == null) {
                Button(onClick = ::confirm, enabled = !busy && review != null) {
                    Text(if (linked) "Hide on Home" else "Pin widget")
                }
            } else TextButton(onClick = close) { Text("Got it") }
        },
        dismissButton = {
            if (error == null) TextButton(onClick = close, enabled = !busy) { Text("Cancel") }
        },
    )
}
