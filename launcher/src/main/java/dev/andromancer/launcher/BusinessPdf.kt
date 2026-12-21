package dev.andromancer.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

internal const val MAX_BUSINESS_PDF_BYTES = 8 * 1024 * 1024

private const val PDF_MARGIN = 46
private const val PDF_WIDTH = PAGE_WIDTH - PDF_MARGIN * 2
private const val PDF_TOP = 44
private const val PDF_BODY_END = 764
private const val PDF_MAX_ROWS = 500
private const val PDF_MAX_FIELD = 300
private const val PDF_LABEL_WIDTH = 208
private const val PDF_COLUMN_GAP = 26
private const val PDF_VALUE_WIDTH = PDF_WIDTH - PDF_LABEL_WIDTH - PDF_COLUMN_GAP
private const val PDF_ROW_PAD = 9
private const val PDF_HERO_PAD = 17
private const val PDF_TOO_LARGE = "This PDF is too large. Choose fewer records or shorter text."

private val pdfInk = Color.rgb(24, 39, 38)
private val pdfTeal = Color.rgb(20, 85, 76)
private val pdfMuted = Color.rgb(69, 92, 88)
private val pdfRule = Color.rgb(211, 226, 222)
private val pdfMint = Color.rgb(232, 245, 241)
private val pdfMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
private val pdfTitle = Typeface.create("serif", Typeface.BOLD)

internal fun renderBusinessPdf(content: PdfContent): ByteArray {
    val drawing = BusinessPdfDrawing(content)
    val document = PdfDocument()
    try {
        repeat(drawing.pageCount) { index ->
            val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, index + 1).create())
            try {
                drawing.draw(page.canvas, index)
            } finally {
                document.finishPage(page)
            }
        }
        val output = BusinessPdfOutput()
        try {
            document.writeTo(output)
        } catch (invalid: IOException) {
            require(!output.exceeded) { PDF_TOO_LARGE }
            throw invalid
        }
        return output.bytes()
    } finally {
        document.close()
    }
}

internal fun previewBusinessPdf(content: PdfContent, index: Int): InvoicePage {
    val drawing = BusinessPdfDrawing(content)
    require(index in 0 until drawing.pageCount) { "Choose a page in this PDF." }
    val image = createBitmap(PAGE_WIDTH * 2, PAGE_HEIGHT * 2)
    val canvas = Canvas(image)
    canvas.scale(2f, 2f)
    drawing.draw(canvas, index)
    return InvoicePage(image, drawing.pageCount)
}

private class BusinessPdfOutput : OutputStream() {
    private val output = ByteArrayOutputStream()
    var exceeded = false
        private set

    override fun write(value: Int) {
        reserve(1)
        output.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        reserve(length)
        output.write(bytes, offset, length)
    }

    private fun reserve(length: Int) {
        if (length > MAX_BUSINESS_PDF_BYTES - output.size()) {
            exceeded = true
            throw IOException(PDF_TOO_LARGE)
        }
    }

    fun bytes(): ByteArray {
        require(!exceeded) { PDF_TOO_LARGE }
        return output.toByteArray()
    }
}

private fun pdfText(value: String, width: Int, size: Float, color: Int, font: Typeface = Typeface.DEFAULT): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        typeface = font
        this.color = color
    }
    return StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
        .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
        }
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setUseLineSpacingFromFallbacks(true)
        .setIncludePad(true)
        .setLineSpacing(1.2f, 1f)
        .build().also { wrapped ->
            require((0 until wrapped.lineCount).all { wrapped.getLineMax(it) <= width + 1f }) {
                "A line in this PDF is too wide. Shorten the text."
            }
        }
}

private fun StaticLayout.at(canvas: Canvas, x: Int, y: Int) {
    canvas.withTranslation(x.toFloat(), y.toFloat()) {
        this@at.draw(this)
    }
}

private class BusinessPdfHeading(content: PdfContent, continued: Boolean) {
    private val business = content.business.takeIf { it.isNotBlank() }?.let {
        pdfText(it, PDF_WIDTH - (if (continued) 96 else 0), 12f, pdfTeal, pdfMedium)
    }
    private val mark = if (continued) pdfText("Continued", 86, 10.5f, pdfMuted, pdfMedium) else null
    private val title = pdfText(content.title, PDF_WIDTH, if (continued) 25f else 35f, pdfInk, pdfTitle)
    private val reference = content.reference.takeIf { it.isNotBlank() }?.let { pdfText(it, PDF_WIDTH, 11.5f, pdfMuted) }
    private val lead = PDF_TOP + 13
    private val titleTop = lead + maxOf(business?.height ?: 0, mark?.height ?: 0) + 4
    private val referenceTop = titleTop + title.height + 5
    val bottom = if (reference == null) titleTop + title.height else referenceTop + reference.height

    fun draw(canvas: Canvas) {
        business?.at(canvas, PDF_MARGIN, lead)
        mark?.at(canvas, PAGE_WIDTH - PDF_MARGIN - 86, lead)
        title.at(canvas, PDF_MARGIN, titleTop)
        reference?.at(canvas, PDF_MARGIN, referenceTop)
    }
}

private data class BusinessPdfRow(val label: StaticLayout, val value: StaticLayout) {
    val height = maxOf(label.height, value.height) + PDF_ROW_PAD * 2
}

private data class BusinessPdfPage(val firstRow: Int, val endRow: Int, val showNote: Boolean)

private class BusinessPdfDrawing(content: PdfContent) {
    init {
        require(content.title.isNotBlank()) { "Name the PDF." }
        require(content.title.length <= 48 && content.business.length <= 48 && content.reference.length <= 220 &&
            content.note.length <= 220 && content.summary.length <= PDF_MAX_FIELD && content.value.length <= PDF_MAX_FIELD &&
            content.rows.size <= PDF_MAX_ROWS && content.rows.all { it.label.length <= PDF_MAX_FIELD && it.value.length <= PDF_MAX_FIELD }) {
            PDF_TOO_LARGE
        }
    }

    private val first = BusinessPdfHeading(content, false)
    private val continued = BusinessPdfHeading(content, true)
    private val summary = content.summary.takeIf(String::isNotBlank)?.let {
        pdfText(it, PDF_WIDTH - 2 * PDF_HERO_PAD, 11f, pdfTeal, pdfMedium)
    }
    private val amount = content.value.takeIf(String::isNotBlank)?.let {
        pdfText(it, PDF_WIDTH - 2 * PDF_HERO_PAD, 29f, pdfInk, pdfMedium)
    }
    private val heroTop = first.bottom + 17
    private val amountGap = if (summary != null && amount != null) 4 else 0
    private val heroHeight = if (summary == null && amount == null) 0
        else 2 * PDF_HERO_PAD + (summary?.height ?: 0) + (amount?.height ?: 0) + amountGap
    private val detailTitle = pdfText("Details", PDF_WIDTH, 12f, pdfTeal, pdfMedium)
    private val detailHeight = detailTitle.height + 9
    private val note = content.note.takeIf(String::isNotBlank)?.let { pdfText(it, PDF_WIDTH, 10.5f, pdfMuted) }
    private val rows = content.rows.map { line ->
        BusinessPdfRow(pdfText(line.label, PDF_LABEL_WIDTH, 11f, pdfInk, pdfMedium),
            pdfText(line.value, PDF_VALUE_WIDTH, 11f, pdfInk)).also {
            require(it.height <= PDF_BODY_END - bodyTop(false) - detailHeight) { "A detail row is too tall for one page." }
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pages = planPages()
    val pageCount get() = pages.size

    private fun bodyTop(firstPage: Boolean) = if (firstPage) heroTop + heroHeight + 17 else continued.bottom + 19

    private fun planPages(): List<BusinessPdfPage> = buildList {
        val firstTop = bodyTop(true)
        val nextTop = bodyTop(false)
        require(firstTop <= PDF_BODY_END && nextTop <= PDF_BODY_END) { PDF_TOO_LARGE }
        var firstRow = 0
        var y = firstTop + detailHeight
        for ((index, row) in rows.withIndex()) {
            if (y + row.height > PDF_BODY_END) {
                add(BusinessPdfPage(firstRow, index, showNote = false))
                firstRow = index
                y = nextTop + detailHeight
            }
            y += row.height
        }
        if (note != null) {
            val noteTop = if (firstRow < rows.size) y + 14 else bodyTop(isEmpty())
            require(note.height + 11 <= PDF_BODY_END - nextTop) { "The note is too tall for one page." }
            if (noteTop + note.height + 11 > PDF_BODY_END) {
                add(BusinessPdfPage(firstRow, rows.size, showNote = false))
                firstRow = rows.size
            }
        }
        add(BusinessPdfPage(firstRow, rows.size, showNote = note != null))
    }

    fun draw(canvas: Canvas, index: Int) {
        canvas.drawColor(Color.WHITE)
        val page = pages[index]
        val initial = index == 0
        line(canvas, PDF_TOP, pdfTeal, 1.6f)
        (if (initial) first else continued).draw(canvas)
        if (initial && heroHeight > 0) {
            paint.color = pdfMint
            canvas.drawRoundRect(PDF_MARGIN.toFloat(), heroTop.toFloat(), (PAGE_WIDTH - PDF_MARGIN).toFloat(),
                (heroTop + heroHeight).toFloat(), 8f, 8f, paint)
            val x = PDF_MARGIN + PDF_HERO_PAD
            val y = heroTop + PDF_HERO_PAD
            summary?.at(canvas, x, y)
            amount?.at(canvas, x, y + (summary?.height ?: 0) + amountGap)
        }
        var y = bodyTop(initial)
        if (page.firstRow < page.endRow) {
            detailTitle.at(canvas, PDF_MARGIN, y)
            y += detailHeight
            line(canvas, y, pdfRule)
            for (row in rows.subList(page.firstRow, page.endRow)) {
                row.label.at(canvas, PDF_MARGIN, y + PDF_ROW_PAD)
                row.value.at(canvas, PDF_MARGIN + PDF_LABEL_WIDTH + PDF_COLUMN_GAP, y + PDF_ROW_PAD)
                y += row.height
                line(canvas, y, pdfRule)
            }
            y += 14
        }
        if (page.showNote) {
            line(canvas, y, pdfRule)
            requireNotNull(note).at(canvas, PDF_MARGIN, y + 11)
        }
        line(canvas, 787, pdfRule)
        paint.color = pdfMuted
        paint.textSize = 10f
        paint.typeface = pdfMedium
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Page ${index + 1} of $pageCount", (PAGE_WIDTH - PDF_MARGIN).toFloat(), 808f, paint)
    }

    private fun line(canvas: Canvas, y: Int, color: Int, stroke: Float = 0.65f) {
        paint.color = color
        paint.strokeWidth = stroke
        canvas.drawLine(PDF_MARGIN.toFloat(), y.toFloat(), (PAGE_WIDTH - PDF_MARGIN).toFloat(), y.toFloat(), paint)
    }
}
