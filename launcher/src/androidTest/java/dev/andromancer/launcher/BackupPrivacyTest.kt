package dev.andromancer.launcher

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class BackupPrivacyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private fun nodes(): List<AccessibilityNodeInfo> {
        instrumentation.waitForIdleSync()
        automation.waitForIdle(200, 6000)
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val visited = mutableSetOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.packageName.toString() != context.packageName || !visited.add(node)) return
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        visit(requireNotNull(automation.rootInActiveWindow))
        return visited.toList()
    }

    private fun List<AccessibilityNodeInfo>.button(label: String) =
        first { it.text?.toString() == label }.let { if (it.isClickable) it else it.parent }

    @Test fun matchingKeysEnableEncryptionWithoutPublishingSecretsInNodesOrEvents() {
        val secret = UUID.randomUUID().toString().replace("-", "").take(24)
        fun exposed(text: CharSequence?) = text?.toString()?.contains(secret) == true
        val leaked = AtomicBoolean(false)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        AppStore(context, null).use { store ->
            val host = ActivityLifecycleCallback { activity, stage ->
                if (activity is MainActivity && stage == Stage.CREATED) {
                    val work = Workspace(store, activity.lifecycleScope, PreferenceMemory(instrumentation.context),
                        null, context)
                    val tool = BackupTool()
                    work.showTool(tool)
                    activity.setContent { MaterialTheme { tool.Screen(work) } }
                }
            }
            monitor.addLifecycleCallback(host)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    assertTrue(nodes().button("Make encrypted backup").performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    val start = nodes()
                    assertEquals(2, start.count { it.isPassword && it.isEditable })
                    assertFalse(start.button("Encrypt copy").isEnabled)
                    scenario.onActivity {
                        assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    }
                    automation.setOnAccessibilityEventListener { event ->
                        if (event.packageName == context.packageName && (event.text.any(::exposed) ||
                            exposed(event.beforeText) || exposed(event.contentDescription))) leaked.set(true)
                    }
                    for (index in 0..1) {
                        val field = nodes().filter { it.isPassword && it.isEditable }[index]
                        val text = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, secret)
                        }
                        assertTrue("Both fields accept text", field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text))
                        val ui = nodes()
                        assertFalse("Passphrase exposed in the accessibility tree", ui.any {
                            exposed(it.text) || exposed(it.contentDescription) || exposed(it.hintText)
                        })
                        assertFalse("Passphrase exposed in an accessibility event", leaked.get())
                        assertEquals(index == 1, ui.button("Encrypt copy").isEnabled)
                        assertEquals(index + 1, ui.count { it.isEditable && it.isPassword &&
                            it.text?.toString()?.contains("•".repeat(secret.length)) == true })
                    }
                }
            } finally {
                automation.setOnAccessibilityEventListener(null)
                monitor.removeLifecycleCallback(host)
            }
        }
    }
}
