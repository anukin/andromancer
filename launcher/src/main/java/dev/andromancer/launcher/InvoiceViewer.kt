package dev.andromancer.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.createBitmap
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only the file returned by a successful export is offered to this screen. */
internal data class SavedInvoice(val file: File, val customer: String, val total: String)
internal data class InvoicePage(val image: Bitmap, val count: Int)

internal fun renderInvoicePage(context: Context, file: File, index: Int): InvoicePage {
    require(file.name.startsWith("report-") && file.name.endsWith(".pdf") &&
        file.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile && file.isFile)
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { renderer ->
            require(index in 0 until renderer.pageCount)
            renderer.openPage(index).use { page ->
                // Only our fixed-size output. Hold one page, regardless of the number of records.
                require(page.width == PAGE_WIDTH && page.height == PAGE_HEIGHT)
                val image = createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                image.eraseColor(Color.WHITE)
                page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                InvoicePage(image, renderer.pageCount)
            }
        }
    }
}

@Composable
internal fun InvoiceViewer(document: SavedInvoice, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var index by remember(document) { mutableIntStateOf(0) }
    var enlarged by remember(document) { mutableStateOf(false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Invoice for " + document.customer, style = MaterialTheme.typography.titleLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("Grand total  ·  " + document.total, color = MaterialTheme.colorScheme.primary)
                    }
                    TextButton(onClick = close) { Text("Close") }
                }
                // A page change discards both the old image and the old scroll position.
                key(document, index) {
                    val number = index
                    var page by remember { mutableStateOf<InvoicePage?>(null) }
                    var failed by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        try {
                            page = withContext(Dispatchers.IO) { renderInvoicePage(context, document.file, number) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } catch (_: OutOfMemoryError) {
                            failed = true
                        }
                    }
                    val current = page
                    if (current == null) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(if (failed) "Could not open this page. Close the viewer and try saving the PDF again."
                                else "Opening PDF…")
                        }
                    } else {
                        val label = "Page " + (number + 1) + " of " + current.count
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            TextButton(onClick = { enlarged = !enlarged }) {
                                Text(if (enlarged) "Fit page" else "Zoom in")
                            }
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            val image = current.image.asImageBitmap()
                            if (enlarged) {
                                val zoomWidth = maxWidth * 2
                                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())) {
                                    Image(image, "Invoice PDF", Modifier.width(zoomWidth)
                                        .aspectRatio(PAGE_WIDTH.toFloat() / PAGE_HEIGHT))
                                }
                            } else Image(image, "Invoice PDF", Modifier.fillMaxSize())
                        }
                        if (current.count > 1) Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            OutlinedButton(enabled = number > 0, onClick = { index = number - 1 }) { Text("Previous") }
                            OutlinedButton(enabled = number + 1 < current.count,
                                onClick = { index = number + 1 }) { Text("Next") }
                        }
                    }
                }
            }
        }
    }
}
