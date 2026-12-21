package dev.andromancer.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal fun businessPdfIntent(): Intent {
    val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
    return Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/pdf")
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .putExtra(Intent.EXTRA_TITLE, "andromancer-$name.pdf")
}

/** The document picker grants the URI; no URI or document content is included in errors. */
internal fun writeBusinessPdf(context: Context, uri: Uri, bytes: ByteArray) {
    val app = context.applicationContext
    val resolver = app.contentResolver
    writeBusinessPdfStreams(uri, bytes, app.packageName,
        { authority -> app.packageManager.resolveContentProvider(authority, 0)?.packageName == app.packageName },
        { resolver.openOutputStream(uri, "wt") }, { resolver.openInputStream(uri) })
}

/** Injectable streams allow verification of failure paths without accessing a document provider. */
internal fun writeBusinessPdfStreams(
    uri: Uri, bytes: ByteArray, packageName: String, ownProvider: (String) -> Boolean,
    openOutput: () -> OutputStream?, openInput: () -> InputStream?,
) {
    val authority = uri.authority
    require(uri.scheme == "content" && !authority.isNullOrBlank() && '@' !in authority &&
        authority.none(Char::isWhitespace) && uri.toString().isNotBlank() &&
        !authority.equals(packageName, true) && !authority.startsWith("$packageName.", true)) {
        "Choose a local document destination."
    }
    require(bytes.size in 5..MAX_BUSINESS_PDF_BYTES) { "The PDF is invalid or too large." }
    val expected = bytes.copyOf()
    require(expected[0] == 0x25.toByte() && expected[1] == 0x50.toByte() && expected[2] == 0x44.toByte() &&
        expected[3] == 0x46.toByte() && expected[4] == 0x2d.toByte()) { "The PDF is invalid or too large." }
    try {
        require(!ownProvider(authority)) { "Choose a local document destination." }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw IllegalArgumentException("Choose a local document destination.")
    }
    try {
        val output = openOutput() ?: error("No output")
        output.use { it.write(expected) }
        val input = openInput() ?: error("No input")
        input.use { stream ->
            val buffer = ByteArray(8192)
            var offset = 0
            while (offset < expected.size) {
                val n = stream.read(buffer, 0, minOf(buffer.size, expected.size - offset))
                if (n < 0) error("Short document")
                if (n == 0) {
                    val byte = stream.read()
                    if (byte < 0 || byte != (expected[offset].toInt() and 0xff)) error("Different document")
                    offset++
                } else {
                    for (i in 0 until n) if (buffer[i] != expected[offset + i]) error("Different document")
                    offset += n
                }
            }
            if (stream.read() != -1) error("Long document")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw IllegalArgumentException("Could not verify the saved PDF. The file may be incomplete.")
    }
}
