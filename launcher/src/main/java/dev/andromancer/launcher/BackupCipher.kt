package dev.andromancer.launcher

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private val header = "ANDROMA1".toByteArray(Charsets.US_ASCII)
private const val ITERATIONS = 600_000
private const val SALT = 16
private const val NONCE = 12
private const val TAG = 16
private const val PREFIX = 8 + SALT + NONCE
internal const val MAX_BACKUP_BYTES = MAX_ARCHIVE_BYTES + PREFIX + TAG
internal const val UNLOCK_ERROR = "Could not unlock this backup. Check the passphrase and file."
internal const val PASSWORD_HINT = "Use a passphrase of 12–128 characters. Keep it somewhere safe. There is no reset."

/** Version 1 fixes the algorithm and work factor. Authenticate the prefix and the complete payload. */
internal object BackupCipher {
    private val random = SecureRandom()

    private fun cipher(mode: Int, password: CharArray, prefix: ByteArray): Cipher {
        require(password.size in 12..128 && password.any { !it.isWhitespace() }) { PASSWORD_HINT }
        val salt = prefix.copyOfRange(header.size, header.size + SALT)
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, prefix, header.size + SALT, NONCE))
                updateAAD(prefix)
            }
        } finally { key.fill(0) }
    }

    fun seal(data: ByteArray, passphrase: CharArray): ByteArray {
        require(data.size in 1..MAX_ARCHIVE_BYTES) { BAD_ARCHIVE }
        val prefix = ByteArray(PREFIX).also(random::nextBytes)
        header.copyInto(prefix)
        try {
            return prefix + cipher(Cipher.ENCRYPT_MODE, passphrase, prefix).doFinal(data)
        } catch (_: GeneralSecurityException) {
            throw IllegalStateException("Encryption is unavailable.")
        }
    }

    fun open(file: ByteArray, passphrase: CharArray): ByteArray {
        require(file.size in PREFIX + TAG + 1..MAX_BACKUP_BYTES &&
            file.copyOfRange(0, header.size).contentEquals(header)) { UNLOCK_ERROR }
        return try {
            cipher(Cipher.DECRYPT_MODE, passphrase, file.copyOfRange(0, PREFIX))
                .doFinal(file, PREFIX, file.size - PREFIX)
        } catch (_: GeneralSecurityException) {
            throw IllegalArgumentException(UNLOCK_ERROR)
        }
    }

    fun read(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val part = ByteArray(8192)
        while (true) {
            val count = input.read(part)
            if (count == -1) break
            require(count > 0 && out.size() + count <= MAX_BACKUP_BYTES) { BAD_ARCHIVE }
            out.write(part, 0, count)
        }
        require(out.size() > PREFIX + TAG) { UNLOCK_ERROR }
        return out.toByteArray()
    }
}

/** No unverified plaintext is parsed. A pending restore is never stored on disk. */
internal class RestoreReview private constructor(private var data: ByteArray?, val summary: ArchiveSummary) {
    @Synchronized fun revoke() {
        data?.fill(0)
        data = null
    }

    fun restore(store: AppStore): ArchiveSummary {
        val bytes = synchronized(this) {
            requireNotNull(data) { "Choose the file and review it again." }.also { data = null }
        }
        return try { store.restoreArchive(bytes) } finally { bytes.fill(0) }
    }

    companion object {
        fun unlock(file: ByteArray, passphrase: CharArray): RestoreReview {
            val bytes = BackupCipher.open(file, passphrase)
            return try {
                RestoreReview(bytes, inspectArchive(bytes))
            } catch (failure: Throwable) {
                bytes.fill(0)
                throw failure
            }
        }
    }
}

internal fun AppStore.encryptedSnapshot(passphrase: CharArray): Pair<ByteArray, ArchiveSummary> {
    val bytes = exportArchive()
    return try {
        val summary = inspectArchive(bytes)
        require(summary.totalApps > 0) { "Save at least one app before making a backup." }
        BackupCipher.seal(bytes, passphrase) to summary
    } finally { bytes.fill(0) }
}
