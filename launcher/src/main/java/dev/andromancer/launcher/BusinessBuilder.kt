package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val STUDIO_EXAMPLE = "Build a pottery studio app. Track members and classes with a fee. Keep invoices for each class."

internal data class BusinessDraft(
    val design: Definition, val model: Boolean,
    val confirmEligibility: Boolean = false, val corrections: List<String> = emptyList(),
    val examples: Record = emptyMap(),
    val generatedBy: PhoneModel? = null,
)

/** One visible, disposable proposal. Late results cannot replace an edited or dismissed request. */
internal class BusinessBuilder(initial: String = "", model: PhoneModel? = null) : LocalTool {
    var request by mutableStateOf(initial)
        private set
    var issue by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf<BusinessDraft?>(null)
        private set
    var generating by mutableStateOf<BusinessPlanner?>(null)
        private set
    var proof by mutableStateOf<BusinessProof?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var changedExample by mutableStateOf(false)
        private set
    fun editExample(ready: BusinessDraft, name: String, value: String) {
        if (draft !== ready || value.length > 12 || value.any { it !in '0'..'9' && it != '.' }) return
        val spec = requireNotNull(ready.design.linked)
        val source = spec.rule?.source ?: spec.formula ?: return
        if (name !in formulaReferences(source, spec.childFields) || ready.examples[name] == value) return
        val next = ready.copy(examples = ready.examples + (name to value))
        if (confirmed === ready) confirmed = next
        draft = next
        changedExample = true
        proof = null
        failed = false
        checking = false
    }

    fun requestCheck(ready: BusinessDraft) {
        if (draft === ready) changedExample = false
    }

    fun applyLayout(ready: BusinessDraft, panels: List<ScreenLayout>) {
        if (draft !== ready) return
        try {
            val design = ready.design.editedLinkedDesign(LinkedEdit.Layout(panels))
            encodeDefinition(design)
            val next = ready.copy(design = design)
            if (confirmed === ready) confirmed = next
            draft = next
            proof = null
            failed = false
            checking = false
            issue = null
        } catch (invalid: IllegalArgumentException) {
            issue = invalid.message ?: "Check the layout."
        }
    }

    private var confirmed by mutableStateOf<BusinessDraft?>(null)
    fun confirmRepeat(preview: BusinessDraft) {
        if (draft === preview && preview.confirmEligibility) confirmed = preview
    }

    fun eligible(preview: BusinessDraft) = draft === preview && (!preview.confirmEligibility || confirmed === preview)
    private var started: BusinessPlanner? = null
    private var interrupted: BusinessBrief? = null
    var clarification by mutableStateOf<BusinessConversation?>(null)
        private set
    private var earlier = emptyList<BusinessConversation>()
    // Pin the choice across clarification turns, including when editing an earlier answer.
    private var selectedModel = model?.takeIf { it.isQwen }

    init {
        if (initial.isNotBlank()) prepare(selectedModel != null)
    }

    fun revise(text: String) {
        draft = null
        confirmed = null
        proof = null
        checking = false
        failed = false
        changedExample = false
        clarification = null
        earlier = emptyList()
        issue = null
        generating = null
        started = null
        interrupted = null
        request = text
    }

    override fun dispose() { revise("") }

    fun prepare(useModel: Boolean) {
        // An explicit new attempt may reuse answers from this exact, unedited request.
        // Never retain the failed model output or silently switch drafting methods.
        val resume = interrupted
        val history = earlier
        revise(request)
        try {
            if (resume == null) {
                continueWith(BusinessConversation.begin(readBusinessBrief(request), useModel))
            } else {
                // The model already asked for pricing and frequency. If switching methods
                // adds a naming step, keep it last even when editing a previous answer.
                val namesLast = !useModel && resume.owners == null
                earlier = history.map { it.copy(useModel = useModel, namesLast = namesLast) }
                continueWith(BusinessConversation(resume, useModel, askPrice = false, namesLast = namesLast))
            }
        } catch (bad: IllegalArgumentException) {
            issue = bad.message
        }
    }

    private fun continueWith(turn: BusinessConversation) {
        when {
            turn.question != null -> clarification = turn
            turn.useModel && selectedModel == null -> issue = "Select a Qwen3 model or use the built-in draft."
            turn.useModel -> generating = BusinessPlanner(turn.brief)
            else -> draft = BusinessDraft(turn.brief.design(turn.brief.localOutline()), false, turn.brief.policy.confirmEligibility)
        }
    }

    private fun answer(turn: BusinessConversation, next: () -> BusinessConversation) {
        if (clarification !== turn) return
        issue = null
        try {
            val step = next()
            clarification = null
            continueWith(step)
            earlier = earlier + turn
        } catch (bad: IllegalArgumentException) {
            clarification = turn
            issue = bad.message
        }
    }

    fun answerRecords(turn: BusinessConversation, first: String, second: String) =
        answer(turn) { turn.records(first, second) }

    fun answerPrice(turn: BusinessConversation, price: BusinessPrice) =
        answer(turn) { turn.price(price) }

    fun answerFormula(turn: BusinessConversation, expression: String) =
        answer(turn) { turn.formula(expression) }

    fun answerFrequency(turn: BusinessConversation, frequency: String) =
        answer(turn) { turn.frequency(frequency) }

    fun previous() {
        val previous = earlier.lastOrNull()
        val rest = earlier.dropLast(1)
        revise(request)
        // A fresh identity also invalidates any callback still held by the previous screen.
        clarification = previous?.copy()
        earlier = rest
    }

    // Retire the plan before leaving its effect. Its cancellation or a late result
    // cannot overwrite the owner's choice, even when the request text is identical.
    fun stopDesign(plan: BusinessPlanner, useBuiltIn: Boolean) {
        if (generating !== plan) return
        interrupted = plan.brief
        generating = null
        if (useBuiltIn) prepare(false)
        else issue = "Design cancelled. Your description and answers are still here."
    }

    suspend fun generate(work: Workspace, plan: BusinessPlanner, run: suspend (BusinessPlanner) -> String) {
        val model = selectedModel
        if (work.tool !== this || generating !== plan || started === plan) return
        if (model == null || work.phone != model) return stopDesign(plan, useBuiltIn = false)
        fun active() = work.tool === this && work.phone == model && generating === plan
        started = plan
        fun interruptedBy(reason: String) {
            if (active()) {
                interrupted = plan.brief
                issue = reason
            }
        }
        var reviewing = false
        try {
            val output = withTimeout(120_000L) { run(plan) }
            currentCoroutineContext().ensureActive()
            reviewing = true
            if (active()) draft = plan.review(output).copy(generatedBy = model)
        } catch (_: TimeoutCancellationException) {
            interruptedBy("Qwen took too long. The built-in draft can use your description and answers.")
            currentCoroutineContext().ensureActive()
        } catch (cancelled: CancellationException) {
            interruptedBy("Design interrupted. Try again or use the built-in draft with your answers.")
            throw cancelled
        } catch (bad: IllegalArgumentException) {
            interruptedBy(if (reviewing) bad.message ?: "Check the description or use the built-in draft."
            else when (bad.message) {
                "The model reached its 50-second limit. Try a sample design or On device." ->
                    "Qwen reached its 50-second limit. The built-in draft can use your description and answers."
                "Low memory. Close other apps or switch to On device." ->
                    "Low memory. Close other apps or use the built-in draft."
                "Import ${model.label} first or switch to On device.",
                "Model verification failed. Choose the pinned ${model.label} file." ->
                    "Import ${model.label} again or use the built-in draft."
                else -> "Qwen couldn’t finish. Check the model or use the built-in draft."
            })
        } catch (_: Exception) {
            interruptedBy("Qwen couldn’t finish. Check the model or use the built-in draft.")
        } finally {
            if (work.tool === this && work.phone != model) stopDesign(plan, useBuiltIn = false)
            else if (generating === plan) generating = null
        }
    }

    suspend fun checkDraft(work: Workspace, ready: BusinessDraft, test: suspend (Definition) -> BusinessProof) {
        fun active() = work.tool === this && draft === ready
        if (!active() || changedExample || checking || failed || proof != null) return
        checking = true
        try {
            currentCoroutineContext().ensureActive()
            val tested = test(ready.design)
            currentCoroutineContext().ensureActive()
            check(tested.checks.isNotEmpty())
            if (active()) proof = tested
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (active()) failed = true
        } finally {
            if (draft === ready) checking = false
        }
    }

    @Composable override fun Screen(work: Workspace) {
        val plan = generating
        val ready = draft
        val qwen = work.phone?.takeIf { it.isQwen }
        val turn = clarification
        var arranging by remember(ready?.design) { mutableStateOf(false) }
        val back = {
            if (arranging) { arranging = false; issue = null }
            else if (plan != null || ready != null || turn != null) previous() else work.showTool(null)
        }
        val title = when {
            arranging -> "Arrange screens"
            plan != null -> "Designing your app"
            turn != null -> "One quick question"
            ready != null -> "Review your business app"
            else -> "Build a business app"
        }
        ToolPage(title, work, back = back, issue = issue ?: work.error) {
            when {
                plan != null -> {
                    val model = requireNotNull(selectedModel)
                    val context = LocalContext.current.applicationContext
                    val verification = remember(plan) { MutableStateFlow(-1) }
                    val percent by verification.collectAsState()
                    GenerationDisplay(true)
                    Text(when {
                        percent < 0 -> "Preparing ${model.label} on this device"
                        percent < 100 -> "Checking the model file · $percent%"
                        plan.fieldsOnly -> "Qwen is suggesting text fields"
                        else -> "Qwen is designing your screens and fields"
                    }, color = Mint)
                    if (percent in 0..99) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Your records stay out of the request. Nothing is saved yet.", color = Soft)
                    Text("Prefer a faster preview? The built-in draft uses the same description and answers.", color = Soft)
                    ToolButton("Use built-in draft") { stopDesign(plan, true) }
                    ToolButton("Cancel design") { stopDesign(plan, false) }
                    LaunchedEffect(plan, qwen) {
                        generate(work, plan) {
                            it.propose { prompt, grammar, reference ->
                                LocalInference.complete(context, model, prompt, grammar, reference) { percent ->
                                    verification.value = percent
                                }
                            }
                        }
                    }
                }
                turn != null -> key(turn) { BusinessQuestionCard(this@BusinessBuilder, turn) }
                ready != null && arranging -> {
                    val spec = requireNotNull(ready.design.linked)
                    var panels by remember(spec) { mutableStateOf(spec.screens()) }
                    LinkedLayoutEditor(spec, panels, !work.saving, "Preview layout",
                        change = { panels = it; issue = null }, submit = { applyLayout(ready, panels) })
                    ToolButton("Cancel", !work.saving, click = back)
                }
                ready != null -> {
                    val context = LocalContext.current.applicationContext
                    LaunchedEffect(ready, changedExample) {
                        checkDraft(work, ready) { withContext(Dispatchers.Default) { probeBusiness(context, it, ready.examples) } }
                    }
                    key(ready.design) {
                        BusinessPreview(ready, this@BusinessBuilder, !work.saving) { arranging = true }
                        BusinessChecks(ready, proof, failed, changedExample)
                    }
                    if (ready.confirmEligibility && !eligible(ready)) ToolCard {
                        Text("Who gets the discount?", color = Mint)
                        Text("The repeat count applies to everyone. There’s no separate customer group. Confirm this definition or revise your description.", color = White)
                        ToolButton("Use the repeat count for everyone") { confirmRepeat(ready) }
                    }
                    ToolButton("Save business app", !work.saving && eligible(ready) && proof != null, primary = true) { work.createBusiness(this@BusinessBuilder, ready) }
                    if (earlier.isNotEmpty()) ToolButton("Change last answer", !work.saving, click = back)
                    ToolButton("Revise description", !work.saving) { revise(request) }
                }
                else -> {
                    Text("Describe who or what you work with, what you track for each one and how you price it.",
                        color = Soft, lineHeight = 22.sp)
                    Text("For custom pricing, add a sentence like “Total = hours * rate + parts.”", color = Soft)
                    OutlinedTextField(request, { if (it.length <= 512) revise(it) }, label = { Text("Business description") },
                        placeholder = { Text(STUDIO_EXAMPLE) }, minLines = 4, maxLines = 9, modifier = Modifier.fillMaxWidth())
                    if (qwen != null) ToolButton("Design with ${qwen.label}", request.isNotBlank(), primary = true) {
                        selectedModel = qwen
                        prepare(true)
                    }
                    ToolButton("Use built-in draft", request.isNotBlank(), primary = qwen == null) { prepare(false) }
                    ToolButton("Try a studio example") { revise(STUDIO_EXAMPLE) }
                    Text("Use a description without customer details. Your saved records stay out of the model.",
                        color = Soft, lineHeight = 22.sp)
                }
            }
        }
    }
}

@Composable private fun BusinessChecks(draft: BusinessDraft, proof: BusinessProof?, failed: Boolean, changed: Boolean) {
    if (draft.corrections.isNotEmpty()) ToolCard {
        Text("Adjusted suggestions", color = Mint, fontWeight = FontWeight.Medium)
        draft.corrections.forEach { Text(it, color = White) }
    }
    ToolCard {
        when {
            changed -> Text("Check your example numbers before saving.", color = Soft)
            failed -> {
                Text("Sample check failed", color = White, fontWeight = FontWeight.SemiBold)
                Text("Review the example numbers and the calculation, or revise the description.", color = Soft)
            }
            proof != null -> {
                Text("Tested with sample records", color = Mint, fontWeight = FontWeight.SemiBold)
                proof.checks.forEach { Text(it, color = White) }
                Text("The sample records were discarded. Your own records weren’t used.", color = Soft)
            }
            else -> {
                Text("Checking a temporary copy", color = White)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable private fun BusinessPreview(draft: BusinessDraft, builder: BusinessBuilder, enabled: Boolean, arrange: () -> Unit) {
    val design = draft.design
    val spec = requireNotNull(design.linked)
    Text("${draft.generatedBy?.label ?: "Built-in draft"} · On this device", color = Mint)
    ToolCard {
        Text(design.title, fontSize = 24.sp, color = White, fontWeight = FontWeight.SemiBold)
        LinkedLayoutSummary(spec)
    }
    ToolButton("Customize layout", enabled, click = arrange)
    ToolCard {
        Text("How it works", color = White, fontWeight = FontWeight.Medium)
        Text("Each record in ${spec.parents} has its own ${spec.children} list. The app totals ${spec.formula} across that list.", color = Soft)
        spec.details?.let {
            Text("Each entry in ${spec.children} can have its own invoices. Amounts are added up separately. No money moves.", color = Soft)
            if (spec.supportsPayments) Text("Record payments and refunds by invoice. A refund increases the amount due again.", color = Soft)
        }
    }
    val source = spec.rule?.source ?: spec.formula
    if (source != null && (spec.rule != null || BusinessPrice.entries.none { it.expression == source }))
        BusinessAmountPreview(draft, builder, spec, source, enabled)
    spec.reference?.let { Text("Optional link to another record in ${spec.parents} · $it", color = Soft) }
    spec.rollup?.let { Text(it.describe(spec), color = Soft) }
    if (spec.rule != null || spec.automation != null) ToolCard {
        spec.rule?.let {
            Text(if (it.effect == RuleEffect.DISCOUNT) "Repeat discount" else "Price adjustment",
                color = Mint, fontWeight = FontWeight.Medium)
            Text(it.describe(), color = White)
            Text("Matches count separately for each record in ${spec.parents}, in the order you save them.", color = Soft)
        }
        spec.automation?.let {
            Text("Invoice on completion", color = Mint, fontWeight = FontWeight.Medium)
            Text(it.describe(spec), color = White)
            Text("Off until you allow it in Automation. You’ll review both records before saving.", color = Soft)
        }
    }
    if (spec.charts.isNotEmpty()) ToolCard {
        Text("Dashboard", color = Mint, fontWeight = FontWeight.Medium)
        for (chart in spec.charts) {
            Text(chart.name, color = White)
            Text(chart.describe(spec), color = Soft)
        }
        if (spec.charts.any { it.group == ChartGroup.WEEK })
            Text("Weeks start on Monday. Dates come from each record.", color = Soft)
        if (spec.charts.any { it.metric != ChartMetric.COUNT })
            Text("Amounts reflect the selected entries or invoices. Payments are separate.", color = Soft)
    }
    if (spec.supportsPayments || spec.charts.isNotEmpty())
        Text("Preview a PDF before saving it outside the app. You choose each file and destination.", color = Soft)
    Text("Review these suggestions. Saving creates an empty app on this device.", color = Soft, lineHeight = 22.sp)
}

@Composable private fun BusinessAmountPreview(
    draft: BusinessDraft, builder: BusinessBuilder, spec: LinkedSpec, expression: String, enabled: Boolean,
) {
    val rule = spec.rule
    val input = remember(spec) { spec.exampleInput(rule?.condition?.operand ?: "completed") }
    ToolCard {
        Text("Try the numbers", color = Mint, fontWeight = FontWeight.Medium)
        Text(expression, color = White)
        val values = input + draft.examples
        for (name in formulaReferences(expression, spec.childFields)) {
            OutlinedTextField(values.getValue(name), { builder.editExample(draft, name, it) }, enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                label = { Text(name.linkedCaption()) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        val result = try {
            val base = formulaAmount(expression, spec.childFields, values)
            val adjusted = rule?.evaluate(spec.childFields, values, rule.every - 1)?.proposed
            if (adjusted == null) "Entry total  $base" else "Base  $base  ·  On match #${rule.every}  $adjusted"
        } catch (invalid: IllegalArgumentException) {
            invalid.message ?: "Check the example values."
        }
        Text(result, color = White, fontWeight = FontWeight.SemiBold)
        Text("Use example numbers. Checks run on a temporary copy. The numbers won’t be saved.", color = Soft)
        if (builder.changedExample) ToolButton("Check these numbers", enabled) { builder.requestCheck(draft) }
    }
}
