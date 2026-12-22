package dev.andromancer.launcher

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable
internal fun ModelPicker(
    personal: Boolean, macAvailable: Boolean, useMac: Boolean, active: PhoneModel?, details: PhoneModel?,
    status: String?, busy: Boolean, downloading: Boolean, removing: Boolean,
    progress: ModelProgress?, previousModels: Boolean,
    select: (PhoneModel?, Boolean) -> Unit, show: (PhoneModel?) -> Unit, importModel: (PhoneModel) -> Unit,
    download: (PhoneModel, Boolean) -> Unit, sample: (PhoneModel) -> Unit, removePrevious: () -> Unit,
    remove: (ModelRemoval) -> Unit,
    cancel: () -> Unit, close: () -> Unit,
) {
    val context = LocalContext.current
    var confirmation by remember(details) { mutableStateOf<ModelRemoval?>(null) }
    var older by remember(details) { mutableStateOf(false) }
    var restart by remember(details) { mutableStateOf(false) }
    val request = confirmation
    if (request != null || older || restart) {
        val action = when {
            restart -> "Start over"
            request == null -> "Remove older models"
            request.partial -> "Discard download"
            else -> "Remove model"
        }
        val explanation = when {
            restart -> "This replaces the partial download with a fresh ${requireNotNull(details).sizeLabel} copy. Use Wi-Fi to avoid mobile data charges."
            request == null -> "This removes the old Qwen 0.5B and SmolLM2 trial files, if present."
            request.partial -> "This discards the ${request.sizeLabel} saved so far for ${request.model.label}. Any installed copy stays available."
            else -> "This removes the ${request.sizeLabel} ${request.model.label} file." +
                if (active == request.model) " App requests will switch to On device." else ""
        }
        val dismiss = {
            confirmation = null
            older = false
            restart = false
        }
        AlertDialog(onDismissRequest = dismiss, title = { Text("$action?") },
            text = { Text("$explanation Your apps, records and other models stay on this device.") },
            dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        restart -> download(requireNotNull(details), true)
                        request != null -> remove(request)
                        older -> removePrevious()
                    }
                    dismiss()
                }) { Text(action, color = MaterialTheme.colorScheme.error) }
            })
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) { if (details != null) show(null) else close() } },
        title = { Text(details?.label ?: "App requests") },
        text = {
            key(details, busy) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (busy) {
                        GenerationDisplay(true)
                        Text(status.orEmpty(), color = Mint)
                        val bar = Modifier.fillMaxWidth().padding(vertical = 16.dp)
                        if (progress == null) LinearProgressIndicator(bar)
                        else LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = bar)
                        if (!removing) Text(if (downloading) "Keep Andromancer open. Leaving pauses the download. You can resume here."
                            else "Keep Andromancer open. Stop if your phone gets hot.", color = Soft)
                        return@Column
                    }
                    status?.let {
                        Text(it, color = Mint, modifier = Modifier.padding(bottom = 12.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (details != null) {
                        ModelDetails(details, personal, { importModel(details) },
                            { if (it) restart = true else download(details, false) }, { sample(details) }, { confirmation = it })
                        return@Column
                    }
                    ModeOption("On device", "Built-in rules for counters, lists and trackers.",
                        !useMac && active == null) { select(null, false) }
                    if (macAvailable) {
                        ModeOption("Mac model", "Send requests and the design to your Mac via ADB. Records stay here.",
                            useMac) { select(null, true) }
                    }
                    if (!LocalInference.available) return@Column
                    val available = PhoneModel.enabled.filter { it.isPresent(context) }
                    if (available.isNotEmpty()) {
                        SectionLabel("Installed models")
                        for (model in available) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    ModeOption(model.label, model.sizeLabel, active == model) { select(model, false) }
                                }
                                TextButton(onClick = { show(model) }, modifier = Modifier.semantics {
                                    contentDescription = "Details for ${model.label}"
                                }) { Text("Details") }
                            }
                        }
                    }
                    val missing = PhoneModel.downloads - available
                    if (missing.isNotEmpty()) {
                        SectionLabel(if (modelDownloads == null) "Import a model" else "Hugging Face models")
                        Text(if (modelDownloads == null) "Choose an exact GGUF from your device."
                            else "Choose a file to review before downloading. Generation runs here.",
                            color = Soft, fontSize = 14.sp, lineHeight = 19.sp)
                        for (model in missing) {
                            val partial = modelDownloads?.partialBytes(context, model) ?: 0L
                            val hint = when {
                                modelDownloads == null -> "Import"
                                partial in 1 until model.size -> "Resume · ${partial * 100 / model.size}%"
                                partial >= model.size -> "Check file"
                                else -> "View"
                            }
                            Row(Modifier.fillMaxWidth().clickable { show(model) }.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(model.label, color = White, fontWeight = FontWeight.Medium)
                                    Text(model.sizeLabel, color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
                                }
                                Text(hint, color = Mint, fontSize = 14.sp)
                            }
                        }
                    }
                    for (model in PhoneModel.enabled.filter { it.source == null && it !in available }) {
                        SectionLabel("Original model · Import only")
                        Row(Modifier.fillMaxWidth().clickable { show(model) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(model.label, color = White, fontWeight = FontWeight.Medium)
                                Text(model.sizeLabel, color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
                            }
                            Text("Import", color = Mint, fontSize = 14.sp)
                        }
                    }
                    Text("Your choice is saved on this device.", color = Soft, fontSize = 13.sp)
                    if (personal && previousModels) {
                        TextButton(onClick = { older = true }) {
                            Text(if (BuildConfig.QWEN_TRIAL) "Remove older Qwen 0.5B and SmolLM2 files"
                                else "Remove Qwen and SmolLM2 files")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!removing) {
                if (busy) TextButton(onClick = cancel) { Text(if (downloading) "Pause" else "Cancel") }
                else TextButton(onClick = close) { Text("Done") }
            }
        },
        dismissButton = {
            if (!busy && details != null) TextButton(onClick = { show(null) }) { Text("All models") }
        },
    )
}

@Composable
private fun SectionLabel(text: String) {
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Hairline)
    Text(text, color = Mint, fontWeight = FontWeight.Medium)
}

@Composable
private fun ModelDetails(model: PhoneModel, personal: Boolean, importModel: () -> Unit,
                         download: (Boolean) -> Unit, sample: () -> Unit, remove: (ModelRemoval) -> Unit) {
    val context = LocalContext.current
    val source = model.source
    val ready = model.isPresent(context)
    val partial = modelDownloads?.partialBytes(context, model) ?: 0L
    val canDownload = modelDownloads != null && source != null
    val full = Modifier.fillMaxWidth()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${model.sizeLabel} · ${if (source == null) "GGUF" else "Q4_K_M"}", color = Mint, fontWeight = FontWeight.Medium)
        if (source != null) {
            Text(source.repo, color = White)
            Text(source.artifact, color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
        } else Text("Original 8B file · Import only. The Hugging Face edition uses a separate file.", color = Soft)
        Text(if (ready) "Installed. Use + Create → Custom design to describe a form."
            else "Allow ${model.spaceLabel} of free storage for a new copy. Larger models need more RAM and can time out.",
            color = Soft)
        if (ready && personal) {
            OutlinedButton(onClick = sample, modifier = full) {
                Text(if (BuildConfig.QWEN_TRIAL) "Run 3 ${model.label} previews" else "Run 3 sample previews")
            }
        }
        if (canDownload) {
            Text("Hugging Face receives the file request. Your prompts and records stay here. Use Wi-Fi to avoid mobile data charges.",
                color = Soft, fontSize = 14.sp, lineHeight = 19.sp)
            if (partial <= model.size) {
                Button(onClick = { download(false) }, modifier = full) {
                    Text(when {
                        partial == model.size -> "Verify download"
                        partial > 0 -> "Resume · ${partial * 100 / model.size}%"
                        ready -> "Download again"
                        else -> "Download ${model.sizeLabel}"
                    })
                }
            }
            if (partial > 0) {
                TextButton(onClick = { download(true) }, modifier = full) { Text("Start over") }
                TextButton(onClick = { ModelRemoval.capture(context.filesDir, model, true)?.let(remove) }, modifier = full) {
                    Text("Discard download")
                }
            }
        }
        OutlinedButton(onClick = importModel, modifier = full) { Text("Import ${model.label} GGUF") }
        Text("Files are checked against a pinned SHA-256 before use.", color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
        if (model.file(context).isFile) {
            TextButton(onClick = { ModelRemoval.capture(context.filesDir, model, false)?.let(remove) }, modifier = full) {
                Text("Remove model")
            }
        }
    }
}

@Composable
private fun ModeOption(label: String, detail: String, selected: Boolean, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = action).semantics {
        this.selected = selected
    }.padding(vertical = 12.dp)) {
        RadioButton(selected, null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(label, color = White, fontWeight = FontWeight.Medium)
            Text(detail, color = Soft, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}
