package dev.andromancer.launcher

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class WidgetViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun widgetValuesFitAtTheMinimumAndAtPixelLauncherSize() {
        val data = AgendaSummary(LocalDateTime.of(2028, 2, 29, 12, 0), 14, 1290)
        val binding = WidgetBinding(UUID.randomUUID().toString(), data)
        val scale = context.resources.displayMetrics.density
        fun pixels(dp: Int) = (dp * scale).toInt()
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(pixels(dp), View.MeasureSpec.EXACTLY)
        instrumentation.runOnMainSync {
            for ((width, height) in listOf(180 to 102, 180 to 156, 266 to 224)) {
                val root = appointmentCard(context, binding, compact = height < 156).apply(context, FrameLayout(context))
                root.measure(exact(width), exact(height))
                root.layout(0, 0, pixels(width), pixels(height))
                val stamp = root.findViewById<TextView>(R.id.agenda_observed)
                assertEquals("Updated Feb 29 · 12:00", stamp.text.toString())
                assertTrue(stamp.paint.measureText(stamp.text.toString()) <= stamp.width - stamp.paddingLeft - stamp.paddingRight)
                assertTrue(stamp.height - stamp.paddingBottom >= stamp.lineHeight)
                val values = listOf(R.id.agenda_count to "14", R.id.agenda_next to "21:30")
                for ((id, expected) in values) {
                    val view = root.findViewById<TextView>(id)
                    assertEquals(expected, view.text.toString())
                    assertTrue("Unreadable $expected at $width dp", view.textSize >= pixels(24))
                    assertTrue("Clipped $expected at $width dp", view.paint.measureText(expected) <= view.width)
                    assertTrue(view.height >= view.lineHeight)
                }
            }
        }
    }

    private fun labels(view: View, values: MutableList<String>) {
        if (view is TextView) values.add(view.text.toString())
        view.contentDescription?.toString()?.let(values::add)
        if (view is ViewGroup) for (n in 0 until view.childCount) labels(view.getChildAt(n), values)
    }

    @Test fun theActualRemoteViewsExposeOnlyTheAggregateAndLoseItWhenUnlinked() {
        AppStore(context, null).use { db ->
            val design = localDefinition(BOOK_EXAMPLE + " called Amber Studio")
            val app = db.create(design)
            val (client, who) = db.changeBook(app, BookChange.Person(null, "Lesley Example", "Private note"))
            val whenRead = LocalDateTime.of(2028, 2, 29, 12, 0)
            val slot = BookChange.Slot(null, who, whenRead.toLocalDate(), 855, 45, "Private service", 3985, true)
            val (updated, _) = db.changeBook(client, slot)
            val links = WidgetStore(db, FakeWidgetInstances())
            val ticket = links.request(updated.design(), 1000)
            assertTrue(links.accept(ticket, 5, setOf(5), 1010))
            val binding = requireNotNull(links.binding(5, whenRead))
            fun render(item: WidgetBinding?) = buildList {
                instrumentation.runOnMainSync {
                    val root = appointmentViews(context, item).apply(context, FrameLayout(context))
                    labels(root, this)
                }
            }
            val visible = render(binding)
            for (text in listOf("1", "14:15", "Appointments", "Today", "Next", "Updated Feb 29 · 12:00",
                "Refresh appointments")) assertTrue(text, text in visible)
            for (hidden in listOf("Lesley", "Example", "Private", "39.85", "3985", "Amber", ticket, binding.key)) {
                assertFalse(hidden, visible.any { it.contains(hidden) })
            }
            links.hide(updated.design(), links.review(updated.design(), whenRead))
            val hidden = render(links.binding(5, whenRead))
            assertTrue(hidden.any { it.contains("Inactive") })
            assertFalse(hidden.any { it.contains("14:15") || it.contains("12:00") || it == "1" })
        }
    }

    @Test fun renderedMetricsRevealTheReviewedNumberAndNoEntryOrAppName() {
        val now = LocalDateTime.of(2028, 2, 29, 13, 15)
        AppStore(context, null).use { db ->
            val list = db.create(localDefinition("Make a shopping list").copy(title = "Private title"))
            db.act(list.id, list.revision, "append", "Hidden item")
            val links = WidgetStore(db, FakeWidgetInstances())
            val ticket = links.requestMetric(list.design(), 200)
            assertTrue(links.accept(ticket, 7, setOf(7), 204))
            val active = requireNotNull(links.metricBinding(7, now))
            val blank = mutableListOf<String>()
            instrumentation.runOnMainSync {
                labels(metricPreview(context, HomeMetric.ITEMS).apply(context, FrameLayout(context)), blank)
            }
            assertTrue("List items" in blank && "—" in blank)
            assertFalse(blank.any { it == "1" || it.contains("Private") || it.contains("Updated") || it.contains(active.key) })
            val visible = mutableListOf<String>()
            instrumentation.runOnMainSync {
                labels(metricViews(context, active).apply(context, FrameLayout(context)), visible)
            }
            for (shown in listOf("List items", "1", "Updated Feb 29 · 13:15", "Refresh count")) {
                assertTrue(shown, shown in visible)
            }
            for (hidden in listOf("Private", "Hidden", ticket, active.key, "Appointments", "Next")) {
                assertFalse(hidden, visible.any { it.contains(hidden) })
            }
        }
    }

    @Test fun largestCountFitsAtMinimumWidth() {
        val scale = context.resources.displayMetrics.density
        fun dp(n: Int) = (n * scale).toInt()
        fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(dp(n), View.MeasureSpec.EXACTLY)
        val summary = MetricSummary(LocalDateTime.of(2028, 9, 30, 23, 59), HomeMetric.COUNT, MAX_COUNT)
        val binding = MetricBinding(UUID.randomUUID().toString(), summary)
        instrumentation.runOnMainSync {
            val view = metricViews(context, binding).apply(context, FrameLayout(context))
            view.measure(exact(180), exact(102))
            view.layout(0, 0, dp(180), dp(102))
            for (id in listOf(R.id.metric_label, R.id.agenda_count, R.id.agenda_observed)) {
                val label = view.findViewById<TextView>(id)
                assertTrue(label.text.toString(), label.paint.measureText(label.text.toString()) <= label.width)
                assertTrue(label.height >= label.lineHeight)
            }
            assertEquals("999999", view.findViewById<TextView>(R.id.agenda_count).text.toString())
        }
    }

    @Test fun timedRefreshCarriesNoBookOrActionToOpen() {
        val signal = widgetBoundaryIntent(context)
        assertEquals(context.packageName, signal.component?.packageName)
        assertEquals(AppointmentWidget::class.java.name, signal.component?.className)
        assertEquals(WIDGET_BOUNDARY, signal.action)
        assertNull(signal.extras)
        assertNull(signal.data)
        assertNull(signal.clipData)
        assertNull(HomeWidgets.launch(signal))
        assertNull(ShortcutLaunch.from(signal))
    }

    @Test fun widgetLaunchCannotBeReplayedAsAShortcutOrCarryACommand() {
        val key = UUID.randomUUID().toString()
        val valid = openAgenda(context, key)
        assertEquals(key, HomeWidgets.launch(valid)?.key)
        assertEquals(context.packageName, valid.component?.packageName)
        assertEquals("dev.andromancer.launcher.PersonalActivity", valid.component?.className)
        assertNull(valid.extras)
        assertNull(ShortcutLaunch.from(valid))
        assertNull(HomeWidgets.launch(Intent(Intent.ACTION_MAIN)))
        assertNull(HomeWidgets.launch(Intent(valid).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        val dirty = listOf(
            Intent(valid).putExtra("run", "delete"),
            Intent(valid).setData(Uri.parse("andromancer-agenda:1")),
            Intent(valid).setData(Uri.parse("andromancer-agenda:$key#extra")),
            Intent(valid).setData(Uri.parse("andromancer-pin:$key")),
            Intent(valid).apply { clipData = ClipData.newPlainText("unknown", "private") },
            Intent(valid).apply { selector = Intent(Intent.ACTION_PICK) },
        )
        for (invalid in dirty) assertNull(requireNotNull(HomeWidgets.launch(invalid)).key)
    }
}
