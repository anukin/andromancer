package dev.andromancer.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LinkedAutomationScreen(work: Workspace, app: SavedApp, close: () -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    var access by remember(app.id, app.revision) { mutableStateOf<AutomationAccess?>(null) }
    var receipts by remember(app.id, app.revision) { mutableStateOf<List<AutomationReceipt>?>(null) }
    var offset by remember(app.id, app.revision) { mutableIntStateOf(0) }
    var refresh by remember(app.id, app.revision) { mutableIntStateOf(0) }
    var problem by remember(app.id, app.revision) { mutableStateOf<String?>(null) }
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity, work, app.id, app.revision) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) work.dismissAutomationAccess()
            if (event == Lifecycle.Event.ON_RESUME) { access = null; receipts = null; refresh++ }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            work.dismissAutomationAccess()
        }
    }
    // A different window can revoke access without changing a record. Re-read after a stale review.
    LaunchedEffect(app.id, app.revision, app.recordVersion, offset, refresh, work.error) {
        try {
            problem = null
            receipts = null
            val (permission, history) = withContext(Dispatchers.IO) {
                work.store.automationAccess(app) to work.store.automationReceipts(app, offset)
            }
            if (offset > 0 && history.isEmpty()) offset = (offset - LINKED_PAGE_SIZE).coerceAtLeast(0)
            else { access = permission; receipts = history }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: RuntimeException) {
            access = null
            problem = "Could not load the automation. Reopen this app to see its latest version."
        }
    }
    val pending = work.automationAccessReview?.takeIf { it.app == app }
    val scope = "When a new or edited record first matches, review both records together. " +
        "Skip records with entries in ${spec.details?.label} or a previous run."
    val leave = { work.dismissAutomationAccess(); close() }
    val back = { if (pending != null) work.dismissAutomationAccess() else leave() }
    ToolPage(if (pending == null) "Automation" else "Review automation permission", work, back,
        issue = work.error ?: problem, close = leave) {
        ToolCard {
            Detail("App", "${app.definition.title} · #${app.id} · Version ${app.revision}")
            if (spec.automation == null) Text("No automation yet. Open Edit design → Automation to create one.", color = Soft)
            else Text(spec.automation.describe(spec), color = White)
            if (spec.automation != null) {
                Text("Permission applies to this version on this device. New versions and restored copies need your approval.",
                    color = Soft)
                Text("No payments or messages are sent.", color = Soft)
            }
        }
        if (pending != null) {
            Text(if (pending.allow) "Allow this automation on this device?" else "Revoke permission for this automation?", color = White)
            Text(if (pending.allow) scope else "New saves will stop creating records automatically. Past entries and history will stay in this app.", color = Soft)
            ToolButton(if (pending.allow) "Allow automation" else "Revoke automation", !work.saving, primary = true) {
                work.saveAutomationAccess(pending) { saved -> access = saved; refresh++ }
            }
            ToolButton("Cancel", !work.saving) { work.dismissAutomationAccess() }
        } else {
            val current = access
            if (current == null && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (current != null) {
                Text(if (current.allowed) "Allowed on this device" else "Off on this device", color = Mint)
                if (spec.automation != null || current.allowed) {
                    Text(scope, color = Soft)
                    ToolButton(if (current.allowed) "Review revocation" else "Review permission", !work.saving,
                        primary = true) {
                        work.reviewAutomationAccess(app, current, !current.allowed) { }
                    }
                }
                Text("History · ${current.completed} completed", color = White)
                Text("Encrypted backups keep this history. Deleting a source record removes its history.", color = Soft)
                val history = receipts
                if (history != null && history.isEmpty()) Text("No automation history yet.", color = Soft)
                history?.forEach { item ->
                    ToolCard {
                        Text("${spec.children} #${item.childId} · Version ${item.revision}", color = White)
                        Text(if (!item.present) "Generated record removed" else
                            "${spec.details?.label} #${item.detailId} · Present", color = Soft)
                    }
                }
                if (history != null && (offset > 0 || current.completed > offset + history.size)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { offset = (offset - LINKED_PAGE_SIZE).coerceAtLeast(0) },
                            enabled = !work.saving && offset > 0) { Text("Previous history") }
                        TextButton(onClick = { offset += LINKED_PAGE_SIZE },
                            enabled = !work.saving && offset + history.size < current.completed) { Text("Next history") }
                    }
                }
            }
        }
    }
}
