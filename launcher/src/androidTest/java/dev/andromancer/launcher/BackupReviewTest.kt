package dev.andromancer.launcher

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BackupReviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun example() = "example for isolated tests only".toCharArray()

    @Test fun localPickerReceivesOnlyGenericMetadataAndExternalCommandsCannotOpenIt() {
        assertTrue(backupTool("Back up my apps") is BackupTool)
        assertTrue(backupTool("Restore my apps") is BackupTool)
        assertTrue(backupTool("Export my apps to email") is LocalNotice)
        assertTrue(backupTool("Back up my apps to the cloud") is LocalNotice)
        assertNull(backupTool("Open Camera"))
        for (create in listOf(true, false)) {
            val intent = backupDocumentIntent(create)
            assertEquals(if (create) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
            assertNull(intent.data)
            assertNull(intent.clipData)
            assertEquals(0, intent.flags)
            val extras = requireNotNull(intent.extras).keySet()
            if (create) {
                assertEquals(setOf(Intent.EXTRA_LOCAL_ONLY, Intent.EXTRA_TITLE), extras)
                assertTrue(Regex("andromancer-[0-9]{8}-[0-9]{6}[.]amb")
                    .matches(requireNotNull(intent.getStringExtra(Intent.EXTRA_TITLE))))
            } else assertEquals(setOf(Intent.EXTRA_LOCAL_ONLY), extras)
        }
    }

    @Test fun encryptionAndReviewAreReadOnlyAndOnlyReviewedBytesCanBeRestoredOnce() {
        AppStore(context, null).use { db ->
            val original = db.create(localDefinition("Shopping list"))
            val key = db.shortcutFor(original.design())
            val (file, summary) = db.encryptedSnapshot(example())
            assertEquals(1, summary.totalApps)
            assertEquals(listOf(original.definition.title), summary.titles)
            assertFalse(file.toString(Charsets.ISO_8859_1).contains(original.definition.title))
            assertFalse(file.toString(Charsets.ISO_8859_1).contains(key))
            val corrupt = file.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            for (rejected in listOf(corrupt, file.copyOf(60))) {
                assertThrows(IllegalArgumentException::class.java) { RestoreReview.unlock(rejected, example()) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                RestoreReview.unlock(file, "another test input".toCharArray())
            }
            val declined = RestoreReview.unlock(file, example())
            assertEquals(summary, declined.summary)
            declined.revoke()
            assertThrows(IllegalArgumentException::class.java) { declined.restore(db) }
            val approved = RestoreReview.unlock(file, example())
            assertEquals(listOf(original), db.all())
            file.fill(0)
            val restored = approved.restore(db)
            assertEquals(listOf(original.definition.title + " - copy 2"), restored.titles)
            assertThrows(IllegalArgumentException::class.java) { approved.restore(db) }
            assertEquals(2, db.all().size)
            val copy = db.all().single { it.id != original.id }
            assertEquals(original, db.openShortcut(key))
            assertNotEquals(key, db.shortcutFor(copy.design()))
            assertEquals(original.data, copy.data)
        }
    }

    @Test fun authenticationAloneCannotMakeAnInvalidDocumentImportable() {
        AppStore(context, null).use { db ->
            val fake = BackupCipher.seal("""{"format":"invalid","apps":[]}""".toByteArray(), example())
            val error = assertThrows(IllegalArgumentException::class.java) { RestoreReview.unlock(fake, example()) }
            assertEquals(BAD_ARCHIVE, error.message)
            assertTrue(db.designs().isEmpty())
        }
    }
}
