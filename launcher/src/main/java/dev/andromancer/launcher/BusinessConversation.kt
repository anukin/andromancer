package dev.andromancer.launcher

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp

internal enum class BusinessQuestion {
    RECORDS, PRICING, FREQUENCY,
}

/** Only schema choices. No customer search, saved app lookups or model calls during clarification. */
internal data class BusinessConversation(
    val brief: BusinessBrief, val useModel: Boolean, val askPrice: Boolean,
    val namesLast: Boolean = false,
) {
    companion object {
        fun begin(brief: BusinessBrief, useModel: Boolean): BusinessConversation {
            return BusinessConversation(brief, useModel,
                brief.calculation == null && (pricingIntent(brief.request, brief.invoices).clarify ||
                    brief.policy.adjustment != null && brief.pricing == null))
        }
    }

    val question: BusinessQuestion? get() {
        val names = BusinessQuestion.RECORDS.takeIf { brief.owners == null && !useModel }
        val terms = when {
            askPrice -> BusinessQuestion.PRICING
            brief.policy.discount != null && brief.policy.every == null -> BusinessQuestion.FREQUENCY
            else -> null
        }
        return if (namesLast) terms ?: names else names ?: terms
    }

    fun records(first: String, second: String): BusinessConversation {
        require(question == BusinessQuestion.RECORDS)
        fun name(text: String): String {
            val label = text.trim().replace(Regex(" +"), " ").replaceFirstChar(Char::uppercaseChar)
            require(Regex("[A-Za-z][A-Za-z0-9 -]{0,31}").matches(label) &&
                !Regex("""\b(?:and|or|send|delete|sync|then|under|with|upload|share|export)\b""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(label)) { "Use a short screen name with letters or numbers." }
            require(!brief.invoices || linkedEntity(label) != "invoice") { "Invoices already has a separate screen." }
            return label
        }
        val parent = name(first)
        val child = name(second)
        require(linkedEntity(parent) != linkedEntity(child)) { "Give each screen a different name." }
        return copy(brief = brief.copy(owners = parent, entries = child))
    }

    fun frequency(value: String): BusinessConversation {
        require(question == BusinessQuestion.FREQUENCY)
        val count = requireNotNull(value.toIntOrNull()?.takeIf { it in 1..10_000 }) {
            "Enter a whole number from 1 to 10000."
        }
        return copy(brief = brief.copy(policy = brief.policy.copy(every = count)))
    }

    fun price(value: BusinessPrice): BusinessConversation {
        require(question == BusinessQuestion.PRICING)
        return copy(brief = brief.copy(pricing = value), askPrice = false)
    }

    fun formula(value: String): BusinessConversation {
        require(question == BusinessQuestion.PRICING)
        val calculation = BusinessCalculation.parse(value)
        calculation.checkCapacity(brief.policy)
        return copy(brief = brief.copy(pricing = null, calculation = calculation), askPrice = false)
    }
}

@Composable internal fun BusinessQuestionCard(builder: BusinessBuilder, turn: BusinessConversation) {
    Text(builder.request, color = White, lineHeight = 22.sp)
    when (turn.question) {
        BusinessQuestion.RECORDS -> {
            var first by remember(turn) { mutableStateOf("") }
            var second by remember(turn) { mutableStateOf("") }
            ToolCard {
                Text("What belongs together?", color = Mint, fontSize = 21.sp)
                Text("For example, each member has a list of classes. Enter two types of records. Leave out actual names.", color = Soft)
                OutlinedTextField(first, { if (it.length <= 32) first = it }, singleLine = true,
                    label = { Text("First screen") }, placeholder = { Text("Members") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(second, { if (it.length <= 32) second = it }, singleLine = true,
                    label = { Text("List for each record") }, placeholder = { Text("Classes") }, modifier = Modifier.fillMaxWidth())
                ToolButton("Use these screens", first.isNotBlank() && second.isNotBlank(), primary = true) {
                    builder.answerRecords(turn, first, second)
                }
            }
        }
        BusinessQuestion.PRICING -> {
            ToolCard {
                val brief = turn.brief
                if (brief.owners != null) Text("${brief.owners} → ${brief.entries}", color = Soft)
                Text("How do you calculate each amount?", color = Mint, fontSize = 21.sp)
                Text("Choose how to total each entry. A custom formula can include extra costs.", color = Soft)
                val options = (listOfNotNull(brief.pricing, BusinessPrice.AMOUNT, BusinessPrice.ITEMS, BusinessPrice.HOURS) +
                    listOf(BusinessPrice.FEE, BusinessPrice.PRICE, BusinessPrice.COST).filter {
                        Regex("""\b${it.expression}s?\b""", RegexOption.IGNORE_CASE).containsMatchIn(brief.request) }).distinct()
                for (option in options) {
                    ToolButton(option.description) { builder.answerPrice(turn, option) }
                }
                var editing by remember(turn) { mutableStateOf(false) }
                var expression by remember(turn) { mutableStateOf("") }
                if (!editing) ToolButton("Use a custom formula") { editing = true }
                if (editing) {
                    val example = if (brief.policy.hasRule) "hours * rate + 5" else "hours * rate + parts"
                    Text(if (brief.policy.hasRule) "Use one or two input names. The result gets its own field."
                        else "Use up to three input names. Each becomes a number field.", color = Soft)
                    OutlinedTextField(expression, { if (it.length <= 120) expression = it }, singleLine = true,
                        label = { Text("Total formula") }, placeholder = { Text(example) }, modifier = Modifier.fillMaxWidth())
                    ToolButton("Try $example") { expression = example }
                    ToolButton("Use this formula", expression.isNotBlank(), primary = true) {
                        builder.answerFormula(turn, expression)
                    }
                }
            }
        }
        BusinessQuestion.FREQUENCY -> {
            var every by remember(turn) { mutableStateOf("") }
            ToolCard {
                val policy = turn.brief.policy
                Text("How often should the ${policy.discount}% discount apply?", color = Mint, fontSize = 21.sp)
                Text("Count ${policy.trigger} entries for each owner. Use 1 for every match or 5 for the fifth, tenth and so on.", color = Soft)
                OutlinedTextField(every, { if (it.length <= 5 && it.all(Char::isDigit)) every = it },
                    singleLine = true, label = { Text("Every Nth match") }, modifier = Modifier.fillMaxWidth())
                ToolButton("Use this frequency", every.isNotEmpty(), primary = true) { builder.answerFrequency(turn, every) }
            }
        }
        null -> return
    }
    ToolButton("Revise description") { builder.revise(builder.request) }
}
