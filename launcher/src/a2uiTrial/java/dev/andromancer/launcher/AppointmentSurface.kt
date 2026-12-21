package dev.andromancer.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle

internal fun BookPage.part() = when (this) {
    BookPage.DAY -> LayoutPart.DAY
    BookPage.PEOPLE -> LayoutPart.PEOPLE
    BookPage.REPORTS -> LayoutPart.REPORTS
}

internal fun bookStyle(design: Definition, layout: LayoutPlan?): BookStyle {
    if (layout == null) return BookStyle.default(design)
    layout.checkFor(design)
    return BookStyle(layout.order.map { part -> BookPage.entries.single { it.part() == part } },
        layout.compact, layout.cards)
}

/** The AndroidX document can open a local editor. A write still needs an explicit
 * confirmation in the host and the same version of the original book. */
internal fun SurfaceBuilder.bookPanel(panel: BookPanel, cards: Boolean, index: Int = 0) {
    val header: SurfaceBuilder.() -> Unit = {
        text(panel.title, "h3")
        text(panel.detail, "caption")
        panel.action?.let { button(it, AppEvent.BookControl, index = index) }
    }
    if (cards) card(header) else column(body = header)
    panel.rows.forEachIndexed { position, line ->
        divider()
        row {
            column(weight = 3) {
                text(line.name)
                text(line.detail, "caption")
            }
            button(line.action, AppEvent.BookControl, "default", index = position + 1, description = line.description)
        }
    }
}

internal fun appointmentSurface(panel: BookPanel, style: BookStyle, readOnly: Boolean) =
    SurfaceBuilder(readOnly, emptyMap(), null).build { bookPanel(panel, style.cards) }

@Composable
internal fun BookContent(
    work: Workspace, app: SavedApp, style: BookStyle, panel: BookPanel,
    enabled: Boolean, act: (Int) -> Unit,
) {
    val host = LocalActivity.current as? ComponentActivity ?: return
    val document = remember(app, panel, style) { appointmentSurface(panel, style, false) }
    var failed by remember(document) { mutableStateOf(false) }
    if (failed) {
        Text("Using the default view for this page.", color = Soft)
        NativeBookPanel(panel, style, enabled, act)
        return
    }
    SurfaceContent(document, style.compact, enabled, emptyMap(), { failed = true }, { _, _ -> }) { target, _ ->
        if (enabled && target.event == AppEvent.BookControl && target.index in 0..panel.rows.size &&
            work.page == Page.Running && work.current === app && !work.saving && work.deleteReview == null &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) act(target.index)
    }
}
