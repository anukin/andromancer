package dev.andromancer.launcher

import android.app.Activity
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A picker result can only consume the review that opened that picker in this instance. */
internal class BusinessPdfPicker(val review: BusinessPdfReview) {
    var choosing by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set

    fun start(current: SavedApp?): Boolean {
        if (current !== review.app || choosing || finished) return false
        choosing = true
        return true
    }

    fun result(current: SavedApp?, uri: Uri?): Uri? {
        if (!choosing || finished) return null
        choosing = false
        if (current !== review.app) {
            dispose()
            return null
        }
        if (uri != null) finished = true
        return uri
    }

    fun dispose() {
        choosing = false
        finished = true
        review.revoke()
    }
}

@Composable
internal fun BusinessPdfScreen(work: Workspace, app: SavedApp, request: BusinessDocument, leave: () -> Unit) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val scope = rememberCoroutineScope()
    var handler by remember(app, request) { mutableStateOf<BusinessPdfPicker?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableStateOf(false) }
    var rendered by remember(index) { mutableStateOf<InvoicePage?>(null) }
    val chooser = handler
    val ready = rendered
    val current = { work.current.takeIf { work.page == Page.Running && !work.editingLinked && !work.saving } }
    fun close() {
        if (!writing && handler?.choosing != true) {
            handler?.dispose()
            leave()
        }
    }
    DisposableEffect(activity, app, request) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && handler?.choosing != true && !writing) close()
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            handler?.dispose()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = handler
        val choice = pending?.result(current(), result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
        if (pending != null && choice != null) {
            writing = true
            val context = activity.applicationContext
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        pending.review.save(work.store) { bytes -> writeBusinessPdf(context, choice, bytes) }
                    }
                    saved = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (bad: IllegalArgumentException) {
                    problem = bad.message ?: "Couldn’t save the PDF. Review the latest records."
                } catch (_: Exception) {
                    problem = "Couldn’t confirm the saved PDF. Check the selected destination."
                } finally {
                    writing = false
                }
            }
        }
    }
    LaunchedEffect(app, request) {
        try {
            val proposal = withContext(Dispatchers.IO) { BusinessPdfReview.prepare(work.store, app, request) }
            if (current() === app) handler = BusinessPdfPicker(proposal)
            else { proposal.revoke(); leave() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (bad: IllegalArgumentException) {
            problem = bad.message ?: "Reopen these records before exporting."
        } catch (_: Exception) { problem = "Couldn’t read the records for this PDF." }
    }
    LaunchedEffect(chooser, index) {
        if (chooser != null) try {
            val page = index
            rendered = withContext(Dispatchers.Default) { previewBusinessPdf(chooser.review.content, page) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { problem = "This document couldn’t be displayed in full. Choose a smaller report." }
    }
    val enabled = chooser != null && !chooser.finished && !chooser.choosing && !writing && ready != null
    ToolPage(if (saved) "PDF saved" else "Review PDF", work, back = ::close, close = ::close, issue = problem) {
        if (saved) {
            Text("The saved file matches your preview.", color = Mint, fontSize = 20.sp)
            Text("The PDF is outside Andromancer. The location you chose controls who can read or sync it.", color = Soft)
            ToolButton("Done", primary = true, click = ::close)
        } else if (chooser != null && ready != null) {
            val document = chooser.review.content
            Text("${document.business} · ${document.title}", color = White,
                fontWeight = FontWeight.Medium, fontSize = 19.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Page ${index + 1} of ${ready.count}", color = Soft, modifier = Modifier.weight(1f))
                if (ready.count > 1) {
                    TextButton(enabled = enabled && index > 0, onClick = { index-- }) { Text("Previous") }
                    TextButton(enabled = enabled && index + 1 < ready.count, onClick = { index++ }) { Text("Next") }
                }
                TextButton(enabled = enabled, onClick = { zoom = !zoom }) { Text(if (zoom) "Fit page" else "Zoom in") }
            }
            key(index) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val width = maxWidth
                    val description = "${document.title} · ${document.reference} · ${document.summary} ${document.value}"
                    if (zoom) {
                        Box(Modifier.fillMaxWidth().height(width * PAGE_HEIGHT / PAGE_WIDTH)
                            .horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())) {
                            Image(ready.image.asImageBitmap(), description, Modifier.width(width * 2)
                                .aspectRatio(PAGE_WIDTH.toFloat() / PAGE_HEIGHT))
                        }
                    } else Image(ready.image.asImageBitmap(), description, Modifier.fillMaxWidth()
                        .aspectRatio(PAGE_WIDTH.toFloat() / PAGE_HEIGHT))
                }
            }
            Text("Review the details before saving. Anyone with access to the destination can read this unencrypted PDF.",
                color = Soft, lineHeight = 21.sp)
            if (writing) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (!chooser.finished) ToolButton("Choose where to save", enabled, primary = true) {
                if (chooser.start(current())) {
                    problem = null
                    try { picker.launch(businessPdfIntent()) }
                    catch (_: RuntimeException) {
                        chooser.result(current(), null)
                        problem = "Couldn’t open the system file picker."
                    }
                }
            }
        } else if (problem == null) {
            Text("Preparing preview…", color = Soft)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
