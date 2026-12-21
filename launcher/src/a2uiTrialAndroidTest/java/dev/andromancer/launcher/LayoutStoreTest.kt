package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.engine.model.A2uiCoreSurfaceModel
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LayoutStoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val history = LayoutPlan.parse(LayoutKind.TRACKER, "history,summary,entry|compact|cards|button")
    private val form = LayoutPlan.parse(LayoutKind.TRACKER, "entry,history,summary|roomy|flat|open")
    private val date = LocalDate.of(2026, 12, 16)

    @Test fun layoutIsScopedToOneRevisionAndStaleChoicesCannotOverwriteIt() {
        AppStore(context, null).use { store ->
            val app = store.create(expenseTracker())
            val other = store.create(expenseTracker().copy(title = "Other costs"))
            val original = store.readLayout(app.design())
            assertNull(original.plan)
            val db = store.readableDatabase
            db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='app_layouts'", null).use {
                assertFalse("Opening an app must not write its layout", it.moveToFirst())
            }
            val saved = store.saveLayout(original, history)
            assertEquals(history.code, store.readLayout(app.design()).plan?.code)
            assertNull(store.readLayout(other.design()).plan)
            assertThrows(IllegalArgumentException::class.java) { store.saveLayout(original, form) }
            assertThrows(IllegalArgumentException::class.java) {
                store.saveLayout(saved, LayoutPlan.parse(LayoutKind.COUNTER, "count,buttons|compact|flat"))
            }
            val expense = store.act(AppCall(app.id, 1, "insert", mapOf(
                "amount" to "18.25", "category" to "Transit", "date" to date.toString(),
            )))
            assertEquals(history.code, store.readLayout(expense.design()).plan?.code)
            val changed = store.saveLayout(saved, form)
            assertEquals(expense, store.get(app.id))
            assertEquals(form.code, store.readLayout(app.design()).plan?.code)
            val edit = store.edit(app.id, 1, app.definition.copy(layout = "compact"))
            assertNull(store.readLayout(edit.design()).plan)
            assertThrows(IllegalArgumentException::class.java) { store.saveLayout(changed, history) }
            val restored = store.restore(app.id, 2, 1)
            assertNull(store.readLayout(restored.design()).plan)
            assertEquals(expense.data, restored.data)
        }
    }

    @Test fun defaultAndDeletionOnlyAffectTheirOwnLayoutInAnInMemoryStore() {
        AppStore(context, null).use { store ->
            val one = store.create(expenseTracker())
            val two = store.create(expenseTracker().copy(title = "Travel"))
            val saved = store.saveLayout(store.readLayout(one.design()), form)
            store.saveLayout(store.readLayout(two.design()), history)
            val cleared = store.saveLayout(saved, null)
            assertNull(store.readLayout(one.design()).plan)
            assertEquals(history.code, store.readLayout(two.design()).code)
            val next = store.saveLayout(cleared, history)
            store.deleteApp(one)
            assertThrows(IllegalArgumentException::class.java) { store.saveLayout(next, form) }
            store.readableDatabase.rawQuery("SELECT app_id, code FROM app_layouts", null).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(two.id, it.getLong(0))
                assertEquals(history.code, it.getString(1))
            }
            assertEquals(two, store.get(two.id))
        }
    }

    @Test fun malformedStoredOptionsAreInertAndCanBeReplacedWithApproval() {
        AppStore(context, null).use { store ->
            val one = store.create(expenseTracker())
            store.saveLayout(store.readLayout(one.design()), history)
            store.writableDatabase.execSQL("UPDATE app_layouts SET code = ? WHERE app_id = ?",
                arrayOf<Any>("delete,entry,summary|roomy|cards|button", one.id))
            val invalid = store.readLayout(one.design())
            assertTrue(invalid.unreadable)
            assertNull(invalid.plan)
            assertEquals(form.code, store.saveLayout(invalid, form).plan?.code)
            assertEquals(one, store.get(one.id))
        }
    }

    @Test fun startAboveTheIntervalFieldsStillReadsThoseExactValues() = runBlocking {
        val design = parseForm("Focus|timer|1500,300")
        val plan = LayoutPlan.parse(LayoutKind.TIMER, "controls,clock,intervals|compact|cards")
        val doc = appSurface(design, AppData(), false, date, layout = plan)
        val fields = mapOf("work" to "45", "rest" to "15")
        assertEquals(fields, dispatch(doc, AppEvent.Start, fields, mapOf("arg0" to "45", "arg1" to "15")))
    }

    @Test fun reorderedFormSavesExactlyOneEntryAndKeepsItsLayoutAcrossThePageBoundary() = runBlocking {
        AppStore(context, null).use { store ->
            var app = store.create(expenseTracker())
            val existing = mapOf("amount" to "1.00", "category" to "Office", "date" to date.toString())
            repeat(RECORD_PAGE_SIZE) {
                app = store.act(AppCall(app.id, app.revision, "insert", existing))
            }
            assertNull(app.overview)
            val chosen = store.saveLayout(store.readLayout(app.design()), form)
            val screen = appSurface(app.definition, app.data, false, date, layout = chosen.plan)
            val entry = mapOf("amount" to "18.25", "category" to "Transit", "date" to date.toString())
            val bound = dispatch(screen, AppEvent.Insert, entry,
                mapOf("arg0" to "18.25", "arg1" to "Transit", "arg2" to date.toString()))
            assertEquals(entry, bound)
            val after = store.act(AppCall(app.id, app.revision, "insert", bound))
            val page = requireNotNull(after.overview).first
            assertEquals(RECORD_PAGE_SIZE + 1, page.total)
            assertEquals("43.25", page.sums["amount"])
            assertNotNull(page.next)
            val all = page.rows + store.recordPage(after, after = page.next).rows
            assertEquals(RECORD_PAGE_SIZE, all.count { it.value == existing })
            assertEquals(1, all.count { it.value == entry })
            val reopened = store.readLayout(after.design())
            assertEquals(form.code, reopened.plan?.code)
            val review = appSurface(after.definition, after.data, false, date, after.overview,
                layout = reopened.plan, readOnly = true)
            assertTrue(review.targets.isEmpty())
            assertTrue(review.inputs.values.none { it.editable })
            assertTrue("43.25" in review.messages[1])
        }
    }

    private suspend fun dispatch(
        doc: AppSurface, eventType: AppEvent, fields: Record, expected: Record,
    ): Record = coroutineScope {
        val parser = A2uiMessageParser()
        val processor = A2uiMessageProcessor(listOf(surfaceCatalog))
        val messages = doc.messages.map { parser.parse(it) }
        val nodes = (messages.last() as A2uiUpdateComponentsMessage).components
        val (id, target) = doc.targets.entries.single { it.value.event == eventType }
        val action = nodes.single { it.id == id }.properties["action"] as Map<*, *>
        val event = async(start = CoroutineStart.UNDISPATCHED) { processor.outboundEvents.first() }
        val worker = launch(start = CoroutineStart.UNDISPATCHED) { processor.collectMessages() }
        try {
            withTimeout(5_000) {
                messages.forEach { processor.processMessage(it) }
                val surface = processor.activeSurfaces.first { it.size == 1 }.single() as A2uiCoreSurfaceModel
                assertFalse(surface.shouldSendDataModel)
                for ((node, input) in doc.inputs) {
                    val binding = nodes.single { it.id == node }.properties["value"] as Map<*, *>
                    val path = binding["path"] as String
                    processor.processMessage(parser.parse(dataMessage(doc.id, path, fields.getValue(input.key))))
                }
                processor.processMessage(parser.parse(dataMessage(doc.id, "/unrelated", "Private value")))
                surface.dispatchAction(id, action.entries.associate { it.key as String to it.value })
                val result = event.await() as A2uiClientEventMessage
                assertNull(result.clientDataModel)
                assertEquals(expected, result.context)
                val resolved = requireNotNull(doc.resolve(result.surfaceId, result.componentId, result.type, result.context))
                assertEquals(target, resolved.first)
                resolved.second
            }
        } finally {
            worker.cancelAndJoin()
            event.cancelAndJoin()
        }
    }
}
