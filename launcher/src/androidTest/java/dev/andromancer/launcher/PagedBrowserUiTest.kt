package dev.andromancer.launcher

import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class PagedBrowserUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.uiAutomation

    @Test fun pagesSearchAndCorrectionReachTheOriginalStoredEntry() {
        AppStore(context, null).use { store ->
            val notes = parseForm("Page notes|compact|title:text,body:text|count()|-")
            val app = store.create(notes)
            for (number in 1..52) {
                val key = number.toString().padStart(2, '0')
                store.invoke(AppCall(app.id, app.revision, "insert",
                    mapOf("title" to "Note $key", "body" to "Receipt $key")))
            }

            runApp(store, app, "Page notes", "Browse entries", content = { GeneratedScreen(it, false) {} }) {
                val first = screen("52 entries", "Page 1", "Note 52") { change("Browse entries") }
                assertFalse("Note 27" in first)
                val second = screen("52 entries", "Page 2", "Note 27") { change("Next entries") }
                assertFalse("Note 52" in second)
                screen("Page 1", "Note 52") { change("Previous entries") }

                // The oldest note is on page three. The query is in the body, not its title.
                enterText("Search all entries", "", "Receipt 01")
                val filtered = screen("1 entry", "Note 01", "Edit entry 1") {
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                }
                assertFalse("Note 52" in filtered)
                assertFalse("Next entries" in filtered)
                screen("Edit entry", "Note 01", "Save changes") { change("Edit entry 1") }
                enterText("Title", "Note 01", "Revised")
                screen("Revised", "Save changes") { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER) }
                screen("1 entry", "Search all entries", "Revised") { change("Save changes") }
                fun title(key: String) = store.readableDatabase.readRecords(app.id, notes.fields,
                    mapOf("eq.body" to "Receipt $key")).single().getValue("title")
                assertEquals("Revised", title("01"))
                assertEquals("Note 52", title("52"))
            }
        }
    }

    @Test fun aChangeAfterPreviewBlocksSmallInvoiceExport() = invoiceScenario(1)

    @Test fun aChangeAfterPreviewBlocksTheHundredAndFirstLine() = invoiceScenario(MAX_ITEMS)

    @Test fun exactlyOnePageOfRecipientsHasNoNextButton() = invoiceScenario(RECORD_PAGE_SIZE + 1, exactPage = true)

    @Test fun streakAfterMidnightDoesNotReuseThePreviousDaySnapshot() {
        AppStore(context, null).use { store ->
            val visits = parseForm("Visits|compact|day:date|streak(day)|-")
            val app = store.create(visits)
            val day = LocalDate.now()
            val zone = ZoneId.systemDefault()
            val nextDay = Clock.fixed(day.plusDays(1).atStartOfDay(zone).toInstant(), zone)
            repeat(27) { n ->
                store.invoke(AppCall(app.id, app.revision, "insert", mapOf("day" to day.minusDays(n.toLong()).toString())))
            }
            val snapshot = requireNotNull(store.get(app.id).overview)
            assertEquals("27", snapshot.metrics.values.single())
            runApp(store, app, "Current streak", "0", "Browse entries", clock = nextDay,
                content = { GeneratedScreen(it, false) {} }) {
                assertFalse("Showing yesterday's streak", nodes().any { "27" in it.labels() })
            }
        }
    }

    private fun invoiceScenario(size: Int, exactPage: Boolean = false) {
        AppStore(context, null).use { store ->
            val orders = parseForm("Print run|compact|customer:text,quantity:whole,price:decimal|" +
                "product(quantity,price)|pdf(customer)")
            val app = store.create(orders)
            fun insert(customer: String) {
                store.invoke(AppCall(app.id, app.revision, "insert",
                    mapOf("customer" to customer, "quantity" to "1", "price" to "1")))
            }
            repeat(size) { insert(if (exactPage) "Reed ${it % RECORD_PAGE_SIZE}" else "Reed") }
            runApp(store, app, "Create PDF", content = {
                Column(Modifier.safeDrawingPadding()) {
                    PdfPanel(orders, requireNotNull(it.current).data.records, false, it)
                }
            }) {
                val amount = "Grand total for Reed  ·  $size.00"
                if (exactPage) {
                    val labels = screen("Save PDF", "Reed 0") { change("Create PDF") }
                    assertFalse("Next would lead to an empty page", "Next customers" in labels)
                    return@runApp
                }
                if (size > RECORD_PAGE_SIZE) {
                    screen("Save PDF", "Reed") { change("Create PDF") }
                    screen("Save PDF", amount) { change("Reed") }
                } else screen("Save PDF", amount) { change("Create PDF") }
                insert("Reed")
                val result = screen("Create PDF", terminal = setOf(RECORDS_CHANGED, "View PDF")) { change("Save PDF") }
                assertFalse("A stale preview produced a saved PDF", "View PDF" in result)
                assertTrue("The changed invoice needs a fresh review", RECORDS_CHANGED in result)
            }
        }
    }

    private fun runApp(
        store: AppStore, app: SavedApp, vararg initial: String,
        clock: Clock = Clock.systemDefaultZone(),
        content: @Composable (Workspace) -> Unit, exercise: () -> Unit,
    ) {
        // Replace the launcher's content before its window attaches. Only the in-memory
        // Workspace is composed, with no schedules, model, or persistent app database.
        lateinit var workspace: Workspace
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val host = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.CREATED) {
                workspace = Workspace(store, activity.lifecycleScope, PreferenceMemory(instrumentation.context),
                    null, context, clock = clock)
                activity.setContent {
                    MaterialTheme {
                        if (workspace.page == Page.Running) content(workspace)
                    }
                }
            }
        }
        monitor.addLifecycleCallback(host)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                screen(*initial) { scenario.onActivity { workspace.open(app.design()) } }
                exercise()
            }
        } finally {
            monitor.removeLifecycleCallback(host)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        // A lazy list reuses virtual view IDs while the dialog itself stays open.
        // Get a fresh accessibility tree for each change instead of reading stale descendants.
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val root = automation.rootInActiveWindow ?: return emptyList()
        val visited = mutableSetOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.packageName.toString() != context.packageName || !visited.add(node)) return
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        visit(root)
        return visited.filter { it.isVisibleToUser }
    }

    private fun AccessibilityNodeInfo.labels() =
        listOfNotNull(text, contentDescription, hintText).map { it.toString() }

    // Android can coalesce the accessibility event for a completed SQLite read with the earlier
    // loading state. Observe Compose commits as well, and inspect the rendered tree after layout.
    private fun screen(
        vararg expected: String, terminal: Set<String> = emptySet(),
        focused: Pair<String, String>? = null, action: () -> Unit
    ): Set<String> {
        val updates = ArrayBlockingQueue<Unit>(1)
        val main = Handler(Looper.getMainLooper())
        val observer = Snapshot.registerApplyObserver { _, _ ->
            main.post {
                Choreographer.getInstance().postFrameCallback { main.post { updates.offer(Unit) } }
            }
        }
        automation.setOnAccessibilityEventListener { updates.offer(Unit) }
        try {
            val deadline = SystemClock.uptimeMillis() + 10_000L
            action()
            // The input method may have committed the text before the Enter key is delivered.
            updates.offer(Unit)
            var labels = emptySet<String>()
            while (updates.poll(deadline - SystemClock.uptimeMillis(), TimeUnit.MILLISECONDS) != null) {
                val visible = nodes()
                labels = visible.flatMap { it.labels() }.toSet()
                val ready = focused == null ||
                    visible.control(focused.first, AccessibilityNodeInfo.ACTION_SET_TEXT)?.let { field ->
                        field.isEditable && field.isFocused && field.text?.toString() == focused.second
                    } == true
                if (ready && expected.all { it in labels } && (terminal.isEmpty() || terminal.any { it in labels })) return labels
                if (SystemClock.uptimeMillis() >= deadline) break
            }
            // Never log the system event history or another window's accessibility tree.
            val allowed = expected.toSet() + terminal + setOf("Page 1", "Page 2", "Note 52", "Note 27", "Next entries",
                "Previous entries", "Search all entries", "Loading…", "Browse entries", "No matching entries",
                RECORDS_CHANGED, "Could not load entries. Please reopen the app.", "No entries yet", "Page notes", "27")
            val snapshot = nodes().flatMap { it.labels() }.toSet().intersect(allowed)
            throw AssertionError("Missing synthetic controls: " + expected.filterNot { it in labels } +
                ", expected focused field ${focused?.first}, expected outcome $terminal, last seen " +
                labels.intersect(allowed) + ", final $snapshot")
        } finally {
            observer.dispose()
            automation.setOnAccessibilityEventListener(null)
        }
    }

    // Both controls contain synthetic ASCII. Android can accept Ctrl+A without selecting the
    // previous title. Verify the original, send one Backspace per character and observe the empty
    // field before typing. A failed focus change or a missed key fails the test at that step.
    private fun enterText(label: String, original: String, replacement: String) {
        screen(label, focused = label to original) { change(label, editable = true) }
        if (original.isNotEmpty()) {
            screen(label, focused = label to "") {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MOVE_END)
                repeat(original.length) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DEL) }
            }
        }
        screen(label, replacement, focused = label to replacement) {
            instrumentation.sendStringSync(replacement)
        }
    }

    // Compose exposes a field's label on a child and the editable value on its parent.
    private fun List<AccessibilityNodeInfo>.control(label: String, action: Int) =
        filter { label in it.labels() }.mapNotNull { node ->
            generateSequence(node) { it.parent }.take(16).firstOrNull {
                it.packageName.toString() == context.packageName && it.isEnabled && it.actionList.any { a -> a.id == action }
            }
        }.distinct().singleOrNull()

    private fun change(label: String, editable: Boolean = false) {
        val action = if (editable) AccessibilityNodeInfo.ACTION_SET_TEXT else AccessibilityNodeInfo.ACTION_CLICK
        val target = nodes().control(label, action)
        checkNotNull(target) { "Expected one enabled control for $label" }
        // Exercise the actual hit target, including the dialog's bottom navigation buttons.
        val bounds = Rect().also { target.getBoundsInScreen(it) }
        check(!bounds.isEmpty && target.windowId == automation.rootInActiveWindow.windowId)
        val down = SystemClock.uptimeMillis()
        for (type in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("Could not tap $label", automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }
}
