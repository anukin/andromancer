package dev.andromancer.launcher

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp

internal fun CheckoutPricingPolicy.label(): String {
    val visits = if (every == 1) "every completed visit" else "every $every completed visits"
    return "$percent% off $visits" + (service?.let { " for $it" } ?: "")
}

@Composable
internal fun CheckoutPricingEditor(settings: CheckoutPricingSettings, draft: CheckoutPricingReview?, busy: Boolean,
    review: (CheckoutPricingPolicy?) -> Unit, save: () -> Unit) {
    val active = settings.policy
    var interval by remember(settings) { mutableStateOf(active?.every?.toString().orEmpty()) }
    var percent by remember(settings) { mutableStateOf(active?.percent.orEmpty()) }
    var service by remember(settings) { mutableStateOf(active?.service.orEmpty()) }
    var inputError by remember(settings) { mutableStateOf<String?>(null) }

    Detail("Current policy", active?.label() ?: "No discount policy")
    if (draft == null) {
        Text("Count completed visits for each client in this book. An optional service name matches exactly and limits which visits count.",
            color = Soft, lineHeight = 22.sp)
        OutlinedTextField(interval, { if (it.length <= 5) interval = it }, label = { Text("Every N completed visits") },
            enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(percent, { if (it.length <= 6) percent = it }, label = { Text("Discount percent") },
            enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        OutlinedTextField(service, { if (it.length <= 80) service = it }, label = { Text("Exact service name (optional)") },
            enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
        inputError?.let { Text(it, color = Soft) }
        Button(onClick = {
            try {
                val policy = CheckoutPricingPolicy.fromInput(interval, percent, service)
                inputError = null
                review(policy)
            } catch (e: IllegalArgumentException) {
                inputError = e.message
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Review pricing policy") }
        if (active != null) {
            OutlinedButton(onClick = { review(null) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth()) { Text("Review removing policy") }
        }
    } else {
        val proposed = draft.policy
        Detail("Proposed policy", proposed?.label() ?: "No discount policy")
        Text("This device applies the policy to invoice lines during checkout. The appointment book tracks standard fees.",
            color = Soft, lineHeight = 22.sp)
        Button(onClick = save, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (proposed == null) "Remove pricing policy" else "Save pricing policy")
        }
    }
}
