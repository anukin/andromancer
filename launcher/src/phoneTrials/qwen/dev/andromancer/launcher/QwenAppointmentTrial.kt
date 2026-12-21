package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Synthetic cold/warm observations. No saved appointments, model output or prompts are logged. */
class QwenAppointmentTrial {
    @Test fun identifiesTheFourReviewedCalculations() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val studio = SavedDesign(2, 1, localDefinition(BOOK_EXAMPLE).copy(title = "Willow Studio"))
        val day = LocalDate.of(2028, 2, 28)
        val cases = listOf(
            "How many appointments do I have tomorrow?" to AppointmentMeasure.COUNT,
            "When is my next appointment?" to AppointmentMeasure.NEXT,
            "Is 3 pm free tomorrow in Willow Studio?" to AppointmentMeasure.FREE,
            "What are today’s appointment fees?" to AppointmentMeasure.FEES,
            "When is my next opening?" to AppointmentMeasure.FREE,
            "How much did I earn from completed visits yesterday?" to AppointmentMeasure.FEES,
        )
        var matched = 0
        for ((index, case) in cases.withIndex()) {
            val (question, expected) = case
            val started = SystemClock.elapsedRealtime()
            var calls = 0
            val response = try {
                runBlocking {
                    withTimeout(60_000L) {
                        planAppointments(question, day, listOf(studio)) { prompt ->
                            calls++
                            assertTrue(prompt.startsWith(APPOINTMENT_HEADER))
                            assertFalse(prompt.contains("Willow", true))
                            assertFalse(prompt.contains("3 pm", true))
                            LocalInference.question(runner.targetContext, PhoneModel.QWEN3, prompt)
                        }
                    }
                }.single().measure
            } catch (_: IllegalArgumentException) { null }
            val passed = calls == 1 && response == expected
            if (passed) matched++
            val elapsed = SystemClock.elapsedRealtime() - started
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nAPPOINTMENT case=${index + 1} expected=${expected.wire} calls=$calls pass=$passed ms=$elapsed\n")
            })
        }
        assertEquals(cases.size, matched)
    }
}
