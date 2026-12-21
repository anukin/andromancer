package dev.andromancer.launcher

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import org.junit.Assert.*
import org.junit.Test

class BusinessPdfTest {
    private val content = PdfContent("Invoice", "Aster Studio", "Invoice at Cedar · 2026-04-08", "Invoice total", "84.50",
        listOf(PdfLine("Client", "Crème Studio"), PdfLine("Service", "Consultation"),
            PdfLine("Amount due", "64.50"), PdfLine("Payments received", "20.00")), "Recorded in the local ledger.")

    private fun <T> inspect(bytes: ByteArray, verify: (PdfRenderer) -> T): T {
        assertEquals("%PDF-", String(bytes, 0, 5, Charsets.US_ASCII))
        assertTrue(bytes.size <= MAX_BUSINESS_PDF_BYTES)
        val descriptor = Os.memfd_create("business-pdf-test", OsConstants.MFD_CLOEXEC)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(descriptor)).use { it.write(bytes) }
            Os.lseek(descriptor, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.dup(descriptor).use { PdfRenderer(it).use(verify) }
        } finally {
            Os.close(descriptor)
        }
    }

    private fun PdfRenderer.raster(index: Int): Bitmap = openPage(index).use { page ->
        assertEquals(PAGE_WIDTH, page.width)
        assertEquals(PAGE_HEIGHT, page.height)
        Bitmap.createBitmap(PAGE_WIDTH * 2, PAGE_HEIGHT * 2, Bitmap.Config.ARGB_8888).also { image ->
            image.eraseColor(Color.WHITE)
            page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    private fun inkInDetails(image: Bitmap): Int {
        var samples = 0
        for (y in 275 * 2 until 744 * 2 step 3) for (x in 47 * 2 until 548 * 2 step 3) {
            val pixel = image.getPixel(x, y)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) < 245) samples++
        }
        return samples
    }

    @Test fun eachDocumentKindRendersAReadableA4PageWithTheSamePreviewExtent() {
        val titles = listOf("Invoice", "Payment receipt", "Refund receipt", "Dashboard report", "Invoice report")
        for (title in titles) {
            val draft = content.copy(title = title)
            val preview = previewBusinessPdf(draft, 0)
            try {
                inspect(renderBusinessPdf(draft)) { pdf ->
                    assertEquals(1, pdf.pageCount)
                    assertEquals(pdf.pageCount, preview.count)
                    assertEquals(PAGE_WIDTH * 2, preview.image.width)
                    assertEquals(PAGE_HEIGHT * 2, preview.image.height)
                    val rendered = pdf.raster(0)
                    try {
                        assertTrue(inkInDetails(preview.image) > 60)
                        assertTrue(inkInDetails(rendered) > 60)
                        assertEquals(Color.WHITE, rendered.getPixel(12, 620))
                        assertEquals(Color.WHITE, rendered.getPixel(rendered.width - 13, 620))
                    } finally {
                        rendered.recycle()
                    }
                }
            } finally {
                preview.image.recycle()
            }
        }
    }

    @Test fun unicodeAndUnbrokenLinesWrapAndTheFinalRowKeepsItsTail() {
        val rows = List(8) { index ->
            PdfLine("$index ${"原".repeat(235)}\nEND", "${"naïve".repeat(49)} · 東京 · دواء · ภาษาไทย")
        }
        val draft = content.copy(title = "Dashboard report", rows = rows, note = "Résumé · 終わり · تقرير")
        val changed = draft.copy(rows = rows.dropLast(1) + rows.last().copy(label = rows.last().label.replace("END", "FIN")))
        val firstPreview = previewBusinessPdf(draft, 0)
        val lastPreview = previewBusinessPdf(draft, firstPreview.count - 1)
        try {
            assertTrue(firstPreview.count >= 2)
            assertEquals(firstPreview.count, lastPreview.count)
            assertTrue(inkInDetails(lastPreview.image) > 60)
            inspect(renderBusinessPdf(draft)) { pdf ->
                assertEquals(firstPreview.count, pdf.pageCount)
                inspect(renderBusinessPdf(changed)) { update ->
                    assertEquals(pdf.pageCount, update.pageCount)
                    val firstPage = pdf.raster(0)
                    val firstUpdate = update.raster(0)
                    val lastPage = pdf.raster(pdf.pageCount - 1)
                    val lastUpdate = update.raster(update.pageCount - 1)
                    try {
                        assertTrue(firstPage.sameAs(firstUpdate))
                        assertFalse(lastPage.sameAs(lastUpdate))
                        assertTrue(inkInDetails(lastPage) > 60)
                    } finally {
                        firstPage.recycle()
                        firstUpdate.recycle()
                        lastPage.recycle()
                        lastUpdate.recycle()
                    }
                }
            }
        } finally {
            firstPreview.image.recycle()
            lastPreview.image.recycle()
        }
    }

    @Test fun invalidPageIndexesAndOversizedRowsFailInBothOutputs() {
        assertThrows(IllegalArgumentException::class.java) { previewBusinessPdf(content, -1) }
        assertThrows(IllegalArgumentException::class.java) { previewBusinessPdf(content, 1) }
        for (invalid in listOf(content.copy(rows = List(501) { PdfLine("Line", "0.00") }),
            content.copy(rows = listOf(PdfLine("Row", "x".repeat(301)))),
            content.copy(rows = listOf(PdfLine("Row", "x\n".repeat(145)))),
            content.copy(reference = "x".repeat(221)), content.copy(note = "x".repeat(221)))) {
            assertThrows(IllegalArgumentException::class.java) { renderBusinessPdf(invalid) }
            assertThrows(IllegalArgumentException::class.java) { previewBusinessPdf(invalid, 0) }
        }
    }
}
