package dev.andromancer.launcher

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException

internal fun backupTool(text: String): LocalTool? {
    val command = text.trim().lowercase().trimEnd('?', '.', '!')
    return when (command) {
        "backups", "show backups", "back up my apps", "backup my apps", "export my apps",
        "restore my apps", "restore a backup", "import my apps" -> BackupTool()
        else -> if (Regex("""^(?:back up|backup|restore my apps|export my apps|import my apps)\b""").containsMatchIn(command))
            LocalNotice("Local backups", "Choose a local file in Backups. No files are sent automatically.")
        else null
    }
}

internal fun backupDocumentIntent(create: Boolean): Intent {
    val action = if (create) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
    return Intent(action).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        type = if (create) "application/octet-stream" else "*/*"
        if (create) {
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss"))
            putExtra(Intent.EXTRA_TITLE, "andromancer-$stamp.amb")
        }
    }
}

private inline fun <T> documentAccess(read: () -> T): T {
    try {
        return read()
    } catch (stop: CancellationException) {
        throw stop
    } catch (_: IOException) {
        throw IllegalArgumentException("Couldn’t access the selected file. Choose local storage with enough space.")
    } catch (_: SecurityException) {
        throw IllegalArgumentException("Access to the selected file expired. Choose it again.")
    } catch (bad: IllegalArgumentException) {
        if (bad.message == BAD_ARCHIVE || bad.message == UNLOCK_ERROR) throw bad
        throw IllegalArgumentException("Couldn’t open the selected local file.")
    } catch (_: RuntimeException) {
        throw IllegalArgumentException("The file provider is unavailable.")
    }
}

private enum class BackupPage { HOME, NEW, CHOOSE, SAVED, UNLOCK, REVIEW, RESTORED }

internal class BackupTool : LocalTool {
    private var page by mutableStateOf(BackupPage.HOME)
    private var ciphertext: ByteArray? = null
    private var input: Uri? = null
    private var preview by mutableStateOf<RestoreReview?>(null)
    private var summary by mutableStateOf<ArchiveSummary?>(null)
    var choosing by mutableStateOf(false)
        private set
    private var problem by mutableStateOf<String?>(null)
    private var disposed = false

    override fun dispose() {
        disposed = true
        preview?.revoke()
        preview = null
        ciphertext = null
        input = null
        summary = null
        choosing = false
    }

    private fun selected(work: Workspace, context: Context, uri: Uri?) {
        if (!choosing || disposed || work.tool !== this) return
        choosing = false
        problem = null
        if (uri == null) return
        if (uri.scheme != "content" || uri.authority.isNullOrBlank()) {
            problem = "Choose a local document."
            return
        }
        if (page == BackupPage.HOME) {
            input = uri
            page = BackupPage.UNLOCK
            return
        }
        if (page != BackupPage.CHOOSE) return
        val data = ciphertext ?: return
        work.toolAccess(this, {
            documentAccess {
                val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                stream.use { it.write(data) }
                // A provider can accept a write and still leave a truncated document.
                val check = context.contentResolver.openInputStream(uri) ?: throw IOException()
                if (!check.use { BackupCipher.read(it) }.contentEquals(data)) throw IOException()
            }
        }) {
            ciphertext = null
            page = BackupPage.SAVED
        }
    }

    @Composable override fun Screen(work: Workspace) {
        val owner = this
        val context = LocalContext.current
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            selected(work, context, result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
        }
        val enabled = !work.saving && !choosing
        fun choose(create: Boolean) {
            if (!enabled || choosing || work.tool !== owner) return
            problem = null
            choosing = true
            try { picker.launch(backupDocumentIntent(create)) }
            catch (_: RuntimeException) {
                choosing = false
                problem = "Android couldn’t open the document picker."
            }
        }
        val home = { work.showTool(BackupTool()) }
        val close = { work.showTool(null) }
        val issue = problem ?: work.error
        when (page) {
            BackupPage.HOME -> ToolPage("Backups", work, issue = issue) {
                ToolCard {
                    Text("Keep a local copy", color = Mint)
                    Text("Includes all your saved apps, design history, records, client notes, appointments and workflows.", color = White)
                    Text("Model files, preferences, schedules, active timers and Home access stay on this device.", color = Soft)
                }
                Text("Choose local storage in Android’s file picker. Anyone with the file and passphrase can read the copy.", color = Soft)
                ToolButton("Make encrypted backup", enabled, true) { page = BackupPage.NEW }
                ToolButton("Restore from file", enabled) { choose(false) }
            }
            BackupPage.NEW, BackupPage.UNLOCK -> {
                val create = page == BackupPage.NEW
                ToolPage(if (create) "Protect your backup" else "Unlock backup", work, home, issue) {
                    KeyEntry(create, enabled) { password ->
                        if (create) work.toolAccess(owner, {
                            try { work.store.encryptedSnapshot(password) } finally { password.fill(0.toChar()) }
                        }) { (file, stats) ->
                            ciphertext = file
                            summary = stats
                            page = BackupPage.CHOOSE
                        } else {
                            val uri = input ?: return@KeyEntry
                            work.toolAccess(owner, {
                                try {
                                    val file = documentAccess {
                                        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException()
                                        stream.use(BackupCipher::read)
                                    }
                                    RestoreReview.unlock(file, password)
                                } finally { password.fill(0.toChar()) }
                            }) { review ->
                                input = null
                                preview = review
                                page = BackupPage.REVIEW
                            }
                        }
                    }
                }
            }
            BackupPage.CHOOSE -> ToolPage("Save encrypted file", work, home, issue) {
                BackupDetails(requireNotNull(summary))
                Text("Choose a new local file. Keep the passphrase separate from this encrypted copy.", color = Soft)
                ToolButton("Choose save location", enabled, true) { choose(true) }
            }
            BackupPage.SAVED -> ToolPage("Backup saved", work) {
                Text("The file was read back and matched the encrypted copy. Keep your passphrase separate.", color = Mint)
                BackupDetails(requireNotNull(summary))
                ToolButton("Done", primary = true, click = close)
            }
            BackupPage.REVIEW -> {
                val review = preview ?: return
                ToolPage("Review restore", work, home) {
                    Text("Restore as new apps. Existing apps keep their records. Matching names get a copy number.", color = Mint)
                    BackupDetails(review.summary)
                    Text("Andromancer checks the combined library size on this device. Preferences, schedules and Home access stay unchanged.", color = Soft)
                    if (work.error == null) ToolButton("Restore as copies", enabled, true) {
                        if (preview === review) work.restoreCopies(owner, review)
                    }
                    ToolButton("Cancel restore", enabled, click = home)
                }
            }
            BackupPage.RESTORED -> ToolPage("Copies restored", work) {
                Text("Existing apps were kept.", color = Mint)
                BackupDetails(requireNotNull(summary))
                ToolButton("Done", primary = true, click = close)
            }
        }
    }

    fun restored(result: ArchiveSummary) {
        preview = null
        summary = result
        page = BackupPage.RESTORED
    }
}

@Composable private fun BackupDetails(summary: ArchiveSummary) {
    ToolCard {
        Text("${summary.totalApps} saved apps", color = Mint)
        Text("${summary.entries} entries · " + if (summary.workflows == 1) "1 workflow" else "${summary.workflows} workflows", color = White)
        Text("${summary.people} profiles · ${summary.visits} appointments", color = White)
        if (summary.linkedParents != 0 || summary.linkedChildren != 0) {
            fun count(value: Int, group: String) = "$value $group " + if (value == 1) "record" else "records"
            Text(count(summary.linkedParents, "parent") + " · " + count(summary.linkedChildren, "child"), color = White)
            if (summary.linkedDetails > 0) Text(count(summary.linkedDetails, "third-screen"), color = White)
        }
        if (summary.related > 0) Text("${summary.related} related-screen records", color = White)
        if (summary.payments > 0) Text("${summary.payments} payment events", color = White)
        if (summary.stockMoves > 0)
            Text("${summary.stockMoves} stock movements · ${summary.reorderLevels} reorder levels", color = White)
        Text(summary.titles.joinToString("\n"), color = Soft)
    }
}

@Composable private fun KeyEntry(create: Boolean, enabled: Boolean, submit: (CharArray) -> Unit) {
    val context = LocalContext.current
    DisposableEffect(context) {
        val window = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val secure = window?.attributes?.flags?.and(flag) == flag
        if (!secure) window?.addFlags(flag)
        onDispose { if (!secure) window?.clearFlags(flag) }
    }
    // Intentionally omit the saveable state holder. A recreated activity must ask again.
    var key by remember { mutableStateOf(TextFieldState()) }
    var confirmation by remember { mutableStateOf(TextFieldState()) }
    val match = key.text.contentEquals(confirmation.text)
    val valid = key.text.length in 12..128 && key.text.isNotBlank() && (!create || match)
    Text(if (create) PASSWORD_HINT else "Enter the passphrase used to protect this file. Nothing is restored until you review it.", color = Soft)
    @Composable fun Hidden(label: String, value: TextFieldState) {
        OutlinedSecureTextField(state = value, label = { Text(label) }, enabled = enabled,
            textObfuscationMode = TextObfuscationMode.Hidden,
            inputTransformation = InputTransformation {
                if (length > 128 || asCharSequence().any(Char::isISOControl)) revertAllChanges()
            }, modifier = Modifier.fillMaxWidth().semantics {
                // A password flag and visual masking alone can still publish the raw edit buffer.
                password()
                val hidden = AnnotatedString("•".repeat(value.text.length))
                editableText = hidden
                inputText = hidden
            })
    }
    Hidden("Passphrase", key)
    if (create) {
        Hidden("Repeat passphrase", confirmation)
        if (confirmation.text.isNotEmpty() && !match) Text("Passphrases don’t match.", color = Soft)
    }
    ToolButton(if (create) "Encrypt copy" else "Unlock and review", enabled && valid, true) {
        val secret = CharArray(key.text.length) { key.text[it] }
        key = TextFieldState()
        confirmation = TextFieldState()
        submit(secret)
    }
}
