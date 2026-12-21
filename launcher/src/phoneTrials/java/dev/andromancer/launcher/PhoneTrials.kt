package dev.andromancer.launcher

import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

// Only the explicit benchmark build needs these labels. Never print an exception message,
// model path, prompt or rejected output. Unknown and changed error messages stay unclassified.
internal fun trialFailureReason(model: PhoneModel, error: Exception): String = when (error) {
    is TimeoutCancellationException -> "trial_deadline"
    is CancellationException -> "cancelled"
    is IOException -> "io"
    is IllegalArgumentException -> when (error.message) {
        "The model reached its 50-second limit. Try a sample design or On device." -> "native_deadline"
        "Import ${model.label} first or switch to On device." -> "model_file"
        "Phone inference is missing from this build." -> "runtime"
        "Low memory. Close other apps or switch to On device." -> "memory"
        "Unexpected model size.", "Model verification failed. Choose the pinned ${model.label} file." -> "verification"
        "Choose a private model file.", "The model changed during verification.",
        "The model changed. Import it again." -> "identity"
        "Phone inference stopped. Try a shorter request or switch to On device." -> "no_output"
        "The phone model proposed an invalid or incompatible design." -> "validation"
        else -> "unknown"
    }
    else -> "unknown"
}

/** Explicit benchmark build only. Run every scheduled trial even after a bad prediction. */
class PhoneTrials {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val counter = localDefinition("lap counter")
    private val cases = listOf(
        Triple("Make a lap counter", null, counter),
        Triple("Add a button to undo the last lap", counter, localDefinition("Add undo", counter)),
        Triple("Make a shopping list", null, localDefinition("shopping list"))
    )

    private fun log(line: String) = instrument.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })

    @Test fun compare() = runBlocking {
        assertTrue(LocalInference.available)
        val power = context.getSystemService(PowerManager::class.java)
        val failures = mutableListOf<String>()
        for (model in PhoneModel.enabled) {
            var correct = 0
            repeat(2) { trial ->
                for ((index, case) in cases.withIndex()) {
                    val (text, previous, expected) = case
                    val start = SystemClock.elapsedRealtime()
                    val prediction = try {
                        withTimeout(60_000) { LocalInference.design(context, model, text, previous) }
                    } catch (e: Exception) {
                        failures += "$model round=${trial + 1} task=$index ${e.javaClass.simpleName} " +
                            "reason=${trialFailureReason(model, e)}"
                        log("failure ${failures.last()}")
                        null
                    }
                    val duration = SystemClock.elapsedRealtime() - start
                    val match = prediction == expected && (index != 1 ||
                        applyAction(expected, AppData(count = 2), "undo").count == 1)
                    if (match) correct++
                    val rss = File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM:") }
                    val thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else -1
                    log("$model round=${trial + 1} task=$index ms=$duration $rss thermal=$thermal match=$match " +
                        (prediction?.let(::encodeDefinition) ?: "invalid"))
                }
            }
            log("$model correct=$correct/6")
        }
        assertTrue("Incomplete trials: $failures", failures.isEmpty())
    }

    @Test fun cancel() = runBlocking {
        val work = launch(Dispatchers.Default) {
            LocalInference.design(context, PhoneModel.DROID, "Make a counter", null)
        }
        yield()
        work.cancelAndJoin()
        assertTrue(work.isCancelled)
    }
}
