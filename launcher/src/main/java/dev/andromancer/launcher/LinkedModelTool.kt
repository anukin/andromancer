package dev.andromancer.launcher

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val SALON = "Make a salon app with clients and visits. Suggest fields. Total charge per client."
private const val MODEL_CHANGED = "The selected model changed. Review your request before trying again."

@Composable
internal fun LinkedRequestScreen(work: Workspace, initial: String = "", issue: String? = null) {
    val model = work.phone?.takeIf { it.isQwen }
    var text by remember { mutableStateOf(initial) }
    var problem by remember { mutableStateOf(issue) }
    val specified = remember(text) {
        // Fully specified requests take the same immediate path as a typed command from Home.
        if (text.count { it == '.' } < 2) null else try {
            linkedChainRequest(text) ?: linkedRequest(text)
        } catch (_: IllegalArgumentException) { null }
    }
    ToolPage("Design linked app", work, issue = problem) {
        Text(if (model == null) "Name two or three related screens and list the fields for each screen."
            else "Name two or three related screens. List the fields for each screen or ask Qwen to suggest them.",
            color = Soft, lineHeight = 22.sp)
        OutlinedTextField(text, { if (it.length <= 512) { text = it; problem = null } },
            label = { Text("Describe your screens") }, placeholder = { Text(SALON) },
            minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
        ToolButton("Try a salon example") { text = SALON; problem = null }
        ToolButton(if (specified == null && model != null) "Design with ${model.label}" else "Review linked app",
            enabled = text.isNotBlank() && (specified != null || model != null), primary = true) {
            if (specified != null) {
                work.showTool(LinkedTool(specified))
                return@ToolButton
            }
            if (model == null || work.phone != model) return@ToolButton
            val request = text.trim()
            try {
                val plan = planLinked(request)
                work.showTool(LinkedModelTool(request, plan, model))
            } catch (bad: IllegalArgumentException) {
                problem = bad.message
            }
        }
        ToolButton("Try three screens") {
            text = "Make a salon app with clients, visits and invoices. Suggest fields. Total charge per client. Total amount per visit."
            problem = null
        }
        Text(when {
            specified != null -> "These fields are ready to review without running the model."
            model == null -> "Select a Qwen3 model for field suggestions or enter fields manually."
            else -> "Only your description goes to the local model. Review the fields before saving."
        }, color = Soft)
        ToolButton("Enter fields manually") { work.showTool(LinkedTool(manual = true)) }
        SalonPricingExample(work)
    }
}

/** The visible session owns the model job. Never deliver a result to a new session. */
internal class LinkedModelTool(
    private val request: String, private val plan: LinkedPlan, private val model: PhoneModel,
) : LocalTool {
    private var started = false
    private var issue by mutableStateOf<String?>(null)

    internal suspend fun generate(work: Workspace, run: suspend (LinkedPlan) -> String) {
        fun current() = work.tool === this && work.phone == model
        if (started || !current()) return
        started = true
        val design = try {
            withTimeout(120_000L) { plan.validate(run(plan)) }
        } catch (timeout: TimeoutCancellationException) {
            issue = "Qwen took too long. Shorten the request or enter the fields yourself."
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (bad: IllegalArgumentException) {
            issue = bad.message ?: "Check the request and fields."
            return
        } catch (_: Exception) {
            issue = "Qwen could not finish. Check the model or enter the fields yourself."
            return
        } finally {
            if (work.tool === this && work.phone != model) issue = MODEL_CHANGED
        }
        currentCoroutineContext().ensureActive()
        if (current()) work.showTool(LinkedTool(initial = design, generatedBy = model))
    }

    @Composable override fun Screen(work: Workspace) {
        if (issue != null || work.phone != model) {
            LinkedRequestScreen(work, request, if (work.phone != model) MODEL_CHANGED else issue)
            return
        }
        val context = LocalContext.current.applicationContext
        GenerationDisplay(true)
        ToolPage("Designing linked screens", work) {
            Text("${model.label} is preparing a draft on this device.", color = Mint)
            Text("You can make changes before saving.", color = Soft)
            ToolButton("Cancel design") { work.showTool(null) }
        }
        LaunchedEffect(this) {
            generate(work) { input ->
                LocalInference.complete(context, model, input.prompt, input.grammar, input.example)
            }
        }
    }
}
