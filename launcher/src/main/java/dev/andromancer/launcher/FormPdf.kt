package dev.andromancer.launcher

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PdfPanel(definition: Definition, rows: List<Record>, preview: Boolean, work: Workspace) {
    val field = definition.form?.pdf ?: return
    val reviewed = work.current?.takeUnless { preview }
    val app = reviewed?.takeIf { it.overview != null }
    val customers = remember(field, rows) { rows.map { it.getValue(field) }.distinct().sorted() }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selecting by remember(definition, rows, app) { mutableStateOf(false) }
    var selected by remember(customers, app) { mutableStateOf(customers.singleOrNull()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember(definition, rows, app) { mutableStateOf("") }
    var saved by remember(definition, rows, app) { mutableStateOf<SavedInvoice?>(null) }
    var viewing by remember(definition, rows, app) { mutableStateOf(false) }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(enabled = !preview && !busy && !work.saving && (app != null || customers.isNotEmpty()), onClick = {
            if (app != null) selected = null
            selecting = true
        }) {
            Text(if (busy) "Saving PDF…" else "Create PDF")
        }
        if (saved != null && !preview && !busy) {
            Button(onClick = { viewing = true }) { Text("View PDF") }
        }
    }
    if (status.isNotEmpty()) Text(status)
    if (viewing && !preview) saved?.let { InvoiceViewer(it) { viewing = false } }
    if (!selecting || preview) return
    val name = selected
    val choice = when {
        name == null -> null
        app == null -> remember(definition, rows, name) {
            PageRead(pdfContents(definition, rows, name))
        }
        else -> pageRead(app, name) {
            // Load the chosen customer's full invoice, independent of the browser page or search.
            pdfContents(definition, work.invoiceRows(app, name), name)
        }
    }
    val bill = choice?.value
    AlertDialog(
        onDismissRequest = { selecting = false },
        title = { Text("Choose a customer") },
        text = {
            val scroll = rememberScrollState()
            if (app != null) LaunchedEffect(name) { scroll.scrollTo(0) }
            Column(Modifier.verticalScroll(scroll)) {
                Text("Save all entries for one customer, including any hidden by filters. The PDF stays private inside Andromancer.")
                if (app != null) Text("Up to $MAX_ITEMS entries per PDF.")
                choice?.Status()
                if (bill != null) {
                    Text("Grand total for ${bill.customer}  ·  ${bill.total}", modifier = Modifier.padding(vertical = 12.dp))
                }
                CustomerChoices(work, app, customers, selected) { selected = it }
            }
        },
        dismissButton = { TextButton(onClick = { selecting = false }) { Text("Cancel") } },
        confirmButton = {
            Button(enabled = bill != null && reviewed != null && !busy && !work.saving, onClick = {
                if (bill == null || reviewed == null) return@Button
                selecting = false
                busy = true
                saved = null
                viewing = false
                status = ""
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            // Recheck the design, row version, line cap and reviewed contents together.
                            val checked = work.invoiceRows(reviewed, bill.customer)
                            require(pdfContents(definition, checked, bill.customer) == bill) { RECORDS_CHANGED }
                            writeFormPdf(context, definition, checked, bill.customer)
                        }
                        saved = SavedInvoice(file, bill.customer, bill.total)
                        status = "Saved privately as ${file.name}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IllegalArgumentException) {
                        status = RECORDS_CHANGED
                    } catch (_: Exception) {
                        status = "Could not save this PDF. Check available storage and try again."
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Save PDF") }
        }
    )
}

@Composable
private fun CustomerChoices(
    work: Workspace, app: SavedApp?, customers: List<String>, selected: String?, select: (String?) -> Unit,
) {
    val focus = LocalFocusManager.current
    val names = if (app == null) customers else {
        val (search, setSearch) = remember { mutableStateOf("") }
        val (offset, jump) = remember(search) { mutableIntStateOf(0) }
        FieldInput("Search customers", ArgumentType.TEXT, search, true) {
            setSearch(it)
            select(null)
        }
        val read = pageRead(app, search, offset) { work.recipients(app, search.trim(), offset) }
        read.Status()
        val page = read.value
        if (page != null && page.isEmpty()) {
            Text(if (offset == 0) "No matching customers" else "No more customers")
        }
        GroupControls("customers", offset, page?.size, enabled = true) {
            focus.clearFocus()
            select(null)
            jump(it)
        }
        page.orEmpty().take(RECORD_PAGE_SIZE)
    }
    for (customer in names) {
        Row(
            Modifier.fillMaxWidth().selectable(
                selected = customer == selected, role = Role.RadioButton,
                onClick = { focus.clearFocus(); select(customer) }
            ).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = customer == selected, onClick = null)
            Text(customer, Modifier.padding(start = 12.dp))
        }
    }
}

internal data class PdfContents(val customer: String, val lines: List<String>, val total: String)

internal fun pdfContents(definition: Definition, rows: List<Record>, customer: String): PdfContents {
    invoiceIssue(definition)?.let { throw IllegalArgumentException(it) }
    val spec = requireNotNull(definition.form)
    val key = requireNotNull(spec.pdf)
    val product = spec.metrics.single { it.op == "product" }
    val selected = validateData(definition, AppData(records = rows)).records.filter { it[key] == customer }
    require(selected.isNotEmpty()) { "Choose a customer with saved entries." }
    val details = definition.fields.filter { it.name != key }
    val lines = selected.mapIndexed { index, row ->
        buildString {
            appendLine("Item ${index + 1}")
            for (field in details) {
                val label = field.name.replace('_', ' ').replaceFirstChar { it.uppercase() }
                appendLine("$label    ${row.getValue(field.name)}")
            }
            append("Line total    " + metricValue(product, listOf(row)))
        }
    }
    return PdfContents(customer, lines, metricValue(product, selected))
}

internal const val PAGE_WIDTH = 595
internal const val PAGE_HEIGHT = 842
private const val MARGIN = 40
private const val WIDTH = PAGE_WIDTH - MARGIN * 2

private fun paragraph(text: String, size: Float): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size }
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, WIDTH).build()
}

// Render wrapped entries as indivisible blocks. Fail before creating a file if one cannot fit.
internal fun writeFormPdf(context: Context, definition: Definition, rows: List<Record>, customer: String): File {
    val contents = pdfContents(definition, rows, customer)
    val heading = paragraph(definition.title, 20f)
    val recipient = paragraph("Customer    ${contents.customer}", 13f)
    val spec = requireNotNull(definition.form)
    val fractional = spec.metrics.single { it.op == "product" }.args.none { it in spec.whole }
    val note = if (fractional) "\nCalculated before rounding individual line totals." else ""
    val blocks = contents.lines.map { paragraph(it, 11f) } + paragraph("Grand total    ${contents.total}$note", 16f)
    val document = PdfDocument()
    return try {
        var next = 0
        var number = 0
        while (next < blocks.size) {
            val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, ++number).create())
            try {
                val canvas = page.canvas
                canvas.translate(MARGIN.toFloat(), MARGIN.toFloat())
                var space = PAGE_HEIGHT - 2 * MARGIN
                fun draw(text: StaticLayout) {
                    text.draw(canvas)
                    canvas.translate(0f, text.height + 10f)
                    space -= text.height + 10
                }
                draw(heading)
                draw(recipient)
                val first = next
                while (next < blocks.size && blocks[next].height <= space) draw(blocks[next++])
                check(next > first) { "Entry too tall for a page." }
            } finally {
                document.finishPage(page)
            }
        }
        // Fresh names are independent of user input. No document or directory is shared.
        val file = File.createTempFile("report-", ".pdf", context.noBackupFilesDir)
        file.outputStream().use { document.writeTo(it) }
        file
    } finally {
        document.close()
    }
}
