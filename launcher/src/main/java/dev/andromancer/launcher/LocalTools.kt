package dev.andromancer.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Local sessions are transient. Home, a pause or changing tasks revokes the active review. */
internal interface LocalTool {
    @Composable fun Screen(work: Workspace)
    fun dispose() {}
}

internal fun Workspace.startLocalTool(input: String): Boolean {
    val action = checkoutCommand(input) ?: workflowCommand(input) ?: businessTool(input)
        ?: routineTool(input) ?: backupTool(input) ?: dashboardTool(input) ?: linkedTool(input, phone) ?: return false
    showTool(action)
    return true
}

@Composable
internal fun ToolPage(title: String, work: Workspace, back: () -> Unit = { work.showTool(null) },
    issue: String? = work.error, close: () -> Unit = { work.showTool(null) }, body: @Composable ColumnScope.() -> Unit) {
    BackHandler { if (!work.saving) back() }
    Column(Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = back, enabled = !work.saving) { Text("‹  Back") }
            TextButton(onClick = close, enabled = !work.saving) { Text("Close") }
        }
        key(title) {
            val scroll = rememberScrollState()
            LaunchedEffect(issue) { if (issue != null) scroll.scrollTo(0) }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, color = White, fontSize = 29.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                issue?.let { Text(it, color = Color(0xffffd4ad),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                if (work.saving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                body()
            }
        }
    }
}

@Composable
internal fun ToolCard(body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
}

@Composable
internal fun ToolButton(label: String, enabled: Boolean = true, primary: Boolean = false, click: () -> Unit) {
    val size = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    if (primary) Button(click, size, enabled = enabled) { Text(label) }
    else OutlinedButton(click, size, enabled = enabled) { Text(label) }
}

internal class LocalNotice(private val heading: String, private val message: String) : LocalTool {
    @Composable override fun Screen(work: Workspace) {
        ToolPage(heading, work) { Text(message, color = Soft, lineHeight = 22.sp) }
    }
}
