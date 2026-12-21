package dev.andromancer.launcher

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class WidgetFontTest {
    @Test fun textAndRemovalInstructionsRemainVisibleAtLargeFontSizes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val key = UUID.randomUUID().toString()
        val now = LocalDateTime.of(2028, 9, 28, 13, 58)
        val failures = mutableListOf<String>()
        instrumentation.runOnMainSync {
            for (font in listOf(0.85f, 1f, 1.3f, 2f)) {
                val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                    fontScale = font
                })
                fun px(dp: Int) = (dp * context.resources.displayMetrics.density).toInt()
                fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(px(dp), View.MeasureSpec.EXACTLY)
                for ((width, height) in listOf(180 to 102, 180 to 156, 266 to 224)) {
                    val cards = listOf(
                        appointmentCard(context, WidgetBinding(key, AgendaSummary(now, 28, 1425)), height < 156),
                        appointmentCard(context, WidgetBinding(key, AgendaSummary(now, 0, null)), height < 156),
                        appointmentViews(context, null)
                    )
                    for ((index, card) in cards.withIndex()) {
                        val root = card.apply(context, FrameLayout(context))
                        root.measure(exact(width), exact(height))
                        root.layout(0, 0, px(width), px(height))
                        val visible = mutableListOf<String>()
                        fun check(view: View) {
                            if (view is TextView) {
                                assertEquals(font, view.resources.configuration.fontScale, 0f)
                                val value = view.text.toString()
                                visible.add(value)
                                val layout = view.layout
                                val frame = android.graphics.Rect(0, 0, view.width, view.height)
                                (root as ViewGroup).offsetDescendantRectToMyCoords(view, frame)
                                if (!android.graphics.Rect(0, 0, root.width, root.height).contains(frame)) {
                                    failures.add("$width × $height, scale $font, outside widget: $value")
                                }
                                val lines = layout?.lineCount ?: 0
                                val available = view.width - view.paddingLeft - view.paddingRight
                                if (lines == 0 || lines > view.maxLines || layout.getLineEnd(lines - 1) < value.length ||
                                    (0 until lines).any { layout.getEllipsisCount(it) > 0 || layout.getLineMax(it) > available } ||
                                    layout.height > view.height - view.paddingTop - view.paddingBottom) {
                                    failures.add("$width × $height, scale $font, $value")
                                }
                            }
                            if (view is ViewGroup) for (i in 0 until view.childCount) check(view.getChildAt(i))
                        }
                        check(root)
                        assertTrue("Appointments" in visible)
                        if (index == 2) {
                            assertEquals(2, visible.size)
                            assertTrue(visible.any { it.startsWith("Inactive") })
                        } else {
                            val values = if (index == 0) listOf("28", "23:45") else listOf("0", "None")
                            assertTrue(visible.containsAll(values + listOf("Today", "Next", "Updated Sep 28 · 13:58")))
                        }
                    }
                }
            }
        }
        assertTrue("Clipped text: " + failures.distinct().joinToString(), failures.isEmpty())
    }
}
