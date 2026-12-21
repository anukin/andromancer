package dev.andromancer.launcher

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class BackupCipherTest {
    private fun phrase() = "synthetic test phrase only 🟢".toCharArray()
    private val sample = "Private values from an example app in a test".toByteArray()

    @Test fun freshFilesRoundTripWithoutExposingTheOriginalValues() {
        val first = BackupCipher.seal(sample, phrase())
        val second = BackupCipher.seal(sample, phrase())
        assertFalse(first.contentEquals(second))
        assertFalse(first.copyOfRange(8, 24).contentEquals(second.copyOfRange(8, 24)))
        assertFalse(first.copyOfRange(24, 36).contentEquals(second.copyOfRange(24, 36)))
        assertFalse(first.toString(Charsets.ISO_8859_1).contains("Private values"))
        val file = BackupCipher.read(ByteArrayInputStream(first))
        assertArrayEquals(first, file)
        assertArrayEquals(sample, BackupCipher.open(file, phrase()))
        assertArrayEquals(sample, BackupCipher.open(second, phrase()))
    }

    @Test fun wrongPassphraseHeaderSaltNonceCiphertextAndTagAllFail() {
        val file = BackupCipher.seal(sample, phrase())
        fun refused(file: ByteArray, password: CharArray = phrase()) {
            val failure = assertThrows(IllegalArgumentException::class.java) { BackupCipher.open(file, password) }
            assertEquals(UNLOCK_ERROR, failure.message)
        }
        refused(file, "different synthetic example".toCharArray())
        for (index in listOf(0, 7, 8, 24, 36, file.lastIndex)) {
            refused(file.copyOf().apply { this[index] = (this[index].toInt() xor 1).toByte() })
        }
        refused(file.copyOf(36))
        refused(file.copyOf(file.size - 1))
        refused(file + 0.toByte())
        assertArrayEquals(sample, BackupCipher.open(file, phrase()))
    }

    @Test fun refuseInvalidPassphrasesAndLimitEvenUnknownLengthStreams() {
        for (input in listOf("", "a".repeat(11), " ".repeat(12), "z".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java) { BackupCipher.seal(sample, input.toCharArray()) }
        }
        val unlimited = object : InputStream() {
            override fun read() = 1
            override fun read(buffer: ByteArray, offset: Int, count: Int): Int = count
        }
        assertThrows(IllegalArgumentException::class.java) { BackupCipher.read(unlimited) }
        assertThrows(IllegalArgumentException::class.java) { BackupCipher.read(ByteArrayInputStream(sample)) }
        assertThrows(IllegalArgumentException::class.java) { BackupCipher.seal(byteArrayOf(), phrase()) }
    }
}
