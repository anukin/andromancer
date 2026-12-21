package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.engine.model.A2uiCoreSurfaceModel
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiCreateSurfaceMessage
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.a2ui.model.protocol.A2uiUpdateDataModelMessage
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class InteractiveSurfaceTest {
    private val day = LocalDate.of(2026, 12, 16)

    @Test fun androidParserRecognizesEveryExampleInTheLocalCatalog() {
        val parser = A2uiMessageParser()
        assertTrue(surfaceCatalog.functions.isEmpty())
        val supported = setOf("Text", "Column", "Row", "Card", "Button", "TextField", "Divider")
        // Default app documents must still use only the seven original node types.
        val creationOnly = setOf("Tabs", "DateTimeInput", "Icon")
        assertEquals(supported + creationOnly, surfaceCatalog.components.map { it.name }.toSet())
        val designs = creationExamples.map { localDefinition(it) } + designExamples.map(::parseForm)
        for (design in designs) for (preview in listOf(true, false)) {
            val document = appSurface(design, AppData(), preview, day)
            val messages = document.messages.map { parser.parse(it) }
            val create = messages.first() as A2uiCreateSurfaceMessage
            assertEquals(surfaceCatalog.id, create.catalogId)
            assertFalse(create.shouldSendDataModel)
            assertEquals(setOf(document.id), messages.map { it.surfaceId }.toSet())
            val nodes = (messages.last() as A2uiUpdateComponentsMessage).components
            assertEquals("root", nodes.first().id)
            assertTrue(nodes.all { it.type in supported })
            assertEquals(document.inputs.keys, nodes.filter { it.type == "TextField" }.map { it.id }.toSet())
            assertTrue(nodes.filter { it.id in document.targets }.all { it.type == "Button" })
        }
    }

    @Test fun filteringAndCalendarSelectionReadTheRightRowsAcrossTheRealSqliteBoundary() {
        val parser = A2uiMessageParser()
        fun values(app: SavedApp, view: RecordView): List<*> {
            val doc = appSurface(app.definition, app.data, false, day, app.overview, view = view)
            val data = parser.parse(doc.messages[1]) as A2uiUpdateDataModelMessage
            return (data.value as Map<*, *>).values.toList()
        }
        AppStore(InstrumentationRegistry.getInstrumentation().targetContext, null).use { store ->
            val expenses = store.create(expenseTracker())
            val events = store.create(parseForm("Events|calendar|day:date,event:text|count()|-"))
            val filters = mapOf("eq.category" to "Transit")
            for (index in 0..RECORD_PAGE_SIZE) {
                val selected = index == 0
                val date = (if (selected) day else day.plusDays(1)).toString()
                val app = store.act(AppCall(expenses.id, 1, "insert", mapOf(
                    "category" to if (selected) "Transit" else "Coffee", "date" to date,
                    "amount" to if (selected) "18.25" else "4.00",
                )))
                val calendar = store.act(AppCall(events.id, 1, "insert", mapOf(
                    "day" to date, "event" to if (selected) "Book club" else "Walk",
                )))
                if (index < RECORD_PAGE_SIZE - 1) continue
                val paged = index == RECORD_PAGE_SIZE
                assertEquals(paged, app.overview != null)
                assertEquals(paged, calendar.overview != null)
                val filtered = values(app, RecordView(filters, page = if (paged)
                    store.recordPage(app, filters = filters) else null))
                assertTrue("Transit" in filtered && "18.25" in filtered && "1 entry" in filtered)
                assertFalse("Coffee" in filtered || "4.00" in filtered)
                val selectedDay = values(calendar, RecordView(day = day, page = if (paged)
                    store.recordPage(calendar, day = day) else null))
                assertTrue("Book club" in selectedDay && "${index + 1} entries" in selectedDay)
                assertFalse("Walk" in selectedDay)
            }
        }
    }

    @Test fun boundEditsDispatchOnlyTheNewEntryThroughTheRealProcessor() = runBlocking {
        val design = parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
        val document = appSurface(design, AppData(), false, day)
        val processor = A2uiMessageProcessor(listOf(surfaceCatalog))
        val parser = A2uiMessageParser()
        val messages = document.messages.map { parser.parse(it) }
        val nodes = (messages.last() as A2uiUpdateComponentsMessage).components
        val (id, target) = document.targets.entries.single { it.value.event == AppEvent.Insert }
        val action = nodes.single { it.id == id }.properties["action"] as Map<*, *>
        val event = async(start = CoroutineStart.UNDISPATCHED) { processor.outboundEvents.first() }
        val worker = launch(start = CoroutineStart.UNDISPATCHED) { processor.collectMessages() }
        try {
            withTimeout(5_000) {
                messages.forEach { processor.processMessage(it) }
                val surface = processor.activeSurfaces.first { it.size == 1 }.single() as A2uiCoreSurfaceModel
                assertFalse(surface.shouldSendDataModel)
                val expected = mapOf("item" to "Pencils", "units" to "6", "price" to "3.50")
                for ((node, input) in document.inputs) {
                    val binding = nodes.single { it.id == node }.properties["value"] as Map<*, *>
                    val path = binding["path"] as String
                    processor.processMessage(parser.parse(dataMessage(document.id, path, expected.getValue(input.key))))
                }
                processor.processMessage(parser.parse(dataMessage(document.id, "/unrelated", "Other entry")))
                surface.dispatchAction(id, action.entries.associate { it.key as String to it.value })
                val result = event.await() as A2uiClientEventMessage
                assertNull(result.clientDataModel)
                assertEquals(mapOf("arg0" to "Pencils", "arg1" to "6", "arg2" to "3.50"), result.context)
                assertEquals(target to expected,
                    document.resolve(result.surfaceId, result.componentId, result.type, result.context))
            }
        } finally {
            worker.cancelAndJoin()
            event.cancelAndJoin()
        }
        assertTrue(processor.activeSurfaces.value.isEmpty())
    }
}
