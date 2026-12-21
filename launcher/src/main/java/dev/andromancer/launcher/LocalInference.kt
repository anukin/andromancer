package dev.andromancer.launcher

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class PhoneModel(val label: String, val filename: String, val size: Long, val sha: String) {
    DROID("DroidSenior 7B", "droidsenior.gguf", 4_683_075_232L,
        "c845ca47ae3b2c6e61969b279e6ae7f04622b27d66e6e1a0d32fc79679b59e14"),
    QWEN3("Qwen3 8B", "qwen3-8b.gguf", 5_225_374_496L,
        "a3de86cd1c132c822487ededd47a324c50491393e6565cd14bafa40d0b8e686f");

    companion object {
        val enabled: List<PhoneModel> = if (BuildConfig.QWEN_TRIAL) entries else listOf(DROID)
    }

    val sizeLabel get() = String.format(Locale.ROOT, "%.2f GB", size / 1e9)
    val importBytes get() = size + 512L * 1024 * 1024
    val spaceLabel get() = String.format(Locale.ROOT, "%.1f GB", kotlin.math.ceil(importBytes / 1e8) / 10)

    fun file(context: Context): File {
        require(this in enabled) { "This build does not include $label." }
        return File(context.filesDir, filename)
    }

    // Qwen can use a smaller reference for specific capabilities.
    // Keep DroidSenior's measured prompt unchanged.
    fun customDesignPrompt(message: String): String = when (this) {
        DROID -> formPrompt(message, PHONE_FORM_INSTRUCTIONS)
        QWEN3 -> formPrompt(message, phoneCatalogInstructions(message))
    }

    // Qwen3's non-thinking template closes an empty reasoning block before constrained output.
    fun assistantPrompt(prompt: String): String = when (this) {
        DROID -> prompt
        QWEN3 -> prompt + "<think>\n\n</think>\n\n"
    }
}

// Fixed grammar, independent of user text. Output still passes through the strict design parser.
internal val designGrammar = """
root ::= "{\"version\":1,\"kind\":\"" (counter | list) ",\"permissions\":[]}"
counter ::= "counter" body "[\"increment\"" (",\"undo\"")? "]"
list ::= "list" body "[\"append\"" (",\"remove\"")? "]"
body ::= "\",\"title\":\"" [A-Za-z0-9] [A-Za-z0-9 '-]{0,47} "\",\"layout\":\"" ("comfortable" | "compact") "\",\"actions\":"
""".trimIndent()

internal fun designPrompt(request: String, previous: Definition?): String {
    require(request.isNotBlank() && request.length <= 512 && "<|" !in request && "|>" !in request) {
        "Enter a short plain text request."
    }
    require(previous == null || previous.kind in setOf("counter", "list")) {
        "Phone models currently edit counters and lists. Use On device for trackers."
    }
    val before = previous?.let { encodeDefinition(it) } ?: "none"
    require("<|" !in before && "|>" !in before) { "Use On device for this design." }
    return """<|im_start|>system
Design a counter or list. Output only a JSON app definition. Use the short app name in Title Case.
Default layout is comfortable. For counters use ["increment"]. Add "undo" only if requested.
For lists use ["append"]. Add "remove" only if requested. When editing keep all other fields unchanged.
Example request: Make a Step Counter
{"version":1,"kind":"counter","title":"Step Counter","layout":"comfortable","actions":["increment"],"permissions":[]}
Example request: Make a Book List
{"version":1,"kind":"list","title":"Book List","layout":"comfortable","actions":["append"],"permissions":[]}<|im_end|>
<|im_start|>user
Previous design: $before
Request: $request<|im_end|>
<|im_start|>assistant
"""
}

// Conservative admission check for the mapped weights, working buffers and UI.
internal fun checkMemory(low: Boolean, available: Long, size: Long) {
    require(!low && available >= size + 512L * 1024 * 1024) {
        "Low memory. Close other apps or switch to On device."
    }
}

/**
 * The native grammar cannot decline a prompt. Check the requested capability before
 * generation and its meaning afterwards. PhoneTrials still measures the raw model.
 */
internal suspend fun phoneProposal(
    request: String, previous: Definition?, generate: suspend () -> Definition,
): Definition {
    val expected = localDefinition(request, previous)
    if (expected.kind == "records" || expected.appointments != null) return expected
    val draft = validateDefinition(generate(), previous)
    val matches = if (previous == null) {
        draft.kind == expected.kind && draft.title.equals(expected.title, ignoreCase = true) &&
            draft.actions == expected.actions
    } else draft == expected
    require(matches) { "The model missed your request. Switch to On device to use the built-in design." }
    return draft
}

internal object LocalInference {
    private val lock = Mutex()
    private val ids = AtomicLong()
    private val epoch = AtomicLong()
    private val cleaner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var active: InstructionLease? = null
    private var expiry: Job? = null
    val available by lazy {
        try {
            System.loadLibrary("andromancer")
            engineVersion() == 3
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private external fun engineVersion(): Int
    private external fun generateChecked(id: Long, fd: Int, generation: Long, prompt: ByteArray,
                                             grammar: ByteArray, fixed: ByteArray): ByteArray?
    private external fun releaseInstructions()
    private external fun cachedTokens(): Int
    private external fun cancel(id: Long)

    // No JNI allocation or disposal on the UI thread. Incrementing the
    // epoch immediately prevents a subsequent request from reusing an invalid lease.
    fun discard() {
        val mark = epoch.incrementAndGet()
        cleaner.launch { lock.withLock { if ((active?.epoch ?: mark) < mark) release() } }
    }

    internal suspend fun clearInstructions() {
        epoch.incrementAndGet()
        lock.withLock { release() }
    }

    internal suspend fun hasInstructions() = lock.withLock { available && cachedTokens() > 0 }

    private fun release(force: Boolean = false) {
        expiry?.cancel()
        expiry = null
        if (active != null || force) releaseInstructions()
        active = null
    }

    private fun retain(lease: InstructionLease) {
        active = lease
        expiry?.cancel()
        expiry = cleaner.launch {
            delay(INSTRUCTION_IDLE_MS)
            lock.withLock { if (active === lease) release() }
        }
    }

    private suspend fun verify(model: PhoneModel, input: InputStream, output: OutputStream? = null,
                               progress: (Int) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        var count = 0L
        var percent = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val size = input.read(buffer)
            if (size < 0) break
            count += size
            require(count <= model.size) { "Unexpected model size." }
            digest.update(buffer, 0, size)
            output?.write(buffer, 0, size)
            val next = (count * 100 / model.size).toInt()
            if (next != percent) {
                percent = next
                progress(next)
            }
        }
        require(count == model.size && digest.digest().joinToString("") { "%02x".format(it) } == model.sha) {
            "Model verification failed. Choose the pinned ${model.label} file."
        }
    }

    suspend fun install(context: Context, model: PhoneModel, uri: Uri, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            release()
            val file = model.file(context)
            require(context.filesDir.usableSpace >= model.importBytes) {
                "Free at least ${model.spaceLabel} before importing ${model.label}."
            }
            val target = AtomicFile(file)
            val out = target.startWrite()
            try {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { verify(model, it, out, progress) }
                currentCoroutineContext().ensureActive()
                target.finishWrite(out)
                check(file.length() == model.size)
            } catch (e: Exception) {
                target.failWrite(out)
                throw e
            }
        }
    }

    suspend fun design(context: Context, model: PhoneModel, request: String, previous: Definition?): Definition =
        complete(context, model, designPrompt(request, previous), designGrammar, designPrompt("Example", null)).let { raw ->
            try {
                validateDefinition(parseDefinition(raw), previous)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("The phone model proposed an invalid or incompatible design.")
            }
        }

    suspend fun form(context: Context, model: PhoneModel, message: String): String =
        complete(context, model, model.customDesignPrompt(message), FORM_GRAMMAR,
            formPrompt("", if (model == PhoneModel.DROID) PHONE_FORM_INSTRUCTIONS else phoneCatalogInstructions(message)))

    suspend fun question(context: Context, model: PhoneModel, prompt: String): String =
        when {
            prompt.startsWith(APPOINTMENT_HEADER) -> complete(context, model, prompt,
                APPOINTMENT_GRAMMAR, appointmentPrompt("Example"))
            prompt.startsWith(REPORT_HEADER) -> complete(context, model, prompt, REPORT_GRAMMAR, reportPrompt(""))
            else -> complete(context, model, prompt, QUESTION_GRAMMAR, questionPrompt("How many entries today?"))
        }

    // Callers in the app module supply a fixed grammar and validate their own bounded response.
    internal suspend fun complete(context: Context, model: PhoneModel, prompt: String, grammar: String,
                                  reference: String = "", verification: ((Int) -> Unit)? = null): String =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val ticket = epoch.get()
                var generating = false
                var retained = false
                try {
                    val file = model.file(context)
                    val missing = "Import ${model.label} first or switch to On device."
                    require(file.isFile && file.length() == model.size) { missing }
                    require(available) { "Phone inference is missing from this build." }
                    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                        val opened = descriptor.identity(file)
                        require(opened.length == model.size) { missing }
                        val state = ActivityManager.MemoryInfo()
                        context.getSystemService(ActivityManager::class.java).getMemoryInfo(state)
                        checkMemory(state.lowMemory, state.availMem, model.size)
                        verification?.invoke(0)
                        verify(model, stream, progress = { percent ->
                            // The last step also checks the digest and the open descriptor.
                            if (percent < 100) verification?.invoke(percent)
                        })
                        require(opened == descriptor.identity(file)) { "The model changed during verification." }
                        verification?.invoke(100)
                        // Even a hit on the instruction cache requires a verified open descriptor.
                        val lease = active?.takeIf {
                            ticket == epoch.get() && it.reusable(model, opened, ticket, SystemClock.elapsedRealtime())
                        }
                        if (lease == null) release()
                        val fixed = trustedInstructions(prompt, reference)
                        ensureActive()
                        val id = ids.incrementAndGet()
                        val generation = lease?.generation ?: id
                        val fd = descriptor.fd
                        generating = true
                        val bytes = suspendCancellableCoroutine<ByteArray?> { continuation ->
                            continuation.invokeOnCancellation { cancel(id) }
                            if (continuation.isActive) {
                                val result = generateChecked(id, fd, generation, model.assistantPrompt(prompt).toByteArray(),
                                    grammar.toByteArray(), fixed.toByteArray())
                                continuation.resumeWith(Result.success(result))
                            }
                        }
                        ensureActive()
                        requireNotNull(bytes) { "Phone inference stopped. Try a shorter request or switch to On device." }
                        require(opened == descriptor.identity(file)) { "The model changed. Import it again." }
                        if (ticket == epoch.get() && fixed.isNotEmpty()) {
                            retain(InstructionLease(model, opened, generation, ticket, SystemClock.elapsedRealtime()))
                            retained = true
                        }
                        bytes.decodeToString()
                    }
                } finally {
                    if (!retained) release(force = generating)
                }
            }
        }
}
