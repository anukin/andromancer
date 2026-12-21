package dev.andromancer.launcher

import android.content.pm.ShortcutManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

@Composable
internal fun AppOptions(work: Workspace, app: SavedApp) {
    var expanded by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf(false) }
    var widget by remember(app.id) { mutableStateOf(false) }
    val activity = LocalActivity.current as? ComponentActivity ?: return
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                expanded = false
                pin = false
                widget = false
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    Box {
        IconButton(onClick = { expanded = true }, enabled = !work.saving,
            modifier = Modifier.semantics { contentDescription = "App options" }) {
            Glyph(Symbol.More, Mint, 26)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Pin to Home screen") }, leadingIcon = { Glyph(Symbol.Home, Mint) },
                onClick = { expanded = false; pin = true })
            if (work.widgets != null && app.design().homeMetric() != null) {
                val label = if (app.definition.appointments != null) "Appointment widget" else "Home widget"
                DropdownMenuItem(text = { Text(label) }, leadingIcon = { Glyph(Symbol.Home, Mint) },
                    onClick = { expanded = false; widget = true })
            }
            DropdownMenuItem(text = { Text("Delete app", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Glyph(Symbol.Delete, MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; work.reviewDeletion() })
        }
    }
    if (widget) work.widgets?.Review(activity, work, app.design()) { widget = false }
    if (pin) PinDialog(activity, app.design(), work) { pin = false }
    work.deleteReview?.let { review ->
        if (review.app === app) DeleteDialog(review, work.widgets != null, work::cancelDeletion) {
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) work.confirmDeletion(review)
        }
    }
}

@Composable
private fun DeleteDialog(review: DeleteReview, widgets: Boolean, cancel: () -> Unit, confirm: () -> Unit) {
    val app = review.app
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Delete ${app.definition.title}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Saved app #${app.id}", color = Soft)
                Text(review.contents(), style = MaterialTheme.typography.titleMedium)
                val related = review.related()
                if (related.isNotEmpty()) {
                    Text("Also remove")
                    Text(related.joinToString("\n") { "•  $it" }, color = Soft)
                }
                Text("Shortcuts to this app will stop working. Other apps keep their data.", color = Soft)
                if (widgets && app.definition.appointments != null) {
                    Text("Any appointment widget will stop showing this book. You can remove it from Home.", color = Soft)
                } else if (widgets && app.design().homeMetric() != null) {
                    Text("Any Home widget will stop sharing its count. You can remove it from Home.", color = Soft)
                }
                if (app.definition.form?.pdf != null) Text("Previously saved PDFs stay in private storage.", color = Soft)
                Text("This can’t be undone.", color = colors.error)
            }
        },
        confirmButton = {
            Button(onClick = confirm, colors = ButtonDefaults.buttonColors(
                containerColor = colors.error, contentColor = colors.onError)) { Text("Delete permanently") }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}

@Composable
private fun PinDialog(activity: ComponentActivity, source: SavedDesign, work: Workspace, close: () -> Unit) {
    var label by remember { mutableStateOf(shortcutLabel(source.definition.title)) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val title = label.trim()
    val valid = title.isDisplayText(25)
    val icon = remember(title) { shortcutIcon(title).asImageBitmap() }
    fun request() {
        if (busy || !valid) return
        busy = true
        scope.launch {
            try {
                val manager = activity.getSystemService(ShortcutManager::class.java)
                if (manager == null || !withContext(Dispatchers.IO) { manager.isRequestPinShortcutSupported }) {
                    message = PIN_UNSUPPORTED
                    return@launch
                }
                val key = work.shortcutFor(source)
                if (withContext(Dispatchers.IO) { activity.hasSavedShortcut(key) }) {
                    message = ALREADY_PINNED
                    return@launch
                }
                if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    work.current?.design() != source || work.page != Page.Running) return@launch
                val shortcut = savedShortcut(activity, activity.componentName, key, title)
                // true means Android received the request. The launcher owns the final decision.
                if (manager.requestPinShortcut(shortcut, null)) close() else message = PIN_FAILED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                message = PIN_FAILED
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Pin to Home screen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Open ${source.definition.title} directly in Andromancer from your Android Home screen.")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(icon, null, Modifier.size(52.dp).clip(CircleShape))
                    OutlinedTextField(label, { if (it.length <= 25) label = it }, singleLine = true,
                        label = { Text("Shortcut name") }, isError = !valid, enabled = !busy,
                        modifier = Modifier.weight(1f))
                }
                Text(if (valid) "Your launcher can see this name and icon. Use a nickname for privacy."
                    else "Enter a name of up to 25 characters.", color = if (valid) Soft else MaterialTheme.colorScheme.error)
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (message == null) Button(onClick = ::request, enabled = valid && !busy) { Text("Continue") }
            else TextButton(onClick = close) { Text("Got it") }
        },
        dismissButton = {
            if (message == null) TextButton(onClick = close) { Text("Cancel") }
        },
    )
}
