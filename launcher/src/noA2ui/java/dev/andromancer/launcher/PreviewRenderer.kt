package dev.andromancer.launcher

import androidx.compose.runtime.*

internal fun creationAssistant(model: PhoneModel): CreationAssistant? = null

@Composable
internal fun AppRenderer(
    work: Workspace, design: Definition, data: AppData, preview: Boolean, chooseModel: () -> Unit,
) {
    NativeAppBody(work, design, data, preview)
}
