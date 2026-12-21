package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiComponentReference
import androidx.a2ui.compose.runtime.A2uiComponentScope
import androidx.a2ui.compose.runtime.A2uiComponentState
import androidx.a2ui.compose.runtime.LocalA2uiReadinessEvaluator
import androidx.a2ui.compose.runtime.observeA2uiComponentState
import androidx.a2ui.compose.ui.A2uiCatalog
import androidx.a2ui.compose.ui.A2uiComponent
import androidx.a2ui.compose.ui.asReadinessEvaluator
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.compose.ui.tooling.preview.rememberA2uiPreviewSurface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private object PreviewText : A2uiBasicCatalogV1.Text {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        text: String,
        variant: A2uiBasicCatalogV1.Text.Variant,
        accessibility: A2uiBasicCatalogV1.AccessibilityAttributes?,
        modifier: Modifier,
    ) {
        val typography = MaterialTheme.typography
        val style = when (variant) {
            A2uiBasicCatalogV1.Text.Variant.H2 -> typography.headlineSmall
            A2uiBasicCatalogV1.Text.Variant.H4 -> typography.titleLarge
            A2uiBasicCatalogV1.Text.Variant.Caption -> typography.labelMedium
            else -> typography.bodyMedium
        }
        Text(text, modifier = modifier, style = style)
    }
}

private object PreviewColumn : A2uiBasicCatalogV1.Column {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        children: List<A2uiComponentReference>,
        justify: A2uiBasicCatalogV1.Column.Justify,
        align: A2uiBasicCatalogV1.Column.Align,
        accessibility: A2uiBasicCatalogV1.AccessibilityAttributes?,
        modifier: Modifier,
    ) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (child in children) PreviewNode(this@TypedContent.observeA2uiComponentState(child))
        }
    }
}

@Composable
private fun PreviewNode(state: A2uiComponentState) {
    when (state) {
        is A2uiComponentState.Success -> A2uiComponent(state.component)
        is A2uiComponentState.Loading -> Text("Loading sample…")
        is A2uiComponentState.Error -> Text("Sample unavailable")
    }
}

// Register only the two Basic components emitted locally. No event or function handlers.
internal val previewCatalog = A2uiCatalog(
    catalogId = A2uiBasicCatalogV1.CatalogId,
    components = listOf(PreviewColumn, PreviewText),
)

@Composable
internal fun AndroidxPreview(design: Definition) {
    val messages = remember(design) { a2uiPreview(design) }
    val surface = rememberA2uiPreviewSurface(previewCatalog, messages)
    val readiness = remember { previewCatalog.asReadinessEvaluator() }
    CompositionLocalProvider(LocalA2uiReadinessEvaluator provides readiness) {
        PreviewNode(observeA2uiComponentState(surface))
    }
}
