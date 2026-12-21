package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Opt-in Android benchmark. Only the request comes from the fixture. No generated text is logged. */
class QwenFormTrial {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext

    private fun log(line: String) {
        instrument.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
    }

    @Test fun shortRequestSupportsDateForecast() = runBlocking {
        val request = "Make a period tracker with ability to mark period and then estimate next period based on that"
        val start = SystemClock.elapsedRealtime()
        var calls = 0
        val proposal = withTimeout(120_000L) {
            proposeCheckedForm(request) { message ->
                calls++
                if (calls == 2) log("QWEN3 task=short issue=" + message.substringAfterLast("Validation failed. "))
                val draft = LocalInference.form(context, PhoneModel.QWEN3, message)
                log("QWEN3 task=short call=$calls ms=${SystemClock.elapsedRealtime() - start}")
                draft
            }
        }
        val forecast = requireNotNull(proposal.design.form).metrics.single { it.op == "forecast" }
        val field = forecast.args.single()
        val samples = listOf("2024-02-29", "2024-02-01").map { mapOf(field to it) }
        assertEquals("Need two dates", metricValue(forecast, samples.take(1)))
        assertEquals("2024-03-28", metricValue(forecast, samples))
        log("QWEN3 task=short calls=$calls changes=${proposal.changes.size} forecast=2024-03-28")
    }

    @Test fun generateAndReopenPeriodTracker() = runBlocking {
        assertTrue(PhoneModel.QWEN3 in PhoneModel.enabled)
        assertTrue(LocalInference.available)
        val request = instrument.context.assets.open("forms/forms-qwen.jsonl").bufferedReader().useLines { lines ->
            lines.map { JSONObject(it) }.single { it.getString("case") == "period" }.getString("task")
        }
        var calls = 0
        val start = SystemClock.elapsedRealtime()
        val proposal = try {
            withTimeout(120_000L) {
                proposeCheckedForm(request) { message ->
                    calls++
                    assertTrue(calls <= 2)
                    if (calls == 1) assertEquals(request, message)
                    LocalInference.form(context, PhoneModel.QWEN3, message)
                }
            }
        } finally {
            val ms = SystemClock.elapsedRealtime() - start
            val rss = File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM:") }
            log("QWEN3 task=period calls=$calls ms=$ms $rss")
        }
        assertTrue(calls in 1..2)
        val design = proposal.design
        val field = design.fields.single()
        assertEquals(ArgumentType.DATE, field.type)
        val forecast = requireNotNull(design.form).metrics.single { it.op == "forecast" }
        val name = "qwen3-period-${System.nanoTime()}.db"
        val saved = AppStore(context, name).use { db ->
            val app = db.create(design)
            fun add(date: String) = db.act(AppCall(app.id, app.revision, "insert", mapOf(field.name to date)))
            val first = add("2024-02-29")
            assertEquals("Need two dates", metricValue(forecast, first.data.records))
            val second = add("2024-02-01")
            assertThrows(IllegalArgumentException::class.java) { add("2024-02-29") }
            assertThrows(IllegalArgumentException::class.java) { add("2024-02-30") }
            second
        }
        AppStore(context, name).use { db ->
            val reopened = db.get(saved.id)
            assertEquals(saved, reopened)
            assertEquals(2, reopened.data.records.size)
            assertEquals("2024-03-28", metricValue(forecast, reopened.data.records))
        }
        log("QWEN3 task=period changes=${proposal.changes.size} forecast=2024-03-28 reopened=true")
    }
}
