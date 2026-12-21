package dev.andromancer.launcher

import androidx.compose.runtime.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text

internal fun creationAssistant(model: PhoneModel): CreationAssistant? = null

@Composable
internal fun AppRenderer(
    work: Workspace, design: Definition, data: AppData, preview: Boolean, chooseModel: () -> Unit,
) {
    var showSample by remember(design, preview) { mutableStateOf(false) }
    if (preview && work.current == null && design.form?.mode in listOf("log", "calendar")) {
        OutlinedButton(onClick = { showSample = !showSample }) {
            Text(if (showSample) "Back to Compose" else "Compare A2UI")
        }
    }
    if (showSample) AndroidxPreview(design) else NativeAppBody(work, design, data, preview)
}
