package dev.andromancer.launcher

import android.content.Intent
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class BusinessPdfDestinationTest {
    private val uri = Uri.parse("content://example.documents/document/42")
    private val pdf = "%PDF-1.4\nsynthetic".toByteArray()
    private val packageName = "dev.andromancer.launcher.personal"

    @Test fun chooserUsesGenericPdfNameAndLocalDocumentHint() {
        val intent = businessPdfIntent()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("application/pdf", intent.type)
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertTrue(intent.getStringExtra(Intent.EXTRA_TITLE)!!.matches(Regex("andromancer-[0-9]{8}-[0-9]{6}\\.pdf")))
    }

    @Test fun rejectsInvalidDestinationsAndPayloadBeforeOpeningStreams() {
        val invalid = listOf("file:///tmp/a.pdf", "content:///missing", "content://$packageName/document/a",
            "content://$packageName.provider/document/a", "content://10@example.documents/document/a")
        var opens = 0
        fun invoke(target: Uri, bytes: ByteArray, own: Boolean = false) = writeBusinessPdfStreams(
            target, bytes, packageName, { own }, { opens++; ByteArrayOutputStream() },
            { opens++; ByteArrayInputStream(bytes) })
        for (target in invalid) assertThrows(IllegalArgumentException::class.java) { invoke(Uri.parse(target), pdf) }
        assertThrows(IllegalArgumentException::class.java) { invoke(uri, pdf, true) }
        assertThrows(IllegalArgumentException::class.java) { invoke(uri, byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { invoke(uri, "not pdf".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { invoke(uri, ByteArray(MAX_BUSINESS_PDF_BYTES + 1)) }
        assertEquals(0, opens)
    }

    @Test fun exactReadbackSucceedsAndTruncatedExtraOrDifferentBytesFail() {
        val sink = ByteArrayOutputStream()
        writeBusinessPdfStreams(uri, pdf, packageName, { false }, { sink }, { ByteArrayInputStream(sink.toByteArray()) })
        assertArrayEquals(pdf, sink.toByteArray())
        val variants = listOf(pdf.dropLast(1).toByteArray(), pdf + byteArrayOf(0), pdf.copyOf().also { it[6] = 0 })
        for (result in variants) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                writeBusinessPdfStreams(uri, pdf, packageName, { false }, { ByteArrayOutputStream() }, { ByteArrayInputStream(result) })
            }
            assertTrue(error.message!!.contains("may be incomplete"))
            assertFalse(error.message!!.contains("example.documents"))
        }
    }

    @Test fun providerDenialWriteFailureAndReadFailureAreSanitized() {
        val denial = assertThrows(IllegalArgumentException::class.java) {
            writeBusinessPdfStreams(uri, pdf, packageName, { throw SecurityException("secret authority") },
                { fail("opened"); null }, { fail("opened"); null })
        }
        assertFalse(denial.message!!.contains("secret"))
        val failing = object : OutputStream() { override fun write(b: Int) { throw IOException("secret path") } }
        val error = assertThrows(IllegalArgumentException::class.java) {
            writeBusinessPdfStreams(uri, pdf, packageName, { false }, { failing }, { fail("read"); null })
        }
        assertTrue(error.message!!.contains("may be incomplete"))
        assertFalse(error.message!!.contains("secret"))
        assertThrows(IllegalArgumentException::class.java) {
            writeBusinessPdfStreams(uri, pdf, packageName, { false }, { ByteArrayOutputStream() }, { throw SecurityException("secret") })
        }
    }

    @Test fun cancellationIsNotReportedAsProviderFailure() {
        assertThrows(CancellationException::class.java) {
            writeBusinessPdfStreams(uri, pdf, packageName, { false }, { throw CancellationException() }, { null })
        }
    }
}
