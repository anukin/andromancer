package dev.andromancer.launcher

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

private fun open(file: File) = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))

internal fun renderTestPage(file: File): Bitmap = open(file).use { pdf ->
    assertEquals(1, pdf.pageCount)
    pdf.openPage(0).use { page ->
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap
    }
}

class FormPdfTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = parseForm(
        "Orders|log|customer:text,item:text,qty:whole,price:decimal|product(qty,price)|pdf(customer)"
    )

    private fun row(customer: String, item: String, qty: String = "2.00", price: String = "12.50") =
        mapOf("customer" to customer, "item" to item, "qty" to qty, "price" to price)

    @Test fun exactCustomerOnlyWithTotalsAndSeparatePrivateFiles() {
        val selected = listOf(row("Demo", "Paper"), row("Demo", "Ink", "3.00", "3.25"))
        val mixed = selected + listOf(row("demo", "Secret item"))
        val contents = pdfContents(design, mixed, "Demo")
        assertEquals("Demo", contents.customer)
        assertEquals("34.75", contents.total)
        assertEquals(2, contents.lines.size)
        assertTrue(contents.lines.first().contains("Paper"))
        assertTrue(contents.lines.first().contains("25.00"))
        assertTrue(contents.lines.last().contains("Ink"))
        assertTrue(contents.lines.last().contains("9.75"))
        assertFalse(contents.lines.joinToString().contains("Secret item"))

        val first = writeFormPdf(context, design, mixed, "Demo")
        val before = first.readBytes()
        assertEquals("%PDF-", String(before, 0, 5, Charsets.US_ASCII))
        assertEquals(context.noBackupFilesDir, first.parentFile)
        assertTrue(first.name.endsWith(".pdf"))
        val second = writeFormPdf(context, design, selected, "Demo")
        assertNotEquals(first, second)
        assertArrayEquals(before, first.readBytes())

        val rendered = renderTestPage(first)
        val blank = Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888)
        blank.eraseColor(Color.WHITE)
        assertFalse(rendered.sameAs(blank))
        assertTrue(rendered.sameAs(renderTestPage(second)))
    }

    @Test fun longEntriesSpanPagesAndUnsafeSelectionsAreRejected() {
        val item = "X".repeat(MAX_ITEM_LENGTH - 4) + "Tail"
        val rows = List(20) { row("Demo", item) }
        val contents = pdfContents(design, rows, "Demo")
        assertEquals(20, contents.lines.size)
        assertTrue(contents.lines.all { it.contains(item) })
        assertEquals("500.00", contents.total)
        open(writeFormPdf(context, design, rows, "Demo")).use { pdf ->
            assertTrue(pdf.pageCount in 2..(rows.size + 1))
        }

        assertThrows(IllegalArgumentException::class.java) {
            writeFormPdf(context, design, rows, "Missing")
        }
        assertThrows(IllegalArgumentException::class.java) {
            writeFormPdf(context, design, List(MAX_ITEMS + 1) { rows.first() }, "Demo")
        }
    }

    @Test fun viewerReadsTheRequestedPrivatePageAndRejectsOtherLocations() {
        val rows = List(24) { n -> row("Demo", "Entry $n " + "M".repeat(92)) }
        val file = writeFormPdf(context, design, rows, "Demo")
        val first = renderInvoicePage(context, file, 0)
        assertTrue(first.count > 1)
        assertEquals(PAGE_WIDTH * 2, first.image.width)
        assertEquals(PAGE_HEIGHT * 2, first.image.height)
        val last = renderInvoicePage(context, file, first.count - 1)
        assertEquals(first.count, last.count)
        assertFalse(first.image.sameAs(last.image))
        assertTrue(first.image.sameAs(renderInvoicePage(context, file, 0).image))
        assertThrows(IllegalArgumentException::class.java) { renderInvoicePage(context, file, -1) }
        assertThrows(IllegalArgumentException::class.java) { renderInvoicePage(context, file, first.count) }
        val outside = File.createTempFile("report-", ".pdf", context.cacheDir)
        outside.writeBytes(file.readBytes())
        assertArrayEquals(file.readBytes(), outside.readBytes())
        assertThrows(IllegalArgumentException::class.java) { renderInvoicePage(context, outside, 0) }
        val alias = File(context.noBackupFilesDir, "../cache/" + outside.name)
        assertEquals(outside.canonicalFile, alias.canonicalFile)
        assertThrows(IllegalArgumentException::class.java) { renderInvoicePage(context, alias, 0) }
    }
}
