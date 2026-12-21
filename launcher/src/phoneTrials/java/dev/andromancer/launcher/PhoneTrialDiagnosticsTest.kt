package dev.andromancer.launcher

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneTrialDiagnosticsTest {
    @Test fun coroutineDeadlineIsDistinctFromCancellationAndNativeDeadline() {
        val deadline = try {
            runBlocking { withTimeout(0L) { Unit } }
            error("Expected an immediate timeout")
        } catch (error: CancellationException) {
            error
        }
        for (model in PhoneModel.enabled) {
            assertEquals("trial_deadline", trialFailureReason(model, deadline))
        }
    }

    @Test fun knownFailuresHaveDistinctFixedLabelsWithoutPrivateDetails() {
        for (model in PhoneModel.enabled) {
            fun failure(message: String) = trialFailureReason(model, IllegalArgumentException(message))
            assertEquals("native_deadline", failure("The model reached its 50-second limit. Try a sample design or On device."))
            assertEquals("model_file", failure("Import ${model.label} first or switch to On device."))
            assertEquals("runtime", failure("Phone inference is missing from this build."))
            assertEquals("memory", failure("Low memory. Close other apps or switch to On device."))
            assertEquals("verification", failure("Model verification failed. Choose the pinned ${model.label} file."))
            assertEquals("verification", failure("Unexpected model size."))
            assertEquals("identity", failure("Choose a private model file."))
            assertEquals("identity", failure("The model changed during verification."))
            assertEquals("identity", failure("The model changed. Import it again."))
            assertEquals("no_output", failure("Phone inference stopped. Try a shorter request or switch to On device."))
            assertEquals("validation", failure("The phone model proposed an invalid or incompatible design."))
            assertEquals("io", trialFailureReason(model, IOException("Private synthetic path")))
            assertEquals("cancelled", trialFailureReason(model, CancellationException("Private synthetic query")))
            assertEquals("unknown", failure("Unexpected model size. Private synthetic draft"))
            assertEquals("unknown", trialFailureReason(model, IllegalStateException("Unexpected model size.")))
        }
    }
}
