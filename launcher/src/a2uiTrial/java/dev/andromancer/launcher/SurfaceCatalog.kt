package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.*
import androidx.a2ui.compose.ui.A2uiCatalog
import androidx.a2ui.compose.ui.A2uiComponent
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1 as Basic
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal class SurfaceControls(val screen: AppSurface, val compact: Boolean, val edit: (String, String) -> Unit) {
    val filled = mutableStateMapOf<String, Boolean>().apply {
        screen.inputs.values.forEach { put(it.key, it.initial.isNotBlank()) }
    }
}

internal val LocalControls = staticCompositionLocalOf<SurfaceControls> { error("Missing controls") }
internal val LocalEnabled = compositionLocalOf { false }
internal val LocalSurfaceError = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalNode = compositionLocalOf { "root" }
private val LocalButton = compositionLocalOf { false }
private val LocalKey = compositionLocalOf { false }

@Composable
internal fun SurfaceNode(id: String, state: A2uiComponentState, modifier: Modifier = Modifier) {
    when (state) {
        is A2uiComponentState.Success -> CompositionLocalProvider(LocalNode provides id) {
            A2uiComponent(state.component, modifier)
        }
        is A2uiComponentState.Error -> {
            val fail = LocalSurfaceError.current
            LaunchedEffect(state) { fail() }
        }
        A2uiComponentState.Loading -> Unit
    }
}

private object AppColumn : Basic.Column {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        children: List<A2uiComponentReference>, justify: Basic.Column.Justify, align: Basic.Column.Align,
        accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        val root = LocalNode.current == "root"
        val compact = LocalControls.current.compact
        val gap = if (root) { if (compact) 12.dp else 20.dp } else if (compact) 4.dp else 8.dp
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap),
            horizontalAlignment = when (align) {
                Basic.Column.Align.Center -> Alignment.CenterHorizontally
                Basic.Column.Align.End -> Alignment.End
                else -> Alignment.Start
            }) {
            for (child in children) SurfaceNode(child.id, this@TypedContent.observeA2uiComponentState(child))
        }
    }
}

private object AppRow : Basic.Row {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        children: List<A2uiComponentReference>, justify: Basic.Row.Justify, align: Basic.Row.Align,
        accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        val states = children.map { observeA2uiComponentState(it) }
        val weights = states.map {
            (it as? A2uiComponentState.Success)?.component?.properties?.get(Basic.WeightProperty)?.toFloat()
        }
        // Large type gets the full width for controls and long values. Keep the four-key keypad grid.
        if (LocalDensity.current.fontScale >= 1.3f && children.size == 2) {
            Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                children.forEachIndexed { i, child -> SurfaceNode(child.id, states[i], Modifier.fillMaxWidth()) }
            }
        } else {
            Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                children.forEachIndexed { i, child ->
                    SurfaceNode(child.id, states[i], weights[i]?.let { Modifier.weight(it) } ?: Modifier)
                }
            }
        }
    }
}

private object AppCard : Basic.Card {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        childId: String, accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Panel) {
            SurfaceNode(childId, this@TypedContent.observeA2uiComponentState(childId),
                Modifier.padding(if (LocalControls.current.compact) 12.dp else 20.dp))
        }
    }
}

private object AppDivider : Basic.Divider {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        axis: Basic.Divider.Axis, accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        HorizontalDivider(modifier, color = Hairline)
    }
}

private object AppText : Basic.Text {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        text: String, variant: Basic.Text.Variant, accessibility: Basic.AccessibilityAttributes?, modifier: Modifier,
    ) {
        val type = MaterialTheme.typography
        val style = when (variant) {
            Basic.Text.Variant.H1 -> if (text.length > 8) type.headlineMedium else type.displayLarge
            Basic.Text.Variant.H2 -> type.headlineLarge.copy(fontWeight = FontWeight.Medium)
            Basic.Text.Variant.H3 -> if (text.length > 12) type.headlineSmall else type.displaySmall
            Basic.Text.Variant.H4 -> type.titleLarge.copy(fontWeight = FontWeight.Medium)
            Basic.Text.Variant.H5 -> type.titleMedium
            Basic.Text.Variant.Caption -> type.bodyMedium
            Basic.Text.Variant.Body -> when {
                LocalKey.current -> type.titleLarge
                LocalButton.current -> type.titleSmall
                else -> type.bodyLarge
            }
        }
        val color = when (variant) {
            Basic.Text.Variant.H3, Basic.Text.Variant.H5 -> Mint
            Basic.Text.Variant.Caption -> Soft
            else -> LocalContentColor.current
        }
        val heading = variant == Basic.Text.Variant.H2 || variant == Basic.Text.Variant.H4
        Text(text, style = style, color = color, modifier = if (heading) modifier.semantics { heading() } else modifier)
    }
}

private val operators = setOf("+", "-", "*", "/")

private object AppButton : Basic.Button {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        childId: String, variant: Basic.Button.Variant, action: Map<String, Any?>,
        accessibility: Basic.AccessibilityAttributes?, checks: List<Basic.CheckRule>, modifier: Modifier,
    ) {
        val controls = LocalControls.current
        val target = controls.screen.targets[LocalNode.current]
        val enabled = LocalEnabled.current && target != null &&
            (target.event == AppEvent.ApplyFilters || target.fields.all { controls.filled[it] == true })
        val focus = LocalFocusManager.current
        val onClick = {
            focus.clearFocus()
            dispatchAction(action)
        }
        val isKey = target?.event == AppEvent.Key && variant != Basic.Button.Variant.Borderless
        val operator = isKey && calculatorKeys[requireNotNull(target).index] in operators
        val content: @Composable RowScope.() -> Unit = {
            CompositionLocalProvider(LocalButton provides true, LocalKey provides isKey) {
                SurfaceNode(childId, this@TypedContent.observeA2uiComponentState(childId))
            }
        }
        val label = accessibility?.label
        val sized = modifier.heightIn(min = if (isKey) 58.dp else 48.dp).then(if (label != null) Modifier.semantics {
            contentDescription = label
        } else Modifier)
        val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        val shape = RoundedCornerShape(14.dp)
        when (variant) {
            Basic.Button.Variant.Primary -> Button(onClick, sized, enabled, shape,
                colors = ButtonDefaults.buttonColors(disabledContainerColor = Mint.copy(alpha = .12f),
                    disabledContentColor = Soft),
                contentPadding = padding, content = content)
            Basic.Button.Variant.Secondary -> OutlinedButton(onClick, sized, enabled, shape,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = if (operator) Mint else White,
                    containerColor = if (operator) Panel else Color.Transparent,
                    disabledContentColor = Soft,
                ),
                contentPadding = padding, content = content)
            Basic.Button.Variant.Borderless -> TextButton(onClick, sized, enabled, shape,
                colors = ButtonDefaults.textButtonColors(disabledContentColor = Soft),
                contentPadding = padding, content = content)
        }
    }
}

private object AppTextField : Basic.TextField {
    @Composable
    override fun A2uiComponentScope.TypedContent(
        label: String, value: String?, variant: Basic.TextField.Variant, validationRegexp: String?,
        onValueChange: (String) -> Unit, enabled: Boolean, accessibility: Basic.AccessibilityAttributes?,
        checks: List<Basic.CheckRule>, modifier: Modifier,
    ) {
        val controls = LocalControls.current
        val input = controls.screen.inputs.getValue(LocalNode.current)
        val editable = LocalEnabled.current && enabled && input.editable
        val date = input.type == ArgumentType.DATE
        val focus = LocalFocusManager.current
        val keyboard = when {
            input.whole -> KeyboardType.Number
            variant == Basic.TextField.Variant.Number -> KeyboardType.Decimal
            else -> KeyboardType.Text
        }
        fun change(next: String) {
            if (!editable || next.length > MAX_ITEM_LENGTH) return
            onValueChange(next)
            controls.edit(input.key, next)
            controls.filled[input.key] = next.isNotBlank()
        }
        OutlinedTextField(
            value.orEmpty(), ::change, modifier.fillMaxWidth().semantics { contentDescription = label },
            enabled = editable, singleLine = true, shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                disabledTextColor = Soft, disabledLabelColor = Soft, disabledBorderColor = Soft.copy(alpha = .35f),
            ),
            label = { Text(if (date) "$label (YYYY-MM-DD)" else label) },
            trailingIcon = if (date) ({
                TextButton(onClick = { change(LocalDate.now().toString()) }, enabled = editable,
                    modifier = Modifier.semantics { contentDescription = "Use today for $label" },
                    colors = ButtonDefaults.textButtonColors(disabledContentColor = Soft)) { Text("Today") }
            }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        )
    }
}

internal val surfaceCatalog = A2uiCatalog(
    catalogId = Basic.CatalogId,
    components = listOf(AppColumn, AppRow, AppCard, AppText, AppButton, AppTextField, AppDivider,
        AppTabs, AppDatePicker, DayIcon),
)
