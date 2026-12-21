package dev.andromancer.launcher

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale

internal data class TimerReading(val phase: String, val remainingSeconds: Int)

internal val timerSeconds = 1..86_400

/** A null offset means ready. A paused timer has an offset but no running clock. */
internal data class IntervalTimer(
    val workSeconds: Int,
    val breakSeconds: Int,
    val offsetMs: Long? = null,
    val startedAtMs: Long? = null,
) {
    private val cycleMs = (workSeconds + breakSeconds) * 1000L
    val ready get() = offsetMs == null
    val running get() = startedAtMs != null

    init {
        require(workSeconds in timerSeconds && breakSeconds in timerSeconds)
        require(offsetMs == null || offsetMs in 0L until cycleMs)
        require(startedAtMs == null || (startedAtMs >= 0 && offsetMs != null))
    }

    // Recompute from the saved anchor even after many complete cycles away from the app.
    private fun position(nowMs: Long): Long {
        val elapsed = if (startedAtMs != null && nowMs >= startedAtMs) nowMs - startedAtMs else 0L
        return ((offsetMs ?: 0L) + elapsed % cycleMs) % cycleMs
    }

    fun reading(nowMs: Long): TimerReading {
        val elapsed = position(nowMs)
        val work = elapsed < workSeconds * 1000L
        val end = if (work) workSeconds * 1000L else cycleMs
        return TimerReading(if (work) "Work" else "Break", ((end - elapsed + 999L) / 1000L).toInt())
    }

    fun start(nowMs: Long) = if (running) this else copy(offsetMs = offsetMs ?: 0L, startedAtMs = nowMs)
    fun pause(nowMs: Long) = if (running) copy(offsetMs = position(nowMs), startedAtMs = null) else this
    fun reset() = IntervalTimer(workSeconds, breakSeconds)
}

internal fun SharedPreferences.restoreTimer(defaults: IntervalTimer): IntervalTimer =
    IntervalTimer(
        getInt("work", defaults.workSeconds),
        getInt("break", defaults.breakSeconds),
        getLong("offset", -1L).takeIf { it >= 0 },
        getLong("started", -1L).takeIf { it >= 0 },
    )

internal fun SharedPreferences.saveTimer(timer: IntervalTimer) {
    edit {
        putInt("work", timer.workSeconds)
        putInt("break", timer.breakSeconds)
        putLong("offset", timer.offsetMs ?: -1L)
        putLong("started", timer.startedAtMs ?: -1L)
    }
}

internal fun Int.clockLabel(): String = if (this < 3600) {
    String.format(Locale.ROOT, "%02d:%02d", this / 60, this % 60)
} else {
    String.format(Locale.ROOT, "%02d:%02d:%02d", this / 3600, this / 60 % 60, this % 60)
}

@Composable
private fun DurationField(label: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(
        value, { if (it.length <= 10 && it.all { c -> c in '0'..'9' }) change(it) },
        enabled = enabled, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        shape = RoundedCornerShape(16.dp),
    )
}

internal fun Context.timerSettings(appId: Long): SharedPreferences =
    getSharedPreferences("timer-$appId", Context.MODE_PRIVATE)

@Composable
internal fun TimerPanel(appId: Long?, preview: Boolean, workSeconds: Int, breakSeconds: Int) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val prefs = remember(context, appId, preview) {
        if (preview || appId == null) null else context.timerSettings(appId)
    }
    val defaults = remember(workSeconds, breakSeconds) { IntervalTimer(workSeconds, breakSeconds) }
    var timer by remember(prefs, defaults) { mutableStateOf(prefs?.restoreTimer(defaults) ?: defaults) }
    var work by remember(prefs, defaults) { mutableStateOf(timer.workSeconds.toString()) }
    var rest by remember(prefs, defaults) { mutableStateOf(timer.breakSeconds.toString()) }
    val workInput = work.toIntOrNull() ?: 0
    val restInput = rest.toIntOrNull() ?: 0
    val valid = workInput in timerSeconds && restInput in timerSeconds
    val enabled = prefs != null
    val status = when {
        timer.ready -> "Ready"
        timer.running -> "Running"
        else -> "Paused"
    }
    // Only the display ticks. No per-second writes, background alarms or preview jobs.
    var now by remember(timer) { mutableLongStateOf(System.currentTimeMillis()) }
    if (enabled && timer.running) {
        LaunchedEffect(timer) {
            while (isActive) {
                now = System.currentTimeMillis()
                delay(250L)
            }
        }
    }
    val reading = if (timer.ready && valid) TimerReading("Work", workInput) else timer.reading(now)
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${reading.phase} · $status", color = Mint, fontWeight = FontWeight.Medium)
        Text(reading.remainingSeconds.clockLabel(), fontSize = 46.sp, color = White, fontWeight = FontWeight.Light)
        val duration = if (timer.ready && valid) workInput else
            if (reading.phase == "Work") timer.workSeconds else timer.breakSeconds
        LinearProgressIndicator(progress = { reading.remainingSeconds.toFloat() / duration },
            modifier = Modifier.fillMaxWidth())
    }
    DurationField("Work seconds", work, enabled && timer.ready) { work = it }
    DurationField("Break seconds", rest, enabled && timer.ready) { rest = it }
    if (!valid) Text("Use 1 to 86,400 seconds for each interval.", color = MaterialTheme.colorScheme.error)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = {
            focus.clearFocus()
            val at = System.currentTimeMillis()
            timer = when {
                timer.ready -> IntervalTimer(workInput, restInput).start(at)
                timer.running -> timer.pause(at)
                else -> timer.start(at)
            }
            prefs?.saveTimer(timer)
        }, enabled = enabled && valid, modifier = Modifier.weight(1f).height(54.dp)) {
            Text(when {
                timer.ready -> "Start"
                timer.running -> "Pause"
                else -> "Resume"
            })
        }
        OutlinedButton(onClick = {
            focus.clearFocus()
            timer = timer.reset()
            work = timer.workSeconds.toString()
            rest = timer.breakSeconds.toString()
            prefs?.saveTimer(timer)
        }, enabled = enabled, modifier = Modifier.weight(1f).height(54.dp)) { Text("Reset") }
    }
    Text("Work and break repeat until reset. The timer catches up when you return.", color = Soft)
}

/** A four-function calculator with immediate execution and bounded decimal operands. */
internal data class KeypadState(
    val display: String = "0",
    val operation: String? = null,
    val left: BigDecimal? = null,
    val fresh: Boolean = false,
    val error: String? = null,
) {
    fun press(key: String): KeypadState {
        if (key == "Clear") return KeypadState()
        if (key == "." || (key.length == 1 && key[0] in '0'..'9')) {
            if (error != null) return KeypadState().press(key)
            val prior = if (fresh) "0" else display
            if (key == "." && '.' in prior) return this
            val next = if (prior == "0" && key != ".") key else prior + key
            if (next.count { it in '0'..'9' } > 16) return KeypadState(error = "Use up to 16 digits.")
            return copy(display = next, fresh = false)
        }
        require(key in listOf("+", "-", "*", "/", "="))
        if (error != null) return this
        if (fresh && operation != null) return if (key == "=") this else copy(operation = key)
        val right = BigDecimal(display)
        val result = when (operation) {
            "+" -> requireNotNull(left) + right
            "-" -> requireNotNull(left) - right
            "*" -> requireNotNull(left) * right
            "/" -> if (right.signum() == 0) return KeypadState(error = "Cannot divide by zero.")
                else requireNotNull(left).divide(right, MathContext.DECIMAL64)
            else -> right
        }.round(MathContext.DECIMAL64).stripTrailingZeros()
        if (result.precision() - result.scale() !in -15..16) return KeypadState(error = "Result out of range.")
        return if (key == "=") KeypadState(result.toPlainString(), fresh = true)
            else KeypadState(result.toPlainString(), key, result, fresh = true)
    }
}

internal val keypadRows = listOf(
    listOf("7", "8", "9", "/"), listOf("4", "5", "6", "*"),
    listOf("1", "2", "3", "-"), listOf("0", ".", "=", "+"),
)
internal val keypadSymbols = mapOf("*" to "×", "/" to "÷", "-" to "−")
internal val keypadDescriptions = mapOf("*" to "Multiply", "/" to "Divide", "-" to "Subtract",
    "+" to "Add", "." to "Decimal point", "=" to "Equals")

@Composable
internal fun KeypadPanel(preview: Boolean) {
    var state by remember(preview) { mutableStateOf(KeypadState()) }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(24.dp)).padding(18.dp),
        horizontalAlignment = Alignment.End) {
        val pending = state.operation
        Text(if (pending == null) "Result" else "${state.left?.toPlainString()} ${keypadSymbols[pending] ?: pending}",
            color = Soft)
        Text(state.error ?: state.display, color = if (state.error == null) White else MaterialTheme.colorScheme.error,
            fontSize = if (state.error != null || state.display.length > 10) 22.sp else 38.sp,
            textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        keypadRows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { key ->
                    val color = when {
                        key == "=" -> Mint
                        key in keypadDescriptions && key != "." -> Mint.copy(alpha = .16f)
                        else -> Panel
                    }
                    Button(onClick = { state = state.press(key) }, enabled = !preview,
                        modifier = Modifier.weight(1f).height(56.dp).semantics {
                            contentDescription = keypadDescriptions[key] ?: key
                        },
                        shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = color,
                            contentColor = if (key == "=") Ink else White)) {
                        Text(keypadSymbols[key] ?: key, fontSize = 23.sp)
                    }
                }
            }
        }
        OutlinedButton(onClick = { state = state.press("Clear") }, enabled = !preview,
            modifier = Modifier.fillMaxWidth().height(50.dp)) { Text("Clear") }
    }
}
