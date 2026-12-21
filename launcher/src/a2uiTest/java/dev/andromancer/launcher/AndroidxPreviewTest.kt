package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.model.protocol.A2uiCreateSurfaceMessage
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.a2ui.model.protocol.A2uiUpdateDataModelMessage
import org.junit.Assert.*
import org.junit.Test

class AndroidxPreviewTest {
    @Test fun androidParserResolvesOnlyRegisteredReadOnlyComponents() {
        val parser = A2uiMessageParser()
        val design = parseForm("Period Tracker|log|start:date|forecast(start) meanDays(start)|unique(start)")
        val messages = a2uiPreview(design).map { parser.parse(it) }
        val create = messages[0] as A2uiCreateSurfaceMessage
        assertEquals(previewCatalog.id, create.catalogId)
        assertFalse(create.shouldSendDataModel)
        assertTrue(previewCatalog.functions.isEmpty())
        assertEquals(setOf("Column", "Text"), previewCatalog.components.map { it.name }.toSet())
        assertEquals(setOf(create.surfaceId), messages.map { it.surfaceId }.toSet())

        val update = messages[1] as A2uiUpdateDataModelMessage
        assertEquals("/", update.path)
        val values = update.value as Map<*, *>
        val nodes = (messages[2] as A2uiUpdateComponentsMessage).components
        assertTrue(nodes.all { previewCatalog.components[it.type] != null })
        assertEquals("root", nodes.first().id)
        assertEquals(nodes.drop(1).map { it.id }, nodes.first().properties["children"])
        for (node in nodes.drop(1)) {
            assertEquals("Text", node.type)
            assertEquals(mapOf("path" to "/${node.id}"), node.properties["text"])
            assertNotNull(values[node.id])
        }
        assertEquals("2024-03-28", values["metric0"])
        assertEquals("28", values["metric1"])
    }
}
